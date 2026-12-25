package io.github.atuynee.musebridge.engine

/** Platform-neutral ARGB image used by the similarity engine (Android Bitmaps are converted to this). */
class Raster(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0) { "empty raster" }
        require(argb.size == width * height) { "pixel count mismatch" }
    }

    fun pixel(x: Int, y: Int): Int = argb[y * width + x]

    fun gray(x: Int, y: Int): Int = luminance(argb[y * width + x])

    fun crop(x: Int, y: Int, w: Int, h: Int): Raster {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        val cw = w.coerceIn(1, width - cx)
        val ch = h.coerceIn(1, height - cy)
        val out = IntArray(cw * ch)
        for (row in 0 until ch) System.arraycopy(argb, (cy + row) * width + cx, out, row * cw, cw)
        return Raster(cw, ch, out)
    }

    fun cropNorm(r: NRect): Raster {
        val x = (r.left * width).toInt()
        val y = (r.top * height).toInt()
        val w = Math.ceil(r.width * width).toInt()
        val h = Math.ceil(r.height * height).toInt()
        return crop(x, y, w, h)
    }

    /** Box-filter resample (area average when shrinking, nearest-ish when growing). */
    fun scaled(w: Int, h: Int): Raster {
        val nw = w.coerceAtLeast(1)
        val nh = h.coerceAtLeast(1)
        if (nw == width && nh == height) return this
        val out = IntArray(nw * nh)
        for (oy in 0 until nh) {
            val y0 = oy * height / nh
            val y1 = maxOf(y0 + 1, (oy + 1) * height / nh)
            for (ox in 0 until nw) {
                val x0 = ox * width / nw
                val x1 = maxOf(x0 + 1, (ox + 1) * width / nw)
                var a = 0L; var r = 0L; var g = 0L; var b = 0L; var n = 0L
                for (yy in y0 until minOf(y1, height)) for (xx in x0 until minOf(x1, width)) {
                    val p = argb[yy * width + xx]
                    a += (p ushr 24) and 0xFF; r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
                    n++
                }
                if (n == 0L) n = 1
                out[oy * nw + ox] = ((a / n).toInt() shl 24) or ((r / n).toInt() shl 16) or
                    ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        }
        return Raster(nw, nh, out)
    }

    /**
     * Number of pixels inside the normalized [roi] whose colour falls in any of [ranges]. Each
     * pixel is converted to the ranges' colour space (RGB / HSV / grey) once when they share it.
     */
    fun countInRanges(roi: NRect, ranges: List<ColorRange>): Int {
        val method = ranges.firstOrNull()?.method
        val shared = method != null && ranges.all { it.method == method }
        val r = roi.clamped()
        // Small epsilons keep exact pixel edges (e.g. 640/1280 of a 360-wide frame) from
        // gaining or losing a column through floating-point rounding.
        val x0 = (r.left * width + 1e-6).toInt().coerceIn(0, width - 1)
        val y0 = (r.top * height + 1e-6).toInt().coerceIn(0, height - 1)
        val x1 = Math.ceil(r.right * width - 1e-6).toInt().coerceIn(x0 + 1, width)
        val y1 = Math.ceil(r.bottom * height - 1e-6).toInt().coerceIn(y0 + 1, height)
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val p = argb[y * width + x]
            val hit = if (shared) method!!.convert(p).let { v -> ranges.any { it.containsConverted(v) } } else ranges.any { it.contains(p) }
            if (hit) n++
        }
        return n
    }

    fun scaledToWidth(w: Int): Raster =
        if (width <= w) this else scaled(w, maxOf(1, Math.round(height.toDouble() * w / width).toInt()))

    companion object {
        fun luminance(p: Int): Int =
            (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000

        fun solid(w: Int, h: Int, color: Int) = Raster(w, h, IntArray(w * h) { color })

        /** Mean absolute gray difference in 0..1 after scaling both to a small common size. */
        fun difference(a: Raster, b: Raster, size: Int = 48): Double {
            val h = maxOf(1, size * a.height / a.width)
            val sa = a.scaled(size, h)
            val sb = b.scaled(size, h)
            var sum = 0L
            for (i in sa.argb.indices) sum += Math.abs(luminance(sa.argb[i]) - luminance(sb.argb[i]))
            return sum.toDouble() / (sa.argb.size * 255.0)
        }
    }
}

/** Per-pixel inclusion mask for a template (true = pixel belongs to the marked polygon). */
class Mask(val width: Int, val height: Int, val bits: BooleanArray) {
    init { require(bits.size == width * height) { "mask size mismatch" } }

    val count: Int get() = bits.count { it }

    operator fun get(x: Int, y: Int) = bits[y * width + x]

    fun scaled(w: Int, h: Int): Mask {
        if (w == width && h == height) return this
        val out = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            out[y * w + x] = bits[(y * height / h) * width + (x * width / w)]
        }
        return Mask(w, h, out)
    }

    companion object {
        fun full(w: Int, h: Int) = Mask(w, h, BooleanArray(w * h) { true })

        /** Opaque pixels of an ARGB raster (alpha > 127) form the mask. */
        fun fromAlpha(r: Raster) = Mask(r.width, r.height, BooleanArray(r.argb.size) { (r.argb[it] ushr 24) > 127 })

        /**
         * Rasterize a polygon given in full-frame normalized coordinates into a mask covering
         * [region] (the polygon's bounds) at w x h pixels.
         */
        fun fromPolygon(points: List<NPoint>, region: NRect, w: Int, h: Int): Mask {
            val out = BooleanArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val nx = region.left + (x + 0.5) / w * region.width
                val ny = region.top + (y + 0.5) / h * region.height
                out[y * w + x] = Polygon.contains(points, nx, ny)
            }
            return Mask(w, h, out)
        }
    }
}
