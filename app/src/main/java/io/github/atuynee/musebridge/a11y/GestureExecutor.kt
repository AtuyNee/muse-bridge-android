package io.github.atuynee.musebridge.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.Action
import io.github.atuynee.musebridge.engine.ActionPlan
import io.github.atuynee.musebridge.engine.ConditionTracker
import io.github.atuynee.musebridge.engine.WaitCondition
import io.github.atuynee.musebridge.engine.WaitStatus

/**
 * Executes actions through the accessibility service. Every step of a plan re-checks the
 * kill/pause state, the allowlist and the plan's expiry immediately before it runs, so a delayed
 * or laggy plan is refused rather than executed late.
 */
class GestureExecutor(private val svc: MuseAccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private val settings = BridgeSettings(svc)
    @Volatile private var generation = 0

    /** Cancels every running plan and wait (pending gestures finish their current stroke). */
    fun cancelAll() {
        generation++
    }

    fun runPlan(
        plan: ActionPlan,
        requireAllowlist: Boolean = true,
        onDone: (status: String, detail: String, executed: Int) -> Unit
    ) {
        val gen = generation
        fun step(i: Int) {
            if (gen != generation) return onDone("cancelled", "stopped by user", i)
            if (settings.paused) return onDone("paused", "automation is paused", i)
            if (plan.isExpired(System.currentTimeMillis())) {
                return onDone("expired", "plan expired (ttl ${plan.ttlMs}ms); not executed late", i)
            }
            if (i >= plan.actions.size) return onDone("ok", "", i)
            val a = plan.actions[i]
            if (requireAllowlist && a !is Action.WaitFor && a !is Action.LaunchApp) {
                val pkg = svc.foregroundPackage()
                if (!settings.isPackageAllowed(pkg, svc.packageName)) {
                    return onDone("blocked", "foreground app '$pkg' is not on the allowlist", i)
                }
            }
            perform(a, gen) { ok, detail ->
                if (ok) step(i + 1) else onDone("failed", "action ${i + 1} (${a.wire}): $detail", i)
            }
        }
        main.post { step(0) }
    }

    /** Runs one action; [cb] is invoked on the main thread. */
    fun perform(a: Action, gen: Int = generation, cb: (Boolean, String) -> Unit) {
        val (w, h) = svc.screenSize()
        when (a) {
            is Action.Tap -> stroke(pathAt(a.x * w, a.y * h), 60, cb)
            is Action.Hold -> stroke(pathAt(a.x * w, a.y * h), a.durationMs, cb)
            is Action.Swipe -> stroke(Path().apply {
                moveTo((a.x1 * w).toFloat(), (a.y1 * h).toFloat())
                lineTo((a.x2 * w).toFloat(), (a.y2 * h).toFloat())
            }, a.durationMs, cb)
            is Action.Back -> cb(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK), "global action refused")
            is Action.Home -> cb(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME), "global action refused")
            is Action.SetText -> {
                val root = svc.rootInActiveWindow ?: return cb(false, "no active window")
                val node = TreeSerializer.findEditable(root, a.target) ?: return cb(false, "no editable field found")
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, a.text)
                }
                cb(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args), "set text refused")
            }
            is Action.TapText -> {
                val root = svc.rootInActiveWindow ?: return cb(false, "no active window")
                val node = TreeSerializer.findByText(root, a.text) ?: return cb(false, "text \"${a.text}\" not on screen")
                var n: AccessibilityNodeInfo? = node
                while (n != null && !n.isClickable) n = n.parent
                if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    cb(true, "")
                } else {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    stroke(pathAt(r.exactCenterX().toDouble(), r.exactCenterY().toDouble()), 60, cb)
                }
            }
            is Action.WaitFor -> waitFor(a.condition, a.timeoutMs, gen, cb)
            is Action.LaunchApp -> {
                // The target app itself must be allowlisted (the foreground app may be anything).
                if (!settings.isPackageAllowed(a.pkg, svc.packageName)) return cb(false, "'${a.pkg}' is not on the allowlist")
                val launch = svc.packageManager.getLaunchIntentForPackage(a.pkg)
                    ?: return cb(false, "app '${a.pkg}' is not installed or has no launcher activity")
                try {
                    svc.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    cb(true, "")
                } catch (e: Exception) {
                    cb(false, "could not start '${a.pkg}': ${e.message}")
                }
            }
        }
    }

    private fun pathAt(x: Double, y: Double) = Path().apply { moveTo(x.toFloat(), y.toFloat()) }

    fun stroke(path: Path, durationMs: Long, cb: (Boolean, String) -> Unit) {
        val d = durationMs.coerceIn(1, GestureDescription.getMaxGestureDuration())
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, d)).build()
        val accepted = svc.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = cb(true, "")
            override fun onCancelled(gestureDescription: GestureDescription?) = cb(false, "gesture cancelled by the system")
        }, main)
        if (!accepted) cb(false, "gesture rejected (is the service enabled with gesture permission?)")
    }

    /** Polls the screen until [cond] holds; keyframe conditions belong to storyboard runs. */
    private fun waitFor(cond: WaitCondition, timeoutMs: Long, gen: Int, cb: (Boolean, String) -> Unit) {
        if (cond is WaitCondition.KeyframeVisible || cond is WaitCondition.KeyframeGone) {
            return cb(false, "keyframe conditions are evaluated in storyboard runs (preview sandbox), not in daemon plans")
        }
        val needFrame = cond is WaitCondition.FrameStable
        if (needFrame && !ScreenGrabber.supported) return cb(false, ScreenGrabber.FALLBACK_MESSAGE)
        val start = System.currentTimeMillis()
        val tracker = ConditionTracker(listOf(cond), start, timeoutMs)
        val observer = LiveObserver(svc)
        fun poll() {
            if (gen != generation) return cb(false, "cancelled")
            observer.observe(needFrame, emptyMap()) { obs, _ ->
                when (tracker.update(obs)) {
                    WaitStatus.SATISFIED -> cb(true, "")
                    WaitStatus.TIMED_OUT -> cb(false, "timed out after ${timeoutMs}ms waiting for ${cond.describe()}")
                    WaitStatus.UNSUPPORTED -> cb(false, "condition not observable on this device")
                    WaitStatus.WAITING -> main.postDelayed({ poll() }, if (needFrame) 100L else 250L)
                }
            }
        }
        poll()
    }
}
