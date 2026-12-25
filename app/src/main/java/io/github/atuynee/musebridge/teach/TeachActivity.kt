package io.github.atuynee.musebridge.teach

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.ui.Flat

/** Entry point for teach mode: pick/create a storyboard and start the capture overlay. */
class TeachActivity : Activity() {
    private lateinit var store: StoryboardStore
    private lateinit var statusBody: LinearLayout
    private lateinit var existingBody: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = StoryboardStore(this)
        val col = Flat.screen(this, "Teach mode", "show the phone what to do, once")

        val how = Flat.panel(col, "How it works")
        how.addView(Flat.label(this,
            "1. Start teach mode, then open the app you want to teach.\n" +
                "2. Tap, swipe or long-press as usual. A transparent layer records each input with its context " +
                "(crop around your finger, nearest on-screen text, screen before/after) and immediately passes " +
                "the same gesture to the app.\n" +
                "3. Press \"Stop teach\" on the floating strip. The steps open in the Preview sandbox where you can " +
                "replay, edit and correct them."))
        if (!ScreenGrabber.supported) how.addView(Flat.status(this, null, ScreenGrabber.FALLBACK_MESSAGE))
        how.addView(Flat.caption(this, "Teach mode records locally on this phone. Nothing is sent to the daemon unless you send it later."))

        statusBody = Flat.panel(col, "Status")

        val start = Flat.panel(col, "Start a new taught storyboard")
        val name = Flat.field(this, "Name, e.g. Open settings → Display")
        start.addView(name)
        start.addView(Flat.button(this, "Start teach mode", Flat.Kind.PRIMARY) {
            val h = store.create(name.text.toString().ifBlank { "Taught flow" }, "teach")
            begin(h.graph.id)
        })

        existingBody = Flat.panel(col, "…or add steps to an existing storyboard")
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        statusBody.removeAllViews()
        val svc = MuseAccessibilityService.instance
        statusBody.addView(Flat.status(this, svc != null, if (svc != null) "Accessibility service on" else "Accessibility service off — enable it on the dashboard"))
        statusBody.addView(Flat.status(this, !BridgeSettings(this).paused, if (BridgeSettings(this).paused) "Automation paused — resume to teach" else "Not paused"))
        if (svc?.teach != null) {
            statusBody.addView(Flat.status(this, null, "Teach mode is running"))
            statusBody.addView(Flat.button(this, "Stop teach mode", Flat.Kind.DANGER) { svc.teach?.stop(); refresh() })
        }
        existingBody.removeAllViews()
        val all = store.list()
        if (all.isEmpty()) existingBody.addView(Flat.caption(this, "No storyboards yet."))
        all.take(10).forEach { g ->
            existingBody.addView(Flat.button(this, "Teach into: ${g.name} (${g.steps.size} steps)") { begin(g.id) })
        }
    }

    private fun begin(storyboardId: String) {
        val svc = MuseAccessibilityService.instance
        if (svc == null) {
            Flat.toast(this, "Enable the Muse Bridge accessibility service first.")
            return
        }
        if (BridgeSettings(this).paused) {
            Flat.toast(this, "Automation is paused. Resume it on the dashboard first.")
            return
        }
        svc.teach?.stop()
        val app = applicationContext
        val session = TeachSession(svc, storyboardId, store) { steps ->
            if (steps > 0) {
                app.startActivity(
                    Intent(app, PreviewSandboxActivity::class.java)
                        .putExtra(PreviewSandboxActivity.EXTRA_ID, storyboardId)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        if (!session.start()) {
            Flat.toast(this, "Could not show the teach overlay.")
            return
        }
        svc.teach = session
        moveTaskToBack(true)
    }
}
