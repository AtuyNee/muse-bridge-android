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
        col = Flat.screen(this, "Preview sandbox", "replay · shadow · step-by-step · edit · correct")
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
        val p = Flat.panel(col, "Pick a storyboard")
        val all = store.list()
        if (all.isEmpty()) p.addView(Flat.caption(this, "No storyboards yet. Create one in Storyboards or Teach mode."))
        all.forEach { g ->
            p.addView(Flat.button(this, "${g.name} · ${g.steps.size} steps · ${g.source}") {
                startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(EXTRA_ID, g.id))
            })
        }
    }

    private fun buildSandbox() {
        val id = graphId!!
        header = Flat.panel(col, "Storyboard")

        val modes = Flat.panel(col, "Run modes")
        modes.addView(Flat.button(this, "▶ Replay over recording", Flat.Kind.PRIMARY) { replay() })
        modes.addView(Flat.caption(this, "Scores each step against its own recorded frames and checks text conditions (and the risky-step text rule) against the texts teach mode recorded. Steps without recorded texts are marked NOT CHECKED. Offline, nothing on screen is touched."))
        modes.addView(Flat.button(this, "◎ Shadow mode (live, taps nothing)") {
            ShadowMode.start(this, id) { appendOut(it) }
        })
        modes.addView(Flat.caption(this, "Floating CHECK button over the real app; draws where it would tap. Colour (ColorMatch) steps show their search area, matched / not matched and the pixel fraction."))
        modes.addView(Flat.button(this, "⏭ Step-by-step (live, approve each)") {
            StepByStep(this, id) { appendOut(it) }.start()
        })
        modes.addView(Flat.caption(this, "Each step needs Check → Approve. Follows graph edges; extra branches appear as Go-to buttons."))
        modes.addView(Flat.button(this, "⚡ Run mode (auto)") { confirmAutoRun() })
        modes.addView(Flat.caption(this, "Runs the whole mode unattended (Maa-style: recognise → act → next / on_error). Unsupported steps stop and ask you. Stop from the floating AUTO RUN panel, the notification or the kill switch."))
        output = Flat.label(this, "", mono = true, sizeSp = 12f)
        modes.addView(output)

        stepsBody = Flat.panel(col, "Steps")

        val chat = Flat.panel(col, "Correct via chat with the agent")
        chat.addView(Flat.caption(this, "Describe the fix, e.g. \"step 2 should wait for the Done text\". The agent answers through the daemon with a graph_patch, applied here as a new version (undoable)."))
        val input = Flat.field(this, "Correction for the agent", multiLine = true)
        chat.addView(input)
        chat.addView(Flat.button(this, "Send correction", Flat.Kind.PRIMARY) {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return@button
            val g = store.load(id)?.graph ?: return@button
            val sent = BridgeHub.send(Msg.Chat(BridgeHub.newId("c"), text, "user", correctionContext(g)))
            if (sent) {
                BridgeHub.addChat(BridgeHub.ChatEntry("you", text, System.currentTimeMillis(), "storyboard ${g.id}"))
                input.setText("")
                appendOut("correction sent; waiting for agent patch")
            } else {
                appendOut("NOT sent: bridge is not connected to a daemon")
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
        chatLog.text = entries.joinToString("\n") { "${it.from}: ${it.text}" }
    }

    private fun refreshGraph(force: Boolean) {
        val h = store.load(graphId!!) ?: return
        if (!force && h.current.version == shownVersion) return
        if (shownVersion != -1 && h.current.version != shownVersion) appendOut("graph now v${h.current.version}: ${h.current.note}")
        shownVersion = h.current.version
        val g = h.graph

        header.removeAllViews()
        header.addView(Flat.label(this, g.name, mono = true, bold = true, sizeSp = 16f))
        header.addView(Flat.caption(this, "id ${g.id} · source ${g.source} · ${g.steps.size} steps · version ${h.current.version} (${h.current.note})"))
        if (g.isBranching) {
            header.addView(Flat.caption(this, "branching graph: ${g.links.size} edges (next / interrupt / on_error), see each step"))
        } else {
            header.addView(Flat.caption(this, "edges: " + (if (g.edges.isEmpty()) "(none)" else g.edges.joinToString(" → ") { it.first } + " → " + g.edges.last().second)))
        }
        val unsupported = g.steps.count { it.note?.startsWith("UNSUPPORTED") == true }
        if (unsupported > 0) {
            header.addView(Flat.status(this, false, "$unsupported unsupported imported node(s): kept as \"ask user\" steps. Edit or replace them before relying on auto runs."))
        }
        if (g.report.isNotEmpty()) {
            header.addView(Flat.button(this, "Import report (${g.report.size} lines)") {
                AlertDialog.Builder(this).setTitle("Import report").setMessage(g.report.joinToString("\n"))
                    .setPositiveButton("Close", null).show()
            })
        }
        header.addView(Flat.row(this,
            Flat.button(this, "↶ Undo") {
                if (store.undo(g.id) == null) Flat.toast(this, "Nothing to undo.") else refreshGraph(true)
            },
            Flat.button(this, "Version history") { showHistory() }
        ))

        stepsBody.removeAllViews()
        if (g.steps.isEmpty()) stepsBody.addView(Flat.caption(this, "No steps yet. Add keyframes in Storyboards or record them in Teach mode."))
        g.steps.forEachIndexed { i, s -> stepsBody.addView(stepCard(g, i, s)) }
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
        info.addView(Flat.label(this, "${s.instruction.label} · risk ${s.risk.wire} · thr %.2f".format(s.threshold), mono = true, sizeSp = 12f))
        info.addView(Flat.label(this, "score: " + (s.lastScore?.let { "%.2f".format(it) } ?: "not run"), mono = true, sizeSp = 12f,
            color = when {
                s.lastScore == null -> Flat.INK
                s.lastScore >= maxOf(s.threshold, s.risk.threshold) -> Flat.OK_GREEN
                s.lastScore >= SimilarityEngine.CANDIDATE_FLOOR -> Flat.WARN
                else -> Flat.RED
            }))
        textReports[s.id]?.let { r ->
            info.addView(Flat.label(this, "replay texts: ${r.verdict()}", mono = true, sizeSp = 12f,
                color = when (r.passed) { true -> Flat.OK_GREEN; false -> Flat.RED; null -> Flat.INK }))
        }
        top.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(top)

        val details = buildString {
            append("region ${s.region.describe()} (${s.polygon.size}-pt polygon)\n")
            append("captured: crop=${s.cropFile ?: "-"} frame=${s.frameFile ?: "-"} after=${s.afterFile ?: "-"}\n")
            append("text: ${s.text ?: "-"}\n")
            val rec = s.recordedTexts
            append("recorded texts: " + (if (rec == null) "none (older or non-teach step; text checked only live)"
                else "${rec.before.size} before · ${rec.after?.size?.toString() ?: "no"} after") + "\n")
            append("action: ${s.plannedAction()?.describe() ?: "(none — observe only)"}\n")
            append("pre: ${if (s.pre.isEmpty()) "-" else s.pre.joinToString("; ") { it.describe() }}\n")
            append("post: ${if (s.post.isEmpty()) "-" else s.post.joinToString("; ") { it.describe() }}")
            s.roi?.let { append("\nsearch area: ${it.describe()}") }
            if (g.isBranching) {
                fun names(kind: String) = g.successors(s.id, kind).joinToString(", ") { id -> g.step(id)?.name ?: id }
                append("\nnext: ${names("next").ifEmpty { "(end)" }}")
                names("interrupt").takeIf { it.isNotEmpty() }?.let { append("\ninterrupt: $it") }
                names("on_error").takeIf { it.isNotEmpty() }?.let { append("\non_error: $it") }
            }
            g.timings[s.id]?.takeIf { it.isNotEmpty() }?.let {
                append("\nobserved transitions: ${it.joinToString()}ms → wait bound ${g.waitBounds().boundFor(s.id)}ms")
            }
        }
        card.addView(Flat.label(this, details, mono = true, sizeSp = 11f))
        s.recordedTexts?.let { rec ->
            card.addView(Flat.button(this, "Recorded texts (${rec.before.size} / ${rec.after?.size ?: 0})") {
                fun list(l: List<TextNode>?) = l?.joinToString("\n") { "• ${it.text}" }?.ifEmpty { "(none)" } ?: "(not recorded)"
                AlertDialog.Builder(this).setTitle("Recorded texts · ${s.name}")
                    .setMessage("Before the step:\n${list(rec.before)}\n\nAfter it settled:\n${list(rec.after)}\n\n" +
                        "Capped at ${io.github.atuynee.musebridge.engine.RecordedTexts.MAX_COUNT} texts × " +
                        "${io.github.atuynee.musebridge.engine.RecordedTexts.MAX_LEN} chars; password fields are never recorded.")
                    .setPositiveButton("Close", null).show()
            })
        }
        card.addView(Flat.row(this,
            Flat.button(this, "▲") { if (i > 0) patch(listOf(PatchOp.Move(s.id, i - 1)), "move ${s.name} up") },
            Flat.button(this, "▼") { if (i < g.steps.size - 1) patch(listOf(PatchOp.Move(s.id, i + 1)), "move ${s.name} down") },
            Flat.button(this, "Edit") { editDialog(s) }
        ))
        card.addView(Flat.row(this,
            Flat.button(this, "Re-mark region") {
                startActivity(Intent(this, KeyframeEditorActivity::class.java)
                    .putExtra(KeyframeEditorActivity.EXTRA_STORYBOARD, g.id)
                    .putExtra(KeyframeEditorActivity.EXTRA_MODE, KeyframeEditorActivity.MODE_EDIT)
                    .putExtra(KeyframeEditorActivity.EXTRA_STEP, s.id))
            },
            Flat.button(this, "Delete", Flat.Kind.DANGER) {
                AlertDialog.Builder(this).setTitle("Delete step ${s.name}?")
                    .setMessage("You can undo this from the storyboard header.")
                    .setPositiveButton("Delete") { _, _ -> patch(listOf(PatchOp.Delete(s.id)), "delete ${s.name}") }
                    .setNegativeButton("Keep", null).show()
            }
        ))
        return card
    }

    private fun confirmAutoRun() {
        val id = graphId ?: return
        val g = store.load(id)?.graph ?: return
        val svc = io.github.atuynee.musebridge.a11y.MuseAccessibilityService.instance
        if (svc == null) {
            Flat.toast(this, "Enable the Muse Bridge accessibility service first."); return
        }
        val unsupported = g.steps.count { it.note?.startsWith("UNSUPPORTED") == true }
        AlertDialog.Builder(this).setTitle("Run \"${g.name}\" automatically?")
            .setMessage("${g.steps.size} steps, up to 200 actions. Acts only inside allowlisted apps and stops when paused." +
                (if (unsupported > 0) "\n\n$unsupported unsupported step(s) will stop and ask you." else "") +
                "\n\nOpen the target app's start screen after pressing Run.")
            .setPositiveButton("Run") { _, _ ->
                val started = io.github.atuynee.musebridge.run.AutoRunner(svc, id, 200,
                    onProgress = { p -> main.post { appendOut(p) } }) { status, steps, detail ->
                    main.post { appendOut("auto run → $status after $steps actions: $detail") }
                }.start()
                if (started) moveTaskToBack(true)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun patch(ops: List<PatchOp>, note: String) {
        val (h, err) = store.applyPatch(graphId!!, ops, note)
        if (h == null) Flat.toast(this, "Edit rejected: $err") else refreshGraph(true)
    }

    private fun editDialog(s: Step) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = Flat.dp(this@PreviewSandboxActivity, 12)
            setPadding(p, p, p, p)
        }
        val name = Flat.field(this, "Name", s.name)
        box.addView(name)
        box.addView(Flat.caption(this, "Instruction"))
        val instructions = Instruction.entries
        var instr = s.instruction
        box.addView(Flat.choice(this, instructions.map { it.label }, instructions.indexOf(instr), 2) { instr = instructions[it] })
        box.addView(Flat.caption(this, "Risk tier"))
        var risk = s.risk
        box.addView(Flat.choice(this, RiskTier.entries.map { it.wire }, RiskTier.entries.indexOf(risk), 3) { risk = RiskTier.entries[it] })
        box.addView(Flat.caption(this, "Threshold (0.40–1.00; the tier minimum still applies)"))
        val thr = Flat.field(this, "0.65", "%.2f".format(java.util.Locale.US, s.threshold)).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(thr)
        val text = Flat.field(this, "Expected text (optional)", s.text ?: "")
        box.addView(text)
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("Edit step")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                val ops = mutableListOf<PatchOp>()
                if (name.text.toString() != s.name) ops.add(PatchOp.Rename(s.id, name.text.toString()))
                if (instr != s.instruction) ops.add(PatchOp.SetInstruction(s.id, instr))
                if (risk != s.risk) ops.add(PatchOp.SetRisk(s.id, risk))
                val t = thr.text.toString().replace(',', '.').toDoubleOrNull()
                if (t == null || t < SimilarityEngine.CANDIDATE_FLOOR || t > 1.0) {
                    Flat.toast(this, "Threshold must be between 0.40 and 1.00")
                    return@setPositiveButton
                }
                if (Math.abs(t - s.threshold) > 1e-6) ops.add(PatchOp.SetThreshold(s.id, t))
                val newText = text.text.toString().trim().ifEmpty { null }
                if (newText != s.text) ops.add(PatchOp.SetText(s.id, newText))
                if (ops.isNotEmpty()) patch(ops, "manual edit of ${s.name}")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHistory() {
        val h = store.load(graphId!!) ?: return
        val versions = h.versions.reversed()
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
        val labels = versions.map { v ->
            (if (v.version == h.current.version) "● " else "  ") + "v${v.version} · ${fmt.format(Date(v.timeMs))} · ${v.note} · ${v.graph.steps.size} steps"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Version history (tap to restore)")
            .setItems(labels) { _, which ->
                val v = versions[which]
                if (v.version == h.current.version) return@setItems
                if (store.restore(graphId!!, v.version) != null) {
                    appendOut("restored v${v.version} as a new version")
                    refreshGraph(true)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Replay: score each step on its recorded frame and the next transition, on a worker thread. */
    private fun replay() {
        val id = graphId!!
        val g = store.load(id)?.graph ?: return
        appendOut("replay: ${g.steps.size} steps…")
        Thread {
            val lines = mutableListOf<String>()
            val scores = mutableMapOf<String, Double>()
            val reports = mutableMapOf<String, ReplayTextCheck.Report>()
            g.steps.forEachIndexed { i, s ->
                // With recorded texts the text part is scored like a live run; older recordings
                // carry none, so their text is dropped and only checked live.
                val rec = s.recordedTexts
                fun withText(t: Template, texts: List<TextNode>?) = if (texts == null) t.copy(text = null) else t
                val tpl = store.template(id, s)
                val frame = store.loadBitmap(id, s.frameFile)
                if (tpl == null || frame == null) {
                    val tr = ReplayTextCheck.evaluate(s)
                    reports[s.id] = tr
                    lines.add("#${i + 1} ${s.name}: no image data (text-only step) — action ${s.plannedAction()?.describe() ?: "none"}" + textLines(tr))
                    return@forEachIndexed
                }
                val raster = BitmapUtil.toRaster(frame, 192)
                val m = SandboxLogic.engine.match(withText(tpl, rec?.before), raster, rec?.before ?: emptyList())
                val d = SandboxLogic.engine.decide(m, if (s.risk == RiskTier.RISKY && rec == null) RiskTier.NORMAL else s.risk, s.threshold)
                scores[s.id] = m.score
                val a = SandboxLogic.liveAction(s, m)
                var line = "#${i + 1} ${s.name}: ${m.summary()} → ${d.verdict}" + (a?.let { " · would ${it.describe()}" } ?: "")
                if (s.risk == RiskTier.RISKY && rec == null) line += " (risky: no recorded texts, live run also requires matching text)"
                store.loadBitmap(id, s.afterFile)?.let { after ->
                    val afterTexts = rec?.after
                    val ar = BitmapUtil.toRaster(after, 192)
                    val ma = SandboxLogic.engine.match(withText(tpl, afterTexts), ar, afterTexts ?: emptyList())
                    line += "\n    after action: own keyframe %.2f (%s)".format(ma.score, if (ma.score < m.score - 0.1) "screen changed" else "still similar")
                    // Follow the graph (branching/imported modes), not list order.
                    val next = g.successors(s.id).firstOrNull()?.let { g.step(it) }
                    val nextTpl = next?.let { store.template(id, it)?.let { t -> withText(t, afterTexts) } }
                    if (next != null && nextTpl != null) {
                        val mn = SandboxLogic.engine.match(nextTpl, ar, afterTexts ?: emptyList())
                        line += "\n    next step '${next.name}' visible after: %.2f".format(mn.score)
                    }
                }
                val tr = ReplayTextCheck.evaluate(s, m)
                reports[s.id] = tr
                lines.add(line + textLines(tr))
            }
            store.recordScores(id, scores)
            main.post {
                textReports.clear()
                textReports.putAll(reports)
                lines.forEach { appendOut(it) }
                appendOut("replay done.")
                refreshGraph(true)
            }
        }.start()
    }

    /** Replay output for a step's text checks (indented, one line per condition). */
    private fun textLines(r: ReplayTextCheck.Report): String =
        "\n    texts: ${r.verdict()}" + r.items.joinToString("") { "\n      ${ReplayTextCheck.describe(it)}" }

    private fun appendOut(s: String) {
        outLines.addLast(s)
        while (outLines.size > 40) outLines.removeFirst()
        if (::output.isInitialized) output.text = outLines.joinToString("\n")
    }

    companion object {
        const val EXTRA_ID = "storyboard_id"
    }
}
