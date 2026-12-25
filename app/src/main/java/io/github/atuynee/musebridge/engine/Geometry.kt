package io.github.atuynee.musebridge.engine

/** A point in normalized screen space: (0,0) top-left, (1,1) bottom-right. */
data class NPoint(val x: Double, val y: Double) {
    fun clamped() = NPoint(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
    fun toJson(): List<Double> = listOf(r4(x), r4(y))

    companion object {
        fun fromJson(any: Any?): NPoint? {
            val l = any as? List<*> ?: return null
            if (l.size < 2) return null
            val x = (l[0] as? Number)?.toDouble() ?: return null
            val y = (l[1] as? Number)?.toDouble() ?: return null
            return NPoint(x, y)
        }
    }
}

/** A rectangle in normalized screen space. */
data class NRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2.0
    val centerY get() = (top + bottom) / 2.0

    fun contains(x: Double, y: Double) = x in left..right && y in top..bottom

    fun clamped() = NRect(
        left.coerceIn(0.0, 1.0), top.coerceIn(0.0, 1.0),
        right.coerceIn(0.0, 1.0), bottom.coerceIn(0.0, 1.0)
    )

    /** Distance from (x,y) to this rectangle; 0 when inside. */
    fun distanceTo(x: Double, y: Double): Double {
        val dx = maxOf(left - x, 0.0, x - right)
        val dy = maxOf(top - y, 0.0, y - bottom)
        return Math.sqrt(dx * dx + dy * dy)
    }

    fun toJson(): List<Double> = listOf(r4(left), r4(top), r4(right), r4(bottom))

    fun describe(): String =
        "[%.2f,%.2f – %.2f,%.2f]".format(left, top, right, bottom)

    companion object {
        val FULL = NRect(0.0, 0.0, 1.0, 1.0)

        fun fromJson(any: Any?): NRect? {
            val l = any as? List<*> ?: return null
            if (l.size < 4) return null
            val v = l.take(4).map { (it as? Number)?.toDouble() ?: return null }
            return NRect(v[0], v[1], v[2], v[3])
        }

        /** Square-ish box around a point, sized relative to screen width (aspect = h/w). */
        fun around(x: Double, y: Double, sizeOfWidth: Double, aspect: Double): NRect {
            val hw = sizeOfWidth / 2.0
            val hh = hw / aspect.coerceAtLeast(0.1)
            return NRect(x - hw, y - hh, x + hw, y + hh).clamped()
        }
    }
}

object Polygon {
    fun bounds(points: List<NPoint>): NRect {
        if (points.isEmpty()) return NRect.FULL
        return NRect(
            points.minOf { it.x }, points.minOf { it.y },
            points.maxOf { it.x }, points.maxOf { it.y }
        )
    }

    /** Even-odd ray casting test. */
    fun contains(points: List<NPoint>, x: Double, y: Double): Boolean {
        if (points.size < 3) return false
        var inside = false
        var j = points.size - 1
        for (i in points.indices) {
            val pi = points[i]
            val pj = points[j]
            if ((pi.y > y) != (pj.y > y) &&
                x < (pj.x - pi.x) * (y - pi.y) / (pj.y - pi.y) + pi.x
            ) inside = !inside
            j = i
        }
        return inside
    }

    fun area(points: List<NPoint>): Double {
        if (points.size < 3) return 0.0
        var a = 0.0
        var j = points.size - 1
        for (i in points.indices) {
            a += (points[j].x + points[i].x) * (points[j].y - points[i].y)
            j = i
        }
        return Math.abs(a / 2.0)
    }

    /** Reduce a freeform finger path to at most [max] points by even decimation. */
    fun simplify(points: List<NPoint>, max: Int = 64): List<NPoint> {
        if (points.size <= max) return points
        val step = points.size.toDouble() / max
        return (0 until max).map { points[(it * step).toInt()] }
    }

    fun rect(r: NRect): List<NPoint> = listOf(
        NPoint(r.left, r.top), NPoint(r.right, r.top),
        NPoint(r.right, r.bottom), NPoint(r.left, r.bottom)
    )

    fun toJson(points: List<NPoint>): List<List<Double>> = points.map { it.toJson() }
    fun fromJson(list: List<Any?>): List<NPoint> = list.mapNotNull { NPoint.fromJson(it) }
}
