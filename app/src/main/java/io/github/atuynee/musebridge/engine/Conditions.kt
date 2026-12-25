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

    data class KeyframeVisible(val stepId: String, val minScore: Double = 0.65) : WaitCondition() {
        override val wire = "keyframe_visible"
        override fun body() = mapOf("step" to stepId, "min_score" to minScore)
        override fun describe() = "keyframe '$stepId' visible ≥ %.2f".format(minScore)
    }

    data class KeyframeGone(val stepId: String, val maxScore: Double = SimilarityEngine.CANDIDATE_FLOOR) : WaitCondition() {
        override val wire = "keyframe_gone"
        override fun body() = mapOf("step" to stepId, "max_score" to maxScore)
        override fun describe() = "keyframe '$stepId' gone (< %.2f)".format(maxScore)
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

    companion object {
        /**
         * Devices without screenshots (Android 8–10) can never observe "frame stable"; waiting on
         * it would always time out. There, "no loading indicator" (accessibility only) stands in.
         * Keyframe conditions are kept: without a frame they stay unmet, so nothing acts blind.
         */
        fun withoutFrames(conditions: List<WaitCondition>): List<WaitCondition> =
            conditions.map { if (it is FrameStable) LoadingGone else it }.distinct()

        fun fromJson(o: JObj): WaitCondition = when (val c = o.str("cond")) {
            "keyframe_visible" -> KeyframeVisible(o.str("step"), o.num("min_score", 0.65))
            "keyframe_gone" -> KeyframeGone(o.str("step"), o.num("max_score", SimilarityEngine.CANDIDATE_FLOOR))
            "text_visible" -> TextVisible(o.str("text"))
            "text_gone" -> TextGone(o.str("text"))
            "loading_gone" -> LoadingGone
            "frame_stable" -> FrameStable(o.long("stable_ms", 600), o.num("max_diff", 0.02))
            else -> throw IllegalArgumentException("unknown condition '$c'")
        }
    }
}

/**
 * One look at the screen. [frameDiff] is the difference to the previous frame (null when no
 * screenshot was taken); [knownState] is false when nothing recognizable is on screen.
 */
data class Observation(
    val timeMs: Long,
    val texts: List<String> = emptyList(),
    val classNames: List<String> = emptyList(),
    val keyframeScores: Map<String, Double> = emptyMap(),
    val frameDiff: Double? = null,
    val knownState: Boolean = true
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
