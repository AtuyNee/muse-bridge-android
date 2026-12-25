package io.github.atuynee.musebridge.ui

import android.app.Activity
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.bridge.Safety
import io.github.atuynee.musebridge.engine.tr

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
        val col = Flat.screen(this, tr("title.allowlist"), tr("allow.subtitle"))
        pauseBody = Flat.panel(col, tr("allow.pause_panel"))

        val add = Flat.panel(col, tr("allow.add_panel"))
        val field = Flat.field(this, tr("allow.hint_pkg"))
        add.addView(field)
        add.addView(Flat.button(this, tr("allow.add_btn"), Flat.Kind.PRIMARY) {
            val pkg = field.text.toString().trim()
            if (!Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$").matches(pkg)) {
                Flat.toast(this, tr("allow.bad_pkg"))
                return@button
            }
            settings.allowlist = settings.allowlist + pkg
            field.setText("")
            refresh()
        })

        recentBody = Flat.panel(col, tr("allow.recent_panel"))
        listBody = Flat.panel(col, tr("allow.list_panel"))
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        pauseBody.removeAllViews()
        val paused = settings.paused
        pauseBody.addView(Flat.status(this, !paused, if (paused) tr("allow.paused") else tr("allow.active")))
        pauseBody.addView(Flat.button(this, if (paused) tr("common.resume_automation") else tr("common.pause_automation"), if (paused) Flat.Kind.PRIMARY else Flat.Kind.NORMAL) {
            Safety.setPaused(this, !paused, "allowlist screen")
            refresh()
        })
        pauseBody.addView(CheckBox(this).apply {
            text = tr("allow.all_box")
            setTextColor(Flat.INK)
            isChecked = settings.allowAll
            setOnCheckedChangeListener { _, c -> settings.allowAll = c; refresh() }
        })
        pauseBody.addView(Flat.caption(this, tr("allow.caption")))

        recentBody.removeAllViews()
        val recent = synchronized(MuseAccessibilityService.recentPackages) { MuseAccessibilityService.recentPackages.toList().reversed() }
        val notAllowed = recent.filter { it !in settings.allowlist }
        if (MuseAccessibilityService.instance == null) recentBody.addView(Flat.caption(this, tr("allow.enable_a11y")))
        else if (notAllowed.isEmpty()) recentBody.addView(Flat.caption(this, tr("allow.open_some")))
        notAllowed.forEach { pkg ->
            recentBody.addView(Flat.button(this, "+ $pkg") {
                settings.allowlist = settings.allowlist + pkg
                refresh()
            })
        }

        listBody.removeAllViews()
        val allowed = settings.allowlist.sorted()
        if (allowed.isEmpty()) listBody.addView(Flat.caption(this, if (settings.allowAll) tr("allow.empty_all") else tr("allow.empty")))
        allowed.forEach { pkg ->
            listBody.addView(Flat.row(this,
                Flat.label(this, pkg, mono = true, sizeSp = 13f),
                Flat.button(this, tr("allow.remove"), Flat.Kind.QUIET) {
                    settings.allowlist = settings.allowlist - pkg
                    refresh()
                }
            ))
        }
    }
}
