package io.github.atuynee.musebridge.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.ui.Flat

/**
 * Windows owned by the accessibility service (TYPE_ACCESSIBILITY_OVERLAY: no overlay permission
 * needed, removed automatically when the service stops).
 */
class OverlayHost(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val views = mutableListOf<View>()

    fun add(v: View, lp: WindowManager.LayoutParams): Boolean = try {
        wm.addView(v, lp)
        views.add(v)
        true
    } catch (e: Exception) {
        false
    }

    fun update(v: View, lp: WindowManager.LayoutParams) {
        if (v in views) runCatching { wm.updateViewLayout(v, lp) }
    }

    fun remove(v: View) {
        if (views.remove(v)) runCatching { wm.removeView(v) }
    }

    fun removeAll() {
        views.toList().forEach { remove(it) }
    }

    fun contains(v: View): Boolean = v in views

    companion object {
        fun params(
            width: Int = ViewGroup.LayoutParams.MATCH_PARENT,
            height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
            gravity: Int = Gravity.TOP,
            touchable: Boolean = true,
            type: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        ): WindowManager.LayoutParams {
            var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            return WindowManager.LayoutParams(width, height, type, flags, PixelFormat.TRANSLUCENT).apply {
                this.gravity = gravity
            }
        }

        /** Whole-screen window whose (0,0) is the screen's top-left (for raw-coordinate drawing/capture). */
        fun fullScreenParams(touchable: Boolean): WindowManager.LayoutParams =
            params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.START, touchable).apply {
                flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
    }
}

/**
 * A small flat control panel floating above other apps (capture buttons, teach strip,
 * step-by-step controls). Hide it with [hiddenWhile] before taking a screenshot.
 */
class FloatingPanel(private val svc: MuseAccessibilityService, private val gravity: Int = Gravity.TOP) {
    private val ctx: Context = svc
    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = Flat.layeredFrame(ctx)
        val p = Flat.dp(ctx, 8)
        setPadding(p, p, p, p)
    }
    private val title = TextView(ctx).apply {
        setTextColor(Flat.INK)
        textSize = 13f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setBackgroundColor(Flat.PINK_SOFT)
        setPadding(Flat.dp(ctx, 6), Flat.dp(ctx, 3), Flat.dp(ctx, 6), Flat.dp(ctx, 3))
    }
    private val message = TextView(ctx).apply {
        setTextColor(Flat.INK)
        textSize = 12f
        typeface = Typeface.MONOSPACE
    }
    private val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    /** Optional section between the message and the buttons (session message panel). */
    val extra = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val lp = OverlayHost.params(gravity = gravity).apply {
        val m = Flat.dp(ctx, 8)
        x = 0; y = if (gravity == Gravity.TOP) Flat.dp(ctx, 32) else m
    }
    private var shown = false
    private val main = Handler(Looper.getMainLooper())

    init {
        root.addView(title)
        root.addView(message)
        root.addView(extra)
        root.addView(buttons)
    }

    /** Lets the panel take keyboard focus (free-text reply). Off again restores the app's keyboard/back. */
    fun setFocusable(focusable: Boolean) {
        val f = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val want = if (focusable) lp.flags and f.inv() else lp.flags or f
        if (want == lp.flags) return
        lp.flags = want
        if (shown) svc.overlays.update(root, lp)
    }

    fun setTitle(t: String) { title.text = "▌$t" }
    fun setMessage(t: String) { message.text = t }

    /** Buttons laid out two per row; labels in [quiet] (stop / cancel) get the quiet style. */
    fun setButtons(vararg items: Pair<String, () -> Unit>, quiet: Set<String> = emptySet()) {
        buttons.removeAllViews()
        items.toList().chunked(2).forEach { chunk ->
            val views = chunk.map { (label, action) ->
                Flat.button(ctx, label, if (label in quiet) Flat.Kind.QUIET else Flat.Kind.NORMAL) { action() }
            }
            buttons.addView(Flat.row(ctx, *views.toTypedArray()))
        }
    }

    fun show(): Boolean {
        // removeAll() (kill switch / pause) may have removed the window behind our back.
        if (shown && svc.overlays.contains(root)) return true
        shown = svc.overlays.add(root, lp)
        return shown
    }

    fun hide() {
        svc.overlays.remove(root)
        shown = false
    }

    /** Make the panel invisible, wait a frame or two, run [block]; call `done` to show it again. */
    fun hiddenWhile(block: (done: () -> Unit) -> Unit) {
        root.visibility = View.INVISIBLE
        main.postDelayed({
            block { main.post { root.visibility = View.VISIBLE } }
        }, 150)
    }
}

/** Crosshair + label drawn where an action *would* happen (shadow mode). Never touchable. */
class ShadowMarker(ctx: Context, private val xPx: Float, private val yPx: Float, private val label: String, private val acting: Boolean) : View(ctx) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Flat.dp(ctx, 4).toFloat()
        color = if (acting) Flat.PINK else Flat.WARN
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Flat.dp(ctx, 2).toFloat()
        color = Flat.INK
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Flat.INK
        textSize = Flat.dp(ctx, 13).toFloat()
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val labelBg = Paint().apply { color = Color.WHITE }

    override fun onDraw(canvas: Canvas) {
        val r = Flat.dp(context, 28).toFloat()
        canvas.drawCircle(xPx, yPx, r, ring)
        canvas.drawCircle(xPx, yPx, r + Flat.dp(context, 3), ink)
        canvas.drawLine(xPx - r * 1.6f, yPx, xPx + r * 1.6f, yPx, ink)
        canvas.drawLine(xPx, yPx - r * 1.6f, xPx, yPx + r * 1.6f, ink)
        val tw = text.measureText(label)
        val tx = (xPx - tw / 2).coerceIn(8f, (width - tw - 8f).coerceAtLeast(8f))
        val ty = if (yPx + r * 2.4f < height) yPx + r * 2.4f else yPx - r * 2f
        canvas.drawRect(tx - 6, ty - text.textSize, tx + tw + 6, ty + 8, labelBg)
        canvas.drawRect(tx - 6, ty - text.textSize, tx + tw + 6, ty + 8, ink)
        canvas.drawText(label, tx, ty, text)
    }

    companion object {
        fun flash(svc: MuseAccessibilityService, xPx: Float, yPx: Float, label: String, acting: Boolean, ms: Long = 2500) {
            val v = ShadowMarker(svc, xPx, yPx, label, acting)
            if (svc.overlays.add(v, OverlayHost.fullScreenParams(touchable = false))) {
                Handler(Looper.getMainLooper()).postDelayed({ svc.overlays.remove(v) }, ms)
            }
        }
    }
}

/** Outlined search area + label (shadow mode, ColorMatch steps). Never touchable. */
class ShadowRegion(
    ctx: Context,
    private val l: Float, private val t: Float, private val r: Float, private val b: Float,
    private val label: String, private val matched: Boolean
) : View(ctx) {
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Flat.dp(ctx, 3).toFloat()
        color = if (matched) Flat.PINK else Flat.WARN
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Flat.dp(ctx, 1).toFloat()
        color = Flat.INK
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Flat.INK
        textSize = Flat.dp(ctx, 12).toFloat()
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val labelBg = Paint().apply { color = Color.WHITE }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(l, t, r, b, frame)
        canvas.drawRect(l - 3, t - 3, r + 3, b + 3, ink)
        val tw = text.measureText(label)
        val tx = l.coerceIn(8f, (width - tw - 8f).coerceAtLeast(8f))
        val ty = if (t - text.textSize - 8 > 0) t - 8 else (b + text.textSize + 8).coerceAtMost(height - 8f)
        canvas.drawRect(tx - 6, ty - text.textSize, tx + tw + 6, ty + 6, labelBg)
        canvas.drawRect(tx - 6, ty - text.textSize, tx + tw + 6, ty + 6, ink)
        canvas.drawText(label, tx, ty, text)
    }

    companion object {
        fun flash(svc: MuseAccessibilityService, l: Float, t: Float, r: Float, b: Float, label: String, matched: Boolean, ms: Long = 3000) {
            val v = ShadowRegion(svc, l, t, r, b, label, matched)
            if (svc.overlays.add(v, OverlayHost.fullScreenParams(touchable = false))) {
                Handler(Looper.getMainLooper()).postDelayed({ svc.overlays.remove(v) }, ms)
            }
        }
    }
}
