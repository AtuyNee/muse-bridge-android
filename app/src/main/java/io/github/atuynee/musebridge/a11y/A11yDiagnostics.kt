package io.github.atuynee.musebridge.a11y

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.DiagEntry
import io.github.atuynee.musebridge.engine.DiagKind
import io.github.atuynee.musebridge.engine.DiagLimiter
import io.github.atuynee.musebridge.engine.DiagLive
import io.github.atuynee.musebridge.engine.DiagLogic
import io.github.atuynee.musebridge.engine.DisconnectCause
import io.github.atuynee.musebridge.record.TimelineRecorder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Android side of the churn diagnosis ([DiagLogic] holds the rules). A bounded ring of
 * transitions in files/diag/a11y.jsonl: written at once for critical transitions (unbind,
 * setting change, crash…) and coalesced otherwise, never per accessibility event. It survives
 * process kills except for whatever happened in the last moment before a force stop, which the
 * next start recovers from Android's own exit record (API 30+) and the enabled-services setting.
 *
 * Nothing from the screen is recorded: no text, no other apps' package names (other enabled
 * accessibility services are only counted), exception messages are dropped (class + our frame).
 */
object A11yDiag {
    private const val FILE = "a11y.jsonl"
    private val lock = Any()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "mb-diag-io").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val limiter = DiagLimiter()
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Volatile private var app: Context? = null
    private var entries: List<DiagEntry> = emptyList()
    private var flushPending = false
    /** Set by the emergency stop just before disableSelf(), so the following unbind is attributed to it. */
    @Volatile private var disableSelfAt = 0L
    private var lastListed: Boolean? = null
    private var lastFlag: Boolean? = null
    private var lastOthers: Int? = null

    private val flush = Runnable { synchronized(lock) { flushPending = false }; writeAsync() }

    private fun file(ctx: Context) = File(File(ctx.filesDir, "diag").apply { mkdirs() }, FILE)

    fun time(t: Long): String = synchronized(timeFmt) { timeFmt.format(Date(t)) }

    /**
     * Once per process (idempotent): loads the ring, records the process start, Android's record
     * of how the previous process ended, installs the crash hook and watches the a11y settings.
     */
    fun init(ctx: Context) {
        if (app != null) return
        val a = ctx.applicationContext
        synchronized(lock) {
            if (app != null) return
            app = a
            entries = runCatching { DiagLogic.parse(file(a).readText()) }.getOrDefault(emptyList())
        }
        val prev = entries.lastOrNull()
        val prevState = when {
            prev == null -> "none"
            prev.pid == Process.myPid() -> "same_pid"
            entries.lastOrNull { it.pid == prev.pid && (it.kind == DiagKind.CONNECT || it.kind == DiagKind.UNBIND) }?.kind == DiagKind.CONNECT -> "connected"
            else -> "not_connected"
        }
        val s = settingsSnapshot(a)
        lastListed = s.first; lastFlag = s.second; lastOthers = s.third
        record(DiagKind.PROCESS_START, "prev=$prevState listed=${b(s.first)} flag=${b(s.second)} others=${s.third} " +
            "battery_exempt=${b(batteryExempt(a))} bg_restricted=${b(backgroundRestricted(a))} sdk=${Build.VERSION.SDK_INT}")
        recordExitReasons(a)
        installCrashHook()
        watchSettings(a)
    }

    private fun b(v: Boolean?): String = when (v) { true -> "1"; false -> "0"; null -> "?" }

    /** One transition. Thread-safe; cheap; may be dropped when rate limited (ACTION/EXCEPTION/OVERLAY_FAIL). */
    fun record(kind: DiagKind, detail: String = "") {
        if (app == null) return
        val up = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (DiagLogic.limited(kind) && !limiter.allow(DiagLogic.tag(kind, detail), up)) return
            entries = DiagLogic.append(entries, DiagEntry(System.currentTimeMillis(), up, Process.myPid(),
                MuseAccessibilityService.generation, kind, detail))
        }
        if (DiagLogic.critical(kind)) {
            synchronized(lock) { flushPending = false }
            main.removeCallbacks(flush)
            writeAsync()
        } else {
            val schedule = synchronized(lock) { if (flushPending) false else { flushPending = true; true } }
            if (schedule) main.postDelayed(flush, DiagLogic.COALESCE_MS)
        }
        if (kind != DiagKind.ACTION) BridgeHub.log("diag: ${kind.wire} $detail".trim())
    }

    /** A caught exception on a service/overlay/recording path: class + first own frame, never the message. */
    fun exception(site: String, e: Throwable) {
        record(DiagKind.EXCEPTION, tag(site, e))
    }

    private fun tag(site: String, e: Throwable): String =
        DiagLogic.exceptionTag(site, e.javaClass.name, e.stackTrace.take(30).map { Triple(it.className, it.methodName, it.lineNumber) })

    fun markDisableSelf() {
        disableSelfAt = SystemClock.elapsedRealtime()
        record(DiagKind.DISABLE_SELF, "by=emergency_stop")
    }

    /** Cause of a disconnect happening now, from what the app can observe. */
    fun causeNow(ctx: Context): DisconnectCause {
        val s = settingsSnapshot(ctx)
        val selfStop = disableSelfAt > 0 && SystemClock.elapsedRealtime() - disableSelfAt < 10_000
        return DiagLogic.cause(selfStop, s.first, s.second)
    }

    /** (our entry listed, global accessibility flag, number of other enabled services). */
    fun settingsSnapshot(ctx: Context): Triple<Boolean, Boolean, Int> {
        val raw = runCatching { Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) }.getOrNull().orEmpty()
        val me = ComponentName(ctx, MuseAccessibilityService::class.java)
        val all = raw.split(':').filter { it.isNotBlank() }.mapNotNull { ComponentName.unflattenFromString(it) }
        val listed = all.any { it == me }
        val flag = runCatching { Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 }.getOrDefault(false)
        return Triple(listed, flag, all.count { it != me })
    }

    fun batteryExempt(ctx: Context): Boolean? =
        runCatching { ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) }.getOrNull()

    fun backgroundRestricted(ctx: Context): Boolean? = if (Build.VERSION.SDK_INT >= 28)
        runCatching { ctx.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted }.getOrNull() else null

    /** Android's own exit records for this app (API 30+, no permission): proves force stop vs crash vs low memory. */
    private fun recordExitReasons(ctx: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val seen = entries.filter { it.kind == DiagKind.PREV_EXIT }.mapNotNull { DiagLogic.field(it.detail, "at").toLongOrNull() }.toSet()
        val newest = seen.maxOrNull() ?: 0L
        val exits = runCatching {
            ctx.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
        }.getOrNull().orEmpty()
        exits.filter { it.timestamp > newest && it.timestamp !in seen }.sortedBy { it.timestamp }.forEach { x ->
            // description is skipped on purpose (free text from the system).
            record(DiagKind.PREV_EXIT, "reason=${DiagLogic.exitReason(x.reason)} status=${x.status} imp=${x.importance} " +
                "dead_pid=${x.pid} at=${x.timestamp} when=${time(x.timestamp).replace(' ', '_')}")
        }
    }

    /** Exit reason of the newest recorded previous process (e.g. "user_requested"), or null. */
    fun lastExitReason(maxAgeMs: Long = 24 * 3600_000L): String? = synchronized(lock) {
        entries.lastOrNull { it.kind == DiagKind.PREV_EXIT }
            ?.takeIf { System.currentTimeMillis() - (DiagLogic.field(it.detail, "at").toLongOrNull() ?: 0L) < maxAgeMs }
            ?.let { DiagLogic.field(it.detail, "reason") }
    }

    private fun installCrashHook() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val ctx = app
                if (ctx != null) {
                    synchronized(lock) {
                        entries = DiagLogic.append(entries, DiagEntry(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
                            Process.myPid(), MuseAccessibilityService.generation, DiagKind.CRASH,
                            tag(if (t === Looper.getMainLooper().thread) "main" else "thread", e)))
                    }
                    writeNow(ctx) // synchronous: the process is about to die
                }
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun watchSettings(ctx: Context) {
        val obs = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = settingsChanged(ctx)
        }
        runCatching {
            ctx.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, obs)
            ctx.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, obs)
        }.onFailure { exception("settings_observer", it) }
    }

    /** Only real changes are recorded: our entry / the global flag (SETTING), or the count of others (OTHERS). */
    private fun settingsChanged(ctx: Context) {
        val (listed, flag, others) = settingsSnapshot(ctx)
        val selfChanged = listed != lastListed || flag != lastFlag
        val othersChanged = others != lastOthers
        val ourBound = MuseAccessibilityService.instance != null
        if (selfChanged) {
            record(DiagKind.SETTING, "listed=${b(lastListed)}>${b(listed)} flag=${b(lastFlag)}>${b(flag)} others=$others bound=${b(ourBound)}")
        } else if (othersChanged) {
            record(DiagKind.OTHERS, "others=${lastOthers ?: "?"}>$others listed=${b(listed)} bound=${b(ourBound)}")
        }
        lastListed = listed; lastFlag = flag; lastOthers = others
        // The user (or the system) removed us while a recording waits for the service: stop it now.
        if (selfChanged && (!listed || !flag)) TimelineRecorder.onAccessibilityDisabled(ctx)
    }

    private fun writeAsync() {
        val ctx = app ?: return
        io.execute { writeNow(ctx) }
    }

    private fun writeNow(ctx: Context) {
        val text = synchronized(lock) { DiagLogic.toLines(entries) }
        runCatching {
            val f = file(ctx)
            val tmp = File(f.parentFile, "$FILE.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
        }
    }

    fun live(ctx: Context): DiagLive {
        val s = settingsSnapshot(ctx)
        val upNow = SystemClock.elapsedRealtime()
        return DiagLive(
            pid = Process.myPid(),
            processUptimeMs = (upNow - Process.getStartElapsedRealtime()).coerceAtLeast(0),
            generation = MuseAccessibilityService.generation,
            bound = MuseAccessibilityService.instance != null,
            listed = s.first, a11yFlag = s.second, others = s.third,
            rec = TimelineRecorder.state, recReason = TimelineRecorder.display(ctx).wireReason,
            batteryExempt = batteryExempt(ctx), backgroundRestricted = backgroundRestricted(ctx)
        )
    }

    /** Compact block for daemon `status.a11y_diag` (no screen data, no other packages). */
    fun summary(ctx: Context): Map<String, Any?> {
        init(ctx)
        val list = synchronized(lock) { entries }
        return DiagLogic.summary(list, live(ctx), ::time)
    }

    /** Lines for the Settings screen / copy button, newest last. */
    fun lines(n: Int = DiagLogic.CAPACITY): List<String> = synchronized(lock) { entries.takeLast(n) }.map { it.line(::time) }

    /** Plain-text report the user can copy (same content as the daemon block). */
    fun report(ctx: Context): String {
        val s = summary(ctx)
        val head = s.filterKeys { it != "recent" }.entries.joinToString("\n") { (k, v) -> "$k=$v" }
        return "Muse Bridge accessibility diagnosis\n$head\n--\n" + lines().joinToString("\n")
    }

    /** Starts a fresh test run: the ring is emptied (one CLEARED marker stays). */
    fun clear(ctx: Context) {
        init(ctx)
        synchronized(lock) { entries = emptyList() }
        record(DiagKind.CLEARED, "by=user")
    }
}
