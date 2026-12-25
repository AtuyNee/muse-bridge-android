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
        val history = store.load(storyboardId) ?: run { Flat.toast(this, "Storyboard not found"); finish(); return }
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

        val col = Flat.screen(this, "Mark keyframe", "Storyboard: ${history.graph.name}")
        val canvasPanel = Flat.panel(col, "1 · Draw the region with your finger")
        mark = PolygonMarkView(this).apply {
            bitmap = frame
            editStep?.let { setPolygon(it.polygon) }
        }
        canvasPanel.addView(mark, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Flat.dp(this, 420)))
        val regionInfo = Flat.caption(this, "")
        canvasPanel.addView(regionInfo)
        canvasPanel.addView(Flat.button(this, "Clear polygon", Flat.Kind.QUIET) { mark.clear() })
        if (frame == null) {
            canvasPanel.addView(Flat.status(this, false, "No frame available. Capture again or import an image."))
            if (editStep != null && editStep!!.frameFile == null) {
                canvasPanel.addView(Flat.caption(this, "This step has no stored frame (taught on Android < 11). You can still edit instruction/threshold."))
            }
        }

        val form = Flat.panel(col, "2 · What should happen")
        val name = Flat.field(this, "Step name", editStep?.name ?: "Step ${history.graph.steps.size + 1}")
        form.addView(name)
        form.addView(Flat.caption(this, "Instruction"))
        val markable = Instruction.MARKABLE + if (instruction in Instruction.MARKABLE) emptyList() else listOf(instruction)
        form.addView(Flat.choice(this, markable.map { it.label }, markable.indexOf(instruction), 2) { instruction = markable[it] })

        form.addView(Flat.caption(this, "Risk tier (navigation ≥0.65, normal ≥0.75, risky ≥0.90 + matching text)"))
        val thrLabel = Flat.label(this, "", mono = true)
        val seek = SeekBar(this).apply { max = 59 }
        fun syncThreshold() {
            threshold = maxOf(threshold, risk.threshold)
            seek.progress = (Math.round(threshold * 100) - 40).toInt().coerceIn(0, 59)
            thrLabel.text = "Confidence threshold: %.2f (floor %.2f)".format(threshold, SimilarityEngine.CANDIDATE_FLOOR)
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
                thrLabel.text = "Confidence threshold: %.2f%s".format(threshold, if (threshold < risk.threshold) " (tier ${risk.wire} enforces %.2f)".format(risk.threshold) else "")
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        form.addView(seek)
        syncThreshold()

        val expected = Flat.field(this, "Expected text near the region (optional)", editStep?.text ?: "")
        form.addView(expected)

        fun refreshRegion() {
            val p = mark.polygon
            if (p.size < 3) {
                regionInfo.text = "Draw a closed shape around the element (at least 3 points)."
                return
            }
            val b = Polygon.bounds(p)
            regionInfo.text = "Region ${b.describe()} · ${p.size} pts · area %.3f".format(Polygon.area(p))
            if (expected.text.isBlank() && texts.isNotEmpty()) {
                texts.firstOrNull { b.contains(it.bounds.centerX, it.bounds.centerY) }?.let { expected.setText(it.text) }
            }
        }
        mark.onChanged = { refreshRegion() }
        refreshRegion()

        val actions = Flat.panel(col, "3 · Save")
        actions.addView(Flat.button(this, if (editStep == null) "Save keyframe step" else "Save changes", Flat.Kind.PRIMARY) {
            save(name.text.toString(), expected.text.toString())
        })
        actions.addView(Flat.button(this, "Cancel", Flat.Kind.QUIET) { finish() })
    }

    private fun save(name: String, expectedText: String) {
        val poly = mark.polygon
        val f = frame
        if (f != null && poly.size < 3) {
            Flat.toast(this, "Draw the region first.")
            return
        }
        val text = expectedText.trim().ifEmpty { null }
        val existing = editStep
        val id = existing?.id ?: StoryboardStore.newStepId()
        val polygon: List<NPoint> = if (poly.size >= 3) poly else existing?.polygon ?: emptyList()
        if (polygon.size < 3) {
            Flat.toast(this, "This step needs a region.")
            return
        }
        val crop = if (f != null) store.saveBitmap(storyboardId, "${id}_crop.png", BitmapUtil.maskedCrop(f, polygon), png = true) else existing?.cropFile
        val frameName = if (existing == null && f != null) {
            store.saveBitmap(storyboardId, "${id}_frame.jpg", BitmapUtil.scaledForDisplay(f, 720), png = false)
        } else existing?.frameFile
        val (pre, post) = Step.defaultConditions(id, instruction, threshold, text)
        val step = Step(
            id = id,
            name = name.ifBlank { "Step" },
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
            Flat.toast(this, "Save failed.")
            return
        }
        BridgeHub.log("storyboard ${h.graph.name}: saved step ${step.name} (v${h.current.version})")
        Flat.toast(this, "Saved (version ${h.current.version}).")
        finish()
    }

    companion object {
        const val EXTRA_STORYBOARD = "storyboard"
        const val EXTRA_MODE = "mode"
        const val EXTRA_STEP = "step"
        const val MODE_CAPTURE = "capture"
        const val MODE_EDIT = "edit"
    }
}
