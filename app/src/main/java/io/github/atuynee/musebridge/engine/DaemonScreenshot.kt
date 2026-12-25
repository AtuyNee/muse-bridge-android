package io.github.atuynee.musebridge.engine

/**
 * Rules for the daemon's on-demand `screenshot` command (platform-neutral, unit tested).
 * Every gate must hold or the request is refused; nothing is captured "just in case".
 */
object DaemonScreenshot {
    const val MIN_WIDTH = 160
    const val MAX_WIDTH = 720
    const val DEFAULT_WIDTH = 540
    const val JPEG_QUALITY = 70
    const val MIN_INTERVAL_MS = 1000L

    /** Everything the gates look at, sampled at one moment. */
    data class Gates(
        val userAllowed: Boolean,
        val killSwitch: Boolean,
        val paused: Boolean,
        val accessibility: Boolean,
        val supported: Boolean,
        val foregroundAllowed: Boolean,
        val passwordOnScreen: Boolean
    )

    /** Null when the screenshot may be taken; otherwise (code, user-readable detail). */
    fun refusal(g: Gates, fallbackMessage: String = "screenshots need Android 11 (API 30) or newer"): Pair<String, String>? = when {
        !g.userAllowed -> "disabled" to "daemon screenshots are off; the user must turn on 'Allow daemon screenshots' on the dashboard"
        g.killSwitch -> "kill_switch" to "the emergency stop is engaged; resume automation on the phone first"
        g.paused -> "paused" to "automation is paused"
        !g.accessibility -> "accessibility_off" to "accessibility service is off"
        !g.supported -> "unsupported" to fallbackMessage
        !g.foregroundAllowed -> "blocked" to "foreground app is not on the allowlist"
        g.passwordOnScreen -> "password_field" to "a password field is on screen; screenshots are never taken then"
        else -> null
    }

    fun clampWidth(w: Int): Int = w.coerceIn(MIN_WIDTH, MAX_WIDTH)

    /** Scaled size for a [w] × [h] frame: never wider than [maxWidth], never upscaled. */
    fun scaledSize(w: Int, h: Int, maxWidth: Int): Pair<Int, Int> {
        val mw = clampWidth(maxWidth)
        if (w <= mw) return w to h
        return mw to maxOf(1, (h.toLong() * mw / w).toInt())
    }
}

/** At most one grant per [minIntervalMs]; refused calls do not push the window forward. */
class RateLimiter(private val minIntervalMs: Long) {
    private var last = Long.MIN_VALUE

    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean {
        if (last != Long.MIN_VALUE && nowMs - last < minIntervalMs) return false
        last = nowMs
        return true
    }

    /** Milliseconds until the next grant is possible (0 when free). */
    @Synchronized
    fun waitMs(nowMs: Long): Long = if (last == Long.MIN_VALUE) 0 else (last + minIntervalMs - nowMs).coerceAtLeast(0)
}

/**
 * A keyframe condition used outside a storyboard run (daemon `wait`) must name its storyboard
 * (`graph`) as well as the step. Returns (graphId, stepId), or throws with a readable message.
 */
object KeyframeRef {
    fun of(c: WaitCondition): Pair<String, String>? {
        val (graph, step) = when (c) {
            is WaitCondition.KeyframeVisible -> c.graphId to c.stepId
            is WaitCondition.KeyframeGone -> c.graphId to c.stepId
            else -> return null
        }
        require(!graph.isNullOrBlank()) { "keyframe conditions in daemon plans need 'graph' (the storyboard id) as well as 'step'" }
        require(step.isNotBlank()) { "keyframe condition needs 'step'" }
        return graph to step
    }

    /** Resolves [stepId] in [graph] or explains why it cannot be used. Never a silent pass. */
    fun resolve(graph: StoryboardGraph?, graphId: String, stepId: String): Step {
        requireNotNull(graph) { "unknown storyboard '$graphId'" }
        return requireNotNull(graph.step(stepId)) { "unknown step '$stepId' in storyboard '$graphId'" }
    }
}
