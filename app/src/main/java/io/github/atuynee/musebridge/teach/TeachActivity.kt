package io.github.atuynee.musebridge.teach

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.tr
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
        val col = Flat.screen(this, tr("title.teach"), tr("teach.subtitle"))

        val how = Flat.panel(col, tr("teach.how_panel"))
        how.addView(Flat.label(this, tr("teach.how")))
        if (!ScreenGrabber.supported) how.addView(Flat.status(this, null, tr("shot.fallback")))
        how.addView(Flat.caption(this, tr("teach.local")))

        statusBody = Flat.panel(col, tr("common.status"))

        val start = Flat.panel(col, tr("teach.start_panel"))
        val name = Flat.field(this, tr("teach.hint_name"))
        start.addView(name)
        start.addView(Flat.button(this, tr("teach.start"), Flat.Kind.PRIMARY) {
            val h = store.create(name.text.toString().ifBlank { tr("teach.default_name") }, "teach")
            begin(h.graph.id)
        })

        existingBody = Flat.panel(col, tr("teach.existing_panel"))
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        statusBody.removeAllViews()
        val svc = MuseAccessibilityService.instance
        statusBody.addView(Flat.status(this, svc != null, if (svc != null) tr("teach.a11y_on") else tr("teach.a11y_off")))
        val paused = BridgeSettings(this).paused
        statusBody.addView(Flat.status(this, !paused, if (paused) tr("teach.paused") else tr("teach.not_paused")))
        if (svc?.teach != null) {
            statusBody.addView(Flat.status(this, null, tr("teach.running")))
            statusBody.addView(Flat.button(this, tr("teach.stop"), Flat.Kind.DANGER) { svc.teach?.stop(); refresh() })
        }
        existingBody.removeAllViews()
        val all = store.list()
        if (all.isEmpty()) existingBody.addView(Flat.caption(this, tr("common.no_storyboards")))
        all.take(10).forEach { g ->
            existingBody.addView(Flat.button(this, tr("teach.into", g.name, g.steps.size)) { begin(g.id) })
        }
    }

    private fun begin(storyboardId: String) {
        val svc = MuseAccessibilityService.instance
        if (svc == null) {
            Flat.toast(this, tr("common.enable_a11y_first"))
            return
        }
        if (BridgeSettings(this).paused) {
            Flat.toast(this, tr("teach.paused_toast"))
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
            Flat.toast(this, tr("teach.overlay_failed"))
            return
        }
        svc.teach = session
        moveTaskToBack(true)
    }
}
