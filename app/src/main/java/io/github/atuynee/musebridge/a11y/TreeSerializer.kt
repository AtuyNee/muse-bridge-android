package io.github.atuynee.musebridge.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.github.atuynee.musebridge.engine.NRect
import io.github.atuynee.musebridge.engine.TextNode
import io.github.atuynee.musebridge.engine.r4

/**
 * Serializes the accessibility tree to compact JSON (see docs/PROTOCOL.md "Layout tree"):
 *   c  short class name      t  text            d  content description
 *   id view id (no package)  b  [l,t,r,b] normalized bounds
 *   k  clickable  e  editable  s  scrollable  x  checked state (0/1, checkable only)
 *   p  password field (text NEVER included)
 *   ch children
 * Nodes without text, description or interaction are flattened into their parent.
 * Password field contents are never read: for isPassword nodes only "p":1 is emitted.
 */
object TreeSerializer {
    const val MAX_NODES = 600
    const val MAX_DEPTH = 40
    private const val MAX_TEXT = 300

    class Result(val tree: Map<String, Any?>, val count: Int, val truncated: Boolean)

    fun serialize(root: AccessibilityNodeInfo, screenW: Int, screenH: Int): Result {
        val counter = intArrayOf(0)
        val truncated = booleanArrayOf(false)
        val node = visit(root, screenW, screenH, 0, counter, truncated)
            ?: mapOf("c" to shortClass(root.className), "b" to listOf(0, 0, 1, 1))
        val tree = linkedMapOf<String, Any?>(
            "package" to root.packageName?.toString(),
            "w" to screenW,
            "h" to screenH,
            "count" to counter[0],
            "truncated" to truncated[0],
            "root" to node
        )
        return Result(tree, counter[0], truncated[0])
    }

    private fun visit(n: AccessibilityNodeInfo, w: Int, h: Int, depth: Int, counter: IntArray, truncated: BooleanArray): Map<String, Any?>? {
        if (!n.isVisibleToUser) return null
        if (counter[0] >= MAX_NODES || depth > MAX_DEPTH) {
            truncated[0] = true
            return null
        }
        val children = ArrayList<Map<String, Any?>>()
        for (i in 0 until n.childCount) {
            val ch = n.getChild(i) ?: continue
            visit(ch, w, h, depth + 1, counter, truncated)?.let { children.add(it) }
        }
        val password = n.isPassword
        val text = if (password) null else n.text?.toString()?.take(MAX_TEXT)?.takeIf { it.isNotBlank() }
        val desc = n.contentDescription?.toString()?.take(MAX_TEXT)?.takeIf { it.isNotBlank() }
        val interesting = text != null || desc != null || n.isClickable || n.isEditable || n.isScrollable || password || n.isCheckable
        if (!interesting) {
            // Flatten boring containers.
            return when (children.size) {
                0 -> null
                1 -> children[0]
                else -> linkedMapOf("c" to shortClass(n.className), "b" to bounds(n, w, h), "ch" to children).also { counter[0]++ }
            }
        }
        counter[0]++
        val m = linkedMapOf<String, Any?>("c" to shortClass(n.className))
        if (text != null) m["t"] = text
        if (desc != null) m["d"] = desc
        n.viewIdResourceName?.substringAfter(":id/")?.let { m["id"] = it }
        m["b"] = bounds(n, w, h)
        if (n.isClickable) m["k"] = 1
        if (n.isEditable) m["e"] = 1
        if (n.isScrollable) m["s"] = 1
        @Suppress("DEPRECATION")
        if (n.isCheckable) m["x"] = if (n.isChecked) 1 else 0
        if (password) m["p"] = 1
        if (children.isNotEmpty()) m["ch"] = children
        return m
    }

    private fun shortClass(c: CharSequence?): String = c?.toString()?.substringAfterLast('.') ?: "View"

    fun bounds(n: AccessibilityNodeInfo, w: Int, h: Int): List<Double> {
        val r = Rect()
        n.getBoundsInScreen(r)
        return norm(r, w, h).toJson()
    }

    fun norm(r: Rect, w: Int, h: Int): NRect = NRect(
        r4(r.left.toDouble() / w), r4(r.top.toDouble() / h),
        r4(r.right.toDouble() / w), r4(r.bottom.toDouble() / h)
    ).clamped()

    /**
     * Visible texts with bounds (passwords excluded) — input for the similarity engine.
     * [skipEditable]: also leave out editable fields, whose text is what the user typed (timeline
     * recording never stores typed contents).
     */
    fun textNodes(root: AccessibilityNodeInfo, w: Int, h: Int, skipEditable: Boolean = false): List<TextNode> {
        val out = ArrayList<TextNode>()
        walk(root, 0) { n ->
            if (!n.isPassword && !(skipEditable && n.isEditable)) {
                val t = n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                if (t != null) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    out.add(TextNode(t.take(MAX_TEXT), norm(r, w, h)))
                }
            }
        }
        return out
    }

    fun classNames(root: AccessibilityNodeInfo): List<String> {
        val out = ArrayList<String>()
        walk(root, 0) { n -> n.className?.let { out.add(it.toString()) } }
        return out
    }

    /** Text nearest to a screen point (px), for teach-mode context. */
    fun nearestText(root: AccessibilityNodeInfo, x: Int, y: Int, w: Int, h: Int): String? {
        val nx = x.toDouble() / w
        val ny = y.toDouble() / h
        return textNodes(root, w, h)
            .minByOrNull { it.bounds.distanceTo(nx, ny) * 10 + it.bounds.width * it.bounds.height }
            ?.takeIf { it.bounds.distanceTo(nx, ny) < 0.12 }
            ?.text
    }

    /** First visible node whose text/description matches [text] (case-insensitive). */
    fun findByText(root: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        val want = text.trim().lowercase()
        var exact: AccessibilityNodeInfo? = null
        var partial: AccessibilityNodeInfo? = null
        walk(root, 0) { n ->
            if (n.isPassword) return@walk
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()?.lowercase() ?: return@walk
            if (exact == null && t == want) exact = n
            else if (partial == null && t.contains(want)) partial = n
        }
        return exact ?: partial
    }

    fun findEditable(root: AccessibilityNodeInfo, target: String?): AccessibilityNodeInfo? {
        // Never a password field, even when it has input focus.
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (it.isEditable && !it.isPassword && target == null) return it }
        var found: AccessibilityNodeInfo? = null
        walk(root, 0) { n ->
            if (found != null || !n.isEditable || n.isPassword) return@walk
            if (target == null) {
                found = n
            } else {
                val label = listOfNotNull(n.hintText?.toString(), n.contentDescription?.toString(), n.viewIdResourceName)
                if (label.any { it.contains(target, ignoreCase = true) }) found = n
            }
        }
        return found
    }

    /**
     * True when any node under [root] is a password field. Unlike [walk] this also looks at nodes
     * not visible to the user, so it errs on the side of refusing (used to gate screenshots).
     * Hitting the node/depth cap also counts as "maybe": the caller cannot prove there is none.
     */
    fun hasPasswordField(root: AccessibilityNodeInfo): Boolean {
        var seen = 0
        fun visit(n: AccessibilityNodeInfo, depth: Int): Boolean {
            if (++seen > MAX_NODES * 4 || depth > MAX_DEPTH) return true
            if (n.isPassword) return true
            for (i in 0 until n.childCount) {
                val ch = n.getChild(i) ?: continue
                if (visit(ch, depth + 1)) return true
            }
            return false
        }
        return visit(root, 0)
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, f: (AccessibilityNodeInfo) -> Unit) {
        if (depth > MAX_DEPTH || !n.isVisibleToUser) return
        f(n)
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1, f) }
    }
}
