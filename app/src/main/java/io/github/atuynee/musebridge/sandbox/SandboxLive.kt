package io.github.atuynee.musebridge.sandbox

import android.app.Activity
import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.a11y.FloatingPanel
import io.github.atuynee.musebridge.a11y.LiveObserver
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.a11y.ShadowMarker
import io.github.atuynee.musebridge.a11y.ShadowRegion
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.Action
import io.github.atuynee.musebridge.engine.ConditionTracker
import io.github.atuynee.musebridge.engine.Decision
import io.github.atuynee.musebridge.engine.Instruction
import io.github.atuynee.musebridge.engine.MatchResult
import io.github.atuynee.musebridge.engine.Once
import io.github.atuynee.musebridge.engine.ResultPolicy
import io.github.atuynee.musebridge.engine.ShadowPlan
import io.github.atuynee.musebridge.engine.SimilarityEngine
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.StoryboardGraph
import io.github.atuynee.musebridge.engine.Template
import io.github.atuynee.musebridge.engine.Verdict
import io.github.atuynee.musebridge.engine.WaitStatus
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.engine.uiLabel
import io.github.atuynee.musebridge.storyboard.CaptureFlow
import io.github.atuynee.musebridge.storyboard.StoryboardStore

/** Helpers shared by replay, shadow and step-by-step modes. */
object SandboxLogic {
    val engine = SimilarityEngine()

    /**
     * The action a step would perform given where its keyframe was actually found: taps follow
     * the matched region (drift-corrected), taught swipes/holds are shifted by the same drift.
     */
    fun liveAction(step: Step, match: MatchResult?): Action? {
        val planned = step.plannedAction() ?: return null
        if (match == null) return planned
        val dx = match.matchedRegion.centerX - step.region.centerX
        val dy = match.matchedRegion.centerY - step.region.centerY
        fun cx(v: Double) = (v + dx).coerceIn(0.0, 1.0)
        fun cy(v: Double) = (v + dy).coerceIn(0.0, 1.0)
        return when (planned) {
            is Action.Tap -> Action.Tap(cx(planned.x), cy(planned.y))
            is Action.Hold -> planned.copy(x = cx(planned.x), y = cy(planned.y))
            is Action.Swipe -> planned.copy(x1 = cx(planned.x1), y1 = cy(planned.y1), x2 = cx(planned.x2), y2 = cy(planned.y2))
            is Action.MultiSwipe -> planned.copy(strokes = planned.strokes.map {
                it.copy(x1 = cx(it.x1), y1 = cy(it.y1), x2 = cx(it.x2), y2 = cy(it.y2))
            })
            else -> planned
        }
    }

    fun point(a: Action?): Pair<Double, Double>? = when (a) {
        is Action.Tap -> a.x to a.y
        is Action.Hold -> a.x to a.y
        is Action.Swipe -> a.x1 to a.y1
        is Action.MultiSwipe -> a.strokes.first().let { it.x1 to it.y1 }
        else -> null
    }

    fun decide(step: Step, match: MatchResult?): Decision? =
        match?.let { engine.decide(it, step.risk, step.threshold) }

    fun loadTemplates(store: StoryboardStore, g: StoryboardGraph): Map<String, Template> =
        g.steps.mapNotNull { s -> store.template(g.id, s)?.let { s.id to it } }.toMap()
}

/**
 * Shadow mode: a floating "CHECK SCREEN" button over any app. Each check scores every keyframe
 * step and evaluates every colour (ColorMatch) step on the live screen, outlines colour search
 * areas with matched / not matched and the pixel fraction, and draws a marker where the best step
 * *would* act. Nothing is ever tapped.
 */
object ShadowMode {
    /** Colour steps outlined per check (each check also lists the rest in the panel). */
    private const val MAX_COLOR_MARKS = 3

    /** From the sandbox screen: panel over whatever app the user opens next. */
    fun start(activity: Activity, graphId: String, onResult: (String) -> Unit) {
        val store = StoryboardStore(activity)
        val g = store.load(graphId)?.graph ?: return
        if (!ScreenGrabber.supported) {
            onResult(tr("shadow.needs_shots", tr("shot.fallback")))
            return
        }
        val templates = SandboxLogic.loadTemplates(store, g)
        val entries = ShadowPlan.entries(g, templates.keys)
        if (entries.isEmpty()) {
            onResult(tr("shadow.no_steps"))
            return
        }
        var observer: LiveObserver? = null
        CaptureFlow.floating(activity, tr("shadow.title"), tr("shadow.msg"), tr("shadow.btn")) { svc, panel, done ->
            val obsr = observer ?: LiveObserver(svc).also { observer = it }
            check(svc, panel, entries, templates, obsr, done) { summary, _ -> onResult(tr("shadow.result", summary)) }
        }
    }

    /**
     * From the edge handle, directly over the target app already in front: CHECK panel appears
     * here (no detour through the sandbox activity, which MIUI may keep in the background).
     *
     * Contract: [onResult] fires once per finished Check with the summary and a shadow status
     * ([ResultPolicy.SHADOW_WOULD_ACT] / [ResultPolicy.SHADOW_NO_ACT] / [ResultPolicy.SHADOW_ERROR]);
     * nothing is ever tapped. [onClosed] fires exactly once, last, when the panel goes away for
     * any reason (Cancel, accessibility reconnect, stale tap, panel refused, nothing to check).
     * Closing never reports a result by itself.
     */
    fun startOver(
        svc: MuseAccessibilityService, graphId: String,
        onResult: (summary: String, status: String) -> Unit, onClosed: () -> Unit
    ) {
        active?.close("replaced by a new shadow panel")
        val store = StoryboardStore(svc)
        val g = store.load(graphId)?.graph
        val templates = g?.let { SandboxLogic.loadTemplates(store, it) }.orEmpty()
        val entries = g?.let { ShadowPlan.entries(it, templates.keys) }.orEmpty()
        val early = when {
            g == null || entries.isEmpty() -> tr("shadow.no_steps")
            !ScreenGrabber.supported -> tr("shadow.needs_shots", tr("shot.fallback"))
            else -> null
        }
        if (early != null) {
            onResult(early, ResultPolicy.SHADOW_ERROR)
            onClosed()
            return
        }
        val panel = FloatingPanel(svc)
        val run = Active(svc, panel, onClosed)
        panel.setTitle(tr("shadow.title"))
        panel.setMessage(tr("shadow.msg"))
        val cancel = tr("common.cancel")
        val observer = LiveObserver(svc)
        panel.setButtons(
            tr("shadow.btn") to {
                // A tap through a stale binding never checks: the panel just closes.
                if (MuseAccessibilityService.instance !== svc) run.close("accessibility reconnected")
                else if (!run.closed) panel.hiddenWhile { done ->
                    check(svc, panel, entries, templates, observer, done) { summary, status ->
                        if (!run.closed) onResult(summary, status)
                    }
                }
            },
            cancel to { run.close("cancelled") },
            quiet = setOf(cancel)
        )
        active = run
        if (!panel.show()) {
            BridgeHub.log("shadow panel could not be shown (window manager refused the overlay)")
            onResult(tr("capture.panel_failed"), ResultPolicy.SHADOW_ERROR)
            run.close("panel refused")
        }
    }

    /** Accessibility binding [svc] went away: its shadow panel is gone too (no result). */
    fun onServiceGone(svc: MuseAccessibilityService) {
        active?.takeIf { it.svc === svc }?.close("accessibility service gone")
    }

    @Volatile private var active: Active? = null

    private class Active(val svc: MuseAccessibilityService, val panel: FloatingPanel, val onClosed: () -> Unit) {
        private val once = Once()
        val closed: Boolean get() = once.done

        fun close(reason: String) {
            if (!once.fire()) return
            if (active === this) active = null
            runCatching { panel.hide() }
            BridgeHub.log("shadow panel closed ($reason)")
            onClosed()
        }
    }

    private fun check(
        svc: MuseAccessibilityService, panel: FloatingPanel,
        entries: List<ShadowPlan.Entry>, templates: Map<String, Template>,
        observer: LiveObserver, done: () -> Unit, onResult: (summary: String, status: String) -> Unit
    ) {
        observer.observe(true, templates) { obs, snap ->
            done()
            if (snap.error != null) {
                panel.setMessage(tr("shadow.error", snap.error))
                onResult(tr("shadow.error", snap.error), ResultPolicy.SHADOW_ERROR)
                return@observe
            }
            val lines = mutableListOf<String>()
            val judgements = mutableListOf<ShadowPlan.Judgement>()
            for (e in entries) {
                val st = e.step
                val m = snap.matches[st.id]
                if (e.kind != ShadowPlan.Kind.COLOR && m == null) continue
                val j = ShadowPlan.judge(e, m, m?.let { SandboxLogic.engine.decide(it, st.risk, st.threshold) }, obs.frame)
                judgements.add(j)
                val kf = m?.let { "%.2f ".format(it.score) } ?: ""
                val checks = j.colors
                val col = when {
                    e.colors.isEmpty() -> ""
                    checks == null -> tr("shadow.color_noframe")
                    else -> tr("shadow.color", checks.joinToString("; ") { it.describe() })
                }
                lines.add("${st.name}: $kf${if (j.acting) tr("shadow.act") else tr("shadow.no")}$col")
            }
            val (w, h) = svc.screenSize()
            val b = ShadowPlan.best(judgements)
            judgements.filter { !it.colors.isNullOrEmpty() }.take(MAX_COLOR_MARKS).forEach { j ->
                j.colors.orEmpty().forEach { c ->
                    val r = c.condition.roi.clamped()
                    val pct = "%.3f%%".format(c.fraction * 100)
                    ShadowRegion.flash(svc, (r.left * w).toFloat(), (r.top * h).toFloat(), (r.right * w).toFloat(), (r.bottom * h).toFloat(),
                        "${j.entry.step.name.take(20)} · ${if (c.matched) tr("shadow.matched") else tr("shadow.not_matched")} $pct", c.matched)
                }
                if (j !== b) {
                    val a = SandboxLogic.liveAction(j.entry.step, j.match)
                    SandboxLogic.point(a)?.let { pt ->
                        ShadowMarker.flash(svc, (pt.first * w).toFloat(), (pt.second * h).toFloat(),
                            tr("shadow.plan", a?.describe() ?: ""), j.acting)
                    }
                }
            }
            val summary = if (b == null) {
                tr("shadow.none")
            } else {
                val a = SandboxLogic.liveAction(b.entry.step, b.match)
                val pt = SandboxLogic.point(a)
                if (pt != null) {
                    ShadowMarker.flash(svc, (pt.first * w).toFloat(), (pt.second * h).toFloat(),
                        tr(if (b.acting) "shadow.would_marker" else "shadow.candidate", a?.describe() ?: ""), b.acting)
                }
                val planned = a?.describe() ?: tr("common.observe")
                if (b.acting) tr("shadow.would_run", b.entry.step.name, planned)
                else tr("shadow.would_not", b.reason, b.entry.step.name, planned)
            }
            panel.setMessage(summary + "\n" + lines.take(6).joinToString("\n"))
            onResult(summary, ResultPolicy.shadowStatus(b?.acting == true))
            BridgeHub.log("shadow: $summary")
        }
    }
}

/**
 * Step-by-step mode: one step at a time with explicit approval. A check older than
 * [CHECK_TTL_MS] cannot be approved (the screen may have changed) — press Check again.
 */
class StepByStep(
    private val activity: Activity,
    private val graphId: String,
    private val onResult: (String) -> Unit
) {
    private val store = StoryboardStore(activity)
    private val main = Handler(Looper.getMainLooper())
    private var graph: StoryboardGraph = store.load(graphId)!!.graph
    private val templates = SandboxLogic.loadTemplates(store, graph)
    private var index = 0
    private var lastMatch: MatchResult? = null
    private var lastDecision: Decision? = null
    private var lastPreOk = false
    private var checkedAt = 0L
    private var running = false
    /** Set by Stop; a pending post-condition wait must not bring the panel back afterwards. */
    private var stopped = false
    private lateinit var svc: MuseAccessibilityService
    private lateinit var panel: FloatingPanel
    private lateinit var observer: LiveObserver

    fun start() {
        if (graph.steps.isEmpty()) {
            onResult(tr("sbs.no_steps"))
            return
        }
        val s = CaptureFlow.requireService(activity) ?: return
        svc = s
        stopped = false
        observer = LiveObserver(s)
        panel = FloatingPanel(s)
        panel.setTitle(tr("sbs.title"))
        render(tr("sbs.start_msg"))
        if (!panel.show()) return
        activity.moveTaskToBack(true)
    }

    private val step: Step get() = graph.steps[index]
    /** Other "next" branches of the step just finished (branching / imported graphs). */
    private var alternatives: List<String> = emptyList()

    /** Moves along the graph: the first "next" edge; extra edges are offered as "Go to" buttons. */
    private fun advance() {
        val from = graph.steps.getOrNull(index)
        val next = if (from == null) emptyList() else graph.successors(from.id)
        alternatives = next.drop(1)
        index = next.firstOrNull()?.let { id -> graph.steps.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: graph.steps.size
    }

    private fun jump(id: String) {
        index = graph.steps.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        alternatives = emptyList()
        clearCheck()
        render(tr("sbs.switched"))
    }

    private fun render(msg: String) {
        if (index >= graph.steps.size) {
            panel.setMessage(tr("sbs.all_done", graph.steps.size, msg))
            panel.setButtons(tr("common.close") to { stop() })
            return
        }
        val s = step
        val note = s.note?.let { "\n$it" } ?: ""
        val alt = if (alternatives.isEmpty()) "" else "\n" + tr("sbs.other_branches", alternatives.mapNotNull { graph.step(it)?.name }.joinToString(" | "))
        panel.setMessage(tr("sbs.step_msg", index + 1, graph.steps.size, s.name, s.instruction.uiLabel,
            s.plannedAction()?.describe() ?: tr("common.observe")) + "$note$alt\n$msg")
        val stopLabel = tr("sbs.stop")
        val buttons = mutableListOf<Pair<String, () -> Unit>>(
            tr("sbs.check") to { check() },
            tr("sbs.approve") to { approve() },
            tr("sbs.skip") to { advance(); clearCheck(); render(tr("sbs.skipped")) },
            stopLabel to { stop() }
        )
        alternatives.take(3).forEach { id -> buttons.add(tr("sbs.goto", graph.step(id)?.name?.take(18) ?: id) to { jump(id) }) }
        panel.setButtons(*buttons.toTypedArray(), quiet = setOf(stopLabel))
    }

    private fun stop() {
        stopped = true
        running = false
        panel.hide()
    }

    private fun clearCheck() {
        lastMatch = null
        lastDecision = null
        lastPreOk = false
        checkedAt = 0
    }

    private fun check() {
        if (running) return
        val s = step
        val tpl = templates[s.id]
        panel.hiddenWhile { done ->
            val needFrame = tpl != null || io.github.atuynee.musebridge.engine.WaitCondition.needsFrame(s.pre)
            observer.observe(needFrame, if (tpl != null) mapOf(s.id to tpl) else emptyMap()) { obs, snap ->
                done()
                val m = snap.matches[s.id]
                lastMatch = m
                lastDecision = SandboxLogic.decide(s, m)
                val tracker = ConditionTracker(s.pre, obs.timeMs, 1)
                lastPreOk = tracker.update(obs) == WaitStatus.SATISFIED
                checkedAt = System.currentTimeMillis()
                val a = SandboxLogic.liveAction(s, m)
                val (w, h) = svc.screenSize()
                SandboxLogic.point(a)?.let { pt ->
                    ShadowMarker.flash(svc, (pt.first * w).toFloat(), (pt.second * h).toFloat(), a?.describe() ?: "", lastDecision?.verdict == Verdict.ACT)
                }
                val scoreText = m?.summary() ?: (snap.error ?: tr("sbs.no_kf"))
                render(tr("sbs.check_result", scoreText, lastDecision?.verdict ?: tr("sbs.na"), if (lastPreOk) tr("sbs.met") else tr("sbs.not_met")))
                onResult(tr("sbs.check_log", index + 1, scoreText))
            }
        }
    }

    private fun approve() {
        if (running) return
        val s = step
        val now = System.currentTimeMillis()
        if (checkedAt == 0L || now - checkedAt > CHECK_TTL_MS) {
            render(tr("sbs.check_stale", CHECK_TTL_MS / 1000))
            return
        }
        when (s.instruction) {
            Instruction.ASK_USER, Instruction.NEVER_TAP, Instruction.WAIT_APPEAR, Instruction.WAIT_DISAPPEAR -> {
                if (!lastPreOk && s.instruction != Instruction.ASK_USER && s.instruction != Instruction.NEVER_TAP) {
                    render(tr("sbs.cond_not_met", s.pre.joinToString { it.describe() }))
                    return
                }
                advance()
                clearCheck()
                render(tr("sbs.accepted", s.instruction.uiLabel))
                return
            }
            else -> Unit
        }
        val d = lastDecision
        val keyframeOk = templates[s.id] == null || d?.verdict == Verdict.ACT
        if (!keyframeOk || !lastPreOk) {
            render(tr("sbs.refusing", d?.reason ?: tr("sbs.pre_not_met")))
            return
        }
        val settings = BridgeSettings(activity)
        if (settings.paused) {
            render(tr("sbs.paused"))
            return
        }
        val pkg = svc.foregroundPackage()
        if (!settings.isPackageAllowed(pkg, activity.packageName)) {
            render(tr("sbs.not_allowed", pkg))
            return
        }
        val a = SandboxLogic.liveAction(s, lastMatch) ?: return
        running = true
        panel.hide() // keep the panel out of the gesture's way
        main.postDelayed({
            if (stopped) return@postDelayed
            svc.executor.perform(a) { ok, detail ->
                val dispatched = System.currentTimeMillis()
                if (stopped) return@perform
                if (!ok) {
                    running = false
                    panel.show()
                    render(tr("sbs.action_failed", detail))
                    return@perform
                }
                waitPost(s, dispatched)
            }
        }, 150)
    }

    private fun waitPost(s: Step, dispatched: Long) {
        val bound = graph.waitBounds().boundFor(s.id)
        val post = if (ScreenGrabber.supported) s.post else io.github.atuynee.musebridge.engine.WaitCondition.withoutFrames(s.post)
        val tracker = ConditionTracker(post, dispatched, bound)
        fun poll() {
            if (stopped) return
            if (BridgeSettings(activity).paused) {
                running = false
                panel.show()
                render(tr("sbs.paused_wait"))
                return
            }
            observer.observe(post.any { it is io.github.atuynee.musebridge.engine.WaitCondition.FrameStable }, emptyMap()) { obs, _ ->
                if (stopped) return@observe
                when (tracker.update(obs)) {
                    WaitStatus.SATISFIED -> {
                        val took = System.currentTimeMillis() - dispatched
                        store.recordTiming(graphId, s.id, took)
                        graph = store.load(graphId)?.graph ?: graph
                        running = false
                        advance()
                        clearCheck()
                        panel.show()
                        render(tr("sbs.done_in", took, bound))
                        onResult(tr("sbs.done_log", s.name, took))
                    }
                    WaitStatus.WAITING -> main.postDelayed({ poll() }, 120)
                    else -> {
                        running = false
                        panel.show()
                        render(tr("sbs.escalate", bound))
                        onResult(tr("sbs.escalate_log", s.name, bound))
                    }
                }
            }
        }
        poll()
    }

    companion object {
        const val CHECK_TTL_MS = 5000L
    }
}
