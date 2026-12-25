package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recorded teach-mode texts (replay checks, persistence, share) and shadow-mode step selection. */
class SandboxChecksTest {
    private val box = NRect(0.1, 0.1, 0.3, 0.2)
    private fun nodes(vararg t: String) = t.map { TextNode(it, box) }
    private val poly = Polygon.rect(NRect(0.4, 0.4, 0.6, 0.5))

    private fun step(
        risk: RiskTier = RiskTier.NAVIGATION,
        text: String? = null,
        pre: List<WaitCondition> = emptyList(),
        post: List<WaitCondition> = emptyList(),
        rec: RecordedTexts? = null,
        instruction: Instruction = Instruction.TAP_CENTER,
        id: String = "s1"
    ) = Step(id, "step $id", instruction, poly, risk = risk, text = text, pre = pre, post = post, recordedTexts = rec)

    private fun match(textMatched: Boolean) = MatchResult(0.95, 0.95, if (textMatched) 1.0 else 0.2, 1.0, 1.0, NRect(0.4, 0.4, 0.6, 0.5), textMatched)

    // --- replay text checks -------------------------------------------------------------------

    @Test
    fun oldStepWithoutRecordedTextsIsNotChecked() {
        val r = ReplayTextCheck.evaluate(step(risk = RiskTier.RISKY, text = "Buy", pre = listOf(WaitCondition.TextVisible("Buy"))))
        assertFalse(r.recorded)
        assertTrue(r.items.isEmpty())
        assertNull(r.passed)
        assertTrue(r.verdict().startsWith("NOT CHECKED"))
    }

    @Test
    fun preAndPostTextConditionsUseBeforeAndAfterTexts() {
        val s = step(
            pre = listOf(WaitCondition.TextVisible("Start"), WaitCondition.TextGone("Error")),
            post = listOf(WaitCondition.TextVisible("Done"), WaitCondition.FrameStable()),
            rec = RecordedTexts(nodes("Start", "Settings"), nodes("Done!"))
        )
        val r = ReplayTextCheck.evaluate(s)
        assertEquals(3, r.items.size) // frame_stable is not a text condition
        assertTrue(r.items.all { it.ok == true })
        assertEquals(true, r.passed)
        assertEquals("PASS", r.verdict())
    }

    @Test
    fun failingTextConditionFailsTheStep() {
        val s = step(pre = listOf(WaitCondition.TextVisible("Start")), rec = RecordedTexts(nodes("Home"), nodes()))
        val r = ReplayTextCheck.evaluate(s)
        assertEquals(false, r.items.single().ok)
        assertEquals(false, r.passed)
        assertEquals("FAIL", r.verdict())
    }

    @Test
    fun missingAfterTextsLeavePostConditionsUnjudged() {
        val s = step(pre = listOf(WaitCondition.TextVisible("Start")), post = listOf(WaitCondition.TextVisible("Done")),
            rec = RecordedTexts(nodes("Start"), null))
        val r = ReplayTextCheck.evaluate(s)
        assertEquals(true, r.items[0].ok)
        assertNull(r.items[1].ok)
        assertNull(r.passed)
        assertTrue(r.verdict().startsWith("PARTIAL"))
    }

    @Test
    fun riskyStepNeedsExpectedTextInRecording() {
        val rec = RecordedTexts(nodes("Confirm purchase", "Cancel"), nodes())
        assertEquals(true, ReplayTextCheck.evaluate(step(risk = RiskTier.RISKY, text = "Confirm purchase", rec = rec)).passed)
        assertEquals(false, ReplayTextCheck.evaluate(step(risk = RiskTier.RISKY, text = "Delete account", rec = rec)).passed)
        // No expected text at all: a risky step can never pass the text rule.
        assertEquals(false, ReplayTextCheck.evaluate(step(risk = RiskTier.RISKY, text = null, rec = rec)).passed)
        // Non-risky steps get no text-rule item.
        assertTrue(ReplayTextCheck.evaluate(step(risk = RiskTier.NORMAL, text = "Delete account", rec = rec)).items.isEmpty())
    }

    @Test
    fun riskyStepWithKeyframeUsesTheMatchTextResult() {
        val s = step(risk = RiskTier.RISKY, text = "Confirm purchase", rec = RecordedTexts(nodes("Confirm purchase"), nodes()))
        assertEquals(true, ReplayTextCheck.evaluate(s, match(textMatched = true)).passed)
        assertEquals(false, ReplayTextCheck.evaluate(s, match(textMatched = false)).passed)
    }

    @Test
    fun replayRiskyDecisionMatchesLiveGateWhenTextsRecorded() {
        // Same engine call the sandbox replay makes: template text + recorded before-texts.
        val frame = Raster(96, 96, IntArray(96 * 96) { if ((it / 96 + it % 96) % 7 < 3) 0xFF202020.toInt() else 0xFFF0F0F0.toInt() })
        val region = NRect(0.25, 0.25, 0.75, 0.75)
        val crop = frame.cropNorm(region)
        val tpl = Template(crop, Mask.full(crop.width, crop.height), region, "Confirm purchase")
        val engine = SimilarityEngine()
        val ok = engine.match(tpl, frame, listOf(TextNode("Confirm purchase", region)))
        val wrong = engine.match(tpl, frame, listOf(TextNode("Something else", region)))
        assertEquals(Verdict.ACT, engine.decide(ok, RiskTier.RISKY).verdict)
        assertEquals(Verdict.CANDIDATE, engine.decide(wrong, RiskTier.RISKY).verdict)
    }

    // --- bounding ----------------------------------------------------------------------------

    @Test
    fun captureDedupesTrimsAndCaps() {
        val many = (1..100).map { TextNode("text $it", box) } + TextNode("text 1", box)
        val b = RecordedTexts.bound(many)
        assertEquals(RecordedTexts.MAX_COUNT, b.size)
        assertEquals(b.map { it.text }.distinct(), b.map { it.text })
        val long = RecordedTexts.bound(listOf(TextNode("  " + "x".repeat(500) + "  ", box), TextNode("   ", box)))
        assertEquals(1, long.size)
        assertEquals(RecordedTexts.MAX_LEN, long.single().text.length)
    }

    // --- persistence -------------------------------------------------------------------------

    private fun roundTrip(h: GraphHistory) = GraphHistory.fromJson(Json.parseObject(Json.stringify(h.toJson())))

    @Test
    fun recordedTextsSurviveJsonRoundTrip() {
        val rec = RecordedTexts(nodes("Start", "Settings"), nodes("Done"))
        val g = StoryboardGraph("sb1", "g", "teach", steps = listOf(step(rec = rec)))
        val back = roundTrip(GraphHistory.create(g, 1)).graph.steps.single()
        assertEquals(rec, back.recordedTexts)
        // "after" absent stays absent (not an empty list).
        val noAfter = RecordedTexts(nodes("Start"), null)
        val back2 = roundTrip(GraphHistory.create(g.copy(steps = listOf(step(rec = noAfter))), 1)).graph.steps.single()
        assertEquals(noAfter, back2.recordedTexts)
        assertNull(back2.recordedTexts!!.after)
    }

    @Test
    fun stepsWithoutRecordedTextsSerializeAsBeforeAndOldJsonLoads() {
        val s = step()
        assertFalse(s.toJson().containsKey("recorded_texts"))
        // A step as written by older versions (no recorded_texts key) loads with null.
        val old = """{"id":"s1","name":"old","instruction":"tap_center","polygon":[[0.1,0.1],[0.2,0.1],[0.2,0.2]],"pre":[],"post":[]}"""
        val loaded = Step.fromJson(Json.parseObject(old))
        assertNull(loaded.recordedTexts)
        assertNull(ReplayTextCheck.evaluate(loaded).passed)
    }

    @Test
    fun recordedTextsSurviveEditsAndUndo() {
        val rec = RecordedTexts(nodes("Start"), nodes("Done"))
        val h = GraphHistory.create(StoryboardGraph("sb1", "g", steps = listOf(step(rec = rec))), 1)
        h.applyPatch(listOf(PatchOp.Rename("s1", "renamed"), PatchOp.SetRisk("s1", RiskTier.RISKY)), "edit", 2)
        assertEquals(rec, roundTrip(h).graph.steps.single().recordedTexts)
        h.undo(3)
        assertEquals(rec, roundTrip(h).graph.steps.single().recordedTexts)
    }

    @Test
    fun shareAlwaysDropsRecordedTextsAndHasNoSensitiveKeys() {
        val g = StoryboardGraph("sb1", "g", steps = listOf(step(rec = RecordedTexts(nodes("Balance 1.000"), nodes("OK")))))
        for (strip in listOf(false, true)) {
            val clean = ShareSanitizer.sanitize(g, strip)
            assertNull(clean.steps.single().recordedTexts)
            val json = Json.stringify(clean.toJson())
            assertFalse(json.contains("recorded_texts"))
            assertTrue(PackageSafety.sensitiveKeys(Json.parse(json)).isEmpty())
        }
    }

    // --- shadow mode -------------------------------------------------------------------------

    private val red = 0xFFE01010.toInt()
    private val grey = 0xFF808080.toInt()
    private val redCond = WaitCondition.ColorMatch(NRect(0.0, 0.0, 0.5, 0.5), listOf(ColorRange(listOf(200, 0, 0), listOf(255, 60, 60))), 0.01)

    @Test
    fun shadowIncludesKeyframeAndColourOnlySteps() {
        val g = StoryboardGraph("sb1", "g", steps = listOf(
            step(id = "kf"),
            step(id = "col", pre = listOf(redCond)),
            step(id = "both", pre = listOf(redCond)),
            step(id = "textonly", pre = listOf(WaitCondition.TextVisible("Hi")))
        ))
        val e = ShadowPlan.entries(g, setOf("kf", "both"))
        assertEquals(listOf("kf", "col", "both"), e.map { it.step.id })
        assertEquals(listOf(ShadowPlan.Kind.KEYFRAME, ShadowPlan.Kind.COLOR, ShadowPlan.Kind.KEYFRAME_AND_COLOR), e.map { it.kind })
        assertTrue(ShadowPlan.entries(g.copy(steps = listOf(g.steps[3])), emptySet()).isEmpty())
    }

    private fun frame(redPixels: Int): Raster {
        val px = IntArray(100 * 100) { grey }
        // Paint red inside the top-left quadrant (the roi), row by row.
        var n = 0
        loop@ for (y in 0 until 50) for (x in 0 until 50) { if (n >= redPixels) break@loop; px[y * 100 + x] = red; n++ }
        return Raster(100, 100, px)
    }

    @Test
    fun colourCheckReportsFractionAndMatch() {
        val hit = ShadowPlan.evaluate(redCond, frame(150))
        assertTrue(hit.matched)
        assertEquals(150, hit.pixels)
        assertEquals(100, hit.required)
        assertEquals(0.015, hit.fraction, 1e-9)
        assertTrue(hit.describe().startsWith("matched"))
        val miss = ShadowPlan.evaluate(redCond, frame(50))
        assertFalse(miss.matched)
        assertTrue(miss.describe().startsWith("NOT matched"))
        // Agrees with the condition the runner evaluates.
        assertEquals(redCond.evaluate(frame(150)), hit.matched)
        assertEquals(redCond.evaluate(frame(50)), miss.matched)
        assertTrue(ShadowPlan.evaluate(redCond.copy(inverse = true), frame(50)).matched)
    }

    @Test
    fun colourOnlyStepActsOnlyWhenColourMatches() {
        val e = ShadowPlan.Entry(step(id = "col", pre = listOf(redCond)), ShadowPlan.Kind.COLOR)
        val hit = ShadowPlan.judge(e, null, null, frame(150))
        assertTrue(hit.acting)
        assertEquals(1.0, hit.rank, 0.0)
        val miss = ShadowPlan.judge(e, null, null, frame(10))
        assertFalse(miss.acting)
        assertEquals("colour not matched", miss.reason)
        val noFrame = ShadowPlan.judge(e, null, null, null)
        assertFalse(noFrame.acting)
        assertNull(noFrame.colors)
    }

    @Test
    fun keyframeAndColourStepNeedsBoth() {
        val e = ShadowPlan.Entry(step(id = "both", pre = listOf(redCond)), ShadowPlan.Kind.KEYFRAME_AND_COLOR)
        val m = match(true)
        val act = SimilarityEngine().decide(m, RiskTier.NAVIGATION)
        assertTrue(ShadowPlan.judge(e, m, act, frame(150)).acting)
        assertFalse(ShadowPlan.judge(e, m, act, frame(10)).acting)
        val weak = m.copy(score = 0.5)
        assertFalse(ShadowPlan.judge(e, weak, SimilarityEngine().decide(weak, RiskTier.NAVIGATION), frame(150)).acting)
    }

    @Test
    fun bestPrefersActingActionableSteps() {
        val colour = ShadowPlan.judge(ShadowPlan.Entry(step(id = "col", pre = listOf(redCond)), ShadowPlan.Kind.COLOR), null, null, frame(150))
        val weakKf = match(true).copy(score = 0.5)
        val kf = ShadowPlan.judge(ShadowPlan.Entry(step(id = "kf"), ShadowPlan.Kind.KEYFRAME), weakKf,
            SimilarityEngine().decide(weakKf, RiskTier.NAVIGATION), frame(150))
        val guard = ShadowPlan.judge(ShadowPlan.Entry(step(id = "g", instruction = Instruction.NEVER_TAP, pre = listOf(redCond)), ShadowPlan.Kind.COLOR),
            null, null, frame(150))
        assertEquals("col", ShadowPlan.best(listOf(kf, colour, guard))?.entry?.step?.id)
        assertEquals("kf", ShadowPlan.best(listOf(kf, guard))?.entry?.step?.id)
        assertNull(ShadowPlan.best(listOf(guard)))
    }
}
