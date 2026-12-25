package io.github.atuynee.musebridge.session

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.a11y.HandleController
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.bridge.Safety
import io.github.atuynee.musebridge.engine.Instruction
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.NRect
import io.github.atuynee.musebridge.engine.NextAction
import io.github.atuynee.musebridge.engine.Polygon
import io.github.atuynee.musebridge.engine.RiskTier
import io.github.atuynee.musebridge.engine.SessionEnv
import io.github.atuynee.musebridge.engine.SessionLogic
import io.github.atuynee.musebridge.engine.SessionPhase
import io.github.atuynee.musebridge.engine.SessionState
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.ResultPolicy
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.run.AutoRunner
import io.github.atuynee.musebridge.sandbox.ShadowMode
import io.github.atuynee.musebridge.storyboard.BitmapUtil
import io.github.atuynee.musebridge.storyboard.CaptureFlow
import io.github.atuynee.musebridge.storyboard.KeyframeEditorActivity
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.teach.TeachSession

/**
 * Continuous work session: one target app + one active storyboard. Driven from the edge handle
 * (capture / mark / shadow / run / pause / finish) without returning to the home screen. The
 * handle itself lives in [HandleController]; this object owns the session state and the actions.
 * The session context is persisted so a process kill (MIUI) restores it when the accessibility
 * service reconnects (the handle comes back collapsed).
 */
object SessionController {
    private const val PREFS = "session"
    private const val KEY = "state"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cached: SessionState? = null
    /** Last status line (shown at the top of the option rail and on the home screen). */
    @Volatile var statusMessage: String = ""
        private set
    private val listeners = mutableListOf<() -> Unit>()

    fun addListener(l: () -> Unit) = synchronized(listeners) { if (l !in listeners) listeners.add(l) }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners.remove(l) }

    fun state(ctx: Context): SessionState {
        cached?.let { return it }
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        val s = raw?.let { runCatching { SessionLogic.fromMap(Json.parseObject(it)) }.getOrNull() } ?: SessionState()
        cached = s
        return s
    }

    private fun save(ctx: Context, s: SessionState) {
        cached = s
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, Json.stringify(SessionLogic.toMap(s))).apply()
        notifyChanged()
        BridgeHub.sendSession(SessionLogic.toMap(s) + ("next" to next(ctx).wire))
    }

    private fun notifyChanged() {
        main.post {
            HandleController.refresh()
            synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } }
        }
    }

    /** Shows [m] as the status line (rail header / home). */
    fun say(ctx: Context, m: String) {
        statusMessage = m
        notifyChanged()
    }

    fun env(ctx: Context): SessionEnv {
        val svc = MuseAccessibilityService.instance
        val st = BridgeSettings(ctx)
        val fg = svc?.foregroundPackage()
        return SessionEnv(
            a11y = svc != null, paused = st.paused, killSwitch = st.killSwitch,
            foregroundAllowed = st.isPackageAllowed(fg, ctx.packageName),
            screenshots = ScreenGrabber.supported
        )
    }

    fun next(ctx: Context): NextAction = SessionLogic.next(state(ctx), env(ctx))

    /** Last allowlisted app the user was in (or the first allowlisted one), used as default target. */
    fun defaultTarget(ctx: Context): String {
        val st = BridgeSettings(ctx)
        val fg = HandleController.lastFg.ifEmpty { MuseAccessibilityService.instance?.currentPackage.orEmpty() }
        if (st.isPackageAllowed(fg, ctx.packageName)) return fg
        val prev = state(ctx).target
        if (prev.isNotEmpty()) return prev
        return st.allowlist.sorted().firstOrNull().orEmpty()
    }

    /** Starts (or resumes) a session; creates a storyboard when none is given. Returns an error text or null. */
    fun start(ctx: Context, target: String, storyboardId: String? = null): String? {
        MuseAccessibilityService.instance ?: return tr("session.block_a11y")
        val store = StoryboardStore(ctx)
        val h = storyboardId?.let { store.load(it) }
            ?: store.list().firstOrNull { it.id == state(ctx).storyboardId }?.let { store.load(it.id) }
            ?: store.create(tr("session.sb_name", target.substringAfterLast('.').ifEmpty { "app" }), "session")
        val g = h.graph
        statusMessage = tr("session.started", g.name)
        save(ctx, SessionLogic.start(target, g.id, g.name, g.steps.size, g.steps.lastOrNull()?.id.orEmpty(), System.currentTimeMillis()))
        MessageCenter.attach(ctx)
        HandleController.ensureSoon("session start")
        BridgeHub.log("session started: target=$target storyboard=${g.name}")
        return null
    }

    /** Kept for older callers: the handle is rebuilt by [HandleController.onServiceConnected]. */
    fun restore(svc: MuseAccessibilityService) {
        if (state(svc).active) {
            statusMessage = tr("session.restored")
            HandleController.ensureSoon("restore")
        }
    }

    /** Home "Continue": sends the user back to the target app; the handle follows. */
    fun resumeDock(ctx: Context): Boolean {
        MuseAccessibilityService.instance ?: return false
        if (!state(ctx).active) return false
        returnToTarget(ctx)
        return true
    }

    fun stop(ctx: Context) {
        MuseAccessibilityService.instance?.teach?.stop()
        AutoRunner.stopCurrent("session stopped")
        CaptureFlow.dismiss()
        statusMessage = ""
        save(ctx, SessionLogic.stop(state(ctx)))
        BridgeHub.log("session stopped")
    }

    /** Gate shared by capture and automation: explains the block on the rail instead of failing silently. */
    private fun gate(ctx: Context, needsShot: Boolean): MuseAccessibilityService? {
        val reason = SessionLogic.blockReason(env(ctx), needsShot)
        if (reason != null) {
            say(ctx, tr(reason, MuseAccessibilityService.instance?.foregroundPackage().orEmpty()))
            return null
        }
        return MuseAccessibilityService.instance
    }

    fun allowForeground(ctx: Context): String? {
        val fg = HandleController.lastFg.takeIf { it.isNotEmpty() && it != ctx.packageName }
            ?: MuseAccessibilityService.instance?.foregroundPackage()?.takeIf { it.isNotEmpty() && it != ctx.packageName }
            ?: state(ctx).target.takeIf { it.isNotEmpty() }
        if (fg == null) { say(ctx, tr("session.allow_none")); return null }
        val st = BridgeSettings(ctx)
        st.allowlist = st.allowlist + fg
        statusMessage = tr("session.allowed", fg)
        if (state(ctx).active) save(ctx, SessionLogic.action(state(ctx), "allow")) else notifyChanged()
        return fg
    }

    /** Capture: screenshot + texts, appended as a keyframe step (placeholder whole-frame region, never taps). */
    fun capture(ctx: Context) {
        if (!state(ctx).active) { say(ctx, tr("session.mark_none")); return }
        val svc = gate(ctx, needsShot = true) ?: return
        save(ctx, SessionLogic.phase(state(ctx), SessionPhase.CAPTURING))
        HandleController.hiddenWhile { done ->
            ScreenGrabber.capture(svc) { bmp, err ->
                done()
                if (bmp == null) {
                    statusMessage = tr("capture.failed", err)
                    save(ctx, SessionLogic.phase(state(ctx), SessionPhase.IDLE, "capture_failed"))
                    return@capture
                }
                val cap = CaptureFlow.saveCapture(svc, bmp)
                val s = state(ctx)
                val store = StoryboardStore(ctx)
                val id = StoryboardStore.newStepId()
                val n = s.keyframeCount + 1
                val poly = Polygon.rect(NRect(0.0, 0.0, 1.0, 1.0))
                val frame = store.saveBitmap(s.storyboardId, "${id}_frame.jpg", BitmapUtil.scaledForDisplay(bmp, 720), png = false)
                val crop = store.saveBitmap(s.storyboardId, "${id}_crop.png", BitmapUtil.maskedCrop(bmp, poly), png = true)
                // NEVER_TAP until the user marks it: an unmarked capture can never cause an action.
                val (pre, post) = Step.defaultConditions(id, Instruction.NEVER_TAP, RiskTier.NAVIGATION.threshold, null)
                val step = Step(
                    id = id, name = tr("session.step_name", n), instruction = Instruction.NEVER_TAP, polygon = poly,
                    threshold = RiskTier.NAVIGATION.threshold, risk = RiskTier.NAVIGATION, text = null,
                    pre = pre, post = post, gesture = null, cropFile = crop, frameFile = frame, afterFile = null,
                    lastScore = null, createdAtMs = System.currentTimeMillis(), note = "unmarked session capture"
                )
                val h = store.addStep(s.storyboardId, step, "session capture from ${cap.pkg}")
                if (h == null) {
                    statusMessage = tr("kf.save_failed")
                    save(ctx, SessionLogic.phase(state(ctx), SessionPhase.IDLE, "capture_failed"))
                    return@capture
                }
                statusMessage = tr("session.captured", h.graph.steps.size, cap.pkg)
                save(ctx, SessionLogic.captured(state(ctx), id, h.graph.steps.size))
                BridgeHub.log("session keyframe ${h.graph.steps.size} captured from ${cap.pkg}")
            }
        }
    }

    /** Mark: opens the polygon editor on the last captured keyframe; saving returns to the target app. */
    fun mark(ctx: Context, stepId: String? = null) {
        val s = state(ctx)
        val id = stepId ?: s.lastStepId
        if (!s.active || id.isEmpty()) { say(ctx, tr("session.mark_none")); return }
        save(ctx, SessionLogic.phase(s, SessionPhase.MARKING))
        HandleController.collapse()
        ctx.startActivity(
            Intent(ctx, KeyframeEditorActivity::class.java)
                .putExtra(KeyframeEditorActivity.EXTRA_STORYBOARD, s.storyboardId)
                .putExtra(KeyframeEditorActivity.EXTRA_MODE, KeyframeEditorActivity.MODE_EDIT)
                .putExtra(KeyframeEditorActivity.EXTRA_STEP, id)
                .putExtra(KeyframeEditorActivity.EXTRA_RETURN_TO_TARGET, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Called by the editor after a successful save. */
    fun onMarked(ctx: Context, storyboardId: String, stepId: String, steps: Int) {
        val s = state(ctx)
        if (!s.active || s.storyboardId != storyboardId) return
        statusMessage = tr("session.marked", steps)
        save(ctx, SessionLogic.marked(s, stepId, steps))
    }

    /**
     * Brings the target app back to the front. The handle redraws on the foreground change;
     * bounded retries cover the cases where that event is missed (MIUI).
     */
    fun returnToTarget(ctx: Context) {
        val s = state(ctx)
        if (s.phase == SessionPhase.MARKING) save(ctx, SessionLogic.phase(s, SessionPhase.IDLE, s.lastAction))
        val launch = s.target.takeIf { it.isNotEmpty() }?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        HandleController.ensureSoon("return to target")
    }

    fun teach(ctx: Context) {
        val running = MuseAccessibilityService.instance?.teach
        if (running != null) { running.stop(); return }
        val svc = gate(ctx, needsShot = false) ?: return
        val s = state(ctx)
        val store = StoryboardStore(ctx)
        val session = TeachSession(svc, s.storyboardId, store) { added ->
            val count = store.load(s.storyboardId)?.graph?.steps?.size ?: s.keyframeCount
            statusMessage = tr("session.taught", added)
            save(ctx, SessionLogic.taught(state(ctx), added, count))
        }
        if (session.start()) {
            svc.teach = session
            save(ctx, SessionLogic.phase(s, SessionPhase.TEACHING))
        } else say(ctx, tr("capture.panel_failed"))
    }

    /**
     * Shadow from the handle: CHECK panel directly over the target app in front (judging frames
     * without acting). The sandbox activity remains the place for replay/step-by-step; routing
     * the rail there left the user in Settings with no panel when MIUI kept it in background.
     */
    fun shadow(ctx: Context) {
        val s = state(ctx)
        if (s.keyframeCount == 0) { say(ctx, tr("session.need_keyframes")); return }
        val svc = gate(ctx, needsShot = true) ?: return
        save(ctx, SessionLogic.phase(s, SessionPhase.SHADOWING))
        HandleController.collapse()
        ShadowMode.startOver(svc, s.storyboardId, onResult = { summary, status ->
            statusMessage = summary
            save(ctx, SessionLogic.phase(state(ctx), SessionPhase.IDLE, "shadow_done"))
            // Shadow never taps: its own statuses (never "executed"/"chosen", see ResultPolicy).
            OptionCenter.recordResult(ctx, tr("rail.shadow"), status, summary)
            BridgeHub.send(io.github.atuynee.musebridge.engine.Msg.Event("shadow_result",
                mapOf("storyboard" to s.storyboardId, "acting" to (status == ResultPolicy.SHADOW_WOULD_ACT),
                    "status" to status, "executed" to 0, "summary" to summary)))
        }, onClosed = {
            // Cancel / reconnect without a Check: back to IDLE, no result, last action unchanged.
            val now = state(ctx)
            if (now.phase == SessionPhase.SHADOWING) save(ctx, SessionLogic.phase(now, SessionPhase.IDLE, now.lastAction))
        })
    }

    fun run(ctx: Context) {
        val svc = gate(ctx, needsShot = false) ?: return
        val s = state(ctx)
        if (s.keyframeCount == 0) { say(ctx, tr("session.need_keyframes")); return }
        val started = AutoRunner(svc, s.storyboardId, 200,
            onProgress = { pr -> say(ctx, pr) }) { status, steps, detail, uiDetail ->
            val done = tr("sbx.auto_done", status, steps, uiDetail)
            statusMessage = done
            save(ctx, SessionLogic.phase(state(ctx), SessionPhase.IDLE, "run_$status"))
            // The run panel hides at the end; the outcome stays on the handle strip + history.
            OptionCenter.recordResult(ctx, s.storyboardName.ifEmpty { tr("rail.run") },
                if (status == "done") "executed" else "failed", done)
            BridgeHub.send(io.github.atuynee.musebridge.engine.Msg.Event("run_result",
                mapOf("storyboard" to s.storyboardId, "status" to status, "steps" to steps, "detail" to detail)))
        }.start()
        if (started) save(ctx, SessionLogic.phase(s, SessionPhase.RUNNING)) else say(ctx, tr("session.run_failed"))
    }

    fun togglePause(ctx: Context) {
        val paused = !BridgeSettings(ctx).paused
        Safety.setPaused(ctx, paused, "session")
        save(ctx, SessionLogic.paused(state(ctx), paused))
    }

    /** Hook for other screens (affirmation, options, package install): records the action and a status line. */
    fun note(ctx: Context, action: String, msg: String? = null) {
        if (msg != null) statusMessage = msg
        val s = state(ctx)
        if (!s.active) { notifyChanged(); return }
        save(ctx, SessionLogic.action(s, action))
    }

    /** Points the session at another storyboard (e.g. an installed package). */
    fun adopt(ctx: Context, storyboardId: String, action: String): String? {
        val s = state(ctx)
        val target = s.target.ifEmpty { defaultTarget(ctx) }
        val err = start(ctx, target, storyboardId)
        if (err == null) save(ctx, SessionLogic.action(state(ctx), action))
        return err
    }

    /** New incoming message: the handle badge/pulse updates (never opens anything by itself). */
    fun onMessage(ctx: Context) {
        notifyChanged()
    }

    /** Daemon session commands. Automation still goes through the same gates as the handle. */
    fun command(ctx: Context, cmd: String, target: String?, storyboard: String?) {
        when (cmd) {
            "start" -> start(ctx, target ?: defaultTarget(ctx), storyboard)?.let { BridgeHub.log("session_start: $it") }
            "stop" -> stop(ctx)
            "capture" -> if (state(ctx).active) capture(ctx)
            "mark" -> mark(ctx)
            "teach" -> teach(ctx)
            "shadow" -> shadow(ctx)
            "run" -> run(ctx)
            "pause" -> if (!BridgeSettings(ctx).paused) togglePause(ctx)
            // Resume from the daemon never clears the kill switch (same rule as Safety).
            "resume" -> if (BridgeSettings(ctx).paused) {
                Safety.setPaused(ctx, false, "daemon session", byUser = false)
                save(ctx, SessionLogic.paused(state(ctx), false))
            }
            // Fresh phone status on request (includes recording state and the a11y churn diagnosis).
            "status" -> BridgeHub.send(Safety.statusMsg(ctx))
        }
        BridgeHub.sendSession(SessionLogic.toMap(state(ctx)) + ("next" to next(ctx).wire))
    }
}
