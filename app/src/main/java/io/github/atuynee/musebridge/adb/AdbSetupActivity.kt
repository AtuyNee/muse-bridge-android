package io.github.atuynee.musebridge.adb

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.Flat

/**
 * ADB fallback channel: guidance only. The app does not run ADB itself; an external ADB daemon on
 * the agent machine stays the recovery path (e.g. when the accessibility service is off).
 * Shell commands are shown verbatim in every language.
 */
class AdbSetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = BridgeSettings(this)
        val col = Flat.screen(this, tr("title.adb"), tr("adb.subtitle"))

        val why = Flat.panel(col, tr("adb.why_panel"))
        why.addView(Flat.label(this, tr("adb.why")))

        val steps = Flat.panel(col, tr("adb.steps_panel"))
        steps.addView(Flat.label(this, tr("adb.steps"), mono = true, sizeSp = 12f))
        steps.addView(Flat.button(this, tr("adb.open_dev")) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (e: Exception) {
                Flat.toast(this, tr("adb.dev_not_enabled"))
            }
        })

        val recovery = Flat.panel(col, tr("adb.recovery_panel"))
        val component = "$packageName/${MuseAccessibilityService::class.java.name}"
        val cmds = listOf(
            tr("adb.cmd_reenable") to "adb shell settings put secure enabled_accessibility_services $component",
            tr("adb.cmd_shot") to "adb exec-out screencap -p > screen.png",
            tr("adb.cmd_dump") to "adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml",
            tr("adb.cmd_reverse") to "adb reverse tcp:8765 tcp:8765"
        )
        cmds.forEach { (title, cmd) ->
            recovery.addView(Flat.caption(this, title))
            recovery.addView(Flat.label(this, cmd, mono = true, sizeSp = 12f))
            recovery.addView(Flat.button(this, tr("common.copy"), Flat.Kind.QUIET) {
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("adb", cmd))
                Flat.toast(this, tr("common.copied"))
            })
        }
        recovery.addView(Flat.caption(this, tr("adb.note")))

        val status = Flat.panel(col, tr("adb.status_panel"))
        status.addView(Flat.caption(this, tr("adb.addr_caption")))
        val addr = Flat.field(this, tr("adb.hint_addr"), s.adbAddress)
        status.addView(addr)
        status.addView(Flat.caption(this, tr("adb.state")))
        var state = s.adbStatus
        status.addView(Flat.choice(this, BridgeSettings.ADB_STATES, state, 2) { state = it })
        val notes = Flat.field(this, tr("adb.hint_notes"), s.adbNotes, multiLine = true)
        status.addView(notes)
        status.addView(Flat.button(this, tr("adb.save"), Flat.Kind.PRIMARY) {
            s.adbAddress = addr.text.toString()
            s.adbStatus = state
            s.adbNotes = notes.text.toString()
            Flat.toast(this, tr("common.saved"))
        })
    }
}
