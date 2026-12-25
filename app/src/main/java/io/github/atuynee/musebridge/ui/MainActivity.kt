package io.github.atuynee.musebridge.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.adb.AdbSetupActivity
import io.github.atuynee.musebridge.affirm.AffirmationTestActivity
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.bridge.Safety
import io.github.atuynee.musebridge.chat.ChatActivity
import io.github.atuynee.musebridge.engine.Lang
import io.github.atuynee.musebridge.engine.TokenState
import io.github.atuynee.musebridge.engine.WizardLogic
import io.github.atuynee.musebridge.engine.WizardStatus
import io.github.atuynee.musebridge.engine.WizardStep
import io.github.atuynee.musebridge.session.SessionController
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.storyboard.StoryboardListActivity
import io.github.atuynee.musebridge.teach.TeachActivity

/**
 * Dashboard: language, channel status, setup checklist, daemon settings, start/stop, pause and
 * emergency stop, and a labelled entry button for every feature.
 */
class MainActivity : Activity() {
    private lateinit var settings: BridgeSettings
    private lateinit var channels: LinearLayout
    private lateinit var sessionPanel: LinearLayout
    private val sessionListener: () -> Unit = { runOnUiThread { if (!isFinishing) refreshSession() } }
    private lateinit var checklist: LinearLayout
    private lateinit var bridgeStatus: LinearLayout
    private lateinit var safety: LinearLayout
    private lateinit var logView: TextView
    private val listener: () -> Unit = { refreshDynamic() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = BridgeSettings(this)
        settings.applyLanguage() // before the first tr(): the banner below is already translated
        val col = Flat.screen(this, "MUSE BRIDGE", tr("dash.subtitle"))

        // Bilingual title on purpose: findable whichever language is active.
        val language = Flat.panel(col, tr("dash.lang_panel"))
        val langs = Lang.entries
        language.addView(Flat.choice(this, langs.map { tr("dash.lang_${it.code}") }, langs.indexOf(settings.language), 2) { i ->
            if (langs[i] != settings.language) {
                settings.language = langs[i]
                BridgeHub.changed() // the bridge notification re-renders in the new language
                recreate()
            }
        })
        language.addView(Flat.caption(this, tr("dash.lang_caption")))

        sessionPanel = Flat.panel(col, tr("session.panel"))
        channels = Flat.panel(col, tr("dash.channels"))
        checklist = Flat.panel(col, tr("dash.checklist"))

        val daemon = Flat.panel(col, tr("dash.daemon_panel"))
        daemon.addView(Flat.caption(this, tr("dash.daemon_caption")))
        val host = Flat.field(this, tr("dash.hint_host"), settings.host)
        val port = Flat.field(this, tr("dash.hint_port"), settings.port.toString(), numeric = true)
        val token = Flat.field(this, tr("dash.hint_token"), settings.token, password = true)
        val label = Flat.field(this, tr("dash.hint_label"), settings.deviceLabel)
        listOf(host, port, token, label).forEach { daemon.addView(it) }
        /** Saves the fields; false when the token could not be encrypted (it is then not stored at all). */
        fun applyFields(): Boolean {
            settings.host = host.text.toString()
            settings.port = port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: BridgeSettings.DEFAULT_PORT
            settings.deviceLabel = label.text.toString()
            val t = token.text.toString()
            // Only re-save a changed token, so an unreadable/unmigrated stored copy is not wiped by an empty field.
            return t == settings.token || settings.saveToken(t)
        }
        daemon.addView(Flat.button(this, tr("dash.save_settings")) {
            Flat.toast(this, if (applyFields()) tr("dash.saved_on_phone") else tr("dash.token_not_saved"))
            refreshDynamic()
        })
        bridgeStatus = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        daemon.addView(bridgeStatus)
        daemon.addView(Flat.row(this,
            Flat.button(this, tr("dash.start_bridge"), Flat.Kind.PRIMARY) {
                if (!applyFields()) Flat.toast(this, tr("dash.token_not_saved"))
                else Safety.startBridge(this)?.let { Flat.toast(this, it) }
                refreshDynamic()
            },
            Flat.button(this, tr("dash.stop_bridge")) { Safety.stopBridge(this); refreshDynamic() }
        ))

        safety = Flat.panel(col, tr("dash.safety"))

        val features = Flat.panel(col, tr("dash.features"))
        val entries = listOf(
            tr("title.layout") to LayoutViewerActivity::class.java,
            tr("title.storyboards") to StoryboardListActivity::class.java,
            tr("title.teach") to TeachActivity::class.java,
            tr("title.sandbox") to PreviewSandboxActivity::class.java,
            tr("title.affirm") to AffirmationTestActivity::class.java,
            tr("title.chat") to ChatActivity::class.java,
            tr("dash.f_adb") to AdbSetupActivity::class.java,
            tr("title.allowlist") to AllowlistActivity::class.java,
            tr("title.backup") to io.github.atuynee.musebridge.backup.BackupActivity::class.java,
            tr("title.share") to io.github.atuynee.musebridge.pkg.ShareActivity::class.java,
            tr("dash.f_packages") to io.github.atuynee.musebridge.pkg.PackagesActivity::class.java
        )
        entries.chunked(2).forEach { pair ->
            features.addView(Flat.row(this, *pair.map { (title, cls) ->
                Flat.button(this, title) { startActivity(Intent(this, cls)) }
            }.toTypedArray()))
        }

        val log = Flat.panel(col, tr("dash.log"))
        logView = Flat.label(this, "", mono = true, sizeSp = 11f)
        log.addView(logView)
        col.addView(Flat.caption(this, tr("dash.footer")))

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        BridgeHub.addListener(listener)
        SessionController.addListener(sessionListener)
        refreshSession()
        refreshStatic()
        refreshDynamic()
    }

    override fun onPause() {
        BridgeHub.removeListener(listener)
        SessionController.removeListener(sessionListener)
        super.onPause()
    }

    /** Things that change only when the user returns from system settings. */
    /** Session home: live status, start / resume dock / stop, allow the current app. */
    private fun refreshSession() {
        sessionPanel.removeAllViews()
        val s = SessionController.state(this)
        val next = SessionController.next(this)
        if (s.active) {
            sessionPanel.addView(Flat.status(this, true, tr("session.dash_active", s.target, s.storyboardName, s.keyframeCount, tr("session.phase_${s.phase.wire}"))))
            sessionPanel.addView(Flat.caption(this, tr("session.next", tr("session.next_${next.wire}"))))
            sessionPanel.addView(Flat.row(this,
                Flat.button(this, tr("session.resume_dock"), Flat.Kind.PRIMARY) {
                    if (SessionController.resumeDock(this)) moveTaskToBack(true) else Flat.toast(this, tr("session.block_a11y"))
                },
                Flat.button(this, tr("session.btn_stop"), Flat.Kind.QUIET) { SessionController.stop(this); refreshSession() }))
        } else {
            val target = SessionController.defaultTarget(this)
            sessionPanel.addView(Flat.caption(this, tr("session.dash_intro")))
            sessionPanel.addView(Flat.label(this, tr("session.dash_target", target.ifEmpty { tr("common.none_paren") }), mono = true))
            val allowed = settings.allowlist.sorted()
            sessionPanel.addView(Flat.button(this, tr("session.start"), Flat.Kind.PRIMARY) {
                if (allowed.size > 1) {
                    AlertDialog.Builder(this).setTitle(tr("session.pick_target"))
                        .setItems(allowed.toTypedArray()) { _, i -> startSession(allowed[i]) }
                        .setNegativeButton(tr("common.cancel"), null).show()
                } else if (target.isEmpty()) {
                    Flat.toast(this, tr("session.allow_none"))
                    startActivity(Intent(this, AllowlistActivity::class.java))
                } else startSession(target)
            })
        }
        sessionPanel.addView(Flat.button(this, tr("session.btn_allow")) {
            val pkg = SessionController.allowForeground(this)
            Flat.toast(this, if (pkg != null) tr("session.allowed", pkg) else tr("session.allow_none"))
            refreshStatic()
            refreshSession()
        })
    }

    private fun startSession(target: String) {
        val err = SessionController.start(this, target)
        if (err != null) { Flat.toast(this, err); return }
        packageManager.getLaunchIntentForPackage(target)?.let { runCatching { startActivity(it) } } ?: moveTaskToBack(true)
    }

    private fun refreshStatic() {
        checklist.removeAllViews()
        val a11yOn = MuseAccessibilityService.instance != null
        val a11yListed = MuseAccessibilityService.isEnabledInSettings(this)
        val wiz = WizardStatus(
            a11y = a11yOn, overlay = Settings.canDrawOverlays(this),
            battery = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true,
            hasAllowed = settings.allowAll || settings.allowlist.isNotEmpty(),
            token = settings.isConfigured, sessionActive = SessionController.state(this).active
        )
        val cur = WizardLogic.current(wiz)
        WizardStep.entries.forEach { st ->
            val done = WizardLogic.done(wiz, st)
            checklist.addView(Flat.label(this, (if (done) "[x] " else if (st == cur) "[>] " else "[ ] ") + tr(st.key),
                mono = true, bold = st == cur, color = if (st == cur) Flat.PINK else Flat.INK))
        }
        checklist.addView(Flat.caption(this, if (cur == null) tr("wiz.all_done") else tr("wiz.next", tr(cur.key))))
        checklist.addView(Flat.status(this, a11yOn,
            when {
                a11yOn -> tr("dash.a11y_running")
                a11yListed -> tr("dash.a11y_listed")
                else -> tr("dash.a11y_off")
            }))
        checklist.addView(Flat.button(this, tr("dash.open_a11y")) {
            if (!a11yOn) {
                AlertDialog.Builder(this)
                    .setTitle(tr("dash.a11y_dialog_title"))
                    .setMessage(tr("dash.a11y_dialog_msg"))
                    .setPositiveButton(tr("dash.open_settings")) { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    .setNegativeButton(tr("dash.not_now"), null)
                    .show()
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        val overlay = Settings.canDrawOverlays(this)
        checklist.addView(Flat.status(this, overlay, if (overlay) tr("dash.overlay_on") else tr("dash.overlay_off")))
        checklist.addView(Flat.button(this, tr("dash.open_overlay")) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })

        val pm = getSystemService(PowerManager::class.java)
        val exempt = pm?.isIgnoringBatteryOptimizations(packageName) == true
        checklist.addView(Flat.status(this, exempt, if (exempt) tr("dash.battery_on") else tr("dash.battery_off")))
        checklist.addView(Flat.button(this, tr("dash.battery_request")) {
            try {
                @Suppress("BatteryLife")
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        })

        if (Build.VERSION.SDK_INT >= 33) {
            val notif = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            checklist.addView(Flat.status(this, notif, if (notif) tr("dash.notif_on") else tr("dash.notif_off")))
            if (!notif) checklist.addView(Flat.button(this, tr("dash.notif_allow")) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            })
        }
        checklist.addView(Flat.status(this, settings.allowAll || settings.allowlist.isNotEmpty(),
            if (settings.allowAll) tr("dash.allow_all") else tr("dash.allow_count", settings.allowlist.size)))
    }

    private fun refreshDynamic() {
        val a11yOn = MuseAccessibilityService.instance != null
        channels.removeAllViews()
        channels.addView(Flat.status(this, a11yOn, tr("dash.ch_native", if (a11yOn) tr("dash.ready") else tr("dash.needs_a11y"))))
        channels.addView(Flat.status(this,
            if (a11yOn && ScreenGrabber.supported) true else if (a11yOn) null else false,
            tr("dash.ch_vision", when {
                a11yOn && ScreenGrabber.supported -> tr("dash.vision_ready")
                a11yOn -> tr("dash.vision_limited")
                else -> tr("dash.needs_a11y")
            })))
        val adbState = BridgeSettings.ADB_STATES.getOrElse(settings.adbStatus) { "?" }
        channels.addView(Flat.status(this, if (settings.adbStatus > 0) true else null, tr("dash.ch_adb", adbState)))
        val connected = BridgeHub.conn == BridgeHub.Conn.CONNECTED
        channels.addView(Flat.status(this, if (connected) true else if (BridgeHub.conn == BridgeHub.Conn.STOPPED) null else false,
            tr("dash.ch_daemon", BridgeHub.conn.uiLabel)))

        bridgeStatus.removeAllViews()
        val ts = settings.tokenState()
        bridgeStatus.addView(Flat.status(this, ts.ok, tr("dash.token_status", tr("token.${ts.name}"))))
        when (ts) {
            TokenState.NEEDS_REENTRY -> bridgeStatus.addView(Flat.caption(this, tr("dash.token_reentry")))
            TokenState.KEYSTORE_UNAVAILABLE -> bridgeStatus.addView(Flat.caption(this, tr("dash.token_keystore")))
            else -> {}
        }
        bridgeStatus.addView(Flat.status(this, settings.isConfigured, if (settings.isConfigured) tr("dash.configured") else tr("dash.not_configured")))
        bridgeStatus.addView(Flat.caption(this, tr("dash.state", BridgeHub.conn.uiLabel, BridgeHub.connDetail)))

        safety.removeAllViews()
        val paused = settings.paused
        safety.addView(Flat.status(this, !paused, if (paused) tr("dash.paused") else tr("dash.active")))
        safety.addView(Flat.button(this, if (paused) tr("common.resume_automation") else tr("common.pause_automation")) {
            Safety.setPaused(this, !paused, "dashboard")
            refreshDynamic()
        })
        val shots = settings.daemonScreenshots
        safety.addView(Flat.status(this, if (shots) null else true,
            if (shots) tr("dash.shots_on") else tr("dash.shots_off")))
        safety.addView(Flat.button(this, if (shots) tr("dash.shots_turn_off") else tr("dash.shots_allow")) {
            Safety.setDaemonScreenshots(this, !shots)
            refreshDynamic()
        })
        safety.addView(Flat.caption(this, tr("dash.shots_caption")))
        safety.addView(Flat.button(this, tr("dash.estop"), Flat.Kind.DANGER) {
            Safety.emergencyStop(this, "dashboard button")
            Flat.toast(this, tr("dash.estop_toast"))
            refreshStatic()
            refreshDynamic()
        })
        safety.addView(Flat.caption(this, tr("dash.estop_caption")))

        logView.text = BridgeHub.recentLog(15).joinToString("\n").ifEmpty { tr("dash.log_empty") }
    }
}
