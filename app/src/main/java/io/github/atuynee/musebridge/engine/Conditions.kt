package io.github.atuynee.musebridge.engine

/**
 * Condition-based timing. Nothing in Muse Bridge replays by wall-clock delays: every action waits
 * for an observable condition, wait bounds are learned from observed transitions, actions expire,
 * and a watchdog escalates on unknown state. A slow (laggy) device therefore waits longer — it can
 * never tap early.
 */
sealed class WaitCondition {
    abstract val wire: String
    abstract fun body(): Map<String, Any?>
    abstract fun describe(): String

    fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>("cond" to wire) + body()

    /**
     * Keyframe conditions name a step. Inside a storyboard run the step belongs to the running
     * graph and [graphId] is null (and ignored when set). In daemon `wait` actions [graphId]
     * (wire field `graph`) is required so the phone knows which storyboard holds the keyframe.
     */
    data class KeyframeVisible(val stepId: String, val minScore: Double = 0.65, val graphId: String? = null) : WaitCondition() {
        override val wire = "keyframe_visible"
        override fun body() = withGraph(graphId, mapOf("step" to stepId, "min_score" to minScore))
        override fun describe() = "keyframe '${label(graphId, stepId)}' visible ≥ %.2f".format(minScore)
    }

    data class KeyframeGone(val stepId: String, val maxScore: Double = SimilarityEngine.CANDIDATE_FLOOR, val graphId: String? = null) : WaitCondition() {
        override val wire = "keyframe_gone"
        override fun body() = withGraph(graphId, mapOf("step" to stepId, "max_score" to maxScore))
        override fun describe() = "keyframe '${label(graphId, stepId)}' gone (< %.2f)".format(maxScore)
    }

    data class TextVisible(val text: String) : WaitCondition() {
        override val wire = "text_visible"
        override fun body() = mapOf("text" to text)
        override fun describe() = "text \"$text\" visible"
    }

    data class TextGone(val text: String) : WaitCondition() {
        override val wire = "text_gone"
        override fun body() = mapOf("text" to text)
        override fun describe() = "text \"$text\" gone"
    }

    data object LoadingGone : WaitCondition() {
        override val wire = "loading_gone"
        override fun body() = emptyMap<String, Any?>()
        override fun describe() = "no loading indicator"
    }

    data class FrameStable(val stableMs: Long = 600, val maxDiff: Double = 0.02) : WaitCondition() {
        override val wire = "frame_stable"
        override fun body() = mapOf("stable_ms" to stableMs, "max_diff" to maxDiff)
        override fun describe() = "frame stable for ${stableMs}ms"
    }

    /**
     * MaaFramework-style ColorMatch: at least `max(1, ceil(minFraction × frame pixels))` pixels
     * inside [roi] fall in any of [ranges] (inclusive bounds in the ranges' [ColorMethod]: RGB,
     * HSV or grey). [minFraction] is the pixel count relative to the whole frame, so it does not
     * depend on the screenshot's resolution. With [inverse] the condition holds when that many
     * pixels are *not* found. All ranges share one method.
     */
    data class ColorMatch(
        val roi: NRect,
        val ranges: List<ColorRange>,
        val minFraction: Double,
        val inverse: Boolean = false
    ) : WaitCondition() {
        init {
            require(ranges.map { it.method }.distinct().size <= 1) { "colour ranges must all use the same method" }
        }

        val method: ColorMethod get() = ranges.firstOrNull()?.method ?: ColorMethod.RGB

        override val wire = "color_match"
        /** `method` is written only when not RGB, so RGB conditions serialize exactly as before. */
        override fun body() = linkedMapOf<String, Any?>(
            "roi" to roi.toJson(),
            "ranges" to ranges.map { it.toJson() },
            "min_fraction" to minFraction,
            "inverse" to inverse
        ).also { if (method != ColorMethod.RGB) it["method"] = method.wire }
        override fun describe() = "${ranges.size} ${if (method == ColorMethod.RGB) "" else method.name + " "}colour range(s) " +
            "${if (inverse) "absent" else "present"} in roi (≥ %.4f%% of frame)".format(minFraction * 100)

        /** Pixels needed on a frame of [w] × [h]; never less than one. */
        fun required(w: Int, h: Int): Int = maxOf(1, Math.ceil(minFraction * w * h - 1e-9).toInt())

        /** Null when there is no frame (e.g. Android 8–10): the condition cannot be observed. */
        fun evaluate(frame: Raster?): Boolean? {
            val f = frame ?: return null
            val found = f.countInRanges(roi, ranges) >= required(f.width, f.height)
            return found != inverse
        }
    }

    companion object {
        /** Adds `graph` only when set, so storyboard-run conditions serialize exactly as before. */
        private fun withGraph(graphId: String?, body: Map<String, Any?>): Map<String, Any?> =
            if (graphId == null) body else linkedMapOf<String, Any?>("graph" to graphId) + body

        private fun label(graphId: String?, stepId: String) = if (graphId == null) stepId else "$graphId/$stepId"

        /**
         * Devices without screenshots (Android 8–10) can never observe "frame stable"; waiting on
         * it would always time out. There, "no loading indicator" (accessibility only) stands in.
         * Keyframe and colour conditions are kept: without a frame they stay unmet, so nothing
         * acts blind.
         */
        fun withoutFrames(conditions: List<WaitCondition>): List<WaitCondition> =
            conditions.map { if (it is FrameStable) LoadingGone else it }.distinct()

        /** True when evaluating [conditions] needs a screenshot in the [Observation]. */
        fun needsFrame(conditions: List<WaitCondition>): Boolean =
            conditions.any { it is FrameStable || it is ColorMatch }

        fun fromJson(o: JObj): WaitCondition = when (val c = o.str("cond")) {
            "keyframe_visible" -> KeyframeVisible(o.str("step"), o.num("min_score", 0.65), o.strOrNull("graph")?.takeIf { it.isNotBlank() })
            "keyframe_gone" -> KeyframeGone(o.str("step"), o.num("max_score", SimilarityEngine.CANDIDATE_FLOOR), o.strOrNull("graph")?.takeIf { it.isNotBlank() })
            "text_visible" -> TextVisible(o.str("text"))
            "text_gone" -> TextGone(o.str("text"))
            "loading_gone" -> LoadingGone
            "frame_stable" -> FrameStable(o.long("stable_ms", 600), o.num("max_diff", 0.02))
            "color_match" -> ColorMatch(
                NRect.fromJson(o["roi"]) ?: NRect.FULL,
                ColorMethod.fromWire(o.strOrNull("method")).let { m -> o.list("ranges").map { ColorRange.fromJson(it, m) } }.also {
                    require(it.isNotEmpty()) { "color_match needs at least one range" }
                },
                o.num("min_fraction", 0.0).also { require(it in 0.0..1.0) { "min_fraction must be within 0..1" } },
                o["inverse"] == true
            )
            else -> throw IllegalArgumentException("unknown condition '$c'")
        }
    }
}

/**
 * Colour space a [ColorRange] is checked in. These are the OpenCV conversions MaaFramework's
 * ColorMatch `method` selects (screenshots there are BGR): 4 → RGB, 40 → HSV, 6 → grey.
 */
enum class ColorMethod(val wire: String, val channels: Int) {
    /** COLOR_BGR2RGB (MaaFramework `method` 4, the default). */
    RGB("rgb", 3),
    /** COLOR_BGR2HSV (`method` 40), 8-bit OpenCV scale: H 0..179 (degrees / 2), S and V 0..255. */
    HSV("hsv", 3),
    /** COLOR_BGR2GRAY (`method` 6): one channel, round(0.299 R + 0.587 G + 0.114 B). */
    GRAY("gray", 1);

    /** The pixel's channel values in this space, packed as `c0 shl 16 or c1 shl 8 or c2` (grey: c0 only). */
    fun convert(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return when (this) {
            RGB -> argb and 0xFFFFFF
            HSV -> hsv(r, g, b)
            GRAY -> ((r * 299 + g * 587 + b * 114 + 500) / 1000) shl 16
        }
    }

    companion object {
        /** Missing → RGB (conditions written before HSV/grey support). */
        fun fromWire(s: String?): ColorMethod =
            if (s == null) RGB else entries.firstOrNull { it.wire == s } ?: throw IllegalArgumentException("unknown colour method '$s'")

        /** OpenCV 8-bit HSV: V = max, S = round(255·(max−min)/max), H = round(hue° / 2) with 180 → 0. Packed like [convert]. */
        fun hsv(r: Int, g: Int, b: Int): Int {
            val max = maxOf(r, g, b)
            val d = max - minOf(r, g, b)
            val s = if (max == 0) 0 else (255.0 * d / max + 0.5).toInt()
            var h = 0.0
            if (d != 0) {
                // Ties go to R, then G — the same order OpenCV uses.
                h = when (max) {
                    r -> 60.0 * (g - b) / d
                    g -> 120.0 + 60.0 * (b - r) / d
                    else -> 240.0 + 60.0 * (r - g) / d
                }
                if (h < 0) h += 360.0
            }
            val hh = (h / 2 + 0.5).toInt() % 180
            return (hh shl 16) or (s shl 8) or max
        }
    }
}

/**
 * Inclusive bounds in [method]'s space: 3 channels (RGB, HSV) or 1 (grey), each 0..255 with
 * lower ≤ upper. HSV hue may wrap through red: a lower hue above the upper hue means
 * "hue ≥ lower or hue ≤ upper" (e.g. 170..10).
 */
data class ColorRange(val lower: List<Int>, val upper: List<Int>, val method: ColorMethod = ColorMethod.RGB) {
    init {
        val n = method.channels
        require(lower.size == n && upper.size == n) { "${method.name} colour range needs $n lower and $n upper value(s)" }
        require((lower + upper).all { it in 0..255 }) { "colour values must be within 0..255" }
        require((0 until n).all { lower[it] <= upper[it] || (it == 0 && method == ColorMethod.HSV) }) { "colour range lower must not exceed upper" }
    }

    /** True for an HSV range whose hue interval wraps through 0. */
    val wrapsHue: Boolean = method == ColorMethod.HSV && lower[0] > upper[0]

    fun contains(argb: Int): Boolean = containsConverted(method.convert(argb))

    /** [v] is a pixel already converted with [ColorMethod.convert] of this range's [method]. */
    fun containsConverted(v: Int): Boolean {
        for (i in 0 until method.channels) {
            val c = (v shr (16 - 8 * i)) and 0xFF
            val ok = if (i == 0 && wrapsHue) c >= lower[0] || c <= upper[0] else c in lower[i]..upper[i]
            if (!ok) return false
        }
        return true
    }

    fun toJson(): List<Int> = lower + upper

    companion object {
        /** `[lower…, upper…]`: `[l1, l2, l3, u1, u2, u3]` for RGB/HSV, `[l, u]` for grey. */
        fun fromJson(any: Any?, method: ColorMethod = ColorMethod.RGB): ColorRange {
            val l = (any as? List<*>)?.map { (it as? Number)?.toInt() ?: throw IllegalArgumentException("colour range must be numbers") }
                ?: throw IllegalArgumentException("colour range must be an array")
            val n = method.channels
            require(l.size == 2 * n) { "${method.name} colour range needs ${2 * n} values" }
            return ColorRange(l.subList(0, n), l.subList(n, 2 * n), method)
        }
    }
}

/**
 * One look at the screen. [frameDiff] is the difference to the previous frame (null when no
 * screenshot was taken); [knownState] is false when nothing recognizable is on screen.
 * [frame] is the (downscaled) screenshot itself, used by colour conditions; null without one.
 */
data class Observation(
    val timeMs: Long,
    val texts: List<String> = emptyList(),
    val classNames: List<String> = emptyList(),
    val keyframeScores: Map<String, Double> = emptyMap(),
    val frameDiff: Double? = null,
    val knownState: Boolean = true,
    val frame: Raster? = null
)

object LoadingDetector {
    private val classHints = listOf("ProgressBar", "ContentLoadingProgressBar", "CircularProgressIndicator", "LinearProgressIndicator")
    private val textHints = listOf("loading", "please wait", "memuat", "tunggu")

    fun isLoading(o: Observation): Boolean =
        o.classNames.any { c -> classHints.any { c.endsWith(it) } } ||
            o.texts.any { t -> val l = t.lowercase(); textHints.any { l.contains(it) } && l.length < 40 }
}

enum class WaitStatus { WAITING, SATISFIED, TIMED_OUT, UNSUPPORTED }

/** Tracks a set of conditions (all must hold) over a stream of observations. */
class ConditionTracker(
    val conditions: List<WaitCondition>,
    private val startMs: Long,
    val timeoutMs: Long
) {
    private var stableSince: Long? = null

    fun isSatisfied(c: WaitCondition, o: Observation): Boolean? = when (c) {
        is WaitCondition.KeyframeVisible -> o.keyframeScores[c.stepId]?.let { it >= c.minScore } ?: false
        is WaitCondition.KeyframeGone -> o.keyframeScores[c.stepId]?.let { it < c.maxScore }
        is WaitCondition.TextVisible -> o.texts.any { SimilarityEngine.textSimilarity(c.text, it) >= SimilarityEngine.TEXT_MATCH }
        is WaitCondition.TextGone -> o.texts.none { SimilarityEngine.textSimilarity(c.text, it) >= SimilarityEngine.TEXT_MATCH }
        is WaitCondition.LoadingGone -> !LoadingDetector.isLoading(o)
        is WaitCondition.ColorMatch -> c.evaluate(o.frame)
        is WaitCondition.FrameStable -> {
            val d = o.frameDiff
            if (d == null) {
                null
            } else {
                if (d <= c.maxDiff) {
                    if (stableSince == null) stableSince = o.timeMs
                } else {
                    stableSince = null
                }
                stableSince?.let { o.timeMs - it >= c.stableMs } ?: false
            }
        }
    }

    fun update(o: Observation): WaitStatus {
        var all = true
        for (c in conditions) {
            val s = isSatisfied(c, o)
            if (s == null) {
                // Data needed for this condition is missing (e.g. no screenshot on this device).
                if (o.timeMs - startMs >= timeoutMs) return WaitStatus.UNSUPPORTED
                all = false
            } else if (!s) {
                all = false
            }
        }
        if (all) return WaitStatus.SATISFIED
        if (o.timeMs - startMs >= timeoutMs) return WaitStatus.TIMED_OUT
        return WaitStatus.WAITING
    }
}

/**
 * Learns how long transitions take. The bound for a transition is the 90th percentile of observed
 * durations times a safety margin, clamped to [minMs, maxMs]. Without data, [defaultMs] is used.
 */
class WaitBounds(
    val defaultMs: Long = 5000,
    val minMs: Long = 800,
    val maxMs: Long = 30_000,
    val margin: Double = 1.5,
    val window: Int = 20
) {
    private val samples = LinkedHashMap<String, MutableList<Long>>()

    fun record(key: String, durationMs: Long) {
        if (durationMs < 0) return
        val l = samples.getOrPut(key) { mutableListOf() }
        l.add(durationMs)
        while (l.size > window) l.removeAt(0)
    }

    fun samples(key: String): List<Long> = samples[key]?.toList() ?: emptyList()

    fun boundFor(key: String): Long {
        val l = samples[key]
        if (l.isNullOrEmpty()) return defaultMs
        val sorted = l.sorted()
        val p90 = sorted[((sorted.size - 1) * 0.9).toInt()]
        return (p90 * margin + 300).toLong().coerceIn(minMs, maxMs)
    }

    fun toJson(): Map<String, Any?> = samples.mapValues { it.value.toList() }

    fun loadJson(o: JObj) {
        for ((k, v) in o) {
            val l = (v as? List<*>)?.mapNotNull { (it as? Number)?.toLong() } ?: continue
            l.forEach { record(k, it) }
        }
    }
}

sealed class WatchdogStatus {
    data object Ok : WatchdogStatus()
    data class Escalate(val reason: String) : WatchdogStatus()
}

/** Stops and escalates when the screen stays unrecognized for too long. */
class Watchdog(
    private val maxUnknownObservations: Int = 5,
    private val maxUnknownMs: Long = 8000
) {
    private var unknownCount = 0
    private var unknownSince: Long? = null

    fun observe(o: Observation): WatchdogStatus {
        if (o.knownState) {
            unknownCount = 0
            unknownSince = null
            return WatchdogStatus.Ok
        }
        unknownCount++
        val since = unknownSince ?: o.timeMs.also { unknownSince = it }
        if (unknownCount >= maxUnknownObservations) {
            return WatchdogStatus.Escalate("unknown state for $unknownCount observations")
        }
        if (o.timeMs - since >= maxUnknownMs) {
            return WatchdogStatus.Escalate("unknown state for ${o.timeMs - since}ms")
        }
        return WatchdogStatus.Ok
    }

    fun reset() {
        unknownCount = 0
        unknownSince = null
    }
}

sealed class RunnerDecision {
    data class Wait(val reason: String) : RunnerDecision()
    /** Execute [action] only if the clock is still before [deadlineMs]; otherwise re-check. */
    data class Act(val action: Action, val deadlineMs: Long) : RunnerDecision()
    data object Done : RunnerDecision()
    data class Escalate(val reason: String) : RunnerDecision()
}

/**
 * Drives one storyboard step: wait for preconditions → act → wait for postconditions.
 * Feed observations with [onObservation]; after dispatching the action call [onActionDispatched].
 */
class StepRunner(
    private val pre: List<WaitCondition>,
    private val action: Action?,
    private val post: List<WaitCondition>,
    private val bounds: WaitBounds,
    private val transitionKey: String,
    startMs: Long,
    private val actionTtlMs: Long = 3000,
    private val watchdog: Watchdog = Watchdog()
) {
    enum class Phase { WAIT_PRE, ACT, WAIT_POST, DONE, ESCALATED }

    var phase = Phase.WAIT_PRE
        private set
    private var tracker = ConditionTracker(pre, startMs, bounds.boundFor("$transitionKey:pre"))
    private var dispatchedAt = 0L
    private var actDeadline = 0L

    fun onObservation(o: Observation): RunnerDecision {
        if (phase == Phase.DONE) return RunnerDecision.Done
        if (phase == Phase.ESCALATED) return RunnerDecision.Escalate("already escalated")
        val wd = watchdog.observe(o)
        if (wd is WatchdogStatus.Escalate) return escalate(wd.reason)
        return when (phase) {
            Phase.WAIT_PRE -> when (tracker.update(o)) {
                WaitStatus.SATISFIED -> {
                    if (action == null) {
                        startPost(o.timeMs)
                        RunnerDecision.Wait("no action; waiting for postconditions")
                    } else {
                        phase = Phase.ACT
                        actDeadline = o.timeMs + actionTtlMs
                        RunnerDecision.Act(action, actDeadline)
                    }
                }
                WaitStatus.WAITING -> RunnerDecision.Wait("waiting for preconditions")
                WaitStatus.TIMED_OUT -> escalate("preconditions not met within ${tracker.timeoutMs}ms — not acting")
                WaitStatus.UNSUPPORTED -> escalate("preconditions need data this device cannot provide")
            }
            Phase.ACT -> {
                if (o.timeMs > actDeadline) {
                    // Action expired before dispatch: go back to checking preconditions afresh.
                    phase = Phase.WAIT_PRE
                    tracker = ConditionTracker(pre, o.timeMs, bounds.boundFor("$transitionKey:pre"))
                    RunnerDecision.Wait("action expired before dispatch; re-checking")
                } else {
                    RunnerDecision.Act(action!!, actDeadline)
                }
            }
            Phase.WAIT_POST -> when (tracker.update(o)) {
                WaitStatus.SATISFIED -> {
                    bounds.record(transitionKey, o.timeMs - dispatchedAt)
                    phase = Phase.DONE
                    RunnerDecision.Done
                }
                WaitStatus.WAITING -> RunnerDecision.Wait("waiting for postconditions")
                WaitStatus.TIMED_OUT -> escalate("postconditions not met within ${tracker.timeoutMs}ms")
                WaitStatus.UNSUPPORTED -> escalate("postconditions need data this device cannot provide")
            }
            else -> RunnerDecision.Done
        }
    }

    /** Returns false (and refuses) when the action's deadline already passed. */
    fun onActionDispatched(nowMs: Long): Boolean {
        if (phase != Phase.ACT || nowMs > actDeadline) return false
        startPost(nowMs)
        return true
    }

    private fun startPost(nowMs: Long) {
        dispatchedAt = nowMs
        phase = Phase.WAIT_POST
        tracker = ConditionTracker(post, nowMs, bounds.boundFor(transitionKey))
    }

    private fun escalate(reason: String): RunnerDecision {
        phase = Phase.ESCALATED
        return RunnerDecision.Escalate(reason)
    }
}
