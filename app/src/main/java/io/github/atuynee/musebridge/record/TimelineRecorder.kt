package io.github.atuynee.musebridge.record

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.atuynee.musebridge.a11y.A11yDiag
import io.github.atuynee.musebridge.a11y.HandleController
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.a11y.TreeSerializer
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.DiagKind
import io.github.atuynee.musebridge.engine.FrameGate
import io.github.atuynee.musebridge.engine.RecChurn
import io.github.atuynee.musebridge.engine.FgKind
import io.github.atuynee.musebridge.engine.HandlePolicy
import io.github.atuynee.musebridge.engine.NRect
import io.github.atuynee.musebridge.engine.RawEvent
import io.github.atuynee.musebridge.engine.RecEnv
import io.github.atuynee.musebridge.engine.RecDisplay
import io.github.atuynee.musebridge.engine.RecDisplayPolicy
import io.github.atuynee.musebridge.engine.RecState
import io.github.atuynee.musebridge.engine.RecorderLogic
import io.github.atuynee.musebridge.engine.Recording
import io.github.atuynee.musebridge.engine.TlEvent
import io.github.atuynee.musebridge.engine.TlKind
import io.github.atuynee.musebridge.engine.tr
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Android adapter of the timeline recorder ([RecorderLogic] holds every rule). Records only
 * while the user explicitly recorded, only allowlisted foreground apps.
 *
 * Event types (click, scroll, text changed, content changed) are declared *statically* in
 * accessibility_service_config.xml and stay registered at all times: changing serviceInfo at
 * record start/stop made MIUI unbind/rebind the service. Outside a recording the service drops
 * them at once ([MuseAccessibilityService.onAccessibilityEvent] does not call [onEvent]); the
 * contents of editable and password fields are never read, even while recording. The honest
 * cost: the system still delivers those events to the process (IPC wake-ups, a little battery)
 * whenever any app changes its screen, recording or not.
 *
 * Bounded by design: scrolls are merged, layout snapshots are debounced (500 ms) and
 * deduplicated, keyframes are rate-limited (1.5 s), deduplicated by dHash and capped (120);
 * a recording stops by itself after 10 minutes or 2000 events.
 *
 * Accessibility churn ([RecChurn]): a disconnect while the service is still enabled pauses the
 * recording (gap "accessibility_restarting") and a reconnect within 90 s resumes it; turned off,
 * kill switch, the cap or a longer absence stop it. A process death ends it (closed as
 * "process_ended" on the next start) — the in-memory recording never claims to have continued.
 */
object TimelineRecorder {
    private val main = Handler(Looper.getMainLooper())
    private val logic = RecorderLogic()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile var state: RecState = RecState.OFF
        private set
    @Volatile var current: Recording? = null
        private set
    /** Why the recorder itself is paused: "user" or [RecChurn.REASON_RESTARTING]; null unless PAUSED.
     *  Automation pause does not pause the recorder; it is reported via [display] instead. */
    @Volatile var pauseReason: String? = null
        private set
    /** The pause came from a service disconnect (resumes by itself), not from the user. */
    @Volatile var autoPaused = false
        private set
    /** When the service went away while recording or paused (0 = it is here). */
    @Volatile private var goneAt = 0L
    private var appCtx: Context? = null
    private var store: TimelineStore? = null
    private var snapshotPending = false
    private var lastFrameGate: FrameGate? = null
    // Not tied to the service: the cap must also fire while the service is away.
    private val durationCap = Runnable { appCtx?.let { stop(it, RecChurn.STOP_CAP) } }
    private val offTimer = Runnable {
        val ctx = appCtx ?: return@Runnable
        if (RecChurn.timedOut(state, MuseAccessibilityService.instance != null, goneAt, System.currentTimeMillis())) {
            stop(ctx, RecChurn.STOP_TIMEOUT)
        }
    }
    @Volatile private var recovered = false

    // merged scroll
    private var scrollPkg: String? = null
    private var scrollDx = 0
    private var scrollDy = 0
    private var scrollBounds: NRect? = null
    private var scrollAt = 0L
    private val flushScroll = Runnable { emitScroll() }

    val events: Int get() = logic.events
    val frames: Int get() = logic.frames
    /** The accessibility service went away while a recording was running or paused. */
    val serviceAway: Boolean get() = goneAt > 0

    /** The one honest recording label every surface (home, timeline, rail, notification,
     *  daemon status, diagnosis) derives from; see [RecDisplayPolicy]. */
    fun display(ctx: Context): RecDisplay {
        val st = BridgeSettings(ctx)
        return RecDisplayPolicy.of(state, pauseReason, autoPaused, serviceAway, st.paused, st.killSwitch)
    }

    /** Automation pause/resume changed what the recording means: refresh every listener. */
    fun envChanged() = changed()

    fun addListener(l: () -> Unit) { if (l !in listeners) listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        main.post {
            listeners.forEach { runCatching { it() } }
            HandleController.refresh()
        }
        BridgeHub.changed()
    }

    /** Daemon status (accessibility + recording state + diagnosis) after a recording transition. */
    private fun pushStatus(ctx: Context) {
        runCatching { BridgeHub.send(io.github.atuynee.musebridge.bridge.Safety.statusMsg(ctx.applicationContext)) }
    }

    private fun diag(detail: String) = A11yDiag.record(DiagKind.REC, detail)

    /**
     * Once per process: a stored recording that never got an end time was running when an
     * earlier process died. It is closed as interrupted ([RecChurn.STOP_PROCESS]), never shown
     * as still recording.
     */
    fun recoverInterrupted(ctx: Context) {
        if (recovered) return
        recovered = true
        val app = ctx.applicationContext
        TimelineStore.io.execute {
            runCatching {
                val s = TimelineStore(app)
                for (r in s.list()) {
                    if (!RecChurn.interrupted(r, current?.id)) continue
                    val evs = s.events(r.id)
                    s.save(r.copy(endedAt = RecChurn.interruptedEnd(r, evs.lastOrNull()?.t), events = evs.size,
                        stopReason = RecChurn.STOP_PROCESS))
                    A11yDiag.record(DiagKind.REC, "rec_interrupted events=${evs.size}")
                }
            }.onFailure { A11yDiag.exception("rec_recover", it) }
        }
    }

    /** Starts recording (the explicit local consent). Returns an error text or null. */
    fun start(ctx: Context, localFrames: Boolean): String? {
        val svc = MuseAccessibilityService.instance ?: return tr("rec.need_a11y")
        val st = BridgeSettings(ctx)
        if (st.killSwitch) return tr("session.block_kill")
        if (state != RecState.OFF) return null
        appCtx = ctx.applicationContext
        recoverInterrupted(ctx)
        val now = System.currentTimeMillis()
        val s = TimelineStore(ctx)
        val purged = s.purge(now)
        if (purged > 0) BridgeHub.log("timeline: deleted $purged recording(s) older than 7 days (not made into a task)")
        val name = tr("rec.default_name", SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date(now)))
        val rec = Recording(TimelineStore.newId(now), name, now, localFrames = localFrames && ScreenGrabber.supported)
        s.saveNow(rec)
        logic.start(now)
        store = s
        current = rec
        state = RecState.RECORDING
        pauseReason = null
        autoPaused = false
        goneAt = 0L
        lastFrameGate = null
        svc.setRecordingEvents(true)
        main.removeCallbacks(durationCap)
        main.removeCallbacks(offTimer)
        main.postDelayed(durationCap, logic.caps.maxDurationMs)
        BridgeHub.log("timeline recording ${rec.id} started (allowlisted apps only; keyframes ${if (rec.localFrames) "on, stored on this phone" else "off"})")
        diag("rec_start frames=${if (rec.localFrames) 1 else 0}")
        changed()
        pushStatus(ctx)
        scheduleSnapshot(svc)
        return null
    }

    fun pause(ctx: Context, reason: String = "user") {
        if (state != RecState.RECORDING) return
        emitScroll()
        logic.pause(System.currentTimeMillis(), reason)?.let { persist(listOf(it)) }
        state = logic.state
        pauseReason = reason
        autoPaused = false
        BridgeHub.log("timeline recording paused ($reason)")
        diag("rec_pause reason=$reason")
        changed()
        pushStatus(ctx)
    }

    /** Resumes a paused recording. Returns an error text (nothing changed) or null. */
    fun resume(ctx: Context): String? {
        if (state != RecState.PAUSED) return null
        val st = BridgeSettings(ctx)
        if (st.killSwitch) return tr("session.block_kill")
        // Without the service nothing can be recorded: stay paused instead of pretending.
        if (MuseAccessibilityService.instance == null) return tr("rec.need_a11y")
        logic.resume()
        state = logic.state
        pauseReason = null
        autoPaused = false
        goneAt = 0L
        main.removeCallbacks(offTimer)
        BridgeHub.log("timeline recording resumed")
        diag("rec_resume by=user")
        changed()
        pushStatus(ctx)
        MuseAccessibilityService.instance?.let { scheduleSnapshot(it) }
        return null
    }

    /**
     * The accessibility service disconnected. [listed] = it is still enabled in Android settings
     * (then this is most likely a short system restart, see [RecChurn]).
     */
    fun onServiceGone(ctx: Context, listed: Boolean) {
        appCtx = ctx.applicationContext
        when (RecChurn.onGone(state, listed, BridgeSettings(ctx).killSwitch)) {
            RecChurn.OnGone.NOTHING -> return
            RecChurn.OnGone.STOP_KILL -> { stop(ctx, RecChurn.STOP_KILL); return }
            RecChurn.OnGone.STOP_OFF -> { stop(ctx, RecChurn.STOP_OFF); return }
            RecChurn.OnGone.PAUSE_AUTO -> {
                main.removeCallbacks(flushScroll)
                scrollPkg = null // no service to classify it any more; dropped, not invented
                logic.pause(System.currentTimeMillis(), RecChurn.REASON_RESTARTING)?.let { persist(listOf(it)) }
                state = logic.state
                pauseReason = RecChurn.REASON_RESTARTING
                autoPaused = true
                BridgeHub.log("timeline recording paused: accessibility restarting (resumes if back within ${RecChurn.RESUME_WINDOW_MS / 1000} s)")
                diag("rec_pause_auto reason=${RecChurn.REASON_RESTARTING}")
            }
            RecChurn.OnGone.KEEP_PAUSED -> BridgeHub.log("timeline recording stays paused; accessibility restarting")
        }
        goneAt = System.currentTimeMillis()
        // Persist the counters now: a process kill during the gap still shows the right size.
        current?.let { store?.save(it.copy(events = logic.events, frames = logic.frames, apps = logic.appsSeen)) }
        main.removeCallbacks(offTimer)
        main.postDelayed(offTimer, RecChurn.RESUME_WINDOW_MS + 500)
        changed()
    }

    /** The service connected again: resume an automatically paused recording if every gate still holds. */
    fun onServiceBack(svc: MuseAccessibilityService) {
        appCtx = svc.applicationContext
        recoverInterrupted(svc)
        val now = System.currentTimeMillis()
        val gap = if (goneAt > 0) now - goneAt else -1
        when (RecChurn.onBack(state, autoPaused, goneAt, now, BridgeSettings(svc).killSwitch, logic.startedAt, logic.caps.maxDurationMs)) {
            RecChurn.OnBack.NOTHING -> return
            RecChurn.OnBack.STOP_KILL -> stop(svc, RecChurn.STOP_KILL)
            RecChurn.OnBack.STOP_CAP -> stop(svc, RecChurn.STOP_CAP)
            RecChurn.OnBack.STOP_TIMEOUT -> stop(svc, RecChurn.STOP_TIMEOUT)
            RecChurn.OnBack.STAY_PAUSED -> {
                goneAt = 0L
                main.removeCallbacks(offTimer)
                BridgeHub.log("accessibility back; recording stays paused (${pauseReason ?: "user"})")
                changed()
            }
            RecChurn.OnBack.RESUME -> {
                goneAt = 0L
                main.removeCallbacks(offTimer)
                logic.resume()
                state = logic.state
                pauseReason = null
                autoPaused = false
                BridgeHub.log("timeline recording resumed after an accessibility restart (${gap / 1000} s gap)")
                diag("rec_resume by=reconnect gap=${gap}ms")
                changed()
                scheduleSnapshot(svc)
            }
        }
    }

    /** Our entry left Android's enabled services (user turned it off, MIUI force stop): stop for good. */
    fun onAccessibilityDisabled(ctx: Context) {
        if (state == RecState.OFF) return
        stop(ctx, RecChurn.STOP_OFF)
    }

    fun stop(ctx: Context, reason: String = "user") {
        if (state == RecState.OFF) return
        emitScroll()
        logic.stop()
        state = RecState.OFF
        pauseReason = null
        autoPaused = false
        goneAt = 0L
        main.removeCallbacks(durationCap)
        main.removeCallbacks(offTimer)
        val r = current?.copy(endedAt = System.currentTimeMillis(), events = logic.events, frames = logic.frames,
            apps = logic.appsSeen, stopReason = reason)
        if (r != null) {
            (store ?: TimelineStore(ctx)).saveNow(r)
            current = r
        }
        MuseAccessibilityService.instance?.setRecordingEvents(false)
        BridgeHub.log("timeline recording stopped ($reason): ${logic.events} events, ${logic.frames} keyframes")
        diag("rec_stop reason=${reason.replace(' ', '_')} events=${logic.events}")
        changed()
        pushStatus(ctx)
    }

    private fun persist(evs: List<TlEvent>) {
        val id = current?.id ?: return
        if (evs.isEmpty()) return
        (store ?: return).append(id, evs)
        // Keep the meta counters roughly current so a process kill still shows the size.
        if (logic.events % 25 == 0) current?.let { store?.save(it.copy(events = logic.events, frames = logic.frames, apps = logic.appsSeen)) }
    }

    private fun env(svc: MuseAccessibilityService, pkg: String?): RecEnv {
        val st = BridgeSettings(svc)
        val fg = HandlePolicy.classify(pkg, svc.packageName, st.isPackageAllowed(pkg, svc.packageName), HandleController.imePackages(svc))
        return RecEnv(st.paused, st.killSwitch, fg)
    }

    /** Called by the accessibility service for every event; returns at once unless recording. */
    fun onEvent(svc: MuseAccessibilityService, e: AccessibilityEvent) {
        if (state != RecState.RECORDING) return
        val pkg = e.packageName?.toString() ?: return
        val now = System.currentTimeMillis()
        val env = env(svc, pkg)
        if (env.killSwitch) { stop(svc, "emergency_stop"); return }
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (env.fg == FgKind.ALLOWED) mergeScroll(svc, pkg, e, now) else persist(logic.accept(RawEvent(TlKind.SCROLL, pkg, now), env))
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                emitScroll()
                val src = e.source
                val password = e.isPassword || src?.isPassword == true
                val editable = src?.isEditable == true
                // Text of editable/password nodes is what the user typed: never read it.
                val text = if (password || editable) null else nodeText(src) ?: e.text?.joinToString(" ")?.takeIf { it.isNotBlank() }
                persist(logic.accept(RawEvent(TlKind.CLICK, pkg, now, text, bounds(svc, src), isPassword = password, isEditable = editable), env))
                scheduleSnapshot(svc)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val src = e.source
                // Metadata only: which field (view id), never the text, never password fields.
                persist(logic.accept(RawEvent(TlKind.EDIT, pkg, now, null, bounds(svc, src),
                    isPassword = e.isPassword || src?.isPassword == true, isEditable = true, viewId = src?.viewIdResourceName), env))
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                emitScroll()
                persist(logic.accept(RawEvent(TlKind.WINDOW, pkg, now, e.className?.toString()?.substringAfterLast('.')), env))
                scheduleSnapshot(svc)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (env.fg == FgKind.ALLOWED) scheduleSnapshot(svc)
        }
        logic.overCaps(now)?.let { stop(svc, it) }
    }

    private fun nodeText(n: AccessibilityNodeInfo?): String? {
        n ?: return null
        return (n.text ?: n.contentDescription)?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun bounds(svc: MuseAccessibilityService, n: AccessibilityNodeInfo?): NRect? {
        n ?: return null
        val r = Rect()
        n.getBoundsInScreen(r)
        if (r.isEmpty) return null
        val (w, h) = svc.screenSize()
        return TreeSerializer.norm(r, w, h)
    }

    private fun mergeScroll(svc: MuseAccessibilityService, pkg: String, e: AccessibilityEvent, now: Long) {
        val dx = if (Build.VERSION.SDK_INT >= 28) e.scrollDeltaX else 0
        val dy = if (Build.VERSION.SDK_INT >= 28) e.scrollDeltaY else (e.toIndex - e.fromIndex).coerceIn(-1, 1)
        if (scrollPkg != null && (scrollPkg != pkg || now - scrollAt > 1500)) emitScroll()
        if (scrollPkg == null) { scrollPkg = pkg; scrollDx = 0; scrollDy = 0; scrollBounds = bounds(svc, e.source) }
        scrollDx += dx
        scrollDy += dy
        scrollAt = now
        main.removeCallbacks(flushScroll)
        main.postDelayed(flushScroll, 400)
    }

    private fun emitScroll() {
        main.removeCallbacks(flushScroll)
        val pkg = scrollPkg ?: return
        scrollPkg = null
        val svc = MuseAccessibilityService.instance ?: return
        persist(logic.accept(RawEvent(TlKind.SCROLL, pkg, scrollAt, null, scrollBounds, scrollDx, scrollDy), env(svc, pkg)))
        scheduleSnapshot(svc)
    }

    private fun scheduleSnapshot(svc: MuseAccessibilityService) {
        if (snapshotPending || state != RecState.RECORDING) return
        snapshotPending = true
        main.postDelayed({ snapshotPending = false; takeSnapshot(svc) }, 500)
    }

    private fun takeSnapshot(svc: MuseAccessibilityService) {
        if (state != RecState.RECORDING || MuseAccessibilityService.instance !== svc) return
        val root = svc.rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        val env = env(svc, pkg)
        if (env.fg != FgKind.ALLOWED) return
        val (w, h) = svc.screenSize()
        val texts = TreeSerializer.textNodes(root, w, h, skipEditable = true).map { it.text }
        val ev = logic.snapshot(System.currentTimeMillis(), pkg, texts, env) ?: return
        persist(listOf(ev))
        maybeFrame(svc, pkg, env)
    }

    /** One keyframe after a meaningful (new-signature) layout change, if every gate allows it. */
    private fun maybeFrame(svc: MuseAccessibilityService, pkg: String, env: RecEnv) {
        val rec = current ?: return
        val now = System.currentTimeMillis()
        val gate = logic.frameGate(now, env, rec.localFrames, svc.passwordFieldOnScreen(), ScreenGrabber.supported)
        if (gate != FrameGate.OK) {
            if (gate != lastFrameGate && gate != FrameGate.RATE_LIMITED && gate != FrameGate.DISABLED) BridgeHub.log("timeline keyframe skipped: ${gate.name.lowercase()}")
            lastFrameGate = gate
            return
        }
        lastFrameGate = gate
        logic.frameAttempted(now)
        HandleController.hiddenWhile { done ->
            ScreenGrabber.capture(svc) { bmp, _ ->
                done()
                if (bmp == null) return@capture
                // Re-check after the capture: same app, still allowed, no password field, still recording.
                val fgNow = svc.foregroundPackage()
                val envNow = env(svc, fgNow)
                if (state != RecState.RECORDING || fgNow != pkg || envNow.fg != FgKind.ALLOWED || envNow.paused || svc.passwordFieldOnScreen()) {
                    bmp.recycle()
                    return@capture
                }
                val hash = RecorderLogic.dHash(gray9x8(bmp))
                val name = "f_${System.currentTimeMillis()}.jpg"
                val ev = logic.acceptFrame(System.currentTimeMillis(), pkg, hash, name)
                if (ev == null) { bmp.recycle(); return@capture }
                val file = (store ?: run { bmp.recycle(); return@capture }).frameFile(rec.id, name)
                TimelineStore.io.execute {
                    try {
                        val scale = minOf(1f, FRAME_WIDTH.toFloat() / bmp.width)
                        val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, FRAME_WIDTH, (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
                        FileOutputStream(file).use { out.compress(Bitmap.CompressFormat.JPEG, 70, it) }
                        if (out !== bmp) out.recycle()
                    } catch (_: Exception) {
                    } finally {
                        bmp.recycle()
                    }
                }
                persist(listOf(ev))
            }
        }
    }

    private fun gray9x8(bmp: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(bmp, 9, 8, true)
        val out = IntArray(72)
        for (y in 0 until 8) for (x in 0 until 9) {
            val c = small.getPixel(x, y)
            out[y * 9 + x] = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        if (small !== bmp) small.recycle()
        return out
    }

    private const val FRAME_WIDTH = 540
}
