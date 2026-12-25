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
import io.github.atuynee.musebridge.engine.TokenState
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.storyboard.StoryboardListActivity
import io.github.atuynee.musebridge.teach.TeachActivity

/**
 * Dashboard: channel status, setup checklist, daemon settings, start/stop, pause and emergency
 * stop, and a labelled entry button for every feature.
 */
class MainActivity : Activity() {
    private lateinit var settings: BridgeSettings
    private lateinit var channels: LinearLayout
    private lateinit var checklist: LinearLayout
    private lateinit var bridgeStatus: LinearLayout
    private lateinit var safety: LinearLayout
    private lateinit var logView: TextView
    private val listener: () -> Unit = { refreshDynamic() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = BridgeSettings(this)
        val col = Flat.screen(this, "MUSE BRIDGE", "phone ⇄ agent bridge · MVP · not yet verified on a real device")

        channels = Flat.panel(col, "Channels")
        checklist = Flat.panel(col, "Setup checklist")

        val daemon = Flat.panel(col, "Daemon connection")
        daemon.addView(Flat.caption(this, "Host of the machine running server/bridge_daemon.py (or 127.0.0.1 with adb reverse)."))
        val host = Flat.field(this, "host, e.g. 192.0.2.10", settings.host)
        val port = Flat.field(this, "port", settings.port.toString(), numeric = true)
        val token = Flat.field(this, "token (shared secret, e.g. change-me)", settings.token, password = true)
        val label = Flat.field(this, "device label shown to the daemon", settings.deviceLabel)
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
        daemon.addView(Flat.button(this, "Save settings") {
            Flat.toast(this, if (applyFields()) "Saved on this phone." else TOKEN_NOT_SAVED)
            refreshDynamic()
        })
        bridgeStatus = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        daemon.addView(bridgeStatus)
        daemon.addView(Flat.row(this,
            Flat.button(this, "Start bridge", Flat.Kind.PRIMARY) {
                if (!applyFields()) Flat.toast(this, TOKEN_NOT_SAVED)
                else Safety.startBridge(this)?.let { Flat.toast(this, it) }
                refreshDynamic()
            },
            Flat.button(this, "Stop bridge") { Safety.stopBridge(this); refreshDynamic() }
        ))

        safety = Flat.panel(col, "Safety")

        val features = Flat.panel(col, "Features")
        val entries = listOf(
            "Layout viewer" to LayoutViewerActivity::class.java,
            "Storyboards" to StoryboardListActivity::class.java,
            "Teach mode" to TeachActivity::class.java,
            "Preview sandbox" to PreviewSandboxActivity::class.java,
            "Affirmation test" to AffirmationTestActivity::class.java,
            "Chat with agent" to ChatActivity::class.java,
            "ADB fallback setup" to AdbSetupActivity::class.java,
            "Allowlist & pause" to AllowlistActivity::class.java,
            "Backup / Restore" to io.github.atuynee.musebridge.backup.BackupActivity::class.java,
            "Share / Import" to io.github.atuynee.musebridge.pkg.ShareActivity::class.java,
            "Packages (Maa)" to io.github.atuynee.musebridge.pkg.PackagesActivity::class.java
        )
        entries.chunked(2).forEach { pair ->
            features.addView(Flat.row(this, *pair.map { (title, cls) ->
                Flat.button(this, title) { startActivity(Intent(this, cls)) }
            }.toTypedArray()))
        }

        val log = Flat.panel(col, "Log")
        logView = Flat.label(this, "", mono = true, sizeSp = 11f)
        log.addView(logView)
        col.addView(Flat.caption(this, "Muse Bridge · MIT License · open source. Examples use synthetic values only."))

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        BridgeHub.addListener(listener)
        refreshStatic()
        refreshDynamic()
    }

    override fun onPause() {
        BridgeHub.removeListener(listener)
        super.onPause()
    }

    /** Things that change only when the user returns from system settings. */
    private fun refreshStatic() {
        checklist.removeAllViews()
        val a11yOn = MuseAccessibilityService.instance != null
        val a11yListed = MuseAccessibilityService.isEnabledInSettings(this)
        checklist.addView(Flat.status(this, a11yOn,
            when {
                a11yOn -> "Accessibility service running"
                a11yListed -> "Accessibility service enabled but not running yet"
                else -> "Accessibility service off"
            }))
        checklist.addView(Flat.button(this, "Open Accessibility settings") {
            if (!a11yOn) {
                AlertDialog.Builder(this)
                    .setTitle("Enable Muse Bridge accessibility")
                    .setMessage("Muse Bridge uses the accessibility service to read the layout of allowlisted apps (never password contents) and to tap/swipe when you or your agent ask. Find \"Muse Bridge\" under Installed apps / Downloaded services and turn it on.")
                    .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    .setNegativeButton("Not now", null)
                    .show()
            } else {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        val overlay = Settings.canDrawOverlays(this)
        checklist.addView(Flat.status(this, overlay, if (overlay) "Overlay permission granted" else "Overlay permission off (only needed for affirmations when accessibility is off)"))
        checklist.addView(Flat.button(this, "Open overlay settings") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })

        val pm = getSystemService(PowerManager::class.java)
        val exempt = pm?.isIgnoringBatteryOptimizations(packageName) == true
        checklist.addView(Flat.status(this, exempt, if (exempt) "Battery optimization exemption granted" else "Battery optimization may cut the bridge in background"))
        checklist.addView(Flat.button(this, "Request battery exemption") {
            try {
                @Suppress("BatteryLife")
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        })

        if (Build.VERSION.SDK_INT >= 33) {
            val notif = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            checklist.addView(Flat.status(this, notif, if (notif) "Notifications allowed (bridge STOP button)" else "Notifications off: the running-bridge notification will be hidden"))
            if (!notif) checklist.addView(Flat.button(this, "Allow notifications") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            })
        }
        checklist.addView(Flat.status(this, settings.allowAll || settings.allowlist.isNotEmpty(),
            if (settings.allowAll) "Allowlist: ALL apps (not recommended)" else "Allowlist: ${settings.allowlist.size} app(s)"))
    }

    private fun refreshDynamic() {
        val a11yOn = MuseAccessibilityService.instance != null
        channels.removeAllViews()
        channels.addView(Flat.status(this, a11yOn, "Native layout: " + if (a11yOn) "ready" else "needs accessibility service"))
        channels.addView(Flat.status(this,
            if (a11yOn && ScreenGrabber.supported) true else if (a11yOn) null else false,
            "Storyboard vision: " + when {
                a11yOn && ScreenGrabber.supported -> "ready (screenshots)"
                a11yOn -> "limited — Android < 11, import images / use ADB screencap"
                else -> "needs accessibility service"
            }))
        val adbState = BridgeSettings.ADB_STATES.getOrElse(settings.adbStatus) { "?" }
        channels.addView(Flat.status(this, if (settings.adbStatus > 0) true else null, "ADB fallback: $adbState (manual)"))
        val connected = BridgeHub.conn == BridgeHub.Conn.CONNECTED
        channels.addView(Flat.status(this, if (connected) true else if (BridgeHub.conn == BridgeHub.Conn.STOPPED) null else false,
            "Daemon: ${BridgeHub.conn.label}"))

        bridgeStatus.removeAllViews()
        val ts = settings.tokenState()
        bridgeStatus.addView(Flat.status(this, ts.ok, "Pairing token: ${ts.label}"))
        when (ts) {
            TokenState.NEEDS_REENTRY -> bridgeStatus.addView(Flat.caption(this,
                "The Keystore key changed or the stored data is damaged. Enter the token again and tap Save settings."))
            TokenState.KEYSTORE_UNAVAILABLE -> bridgeStatus.addView(Flat.caption(this,
                "This phone's Android Keystore could not be used. The token is never stored in plain text; enter it again and tap Save settings to retry."))
            else -> {}
        }
        bridgeStatus.addView(Flat.status(this, settings.isConfigured, if (settings.isConfigured) "Settings complete" else "Enter host, port and token"))
        bridgeStatus.addView(Flat.caption(this, "State: ${BridgeHub.conn.label} ${BridgeHub.connDetail}"))

        safety.removeAllViews()
        val paused = settings.paused
        safety.addView(Flat.status(this, !paused, if (paused) "Automation PAUSED" else "Automation active (allowlisted apps only)"))
        safety.addView(Flat.button(this, if (paused) "Resume automation" else "Pause automation") {
            Safety.setPaused(this, !paused, "dashboard")
            refreshDynamic()
        })
        val shots = settings.daemonScreenshots
        safety.addView(Flat.status(this, if (shots) null else true,
            if (shots) "Daemon screenshots ALLOWED (on request, allowlisted apps only)" else "Daemon screenshots off"))
        safety.addView(Flat.button(this, if (shots) "Turn off daemon screenshots" else "Allow daemon screenshots") {
            Safety.setDaemonScreenshots(this, !shots)
            refreshDynamic()
        })
        safety.addView(Flat.caption(this, "When allowed, the agent can request one downscaled screenshot (max 720 px wide, JPEG) at most once per second. " +
            "Refused while paused, after the emergency stop, outside allowlisted apps, when a password field is on screen, or below Android 11. Off by default; the emergency stop turns it off."))
        safety.addView(Flat.button(this, "■ EMERGENCY STOP", Flat.Kind.DANGER) {
            Safety.emergencyStop(this, "dashboard button")
            Flat.toast(this, "Stopped everything. Accessibility service turned off; re-enable it in settings when ready.")
            refreshStatic()
            refreshDynamic()
        })
        safety.addView(Flat.caption(this, "Emergency stop: pauses automation, cancels pending actions, removes overlays, stops the bridge and turns the accessibility service off."))

        logView.text = BridgeHub.recentLog(15).joinToString("\n").ifEmpty { "(empty)" }
    }

    private companion object {
        const val TOKEN_NOT_SAVED = "Token NOT saved: Android Keystore could not encrypt it, and it is never stored in plain text. Other settings were saved."
    }
}
