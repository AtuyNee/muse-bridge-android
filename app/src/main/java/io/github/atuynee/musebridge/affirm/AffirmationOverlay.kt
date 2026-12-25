package io.github.atuynee.musebridge.affirm

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.OverlayHost
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.Flat
import io.github.atuynee.musebridge.ui.Trail

/**
 * Explicit approval panel. Since the edge handle, daemon `affirm` options normally become ready
 * options on the handle (OptionCenter, badge only); this panel is the fallback when the
 * accessibility service is off (app overlay permission) and stays the explicit, local approval
 * for "install this package?" / "run this mode?" ([showLocal]).
 *
 * Fast affirmation: a question with option buttons. Each option carries a precomputed action
 * plan that runs locally the moment the user taps it — no round trip to the agent. Ignoring it
 * (timeout or "Ignore") means no action. The result is reported through [onResult].
 *
 * Uses an accessibility overlay when the service is on, otherwise a regular app overlay if the
 * "display over other apps" permission was granted.
 */
object AffirmationOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var wm: WindowManager? = null
    private var viaService = false
    private var timeout: Runnable? = null
    private var ticker: Runnable? = null
    private var pendingResult: ((Int?, String?, String, String) -> Unit)? = null

    fun canShow(ctx: Context) = MuseAccessibilityService.instance != null || Settings.canDrawOverlays(ctx)

    /** Returns false when no overlay can be shown. [onResult] is called exactly once. */
    fun show(ctx: Context, a: Msg.Affirm, onResult: (choice: Int?, label: String?, status: String, detail: String) -> Unit): Boolean {
        dismissWith(null, null, "superseded", "a newer affirmation replaced this one")
        val svc = MuseAccessibilityService.instance
        val windowCtx: Context = svc ?: ctx.applicationContext
        val type = if (svc != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        else if (Settings.canDrawOverlays(ctx)) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else return false

        // Lone Trail overlay surface: near-opaque charcoal + light edge, readable over light and dark apps.
        val root = LinearLayout(windowCtx).apply {
            orientation = LinearLayout.VERTICAL
            background = Trail.overlaySurface(windowCtx)
            val p = Flat.dp(windowCtx, 12)
            setPadding(p, Flat.dp(windowCtx, 10), p, Flat.dp(windowCtx, 10))
        }
        root.addView(Flat.micro(windowCtx, tr("ov.asks"), Flat.ORANGE))
        root.addView(TextView(windowCtx).apply {
            text = a.question
            setTextColor(Flat.BONE)
            textSize = 16f
            typeface = Flat.SANS_MEDIUM
            setPadding(0, Flat.dp(windowCtx, 4), 0, Flat.dp(windowCtx, 2))
        })
        val countdown = Flat.caption(windowCtx, "")
        root.addView(countdown)
        a.options.forEachIndexed { i, opt ->
            val planText = opt.plan?.describe() ?: tr("ov.no_action")
            root.addView(Flat.button(windowCtx, "${opt.label}  ·  $planText", if (i == 0) Flat.Kind.PRIMARY else Flat.Kind.NORMAL) {
                choose(a, i)
            })
        }
        root.addView(Flat.button(windowCtx, tr("ov.ignore"), Flat.Kind.QUIET) {
            dismissWith(null, null, "dismissed", "user ignored; no action")
        })

        val lp = OverlayHost.params(width = OverlayHost.panelWidth(windowCtx), gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, type = type).apply {
            y = Flat.dp(windowCtx, 8) + Flat.dp(windowCtx, 96)
        }
        val manager = windowCtx.getSystemService(WindowManager::class.java)
        try {
            // Never focusable: Back and the keyboard stay with the app underneath.
            manager.addView(root, OverlayHost.enforceNotFocusable(lp))
        } catch (e: Exception) {
            return false
        }
        view = root
        wm = manager
        viaService = svc != null
        pendingResult = onResult
        vibrate(windowCtx)

        val deadline = System.currentTimeMillis() + a.timeoutMs
        val tick = object : Runnable {
            override fun run() {
                val left = (deadline - System.currentTimeMillis()) / 1000
                countdown.text = tr("ov.countdown", left.coerceAtLeast(0))
                if (view === root) main.postDelayed(this, 500)
            }
        }
        ticker = tick
        main.post(tick)
        val t = Runnable { dismissWith(null, null, "timeout", "no answer within ${a.timeoutMs} ms; no action") }
        timeout = t
        main.postDelayed(t, a.timeoutMs)
        return true
    }

    /**
     * Local yes/no style question with no action plans (used for "install this package?" and
     * "run this mode?" approvals). [onChoice] gets the option index (null when there was no
     * answer) and the overlay status: "chosen", "timeout", "dismissed" (Ignore) or "superseded"
     * (a newer question replaced it). Anything but "chosen" must be treated as "no".
     */
    fun showLocal(ctx: Context, question: String, options: List<String>, timeoutMs: Long, onChoice: (Int?, String) -> Unit): Boolean {
        val a = Msg.Affirm("local" + System.nanoTime(), question, options.map { io.github.atuynee.musebridge.engine.AffirmOption(it, null) }, timeoutMs)
        return show(ctx, a) { choice, _, status, _ -> if (status == "chosen") onChoice(choice, status) else onChoice(null, status) }
    }

    private fun choose(a: Msg.Affirm, i: Int) {
        val opt = a.options[i]
        val cb = pendingResult ?: return
        pendingResult = null
        removeView()
        val plan = opt.plan
        if (plan == null || plan.actions.isEmpty()) {
            cb(i, opt.label, "chosen", "option has no action plan")
            return
        }
        val svc = MuseAccessibilityService.instance
        if (svc == null) {
            cb(i, opt.label, "failed", "accessibility service is off; plan not executed")
            return
        }
        // Give the window manager a moment to remove the overlay so gestures reach the app.
        main.postDelayed({
            svc.executor.runPlan(plan) { status, detail, _ ->
                cb(i, opt.label, if (status == "ok") "executed" else status, detail)
            }
        }, 150)
    }

    fun dismiss() = dismissWith(null, null, "dismissed", "dismissed by emergency stop")

    private fun dismissWith(choice: Int?, label: String?, status: String, detail: String) {
        val cb = pendingResult
        pendingResult = null
        removeView()
        cb?.invoke(choice, label, status, detail)
    }

    private fun removeView() {
        timeout?.let { main.removeCallbacks(it) }
        ticker?.let { main.removeCallbacks(it) }
        timeout = null
        ticker = null
        val v = view ?: return
        view = null
        try { wm?.removeView(v) } catch (_: Exception) { }
        wm = null
    }

    private fun vibrate(ctx: Context) {
        try {
            val v = ctx.getSystemService(Vibrator::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) { }
    }
}
