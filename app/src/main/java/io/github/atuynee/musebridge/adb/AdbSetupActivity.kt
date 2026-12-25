package io.github.atuynee.musebridge.adb

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.ui.Flat

/**
 * ADB fallback channel: guidance only. The app does not run ADB itself; an external ADB daemon on
 * the agent machine stays the recovery path (e.g. when the accessibility service is off).
 */
class AdbSetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = BridgeSettings(this)
        val col = Flat.screen(this, "ADB fallback", "recovery path via Wireless debugging")

        val why = Flat.panel(col, "Why")
        why.addView(Flat.label(this,
            "If the accessibility service is off, crashed or was disabled by the kill switch, an external ADB " +
                "daemon on the agent machine can still see and control the phone. Muse Bridge does not run ADB; " +
                "this page only helps you set it up and keep notes."))

        val steps = Flat.panel(col, "Set up Wireless debugging (Android 11+)")
        steps.addView(Flat.label(this,
            "1. Settings → About phone → tap Build number 7× to enable Developer options.\n" +
                "2. Developer options → Wireless debugging → ON (same Wi-Fi as the agent machine).\n" +
                "3. Tap \"Pair device with pairing code\" and run on the agent machine:\n" +
                "   adb pair 192.0.2.10:PAIR_PORT   (use the address and code shown)\n" +
                "4. Then connect with the address shown on the Wireless debugging page:\n" +
                "   adb connect 192.0.2.10:PORT\n" +
                "Android 8–10: connect USB once and run  adb tcpip 5555 , then  adb connect <phone-ip>:5555 .", mono = true, sizeSp = 12f))
        steps.addView(Flat.button(this, "Open Developer options") {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (e: Exception) {
                Flat.toast(this, "Developer options are not enabled yet (step 1).")
            }
        })

        val recovery = Flat.panel(col, "Recovery commands (agent machine)")
        val component = "$packageName/${MuseAccessibilityService::class.java.name}"
        val cmds = listOf(
            "Re-enable the accessibility service" to "adb shell settings put secure enabled_accessibility_services $component",
            "Screenshot (any Android version)" to "adb exec-out screencap -p > screen.png",
            "Layout dump" to "adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml",
            "Tunnel the daemon over ADB (phone host 127.0.0.1)" to "adb reverse tcp:8765 tcp:8765"
        )
        cmds.forEach { (title, cmd) ->
            recovery.addView(Flat.caption(this, title))
            recovery.addView(Flat.label(this, cmd, mono = true, sizeSp = 12f))
            recovery.addView(Flat.button(this, "Copy", Flat.Kind.QUIET) {
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("adb", cmd))
                Flat.toast(this, "Copied")
            })
        }
        recovery.addView(Flat.caption(this, "Note: re-enabling via settings replaces the list of enabled services; append other services you use, separated by ':'."))

        val status = Flat.panel(col, "Manual status (stored on this phone only)")
        status.addView(Flat.caption(this, "ADB address as shown on the Wireless debugging page"))
        val addr = Flat.field(this, "e.g. 192.0.2.10:37099", s.adbAddress)
        status.addView(addr)
        status.addView(Flat.caption(this, "State"))
        var state = s.adbStatus
        status.addView(Flat.choice(this, BridgeSettings.ADB_STATES, state, 2) { state = it })
        val notes = Flat.field(this, "Notes (optional)", s.adbNotes, multiLine = true)
        status.addView(notes)
        status.addView(Flat.button(this, "Save status", Flat.Kind.PRIMARY) {
            s.adbAddress = addr.text.toString()
            s.adbStatus = state
            s.adbNotes = notes.text.toString()
            Flat.toast(this, "Saved")
        })
    }
}
