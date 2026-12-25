package io.github.atuynee.musebridge.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.bridge.Safety
import io.github.atuynee.musebridge.engine.HomeBlocker
import io.github.atuynee.musebridge.engine.HomeInputs
import io.github.atuynee.musebridge.engine.HomeLogic
import io.github.atuynee.musebridge.engine.HomePrimary
import io.github.atuynee.musebridge.engine.OptionSource
import io.github.atuynee.musebridge.engine.Readiness
import io.github.atuynee.musebridge.engine.RecState
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.record.TimelineActivity
import io.github.atuynee.musebridge.record.TimelineRecorder
import io.github.atuynee.musebridge.record.TimelineStore
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.session.ComposeActivity
import io.github.atuynee.musebridge.session.MessageCenter
import io.github.atuynee.musebridge.session.OptionCenter
import io.github.atuynee.musebridge.session.SessionController
import io.github.atuynee.musebridge.storyboard.StoryboardListActivity
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.teach.TeachActivity

/**
 * Task home: one readiness state, at most one setup blocker (with its fix), the current work,
 * exactly one primary action, task doors and recent tasks. Setup, connection and safety
 * details live in Settings; storyboards, packages and tools in Library (bottom rail).
 */
class MainActivity : Activity() {
    private lateinit var settings: BridgeSettings
    private lateinit var body: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { runOnUiThread { if (!isFinishing) render() } }
    private var lastSig: String? = null
    /** Re-renders only when something visible changed (a11y state has no listener of its own). */
    private val tick = object : Runnable {
        override fun run() {
            val sig = signature()
            if (sig != lastSig) render()
            main.postDelayed(this, 2000)
        }
    }

    private fun signature(): String = sig(inputs())
    private fun sig(i: HomeInputs): String = "$i|${SessionController.statusMessage}|${BridgeHub.conn}|${TimelineRecorder.events}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = BridgeSettings(this)
        settings.applyLanguage() // before the first tr()
        io.github.atuynee.musebridge.a11y.A11yDiag.init(this)
        TimelineRecorder.recoverInterrupted(this)
        val col = Flat.screen(this, tr("home.title"), tr("home.subtitle"), nav = 0)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body)
        MessageCenter.attach(this)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        BridgeHub.addListener(listener)
        SessionController.addListener(listener)
        TimelineRecorder.addListener(listener)
        MessageCenter.addListener(listener)
        render()
        main.postDelayed(tick, 2000) // a11y connect/disconnect and timeouts have no listener of their own: stay fresh
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        BridgeHub.removeListener(listener)
        SessionController.removeListener(listener)
        TimelineRecorder.removeListener(listener)
        MessageCenter.removeListener(listener)
        super.onPause()
    }

    private fun inputs(): HomeInputs {
        val s = SessionController.state(this)
        return HomeInputs(
            a11yOn = MuseAccessibilityService.instance != null,
            a11yListed = MuseAccessibilityService.isEnabledInSettings(this),
            killSwitch = settings.killSwitch, paused = settings.paused,
            hasAllowed = settings.allowAll || settings.allowlist.isNotEmpty(),
            sessionActive = s.active, rec = TimelineRecorder.state,
            tasks = StoryboardStore(this).list().size, recordings = TimelineStore(this).list().size,
            waitingOptions = OptionCenter.all(this).count { it.source != OptionSource.LOCAL },
            unread = MessageCenter.unread(this),
            museConfigured = settings.isConfigured, museConnected = MessageCenter.connected,
            a11yRestarting = MuseAccessibilityService.restarting()
        )
    }

    private fun render() {
        val i = inputs()
        lastSig = sig(i)
        body.removeAllViews()

        // Readiness: ring + one word + one line.
        val r = HomeLogic.readiness(i)
        body.addView(Flat.status(this, when (r) { Readiness.READY -> true; Readiness.BUSY -> true; Readiness.ATTENTION -> null; Readiness.BLOCKED -> false },
            tr(r.key)))

        // At most one setup blocker, with its fix.
        val b = HomeLogic.blocker(i)
        if (b != HomeBlocker.NONE) body.addView(Trail.blocker(this, tr(b.key), tr(b.fixKey)) { fix(b) })
        if (b == HomeBlocker.A11Y_OFF || b == HomeBlocker.A11Y_STUCK) {
            // Honest recovery text: the app cannot switch itself back on; one tap opens the page.
            val forceStopped = b == HomeBlocker.A11Y_OFF && io.github.atuynee.musebridge.a11y.A11yDiag.lastExitReason() == "user_requested"
            body.addView(Flat.caption(this, (if (forceStopped) tr("home.a11y_force_stopped") + "\n" else "") +
                tr(if (b == HomeBlocker.A11Y_STUCK) "home.a11y_stuck_msg" else "home.a11y_how")))
        }

        // Current work.
        val s = SessionController.state(this)
        if (i.rec != RecState.OFF) {
            val d = TimelineRecorder.display(this)
            val recLine = when (d.kind) {
                io.github.atuynee.musebridge.engine.RecDisplayKind.RECORDING ->
                    tr("tl.state_recording", TimelineRecorder.events, TimelineRecorder.frames)
                io.github.atuynee.musebridge.engine.RecDisplayKind.PAUSED_AUTOMATION ->
                    tr("tl.state_paused_automation", TimelineRecorder.events, TimelineRecorder.frames)
                io.github.atuynee.musebridge.engine.RecDisplayKind.RESTARTING ->
                    tr("tl.state_restarting", TimelineRecorder.events, io.github.atuynee.musebridge.engine.RecChurn.RESUME_WINDOW_MS / 1000)
                io.github.atuynee.musebridge.engine.RecDisplayKind.STOPPING -> tr("tl.state_stopping")
                else -> tr("tl.state_paused_user", TimelineRecorder.events, TimelineRecorder.frames)
            } + if (d.automationPaused && d.kind != io.github.atuynee.musebridge.engine.RecDisplayKind.PAUSED_AUTOMATION &&
                d.kind != io.github.atuynee.musebridge.engine.RecDisplayKind.STOPPING)
                "\n" + tr("tl.rec_automation_note") else ""
            val actions = mutableListOf<Pair<String, () -> Unit>>()
            if (d.offerResumeAutomation) actions += tr("common.resume_automation") to {
                io.github.atuynee.musebridge.bridge.Safety.setPaused(this, false, "home recording ticket"); render()
            }
            actions += tr("home.open_timeline") to { open(TimelineActivity::class.java) }
            body.addView(Trail.ticket(this, "REC", TimelineRecorder.current?.name ?: tr("tl.title"), recLine,
                Flat.ORANGE, actions))
        }
        if (s.active) {
            val status = SessionController.statusMessage.ifEmpty { tr("session.next", tr("session.next_${SessionController.next(this).wire}")) }
            body.addView(Trail.ticket(this, "%02d".format(s.keyframeCount), s.storyboardName,
                tr("home.session_meta", s.target.substringAfterLast('.'), tr("session.phase_${s.phase.wire}")) + "\n" + status,
                Flat.ORANGE, listOf(tr("home.finish") to { SessionController.stop(this); render() })))
        }

        // Exactly one primary action.
        val p = HomeLogic.primary(i)
        body.addView(Flat.button(this, tr(p.key), Flat.Kind.PRIMARY) { primary(p, b) }.apply {
            layoutParams = Flat.blockParams(this@MainActivity, 14)
        })

        // Muse strip: only once a connection was set up; honest status, never stale.
        if (HomeLogic.showMuseStrip(i)) {
            val queued = MessageCenter.queued(this)
            body.addView(Trail.notice(this, if (i.museConnected) tr("home.muse_on", i.unread, queued) else tr("home.muse_off", BridgeHub.conn.uiLabel, queued),
                if (i.museConnected) Flat.OK else Flat.LINE2))
        }

        // Task doors.
        body.addView(Trail.section(this, tr("home.doors")))
        body.addView(Trail.doorGrid(this, listOf(
            Trail.door(this, "01", tr("door.record"), tr("door.record_x")) { open(TimelineActivity::class.java) },
            Trail.door(this, "02", tr("door.steps"), tr("door.steps_x")) { open(StoryboardListActivity::class.java) },
            Trail.door(this, "03", tr("door.teach"), tr("door.teach_x")) { open(TeachActivity::class.java) },
            Trail.door(this, "04", tr("door.try"), tr("door.try_x")) { open(PreviewSandboxActivity::class.java) },
            Trail.door(this, "05", tr("door.run"), tr("door.run_x")) { runDoor() },
            Trail.door(this, "06", tr("door.messages") + if (i.unread > 0) " (${i.unread})" else "", tr("door.messages_x")) { open(ComposeActivity::class.java) },
            Trail.door(this, "07", tr("nav.library"), tr("door.library_x")) { open(LibraryActivity::class.java) },
            Trail.door(this, "08", tr("nav.settings"), tr("door.settings_x")) { open(SettingsActivity::class.java) }
        )))

        // Recent tasks with Run / Review.
        val recent = StoryboardStore(this).list().take(3)
        body.addView(Trail.section(this, tr("home.recent"), if (recent.isEmpty()) null else i.tasks.toString()))
        if (recent.isEmpty()) body.addView(Flat.caption(this, tr("home.recent_none")))
        recent.forEachIndexed { n, g ->
            body.addView(Trail.ticket(this, "%02d".format(n + 1), g.name, tr("home.task_meta", g.steps.size, g.source),
                Trail.bandFor(g.id), listOf(
                    tr("home.run") to { runTask(g.id) },
                    tr("home.review") to { startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(PreviewSandboxActivity.EXTRA_ID, g.id)) }
                ), primaryFirst = false))
        }
        body.addView(Flat.caption(this, tr("home.footer")))
    }

    private fun open(cls: Class<out Activity>) = startActivity(Intent(this, cls))

    private fun primary(p: HomePrimary, b: HomeBlocker) {
        when (p) {
            HomePrimary.FIX_BLOCKER -> fix(b)
            HomePrimary.RESUME_AUTOMATION -> Safety.setPaused(this, false, "home")
            HomePrimary.ANSWER -> open(ComposeActivity::class.java)
            HomePrimary.STOP_RECORDING -> {
                val id = TimelineRecorder.current?.id
                TimelineRecorder.stop(this)
                startActivity(Intent(this, TimelineActivity::class.java).putExtra(TimelineActivity.EXTRA_ID, id))
            }
            HomePrimary.RESUME_RECORDING -> TimelineRecorder.resume(this)?.let { Flat.toast(this, it) }
            HomePrimary.CONTINUE -> if (!SessionController.resumeDock(this)) Flat.toast(this, tr("session.block_a11y"))
            HomePrimary.REVIEW_RECORDING -> startActivity(Intent(this, TimelineActivity::class.java)
                .putExtra(TimelineActivity.EXTRA_ID, TimelineStore(this).list().firstOrNull()?.id))
            HomePrimary.RECORD_FIRST, HomePrimary.RECORD_NEW -> open(TimelineActivity::class.java)
        }
        render()
    }

    private fun fix(b: HomeBlocker) {
        when (b) {
            // One tap straight to the settings page (the explanation is already on the home screen).
            HomeBlocker.A11Y_OFF, HomeBlocker.A11Y_STUCK ->
                if (io.github.atuynee.musebridge.a11y.A11ySettingsLink.open(this) == "none") Flat.toast(this, tr("home.a11y_no_settings"))
            HomeBlocker.KILL_SWITCH -> { Safety.setPaused(this, false, "home fix"); render() }
            HomeBlocker.NO_APPS -> open(AllowlistActivity::class.java)
            HomeBlocker.NONE -> {}
        }
    }

    /** "Run": continue the session if one is active, else pick a task to run in its app. */
    private fun runDoor() {
        if (SessionController.state(this).active) { primary(HomePrimary.CONTINUE, HomeBlocker.NONE); return }
        val all = StoryboardStore(this).list()
        if (all.isEmpty()) { Flat.toast(this, tr("home.no_tasks")); return }
        AlertDialog.Builder(this).setTitle(tr("home.pick_task"))
            .setItems(all.map { it.name }.toTypedArray()) { _, n -> runTask(all[n].id) }
            .setNegativeButton(tr("common.cancel"), null).show()
    }

    /** Points the session at [storyboardId] and returns to its app; the handle offers Run there. */
    private fun runTask(storyboardId: String) {
        val allowed = settings.allowlist.sorted()
        fun go(target: String) {
            val err = SessionController.start(this, target, storyboardId)
            if (err != null) { Flat.toast(this, err); return }
            Flat.toast(this, tr("home.run_hint"))
            SessionController.returnToTarget(this)
        }
        val target = SessionController.defaultTarget(this)
        when {
            allowed.size > 1 -> AlertDialog.Builder(this).setTitle(tr("session.pick_target"))
                .setItems(allowed.toTypedArray()) { _, n -> go(allowed[n]) }
                .setNegativeButton(tr("common.cancel"), null).show()
            target.isEmpty() -> { Flat.toast(this, tr("session.allow_none")); open(AllowlistActivity::class.java) }
            else -> go(target)
        }
    }
}
