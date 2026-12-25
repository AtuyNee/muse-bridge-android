package io.github.atuynee.musebridge.engine

/** Device actions. Coordinates are normalized (0..1) so plans survive resolution differences. */
sealed class Action {
    abstract val wire: String
    abstract fun body(): Map<String, Any?>
    abstract fun describe(): String

    fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>("do" to wire) + body()

    data class Tap(val x: Double, val y: Double) : Action() {
        override val wire = "tap"
        override fun body() = mapOf("x" to r4(x), "y" to r4(y))
        override fun describe() = "tap (%.3f, %.3f)".format(x, y)
    }

    data class Swipe(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val durationMs: Long = 300) : Action() {
        override val wire = "swipe"
        override fun body() = mapOf("x1" to r4(x1), "y1" to r4(y1), "x2" to r4(x2), "y2" to r4(y2), "ms" to durationMs)
        override fun describe() = "swipe (%.2f,%.2f)→(%.2f,%.2f) %dms".format(x1, y1, x2, y2, durationMs)
    }

    data class Hold(val x: Double, val y: Double, val durationMs: Long = 800) : Action() {
        override val wire = "hold"
        override fun body() = mapOf("x" to r4(x), "y" to r4(y), "ms" to durationMs)
        override fun describe() = "hold (%.3f, %.3f) %dms".format(x, y, durationMs)
    }

    data object Back : Action() {
        override val wire = "back"
        override fun body() = emptyMap<String, Any?>()
        override fun describe() = "Back"
    }

    data object Home : Action() {
        override val wire = "home"
        override fun body() = emptyMap<String, Any?>()
        override fun describe() = "Home"
    }

    /** Set text into the focused editable field, or the editable whose hint/label matches [target]. */
    data class SetText(val text: String, val target: String? = null) : Action() {
        override val wire = "set_text"
        override fun body() = mapOf("text" to text, "target" to target)
        override fun describe() = "set text (${text.length} chars)" + (target?.let { " into \"$it\"" } ?: "")
    }

    /** Click the node whose text/description matches [text] (accessibility, no coordinates). */
    data class TapText(val text: String) : Action() {
        override val wire = "tap_text"
        override fun body() = mapOf("text" to text)
        override fun describe() = "tap text \"$text\""
    }

    /** Launch an app by package name (its launcher activity). The package must be allowlisted. */
    data class LaunchApp(val pkg: String) : Action() {
        override val wire = "launch_app"
        override fun body() = mapOf("package" to pkg)
        override fun describe() = "start app $pkg"
    }

    data class WaitFor(val condition: WaitCondition, val timeoutMs: Long = 5000) : Action() {
        override val wire = "wait"
        override fun body() = mapOf("until" to condition.toJson(), "timeout_ms" to timeoutMs)
        override fun describe() = "wait until ${condition.describe()} (≤${timeoutMs}ms)"
    }

    companion object {
        fun fromJson(o: JObj): Action = when (val d = o.str("do")) {
            "tap" -> Tap(o.num("x", -1.0).checkNorm("x"), o.num("y", -1.0).checkNorm("y"))
            "swipe" -> Swipe(
                o.num("x1", -1.0).checkNorm("x1"), o.num("y1", -1.0).checkNorm("y1"),
                o.num("x2", -1.0).checkNorm("x2"), o.num("y2", -1.0).checkNorm("y2"),
                o.long("ms", 300).coerceIn(1, 10_000)
            )
            "hold" -> Hold(o.num("x", -1.0).checkNorm("x"), o.num("y", -1.0).checkNorm("y"), o.long("ms", 800).coerceIn(1, 10_000))
            "back" -> Back
            "home" -> Home
            "set_text" -> SetText(o.str("text"), o.strOrNull("target"))
            "tap_text" -> TapText(o.str("text").also { require(it.isNotEmpty()) { "tap_text needs text" } })
            "launch_app" -> LaunchApp(o.str("package").also {
                require(PACKAGE_RE.matches(it)) { "launch_app needs a valid package name" }
            })
            "wait" -> WaitFor(
                WaitCondition.fromJson(o.obj("until") ?: throw IllegalArgumentException("wait needs 'until'")),
                o.long("timeout_ms", 5000).coerceIn(100, 60_000)
            )
            else -> throw IllegalArgumentException("unknown action '$d'")
        }

        val PACKAGE_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        private fun Double.checkNorm(name: String): Double {
            require(this in 0.0..1.0) { "$name must be a normalized coordinate in 0..1" }
            return this
        }
    }
}

/**
 * A list of actions executed in order. A plan expires [ttlMs] after it was received; expired
 * plans are refused instead of executed late.
 */
data class ActionPlan(
    val id: String,
    val actions: List<Action>,
    val ttlMs: Long = 10_000,
    val receivedAtMs: Long = 0
) {
    fun isExpired(nowMs: Long) = nowMs - receivedAtMs > ttlMs

    fun describe(): String = if (actions.isEmpty()) "(no action)" else actions.joinToString(" → ") { it.describe() }

    /**
     * Checks made before action [index] runs, in order. Returns (status, detail) to stop with,
     * or null to go on. Completion wins over expiry: a plan whose last action finished after the
     * TTL ran fully and reports "ok"; an unfinished one never runs late.
     */
    fun gate(index: Int, cancelled: Boolean, paused: Boolean, nowMs: Long): Pair<String, String>? = when {
        cancelled -> "cancelled" to "stopped by user"
        index >= actions.size -> "ok" to ""
        paused -> "paused" to "automation is paused"
        isExpired(nowMs) -> "expired" to "plan expired (ttl ${ttlMs}ms); not executed late"
        else -> null
    }

    fun toJson(): Map<String, Any?> = linkedMapOf(
        "id" to id, "ttl_ms" to ttlMs, "actions" to actions.map { it.toJson() }
    )

    companion object {
        fun fromJson(o: JObj, nowMs: Long): ActionPlan = ActionPlan(
            id = o.str("id", "plan"),
            actions = o.objList("actions").map { Action.fromJson(it) },
            ttlMs = o.long("ttl_ms", 10_000).coerceIn(500, 600_000),
            receivedAtMs = nowMs
        )
    }
}
