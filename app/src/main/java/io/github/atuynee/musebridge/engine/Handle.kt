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

enum class HandleMode { GONE, NORMAL, DIMMED }

/** Compact state shown on the collapsed tab. */
enum class HandleGlyph { IDLE, OPTIONS, RECORDING, REC_PAUSED, PAUSED, BLOCKED, UNSTABLE }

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
    val unmarked: Int = 0
)

data class HandleView(
    val mode: HandleMode,
    val glyph: HandleGlyph,
    val badge: Int,
    /** Something new arrived since the rail was last opened: pulse orange, never auto-open. */
    val pulse: Boolean,
    val canExpand: Boolean,
    /** Keyboard is up: stay collapsed and sit above it. */
    val avoidIme: Boolean
) {
    companion object {
        val GONE = HandleView(HandleMode.GONE, HandleGlyph.IDLE, 0, pulse = false, canExpand = false, avoidIme = false)
    }
}

object HandlePolicy {
    const val SIZE_W_DP = 40
    const val SIZE_H_DP = 72
    const val AUTO_COLLAPSE_MS = 6_000L
    const val AUTO_COLLAPSE_OPTIONS_MS = 12_000L
    const val HIDE_MS = 5 * 60_000L
    const val RECONNECT_WINDOW_MS = 120_000L
    const val RECONNECT_LIMIT = 3
    const val MAX_CONTEXT_ACTIONS = 4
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
        return (i.readyOptions > 0 || i.unread > 0) && i.newestIncomingAt > i.finishedAt
    }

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
        val glyph = when {
            i.unstable -> HandleGlyph.UNSTABLE
            i.paused -> HandleGlyph.PAUSED
            i.rec == RecState.RECORDING -> HandleGlyph.RECORDING
            i.rec == RecState.PAUSED -> HandleGlyph.REC_PAUSED
            i.readyOptions > 0 -> HandleGlyph.OPTIONS
            mode == HandleMode.DIMMED -> HandleGlyph.BLOCKED
            else -> HandleGlyph.IDLE
        }
        val badge = (i.unread + i.readyOptions).coerceAtMost(99)
        return HandleView(mode, glyph, badge, pulse = badge > 0 && i.newestIncomingAt > i.lastExpandedAt,
            canExpand = !ime, avoidIme = ime)
    }

    /**
     * Rail entries for the current state. [escapeOnly] = long-press menu. Recording and
     * automation are never offered over an app that is not allowlisted. FINISH is always last.
     */
    fun railActions(i: HandleInputs, escapeOnly: Boolean = false): List<RailAction> {
        val v = view(i)
        if (v.mode == HandleMode.GONE) return emptyList()
        if (escapeOnly) {
            return listOf(if (i.paused) RailAction.RESUME_AUTOMATION else RailAction.PAUSE_AUTOMATION, RailAction.HIDE, RailAction.FINISH)
        }
        val ctx = mutableListOf<RailAction>()
        if (v.mode == HandleMode.DIMMED) {
            ctx += RailAction.ALLOW_APP
            if (i.rec == RecState.RECORDING) ctx += RailAction.REC_PAUSE
            if (i.rec != RecState.OFF) ctx += RailAction.REC_STOP
        } else {
            if (i.paused) ctx += RailAction.RESUME_AUTOMATION
            when (i.rec) {
                RecState.RECORDING -> { ctx += RailAction.REC_PAUSE; ctx += RailAction.REC_STOP }
                RecState.PAUSED -> { ctx += RailAction.REC_RESUME; ctx += RailAction.REC_STOP }
                RecState.OFF -> if (i.sessionActive) {
                    ctx += RailAction.CAPTURE
                    if (i.unmarked > 0) ctx += RailAction.MARK
                    if (i.keyframes > 0 && !i.paused) ctx += RailAction.RUN
                    if (i.keyframes > 0) ctx += RailAction.SHADOW
                } else ctx += RailAction.REC_START
            }
        }
        // Messages always stay reachable; the other tools are capped so the rail stays short.
        return ctx.take(MAX_CONTEXT_ACTIONS - 1) + RailAction.MESSAGES + RailAction.HIDE + RailAction.FINISH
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

/** Counts accessibility reconnects; more than [limit] within [windowMs] marks the handle unstable. */
class ReconnectTracker(private val windowMs: Long = HandlePolicy.RECONNECT_WINDOW_MS, private val limit: Int = HandlePolicy.RECONNECT_LIMIT) {
    private val times = ArrayDeque<Long>()

    /** Records a connect; returns true when the service is now considered unstable. */
    @Synchronized
    fun connected(now: Long): Boolean {
        times.addLast(now)
        return unstable(now)
    }

    @Synchronized
    fun unstable(now: Long): Boolean {
        while (times.isNotEmpty() && now - times.first() > windowMs) times.removeFirst()
        return times.size > limit
    }
}
