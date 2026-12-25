package io.github.atuynee.musebridge.record

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.BatchStatus
import io.github.atuynee.musebridge.engine.Instruction
import io.github.atuynee.musebridge.engine.RecDisplayKind
import io.github.atuynee.musebridge.engine.RecState
import io.github.atuynee.musebridge.engine.Recording
import io.github.atuynee.musebridge.engine.TimelineConvert
import io.github.atuynee.musebridge.engine.TlEvent
import io.github.atuynee.musebridge.engine.TlKind
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.session.OptionCenter
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.ui.Flat
import io.github.atuynee.musebridge.ui.Trail
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Timeline: start / pause / stop a recording, review it grouped by app, select a range, and
 * turn it into a task (storyboard), a local "repeat" ready option, or a batch for Muse.
 * Everything is local until the user taps "Send to Muse"; frames are only sent with the
 * separate opt-in.
 */
class TimelineActivity : Activity() {
    private lateinit var settings: BridgeSettings
    private lateinit var store: TimelineStore
    private lateinit var body: LinearLayout
    private var reviewing: String? = null
    private var selFrom: Int? = null
    private var selTo: Int? = null
    private val listener: () -> Unit = { runOnUiThread { if (!isFinishing) render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = BridgeSettings(this)
        store = TimelineStore(this)
        reviewing = intent.getStringExtra(EXTRA_ID)
        val col = Flat.screen(this, tr("tl.title"), tr("tl.subtitle"))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body)
        TimelineQueue.attach(this)
    }

    override fun onResume() {
        super.onResume()
        TimelineRecorder.addListener(listener)
        TimelineQueue.addListener(listener)
        render()
    }

    override fun onPause() {
        TimelineRecorder.removeListener(listener)
        TimelineQueue.removeListener(listener)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (reviewing != null) { reviewing = null; clearSel(); render() } else super.onBackPressed()
    }

    private fun clearSel() { selFrom = null; selTo = null }

    private fun render() {
        body.removeAllViews()
        val id = reviewing
        val rec = id?.let { store.load(it) }
        if (rec != null) renderReview(rec) else { reviewing = null; renderList() }
    }

    // --- recorder + list ------------------------------------------------------------------------

    private fun renderList() {
        val p = Flat.panel(body, tr("tl.recorder"))
        val d = TimelineRecorder.display(this)
        p.addView(Flat.status(this, when (d.kind) {
            RecDisplayKind.RECORDING -> true
            RecDisplayKind.STOPPING -> false
            else -> null
        }, when (d.kind) {
            RecDisplayKind.STOPPED -> tr("tl.state_off")
            RecDisplayKind.RECORDING -> tr("tl.state_recording", TimelineRecorder.events, TimelineRecorder.frames)
            RecDisplayKind.PAUSED_AUTOMATION -> tr("tl.state_paused_automation", TimelineRecorder.events, TimelineRecorder.frames)
            RecDisplayKind.PAUSED_USER -> tr("tl.state_paused_user", TimelineRecorder.events, TimelineRecorder.frames)
            RecDisplayKind.RESTARTING -> tr("tl.state_restarting", TimelineRecorder.events,
                io.github.atuynee.musebridge.engine.RecChurn.RESUME_WINDOW_MS / 1000)
            RecDisplayKind.STOPPING -> tr("tl.state_stopping")
        }))
        if (d.automationPaused && d.kind != RecDisplayKind.PAUSED_AUTOMATION && d.kind != RecDisplayKind.STOPPED && d.kind != RecDisplayKind.STOPPING)
            p.addView(Flat.caption(this, tr("tl.rec_automation_note")))
        if (d.kind == RecDisplayKind.PAUSED_AUTOMATION)
            p.addView(Flat.caption(this, tr("tl.rec_cap_note")))
        fun resumeAutomation() = Flat.button(this, tr("common.resume_automation"), Flat.Kind.PRIMARY) {
            io.github.atuynee.musebridge.bridge.Safety.setPaused(this, false, "timeline")
            render()
        }
        when (d.kind) {
            RecDisplayKind.STOPPED -> {
                if (d.automationPaused) {
                    p.addView(Flat.caption(this, tr("tl.start_waiting_note")))
                    p.addView(resumeAutomation())
                }
                p.addView(Flat.micro(this, tr("tl.frames_label")))
                p.addView(Flat.choice(this, listOf(tr("tl.frames_off"), tr("tl.frames_on")), if (settings.recordFrames) 1 else 0, 2) { i ->
                    settings.recordFrames = i == 1
                    render()
                })
                p.addView(Flat.button(this, tr(if (d.automationPaused) "tl.start_waiting" else "tl.start"), Flat.Kind.PRIMARY) {
                    val err = TimelineRecorder.start(this, settings.recordFrames)
                    if (err != null) Flat.toast(this, err) else {
                        Flat.toast(this, tr(if (settings.paused) "tl.started_waiting_toast" else "tl.started_toast"))
                        moveTaskToBack(true)
                    }
                })
            }
            RecDisplayKind.RECORDING -> p.addView(Flat.row(this,
                Flat.button(this, tr("rail.rec_pause")) { TimelineRecorder.pause(this) },
                Flat.button(this, tr("rail.rec_stop"), Flat.Kind.PRIMARY) { TimelineRecorder.stop(this) }))
            RecDisplayKind.PAUSED_AUTOMATION -> {
                p.addView(resumeAutomation())
                p.addView(Flat.row(this,
                    Flat.button(this, tr("rail.rec_pause")) { TimelineRecorder.pause(this) },
                    Flat.button(this, tr("rail.rec_stop")) { TimelineRecorder.stop(this) }))
            }
            RecDisplayKind.PAUSED_USER -> {
                if (d.automationPaused) p.addView(resumeAutomation())
                p.addView(Flat.row(this,
                    Flat.button(this, tr("rail.rec_resume")) { TimelineRecorder.resume(this)?.let { Flat.toast(this, it) } },
                    Flat.button(this, tr("rail.rec_stop"), Flat.Kind.PRIMARY) { TimelineRecorder.stop(this) }))
            }
            RecDisplayKind.RESTARTING, RecDisplayKind.STOPPING -> {
                if (d.offerResumeAutomation) p.addView(resumeAutomation())
                p.addView(Flat.button(this, tr("rail.rec_stop"), Flat.Kind.PRIMARY) { TimelineRecorder.stop(this) })
            }
        }
        p.addView(Flat.caption(this, tr("tl.limits")))
        body.addView(Trail.notice(this, tr("tl.privacy")))

        val c = TimelineQueue.counts(this)
        val queued = (c[BatchStatus.QUEUED] ?: 0) + (c[BatchStatus.SENT] ?: 0)
        body.addView(Trail.section(this, tr("tl.queue"), tr("tl.queue_counts", c[BatchStatus.QUEUED] ?: 0, c[BatchStatus.SENT] ?: 0, c[BatchStatus.ACKED] ?: 0)))
        body.addView(Flat.caption(this, if (BridgeHub.conn == BridgeHub.Conn.CONNECTED) tr("tl.queue_connected") else tr("tl.queue_offline")))
        if (queued > 0) body.addView(Flat.button(this, tr("tl.send_now")) {
            TimelineStore.io.execute { TimelineQueue.flush(this, afterReconnect = false) }
        })

        val all = store.list()
        body.addView(Trail.section(this, tr("tl.recordings"), all.size.toString()))
        if (all.isEmpty()) body.addView(Flat.caption(this, tr("tl.none")))
        all.forEachIndexed { i, r ->
            body.addView(Trail.ticket(this, "%02d".format(i + 1), r.name, meta(r), Trail.bandFor(r.apps.firstOrNull() ?: r.id),
                listOf(tr("tl.review") to { reviewing = r.id; clearSel(); render() }, tr("common.delete") to { confirmDelete(r) }),
                primaryFirst = true) { reviewing = r.id; clearSel(); render() })
        }
    }

    private fun meta(r: Recording): String {
        val date = SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date(r.startedAt))
        val live = r.id == TimelineRecorder.current?.id && TimelineRecorder.state != RecState.OFF
        return tr("tl.meta", date, r.events, r.frames, r.apps.size) +
            (if (live) " · " + tr("tl.live") else "") +
            (if (r.converted) " · " + tr("tl.converted") else "") +
            (r.stopReason?.takeIf { it != "user" }?.let { " · " + tr("tl.stopped_by", it) } ?: "")
    }

    private fun confirmDelete(r: Recording) {
        if (r.id == TimelineRecorder.current?.id && TimelineRecorder.state != RecState.OFF) { Flat.toast(this, tr("tl.stop_first")); return }
        AlertDialog.Builder(this).setTitle(tr("tl.delete_q", r.name)).setMessage(tr("tl.delete_msg"))
            .setPositiveButton(tr("common.delete")) { _, _ ->
                store.delete(r.id)
                TimelineQueue.forget(this, r.id)
                if (reviewing == r.id) reviewing = null
                BridgeHub.log("timeline recording ${r.id} deleted by the user")
                render()
            }
            .setNegativeButton(tr("common.cancel"), null).show()
    }

    // --- review ---------------------------------------------------------------------------------

    private fun renderReview(rec: Recording) {
        val events = store.events(rec.id)
        body.addView(Flat.row(this,
            Flat.button(this, tr("tl.back")) { reviewing = null; clearSel(); render() },
            Flat.button(this, tr("common.delete"), Flat.Kind.DANGER) { confirmDelete(rec) }))
        body.addView(Trail.section(this, rec.name, meta(rec)))
        val range = selected(events)
        val drafts = TimelineConvert.toDrafts(range)
        val active = drafts.count { it.instruction == Instruction.TAP_CENTER }
        val sel = when {
            selFrom == null -> tr("tl.sel_all", events.size)
            selTo == null -> tr("tl.sel_one", selFrom)
            else -> tr("tl.sel_range", minOf(selFrom!!, selTo!!), maxOf(selFrom!!, selTo!!), range.size)
        }
        body.addView(Flat.label(this, sel, sizeSp = 14f, color = Flat.BONE))
        body.addView(Flat.caption(this, tr("tl.sel_hint")))
        body.addView(Flat.caption(this, tr("tl.preview", drafts.size, active, drafts.size - active)))

        body.addView(Flat.row(this,
            Flat.button(this, tr("tl.make_task"), Flat.Kind.PRIMARY) { makeTask(rec, range) },
            Flat.button(this, tr("tl.make_repeat")) { makeRepeat(rec, range) }))
        val canFrames = rec.localFrames && rec.frames > 0
        if (canFrames) {
            body.addView(Flat.micro(this, tr("tl.send_frames_label")))
            body.addView(Flat.choice(this, listOf(tr("tl.send_frames_off"), tr("tl.send_frames_on")), if (settings.sendFrames) 1 else 0, 2) { i ->
                settings.sendFrames = i == 1
                render()
            })
        }
        body.addView(Flat.button(this, tr("tl.send"), Flat.Kind.NORMAL) {
            if (range.isEmpty()) { Flat.toast(this, tr("tl.nothing")); return@button }
            val frames = canFrames && settings.sendFrames
            val n = TimelineQueue.enqueue(this, rec.id, range.first().seq, range.last().seq, frames)
            Flat.toast(this, if (n > 0) tr("tl.queued_toast", n) else tr("tl.already_queued"))
            render()
        })
        body.addView(Flat.caption(this, tr("tl.send_caption")))
        if (selFrom != null) body.addView(Flat.button(this, tr("tl.clear_sel"), Flat.Kind.QUIET) { clearSel(); render() })

        // Events grouped by app (band colour per app), capped for the screen.
        var shown = 0
        for ((pkg, seg) in TimelineConvert.segments(events)) {
            if (shown >= MAX_ROWS) break
            body.addView(Trail.section(this, pkg, tr("tl.seg_count", seg.size)))
            val band = if (seg.first().kind == TlKind.GAP) Flat.LINE2 else Trail.bandFor(pkg)
            for (e in seg) {
                if (shown >= MAX_ROWS) break
                body.addView(row(e, band, inRange(e.seq)))
                shown++
            }
        }
        if (events.size > shown) body.addView(Flat.caption(this, tr("tl.more_rows", events.size - shown)))
    }

    private fun inRange(seq: Int): Boolean {
        val a = selFrom ?: return false
        val b = selTo ?: return seq == a
        return seq in minOf(a, b)..maxOf(a, b)
    }

    private fun selected(events: List<TlEvent>): List<TlEvent> {
        val a = selFrom ?: return events
        return TimelineConvert.range(events, a, selTo ?: a)
    }

    private fun row(e: TlEvent, band: Int, selected: Boolean): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Flat.box(this@TimelineActivity, if (selected) Flat.SURFACE2 else Flat.SURFACE, if (selected) Flat.ORANGE else Flat.LINE)
            layoutParams = Flat.blockParams(this@TimelineActivity, 4)
            isClickable = true
            setOnClickListener { tapRow(e.seq) }
        }
        r.addView(View(this).apply { setBackgroundColor(band) }, LinearLayout.LayoutParams(Flat.dp(this, 3), ViewGroup.LayoutParams.MATCH_PARENT))
        r.addView(Flat.micro(this, "#%03d".format(e.seq), if (selected) Flat.ORANGE else Flat.MUTE).apply {
            setPadding(Flat.dp(this@TimelineActivity, 8), Flat.dp(this@TimelineActivity, 10), Flat.dp(this@TimelineActivity, 6), 0)
        })
        r.addView(TextView(this).apply {
            text = e.summary()
            setTextColor(if (e.kind == TlKind.GAP) Flat.MUTE else Flat.TEXT)
            textSize = 14f
            setPadding(0, Flat.dp(this@TimelineActivity, 8), Flat.dp(this@TimelineActivity, 8), Flat.dp(this@TimelineActivity, 8))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return r
    }

    private fun tapRow(seq: Int) {
        when {
            selFrom == null -> selFrom = seq
            selTo == null -> selTo = seq
            else -> { selFrom = seq; selTo = null }
        }
        render()
    }

    // --- conversions ----------------------------------------------------------------------------

    /** Selected range → new storyboard. Only text-gated recorded taps can act; the rest never tap. */
    private fun makeTask(rec: Recording, range: List<TlEvent>) {
        val drafts = TimelineConvert.toDrafts(range)
        if (drafts.isEmpty()) { Flat.toast(this, tr("tl.no_steps")); return }
        val sb = StoryboardStore(this)
        val h = sb.create(tr("tl.task_name", rec.name), "timeline")
        val sbId = h.graph.id
        val now = System.currentTimeMillis()
        var added = 0
        for (d in drafts) {
            val stepId = StoryboardStore.newStepId()
            val frameName = d.frameFile?.let { src ->
                val from = store.frameFile(rec.id, src)
                if (!from.isFile) null else runCatching {
                    val name = "${stepId}_frame.jpg"
                    from.copyTo(File(sb.dir(sbId), name), overwrite = true)
                    name
                }.getOrNull()
            }
            if (sb.addStep(sbId, TimelineConvert.toStep(d, stepId, now, frameName), "from timeline ${rec.id} #${d.seq}") != null) added++
        }
        store.saveNow(rec.copy(converted = true))
        val active = drafts.count { it.instruction == Instruction.TAP_CENTER }
        BridgeHub.log("timeline ${rec.id}: task \"${h.graph.name}\" with $added step(s) ($active text-gated taps, ${drafts.size - active} never-tap)")
        BridgeHub.changed()
        AlertDialog.Builder(this).setTitle(tr("tl.task_done_title"))
            .setMessage(tr("tl.task_done", added, active, drafts.size - active))
            .setPositiveButton(tr("tl.open_sandbox")) { _, _ ->
                startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(PreviewSandboxActivity.EXTRA_ID, sbId))
            }
            .setNegativeButton(tr("common.close"), null).show()
        render()
    }

    private fun makeRepeat(rec: Recording, range: List<TlEvent>) {
        val first = range.firstOrNull()?.seq ?: 0
        val last = range.lastOrNull()?.seq ?: 0
        val taps = range.count { it.kind == TlKind.CLICK && !it.text.isNullOrBlank() }
        val o = TimelineConvert.repeatOption(range, "rep_${rec.id}_${first}_$last", tr("tl.repeat_q", rec.name),
            tr("tl.repeat_label", minOf(taps, TimelineConvert.MAX_REPEAT_TAPS)), System.currentTimeMillis())
        if (o == null) { Flat.toast(this, tr("tl.no_text_taps")); return }
        OptionCenter.addLocal(this, o)
        Flat.toast(this, tr("tl.repeat_added", o.screen.pkg))
    }

    companion object {
        const val EXTRA_ID = "recording"
        private const val MAX_ROWS = 300
    }
}
