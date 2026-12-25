package io.github.atuynee.musebridge.session

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import io.github.atuynee.musebridge.a11y.FloatingPanel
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
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.run.AutoRunner
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.storyboard.BitmapUtil
import io.github.atuynee.musebridge.storyboard.CaptureFlow
import io.github.atuynee.musebridge.storyboard.KeyframeEditorActivity
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.teach.TeachSession

/**
 * Continuous work session: one target app + one active storyboard, driven from a persistent dock
 * overlay (capture / mark / teach / shadow / run / pause / stop) without returning to the dashboard.
 * The session context is persisted so a process kill (MIUI) restores it when the accessibility
 * service reconnects.
 */
object SessionController {
    private const val PREFS = "session"
    private const val KEY = "state"
    private val main = Handler(Looper.getMainLooper())
    private var dock: FloatingPanel? = null
    @Volatile private var cached: SessionState? = null
    private var message: String = ""
    /** Message panel state: collapsed by default so the dock never covers the target app. */
    private var msgOpen = false
    private var msgHistory = false
    private var replyTo: String? = null
    private var draft: android.widget.EditText? = null
    private val listeners = mutableListOf<() -> Unit>()

    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners.add(l) }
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
        main.post {
            render(ctx)
            synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } }
        }
        BridgeHub.sendSession(SessionLogic.toMap(s) + ("next" to next(ctx).wire))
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
        val fg = MuseAccessibilityService.instance?.currentPackage.orEmpty()
        if (st.isPackageAllowed(fg, ctx.packageName)) return fg
        val prev = state(ctx).target
        if (prev.isNotEmpty()) return prev
        return st.allowlist.sorted().firstOrNull().orEmpty()
    }

    /** Starts (or resumes) a session; creates a storyboard when none is given. Returns an error text or null. */
    fun start(ctx: Context, target: String, storyboardId: String? = null): String? {
        val svc = MuseAccessibilityService.instance ?: return tr("session.block_a11y")
        val store = StoryboardStore(ctx)
        val h = storyboardId?.let { store.load(it) }
            ?: store.list().firstOrNull { it.id == state(ctx).storyboardId }?.let { store.load(it.id) }
            ?: store.create(tr("session.sb_name", target.substringAfterLast('.').ifEmpty { "app" }), "session")
        val g = h.graph
        save(ctx, SessionLogic.start(target, g.id, g.name, g.steps.size, g.steps.lastOrNull()?.id.orEmpty(), System.currentTimeMillis()))
        message = tr("session.started", g.name)
        showDock(svc)
        BridgeHub.log("session started: target=$target storyboard=${g.name}")
        return null
    }

    /** Re-shows the dock after the service (re)connects, if a session was active. */
    fun restore(svc: MuseAccessibilityService) {
        if (state(svc).active) main.post { message = tr("session.restored"); showDock(svc) }
    }

    fun resumeDock(ctx: Context): Boolean {
        val svc = MuseAccessibilityService.instance ?: return false
        if (!state(ctx).active) return false
        showDock(svc)
        return true
    }

    fun stop(ctx: Context) {
        MuseAccessibilityService.instance?.teach?.stop()
        AutoRunner.stopCurrent("session stopped")
        CaptureFlow.dismiss()
        msgOpen = false
        dock?.hide()
        dock = null
        save(ctx, SessionLogic.stop(state(ctx)))
        BridgeHub.log("session stopped")
    }

    private fun showDock(svc: MuseAccessibilityService) {
        MessageCenter.attach(svc)
        MessageCenter.addListener(msgListener)
        val p = dock ?: FloatingPanel(svc, Gravity.BOTTOM).also { dock = it }
        render(svc)
        if (!p.show()) BridgeHub.log("session dock could not be shown")
    }

    private fun setMessage(ctx: Context, m: String) {
        message = m
        main.post { render(ctx) }
    }

    private fun render(ctx: Context) {
        val p = dock ?: return
        val s = state(ctx)
        if (!s.active) return
        val env = env(ctx)
        p.setTitle(tr("session.dock_title", s.target.substringAfterLast('.'), s.storyboardName))
        p.setMessage(tr("session.dock_status", s.keyframeCount, s.unmarked, tr("session.phase_${s.phase.wire}")) +
            "\n" + tr("session.next", tr("session.next_${SessionLogic.next(s, env).wire}")) +
            (if (message.isNotEmpty()) "\n" + message else ""))
        val paused = env.paused
        val teaching = MuseAccessibilityService.instance?.teach != null
        val stop = tr("session.btn_stop")
        renderMessages(ctx, p)
        val unread = MessageCenter.unread(ctx)
        p.setButtons(
            tr(if (msgOpen) "msg.btn_hide" else "msg.btn_open", if (unread > 0) " ($unread)" else "") to { toggleMessages(ctx) },
            tr("session.btn_capture") to { capture(ctx) },
            tr("session.btn_mark") to { mark(ctx) },
            tr(if (teaching) "session.btn_teach_stop" else "session.btn_teach") to { teach(ctx) },
            tr("session.btn_shadow") to { shadow(ctx) },
            tr("session.btn_run") to { run(ctx) },
            tr(if (paused) "session.btn_resume" else "session.btn_pause") to { togglePause(ctx) },
            tr("session.btn_allow") to { allowForeground(ctx) },
            stop to { stop(ctx) },
            quiet = setOf(stop)
        )
    }

    private val msgListener: () -> Unit = { app?.let { render(it) } }
    private var app: Context? = null

    /** New incoming message: badge updates; urgent ones open the compact panel (never full-screen). */
    fun onMessage(ctx: Context) {
        app = ctx.applicationContext
        val waiting = io.github.atuynee.musebridge.engine.MessageLogic.waiting(MessageCenter.store(ctx))
        if (!msgOpen && waiting.firstOrNull()?.urgent == true && state(ctx).active) msgOpen = true
        render(ctx)
    }

    private fun toggleMessages(ctx: Context) {
        msgOpen = !msgOpen
        if (!msgOpen) { replyTo = null; msgHistory = false }
        render(ctx)
    }

    private fun statusLabel(m: io.github.atuynee.musebridge.engine.ThreadMsg): String = tr("msg.st_${m.status.wire}")

    /** Compact message section: connection + queue, waiting question with choices, reply/compose box. */
    private fun renderMessages(ctx: Context, p: FloatingPanel) {
        app = ctx.applicationContext
        val box = p.extra
        box.removeAllViews()
        p.setFocusable(msgOpen)
        if (!msgOpen) { draft = null; return }
        val ML = io.github.atuynee.musebridge.engine.MessageLogic
        val ui = io.github.atuynee.musebridge.ui.Flat
        val st = MessageCenter.store(ctx)
        val queued = ML.pendingOutgoing(st).size
        box.addView(ui.label(ctx, if (MessageCenter.connected) tr("msg.conn_on", queued) else tr("msg.conn_off", queued),
            mono = true, sizeSp = 11f, color = if (MessageCenter.connected) ui.OK_GREEN else ui.WARN))
        val waiting = ML.waiting(st)
        val lines = if (msgHistory) ML.history(st, state(ctx).storyboardId).takeLast(12)
            else (st.messages.filter { it.dir == io.github.atuynee.musebridge.engine.MsgDir.TO_USER && !it.seen } + ML.pendingOutgoing(st)).takeLast(5)
        val texts = lines.joinToString("\n") { m ->
            val who = if (m.dir == io.github.atuynee.musebridge.engine.MsgDir.TO_USER) "Muse" else tr("msg.you")
            (if (m.urgent) "!! " else "") + "$who [${tr("msg.type_${m.type.wire}")}]: ${m.text.take(240)}  (${statusLabel(m)})"
        }
        val scroll = android.widget.ScrollView(ctx).apply {
            addView(ui.label(ctx, texts.ifEmpty { tr("msg.empty") }, mono = true, sizeSp = 11f))
        }
        box.addView(scroll, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(ctx, 130)))
        val q = waiting.firstOrNull { it.id == replyTo } ?: waiting.firstOrNull()
        replyTo = q?.id
        if (q != null) {
            box.addView(ui.label(ctx, (if (q.urgent) tr("msg.urgent") + " " else "") + tr("msg.answer_to", q.text.take(160)), sizeSp = 12f, bold = true))
            q.options.forEachIndexed { i, o ->
                val label = o.label + (o.plan?.let { " → $it" } ?: "")
                box.addView(ui.button(ctx, label, io.github.atuynee.musebridge.ui.Flat.Kind.PRIMARY) {
                    if (!MessageCenter.reply(ctx, q.id, "", i)) setMessage(ctx, tr("msg.expired"))
                    render(ctx)
                })
            }
            if (waiting.size > 1) box.addView(ui.caption(ctx, tr("msg.more_waiting", waiting.size - 1)))
        }
        val field = ui.field(ctx, tr(if (q != null) "msg.hint_reply" else "msg.hint_new"), draft?.text?.toString().orEmpty(), multiLine = true)
        draft = field
        box.addView(field)
        box.addView(ui.row(ctx,
            ui.button(ctx, tr("msg.send"), io.github.atuynee.musebridge.ui.Flat.Kind.PRIMARY) {
                val t = field.text.toString()
                if (t.isBlank()) return@button
                val ok = if (q != null) MessageCenter.reply(ctx, q.id, t, null) else MessageCenter.compose(ctx, t)
                if (ok) field.setText("") else setMessage(ctx, tr("msg.expired"))
                draft = null
                render(ctx)
            },
            ui.button(ctx, tr(if (msgHistory) "msg.btn_queue" else "msg.btn_history")) { msgHistory = !msgHistory; render(ctx) }
        ))
        box.addView(ui.caption(ctx, tr("msg.token_hint")))
        MessageCenter.markSeen(ctx)
    }

    /** Gate shared by capture and automation: explains the block in the dock instead of failing silently. */
    private fun gate(ctx: Context, needsShot: Boolean): MuseAccessibilityService? {
        val reason = SessionLogic.blockReason(env(ctx), needsShot)
        if (reason != null) {
            setMessage(ctx, tr(reason, MuseAccessibilityService.instance?.foregroundPackage().orEmpty()))
            return null
        }
        return MuseAccessibilityService.instance
    }

    fun allowForeground(ctx: Context): String? {
        val fg = MuseAccessibilityService.instance?.foregroundPackage()?.takeIf { it.isNotEmpty() && it != ctx.packageName }
            ?: state(ctx).target.takeIf { it.isNotEmpty() }
        if (fg == null) { setMessage(ctx, tr("session.allow_none")); return null }
        val st = BridgeSettings(ctx)
        st.allowlist = st.allowlist + fg
        setMessage(ctx, tr("session.allowed", fg))
        save(ctx, SessionLogic.action(state(ctx), "allow"))
        return fg
    }

    /** Capture: screenshot + texts, appended as a keyframe step (placeholder whole-frame region, never taps). */
    fun capture(ctx: Context) {
        val svc = gate(ctx, needsShot = true) ?: return
        val p = dock ?: return
        save(ctx, SessionLogic.phase(state(ctx), SessionPhase.CAPTURING))
        p.hiddenWhile { done ->
            ScreenGrabber.capture(svc) { bmp, err ->
                done()
                if (bmp == null) {
                    setMessage(ctx, tr("capture.failed", err))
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
                    setMessage(ctx, tr("kf.save_failed"))
                    save(ctx, SessionLogic.phase(state(ctx), SessionPhase.IDLE, "capture_failed"))
                    return@capture
                }
                message = tr("session.captured", h.graph.steps.size, cap.pkg)
                save(ctx, SessionLogic.captured(state(ctx), id, h.graph.steps.size))
                BridgeHub.log("session keyframe ${h.graph.steps.size} captured from ${cap.pkg}")
            }
        }
    }

    /** Mark: opens the polygon editor on the last captured keyframe; saving returns to the target app. */
    fun mark(ctx: Context, stepId: String? = null) {
        val s = state(ctx)
        val id = stepId ?: s.lastStepId
        if (!s.active || id.isEmpty()) { setMessage(ctx, tr("session.mark_none")); return }
        save(ctx, SessionLogic.phase(s, SessionPhase.MARKING))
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
        message = tr("session.marked", steps)
        save(ctx, SessionLogic.marked(s, stepId, steps))
    }

    /** Brings the target app back to the front (dock overlay stays alive above it). */
    fun returnToTarget(ctx: Context) {
        val s = state(ctx)
        if (s.phase == SessionPhase.MARKING) save(ctx, SessionLogic.phase(s, SessionPhase.IDLE, s.lastAction))
        val launch = s.target.takeIf { it.isNotEmpty() }?.let { ctx.packageManager.getLaunchIntentForPackage(it) } ?: return
        runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        main.postDelayed({ MuseAccessibilityService.instance?.let { showDock(it) } }, 300)
    }

    fun teach(ctx: Context) {
        val running = MuseAccessibilityService.instance?.teach
        if (running != null) { running.stop(); return }
        val svc = gate(ctx, needsShot = false) ?: return
        val s = state(ctx)
        val store = StoryboardStore(ctx)
        val session = TeachSession(svc, s.storyboardId, store) { added ->
            val count = store.load(s.storyboardId)?.graph?.steps?.size ?: s.keyframeCount
            message = tr("session.taught", added)
            save(ctx, SessionLogic.taught(state(ctx), added, count))
        }
        if (session.start()) {
            svc.teach = session
            save(ctx, SessionLogic.phase(s, SessionPhase.TEACHING))
        } else setMessage(ctx, tr("capture.panel_failed"))
    }

    /** Shadow lives in the preview sandbox (judging frames without acting); routed there pre-scoped. */
    fun shadow(ctx: Context) {
        val s = state(ctx)
        if (s.keyframeCount == 0) { setMessage(ctx, tr("session.need_keyframes")); return }
        save(ctx, SessionLogic.phase(s, SessionPhase.SHADOWING))
        ctx.startActivity(
            Intent(ctx, PreviewSandboxActivity::class.java)
                .putExtra(PreviewSandboxActivity.EXTRA_ID, s.storyboardId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        save(ctx, SessionLogic.phase(state(ctx), SessionPhase.IDLE, "shadow_done"))
    }

    fun run(ctx: Context) {
        val svc = gate(ctx, needsShot = false) ?: return
        val s = state(ctx)
        if (s.keyframeCount == 0) { setMessage(ctx, tr("session.need_keyframes")); return }
        val started = AutoRunner(svc, s.storyboardId, 200,
            onProgress = { pr -> setMessage(ctx, pr) }) { status, steps, _, uiDetail ->
            message = tr("sbx.auto_done", status, steps, uiDetail)
            save(ctx, SessionLogic.phase(state(ctx), SessionPhase.IDLE, "run_$status"))
        }.start()
        if (started) save(ctx, SessionLogic.phase(s, SessionPhase.RUNNING)) else setMessage(ctx, tr("session.run_failed"))
    }

    fun togglePause(ctx: Context) {
        val paused = !BridgeSettings(ctx).paused
        Safety.setPaused(ctx, paused, "session dock")
        save(ctx, SessionLogic.paused(state(ctx), paused))
    }

    /** Hook for other screens (affirmation, package install): records the action, keeps the dock. */
    fun note(ctx: Context, action: String, msg: String? = null) {
        val s = state(ctx)
        if (!s.active) return
        if (msg != null) message = msg
        save(ctx, SessionLogic.action(s, action))
    }

    /** Points the session at another storyboard (e.g. an installed package) and shows the dock. */
    fun adopt(ctx: Context, storyboardId: String, action: String): String? {
        val s = state(ctx)
        val target = s.target.ifEmpty { defaultTarget(ctx) }
        val err = start(ctx, target, storyboardId)
        if (err == null) save(ctx, SessionLogic.action(state(ctx), action))
        return err
    }

    /** Daemon session commands. Automation still goes through the same gates as the dock. */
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
        }
        BridgeHub.sendSession(SessionLogic.toMap(state(ctx)) + ("next" to next(ctx).wire))
    }
}
