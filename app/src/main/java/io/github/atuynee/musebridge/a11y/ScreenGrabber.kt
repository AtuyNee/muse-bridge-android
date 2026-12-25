package io.github.atuynee.musebridge.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.annotation.TargetApi

/**
 * Screenshots through AccessibilityService.takeScreenshot (Android 11 / API 30+). Below that
 * there is no permission-free way to capture the screen, so callers get [FALLBACK_MESSAGE] and
 * the ADB fallback (`adb exec-out screencap -p`) is the recovery path.
 */
object ScreenGrabber {
    const val FALLBACK_MESSAGE =
        "Screenshots need Android 11 (API 30) or newer. On this device use the ADB fallback " +
            "(adb exec-out screencap -p) from the agent machine; layout, gestures and teach-mode " +
            "text context still work."

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 30

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastShotMs = 0L

    /**
     * Captures the default display. The callback runs on the main thread with a software
     * ARGB_8888 bitmap, or null plus an error message. The system rate-limits screenshots
     * (roughly 3 per second), so calls closer than [MIN_INTERVAL_MS] are delayed, not dropped.
     */
    fun capture(svc: AccessibilityService, cb: (Bitmap?, String?) -> Unit) {
        if (!supported) {
            main.post { cb(null, FALLBACK_MESSAGE) }
            return
        }
        val wait = (lastShotMs + MIN_INTERVAL_MS - System.currentTimeMillis()).coerceAtLeast(0)
        main.postDelayed({
            lastShotMs = System.currentTimeMillis()
            capture30(svc, cb)
        }, wait)
    }

    @TargetApi(30)
    private fun capture30(svc: AccessibilityService, cb: (Bitmap?, String?) -> Unit) {
        // Trigger correlation for the churn diagnosis (rate limited; no image, no package).
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.ACTION, "screenshot")
        try {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val hb = result.hardwareBuffer
                    val bmp = try {
                        Bitmap.wrapHardwareBuffer(hb, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        hb.close()
                    }
                    if (bmp == null) cb(null, "screenshot conversion failed") else cb(bmp, null)
                }

                override fun onFailure(errorCode: Int) {
                    A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.ACTION, "screenshot_failed code=$errorCode")
                    cb(null, "screenshot failed (code $errorCode${if (errorCode == 3) ": too frequent" else ""})")
                }
            })
        } catch (e: Exception) {
            A11yDiag.exception("screenshot", e)
            cb(null, "screenshot error: ${e.message}")
        }
    }

    const val MIN_INTERVAL_MS = 350L
}
