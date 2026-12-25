package io.github.atuynee.musebridge.storyboard

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.SeekBar
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.Instruction
import io.github.atuynee.musebridge.engine.NPoint
import io.github.atuynee.musebridge.engine.Polygon
import io.github.atuynee.musebridge.engine.RiskTier
import io.github.atuynee.musebridge.engine.SimilarityEngine
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.TextNode
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.engine.uiLabel
import io.github.atuynee.musebridge.ui.Flat

/**
 * Mark a keyframe: draw a freeform polygon on the captured frame, choose an instruction
 * (tap center / wait appear / wait disappear / never tap / Back / ask user), risk tier,
 * confidence threshold and expected text, then save crop + mask + normalized polygon.
 * In edit mode it re-marks an existing step on its stored frame.
 */
class KeyframeEditorActivity : Activity() {
    private lateinit var store: StoryboardStore
    private lateinit var storyboardId: String
    private var editStep: Step? = null
    private var frame: Bitmap? = null
    private var texts: List<TextNode> = emptyList()

    private lateinit var mark: PolygonMarkView
    private var instruction = Instruction.TAP_CENTER
    private var risk = RiskTier.NAVIGATION
    private var threshold = RiskTier.NAVIGATION.threshold

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = StoryboardStore(this)
        storyboardId = intent.getStringExtra(EXTRA_STORYBOARD) ?: run { finish(); return }
        val history = store.load(storyboardId) ?: run { Flat.toast(this, tr("kf.not_found")); finish(); return }
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_CAPTURE

        if (mode == MODE_EDIT) {
            val s = history.graph.step(intent.getStringExtra(EXTRA_STEP) ?: "") ?: run { finish(); return }
            editStep = s
            frame = store.loadBitmap(storyboardId, s.frameFile)
            instruction = s.instruction
            risk = s.risk
            threshold = s.threshold
        } else {
            val cap = CaptureFlow.lastCapture
            frame = cap?.let { BitmapFactory.decodeFile(it.frame.absolutePath) }
            texts = cap?.texts ?: emptyList()
        }

        val col = Flat.screen(this, tr("title.keyframe"), tr("kf.subtitle", history.graph.name))
        val canvasPanel = Flat.panel(col, tr("kf.draw_panel"))
        mark = PolygonMarkView(this).apply {
            bitmap = frame
            editStep?.let { setPolygon(it.polygon) }
        }
        canvasPanel.addView(mark, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Flat.dp(this, 420)))
        val regionInfo = Flat.caption(this, "")
        canvasPanel.addView(regionInfo)
        canvasPanel.addView(Flat.row(this,
            Flat.button(this, tr("kf.undo_point")) { mark.undo() },
            Flat.button(this, tr("kf.close_poly")) { if (!mark.closePolygon()) Flat.toast(this, tr("kf.draw_first")) }))
        lateinit var rectBtn: android.widget.Button
        rectBtn = Flat.button(this, tr("kf.rect_off")) {
            mark.edit.rectMode = !mark.edit.rectMode
            rectBtn.text = tr(if (mark.edit.rectMode) "kf.rect_on" else "kf.rect_off")
        }
        canvasPanel.addView(Flat.row(this, rectBtn, Flat.button(this, tr("kf.clear"), Flat.Kind.QUIET) { mark.clear() }))
        canvasPanel.addView(Flat.caption(this, tr("kf.edit_help")))
        if (frame == null) {
            canvasPanel.addView(Flat.status(this, false, tr("kf.no_frame")))
            if (editStep != null && editStep!!.frameFile == null) {
                canvasPanel.addView(Flat.caption(this, tr("kf.no_stored_frame")))
            }
        }

        val form = Flat.panel(col, tr("kf.what_panel"))
        val name = Flat.field(this, tr("kf.hint_step_name"), editStep?.name ?: tr("kf.default_step_name", history.graph.steps.size + 1))
        form.addView(name)
        form.addView(Flat.caption(this, tr("kf.instruction")))
        val markable = Instruction.MARKABLE + if (instruction in Instruction.MARKABLE) emptyList() else listOf(instruction)
        form.addView(Flat.choice(this, markable.map { it.uiLabel }, markable.indexOf(instruction), 2) { instruction = markable[it] })

        form.addView(Flat.caption(this, tr("kf.risk_caption")))
        val thrLabel = Flat.label(this, "", mono = true)
        val seek = SeekBar(this).apply { max = 59 }
        fun syncThreshold() {
            threshold = maxOf(threshold, risk.threshold)
            seek.progress = (Math.round(threshold * 100) - 40).toInt().coerceIn(0, 59)
            thrLabel.text = tr("kf.threshold", "%.2f".format(threshold), "%.2f".format(SimilarityEngine.CANDIDATE_FLOOR))
        }
        form.addView(Flat.choice(this, RiskTier.entries.map { it.wire }, RiskTier.entries.indexOf(risk), 3) {
            risk = RiskTier.entries[it]
            threshold = risk.threshold
            syncThreshold()
        })
        form.addView(thrLabel)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                threshold = (40 + progress) / 100.0
                val value = "%.2f".format(threshold)
                thrLabel.text = if (threshold < risk.threshold) tr("kf.threshold_enforced", value, risk.wire, "%.2f".format(risk.threshold))
                else tr("kf.threshold_plain", value)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        form.addView(seek)
        syncThreshold()

        val expected = Flat.field(this, tr("kf.hint_expected"), editStep?.text ?: "")
        form.addView(expected)

        fun refreshRegion() {
            val p = mark.polygon
            if (p.size < 3) {
                regionInfo.text = tr("kf.draw_hint") + "  " + tr("kf.points", p.size)
                return
            }
            val b = Polygon.bounds(p)
            regionInfo.text = tr("kf.region_info", b.describe(), p.size, "%.3f".format(Polygon.area(p)))
            if (expected.text.isBlank() && texts.isNotEmpty()) {
                texts.firstOrNull { b.contains(it.bounds.centerX, it.bounds.centerY) }?.let { expected.setText(it.text) }
            }
        }
        mark.onChanged = { refreshRegion() }
        refreshRegion()

        val actions = Flat.panel(col, tr("kf.save_panel"))
        actions.addView(Flat.button(this, if (editStep == null) tr("kf.save_new") else tr("kf.save_changes"), Flat.Kind.PRIMARY) {
            save(name.text.toString(), expected.text.toString())
        })
        actions.addView(Flat.button(this, tr("common.cancel"), Flat.Kind.QUIET) { leave() })
    }

    private fun save(name: String, expectedText: String) {
        val poly = mark.polygon
        val f = frame
        if (f != null && poly.size < 3) {
            Flat.toast(this, tr("kf.draw_first"))
            return
        }
        val text = expectedText.trim().ifEmpty { null }
        val existing = editStep
        val id = existing?.id ?: StoryboardStore.newStepId()
        val polygon: List<NPoint> = if (poly.size >= 3) poly else existing?.polygon ?: emptyList()
        if (polygon.size < 3) {
            Flat.toast(this, tr("kf.needs_region"))
            return
        }
        val crop = if (f != null) store.saveBitmap(storyboardId, "${id}_crop.png", BitmapUtil.maskedCrop(f, polygon), png = true) else existing?.cropFile
        val frameName = if (existing == null && f != null) {
            store.saveBitmap(storyboardId, "${id}_frame.jpg", BitmapUtil.scaledForDisplay(f, 720), png = false)
        } else existing?.frameFile
        val (pre, post) = Step.defaultConditions(id, instruction, threshold, text)
        val step = Step(
            id = id,
            name = name.ifBlank { tr("kf.step_fallback") },
            instruction = instruction,
            polygon = polygon,
            threshold = threshold,
            risk = risk,
            text = text,
            pre = pre,
            post = post,
            gesture = existing?.gesture,
            cropFile = crop,
            frameFile = frameName,
            afterFile = existing?.afterFile,
            lastScore = null,
            createdAtMs = existing?.createdAtMs ?: System.currentTimeMillis()
        )
        val h = if (existing == null) store.addStep(storyboardId, step, "added keyframe '${step.name}'")
        else store.replaceStep(storyboardId, step, "re-marked '${step.name}'")
        if (h == null) {
            Flat.toast(this, tr("kf.save_failed"))
            return
        }
        BridgeHub.log("storyboard ${h.graph.name}: saved step ${step.name} (v${h.current.version})")
        Flat.toast(this, tr("kf.saved_version", h.current.version, h.graph.steps.size))
        io.github.atuynee.musebridge.session.SessionController.onMarked(this, storyboardId, step.id, h.graph.steps.size)
        leave()
    }

    /** Session flow: go back to the target app (the edge handle follows, with bounded retries) instead of home. */
    private fun leave() {
        if (intent.getBooleanExtra(EXTRA_RETURN_TO_TARGET, false)) {
            io.github.atuynee.musebridge.session.SessionController.returnToTarget(this)
        }
        finish()
    }

    companion object {
        const val EXTRA_STORYBOARD = "storyboard"
        const val EXTRA_MODE = "mode"
        const val EXTRA_STEP = "step"
        const val MODE_CAPTURE = "capture"
        const val MODE_EDIT = "edit"
        const val EXTRA_RETURN_TO_TARGET = "return_to_target"
    }
}
