package io.github.atuynee.musebridge.engine

/**
 * Pure point-list editing for the keyframe polygon editor. A touch that does not move past the
 * slop adds one point (tap mode); a drag appends a freeform stroke to the existing points. Neither
 * ever erases what is already there on ACTION_DOWN. Rectangle mode turns a drag into 4 corners.
 * All coordinates are normalized (0..1).
 */
class PolygonEdit(private val maxPoints: Int = 64) {
    private val pts = mutableListOf<NPoint>()
    private val undoStack = ArrayDeque<List<NPoint>>()
    private var downAt: NPoint? = null
    private var dragging = false

    var rectMode = false
    var closed = false
        private set

    val points: List<NPoint> get() = pts.toList()
    val size: Int get() = pts.size
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val isValid: Boolean get() = pts.size >= 3

    fun set(p: List<NPoint>) {
        pts.clear(); pts.addAll(p); undoStack.clear(); closed = p.size >= 3
    }

    private fun snapshot() {
        undoStack.addLast(pts.toList())
        while (undoStack.size > 50) undoStack.removeFirst()
    }

    fun down(p: NPoint) {
        downAt = p
        dragging = false
    }

    /** [slop] = distance that turns a tap into a drag; [minStep] = min spacing of stroke points. */
    fun move(p: NPoint, slop: Double, minStep: Double) {
        val start = downAt ?: return
        if (!dragging) {
            if (dist(start, p) <= slop) return
            dragging = true
            snapshot()
            if (rectMode) return
            if (closed) closed = false
            pts.add(start)
        }
        if (rectMode) return
        val last = pts.lastOrNull()
        if (last == null || dist(last, p) > minStep) pts.add(p)
    }

    fun up(p: NPoint) {
        val start = downAt ?: return
        downAt = null
        if (!dragging) {
            addPoint(p)
            return
        }
        dragging = false
        if (rectMode) {
            pts.clear()
            pts.addAll(Polygon.rect(NRect(minOf(start.x, p.x), minOf(start.y, p.y), maxOf(start.x, p.x), maxOf(start.y, p.y))))
            closed = true
            return
        }
        if (pts.size > maxPoints) {
            val s = Polygon.simplify(pts, maxPoints)
            pts.clear(); pts.addAll(s)
        }
    }

    fun cancel() {
        downAt = null
        dragging = false
    }

    fun addPoint(p: NPoint) {
        if (pts.size >= maxPoints) return
        snapshot()
        closed = false
        pts.add(p)
    }

    fun undo(): Boolean {
        val prev = undoStack.removeLastOrNull() ?: return false
        pts.clear(); pts.addAll(prev)
        closed = false
        return true
    }

    fun clear() {
        if (pts.isEmpty()) return
        snapshot()
        pts.clear()
        closed = false
    }

    /** Marks the polygon finished; needs at least 3 points. */
    fun close(): Boolean {
        if (pts.size < 3) return false
        closed = true
        return true
    }

    private fun dist(a: NPoint, b: NPoint) = Math.hypot(a.x - b.x, a.y - b.y)
}
