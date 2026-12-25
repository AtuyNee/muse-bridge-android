package io.github.atuynee.musebridge.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.ui.Flat
import io.github.atuynee.musebridge.ui.Trail

/**
 * Windows owned by the accessibility service (TYPE_ACCESSIBILITY_OVERLAY: no overlay permission
 * needed, removed automatically when the service stops).
 *
 * Escape rule: an overlay window is NEVER focusable. Back, gestures and the keyboard always
 * belong to the app underneath. [add] and [update] re-apply FLAG_NOT_FOCUSABLE whatever the
 * caller passed, and overlays never contain text input (OverlayPolicyTest enforces both).
 */
class OverlayHost(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val views = mutableListOf<View>()

    fun add(v: View, lp: WindowManager.LayoutParams): Boolean = try {
        wm.addView(v, enforceNotFocusable(lp))
        views.add(v)
        true
    } catch (e: Exception) {
        // e.g. BadTokenException while the binding is going away: one rate-limited diagnosis line.
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.OVERLAY_FAIL,
            "add:${e.javaClass.simpleName} windows=${views.size}")
        false
    }

    /** Number of overlay windows currently added (for the diagnosis; no content). */
    fun count(): Int = views.size

    fun update(v: View, lp: WindowManager.LayoutParams) {
        if (v in views) runCatching { wm.updateViewLayout(v, enforceNotFocusable(lp)) }
    }

    fun remove(v: View) {
        if (views.remove(v)) runCatching { wm.removeView(v) }
    }

    fun removeAll() {
        views.toList().forEach { remove(it) }
    }

    fun contains(v: View): Boolean = v in views

    companion object {
        /** Forces the no-focus flags on any overlay window (also used by the app-overlay fallback). */
        fun enforceNotFocusable(lp: WindowManager.LayoutParams): WindowManager.LayoutParams {
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            return lp
        }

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

        /** Overlay panel width: the screen minus margins, at most 380dp (never a full-width bar on tablets). */
        fun panelWidth(ctx: Context): Int {
            val w = ctx.resources.displayMetrics.widthPixels
            return minOf(w - Flat.dp(ctx, 16), Flat.dp(ctx, 380))
        }
    }
}

/**
 * Legacy compact control panel for capture, teach, layout capture, sandbox live and auto run.
 * Lone Trail overlay surface, centred at the top, never focusable and with no text input
 * (message typing moved to ComposeActivity). Hide it with [hiddenWhile] before a screenshot.
 */
class FloatingPanel(private val svc: MuseAccessibilityService, private val gravity: Int = Gravity.TOP) {
    private val ctx: Context = svc
    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = Trail.overlaySurface(ctx)
        setPadding(Flat.dp(ctx, 12), Flat.dp(ctx, 10), Flat.dp(ctx, 12), Flat.dp(ctx, 10))
    }
    private val title = Flat.micro(ctx, "", Flat.BONE)
    private val message = TextView(ctx).apply {
        setTextColor(Flat.TEXT)
        textSize = 13f
        setPadding(0, Flat.dp(ctx, 4), 0, 0)
    }
    private val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    /** Optional section between the message and the buttons. */
    val extra = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val lp = OverlayHost.params(width = OverlayHost.panelWidth(ctx), gravity = gravity or Gravity.CENTER_HORIZONTAL).apply {
        x = 0; y = if (gravity == Gravity.TOP) Flat.dp(ctx, 32) else Flat.dp(ctx, 96)
    }
    private var shown = false
    private val main = Handler(Looper.getMainLooper())

    init {
        root.addView(title)
        root.addView(message)
        root.addView(extra)
        root.addView(buttons)
    }

    fun setTitle(t: String) { title.text = t.uppercase() }
    fun setMessage(t: String) { message.text = t }

    /** Buttons laid out two per row; labels in [quiet] (stop / cancel) get the quiet style. */
    fun setButtons(vararg items: Pair<String, () -> Unit>, quiet: Set<String> = emptySet()) {
        buttons.removeAllViews()
        items.toList().chunked(2).forEach { chunk ->
            val views = chunk.map { (label, action) ->
                Flat.button(ctx, label, if (label in quiet) Flat.Kind.QUIET else Flat.Kind.NORMAL) { action() }.apply {
                    minHeight = Flat.dp(ctx, 44); minimumHeight = Flat.dp(ctx, 44); textSize = 14f
                }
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

/** Shared paints for the shadow-mode markers: orange = would act, amber = would not. */
private fun markerPaints(ctx: Context, acting: Boolean): Triple<Paint, Paint, Paint> = Triple(
    Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Flat.dpf(ctx, 3f); color = if (acting) Flat.ORANGE else Flat.WARN },
    Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Flat.dpf(ctx, 1f); color = Trail.OVERLAY_BG },
    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Flat.BONE; textSize = Flat.dpf(ctx, 13f); typeface = Flat.MONO }
)

/** Crosshair + label drawn where an action *would* happen (shadow mode). Never touchable. */
class ShadowMarker(ctx: Context, private val xPx: Float, private val yPx: Float, private val label: String, acting: Boolean) : View(ctx) {
    private val paints = markerPaints(ctx, acting)
    private val ring = paints.first
    private val ink = paints.second
    private val text = paints.third
    private val labelBg = Paint().apply { color = Trail.OVERLAY_BG }
    private val edge = Paint().apply { style = Paint.Style.STROKE; strokeWidth = Flat.dpf(ctx, 1f); color = Trail.OVERLAY_EDGE }

    override fun onDraw(canvas: Canvas) {
        val r = Flat.dpf(context, 26f)
        canvas.drawCircle(xPx, yPx, r + Flat.dpf(context, 2f), ink)
        canvas.drawCircle(xPx, yPx, r, ring)
        canvas.drawLine(xPx - r * 1.6f, yPx, xPx + r * 1.6f, yPx, ring)
        canvas.drawLine(xPx, yPx - r * 1.6f, xPx, yPx + r * 1.6f, ring)
        val tw = text.measureText(label)
        val tx = (xPx - tw / 2).coerceIn(8f, (width - tw - 8f).coerceAtLeast(8f))
        val ty = if (yPx + r * 2.4f < height) yPx + r * 2.4f else yPx - r * 2f
        canvas.drawRect(tx - 8, ty - text.textSize - 2, tx + tw + 8, ty + 8, labelBg)
        canvas.drawRect(tx - 8, ty - text.textSize - 2, tx + tw + 8, ty + 8, edge)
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
    private val label: String, matched: Boolean
) : View(ctx) {
    private val paints = markerPaints(ctx, matched)
    private val frame = paints.first
    private val ink = paints.second
    private val text = paints.third
    private val labelBg = Paint().apply { color = Trail.OVERLAY_BG }
    private val edge = Paint().apply { style = Paint.Style.STROKE; strokeWidth = Flat.dpf(ctx, 1f); color = Trail.OVERLAY_EDGE }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(l - 2, t - 2, r + 2, b + 2, ink)
        canvas.drawRect(l, t, r, b, frame)
        val tw = text.measureText(label)
        val tx = l.coerceIn(8f, (width - tw - 8f).coerceAtLeast(8f))
        val ty = if (t - text.textSize - 8 > 0) t - 8 else (b + text.textSize + 8).coerceAtMost(height - 8f)
        canvas.drawRect(tx - 8, ty - text.textSize - 2, tx + tw + 8, ty + 6, labelBg)
        canvas.drawRect(tx - 8, ty - text.textSize - 2, tx + tw + 8, ty + 6, edge)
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
