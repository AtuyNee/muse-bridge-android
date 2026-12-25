package io.github.atuynee.musebridge.storyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import io.github.atuynee.musebridge.engine.NPoint
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.Flat

/**
 * Shows a captured frame and lets the user draw a freeform polygon with a finger. The polygon is
 * kept in normalized frame coordinates (0..1), simplified to at most 64 points.
 */
class PolygonMarkView(ctx: Context) : View(ctx) {
    var bitmap: Bitmap? = null
        set(v) { field = v; invalidate() }
    var editable = true
    var onChanged: (() -> Unit)? = null
    /** Optional marker (normalized) — e.g. the planned tap point in the sandbox. */
    var marker: NPoint? = null
        set(v) { field = v; invalidate() }

    /** Pure point logic (tap adds a point, drag appends a stroke; DOWN never erases). */
    val edit = io.github.atuynee.musebridge.engine.PolygonEdit(64)
    val polygon: List<NPoint> get() = edit.points
    // Lone Trail: dark canvas, orange polygon (the single accent), bone/muted hints.
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Flat.BONE; style = Paint.Style.FILL }

    private val dst = RectF()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint().apply { color = Color.argb(70, 255, 106, 26); style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Flat.ORANGE; style = Paint.Style.STROKE; strokeWidth = Flat.dp(ctx, 2).toFloat()
    }
    private val frame = Paint().apply { color = Flat.LINE2; style = Paint.Style.STROKE; strokeWidth = Flat.dp(ctx, 1).toFloat() }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Flat.ORANGE; style = Paint.Style.STROKE; strokeWidth = Flat.dp(ctx, 3).toFloat()
    }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Flat.MUTE; textSize = Flat.dp(ctx, 14).toFloat() }

    fun setPolygon(p: List<NPoint>) {
        edit.set(p)
        invalidate()
    }

    fun clear() { edit.clear(); changed() }
    fun undo() { edit.undo(); changed() }
    fun closePolygon(): Boolean = edit.close().also { changed() }

    private fun changed() {
        invalidate()
        onChanged?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Flat.DEEP)
        val b = bitmap
        if (b == null) {
            canvas.drawText(tr("kf.no_image"), Flat.dp(context, 12).toFloat(), Flat.dp(context, 24).toFloat(), hint)
            return
        }
        val scale = minOf(width.toFloat() / b.width, height.toFloat() / b.height)
        val w = b.width * scale
        val h = b.height * scale
        dst.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        canvas.drawBitmap(b, null, dst, bmpPaint)
        canvas.drawRect(dst, frame)
        val pts = edit.points
        if (pts.size >= 2) {
            val path = Path()
            pts.forEachIndexed { i, p ->
                val x = dst.left + p.x.toFloat() * dst.width()
                val y = dst.top + p.y.toFloat() * dst.height()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (pts.size >= 3) {
                path.close()
                canvas.drawPath(path, fill)
            }
            canvas.drawPath(path, stroke)
        }
        val r = Flat.dp(context, 3).toFloat()
        pts.forEach { p -> canvas.drawCircle(dst.left + p.x.toFloat() * dst.width(), dst.top + p.y.toFloat() * dst.height(), r, dot) }
        marker?.let { m ->
            val x = dst.left + m.x.toFloat() * dst.width()
            val y = dst.top + m.y.toFloat() * dst.height()
            val r = Flat.dp(context, 10).toFloat()
            canvas.drawCircle(x, y, r, markerPaint)
            canvas.drawLine(x - r * 1.5f, y, x + r * 1.5f, y, stroke)
            canvas.drawLine(x, y - r * 1.5f, x, y + r * 1.5f, stroke)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editable || bitmap == null || dst.width() <= 0f) return false
        val nx = ((e.x - dst.left) / dst.width()).toDouble().coerceIn(0.0, 1.0)
        val ny = ((e.y - dst.top) / dst.height()).toDouble().coerceIn(0.0, 1.0)
        val p = NPoint(nx, ny)
        val w = maxOf(dst.width(), 1f).toDouble()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                edit.down(p)
            }
            MotionEvent.ACTION_MOVE -> edit.move(p, slop = 12.0 / w, minStep = 4.0 / w)
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                edit.up(p)
                onChanged?.invoke()
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                edit.cancel()
            }
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
