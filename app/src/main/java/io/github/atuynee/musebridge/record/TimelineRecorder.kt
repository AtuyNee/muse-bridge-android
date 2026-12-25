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
import io.github.atuynee.musebridge.a11y.HandleController
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.a11y.TreeSerializer
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.FrameGate
import io.github.atuynee.musebridge.engine.FgKind
import io.github.atuynee.musebridge.engine.HandlePolicy
import io.github.atuynee.musebridge.engine.NRect
import io.github.atuynee.musebridge.engine.RawEvent
import io.github.atuynee.musebridge.engine.RecEnv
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
 */
object TimelineRecorder {
    private val main = Handler(Looper.getMainLooper())
    private val logic = RecorderLogic()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile var state: RecState = RecState.OFF
        private set
    @Volatile var current: Recording? = null
        private set
    private var store: TimelineStore? = null
    private var snapshotPending = false
    private var lastFrameGate: FrameGate? = null
    private val durationCap = Runnable { MuseAccessibilityService.instance?.let { stop(it, "max_duration") } }

    // merged scroll
    private var scrollPkg: String? = null
    private var scrollDx = 0
    private var scrollDy = 0
    private var scrollBounds: NRect? = null
    private var scrollAt = 0L
    private val flushScroll = Runnable { emitScroll() }

    val events: Int get() = logic.events
    val frames: Int get() = logic.frames

    fun addListener(l: () -> Unit) { if (l !in listeners) listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun changed() {
        main.post {
            listeners.forEach { runCatching { it() } }
            HandleController.refresh()
        }
        BridgeHub.changed()
    }

    /** Starts recording (the explicit local consent). Returns an error text or null. */
    fun start(ctx: Context, localFrames: Boolean): String? {
        val svc = MuseAccessibilityService.instance ?: return tr("rec.need_a11y")
        val st = BridgeSettings(ctx)
        if (st.killSwitch) return tr("session.block_kill")
        if (state != RecState.OFF) return null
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
        lastFrameGate = null
        svc.setRecordingEvents(true)
        main.removeCallbacks(durationCap)
        main.postDelayed(durationCap, logic.caps.maxDurationMs)
        BridgeHub.log("timeline recording ${rec.id} started (allowlisted apps only; keyframes ${if (rec.localFrames) "on, stored on this phone" else "off"})")
        changed()
        scheduleSnapshot(svc)
        return null
    }

    fun pause(ctx: Context, reason: String = "user") {
        if (state != RecState.RECORDING) return
        emitScroll()
        logic.pause(System.currentTimeMillis(), reason)?.let { persist(listOf(it)) }
        state = logic.state
        BridgeHub.log("timeline recording paused ($reason)")
        changed()
    }

    fun resume(ctx: Context) {
        if (state != RecState.PAUSED) return
        val st = BridgeSettings(ctx)
        if (st.killSwitch) return
        logic.resume()
        state = logic.state
        BridgeHub.log("timeline recording resumed")
        changed()
        MuseAccessibilityService.instance?.let { scheduleSnapshot(it) }
    }

    fun stop(ctx: Context, reason: String = "user") {
        if (state == RecState.OFF) return
        emitScroll()
        logic.stop()
        state = RecState.OFF
        main.removeCallbacks(durationCap)
        val r = current?.copy(endedAt = System.currentTimeMillis(), events = logic.events, frames = logic.frames,
            apps = logic.appsSeen, stopReason = reason)
        if (r != null) {
            (store ?: TimelineStore(ctx)).saveNow(r)
            current = r
        }
        MuseAccessibilityService.instance?.setRecordingEvents(false)
        BridgeHub.log("timeline recording stopped ($reason): ${logic.events} events, ${logic.frames} keyframes")
        changed()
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
