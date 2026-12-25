package io.github.atuynee.musebridge.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import io.github.atuynee.musebridge.affirm.AffirmationTestActivity
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.chat.ChatActivity
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.pkg.PackagesActivity
import io.github.atuynee.musebridge.pkg.ShareActivity
import io.github.atuynee.musebridge.record.TimelineActivity
import io.github.atuynee.musebridge.record.TimelineStore
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.session.ComposeActivity
import io.github.atuynee.musebridge.session.OptionCenter
import io.github.atuynee.musebridge.storyboard.StoryboardListActivity
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.teach.TeachActivity

/**
 * Library: everything you have made or installed (storyboards, recordings, packages, local
 * repeat options) and the secondary tools that used to sit on the dashboard. Nothing removed,
 * only moved off the home screen.
 */
class LibraryActivity : Activity() {
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BridgeSettings(this).applyLanguage()
        val col = Flat.screen(this, tr("nav.library"), tr("lib.subtitle"), nav = 1)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun open(cls: Class<out Activity>) = startActivity(Intent(this, cls))

    private fun render() {
        body.removeAllViews()
        val boards = StoryboardStore(this).list()
        val recs = TimelineStore(this).list()
        val repeats = OptionCenter.locals(this, includeExpired = false)

        body.addView(Trail.section(this, tr("lib.made"), null))
        body.addView(Trail.doorGrid(this, listOf(
            Trail.door(this, "%02d".format(boards.size), tr("title.storyboards"), tr("lib.storyboards_x")) { open(StoryboardListActivity::class.java) },
            Trail.door(this, "%02d".format(recs.size), tr("lib.recordings"), tr("lib.recordings_x")) { open(TimelineActivity::class.java) },
            Trail.door(this, "PK", tr("dash.f_packages"), tr("lib.packages_x")) { open(PackagesActivity::class.java) },
            Trail.door(this, "SH", tr("title.share"), tr("lib.share_x")) { open(ShareActivity::class.java) }
        )))

        body.addView(Trail.section(this, tr("lib.repeats"), repeats.size.toString()))
        if (repeats.isEmpty()) body.addView(Flat.caption(this, tr("lib.repeats_none")))
        repeats.forEachIndexed { i, o ->
            body.addView(Trail.ticket(this, "%02d".format(i + 1), o.question, tr("lib.repeat_meta", o.screen.pkg ?: "—", o.screen.text ?: "—"),
                Trail.bandFor(o.screen.pkg ?: ""), listOf(tr("common.delete") to { OptionCenter.dismiss(this, o.id); render() })))
        }

        body.addView(Trail.section(this, tr("lib.tools"), null))
        body.addView(Trail.doorGrid(this, listOf(
            Trail.door(this, "T1", tr("title.teach"), tr("door.teach_x")) { open(TeachActivity::class.java) },
            Trail.door(this, "T2", tr("title.sandbox"), tr("door.try_x")) { open(PreviewSandboxActivity::class.java) },
            Trail.door(this, "T3", tr("title.layout"), tr("lib.layout_x")) { open(LayoutViewerActivity::class.java) },
            Trail.door(this, "T4", tr("title.allowlist"), tr("lib.allowlist_x")) { open(AllowlistActivity::class.java) },
            Trail.door(this, "T5", tr("door.messages"), tr("door.messages_x")) { open(ComposeActivity::class.java) },
            Trail.door(this, "T6", tr("title.chat"), tr("lib.chat_x")) { open(ChatActivity::class.java) },
            Trail.door(this, "T7", tr("title.affirm"), tr("lib.affirm_x")) { open(AffirmationTestActivity::class.java) }
        )))
        boards.firstOrNull()?.let { g -> body.addView(Flat.caption(this, tr("lib.latest", g.name, g.steps.size))) }
    }
}
