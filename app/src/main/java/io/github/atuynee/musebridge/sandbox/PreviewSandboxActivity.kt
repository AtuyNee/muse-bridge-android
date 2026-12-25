package io.github.atuynee.musebridge.sandbox

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.Instruction
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.PatchOp
import io.github.atuynee.musebridge.engine.ReplayTextCheck
import io.github.atuynee.musebridge.engine.RiskTier
import io.github.atuynee.musebridge.engine.SimilarityEngine
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.StoryboardGraph
import io.github.atuynee.musebridge.engine.Template
import io.github.atuynee.musebridge.engine.TextNode
import io.github.atuynee.musebridge.engine.r4
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.engine.uiLabel
import io.github.atuynee.musebridge.storyboard.BitmapUtil
import io.github.atuynee.musebridge.storyboard.KeyframeEditorActivity
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.ui.Flat
import java.text.DateFormat
import java.util.Date

/**
 * Preview sandbox for every mode: step list (keyframe/region, captured data, planned action,
 * conditions, score), replay over the recording, shadow mode, step-by-step mode, manual edits,
 * chat correction through the daemon, version history with undo.
 */
class PreviewSandboxActivity : Activity() {
    private lateinit var store: StoryboardStore
    private var graphId: String? = null
    private lateinit var col: LinearLayout
    private lateinit var header: LinearLayout
    private lateinit var stepsBody: LinearLayout
    private lateinit var output: TextView
    private lateinit var chatLog: TextView
    private val main = Handler(Looper.getMainLooper())
    private var shownVersion = -1
    private val outLines = ArrayDeque<String>()
    /** Text-check results of the last replay per step id (shown on the step cards; not persisted). */
    private val textReports = mutableMapOf<String, ReplayTextCheck.Report>()
    private val hubListener: () -> Unit = { onHubChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = StoryboardStore(this)
        graphId = intent.getStringExtra(EXTRA_ID)
        col = Flat.screen(this, tr("title.sandbox"), tr("sbx.subtitle"))
        if (graphId == null || store.load(graphId!!) == null) {
            buildPicker()
            return
        }
        buildSandbox()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onResume() {
        super.onResume()
        BridgeHub.addListener(hubListener)
        if (graphId != null && ::stepsBody.isInitialized) refreshGraph(force = true)
    }

    override fun onPause() {
        BridgeHub.removeListener(hubListener)
        super.onPause()
    }

    private fun buildPicker() {
        val p = Flat.panel(col, tr("sbx.pick_panel"))
        val all = store.list()
        if (all.isEmpty()) p.addView(Flat.caption(this, tr("sbx.pick_empty")))
        all.forEach { g ->
            p.addView(Flat.button(this, tr("sbx.pick_item", g.name, g.steps.size, g.source)) {
                startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(EXTRA_ID, g.id))
            })
        }
    }

    private fun buildSandbox() {
        val id = graphId!!
        header = Flat.panel(col, tr("sbx.header_panel"))

        val modes = Flat.panel(col, tr("sbx.modes_panel"))
        modes.addView(Flat.button(this, tr("sbx.replay"), Flat.Kind.PRIMARY) { replay() })
        modes.addView(Flat.caption(this, tr("sbx.replay_caption")))
        modes.addView(Flat.button(this, tr("sbx.shadow")) {
            ShadowMode.start(this, id) { appendOut(it) }
        })
        modes.addView(Flat.caption(this, tr("sbx.shadow_caption")))
        modes.addView(Flat.button(this, tr("sbx.sbs")) {
            StepByStep(this, id) { appendOut(it) }.start()
        })
        modes.addView(Flat.caption(this, tr("sbx.sbs_caption")))
        modes.addView(Flat.button(this, tr("sbx.auto")) { confirmAutoRun() })
        modes.addView(Flat.caption(this, tr("sbx.auto_caption")))
        output = Flat.label(this, "", mono = true, sizeSp = 12f)
        modes.addView(output)

        stepsBody = Flat.panel(col, tr("sbx.steps_panel"))

        val chat = Flat.panel(col, tr("sbx.chat_panel"))
        chat.addView(Flat.caption(this, tr("sbx.chat_caption")))
        val input = Flat.field(this, tr("sbx.hint_correction"), multiLine = true)
        chat.addView(input)
        chat.addView(Flat.button(this, tr("sbx.send_correction"), Flat.Kind.PRIMARY) {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return@button
            val g = store.load(id)?.graph ?: return@button
            val sent = BridgeHub.send(Msg.Chat(BridgeHub.newId("c"), text, "user", correctionContext(g)))
            if (sent) {
                BridgeHub.addChat(BridgeHub.ChatEntry("you", text, System.currentTimeMillis(), "storyboard ${g.id}"))
                input.setText("")
                appendOut(tr("sbx.correction_sent"))
            } else {
                appendOut(tr("sbx.correction_not_sent"))
            }
        })
        chatLog = Flat.label(this, "", mono = true, sizeSp = 12f)
        chat.addView(chatLog)

        refreshGraph(force = true)
    }

    private fun correctionContext(g: StoryboardGraph): Map<String, Any?> = linkedMapOf(
        "storyboard" to g.id,
        "name" to g.name,
        "version" to store.load(g.id)?.current?.version,
        "steps" to g.steps.mapIndexed { i, s ->
            linkedMapOf(
                "index" to i, "id" to s.id, "name" to s.name, "instruction" to s.instruction.wire,
                "region" to s.region.toJson(), "threshold" to r4(s.threshold), "risk" to s.risk.wire,
                "text" to s.text, "pre" to s.pre.map { it.toJson() }, "post" to s.post.map { it.toJson() },
                "last_score" to s.lastScore
            )
        }
    )

    private fun onHubChanged() {
        if (graphId == null || !::stepsBody.isInitialized) return
        refreshGraph(force = false)
        val entries = BridgeHub.chat().takeLast(6)
        chatLog.text = entries.joinToString("\n") { "${if (it.from == "you") tr("chat.you") else it.from}: ${it.text}" }
    }

    private fun refreshGraph(force: Boolean) {
        val h = store.load(graphId!!) ?: return
        if (!force && h.current.version == shownVersion) return
        if (shownVersion != -1 && h.current.version != shownVersion) appendOut(tr("sbx.graph_now", h.current.version, h.current.note))
        shownVersion = h.current.version
        val g = h.graph

        header.removeAllViews()
        header.addView(Flat.label(this, g.name, mono = true, bold = true, sizeSp = 16f))
        header.addView(Flat.caption(this, tr("sbx.header_info", g.id, g.source, g.steps.size, h.current.version, h.current.note)))
        if (g.isBranching) {
            header.addView(Flat.caption(this, tr("sbx.branching", g.links.size)))
        } else {
            header.addView(Flat.caption(this, tr("sbx.edges",
                if (g.edges.isEmpty()) tr("common.none_paren") else g.edges.joinToString(" → ") { it.first } + " → " + g.edges.last().second)))
        }
        val unsupported = g.steps.count { it.note?.startsWith("UNSUPPORTED") == true }
        if (unsupported > 0) {
            header.addView(Flat.status(this, false, tr("sbx.unsupported", unsupported)))
        }
        if (g.report.isNotEmpty()) {
            header.addView(Flat.button(this, tr("sbx.report_btn", g.report.size)) {
                AlertDialog.Builder(this).setTitle(tr("sbx.report_title")).setMessage(g.report.joinToString("\n"))
                    .setPositiveButton(tr("common.close"), null).show()
            })
        }
        header.addView(Flat.row(this,
            Flat.button(this, tr("sbx.undo")) {
                if (store.undo(g.id) == null) Flat.toast(this, tr("sbx.nothing_undo")) else refreshGraph(true)
            },
            Flat.button(this, tr("sbx.history_btn")) { showHistory() }
        ))

        stepsBody.removeAllViews()
        if (g.steps.isEmpty()) stepsBody.addView(Flat.caption(this, tr("sbx.no_steps")))
        g.steps.forEachIndexed { i, s -> stepsBody.addView(stepCard(g, i, s)) }
    }

    /** UI wording of [ReplayTextCheck.Report.verdict] (same rules, translated). */
    private fun verdictText(r: ReplayTextCheck.Report): String = when {
        !r.recorded -> tr("sbx.v_not_checked")
        r.items.isEmpty() -> tr("sbx.v_no_conditions")
        else -> when (r.passed) {
            true -> tr("sbx.v_pass")
            false -> tr("sbx.v_fail")
            null -> tr("sbx.v_partial")
        }
    }

    private fun stepCard(g: StoryboardGraph, i: Int, s: Step): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Flat.box(this@PreviewSandboxActivity, Flat.WHITE, Flat.INK, 1)
            val p = Flat.dp(this@PreviewSandboxActivity, 8)
            setPadding(p, p, p, p)
            layoutParams = Flat.blockParams(this@PreviewSandboxActivity, 8)
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val thumb = ImageView(this).apply {
            background = Flat.box(this@PreviewSandboxActivity, Flat.PINK_SOFT, Flat.INK, 1)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val bmp: Bitmap? = store.loadBitmap(g.id, s.cropFile)
            if (bmp != null) setImageBitmap(BitmapUtil.scaledForDisplay(bmp, 240))
        }
        top.addView(thumb, LinearLayout.LayoutParams(Flat.dp(this, 72), Flat.dp(this, 72)))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Flat.dp(this@PreviewSandboxActivity, 8), 0, 0, 0)
        }
        info.addView(Flat.label(this, "#${i + 1} ${s.name}", mono = true, bold = true))
        s.note?.let { n ->
            info.addView(Flat.label(this, n, mono = true, sizeSp = 11f, color = if (n.startsWith("UNSUPPORTED")) Flat.RED else Flat.INK, bold = n.startsWith("UNSUPPORTED")))
        }
        info.addView(Flat.label(this, tr("sbx.card_line", s.instruction.uiLabel, s.risk.wire, "%.2f".format(s.threshold)), mono = true, sizeSp = 12f))
        info.addView(Flat.label(this, tr("sbx.score", s.lastScore?.let { "%.2f".format(it) } ?: tr("sbx.not_run")), mono = true, sizeSp = 12f,
            color = when {
                s.lastScore == null -> Flat.INK
                s.lastScore >= maxOf(s.threshold, s.risk.threshold) -> Flat.OK_GREEN
                s.lastScore >= SimilarityEngine.CANDIDATE_FLOOR -> Flat.WARN
                else -> Flat.RED
            }))
        textReports[s.id]?.let { r ->
            info.addView(Flat.label(this, tr("sbx.replay_texts", verdictText(r)), mono = true, sizeSp = 12f,
                color = when (r.passed) { true -> Flat.OK_GREEN; false -> Flat.RED; null -> Flat.INK }))
        }
        top.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(top)

        // Condition/action descriptions come from the engine and stay technical English.
        val details = buildString {
            append(tr("sbx.d_region", s.region.describe(), s.polygon.size) + "\n")
            append(tr("sbx.d_captured", (s.cropFile ?: "-") + (if (s.altTemplates.isEmpty()) "" else " +${s.altTemplates.size}"), s.frameFile ?: "-", s.afterFile ?: "-") + "\n")
            append(tr("sbx.d_text", s.text ?: "-") + "\n")
            val rec = s.recordedTexts
            append((if (rec == null) tr("sbx.d_rec_none")
                else tr("sbx.d_rec", rec.before.size, rec.after?.size?.toString() ?: tr("sbx.d_no"))) + "\n")
            append(tr("sbx.d_action", s.plannedAction()?.describe() ?: tr("sbx.d_observe_only")) + "\n")
            append(tr("sbx.d_pre", if (s.pre.isEmpty()) "-" else s.pre.joinToString("; ") { it.describe() }) + "\n")
            append(tr("sbx.d_post", if (s.post.isEmpty()) "-" else s.post.joinToString("; ") { it.describe() }))
            s.roi?.let { append("\n" + tr("sbx.d_search", it.describe())) }
            if (g.isBranching) {
                fun names(kind: String) = g.successors(s.id, kind).joinToString(", ") { id -> g.step(id)?.name ?: id }
                // Edge kinds are graph keywords (next / interrupt / on_error) and stay as they are.
                append("\nnext: ${names("next").ifEmpty { tr("sbx.d_end") }}")
                names("interrupt").takeIf { it.isNotEmpty() }?.let { append("\ninterrupt: $it") }
                names("on_error").takeIf { it.isNotEmpty() }?.let { append("\non_error: $it") }
            }
            g.timings[s.id]?.takeIf { it.isNotEmpty() }?.let {
                append("\n" + tr("sbx.d_timings", it.joinToString(), g.waitBounds().boundFor(s.id)))
            }
        }
        card.addView(Flat.label(this, details, mono = true, sizeSp = 11f))
        s.recordedTexts?.let { rec ->
            card.addView(Flat.button(this, tr("sbx.rec_btn", rec.before.size, rec.after?.size ?: 0)) {
                fun list(l: List<TextNode>?) = l?.joinToString("\n") { "• ${it.text}" }?.ifEmpty { tr("common.none_paren") } ?: tr("sbx.not_recorded")
                AlertDialog.Builder(this).setTitle(tr("sbx.rec_title", s.name))
                    .setMessage(tr("sbx.rec_msg", list(rec.before), list(rec.after),
                        io.github.atuynee.musebridge.engine.RecordedTexts.MAX_COUNT,
                        io.github.atuynee.musebridge.engine.RecordedTexts.MAX_LEN))
                    .setPositiveButton(tr("common.close"), null).show()
            })
        }
        card.addView(Flat.row(this,
            Flat.button(this, "▲") { if (i > 0) patch(listOf(PatchOp.Move(s.id, i - 1)), "move ${s.name} up") },
            Flat.button(this, "▼") { if (i < g.steps.size - 1) patch(listOf(PatchOp.Move(s.id, i + 1)), "move ${s.name} down") },
            Flat.button(this, tr("sbx.edit")) { editDialog(s) }
        ))
        card.addView(Flat.row(this,
            Flat.button(this, tr("sbx.remark")) {
                startActivity(Intent(this, KeyframeEditorActivity::class.java)
                    .putExtra(KeyframeEditorActivity.EXTRA_STORYBOARD, g.id)
                    .putExtra(KeyframeEditorActivity.EXTRA_MODE, KeyframeEditorActivity.MODE_EDIT)
                    .putExtra(KeyframeEditorActivity.EXTRA_STEP, s.id))
            },
            Flat.button(this, tr("common.delete"), Flat.Kind.DANGER) {
                AlertDialog.Builder(this).setTitle(tr("sbx.delete_step_title", s.name))
                    .setMessage(tr("sbx.delete_step_msg"))
                    .setPositiveButton(tr("common.delete")) { _, _ -> patch(listOf(PatchOp.Delete(s.id)), "delete ${s.name}") }
                    .setNegativeButton(tr("common.keep"), null).show()
            }
        ))
        return card
    }

    private fun confirmAutoRun() {
        val id = graphId ?: return
        val g = store.load(id)?.graph ?: return
        val svc = io.github.atuynee.musebridge.a11y.MuseAccessibilityService.instance
        if (svc == null) {
            Flat.toast(this, tr("common.enable_a11y_first")); return
        }
        val unsupported = g.steps.count { it.note?.startsWith("UNSUPPORTED") == true }
        AlertDialog.Builder(this).setTitle(tr("sbx.auto_title", g.name))
            .setMessage(tr("sbx.auto_msg", g.steps.size, 200) +
                (if (unsupported > 0) "\n\n" + tr("sbx.auto_unsupported", unsupported) else "") +
                "\n\n" + tr("sbx.auto_open"))
            .setPositiveButton(tr("sbx.run")) { _, _ ->
                val started = io.github.atuynee.musebridge.run.AutoRunner(svc, id, 200,
                    onProgress = { p -> main.post { appendOut(p) } }) { status, steps, _, uiDetail ->
                    main.post { appendOut(tr("sbx.auto_done", status, steps, uiDetail)) }
                }.start()
                if (started) moveTaskToBack(true)
            }
            .setNegativeButton(tr("common.cancel"), null).show()
    }

    private fun patch(ops: List<PatchOp>, note: String) {
        val (h, err) = store.applyPatch(graphId!!, ops, note)
        if (h == null) Flat.toast(this, tr("sbx.edit_rejected", err)) else refreshGraph(true)
    }

    private fun editDialog(s: Step) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = Flat.dp(this@PreviewSandboxActivity, 12)
            setPadding(p, p, p, p)
        }
        val name = Flat.field(this, tr("sbx.hint_name"), s.name)
        box.addView(name)
        box.addView(Flat.caption(this, tr("kf.instruction")))
        val instructions = Instruction.entries
        var instr = s.instruction
        box.addView(Flat.choice(this, instructions.map { it.uiLabel }, instructions.indexOf(instr), 2) { instr = instructions[it] })
        box.addView(Flat.caption(this, tr("sbx.risk_tier")))
        var risk = s.risk
        box.addView(Flat.choice(this, RiskTier.entries.map { it.wire }, RiskTier.entries.indexOf(risk), 3) { risk = RiskTier.entries[it] })
        box.addView(Flat.caption(this, tr("sbx.thr_caption")))
        val thr = Flat.field(this, "0.65", "%.2f".format(java.util.Locale.US, s.threshold)).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(thr)
        val text = Flat.field(this, tr("sbx.hint_expected"), s.text ?: "")
        box.addView(text)
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle(tr("sbx.edit_title"))
            .setView(scroll)
            .setPositiveButton(tr("common.save")) { _, _ ->
                val ops = mutableListOf<PatchOp>()
                if (name.text.toString() != s.name) ops.add(PatchOp.Rename(s.id, name.text.toString()))
                if (instr != s.instruction) ops.add(PatchOp.SetInstruction(s.id, instr))
                if (risk != s.risk) ops.add(PatchOp.SetRisk(s.id, risk))
                val t = thr.text.toString().replace(',', '.').toDoubleOrNull()
                if (t == null || t < SimilarityEngine.CANDIDATE_FLOOR || t > 1.0) {
                    Flat.toast(this, tr("sbx.thr_invalid"))
                    return@setPositiveButton
                }
                if (Math.abs(t - s.threshold) > 1e-6) ops.add(PatchOp.SetThreshold(s.id, t))
                val newText = text.text.toString().trim().ifEmpty { null }
                if (newText != s.text) ops.add(PatchOp.SetText(s.id, newText))
                if (ops.isNotEmpty()) patch(ops, "manual edit of ${s.name}")
            }
            .setNegativeButton(tr("common.cancel"), null)
            .show()
    }

    private fun showHistory() {
        val h = store.load(graphId!!) ?: return
        val versions = h.versions.reversed()
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
        val labels = versions.map { v ->
            (if (v.version == h.current.version) "● " else "  ") + tr("sbx.history_item", v.version, fmt.format(Date(v.timeMs)), v.note, v.graph.steps.size)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(tr("sbx.history_title"))
            .setItems(labels) { _, which ->
                val v = versions[which]
                if (v.version == h.current.version) return@setItems
                if (store.restore(graphId!!, v.version) != null) {
                    appendOut(tr("sbx.restored", v.version))
                    refreshGraph(true)
                }
            }
            .setNegativeButton(tr("common.close"), null)
            .show()
    }

    /** Replay: score each step on its recorded frame and the next transition, on a worker thread. */
    private fun replay() {
        val id = graphId!!
        val g = store.load(id)?.graph ?: return
        appendOut(tr("sbx.replay_start", g.steps.size))
        Thread {
            val lines = mutableListOf<String>()
            val scores = mutableMapOf<String, Double>()
            val reports = mutableMapOf<String, ReplayTextCheck.Report>()
            g.steps.forEachIndexed { i, s ->
                // With recorded texts the text part is scored like a live run; older recordings
                // carry none, so their text is dropped and only checked live.
                val rec = s.recordedTexts
                fun withText(t: Template, texts: List<TextNode>?): Template =
                    if (texts == null) t.copy(text = null, alternates = t.alternates.map { it.copy(text = null) }) else t
                val tpl = store.template(id, s)
                val frame = store.loadBitmap(id, s.frameFile)
                if (tpl == null || frame == null) {
                    val rep = ReplayTextCheck.evaluate(s)
                    reports[s.id] = rep
                    lines.add(tr("sbx.replay_noimg", i + 1, s.name, s.plannedAction()?.describe() ?: tr("common.none")) + textLines(rep))
                    return@forEachIndexed
                }
                val raster = BitmapUtil.toRaster(frame, 192)
                val m = SandboxLogic.engine.match(withText(tpl, rec?.before), raster, rec?.before ?: emptyList())
                val d = SandboxLogic.engine.decide(m, if (s.risk == RiskTier.RISKY && rec == null) RiskTier.NORMAL else s.risk, s.threshold)
                scores[s.id] = m.score
                val a = SandboxLogic.liveAction(s, m)
                var line = "#${i + 1} ${s.name}: ${m.summary()} → ${d.verdict}" + (a?.let { tr("sbx.would", it.describe()) } ?: "")
                if (s.risk == RiskTier.RISKY && rec == null) line += tr("sbx.risky_note")
                store.loadBitmap(id, s.afterFile)?.let { after ->
                    val afterTexts = rec?.after
                    val ar = BitmapUtil.toRaster(after, 192)
                    val ma = SandboxLogic.engine.match(withText(tpl, afterTexts), ar, afterTexts ?: emptyList())
                    line += "\n    " + tr("sbx.after_action", "%.2f".format(ma.score), if (ma.score < m.score - 0.1) tr("sbx.changed") else tr("sbx.similar"))
                    // Follow the graph (branching/imported modes), not list order.
                    val next = g.successors(s.id).firstOrNull()?.let { g.step(it) }
                    val nextTpl = next?.let { store.template(id, it)?.let { t -> withText(t, afterTexts) } }
                    if (next != null && nextTpl != null) {
                        val mn = SandboxLogic.engine.match(nextTpl, ar, afterTexts ?: emptyList())
                        line += "\n    " + tr("sbx.next_visible", next.name, "%.2f".format(mn.score))
                    }
                }
                val rep = ReplayTextCheck.evaluate(s, m)
                reports[s.id] = rep
                lines.add(line + textLines(rep))
            }
            store.recordScores(id, scores)
            main.post {
                textReports.clear()
                textReports.putAll(reports)
                lines.forEach { appendOut(it) }
                appendOut(tr("sbx.replay_done"))
                refreshGraph(true)
            }
        }.start()
    }

    /** Replay output for a step's text checks (indented, one line per condition). */
    private fun textLines(r: ReplayTextCheck.Report): String =
        "\n    " + tr("sbx.texts", verdictText(r)) + r.items.joinToString("") { "\n      ${ReplayTextCheck.describe(it)}" }

    private fun appendOut(s: String) {
        outLines.addLast(s)
        while (outLines.size > 40) outLines.removeFirst()
        if (::output.isInitialized) output.text = outLines.joinToString("\n")
    }

    companion object {
        const val EXTRA_ID = "storyboard_id"
    }
}
