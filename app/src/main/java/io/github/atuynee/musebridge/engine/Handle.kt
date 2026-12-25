package io.github.atuynee.musebridge.engine

/**
 * Edge handle + option rail policy (pure, no Android). The handle is the only persistent
 * overlay: a small tab on a screen edge. It never takes input focus, never covers the screen,
 * follows whatever app is in front and gets out of the way of the keyboard and system UI.
 */

/** What kind of window is in front, from the handle's point of view. */
enum class FgKind { ALLOWED, NOT_ALLOWED, OWN, SYSTEM_UI, KEYBOARD, NONE }

/** Timeline recorder state (shared by the handle, home and the recorder). */
enum class RecState(val wire: String) {
    OFF("off"), RECORDING("recording"), PAUSED("paused");

    companion object {
        fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: OFF
    }
}

/**
 * What a recording honestly looks like to the user and the daemon. The recorder's raw
 * [RecState] is not enough: a recording started (or left running) while automation is paused
 * captures nothing but a gap, and a user pause must not be relabelled by a later automation
 * pause. Priority: stopped, stopping (kill switch), accessibility restarting (the 90 s window
 * is the urgent fact), paused by the user, paused by automation, recording.
 */
enum class RecDisplayKind { STOPPED, RECORDING, PAUSED_AUTOMATION, PAUSED_USER, RESTARTING, STOPPING }

data class RecDisplay(
    val kind: RecDisplayKind,
    /** Daemon/diagnosis `recording_reason`; null while actively recording or stopped. */
    val wireReason: String?,
    /** Automation is paused too, even when a more urgent label wins. */
    val automationPaused: Boolean,
    /** Offer one explicit tap to resume automation; never resume it automatically. */
    val offerResumeAutomation: Boolean
) {
    /** Short label key for the rail header / content description. */
    val labelKey: String get() = "rec.display_${kind.name.lowercase()}"
    /** Ongoing-notification text key; [hidden] only matters when no recording is running. */
    fun notificationKey(hidden: Boolean): String = when (kind) {
        RecDisplayKind.RECORDING -> "hn.recording"
        RecDisplayKind.PAUSED_AUTOMATION -> "hn.rec_automation_paused"
        RecDisplayKind.PAUSED_USER -> "hn.rec_user_paused"
        RecDisplayKind.RESTARTING -> "hn.rec_restarting"
        RecDisplayKind.STOPPING -> "hn.rec_stopping"
        RecDisplayKind.STOPPED -> if (hidden) "hn.hidden" else "hn.active"
    }
}

object RecDisplayPolicy {
    const val REASON_AUTOMATION_PAUSED = "automation_paused"

    fun of(state: RecState, pauseReason: String?, autoPaused: Boolean, serviceAway: Boolean,
           automationPaused: Boolean, killSwitch: Boolean): RecDisplay = when {
        state == RecState.OFF -> RecDisplay(RecDisplayKind.STOPPED, null, automationPaused, automationPaused)
        killSwitch -> RecDisplay(RecDisplayKind.STOPPING, "emergency_stop", automationPaused, false)
        serviceAway || autoPaused || pauseReason == RecChurn.REASON_RESTARTING ->
            RecDisplay(RecDisplayKind.RESTARTING, RecChurn.REASON_RESTARTING, automationPaused, automationPaused)
        state == RecState.PAUSED ->
            RecDisplay(RecDisplayKind.PAUSED_USER, pauseReason ?: "user", automationPaused, automationPaused)
        automationPaused ->
            RecDisplay(RecDisplayKind.PAUSED_AUTOMATION, REASON_AUTOMATION_PAUSED, true, true)
        else -> RecDisplay(RecDisplayKind.RECORDING, null, false, false)
    }
}

enum class HandleMode { GONE, NORMAL, DIMMED }

/** Compact state shown on the collapsed tab. RESULT_* = temporary outcome of a ready-option choice. */
enum class HandleGlyph {
    IDLE, OPTIONS, RECORDING, REC_PAUSED, PAUSED, BLOCKED, UNSTABLE,
    RESULT_RUNNING, RESULT_EXECUTED, RESULT_ANSWERED, RESULT_FAILED,
    /** Shadow verdict (observe only, nothing tapped). */
    RESULT_SHADOW
}

enum class Edge(val wire: String) {
    LEFT("left"), RIGHT("right");

    companion object {
        fun fromWire(s: String?) = if (s == "left") LEFT else RIGHT
    }
}

/** Things the rail can offer. [FINISH] is always the last entry of every rail. */
enum class RailAction(val key: String) {
    ALLOW_APP("rail.allow_app"),
    REC_START("rail.rec_start"),
    REC_PAUSE("rail.rec_pause"),
    REC_RESUME("rail.rec_resume"),
    REC_STOP("rail.rec_stop"),
    CAPTURE("rail.capture"),
    MARK("rail.mark"),
    RUN("rail.run"),
    SHADOW("rail.shadow"),
    /** Opens the context tools that did not fit (short screens only); never hides Messages/Hide/Finish. */
    MORE("rail.more"),
    MESSAGES("rail.messages"),
    RESUME_AUTOMATION("rail.resume_automation"),
    PAUSE_AUTOMATION("rail.pause_automation"),
    OPEN_APP("rail.open_app"),
    HIDE("rail.hide"),
    FINISH("rail.finish")
}

data class HandleInputs(
    val a11y: Boolean,
    val killSwitch: Boolean,
    val paused: Boolean,
    val sessionActive: Boolean,
    val rec: RecState,
    val fg: FgKind,
    val imeVisible: Boolean,
    val unread: Int,
    val readyOptions: Int,
    /** Newest incoming message/option time; items older than [finishedAt] do not bring the handle back. */
    val newestIncomingAt: Long,
    val now: Long,
    val hiddenUntil: Long = 0,
    val finishedAt: Long = 0,
    val lastExpandedAt: Long = 0,
    val unstable: Boolean = false,
    val keyframes: Int = 0,
    val unmarked: Int = 0,
    /** Newest choice result (see [ResultPolicy.current]); shown only while [ResultPolicy.visible]. */
    val result: ChoiceResult? = null,
    /** Recorder detail for [RecDisplayPolicy]: why paused, auto-paused by churn, service away. */
    val recPauseReason: String? = null,
    val recAutoPaused: Boolean = false,
    val recServiceAway: Boolean = false
) {
    val recDisplay: RecDisplay
        get() = RecDisplayPolicy.of(rec, recPauseReason, recAutoPaused, recServiceAway, paused, killSwitch)
}

data class HandleView(
    val mode: HandleMode,
    val glyph: HandleGlyph,
    val badge: Int,
    /** Something new arrived since the rail was last opened: pulse orange, never auto-open. */
    val pulse: Boolean,
    val canExpand: Boolean,
    /** Keyboard is up: stay collapsed and sit above it. */
    val avoidIme: Boolean,
    /** Temporary choice result shown on the tab (null = none). */
    val result: ChoiceResult? = null,
    /** Honest recording label for the rail header (see [RecDisplayPolicy]). */
    val recDisplay: RecDisplay = RecDisplay(RecDisplayKind.STOPPED, null, false, false)
) {
    /** Result strip with a short label next to the glyph; never while the keyboard is up. */
    val wide: Boolean get() = result != null && !avoidIme

    companion object {
        val GONE = HandleView(HandleMode.GONE, HandleGlyph.IDLE, 0, pulse = false, canExpand = false, avoidIme = false)
    }
}

object HandlePolicy {
    const val SIZE_W_DP = 40
    const val SIZE_H_DP = 72
    /** Width of the tab while it shows a choice result with its short label. */
    const val RESULT_W_DP = 148
    const val AUTO_COLLAPSE_MS = 6_000L
    const val AUTO_COLLAPSE_OPTIONS_MS = 12_000L
    const val HIDE_MS = 5 * 60_000L
    const val RECONNECT_WINDOW_MS = 120_000L
    const val RECONNECT_LIMIT = 3
    /**
     * Context tools shown at once on a normal screen. Every state produces at most four
     * (Capture, Mark, Run, Shadow — or Resume automation + three), so nothing is cut here; more
     * than this would go behind [RailAction.MORE] instead of disappearing.
     */
    const val MAX_CONTEXT_ACTIONS = 4
    /**
     * Short screens (landscape phone): two tools + More (two footer rows), then Messages/Hide and
     * Finish — about 4 × 48 dp, which still leaves room for the scrolling cards.
     */
    const val COMPACT_CONTEXT_ACTIONS = 3
    /** Below this screen height (dp) the rail is compact. */
    const val COMPACT_HEIGHT_DP = 560

    /**
     * Which context tools stay visible when not all fit, highest first. Safety and recording
     * controls first, then Shadow (observe only, the safe check), Mark (pending work), Run, Capture.
     */
    val CONTEXT_PRIORITY = listOf(
        RailAction.RESUME_AUTOMATION, RailAction.REC_STOP, RailAction.REC_PAUSE, RailAction.REC_RESUME,
        RailAction.ALLOW_APP, RailAction.SHADOW, RailAction.MARK, RailAction.RUN, RailAction.CAPTURE, RailAction.REC_START
    )

    /** Always reachable at the end of every (non-escape) rail, in this order. */
    val FIXED_TAIL = listOf(RailAction.MESSAGES, RailAction.HIDE, RailAction.FINISH)

    fun maxContextFor(screenHeightDp: Int): Int =
        if (screenHeightDp in 1 until COMPACT_HEIGHT_DP) COMPACT_CONTEXT_ACTIONS else MAX_CONTEXT_ACTIONS
    /** Fraction of the screen height where the handle sits by default (clear of the bottom gesture area). */
    const val DEFAULT_Y_FRACTION = 0.38
    /** Bottom area kept free for system gestures / navigation bar (dp). */
    const val BOTTOM_RESERVE_DP = 120
    const val TAP_SLOP_DP = 10

    val SYSTEM_UI = setOf("com.android.systemui")

    fun classify(pkg: String?, ownPackage: String, allowed: Boolean, imePackages: Set<String>): FgKind = when {
        pkg.isNullOrEmpty() -> FgKind.NONE
        pkg == ownPackage -> FgKind.OWN
        pkg in SYSTEM_UI -> FgKind.SYSTEM_UI
        pkg in imePackages -> FgKind.KEYBOARD
        allowed -> FgKind.ALLOWED
        else -> FgKind.NOT_ALLOWED
    }

    /** Whether there is anything for the handle to stand for at all. */
    fun wanted(i: HandleInputs): Boolean {
        if (!i.a11y || i.killSwitch) return false
        if (i.sessionActive || i.rec != RecState.OFF) return true
        if (ResultPolicy.visible(i.result, i.now, i.finishedAt)) return true
        return (i.readyOptions > 0 || i.unread > 0) && i.newestIncomingAt > i.finishedAt
    }

    /**
     * Whether the ongoing notification is wanted. A short finished result does not post it (it
     * would only flash for a few seconds); a plan that is still running does, so the system-level
     * escape (Emergency stop) stays reachable while it runs.
     */
    fun notifyWanted(i: HandleInputs): Boolean = wanted(i.copy(result = i.result?.takeIf { it.kind == ResultKind.RUNNING }))

    fun view(i: HandleInputs): HandleView {
        if (!wanted(i)) return HandleView.GONE
        if (i.now < i.hiddenUntil) return HandleView.GONE
        // Our own screens (compose, editor, home) and system UI (shade, dialogs): stay out of the way.
        if (i.fg == FgKind.OWN || i.fg == FgKind.SYSTEM_UI) return HandleView.GONE
        val ime = i.imeVisible || i.fg == FgKind.KEYBOARD
        val mode = when (i.fg) {
            FgKind.ALLOWED, FgKind.KEYBOARD -> HandleMode.NORMAL
            else -> HandleMode.DIMMED
        }
        val result = i.result?.takeIf { ResultPolicy.visible(it, i.now, i.finishedAt) }
        val glyph = when {
            i.unstable -> HandleGlyph.UNSTABLE
            // A fresh result is temporary and outranks the steady states for its few seconds.
            result != null -> ResultPolicy.glyph(result)
            i.recDisplay.kind == RecDisplayKind.RECORDING -> HandleGlyph.RECORDING
            i.rec != RecState.OFF -> HandleGlyph.REC_PAUSED
            i.paused -> HandleGlyph.PAUSED
            i.readyOptions > 0 -> HandleGlyph.OPTIONS
            mode == HandleMode.DIMMED -> HandleGlyph.BLOCKED
            else -> HandleGlyph.IDLE
        }
        val badge = (i.unread + i.readyOptions).coerceAtMost(99)
        return HandleView(mode, glyph, badge, pulse = badge > 0 && i.newestIncomingAt > i.lastExpandedAt,
            canExpand = !ime, avoidIme = ime, result = result, recDisplay = i.recDisplay)
    }

    /**
     * Rail entries for the current state. [escapeOnly] = long-press menu. Recording and
     * automation are never offered over an app that is not allowlisted. Messages, Hide and
     * Finish always end the rail (FINISH last). Context tools beyond [maxContext] are never
     * dropped silently: the lowest-priority ones go behind [RailAction.MORE], which opens them
     * ([moreOpen] = true shows every tool).
     */
    fun railActions(i: HandleInputs, escapeOnly: Boolean = false, maxContext: Int = MAX_CONTEXT_ACTIONS,
                    moreOpen: Boolean = false): List<RailAction> {
        val v = view(i)
        if (v.mode == HandleMode.GONE) return emptyList()
        if (escapeOnly) {
            return listOf(if (i.paused) RailAction.RESUME_AUTOMATION else RailAction.PAUSE_AUTOMATION, RailAction.HIDE, RailAction.FINISH)
        }
        val ctx = contextActions(i)
        if (moreOpen || ctx.size <= maxContext) return ctx + FIXED_TAIL
        return visibleContext(ctx, maxContext) + RailAction.MORE + FIXED_TAIL
    }

    /** Context tools hidden behind More for this cap (empty when everything fits). */
    fun overflow(i: HandleInputs, maxContext: Int = MAX_CONTEXT_ACTIONS): List<RailAction> {
        if (view(i).mode == HandleMode.GONE) return emptyList()
        val ctx = contextActions(i)
        if (ctx.size <= maxContext) return emptyList()
        val keep = visibleContext(ctx, maxContext).toSet()
        return ctx.filter { it !in keep }
    }

    /** The highest-priority `maxContext - 1` tools (one slot is More), kept in display order. */
    private fun visibleContext(ctx: List<RailAction>, maxContext: Int): List<RailAction> {
        val slots = (maxContext - 1).coerceAtLeast(1)
        val keep = ctx.sortedBy { CONTEXT_PRIORITY.indexOf(it).let { p -> if (p < 0) Int.MAX_VALUE else p } }.take(slots).toSet()
        return ctx.filter { it in keep }
    }

    /** Every context tool for the current state, in display order (before any cap). */
    fun contextActions(i: HandleInputs): List<RailAction> {
        val v = view(i)
        if (v.mode == HandleMode.GONE) return emptyList()
        val ctx = mutableListOf<RailAction>()
        if (v.mode == HandleMode.DIMMED) {
            // Resuming automation is a tap on our own rail, not an action on the app in front:
            // it stays reachable here too, not only in the long-press escape menu.
            if (i.paused) ctx += RailAction.RESUME_AUTOMATION
            ctx += RailAction.ALLOW_APP
            if (i.rec == RecState.RECORDING) ctx += RailAction.REC_PAUSE
            if (i.rec != RecState.OFF) ctx += RailAction.REC_STOP
        } else {
            if (i.paused) ctx += RailAction.RESUME_AUTOMATION
            when (i.recDisplay.kind) {
                RecDisplayKind.RECORDING, RecDisplayKind.PAUSED_AUTOMATION -> { ctx += RailAction.REC_PAUSE; ctx += RailAction.REC_STOP }
                RecDisplayKind.PAUSED_USER -> { ctx += RailAction.REC_RESUME; ctx += RailAction.REC_STOP }
                RecDisplayKind.RESTARTING, RecDisplayKind.STOPPING -> ctx += RailAction.REC_STOP
                RecDisplayKind.STOPPED -> if (i.sessionActive) {
                    ctx += RailAction.CAPTURE
                    if (i.unmarked > 0) ctx += RailAction.MARK
                    if (i.keyframes > 0 && !i.paused) ctx += RailAction.RUN
                    if (i.keyframes > 0) ctx += RailAction.SHADOW
                } else ctx += RailAction.REC_START
            }
        }
        return ctx
    }

    /**
     * Top of the rail window: next to the tab (upper half: from the tab's top down; lower half:
     * ending at the tab's bottom), but always entirely between [topInset] and the bottom margin,
     * so the action footer is never pushed off a short or landscape screen.
     */
    fun railY(tabY: Int, tabH: Int, railH: Int, screenH: Int, topInset: Int, bottomMargin: Int): Int {
        val preferred = if (tabY > screenH / 2) tabY + tabH - railH else tabY
        val maxY = screenH - bottomMargin - railH
        return preferred.coerceIn(topInset, maxOf(topInset, maxY))
    }

    fun autoCollapseMs(optionsShown: Boolean) = if (optionsShown) AUTO_COLLAPSE_OPTIONS_MS else AUTO_COLLAPSE_MS

    /** Auto-collapse after a short idle time; the timer restarts on every touch inside the rail. */
    fun shouldCollapse(expanded: Boolean, lastTouch: Long, now: Long, optionsShown: Boolean): Boolean =
        expanded && now - lastTouch >= autoCollapseMs(optionsShown)

    fun snapEdge(centerX: Int, screenW: Int): Edge = if (centerX < screenW / 2) Edge.LEFT else Edge.RIGHT

    fun isTap(dx: Float, dy: Float, slopPx: Float): Boolean = dx * dx + dy * dy <= slopPx * slopPx

    fun defaultY(screenH: Int): Int = (screenH * DEFAULT_Y_FRACTION).toInt()

    /**
     * Keeps the handle on screen, below [topInset], above the bottom gesture area, and — when
     * the keyboard is up — entirely above the keyboard's top edge ([imeTop]).
     */
    fun clampY(y: Int, handleH: Int, screenH: Int, topInset: Int, bottomReserve: Int, imeTop: Int?, margin: Int = 8): Int {
        val floor = (imeTop?.let { minOf(it, screenH - bottomReserve) } ?: (screenH - bottomReserve)) - handleH - margin
        return y.coerceIn(topInset, maxOf(topInset, floor))
    }
}

/**
 * Outcome of a ready-option choice, as honest as we know it:
 * [RUNNING] = the plan was started and has not reported back (never shown as a check);
 * [EXECUTED] = the plan ran to the end; [ANSWERED] = answer-only choice, or a shadow check
 * (observe only): nothing ran on the phone; [FAILED] = rejected before running, or
 * stopped/failed/blocked/paused/expired/cancelled.
 */
enum class ResultKind { RUNNING, EXECUTED, ANSWERED, FAILED }

data class ChoiceResult(
    val optionId: String,
    /** Choice label as shown on the option. */
    val label: String,
    val kind: ResultKind,
    /** Wire status: running / executed / chosen / failed / blocked / expired / kill_switch / … */
    val status: String,
    /** One readable sentence for the rail (already translated). */
    val detail: String,
    /** Time of the tap. Compared with Finish, so a result from before Finish never revives the handle. */
    val startedAt: Long,
    /** Last change (start, or completion of the plan). The newest visible change is the one on the tab. */
    val updatedAt: Long,
    /** Shown until this time (exclusive). Unused while [kind] is RUNNING. */
    val shownUntil: Long,
    val dismissed: Boolean = false
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "option_id" to optionId, "label" to label, "kind" to kind.name, "status" to status,
        "detail" to detail, "started_at" to startedAt, "updated_at" to updatedAt,
        "shown_until" to shownUntil, "dismissed" to dismissed
    )

    companion object {
        fun fromMap(o: JObj): ChoiceResult? {
            val id = o.str("option_id").takeIf { it.isNotEmpty() } ?: return null
            val kind = ResultKind.entries.firstOrNull { it.name == o.str("kind") } ?: return null
            return ChoiceResult(id, o.str("label"), kind, o.str("status"), o.str("detail"),
                o.long("started_at", 0), o.long("updated_at", 0), o.long("shown_until", 0), o.bool("dismissed", false))
        }
    }
}

/**
 * Temporary result on the edge handle after an affirmation (pure). The rail closes after a
 * choice; the tab then shows this result for a few readable seconds and goes away afterwards
 * unless a session, recording, option or unread message still needs the handle.
 */
object ResultPolicy {
    const val SHOW_MS = 8_000L
    /** Failures stay a little longer: they need reading more than a success does. */
    const val SHOW_FAILED_MS = 12_000L
    /** Safety cap for a plan that never reports back (plan TTL is at most 10 min). */
    const val RUNNING_MAX_MS = 11 * 60_000L
    /** While the rail is open, a visible result is kept at least this long past now. */
    const val HOLD_GRACE_MS = 3_000L
    const val LABEL_MAX = 22
    const val HISTORY = 5
    const val EARLIER_SHOWN = 3

    /**
     * Shadow checks only judge the screen; nothing is tapped. They get their own statuses so a
     * "would act" verdict is never recorded or shown as executed ("Done") or as a chosen answer.
     */
    const val SHADOW_WOULD_ACT = "shadow_would_act"
    const val SHADOW_NO_ACT = "shadow_no_act"
    /** The shadow check itself could not run (no frame, no steps, panel refused): a failure. */
    const val SHADOW_ERROR = "shadow_error"

    fun shadowStatus(acting: Boolean): String = if (acting) SHADOW_WOULD_ACT else SHADOW_NO_ACT

    /** Status from OptionCenter / GestureExecutor / OptionCheck → kind. Unknown = failure, never success. */
    fun kindFor(status: String): ResultKind = when (status) {
        "running" -> ResultKind.RUNNING
        "executed", "ok" -> ResultKind.EXECUTED
        // Neutral: nothing ran on the phone (answer only, or a shadow verdict).
        "chosen", SHADOW_WOULD_ACT, SHADOW_NO_ACT -> ResultKind.ANSWERED
        else -> ResultKind.FAILED
    }

    fun showMs(kind: ResultKind): Long = if (kind == ResultKind.FAILED) SHOW_FAILED_MS else SHOW_MS

    fun glyph(kind: ResultKind): HandleGlyph = when (kind) {
        ResultKind.RUNNING -> HandleGlyph.RESULT_RUNNING
        ResultKind.EXECUTED -> HandleGlyph.RESULT_EXECUTED
        ResultKind.ANSWERED -> HandleGlyph.RESULT_ANSWERED
        ResultKind.FAILED -> HandleGlyph.RESULT_FAILED
    }

    /** Short status word key for the tab strip. */
    fun wordKey(kind: ResultKind): String = "result.${kind.name.lowercase()}"

    /** Status of a ready option that expired without a tap (no action was taken). */
    const val TIMEOUT = "timeout"

    /**
     * Word for a concrete result: a timeout reads "Timed out" instead of the generic "Not done";
     * shadow verdicts read "Would act" / "Would wait" (never "Done" or "Answered").
     */
    fun wordKey(r: ChoiceResult): String = when (r.status) {
        TIMEOUT -> "result.timeout"
        SHADOW_WOULD_ACT -> "result.shadow_would_act"
        SHADOW_NO_ACT -> "result.shadow_no_act"
        else -> wordKey(r.kind)
    }

    /** Glyph for a concrete result: shadow verdicts use the observe mark, not the answer arrow. */
    fun glyph(r: ChoiceResult): HandleGlyph =
        if (r.status == SHADOW_WOULD_ACT || r.status == SHADOW_NO_ACT) HandleGlyph.RESULT_SHADOW else glyph(r.kind)

    /**
     * Feedback for a ready option that expired untouched. Only an *executable* option (at least
     * one choice with a plan) gets a result: an answer-only question/message that times out is
     * not a failed action and stays silent, and so does one the user dismissed ("Not now").
     * [startedAt] is the option's creation time, so an option that arrived before Finish never
     * revives the handle when it expires afterwards (see [visible]).
     */
    fun timedOut(o: ReadyOption, now: Long, dismissed: Boolean, detail: String): ChoiceResult? {
        if (dismissed || o.choices.none { it.runs }) return null
        return ChoiceResult(o.id, o.question.ifBlank { o.choices.first().label }, ResultKind.FAILED, TIMEOUT, detail,
            startedAt = o.createdAt, updatedAt = now, shownUntil = now + SHOW_FAILED_MS)
    }

    fun started(optionId: String, label: String, status: String, detail: String, now: Long): ChoiceResult {
        val k = kindFor(status)
        return ChoiceResult(optionId, label, k, status, detail, now, now, if (k == ResultKind.RUNNING) 0L else now + showMs(k))
    }

    /**
     * The plan reported back. A completion is new information, so it shows again even if the
     * running state had been dismissed (Finish and Hide still win: see [visible] and the handle).
     * A "running" completion status cannot keep it running forever: it counts as a failure.
     */
    fun completed(r: ChoiceResult, status: String, detail: String, now: Long): ChoiceResult {
        if (r.kind != ResultKind.RUNNING) return r
        val k = kindFor(status).takeIf { it != ResultKind.RUNNING } ?: ResultKind.FAILED
        return r.copy(kind = k, status = status, detail = detail, updatedAt = now, shownUntil = now + showMs(k), dismissed = false)
    }

    fun visible(r: ChoiceResult?, now: Long, finishedAt: Long): Boolean {
        if (r == null || r.dismissed || r.startedAt <= finishedAt) return false
        return if (r.kind == ResultKind.RUNNING) now - r.startedAt < RUNNING_MAX_MS else now < r.shownUntil
    }

    /** The result for the tab: the most recently changed visible one. */
    fun current(history: List<ChoiceResult>, now: Long, finishedAt: Long): ChoiceResult? =
        history.filter { visible(it, now, finishedAt) }.maxByOrNull { it.updatedAt }

    /** Earlier results for the rail detail (newest first, after the last Finish, without [current]). */
    fun earlier(history: List<ChoiceResult>, current: ChoiceResult?, finishedAt: Long): List<ChoiceResult> =
        history.filter { it.startedAt > finishedAt && !(current != null && it.optionId == current.optionId && it.startedAt == current.startedAt) }
            .sortedByDescending { it.updatedAt }.take(EARLIER_SHOWN)

    /** Adds or replaces (same option + same tap) and keeps the newest [HISTORY]. */
    fun record(history: List<ChoiceResult>, r: ChoiceResult): List<ChoiceResult> =
        (listOf(r) + history.filterNot { it.optionId == r.optionId && it.startedAt == r.startedAt })
            .sortedByDescending { it.updatedAt }.take(HISTORY)

    /**
     * History loaded from disk joined with results recorded in memory before it was loaded
     * (e.g. a timeout fired before the first attach). Same option + same tap = one entry, the
     * in-memory copy wins (it is the newer state); newest first, capped at [HISTORY]. Persisted
     * entries still RUNNING never reported back across a process kill: they become a dismissed
     * "interrupted" failure and never revive the handle.
     */
    fun merge(inMemory: List<ChoiceResult>, persisted: List<ChoiceResult>): List<ChoiceResult> {
        val loaded = persisted.map {
            if (it.kind == ResultKind.RUNNING) it.copy(kind = ResultKind.FAILED, status = "interrupted", dismissed = true) else it
        }
        val seen = HashSet<Pair<String, Long>>()
        return (inMemory + loaded).filter { seen.add(it.optionId to it.startedAt) }
            .sortedByDescending { it.updatedAt }.take(HISTORY)
    }

    /** Rail open: keep a visible finished result on screen while the user reads it. */
    fun hold(r: ChoiceResult, now: Long): ChoiceResult =
        if (r.kind == ResultKind.RUNNING || r.dismissed) r else r.copy(shownUntil = maxOf(r.shownUntil, now + HOLD_GRACE_MS))

    /** "Dismiss" in the rail: every result goes off the tab (it stays in the rail history). */
    fun dismissAll(history: List<ChoiceResult>): List<ChoiceResult> = history.map { it.copy(dismissed = true) }

    /** When the handle must be re-evaluated so the result goes away on time; null = nothing pending. */
    fun nextCheckAt(r: ChoiceResult?, now: Long, finishedAt: Long): Long? {
        if (r == null || !visible(r, now, finishedAt)) return null
        return if (r.kind == ResultKind.RUNNING) r.startedAt + RUNNING_MAX_MS else r.shownUntil
    }

    fun shortLabel(label: String): String {
        val t = label.trim().replace(Regex("\\s+"), " ")
        return if (t.length <= LABEL_MAX) t else t.take(LABEL_MAX - 1).trimEnd() + "…"
    }
}

/**
 * Touch state of the collapsed tab (pure): tap = rail, long-press = escape menu, drag = move and
 * snap to the nearer edge on release. Every gesture ends exactly once; a cancelled drag (the
 * system took the touch, e.g. MIUI while the window moves) still ends as a drag so the tab is
 * snapped, clamped and saved instead of being left wherever the finger was.
 */
class HandleTouch(private val slopPx: Float) {
    enum class Out { NONE, DRAG_START, DRAG_MOVE, DRAG_END, TAP, LONG_PRESS }

    var dragging = false
        private set
    private var down = false
    private var longFired = false
    private var downX = 0f
    private var downY = 0f

    fun down(x: Float, y: Float): Out {
        down = true; dragging = false; longFired = false; downX = x; downY = y
        return Out.NONE
    }

    fun move(x: Float, y: Float): Out {
        if (!down) return Out.NONE
        if (dragging) return Out.DRAG_MOVE
        if (HandlePolicy.isTap(x - downX, y - downY, slopPx)) return Out.NONE
        dragging = true
        return Out.DRAG_START
    }

    /** The long-press timer fired: only while still pressed, not dragging, once per gesture. */
    fun longPress(): Out {
        if (!down || dragging || longFired) return Out.NONE
        longFired = true
        return Out.LONG_PRESS
    }

    fun up(x: Float, y: Float): Out {
        if (!down) return Out.NONE
        down = false
        val wasDragging = dragging
        dragging = false
        return when {
            wasDragging -> Out.DRAG_END
            longFired -> Out.NONE // the escape menu is already open; releasing must not toggle it
            HandlePolicy.isTap(x - downX, y - downY, slopPx) -> Out.TAP
            else -> Out.NONE
        }
    }

    fun cancel(): Out {
        if (!down) return Out.NONE
        down = false
        val wasDragging = dragging
        dragging = false
        return if (wasDragging) Out.DRAG_END else Out.NONE
    }

    /** Vertical offset of the finger since down (for the drag position). */
    fun dy(y: Float): Float = y - downY

    companion object {
        /**
         * Where a drag leaves the tab: edge from the release x, y clamped to the usable area.
         * The saved y ignores the keyboard (it is temporary); the shown y also stays above it.
         */
        fun release(rawX: Int, screenW: Int, y: Int, handleH: Int, screenH: Int, topInset: Int, bottomReserve: Int): Pair<Edge, Int> =
            HandlePolicy.snapEdge(rawX.coerceIn(0, maxOf(0, screenW - 1)), screenW) to
                HandlePolicy.clampY(y, handleH, screenH, topInset, bottomReserve, null)
    }
}

/**
 * Finish ends the task session, so one stray tap (a drag that started next to the rail, a tap
 * right after the long-press menu opened, a bounced double tap) must not trigger it: the first
 * tap only arms it ("Tap again to finish"), a second tap within [CONFIRM_MS] finishes. Taps in
 * the first [OPEN_GRACE_MS] after the rail opened, and a second tap faster than [MIN_GAP_MS],
 * are ignored.
 */
object FinishGuard {
    const val CONFIRM_MS = 3_000L
    const val OPEN_GRACE_MS = 400L
    const val MIN_GAP_MS = 250L

    enum class Step { IGNORED, ARMED, FINISH }

    fun tap(armedAt: Long?, railOpenedAt: Long, now: Long): Step = when {
        now - railOpenedAt < OPEN_GRACE_MS -> Step.IGNORED
        armedAt == null || now - armedAt > CONFIRM_MS -> Step.ARMED
        now - armedAt < MIN_GAP_MS -> Step.IGNORED
        else -> Step.FINISH
    }

    fun armed(armedAt: Long?, now: Long): Boolean = armedAt != null && now - armedAt <= CONFIRM_MS
}

/** Counts accessibility reconnects; more than [limit] within [windowMs] marks the handle unstable. */
class ReconnectTracker(private val windowMs: Long = HandlePolicy.RECONNECT_WINDOW_MS, private val limit: Int = HandlePolicy.RECONNECT_LIMIT) {
    private val times = ArrayDeque<Long>()
    private var wasDisconnected = false
    private var everConnected = false

    @Synchronized
    fun disconnected() { wasDisconnected = true }

    /**
     * Records a connect; returns true when the service is now considered unstable. Only a
     * connect that follows a disconnect counts as a reconnect — the first connect and duplicate
     * onServiceConnected calls for the same binding do not.
     */
    @Synchronized
    fun connected(now: Long): Boolean {
        if (everConnected && wasDisconnected) times.addLast(now)
        everConnected = true
        wasDisconnected = false
        return unstable(now)
    }

    @Synchronized
    fun unstable(now: Long): Boolean {
        while (times.isNotEmpty() && now - times.first() > windowMs) times.removeFirst()
        return times.size > limit
    }
}
