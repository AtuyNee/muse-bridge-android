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
import io.github.atuynee.musebridge.engine.Polygon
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

    private val pts = mutableListOf<NPoint>()
    val polygon: List<NPoint> get() = pts.toList()

    private val dst = RectF()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint().apply { color = Color.argb(90, 255, 143, 177); style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Flat.INK; style = Paint.Style.STROKE; strokeWidth = Flat.dp(ctx, 2).toFloat()
    }
    private val frame = Paint().apply { color = Flat.INK; style = Paint.Style.STROKE; strokeWidth = Flat.dp(ctx, 2).toFloat() }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Flat.PINK; style = Paint.Style.STROKE; strokeWidth = Flat.dp(ctx, 3).toFloat()
    }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Flat.INK; textSize = Flat.dp(ctx, 14).toFloat() }

    fun setPolygon(p: List<NPoint>) {
        pts.clear()
        pts.addAll(p)
        invalidate()
    }

    fun clear() {
        pts.clear()
        invalidate()
        onChanged?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Flat.PINK_SOFT)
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
        if (pts.size >= 2) {
            val path = Path()
            pts.forEachIndexed { i, p ->
                val x = dst.left + p.x.toFloat() * dst.width()
                val y = dst.top + p.y.toFloat() * dst.height()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
        }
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
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pts.clear()
                pts.add(NPoint(nx, ny))
            }
            MotionEvent.ACTION_MOVE -> {
                val last = pts.lastOrNull()
                val minStep = 4.0 / maxOf(dst.width(), 1f)
                if (last == null || Math.hypot(nx - last.x, ny - last.y) > minStep) pts.add(NPoint(nx, ny))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val simplified = Polygon.simplify(pts, 64)
                pts.clear()
                pts.addAll(simplified)
                onChanged?.invoke()
                performClick()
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
