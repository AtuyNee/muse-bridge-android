package io.github.atuynee.musebridge.ui

import android.app.Activity
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.bridge.Safety

/**
 * Allowlist & pause. Only allowlisted packages are serialized for the daemon or automated.
 * Muse Bridge itself is never automated.
 */
class AllowlistActivity : Activity() {
    private lateinit var settings: BridgeSettings
    private lateinit var pauseBody: LinearLayout
    private lateinit var listBody: LinearLayout
    private lateinit var recentBody: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = BridgeSettings(this)
        val col = Flat.screen(this, "Allowlist & pause", "what Muse Bridge may read and touch")
        pauseBody = Flat.panel(col, "Pause")

        val add = Flat.panel(col, "Add a package manually")
        val field = Flat.field(this, "package name, e.g. com.example.notes")
        add.addView(field)
        add.addView(Flat.button(this, "Add to allowlist", Flat.Kind.PRIMARY) {
            val pkg = field.text.toString().trim()
            if (!Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$").matches(pkg)) {
                Flat.toast(this, "That does not look like a package name.")
                return@button
            }
            settings.allowlist = settings.allowlist + pkg
            field.setText("")
            refresh()
        })

        recentBody = Flat.panel(col, "Recently opened apps (tap to allow)")
        listBody = Flat.panel(col, "Allowed packages")
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        pauseBody.removeAllViews()
        val paused = settings.paused
        pauseBody.addView(Flat.status(this, !paused, if (paused) "Automation PAUSED — no actions, no layout sent" else "Automation active"))
        pauseBody.addView(Flat.button(this, if (paused) "Resume automation" else "Pause automation", if (paused) Flat.Kind.PRIMARY else Flat.Kind.NORMAL) {
            Safety.setPaused(this, !paused, "allowlist screen")
            refresh()
        })
        pauseBody.addView(CheckBox(this).apply {
            text = "Allow ALL apps (not recommended)"
            setTextColor(Flat.INK)
            isChecked = settings.allowAll
            setOnCheckedChangeListener { _, c -> settings.allowAll = c; refresh() }
        })
        pauseBody.addView(Flat.caption(this, "Password fields are never read, whatever this list says. Muse Bridge never automates itself."))

        recentBody.removeAllViews()
        val recent = synchronized(MuseAccessibilityService.recentPackages) { MuseAccessibilityService.recentPackages.toList().reversed() }
        val notAllowed = recent.filter { it !in settings.allowlist }
        if (MuseAccessibilityService.instance == null) recentBody.addView(Flat.caption(this, "Enable the accessibility service to see recently opened apps."))
        else if (notAllowed.isEmpty()) recentBody.addView(Flat.caption(this, "Open some apps, then come back here."))
        notAllowed.forEach { pkg ->
            recentBody.addView(Flat.button(this, "+ $pkg") {
                settings.allowlist = settings.allowlist + pkg
                refresh()
            })
        }

        listBody.removeAllViews()
        val allowed = settings.allowlist.sorted()
        if (allowed.isEmpty()) listBody.addView(Flat.caption(this, "Empty: nothing is readable or automatable" + if (settings.allowAll) " (except: ALL apps allowed above)" else "."))
        allowed.forEach { pkg ->
            listBody.addView(Flat.row(this,
                Flat.label(this, pkg, mono = true, sizeSp = 13f),
                Flat.button(this, "Remove", Flat.Kind.QUIET) {
                    settings.allowlist = settings.allowlist - pkg
                    refresh()
                }
            ))
        }
    }
}
