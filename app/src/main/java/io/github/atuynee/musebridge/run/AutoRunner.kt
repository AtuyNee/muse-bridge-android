package io.github.atuynee.musebridge.run

import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.a11y.FloatingPanel
import io.github.atuynee.musebridge.a11y.LiveObserver
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.affirm.AffirmationOverlay
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.ConditionTracker
import io.github.atuynee.musebridge.engine.GraphLink
import io.github.atuynee.musebridge.engine.Instruction
import io.github.atuynee.musebridge.engine.MatchResult
import io.github.atuynee.musebridge.engine.Observation
import io.github.atuynee.musebridge.engine.SimilarityEngine
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.StoryboardGraph
import io.github.atuynee.musebridge.engine.Template
import io.github.atuynee.musebridge.engine.Verdict
import io.github.atuynee.musebridge.engine.WaitCondition
import io.github.atuynee.musebridge.engine.WaitStatus
import io.github.atuynee.musebridge.engine.Watchdog
import io.github.atuynee.musebridge.engine.WatchdogStatus
import io.github.atuynee.musebridge.engine.I18n
import io.github.atuynee.musebridge.engine.Lang
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.sandbox.SandboxLogic
import io.github.atuynee.musebridge.storyboard.StoryboardStore

/**
 * Basic-node runner for a mode (storyboard graph), MaaFramework-style:
 *  - the current *candidates* are the entry step, then the `next` list of the last executed step;
 *  - each observation checks candidates in order; the first recognized one (preconditions met and,
 *    for acting steps with a keyframe, the risk-tier verdict is ACT) is executed;
 *  - when nothing is recognized within the learned wait bound, `interrupt` successors are tried
 *    (and the run returns to the same candidates afterwards), then `on_error`, otherwise it
 *    escalates and stops — it never acts on an unrecognized screen;
 *  - "ask user" steps (including UNSUPPORTED imported nodes) pause for an on-screen answer.
 * Gated by pause, allowlist and the kill switch before every action.
 */
class AutoRunner(
    private val svc: MuseAccessibilityService,
    private val graphId: String,
    private val maxSteps: Int,
    private val onProgress: (String) -> Unit,
    /** [detail] is English (log, daemon RunResult); [uiDetail] is the same text in the UI language. */
    private val onDone: (status: String, steps: Int, detail: String, uiDetail: String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val store = StoryboardStore(svc)
    private val settings = BridgeSettings(svc)
    private var graph: StoryboardGraph = store.load(graphId)?.graph ?: StoryboardGraph(graphId, "missing")
    private val templates: Map<String, Template> = SandboxLogic.loadTemplates(store, graph)
    private val observer = runnerObserver(svc)
    // Backstop only: it is reset whenever the candidate set changes, and its limit is above the
    // longest learned wait bound (30 s), so interrupt / on_error fallbacks always get their turn.
    private val watchdog = Watchdog(maxUnknownObservations = Int.MAX_VALUE, maxUnknownMs = 45_000)
    private val panel = FloatingPanel(svc)

    private var candidates: List<String> = emptyList()
    private var parent: String? = null
    private var since = 0L
    private var triedInterrupt = false
    private val returnStack = ArrayDeque<List<String>>()
    private var executed = 0
    @Volatile private var stopped = false

    fun start(): Boolean {
        if (graph.steps.isEmpty()) {
            onDone("failed", 0, I18n.t(Lang.EN, "auto.no_steps"), tr("auto.no_steps"))
            return false
        }
        if (settings.paused) {
            onDone("paused", 0, I18n.t(Lang.EN, "auto.is_paused"), tr("auto.is_paused"))
            return false
        }
        current?.stopWith("auto.replaced")
        current = this
        panel.setTitle(tr("auto.title", graph.name))
        val stopLabel = tr("auto.stop_run")
        panel.setButtons(stopLabel to { stopWith("auto.stopped_by_user") }, quiet = setOf(stopLabel))
        if (!panel.show()) BridgeHub.log("auto run panel could not be shown (window manager refused the overlay); progress continues on the handle")
        candidates = listOf(graph.steps[0].id)
        since = System.currentTimeMillis()
        status(tr("auto.started", names(candidates)))
        main.post { loop() }
        return true
    }

    fun stop(reason: String) {
        if (stopped) return
        finish("stopped", reason)
    }

    private fun stopWith(key: String) {
        if (stopped) return
        finishWith("stopped", key)
    }

    private fun names(ids: List<String>) = ids.mapNotNull { graph.step(it)?.name }.joinToString(" | ").take(120)

    private fun status(msg: String) {
        panel.setMessage(tr("auto.steps_run", executed, maxSteps, msg))
        panel.show() // re-assert after a reconnect removed the old service's windows
        onProgress(msg)
    }

    /** The service instance this run started with is gone: never act through a stale binding. */
    private fun staleService(): Boolean = MuseAccessibilityService.instance !== svc

    private fun loop() {
        if (stopped) return
        if (staleService()) return finish("escalated", "accessibility service reconnected; run stopped safely")
        if (settings.paused) return finishWith("paused", "auto.was_paused")
        if (executed >= maxSteps) return finishWith("max_steps", "auto.max_steps", maxSteps)
        val steps = candidates.mapNotNull { graph.step(it) }
        val tpl = steps.mapNotNull { s -> templates[s.id]?.let { s.id to it } }.toMap()
        val needFrame = tpl.isNotEmpty() || steps.any { s -> WaitCondition.needsFrame(s.pre) }
        panel.hiddenWhile { done ->
            observer.observe(needFrame, tpl) { obs, snap ->
                done()
                if (stopped) return@observe
                // "Ask user" steps without any precondition (typically UNSUPPORTED imports) always
                // "match"; they must not pre-empt real candidates, so they are only a fallback.
                val real = steps.filterNot { isUnconditionalAsk(it) }
                val hit = real.firstOrNull { recognized(it, obs, snap.matches[it.id]) }
                val known = obs.copy(knownState = obs.knownState || hit != null)
                val wd = watchdog.observe(known)
                if (wd is WatchdogStatus.Escalate) return@observe finish("escalated", wd.reason)
                when {
                    hit != null -> execute(hit, snap.matches[hit.id])
                    real.isEmpty() && steps.isNotEmpty() -> execute(steps.first(), null)
                    else -> waitOrFallback()
                }
            }
        }
    }

    private fun isUnconditionalAsk(s: Step) = s.instruction == Instruction.ASK_USER && s.pre.isEmpty()

    private fun recognized(s: Step, obs: Observation, m: MatchResult?): Boolean {
        val preOk = ConditionTracker(s.pre, obs.timeMs, 1).update(obs) == WaitStatus.SATISFIED
        if (!preOk) return false
        if (s.plannedAction() != null && templates.containsKey(s.id)) {
            return m != null && SandboxLogic.decide(s, m)?.verdict == Verdict.ACT
        }
        // An acting step with no keyframe template needs a strong observable precondition
        // (expected text / colour / keyframe condition). Weak or empty preconditions must
        // never tap blind on an unrecognized screen; the wait bound escalates instead.
        if (s.plannedAction() != null && s.pre.none {
                it is WaitCondition.TextVisible || it is WaitCondition.ColorMatch || it is WaitCondition.KeyframeVisible
            }) return false
        return true
    }

    private fun waitOrFallback() {
        val bound = maxOf(3000L, candidates.maxOfOrNull { graph.waitBounds().boundFor(it) } ?: 5000L)
        val waited = System.currentTimeMillis() - since
        if (waited < bound) {
            status(tr("auto.waiting", names(candidates), waited / 1000, bound / 1000))
            main.postDelayed({ loop() }, 300)
            return
        }
        candidates.mapNotNull { graph.step(it) }.firstOrNull { isUnconditionalAsk(it) }?.let { ask ->
            return execute(ask, null)
        }
        val p = parent
        if (p != null && !triedInterrupt) {
            val ints = graph.successors(p, GraphLink.KIND_INTERRUPT)
            if (ints.isNotEmpty()) {
                triedInterrupt = true
                returnStack.addLast(candidates)
                switchTo(ints, p, tr("auto.trying_interrupt"))
                return
            }
        }
        val errs = p?.let { graph.successors(it, GraphLink.KIND_ERROR) } ?: emptyList()
        if (errs.isNotEmpty()) {
            switchTo(errs, p, tr("auto.following_error"))
            triedInterrupt = true
            return
        }
        finishWith("escalated", "auto.nothing", bound, names(candidates))
    }

    private fun switchTo(ids: List<String>, from: String?, why: String) {
        candidates = ids
        parent = from
        since = System.currentTimeMillis()
        watchdog.reset()
        status("$why: ${names(ids)}")
        main.postDelayed({ loop() }, 200)
    }

    private fun execute(s: Step, m: MatchResult?) {
        when (s.instruction) {
            Instruction.ASK_USER -> {
                val q = tr("auto.ask_q", graph.name, s.name) + (s.note?.let { "\n$it" } ?: "")
                status(tr("auto.asking", s.name))
                val shown = AffirmationOverlay.showLocal(svc, q, listOf(tr("auto.done_continue"), tr("auto.stop_run")), 120_000) { choice, _ ->
                    if (choice == 0) afterStep(s) else finishWith("stopped", "auto.user_stopped", s.name)
                }
                if (!shown) finishWith("failed", "auto.no_overlay")
                return
            }
            else -> Unit
        }
        val action = SandboxLogic.liveAction(s, m)
        if (action == null) return afterStep(s)
        if (settings.paused) return finishWith("paused", "auto.was_paused")
        if (action !is io.github.atuynee.musebridge.engine.Action.LaunchApp) {
            val pkg = svc.foregroundPackage()
            if (!settings.isPackageAllowed(pkg, svc.packageName)) return finishWith("blocked", "auto.not_allowed", pkg)
        }
        if (staleService()) return finish("escalated", "accessibility service reconnected; run stopped safely")
        status("${s.name}: ${action.describe()}")
        panel.hide()
        main.postDelayed({
            if (stopped) return@postDelayed
            svc.executor.perform(action) { ok, detail ->
                if (stopped) return@perform
                panel.show()
                if (!ok) return@perform finish("failed", "${s.name}: $detail")
                waitPost(s, System.currentTimeMillis())
            }
        }, 150)
    }

    private fun waitPost(s: Step, dispatched: Long) {
        val bound = graph.waitBounds().boundFor(s.id)
        val post = if (ScreenGrabber.supported) s.post else WaitCondition.withoutFrames(s.post)
        val tracker = ConditionTracker(post, dispatched, bound)
        fun poll() {
            if (stopped) return
            observer.observe(post.any { it is WaitCondition.FrameStable }, emptyMap()) { obs, _ ->
                when (tracker.update(obs)) {
                    WaitStatus.SATISFIED -> {
                        store.recordTiming(graphId, s.id, System.currentTimeMillis() - dispatched)
                        graph = store.load(graphId)?.graph ?: graph
                        afterStep(s)
                    }
                    WaitStatus.WAITING -> main.postDelayed({ poll() }, 120)
                    else -> finishWith("escalated", "auto.not_settled", s.name, bound)
                }
            }
        }
        poll()
    }

    private fun afterStep(s: Step) {
        if (stopped) return
        executed++
        BridgeHub.send(io.github.atuynee.musebridge.engine.Msg.Event("mode_progress",
            mapOf("storyboard" to graphId, "step" to s.id, "name" to s.name, "executed" to executed)))
        if (s.note?.startsWith("StopTask") == true) return finishWith("done", "auto.stop_task", s.name)
        val next = graph.successors(s.id)
        triedInterrupt = false
        when {
            next.isNotEmpty() -> switchTo(next, s.id, tr("auto.after", s.name))
            returnStack.isNotEmpty() -> switchTo(returnStack.removeLast(), parent, tr("auto.back_to"))
            else -> finishWith("done", "auto.finished", s.name)
        }
    }

    /** Ends the run with a string-table message: English for log + daemon, UI language for the screen. */
    private fun finishWith(statusText: String, key: String, vararg args: Any?) =
        finish(statusText, I18n.t(Lang.EN, key, *args), tr(key, *args))

    private fun finish(statusText: String, detail: String, uiDetail: String = detail) {
        if (stopped) return
        stopped = true
        panel.hide()
        if (current === this) current = null
        BridgeHub.log("auto run ${graph.name}: $statusText — $detail")
        onDone(statusText, executed, detail, uiDetail)
    }

    companion object {
        @Volatile var current: AutoRunner? = null
            private set

        /** Frame capture + matching settings of auto runs; daemon keyframe waits use the same. */
        fun runnerObserver(svc: MuseAccessibilityService) = LiveObserver(svc, SimilarityEngine(workWidth = 192), rasterWidth = 360)

        fun stopCurrent(reason: String) {
            val r = current ?: return
            Handler(Looper.getMainLooper()).post { r.stop(reason) }
        }
    }
}
