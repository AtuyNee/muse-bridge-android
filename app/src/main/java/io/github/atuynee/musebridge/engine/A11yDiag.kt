package io.github.atuynee.musebridge.engine

/**
 * Accessibility churn diagnosis (pure, no Android). One short line per *transition* (connect,
 * unbind, setting change, recording pause/resume, overlay failure, caught exception, previous
 * process exit), never per accessibility event, so writing it cannot add churn or battery drain.
 *
 * Privacy: every detail is composed by our own code from enums, counters and our own class
 * names. Screen text, field contents, tokens and other apps' package names never enter it (the
 * other enabled accessibility services are only counted). [DiagLogic.clean] strips anything
 * outside a small character set as a second guard.
 */
enum class DiagKind(val wire: String) {
    PROCESS_START("process_start"),
    /** Android's own record (API 30+) of how an earlier process of this app ended. */
    PREV_EXIT("prev_exit"),
    CONNECT("connect"),
    /** Second onServiceConnected for the same live binding: not a reconnect (generation kept). */
    CONNECT_REPEAT("connect_repeat"),
    UNBIND("unbind"),
    REBIND("rebind"),
    DESTROY("destroy"),
    DISABLE_SELF("disable_self"),
    /** Our entry in the enabled-services setting, or the global accessibility flag, changed. */
    SETTING("setting"),
    /** Only the number of *other* enabled accessibility services changed (no names). */
    OTHERS("others"),
    REC("rec"),
    OVERLAY_FAIL("overlay_fail"),
    EXCEPTION("exception"),
    CRASH("crash"),
    /** Trigger worth correlating in time (screenshot, layout snapshot, capture); rate limited. */
    ACTION("action"),
    CLEARED("cleared");

    companion object {
        fun fromWire(s: String?): DiagKind? = entries.firstOrNull { it.wire == s }
    }
}

/** Why the service went away, as far as the app itself can tell. */
enum class DisconnectCause(val wire: String) {
    /** Emergency stop called disableSelf(). */
    DISABLE_SELF("disable_self"),
    /** Our entry is gone from Android's enabled services (user toggle, MIUI force stop, settings). */
    SETTING_OFF("disabled_in_settings"),
    /**
     * The system unbound us while we were still enabled. The app cannot see who did it; known
     * candidates are a UiAutomation client (`uiautomator dump`, test tools), the accessibility
     * manager rebinding every service, or a ROM policy. Correlate with the time of the tester's actions.
     */
    UNBIND_WHILE_ENABLED("unbind_while_enabled");
}

data class DiagEntry(
    /** Wall clock (ms) — for correlating with adb/tester logs. */
    val t: Long,
    /** elapsedRealtime (ms) — monotonic, survives wall-clock changes. */
    val up: Long,
    val pid: Int,
    val gen: Int,
    val kind: DiagKind,
    val detail: String = ""
) {
    fun toMap(): Map<String, Any?> = linkedMapOf("t" to t, "up" to up, "pid" to pid, "gen" to gen, "k" to kind.wire, "d" to detail)

    fun line(time: (Long) -> String): String = "${time(t)} ${kind.wire} g$gen p$pid" + if (detail.isEmpty()) "" else " $detail"

    companion object {
        fun fromMap(o: JObj): DiagEntry? {
            val k = DiagKind.fromWire(o.strOrNull("k")) ?: return null
            return DiagEntry(o.long("t", 0), o.long("up", 0), o.int("pid", 0), o.int("gen", 0), k, DiagLogic.clean(o.str("d")))
        }
    }
}

/** Live values read at the moment a summary is built (none of them is screen content). */
data class DiagLive(
    val pid: Int,
    val processUptimeMs: Long,
    val generation: Int,
    val bound: Boolean,
    /** Our component is listed in Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES. */
    val listed: Boolean,
    /** Settings.Secure.ACCESSIBILITY_ENABLED == 1. */
    val a11yFlag: Boolean,
    /** Number of other enabled accessibility services (droidVNC etc.), never their names. */
    val others: Int,
    val rec: RecState,
    val recReason: String?,
    val batteryExempt: Boolean?,
    val backgroundRestricted: Boolean?
)

object DiagLogic {
    const val CAPACITY = 80
    const val RECENT_IN_STATUS = 12
    const val DETAIL_MAX = 120
    /** Same ACTION/EXCEPTION/OVERLAY_FAIL tag at most once per this window (no flooding). */
    const val REPEAT_WINDOW_MS = 10_000L
    /** Non-critical entries are written to disk at most this often (coalesced). */
    const val COALESCE_MS = 10_000L
    const val OWN_PREFIX = "io.github.atuynee.musebridge."

    private val allowed = Regex("[^A-Za-z0-9_ .:=+\\-/#@()<>,]")

    /** Second privacy guard: bounded length, one line, a small character set only. */
    fun clean(s: String): String = s.replace('\n', ' ').replace(allowed, "").trim().take(DETAIL_MAX)

    /** Transitions that must reach the disk at once: the process may die right after them. */
    fun critical(kind: DiagKind): Boolean = when (kind) {
        DiagKind.UNBIND, DiagKind.DESTROY, DiagKind.DISABLE_SELF, DiagKind.CRASH, DiagKind.SETTING,
        DiagKind.PREV_EXIT, DiagKind.PROCESS_START, DiagKind.CONNECT, DiagKind.CLEARED -> true
        else -> false
    }

    /** Kinds that are rate limited per tag (the first word of the detail). */
    fun limited(kind: DiagKind): Boolean = kind == DiagKind.ACTION || kind == DiagKind.EXCEPTION || kind == DiagKind.OVERLAY_FAIL

    fun tag(kind: DiagKind, detail: String): String = kind.wire + ":" + detail.substringBefore(' ')

    fun cause(disableSelfRequested: Boolean, listed: Boolean, a11yFlag: Boolean): DisconnectCause = when {
        disableSelfRequested -> DisconnectCause.DISABLE_SELF
        !listed || !a11yFlag -> DisconnectCause.SETTING_OFF
        else -> DisconnectCause.UNBIND_WHILE_ENABLED
    }

    /**
     * Exception tag without its message (messages can quote screen text): the simple class name
     * plus the first frame inside our own code, e.g. `rec_event:NullPointerException@TimelineRecorder.onEvent:171`.
     */
    fun exceptionTag(site: String, className: String, frames: List<Triple<String, String, Int>>): String {
        val simple = className.substringAfterLast('.').substringAfterLast('$').ifEmpty { "Throwable" }
        val own = frames.firstOrNull { it.first.startsWith(OWN_PREFIX) }?.let { (cls, m, line) ->
            "@" + cls.removePrefix(OWN_PREFIX).substringAfterLast('.') + "." + m + ":" + line
        }.orEmpty()
        return clean("$site:$simple$own")
    }

    /** ApplicationExitInfo.REASON_* → wire word (values are stable public API constants). */
    fun exitReason(code: Int): String = when (code) {
        1 -> "exit_self"
        2 -> "signaled"
        3 -> "low_memory"
        4 -> "crash"
        5 -> "crash_native"
        6 -> "anr"
        7 -> "initialization_failure"
        8 -> "permission_change"
        9 -> "excessive_resource_usage"
        10 -> "user_requested" // force stop (Settings / MIUI cleaner / am force-stop)
        11 -> "user_stopped"
        12 -> "dependency_died"
        13 -> "other"
        14 -> "freezer"
        15 -> "package_state_change"
        16 -> "package_updated"
        else -> "unknown"
    }

    /** Bounded ring: newest last, at most [cap]. */
    fun append(list: List<DiagEntry>, e: DiagEntry, cap: Int = CAPACITY): List<DiagEntry> =
        (list + e.copy(detail = clean(e.detail))).takeLast(cap)

    fun toLines(list: List<DiagEntry>): String = list.joinToString("") { Json.stringify(it.toMap()) + "\n" }

    fun parse(text: String, cap: Int = CAPACITY): List<DiagEntry> = text.lineSequence().filter { it.isNotBlank() }
        .mapNotNull { runCatching { DiagEntry.fromMap(Json.parseObject(it)) }.getOrNull() }.toList().takeLast(cap)

    /** Word after `key=` in a detail ("" when absent). */
    fun field(detail: String, key: String): String =
        detail.split(' ').firstOrNull { it.startsWith("$key=") }?.substringAfter('=').orEmpty()

    /**
     * Compact status block for the daemon (`status.a11y_diag`) and the Settings screen. Counts
     * cover the bounded buffer (the last [CAPACITY] transitions, across process restarts).
     */
    fun summary(list: List<DiagEntry>, live: DiagLive, time: (Long) -> String): Map<String, Any?> {
        val unbinds = list.filter { it.kind == DiagKind.UNBIND }
        val lastConnect = list.lastOrNull { it.kind == DiagKind.CONNECT }
        val lastUnbind = unbinds.lastOrNull()
        val causes = DisconnectCause.entries.associate { c -> c.wire to unbinds.count { field(it.detail, "cause") == c.wire } }
            .filterValues { it > 0 }
        val lastExit = list.lastOrNull { it.kind == DiagKind.PREV_EXIT }
        val lastExc = list.lastOrNull { it.kind == DiagKind.EXCEPTION || it.kind == DiagKind.CRASH || it.kind == DiagKind.OVERLAY_FAIL }
        val lastAction = list.lastOrNull { it.kind == DiagKind.ACTION || it.kind == DiagKind.REC }
        return linkedMapOf<String, Any?>(
            "v" to 1,
            "pid" to live.pid,
            "proc_uptime_s" to live.processUptimeMs / 1000,
            "gen" to live.generation,
            "bound" to live.bound,
            "listed" to live.listed,
            "a11y_flag" to live.a11yFlag,
            "others" to live.others,
            "rec" to live.rec.wire,
            "rec_reason" to live.recReason,
            "battery_exempt" to live.batteryExempt,
            "bg_restricted" to live.backgroundRestricted,
            "last_connect_t" to lastConnect?.t,
            "last_disconnect_t" to lastUnbind?.t,
            "last_disconnect" to lastUnbind?.let { field(it.detail, "cause").ifEmpty { null } },
            "last_gap_ms" to lastConnect?.let { field(it.detail, "gap").removeSuffix("ms").toLongOrNull() },
            "disconnects" to causes,
            "connects" to list.count { it.kind == DiagKind.CONNECT },
            "crashes" to list.count { it.kind == DiagKind.CRASH },
            "last_exit" to lastExit?.let { field(it.detail, "reason") + "@" + time(it.t) },
            "last_exception" to lastExc?.let { it.detail.substringBefore(' ') + "@" + time(it.t) },
            "last_trigger" to lastAction?.let { it.detail.substringBefore(' ') + "@" + time(it.t) },
            "recent" to list.takeLast(RECENT_IN_STATUS).map { it.line(time) }
        )
    }
}

/**
 * Per-tag rate limiter for ACTION/EXCEPTION/OVERLAY_FAIL lines. Not thread-safe on its own;
 * the adapter calls it under its lock.
 */
class DiagLimiter(private val windowMs: Long = DiagLogic.REPEAT_WINDOW_MS) {
    private val last = HashMap<String, Long>()

    fun allow(tag: String, upMs: Long): Boolean {
        val prev = last[tag]
        if (prev != null && upMs - prev < windowMs) return false
        last[tag] = upMs
        if (last.size > 64) last.keys.take(32).toList().forEach { last.remove(it) }
        return true
    }
}
