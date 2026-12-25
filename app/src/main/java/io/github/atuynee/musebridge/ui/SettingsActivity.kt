package io.github.atuynee.musebridge.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputFilter
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.adb.AdbSetupActivity
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.bridge.Safety
import io.github.atuynee.musebridge.engine.DeviceLabel
import io.github.atuynee.musebridge.engine.Lang
import io.github.atuynee.musebridge.engine.TokenState
import io.github.atuynee.musebridge.engine.WizardLogic
import io.github.atuynee.musebridge.engine.WizardStatus
import io.github.atuynee.musebridge.engine.WizardStep
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.session.SessionController

/**
 * Settings: language, Muse connection (daemon host/port/token), safety (pause, screenshots,
 * recording opt-ins, emergency stop), the setup checklist, live channel status, the ADB
 * fallback and backups, and the log. Everything that used to crowd the old dashboard.
 */
class SettingsActivity : Activity() {
    private lateinit var settings: BridgeSettings
    private lateinit var channels: LinearLayout
    private lateinit var checklist: LinearLayout
    private lateinit var bridgeStatus: LinearLayout
    private lateinit var safety: LinearLayout
    private lateinit var logView: TextView
    private lateinit var diagView: TextView
    private lateinit var diagToggle: TextView
    private var diagExpanded = false
    private val main = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { runOnUiThread { if (!isFinishing) refreshDynamic() } }
    /** Channel status must never be stale: a11y connect/disconnect has no listener, so poll while visible. */
    private val tick = object : Runnable {
        override fun run() {
            // Rebuild only on change, so a button is never swapped out under the user's finger.
            if (dynSig() != lastSig) refreshDynamic()
            main.postDelayed(this, 2000)
        }
    }
    private var lastSig: String? = null

    private fun dynSig(): String = listOf(
        MuseAccessibilityService.instance != null, MuseAccessibilityService.isEnabledInSettings(this),
        BridgeHub.conn, BridgeHub.connDetail, settings.paused, settings.daemonScreenshots, settings.isConfigured,
        settings.adbStatus, BridgeHub.recentLog(1).joinToString(),
        // Selection state: when the user lets go of a selection, the next tick may refresh text.
        if (::diagView.isInitialized) diagView.hasSelection() else false,
        if (::logView.isInitialized) logView.hasSelection() else false,
        io.github.atuynee.musebridge.a11y.A11yDiag.lines(1).joinToString()
    ).joinToString("|")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = BridgeSettings(this)
        settings.applyLanguage()
        val col = Flat.screen(this, tr("nav.settings"), tr("set.subtitle"), nav = 2)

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

        channels = Flat.panel(col, tr("dash.channels"))
        checklist = Flat.panel(col, tr("dash.checklist"))

        val daemon = Flat.panel(col, tr("dash.daemon_panel"))
        daemon.addView(Flat.caption(this, tr("dash.daemon_caption")))
        val host = Flat.field(this, tr("dash.hint_host"), settings.host)
        val port = Flat.field(this, tr("dash.hint_port"), settings.port.toString(), numeric = true)
        // Device label (not secret) first, pairing token (secret) last and set apart: each field has
        // a persistent visible label above it plus its own content description, so a layout shift
        // from the keyboard cannot make them look alike (to a person or to automation).
        val label = Flat.field(this, tr("dash.hint_label"), settings.deviceLabel).apply {
            contentDescription = tr("set.label_cd")
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(DeviceLabel.MAX))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_ACTION_NEXT
        }
        val token = Flat.field(this, tr("dash.hint_token"), settings.token, password = true).apply {
            contentDescription = tr("set.token_cd")
            // Never offered to password managers/autofill, never learned by the keyboard.
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        fun labeled(title: String, field: View, topDp: Int = 10): TextView = Flat.micro(this, title, Flat.BONE).apply {
            id = View.generateViewId()
            field.id = View.generateViewId()
            labelFor = field.id
            layoutParams = Flat.blockParams(this@SettingsActivity, topDp)
        }
        daemon.addView(labeled(tr("set.field_host"), host)); daemon.addView(host)
        daemon.addView(labeled(tr("set.field_port"), port)); daemon.addView(port)
        daemon.addView(labeled(tr("set.field_label"), label)); daemon.addView(label)
        daemon.addView(Flat.caption(this, tr("set.label_caption")))
        daemon.addView(labeled(tr("set.field_token"), token, topDp = 20)); daemon.addView(token)
        daemon.addView(Flat.caption(this, tr("set.token_caption")))
        /**
         * Saves the fields. Returns null on success, else the message key: the token could not be
         * encrypted (then not stored at all), or the label looks like a token (label not saved,
         * field reset so the value leaves the screen; never logged).
         */
        fun applyFields(): String? {
            settings.host = host.text.toString()
            settings.port = port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: BridgeSettings.DEFAULT_PORT
            val t = token.text.toString()
            val labelOk = DeviceLabel.check(label.text.toString(), listOf(t, settings.token)) == DeviceLabel.Verdict.OK
            if (labelOk) settings.deviceLabel = DeviceLabel.normalize(label.text.toString())
            else label.setText(settings.deviceLabel.takeIf { DeviceLabel.check(it, listOf(t, settings.token)) == DeviceLabel.Verdict.OK } ?: DeviceLabel.DEFAULT)
            // Only re-save a changed token, so an unreadable/unmigrated stored copy is not wiped by an empty field.
            if (t != settings.token && !settings.saveToken(t)) return "dash.token_not_saved"
            return if (labelOk) null else "set.label_looks_secret"
        }
        daemon.addView(Flat.button(this, tr("dash.save_settings")) {
            Flat.toast(this, tr(applyFields() ?: "dash.saved_on_phone"))
            refreshDynamic()
        })
        bridgeStatus = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        daemon.addView(bridgeStatus)
        daemon.addView(Flat.row(this,
            Flat.button(this, tr("dash.start_bridge"), Flat.Kind.PRIMARY) {
                val problem = applyFields()
                if (problem != null) Flat.toast(this, tr(problem))
                else Safety.startBridge(this)?.let { Flat.toast(this, it) }
                refreshDynamic()
            },
            Flat.button(this, tr("dash.stop_bridge")) { Safety.stopBridge(this); refreshDynamic() }
        ))
        daemon.addView(Flat.caption(this, tr("set.tokens")))

        safety = Flat.panel(col, tr("dash.safety"))

        val rec = Flat.panel(col, tr("set.recording"))
        rec.addView(Flat.micro(this, tr("tl.frames_label")))
        rec.addView(Flat.choice(this, listOf(tr("tl.frames_off"), tr("tl.frames_on")), if (settings.recordFrames) 1 else 0, 2) { i ->
            settings.recordFrames = i == 1
        })
        rec.addView(Flat.micro(this, tr("tl.send_frames_label")))
        rec.addView(Flat.choice(this, listOf(tr("tl.send_frames_off"), tr("tl.send_frames_on")), if (settings.sendFrames) 1 else 0, 2) { i ->
            settings.sendFrames = i == 1
        })
        rec.addView(Flat.caption(this, tr("tl.privacy")))

        val tools = Flat.panel(col, tr("set.tools"))
        tools.addView(Flat.row(this,
            Flat.button(this, tr("dash.f_adb")) { startActivity(Intent(this, AdbSetupActivity::class.java)) },
            Flat.button(this, tr("title.backup")) { startActivity(Intent(this, io.github.atuynee.musebridge.backup.BackupActivity::class.java)) }
        ))
        tools.addView(Flat.button(this, tr("title.allowlist")) { startActivity(Intent(this, AllowlistActivity::class.java)) })

        val log = Flat.panel(col, tr("dash.log"))
        logView = Flat.label(this, "", mono = true, sizeSp = 11f)
        log.addView(logView)

        // Accessibility churn diagnosis: bounded, persistent, no screen data (see A11yDiag).
        // Actions sit above the text and the text starts as a short preview, so Copy/Clear are
        // never pushed below the viewport by a long report (no nested scroll trap either).
        val diag = Flat.panel(col, tr("diag.panel"))
        diag.addView(Flat.caption(this, tr("diag.caption")))
        diag.addView(Flat.row(this,
            Flat.button(this, tr("diag.copy")) {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Muse Bridge diagnosis", io.github.atuynee.musebridge.a11y.A11yDiag.report(this)))
                Flat.toast(this, tr("diag.copied"))
            },
            Flat.button(this, tr("diag.clear"), Flat.Kind.QUIET) {
                io.github.atuynee.musebridge.a11y.A11yDiag.clear(this)
                refreshDynamic()
            }
        ))
        diagToggle = Flat.button(this, tr("diag.show_all"), Flat.Kind.QUIET) {
            diagExpanded = !diagExpanded
            refreshDynamic()
        }
        diag.addView(diagToggle)
        diagView = Flat.label(this, "", mono = true, sizeSp = 10.5f)
        diag.addView(diagView)
        col.addView(Flat.caption(this, tr("dash.footer")))
    }

    override fun onResume() {
        super.onResume()
        BridgeHub.addListener(listener)
        refreshStatic()
        main.post(tick)
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        BridgeHub.removeListener(listener)
        super.onPause()
    }

    /** Things that change when the user returns from system settings. */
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
            checklist.addView(Flat.status(this, if (done) true else if (st == cur) null else false, tr(st.key)))
        }
        checklist.addView(Flat.caption(this, if (cur == null) tr("wiz.all_done") else tr("wiz.next", tr(cur.key))))
        // One tap to the most specific page Android allows; the app cannot switch the service on itself.
        checklist.addView(Flat.button(this, tr("dash.open_a11y")) {
            if (io.github.atuynee.musebridge.a11y.A11ySettingsLink.open(this) == "none") Flat.toast(this, tr("home.a11y_no_settings"))
        })
        if (!a11yOn) checklist.addView(Flat.caption(this, tr(if (a11yListed) "home.a11y_stuck_msg" else "home.a11y_how")))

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

    /** Live state: rebuilt from the current values every time (never cached). */
    private fun refreshDynamic() {
        lastSig = dynSig()
        val a11yOn = MuseAccessibilityService.instance != null
        val a11yListed = MuseAccessibilityService.isEnabledInSettings(this)
        channels.removeAllViews()
        channels.addView(Flat.status(this, if (a11yOn) true else if (a11yListed) null else false, when {
            a11yOn -> tr("dash.ch_native", tr("dash.ready"))
            a11yListed -> tr("dash.ch_native", tr("dash.a11y_listed"))
            else -> tr("dash.ch_native", tr("dash.needs_a11y"))
        }))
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
            Safety.setPaused(this, !paused, "settings")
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
            Safety.emergencyStop(this, "settings button")
            Flat.toast(this, tr("dash.estop_toast"))
            refreshStatic()
            refreshDynamic()
        })
        safety.addView(Flat.caption(this, tr("dash.estop_caption")))

        setSelectableText(logView, BridgeHub.recentLog(15).joinToString("\n").ifEmpty { tr("dash.log_empty") })
        diagToggle.text = tr(if (diagExpanded) "diag.show_less" else "diag.show_all")
        setSelectableText(diagView, diagText())
    }

    /** Never stomp a selection the user is copying from; unchanged text is not re-set either. */
    private fun setSelectableText(view: TextView, text: String) {
        if (view.text.toString() != text && !view.hasSelection()) view.text = text
    }

    /** Key facts first, then the newest transitions: 4 in preview, 12 expanded. Copy is full. */
    private fun diagText(): String {
        val s = io.github.atuynee.musebridge.a11y.A11yDiag.summary(this)
        val keys = listOf("gen", "bound", "listed", "a11y_flag", "others", "rec", "rec_reason", "last_disconnect",
            "last_gap_ms", "disconnects", "crashes", "last_exit", "last_exception", "last_trigger", "battery_exempt", "bg_restricted", "pid", "proc_uptime_s")
        val head = keys.mapNotNull { k -> s[k]?.let { "$k=$it" } }
            .chunked(6).joinToString("\n") { it.joinToString("  ") }
        val lines = io.github.atuynee.musebridge.a11y.A11yDiag.lines(if (diagExpanded) 12 else 4)
        return head + "\n" + lines.joinToString("\n").ifEmpty { tr("dash.log_empty") }
    }
}
