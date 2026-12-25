package io.github.atuynee.musebridge.storyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import io.github.atuynee.musebridge.engine.Mask
import io.github.atuynee.musebridge.engine.NPoint
import io.github.atuynee.musebridge.engine.NRect
import io.github.atuynee.musebridge.engine.Polygon
import io.github.atuynee.musebridge.engine.Raster
import io.github.atuynee.musebridge.engine.Template

/** Conversions between Android Bitmaps and the engine's platform-neutral Raster. */
object BitmapUtil {
    fun toRaster(bmp: Bitmap, maxWidth: Int = 192): Raster {
        val src = if (bmp.width > maxWidth) {
            Bitmap.createScaledBitmap(bmp, maxWidth, maxOf(1, bmp.height * maxWidth / bmp.width), true)
        } else bmp
        val px = IntArray(src.width * src.height)
        src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        return Raster(src.width, src.height, px)
    }

    fun pixelRect(r: NRect, w: Int, h: Int): Rect {
        val c = r.clamped()
        val left = (c.left * w).toInt().coerceIn(0, w - 1)
        val top = (c.top * h).toInt().coerceIn(0, h - 1)
        val right = Math.ceil(c.right * w).toInt().coerceIn(left + 1, w)
        val bottom = Math.ceil(c.bottom * h).toInt().coerceIn(top + 1, h)
        return Rect(left, top, right, bottom)
    }

    /**
     * Crop the polygon's bounding box out of [frame]; pixels outside the polygon become fully
     * transparent, so the PNG itself carries the mask.
     */
    fun maskedCrop(frame: Bitmap, polygon: List<NPoint>): Bitmap {
        val bounds = pixelRect(Polygon.bounds(polygon), frame.width, frame.height)
        val out = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val path = Path()
        polygon.forEachIndexed { i, p ->
            val x = (p.x * frame.width - bounds.left).toFloat()
            val y = (p.y * frame.height - bounds.top).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        if (polygon.size >= 3) canvas.clipPath(path)
        canvas.drawBitmap(frame, bounds, Rect(0, 0, bounds.width(), bounds.height()), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** Rebuild a matching template from a stored masked crop. */
    fun templateFrom(crop: Bitmap, region: NRect, text: String?, searchArea: NRect? = null): Template {
        val raster = toRaster(crop, 96)
        var mask = Mask.fromAlpha(raster)
        if (mask.count < 3) mask = Mask.full(raster.width, raster.height)
        return Template(raster, mask, region, text, searchArea)
    }

    fun scaledForDisplay(bmp: Bitmap, maxWidth: Int): Bitmap =
        if (bmp.width <= maxWidth) bmp else Bitmap.createScaledBitmap(bmp, maxWidth, maxOf(1, bmp.height * maxWidth / bmp.width), true)
}
