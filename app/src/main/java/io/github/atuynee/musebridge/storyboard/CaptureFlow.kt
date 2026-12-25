package io.github.atuynee.musebridge.storyboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import io.github.atuynee.musebridge.a11y.FloatingPanel
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.a11y.TreeSerializer
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.TextNode
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.Flat
import java.io.File
import java.io.FileOutputStream

/**
 * "Go to the app you want, then press the floating button" capture flow. The floating panel is
 * an accessibility overlay; it hides itself before the screenshot so it never appears in it.
 */
object CaptureFlow {
    class Capture(val frame: File, val texts: List<TextNode>, val pkg: String)

    @Volatile var lastCapture: Capture? = null
        private set

    private var panel: FloatingPanel? = null

    fun requireService(activity: Activity): MuseAccessibilityService? {
        val svc = MuseAccessibilityService.instance
        if (svc == null) Flat.toast(activity, tr("capture.need_a11y"))
        return svc
    }

    /**
     * Shows a floating panel with [captureLabel]; when pressed, [onCapture] runs with the panel
     * hidden and must call `done` once its screenshot is taken to show the panel again. The calling activity is sent to the background so the user can open the target app.
     */
    fun floating(activity: Activity, title: String, message: String, captureLabel: String, onCapture: (svc: MuseAccessibilityService, panel: FloatingPanel, done: () -> Unit) -> Unit) {
        val svc = requireService(activity) ?: return
        panel?.hide()
        val p = FloatingPanel(svc)
        p.setTitle(title)
        p.setMessage(message)
        val cancel = tr("common.cancel")
        p.setButtons(
            captureLabel to { p.hiddenWhile { done -> onCapture(svc, p, done) } },
            cancel to { p.hide(); panel = null },
            quiet = setOf(cancel)
        )
        if (!p.show()) {
            Flat.toast(activity, tr("capture.panel_failed"))
            return
        }
        panel = p
        activity.moveTaskToBack(true)
    }

    fun dismiss() {
        panel?.hide()
        panel = null
    }

    /** Keyframe capture: screenshot + accessibility texts, then open the polygon editor. */
    fun startKeyframeCapture(activity: Activity, storyboardId: String) {
        if (!ScreenGrabber.supported) {
            Flat.toast(activity, tr("capture.use_import", tr("shot.fallback")))
            return
        }
        floating(activity, tr("capture.sb_title"), tr("capture.sb_msg"), tr("capture.sb_btn")) { svc, p, done ->
            ScreenGrabber.capture(svc) { bmp, err ->
                done()
                if (bmp == null) {
                    p.setMessage(tr("capture.failed", err))
                    return@capture
                }
                val cap = saveCapture(svc, bmp)
                // MIUI may block starting the editor from this background callback. Keep the
                // panel up and let the user's tap open it instead.
                p.setMessage(tr("capture.captured", cap.pkg))
                val cancel = tr("common.cancel")
                p.setButtons(
                    tr("capture.open_editor") to {
                        p.hide()
                        panel = null
                        svc.startActivity(
                            Intent(svc, KeyframeEditorActivity::class.java)
                                .putExtra(KeyframeEditorActivity.EXTRA_STORYBOARD, storyboardId)
                                .putExtra(KeyframeEditorActivity.EXTRA_MODE, KeyframeEditorActivity.MODE_CAPTURE)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        )
                    },
                    cancel to { p.hide(); panel = null },
                    quiet = setOf(cancel)
                )
                BridgeHub.log("keyframe captured from ${cap.pkg}")
            }
        }
    }

    fun saveCapture(svc: MuseAccessibilityService, bmp: Bitmap): Capture {
        val (w, h) = svc.screenSize()
        val root = svc.rootInActiveWindow
        val texts = root?.let { TreeSerializer.textNodes(it, w, h) } ?: emptyList()
        val f = captureFile(svc)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val cap = Capture(f, texts, root?.packageName?.toString() ?: svc.currentPackage)
        lastCapture = cap
        return cap
    }

    /** Imported images (from the file picker) become a capture without accessibility texts. */
    fun saveImported(ctx: Context, bmp: Bitmap): Capture {
        val f = captureFile(ctx)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Capture(f, emptyList(), "imported").also { lastCapture = it }
    }

    private fun captureFile(ctx: Context) = File(ctx.cacheDir, "capture.png")
}
