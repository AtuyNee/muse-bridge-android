package io.github.atuynee.musebridge.teach

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import io.github.atuynee.musebridge.a11y.FloatingPanel
import io.github.atuynee.musebridge.a11y.LiveObserver
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.OverlayHost
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.a11y.TreeSerializer
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.Action
import io.github.atuynee.musebridge.engine.ConditionTracker
import io.github.atuynee.musebridge.engine.Instruction
import io.github.atuynee.musebridge.engine.NRect
import io.github.atuynee.musebridge.engine.Polygon
import io.github.atuynee.musebridge.engine.RecordedTexts
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.TextNode
import io.github.atuynee.musebridge.engine.WaitCondition
import io.github.atuynee.musebridge.engine.WaitStatus
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.engine.uiLabel
import io.github.atuynee.musebridge.storyboard.BitmapUtil
import io.github.atuynee.musebridge.storyboard.StoryboardStore

/**
 * Teach mode. A transparent full-screen accessibility overlay captures the user's tap / swipe /
 * hold, records context (crop around the touch, nearest accessibility text, frame before and
 * after, bounded screen texts before and after — never password fields), then makes itself untouchable and replays the same gesture to the app underneath.
 * Each input becomes a storyboard step with pre/post conditions; the observed time until the
 * screen settles is stored to learn wait bounds.
 */
class TeachSession(
    private val svc: MuseAccessibilityService,
    private val storyboardId: String,
    private val store: StoryboardStore,
    private val onEnded: (Int) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val panel = FloatingPanel(svc)
    private val catcher = CatcherView()
    private val catcherLp = OverlayHost.fullScreenParams(touchable = true)
    private val observer = LiveObserver(svc)
    private val settings = io.github.atuynee.musebridge.bridge.BridgeSettings(svc)
    private var lastFrame: Bitmap? = null
    private var busy = false
    private var capturing = true
    private var steps = 0
    private var active = false

    private class Sample(val x: Float, val y: Float, val t: Long)
    private val samples = mutableListOf<Sample>()

    fun start(): Boolean {
        if (!svc.overlays.add(catcher, catcherLp)) return false
        panel.setTitle(tr("teach.rec_title"))
        refreshPanel(tr("teach.rec_intro"))
        if (!panel.show()) {
            svc.overlays.remove(catcher)
            return false
        }
        active = true
        grabFrame { lastFrame = it }
        return true
    }

    fun stop() {
        if (!active) return
        active = false
        svc.overlays.remove(catcher)
        panel.hide()
        if (svc.teach === this) svc.teach = null
        BridgeHub.log("teach mode ended: $steps steps")
        onEnded(steps)
    }

    private fun refreshPanel(msg: String) {
        panel.setMessage(tr("teach.panel_state", steps, if (capturing) tr("teach.capturing") else tr("teach.paused_pass"), msg))
        val stopLabel = tr("teach.stop_teach")
        panel.setButtons(
            (if (capturing) tr("teach.pause_capture") else tr("teach.resume_capture")) to {
                capturing = !capturing
                setTouchable(capturing)
                if (capturing) {
                    // The screen changed while touches passed through: the old frame is stale.
                    lastFrame = null
                    grabFrame { lastFrame = it }
                }
                refreshPanel(if (capturing) tr("teach.capturing_again") else tr("teach.not_recording"))
            },
            stopLabel to { stop() },
            quiet = setOf(stopLabel)
        )
    }

    private fun setTouchable(t: Boolean) {
        catcherLp.flags = if (t) catcherLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else catcherLp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        svc.overlays.update(catcher, catcherLp)
    }

    private fun grabFrame(cb: (Bitmap?) -> Unit) {
        if (!ScreenGrabber.supported) return cb(null)
        panel.hiddenWhile { done ->
            ScreenGrabber.capture(svc) { bmp, _ ->
                done()
                cb(bmp)
            }
        }
    }

    private fun onGesture(points: List<Sample>) {
        if (points.isEmpty() || busy || !active) return
        busy = true
        val (w, h) = svc.screenSize()
        val first = points.first()
        val last = points.last()
        val durationMs = (last.t - first.t).coerceAtLeast(1)
        val moved = Math.hypot((last.x - first.x).toDouble(), (last.y - first.y).toDouble())
        val slop = w * 0.03
        val nx = first.x.toDouble() / w
        val ny = first.y.toDouble() / h
        val (instruction, gesture) = when {
            moved > slop -> Instruction.SWIPE to Action.Swipe(
                nx.coerceIn(0.0, 1.0), ny.coerceIn(0.0, 1.0),
                (last.x.toDouble() / w).coerceIn(0.0, 1.0), (last.y.toDouble() / h).coerceIn(0.0, 1.0),
                durationMs.coerceIn(50, 3000)
            )
            durationMs >= 500 -> Instruction.HOLD to Action.Hold(nx.coerceIn(0.0, 1.0), ny.coerceIn(0.0, 1.0), durationMs.coerceIn(500, 5000))
            else -> Instruction.TAP_CENTER to Action.Tap(nx.coerceIn(0.0, 1.0), ny.coerceIn(0.0, 1.0))
        }
        // Only allowlisted apps are recorded (privacy model); elsewhere the touch is just passed on.
        val pkg = svc.foregroundPackage()
        val record = settings.isPackageAllowed(pkg, svc.packageName)
        val root = if (record) svc.rootInActiveWindow else null
        val nearText = root?.let { TreeSerializer.nearestText(it, first.x.toInt(), first.y.toInt(), w, h) }
        // Screen texts before the step, for offline text checks in replay (password fields are skipped).
        val beforeTexts = root?.let { TreeSerializer.textNodes(it, w, h) } ?: emptyList()
        val before = lastFrame
        refreshPanel(if (record) tr("teach.recording", instruction.uiLabel) else tr("teach.not_allowed", pkg))

        // Replay the same stroke to the app underneath while the catcher is untouchable.
        setTouchable(false)
        val path = Path()
        val pts = if (instruction == Instruction.SWIPE) Polygon.simplify(points.map { io.github.atuynee.musebridge.engine.NPoint(it.x.toDouble(), it.y.toDouble()) }, 20)
        else listOf(io.github.atuynee.musebridge.engine.NPoint(first.x.toDouble(), first.y.toDouble()))
        pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat()) }
        val strokeMs = when (gesture) {
            is Action.Swipe -> gesture.durationMs
            is Action.Hold -> gesture.durationMs
            else -> 60L
        }
        svc.executor.stroke(path, strokeMs) { ok, detail ->
            val dispatchedAt = System.currentTimeMillis()
            if (!ok) BridgeHub.log("teach: forwarding failed: $detail")
            if (!record) {
                main.postDelayed({
                    if (active) setTouchable(capturing)
                    lastFrame = null
                    if (active && settings.isPackageAllowed(svc.foregroundPackage(), svc.packageName)) grabFrame { lastFrame = it }
                    refreshPanel(tr("teach.not_recorded", pkg))
                    busy = false
                }, 700)
                return@stroke
            }
            waitForSettle(dispatchedAt) { after, settleMs, afterTexts ->
                if (active) setTouchable(capturing)
                // After-texts only while still inside an allowlisted app (privacy model).
                val allowedNow = settings.isPackageAllowed(svc.foregroundPackage(), svc.packageName)
                val texts = RecordedTexts.capture(beforeTexts, if (allowedNow) afterTexts else null)
                saveStep(instruction, gesture, nearText, before, after, settleMs, w, h, texts)
                lastFrame = after ?: lastFrame
                busy = false
            }
        }
    }

    /**
     * Waits until the screen is stable (screenshots) or a short fixed fallback without them.
     * Reports the last frame, the settle time and the accessibility texts seen at that point.
     */
    private fun waitForSettle(start: Long, cb: (Bitmap?, Long?, List<TextNode>?) -> Unit) {
        if (!ScreenGrabber.supported) {
            main.postDelayed({
                val (w, h) = svc.screenSize()
                cb(null, null, svc.rootInActiveWindow?.let { TreeSerializer.textNodes(it, w, h) })
            }, 700)
            return
        }
        val tracker = ConditionTracker(listOf(WaitCondition.FrameStable(stableMs = 400, maxDiff = 0.015)), start, 6000)
        var latest: Bitmap? = null
        fun poll() {
            panel.hiddenWhile { done ->
                observer.observe(true, emptyMap()) { obs, snap ->
                    done()
                    if (snap.bitmap != null) latest = snap.bitmap
                    when (tracker.update(obs)) {
                        WaitStatus.SATISFIED -> cb(latest, System.currentTimeMillis() - start, snap.texts)
                        WaitStatus.WAITING -> main.postDelayed({ poll() }, 50)
                        else -> cb(latest, null, snap.texts)
                    }
                }
            }
        }
        poll()
    }

    private fun saveStep(
        instruction: Instruction, gesture: Action, text: String?,
        before: Bitmap?, after: Bitmap?, settleMs: Long?, w: Int, h: Int, texts: RecordedTexts
    ) {
        val id = StoryboardStore.newStepId()
        val (cx, cy) = when (gesture) {
            is Action.Tap -> gesture.x to gesture.y
            is Action.Hold -> gesture.x to gesture.y
            is Action.Swipe -> gesture.x1 to gesture.y1
            else -> 0.5 to 0.5
        }
        val region = NRect.around(cx, cy, 0.18, h.toDouble() / w)
        val polygon = Polygon.rect(region)
        val crop = before?.let { store.saveBitmap(storyboardId, "${id}_crop.png", BitmapUtil.maskedCrop(it, polygon), png = true) }
        val frame = before?.let { store.saveBitmap(storyboardId, "${id}_frame.jpg", BitmapUtil.scaledForDisplay(it, 720), png = false) }
        val afterName = after?.let { store.saveBitmap(storyboardId, "${id}_after.jpg", BitmapUtil.scaledForDisplay(it, 720), png = false) }
        val threshold = 0.65
        var (pre, post) = Step.defaultConditions(id, instruction, threshold, text)
        if (crop == null) {
            // No screenshots on this device: rely on accessibility text only.
            pre = pre.filterNot { it is WaitCondition.KeyframeVisible }
            post = if (text != null) listOf(WaitCondition.LoadingGone) else emptyList()
        }
        steps++
        val step = Step(
            id = id,
            // Generated in the UI language at teach time; it is the user's step name from then on.
            name = tr("teach.step_name", instruction.uiLabel.lowercase(), steps) + (text?.let { " \"${it.take(24)}\"" } ?: ""),
            instruction = instruction,
            polygon = polygon,
            threshold = threshold,
            text = text,
            pre = pre,
            post = post,
            gesture = gesture,
            cropFile = crop,
            frameFile = frame,
            afterFile = afterName,
            recordedTexts = texts,
            createdAtMs = System.currentTimeMillis()
        )
        store.addStep(storyboardId, step, "teach: ${step.name}")
        if (settleMs != null) store.recordTiming(storyboardId, id, settleMs)
        BridgeHub.log("teach: ${step.name}${settleMs?.let { " (settled in ${it}ms)" } ?: ""}")
        refreshPanel(tr("teach.saved", instruction.uiLabel))
    }

    @SuppressLint("ViewConstructor")
    private inner class CatcherView : View(svc) {
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!capturing || busy) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    samples.clear()
                    samples.add(Sample(e.rawX, e.rawY, e.eventTime))
                }
                MotionEvent.ACTION_MOVE -> samples.add(Sample(e.rawX, e.rawY, e.eventTime))
                MotionEvent.ACTION_UP -> {
                    samples.add(Sample(e.rawX, e.rawY, e.eventTime))
                    onGesture(samples.toList())
                }
                MotionEvent.ACTION_CANCEL -> samples.clear()
            }
            return true
        }
    }
}
