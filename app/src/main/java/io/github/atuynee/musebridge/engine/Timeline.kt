package io.github.atuynee.musebridge.engine

/**
 * Continuous timeline recording (pure, no Android): privacy gates, sequence numbers,
 * debounced/deduplicated layout snapshots, rate-limited deduplicated keyframes, caps,
 * range → task conversion and the outbound batch queue.
 *
 * Privacy rules enforced here (the Android adapter only feeds observations in):
 *  - only while explicitly recording, only allowlisted foreground apps;
 *  - never our own app, system UI or the keyboard;
 *  - leaving the allowlist / pausing marks a gap and drops events until it is back;
 *  - edited field contents and password fields are never stored (only "a field was edited");
 *  - frames never while a password field may be on screen, paused, or outside the allowlist.
 */
enum class TlKind(val wire: String) {
    WINDOW("window"), CLICK("click"), SCROLL("scroll"), EDIT("edit"), SNAPSHOT("snapshot"), FRAME("frame"), GAP("gap");

    companion object {
        fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: GAP
    }
}

data class TlEvent(
    val seq: Int,
    val t: Long,
    val pkg: String,
    val kind: TlKind,
    /** Clicked text / window title (never field contents). */
    val text: String? = null,
    val bounds: NRect? = null,
    val dx: Int = 0,
    val dy: Int = 0,
    /** Snapshot: visible texts (capped, editable/password excluded). */
    val texts: List<String>? = null,
    /** Snapshot signature or frame hash (hex). */
    val sig: String? = null,
    /** Frame: file name in the recording folder. */
    val file: String? = null,
    val note: String? = null
) {
    val scrollDir: String?
        get() = if (kind != TlKind.SCROLL) null else when {
            dy > 0 -> "down"; dy < 0 -> "up"; dx > 0 -> "right"; dx < 0 -> "left"; else -> null
        }

    fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>("seq" to seq, "t" to t, "pkg" to pkg, "kind" to kind.wire).also { m ->
        text?.let { m["text"] = it }
        bounds?.let { m["bounds"] = it.toJson() }
        if (dx != 0) m["dx"] = dx
        if (dy != 0) m["dy"] = dy
        texts?.let { m["texts"] = it }
        sig?.let { m["sig"] = it }
        file?.let { m["file"] = it }
        note?.let { m["note"] = it }
    }

    /** One-line human-readable summary, sent with each event in a batch. */
    fun summary(): String = when (kind) {
        TlKind.WINDOW -> "screen ${text ?: ""}".trim()
        TlKind.CLICK -> if (text != null) "tap \"$text\"" else "tap ${note ?: "(no text)"}"
        TlKind.SCROLL -> "scroll ${scrollDir ?: ""}".trim()
        TlKind.EDIT -> "field edited (content not recorded)"
        TlKind.SNAPSHOT -> "layout ${texts?.size ?: 0} texts"
        TlKind.FRAME -> "keyframe"
        TlKind.GAP -> "gap: ${note ?: ""}".trim()
    }

    companion object {
        fun fromMap(o: JObj): TlEvent = TlEvent(
            seq = o.int("seq", 0), t = o.long("t", 0), pkg = o.str("pkg"), kind = TlKind.fromWire(o.strOrNull("kind")),
            text = o.strOrNull("text"), bounds = NRect.fromJson(o["bounds"]), dx = o.int("dx", 0), dy = o.int("dy", 0),
            texts = (o["texts"] as? List<*>)?.mapNotNull { it as? String }, sig = o.strOrNull("sig"),
            file = o.strOrNull("file"), note = o.strOrNull("note")
        )
    }
}

/** One accessibility observation as the adapter sees it. Contents of editable fields are never passed in. */
data class RawEvent(
    val kind: TlKind,
    val pkg: String,
    val t: Long,
    val text: String? = null,
    val bounds: NRect? = null,
    val dx: Int = 0,
    val dy: Int = 0,
    val isPassword: Boolean = false,
    val isEditable: Boolean = false,
    val viewId: String? = null
)

data class RecEnv(val paused: Boolean, val killSwitch: Boolean, val fg: FgKind)

data class Recording(
    val id: String,
    val name: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val events: Int = 0,
    val frames: Int = 0,
    val apps: List<String> = emptyList(),
    /** Local keyframes were enabled for this recording (explicit choice at start). */
    val localFrames: Boolean = false,
    val converted: Boolean = false,
    val stopReason: String? = null
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id, "name" to name, "started_at" to startedAt, "ended_at" to endedAt, "events" to events, "frames" to frames,
        "apps" to apps, "local_frames" to localFrames, "converted" to converted, "stop_reason" to stopReason
    )

    companion object {
        fun fromMap(o: JObj): Recording = Recording(
            o.str("id"), o.str("name"), o.long("started_at", 0), (o["ended_at"] as? Number)?.toLong(), o.int("events", 0),
            o.int("frames", 0), o.strList("apps"), o.bool("local_frames", false), o.bool("converted", false), o.strOrNull("stop_reason")
        )
    }
}

data class RecCaps(
    val maxEvents: Int = 2000,
    val maxFrames: Int = 120,
    val maxDurationMs: Long = 10 * 60_000L,
    /** At most 2 layout snapshots per second. */
    val snapshotMinMs: Long = 500,
    /** At most one keyframe per 1.5 s. */
    val frameMinMs: Long = 1500,
    /** Frames whose 64-bit dHash differs in ≤ this many bits are near-duplicates and dropped. */
    val frameHashDistance: Int = 5,
    val maxTexts: Int = 40,
    val maxTextLen: Int = 80,
    val retentionMs: Long = 7L * 24 * 3600 * 1000
)

/** Why a keyframe is (not) taken right now; [OK] is the only "go". */
enum class FrameGate { OK, NOT_RECORDING, DISABLED, PAUSED, NOT_ALLOWED, PASSWORD, UNSUPPORTED, RATE_LIMITED, CAP_REACHED }

/**
 * Stateful recorder core. Not thread-safe: the adapter calls it from the main thread only.
 */
class RecorderLogic(val caps: RecCaps = RecCaps()) {
    var state: RecState = RecState.OFF
        private set
    var seq: Int = 0
        private set
    var startedAt: Long = 0
        private set
    var frames: Int = 0
        private set
    var events: Int = 0
        private set
    private var lastSnapshotAt = Long.MIN_VALUE
    private var lastSig: String? = null
    private var lastFrameAt = Long.MIN_VALUE
    private var lastFrameHash: Long? = null
    private var gapOpen = false
    private val apps = LinkedHashSet<String>()

    val appsSeen: List<String> get() = apps.toList()

    fun start(now: Long, resumeSeq: Int = 0) {
        state = RecState.RECORDING
        startedAt = now
        seq = resumeSeq
        frames = 0; events = 0
        lastSnapshotAt = Long.MIN_VALUE; lastSig = null; lastFrameAt = Long.MIN_VALUE; lastFrameHash = null
        gapOpen = false
        apps.clear()
    }

    /** User pause: a gap marker is stored so the review shows the hole honestly. */
    fun pause(now: Long, reason: String): TlEvent? {
        if (state != RecState.RECORDING) return null
        state = RecState.PAUSED
        gapOpen = false // an explicit pause is always marked, even inside an automatic gap
        return gap(now, "", reason)
    }

    fun resume() {
        if (state == RecState.PAUSED) { state = RecState.RECORDING; gapOpen = false; lastSig = null }
    }

    fun stop() { state = RecState.OFF }

    private fun next(): Int = ++seq

    private fun gap(now: Long, pkg: String, reason: String): TlEvent? {
        if (gapOpen) return null
        gapOpen = true
        events++
        return TlEvent(next(), now, pkg, TlKind.GAP, note = reason)
    }

    private fun clip(s: String?): String? = s?.replace('\n', ' ')?.trim()?.take(caps.maxTextLen)?.takeIf { it.isNotEmpty() }

    /** Reason the recording must stop now (cap reached), or null. */
    fun overCaps(now: Long): String? = when {
        state == RecState.OFF -> null
        events >= caps.maxEvents -> "max_events"
        now - startedAt >= caps.maxDurationMs -> "max_duration"
        else -> null
    }

    /**
     * Privacy gate + normalisation for one observation. Returns the events to persist: nothing,
     * a gap marker (left the allowlist / paused), or the sanitised event.
     */
    fun accept(raw: RawEvent, env: RecEnv): List<TlEvent> {
        if (state != RecState.RECORDING) return emptyList()
        if (env.killSwitch || env.paused) return listOfNotNull(gap(raw.t, raw.pkg, "paused"))
        when (env.fg) {
            // Own app, notification shade and keyboard are simply never recorded (no gap: they are transient).
            FgKind.OWN, FgKind.SYSTEM_UI, FgKind.KEYBOARD -> return emptyList()
            FgKind.NOT_ALLOWED, FgKind.NONE -> return listOfNotNull(gap(raw.t, "", "outside_allowlist"))
            FgKind.ALLOWED -> {}
        }
        if (events >= caps.maxEvents) return emptyList()
        val ev = when (raw.kind) {
            TlKind.CLICK -> when {
                raw.isPassword -> TlEvent(0, raw.t, raw.pkg, TlKind.CLICK, null, raw.bounds, note = "password field")
                raw.isEditable -> TlEvent(0, raw.t, raw.pkg, TlKind.CLICK, null, raw.bounds, note = "text field")
                else -> TlEvent(0, raw.t, raw.pkg, TlKind.CLICK, clip(raw.text), raw.bounds)
            }
            // Never the content, never for password fields: only that some field changed.
            TlKind.EDIT -> if (raw.isPassword) return emptyList()
                else TlEvent(0, raw.t, raw.pkg, TlKind.EDIT, null, raw.bounds, note = clip(raw.viewId?.substringAfterLast('/')))
            TlKind.SCROLL -> TlEvent(0, raw.t, raw.pkg, TlKind.SCROLL, null, raw.bounds, raw.dx, raw.dy)
            TlKind.WINDOW -> TlEvent(0, raw.t, raw.pkg, TlKind.WINDOW, clip(raw.text))
            // Snapshots and frames have their own entry points; gaps are made here only.
            TlKind.SNAPSHOT, TlKind.FRAME, TlKind.GAP -> return emptyList()
        }
        gapOpen = false
        apps.add(raw.pkg)
        events++
        return listOf(ev.copy(seq = next()))
    }

    /** Rate limit for layout snapshots (the adapter debounces first, then asks). */
    fun snapshotAllowed(now: Long): Boolean = state == RecState.RECORDING && (lastSnapshotAt == Long.MIN_VALUE || now - lastSnapshotAt >= caps.snapshotMinMs)

    /** Stores a layout+text snapshot unless it equals the previous one (stable signature). */
    fun snapshot(now: Long, pkg: String, texts: List<String>, env: RecEnv): TlEvent? {
        if (state != RecState.RECORDING || env.paused || env.killSwitch || env.fg != FgKind.ALLOWED) return null
        if (!snapshotAllowed(now) || events >= caps.maxEvents) return null
        val bounded = boundTexts(texts)
        val sig = signature(pkg, bounded)
        lastSnapshotAt = now
        if (sig == lastSig) return null
        lastSig = sig
        events++
        apps.add(pkg)
        return TlEvent(next(), now, pkg, TlKind.SNAPSHOT, texts = bounded, sig = sig)
    }

    fun boundTexts(texts: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (t in texts) {
            val c = clip(t) ?: continue
            seen.add(c)
            if (seen.size >= caps.maxTexts) break
        }
        return seen.toList()
    }

    /** Whether a keyframe may be captured now. Recording start is the local consent; [enabled] is its frames choice. */
    fun frameGate(now: Long, env: RecEnv, enabled: Boolean, passwordOnScreen: Boolean, supported: Boolean): FrameGate = when {
        state != RecState.RECORDING -> FrameGate.NOT_RECORDING
        !enabled -> FrameGate.DISABLED
        env.paused || env.killSwitch -> FrameGate.PAUSED
        env.fg != FgKind.ALLOWED -> FrameGate.NOT_ALLOWED
        passwordOnScreen -> FrameGate.PASSWORD
        !supported -> FrameGate.UNSUPPORTED
        frames >= caps.maxFrames -> FrameGate.CAP_REACHED
        lastFrameAt != Long.MIN_VALUE && now - lastFrameAt < caps.frameMinMs -> FrameGate.RATE_LIMITED
        else -> FrameGate.OK
    }

    /** Marks the capture attempt (rate limit counts attempts, not only stored frames). */
    fun frameAttempted(now: Long) { lastFrameAt = now }

    /** Returns true when [hash] is a near-duplicate of the last stored frame (then it is dropped). */
    fun isDuplicateFrame(hash: Long): Boolean = lastFrameHash?.let { hamming(it, hash) <= caps.frameHashDistance } ?: false

    /** Stores a frame event after the adapter saved the image; null when it was a near-duplicate or over the cap. */
    fun acceptFrame(now: Long, pkg: String, hash: Long, file: String): TlEvent? {
        if (state != RecState.RECORDING || frames >= caps.maxFrames || isDuplicateFrame(hash)) return null
        lastFrameHash = hash
        frames++
        events++
        return TlEvent(next(), now, pkg, TlKind.FRAME, sig = java.lang.Long.toHexString(hash), file = file)
    }

    companion object {
        /** FNV-1a 64-bit over the package and the texts: stable across runs and devices. */
        fun signature(pkg: String, texts: List<String>): String {
            var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
            val prime = 0x100000001b3L
            fun mix(s: String) { for (ch in s) { h = h xor ch.code.toLong(); h *= prime }; h = h xor 0x1F; h *= prime }
            mix(pkg)
            texts.forEach { mix(it) }
            return java.lang.Long.toHexString(h)
        }

        /**
         * Difference hash of a 9×8 grayscale thumbnail (row-major, 72 values 0..255): bit = left
         * pixel brighter than its right neighbour. Robust to small changes; cheap to compare.
         */
        fun dHash(gray9x8: IntArray): Long {
            require(gray9x8.size == 72) { "dHash needs 9x8 pixels" }
            var h = 0L
            var bit = 0
            for (y in 0 until 8) for (x in 0 until 8) {
                if (gray9x8[y * 9 + x] > gray9x8[y * 9 + x + 1]) h = h or (1L shl bit)
                bit++
            }
            return h
        }

        fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
    }
}

/**
 * Recording across a short accessibility restart (pure). The recorder needs the service, but
 * some systems unbind and rebind it within seconds while it stays enabled (see [DisconnectCause]).
 * Instead of stopping at once, a running recording is paused with an honest gap
 * ([REASON_RESTARTING]) and resumed automatically if the service is back within [RESUME_WINDOW_MS]
 * and nothing withdrew consent meanwhile. It is stopped when the user turned accessibility off
 * (our entry left the enabled-services setting), on the kill switch, at the duration cap, or when
 * the service stays away too long. A process death ends it for good: nothing survives in memory,
 * and the next start marks the stored recording as interrupted (never "still recording").
 */
object RecChurn {
    const val RESUME_WINDOW_MS = 90_000L
    const val REASON_RESTARTING = "accessibility_restarting"
    const val STOP_OFF = "accessibility_off"
    const val STOP_TIMEOUT = "accessibility_not_back"
    const val STOP_KILL = "emergency_stop"
    const val STOP_CAP = "max_duration"
    const val STOP_PROCESS = "process_ended"

    enum class OnGone { NOTHING, PAUSE_AUTO, KEEP_PAUSED, STOP_OFF, STOP_KILL }
    enum class OnBack { NOTHING, RESUME, STAY_PAUSED, STOP_TIMEOUT, STOP_KILL, STOP_CAP }

    /** Service disconnected. [listed] = our entry is still in Android's enabled services. */
    fun onGone(state: RecState, listed: Boolean, killSwitch: Boolean): OnGone = when {
        state == RecState.OFF -> OnGone.NOTHING
        killSwitch -> OnGone.STOP_KILL
        !listed -> OnGone.STOP_OFF
        state == RecState.RECORDING -> OnGone.PAUSE_AUTO
        else -> OnGone.KEEP_PAUSED // a user pause stays a user pause; the off-timer still runs
    }

    /** Service connected again. [autoPaused] = the pause came from [onGone], not from the user. */
    fun onBack(state: RecState, autoPaused: Boolean, goneAt: Long, now: Long, killSwitch: Boolean,
               startedAt: Long, maxDurationMs: Long): OnBack = when {
        state == RecState.OFF -> OnBack.NOTHING
        killSwitch -> OnBack.STOP_KILL
        now - startedAt >= maxDurationMs -> OnBack.STOP_CAP
        goneAt > 0 && now - goneAt > RESUME_WINDOW_MS -> OnBack.STOP_TIMEOUT
        autoPaused && state == RecState.PAUSED -> OnBack.RESUME
        else -> OnBack.STAY_PAUSED
    }

    /** Off-timer fired: stop only if the service is still away and the window has passed. */
    fun timedOut(state: RecState, bound: Boolean, goneAt: Long, now: Long): Boolean =
        state != RecState.OFF && !bound && goneAt > 0 && now - goneAt >= RESUME_WINDOW_MS

    /** A stored recording with no end time that is not the live one: the process died while it ran. */
    fun interrupted(r: Recording, liveId: String?): Boolean = r.endedAt == null && r.id != liveId

    /** End time for an interrupted recording: its last stored event, else its start. */
    fun interruptedEnd(r: Recording, lastEventT: Long?): Long = maxOf(r.startedAt, lastEventT ?: r.startedAt)
}

/** A step proposed from recorded events (pure; the Android side writes images and the storyboard). */
data class StepDraft(
    val seq: Int,
    val pkg: String,
    val name: String,
    val instruction: Instruction,
    val bounds: NRect?,
    val text: String?,
    val note: String,
    /** Nearest earlier keyframe file of the same app, used as the step's reference frame. */
    val frameFile: String?
)

object TimelineConvert {
    const val MAX_REPEAT_TAPS = 10
    const val REPEAT_WAIT_MS = 5000L

    fun range(events: List<TlEvent>, fromSeq: Int, toSeq: Int): List<TlEvent> {
        val lo = minOf(fromSeq, toSeq)
        val hi = maxOf(fromSeq, toSeq)
        return events.filter { it.seq in lo..hi }.sortedBy { it.seq }
    }

    /** Groups consecutive events of the same app into review segments. */
    fun segments(events: List<TlEvent>): List<Pair<String, List<TlEvent>>> {
        val out = mutableListOf<Pair<String, MutableList<TlEvent>>>()
        for (e in events) {
            val key = e.pkg.ifEmpty { if (e.kind == TlKind.GAP) "—" else "?" }
            if (out.isEmpty() || out.last().first != key) out.add(key to mutableListOf())
            out.last().second.add(e)
        }
        return out
    }

    /**
     * Recorded taps become steps. Safety rules:
     *  - tap with visible text AND bounds → "Tap center" of exactly that region, gated on that text being visible;
     *  - tap with bounds only → "Never tap" placeholder (the user marks it to enable it);
     *  - scroll / field edit → "Never tap" placeholder with a note (not replayed; contents never recorded);
     *  - window changes, snapshots, gaps → no step.
     */
    fun toDrafts(events: List<TlEvent>): List<StepDraft> {
        var lastFrame: Pair<String, String>? = null // pkg → file
        val out = mutableListOf<StepDraft>()
        for (e in events) {
            if (e.kind == TlKind.FRAME && e.file != null) { lastFrame = e.pkg to e.file; continue }
            val frame = lastFrame?.takeIf { it.first == e.pkg }?.second
            val n = out.size + 1
            when (e.kind) {
                TlKind.CLICK -> when {
                    e.text != null && e.bounds != null && e.bounds.width > 0 && e.bounds.height > 0 ->
                        out += StepDraft(e.seq, e.pkg, "$n · ${e.text}", Instruction.TAP_CENTER, e.bounds, e.text, "recorded tap", frame)
                    e.bounds != null ->
                        out += StepDraft(e.seq, e.pkg, "$n · tap", Instruction.NEVER_TAP, e.bounds, null,
                            "recorded tap without text (${e.note ?: "no label"}); mark it to enable", frame)
                    else -> {}
                }
                TlKind.SCROLL -> out += StepDraft(e.seq, e.pkg, "$n · scroll ${e.scrollDir ?: ""}".trim(), Instruction.NEVER_TAP, e.bounds, null,
                    "recorded scroll ${e.scrollDir ?: ""}; not replayed".replace("  ", " "), frame)
                TlKind.EDIT -> out += StepDraft(e.seq, e.pkg, "$n · field", Instruction.NEVER_TAP, e.bounds, null,
                    "a field was filled; content not recorded", frame)
                else -> {}
            }
        }
        return out
    }

    /** The storyboard step for a draft. Only text-gated recorded taps can act; everything else never taps. */
    fun toStep(d: StepDraft, id: String, now: Long, frameName: String?): Step {
        val region = d.bounds?.clamped()?.takeIf { it.width > 0 && it.height > 0 } ?: NRect.FULL
        val polygon = Polygon.rect(region)
        return if (d.instruction == Instruction.TAP_CENTER && d.text != null) {
            Step(id = id, name = d.name.take(60), instruction = Instruction.TAP_CENTER, polygon = polygon,
                threshold = RiskTier.NAVIGATION.threshold, risk = RiskTier.NAVIGATION, text = d.text,
                pre = listOf(WaitCondition.TextVisible(d.text)), post = emptyList(),
                gesture = Action.Tap(region.centerX, region.centerY), frameFile = frameName, createdAtMs = now,
                note = "timeline #${d.seq} (${d.pkg}): ${d.note}")
        } else {
            Step(id = id, name = d.name.take(60), instruction = Instruction.NEVER_TAP, polygon = polygon,
                threshold = RiskTier.NAVIGATION.threshold, risk = RiskTier.NAVIGATION, text = null,
                frameFile = frameName, createdAtMs = now, note = "timeline #${d.seq} (${d.pkg}): ${d.note}")
        }
    }

    /**
     * A "repeat this" plan from recorded taps that had visible text: for each, wait until the
     * text is visible, then tap it. Stops at the first failure (screen not as recorded).
     */
    fun repeatPlan(events: List<TlEvent>, planId: String, ttlMs: Long = 120_000): ActionPlan? {
        val taps = events.filter { it.kind == TlKind.CLICK && !it.text.isNullOrBlank() }.take(MAX_REPEAT_TAPS)
        if (taps.isEmpty()) return null
        val actions = taps.flatMap { e ->
            val t = e.text.orEmpty()
            listOf(Action.WaitFor(WaitCondition.TextVisible(t), REPEAT_WAIT_MS), Action.TapText(t))
        }
        return ActionPlan(planId, actions, ttlMs.coerceIn(500, 600_000))
    }

    /** Local ready option "Repeat: …" shown when the recorded start screen (app + first tapped text) is back. */
    fun repeatOption(events: List<TlEvent>, id: String, question: String, label: String, now: Long, ttlMs: Long = OptionLogic.LOCAL_TTL_MS): ReadyOption? {
        val plan = repeatPlan(events, "plan_$id") ?: return null
        val first = events.first { it.kind == TlKind.CLICK && !it.text.isNullOrBlank() }
        return ReadyOption(id, OptionSource.LOCAL, question, listOf(ReadyChoice(label, plan, "normal")),
            ScreenCondition(first.pkg, first.text), now, now + ttlMs)
    }

    /** Short summary Muse reads once per recording (counts, apps, tapped texts) — no images. */
    fun summary(rec: Recording, events: List<TlEvent>): Map<String, Any?> = linkedMapOf(
        "recording" to rec.id,
        "name" to rec.name,
        "duration_s" to (((rec.endedAt ?: events.lastOrNull()?.t ?: rec.startedAt) - rec.startedAt) / 1000),
        "apps" to events.map { it.pkg }.filter { it.isNotEmpty() }.distinct(),
        "counts" to TlKind.entries.associate { k -> k.wire to events.count { it.kind == k } }.filterValues { it > 0 },
        "taps" to events.filter { it.kind == TlKind.CLICK }.mapNotNull { it.text }.take(20)
    )
}

enum class BatchStatus(val wire: String) {
    QUEUED("queued"), SENT("sent"), ACKED("acked");

    companion object {
        fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: QUEUED
    }
}

/** One outbound slice of a recording. The id is deterministic, so a resend is deduplicated by the daemon. */
data class TlBatch(
    val id: String,
    val recordingId: String,
    val fromSeq: Int,
    val toSeq: Int,
    val createdAt: Long,
    val includeFrames: Boolean,
    val status: BatchStatus = BatchStatus.QUEUED,
    val attempts: Int = 0
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id, "recording" to recordingId, "from" to fromSeq, "to" to toSeq, "created_at" to createdAt,
        "frames" to includeFrames, "status" to status.wire, "attempts" to attempts
    )

    companion object {
        fun fromMap(o: JObj): TlBatch = TlBatch(o.str("id"), o.str("recording"), o.int("from", 0), o.int("to", 0), o.long("created_at", 0),
            o.bool("frames", false), BatchStatus.fromWire(o.strOrNull("status")), o.int("attempts", 0))
    }
}

object BatchQueueLogic {
    const val MAX_EVENTS_PER_BATCH = 200
    const val MAX_FRAMES_PER_BATCH = 4
    const val KEEP_ACKED = 50

    fun batchId(recordingId: String, from: Int, to: Int, frames: Boolean) = "${recordingId}_${from}_${to}" + if (frames) "_f" else ""

    /** Splits a selected range into batches of at most [MAX_EVENTS_PER_BATCH] events (in sequence order). */
    fun split(recordingId: String, events: List<TlEvent>, includeFrames: Boolean, now: Long): List<TlBatch> =
        events.sortedBy { it.seq }.chunked(MAX_EVENTS_PER_BATCH).mapIndexed { i, chunk ->
            val from = chunk.first().seq
            val to = chunk.last().seq
            TlBatch(batchId(recordingId, from, to, includeFrames), recordingId, from, to, now + i, includeFrames)
        }

    /** Adds batches not already queued (same id = same content). */
    fun enqueue(q: List<TlBatch>, add: List<TlBatch>): List<TlBatch> {
        val ids = q.map { it.id }.toHashSet()
        return q + add.filter { ids.add(it.id) }
    }

    /** Everything not yet acknowledged, oldest first: sent again on every (re)connect. */
    fun toSend(q: List<TlBatch>): List<TlBatch> =
        q.filter { it.status != BatchStatus.ACKED }.sortedWith(compareBy<TlBatch>({ it.createdAt }, { it.fromSeq }))

    fun markSent(q: List<TlBatch>, id: String): List<TlBatch> =
        q.map { if (it.id == id && it.status != BatchStatus.ACKED) it.copy(status = BatchStatus.SENT, attempts = it.attempts + 1) else it }

    /** Only a daemon ack marks a batch done ("written to the socket" is not "stored"). */
    fun ack(q: List<TlBatch>, id: String): List<TlBatch> = q.map { if (it.id == id) it.copy(status = BatchStatus.ACKED) else it }

    /** After a disconnect nothing in flight can be trusted: back to queued. */
    fun onDisconnect(q: List<TlBatch>): List<TlBatch> = q.map { if (it.status == BatchStatus.SENT) it.copy(status = BatchStatus.QUEUED) else it }

    /** Keeps every pending batch and only the newest [KEEP_ACKED] acknowledged ones. */
    fun prune(q: List<TlBatch>): List<TlBatch> {
        val acked = q.filter { it.status == BatchStatus.ACKED }.sortedBy { it.createdAt }
        val drop = acked.take((acked.size - KEEP_ACKED).coerceAtLeast(0)).map { it.id }.toSet()
        return q.filterNot { it.id in drop }
    }

    fun counts(q: List<TlBatch>): Map<BatchStatus, Int> = BatchStatus.entries.associateWith { s -> q.count { it.status == s } }

    /**
     * Event payload (`timeline_batch`). [frames] maps seq → base64 JPEG and is only filled when the
     * user ticked "include frames" for this send; otherwise frame events carry no file name either.
     */
    fun payload(b: TlBatch, rec: Recording, events: List<TlEvent>, frames: Map<Int, String> = emptyMap(), summary: Map<String, Any?>? = null): Map<String, Any?> =
        linkedMapOf<String, Any?>(
            "batch" to b.id, "recording" to b.recordingId, "name" to rec.name, "from" to b.fromSeq, "to" to b.toSeq,
            "include_frames" to b.includeFrames,
            "events" to events.map { e ->
                val m = e.toMap().toMutableMap()
                if (!b.includeFrames || e.seq !in frames) m.remove("file")
                m["summary"] = e.summary()
                m
            }
        ).also { p ->
            if (summary != null) p["summary"] = summary
            if (b.includeFrames && frames.isNotEmpty()) p["frames"] = frames.entries.take(MAX_FRAMES_PER_BATCH).map { (seq, b64) ->
                linkedMapOf("seq" to seq, "format" to "jpeg", "data_b64" to b64)
            }
        }
}
