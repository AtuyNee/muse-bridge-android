package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** TemplateMatch with several templates (best score wins) and plain Swipe begin_offset / end_offset. */
class MultiTemplateTest {
    private fun import(node: String, sizes: (String) -> Pair<Int, Int>? = { null }): MaaImportResult {
        val nodes = MaaImporter.parsePipelines(mapOf("p.json" to """{"A":$node}"""), mutableListOf())
        return MaaImporter.import(nodes, listOf(PackageEntry("A", "A")), 1280 to 720, sizes, 0)
    }

    private fun step(r: MaaImportResult) = r.modes.single().graph.steps.single()

    private fun warns(r: MaaImportResult) = r.notes.filter { it.level == ReportLevel.WARN }.map { it.message }

    // --- importer: template lists ---------------------------------------------------------------

    @Test
    fun allTemplatesKeptWithOwnRegions() {
        val sizes = mapOf("a.png" to (128 to 64), "b.png" to (64 to 32), "c.png" to (32 to 32))
        val r = import("""{"recognition":"TemplateMatch","template":["a.png","b.png","c.png"],"action":"Click"}""", sizes::get)
        val mode = r.modes.single()
        val s = step(r)
        assertEquals(0, r.unsupported)
        assertEquals(Instruction.TAP_CENTER, s.instruction)
        assertEquals("a.png", mode.templates[s.id])
        val alts = mode.alternates.getValue(s.id)
        assertEquals(listOf("b.png", "c.png"), alts.map { it.path })
        // Polygon follows the first template; each alternate keeps its own size.
        assertEquals(128.0 / 1280, s.region.right, 1e-9)
        assertEquals(64.0 / 1280, alts[0].region.right, 1e-9)
        assertEquals(32.0 / 720, alts[0].region.bottom, 1e-9)
        assertTrue(s.pre.any { it is WaitCondition.KeyframeVisible })
    }

    @Test
    fun missingTemplatesReportedPerFileButStepStillWorks() {
        val sizes = mapOf("b.png" to (64 to 32))
        val r = import("""{"recognition":"TemplateMatch","template":["a.png","b.png","c.png"],"action":"Click"}""", sizes::get)
        val mode = r.modes.single()
        val s = step(r)
        assertEquals(0, r.unsupported)
        // The first usable template becomes the step's template.
        assertEquals("b.png", mode.templates[s.id])
        assertNull(mode.alternates[s.id])
        assertEquals(64.0 / 1280, s.region.right, 1e-9)
        val w = warns(r)
        assertTrue(w.toString(), w.any { it.contains("template image a.png missing") })
        assertTrue(w.toString(), w.any { it.contains("template image c.png missing") })
    }

    @Test
    fun allTemplatesMissingIsUnsupportedNamingEachFile() {
        val r = import("""{"recognition":"TemplateMatch","template":["a.png","b.png"],"action":"Click"}""")
        val s = step(r)
        assertEquals(Instruction.ASK_USER, s.instruction)
        assertEquals(1, r.unsupported)
        assertTrue(s.note!!.contains("a.png") && s.note!!.contains("b.png"))
        assertTrue(r.modes.single().alternates.isEmpty())
    }

    @Test
    fun templateListIsCapped() {
        val names = (1..12).map { "t$it.png" }
        val list = names.joinToString(",") { "\"$it\"" }
        val r = import("""{"recognition":"TemplateMatch","template":[$list, 7]}""") { 32 to 32 }
        val mode = r.modes.single()
        val s = step(r)
        assertEquals("t1.png", mode.templates[s.id])
        assertEquals(names.subList(1, MaaImporter.MAX_TEMPLATES_PER_STEP), mode.alternates.getValue(s.id).map { it.path })
        val w = warns(r)
        assertTrue(w.toString(), w.any { it.contains("12 templates; only the first ${MaaImporter.MAX_TEMPLATES_PER_STEP} are used") })
        assertTrue(w.toString(), w.any { it.contains("not paths") })
    }

    @Test
    fun singleTemplateUnchanged() {
        val r = import("""{"recognition":"TemplateMatch","template":"a.png","action":"Click"}""") { 64 to 64 }
        val mode = r.modes.single()
        assertEquals("a.png", mode.templates[step(r).id])
        assertTrue(mode.alternates.isEmpty())
        assertTrue(r.notes.isEmpty())
    }

    @Test
    fun differingPerTemplateThresholdsWarn() {
        val r = import("""{"recognition":"TemplateMatch","template":["a.png","b.png"],"threshold":[0.8,0.9]}""") { 32 to 32 }
        assertEquals(0.8, step(r).threshold, 1e-9)
        assertTrue(warns(r).any { it.contains("per-template thresholds") })
    }

    // --- best-score selection -------------------------------------------------------------------

    private fun res(score: Double, left: Double) = MatchResult(score, score, null, 0.5, 0.5, NRect(left, 0.0, left + 0.1, 0.1), false)

    @Test
    fun bestPicksHighestScoreAndKeepsFirstOnTie() {
        val a = res(0.5, 0.0)
        val b = res(0.8, 0.2)
        val c = res(0.8, 0.4)
        assertEquals(b, SimilarityEngine.best(listOf(a, b, c)))
        assertEquals(a, SimilarityEngine.best(listOf(a)))
        assertEquals(a, SimilarityEngine.best(listOf(a, res(0.5, 0.9))))
    }

    private fun screen(): Raster {
        val w = 120
        val h = 240
        val rnd = Random(1)
        val px = IntArray(w * h) { 0xFF000000.toInt() or (0x30 + rnd.nextInt(16)) * 0x010101 }
        for (y in 150 until 174) for (x in 30 until 90) {
            px[y * w + x] = if (((x - 30) / 6 + (y - 150) / 6) % 2 == 0) 0xFFE04080.toInt() else 0xFFFFFFFF.toInt()
        }
        return Raster(w, h, px)
    }

    @Test
    fun engineScoresBestAcrossAlternates() {
        val engine = SimilarityEngine()
        val f = screen()
        val region = NRect(30.0 / 120, 150.0 / 240, 90.0 / 120, 174.0 / 240)
        val crop = f.cropNorm(region)
        val real = Template(crop, Mask.full(crop.width, crop.height), region)
        // High-contrast noise: correlates with nothing on the screen.
        val rnd = Random(7)
        val wrongImg = Raster(crop.width, crop.height, IntArray(crop.width * crop.height) { if (rnd.nextBoolean()) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() })
        val wrong = Template(wrongImg, Mask.full(crop.width, crop.height), region)

        val onlyWrong = engine.match(wrong, f)
        val onlyReal = engine.match(real, f)
        assertTrue("${onlyWrong.summary()} vs ${onlyReal.summary()}", onlyWrong.score < onlyReal.score)

        // First template does not match, the alternate does: the step scores like the alternate.
        val multi = engine.match(wrong.copy(alternates = listOf(real)), f)
        assertEquals(onlyReal.score, multi.score, 1e-12)
        assertEquals(onlyReal.matchedRegion, multi.matchedRegion)
        assertEquals(Verdict.ACT, engine.decide(multi, RiskTier.NAVIGATION).verdict)
        // Order does not matter for the score.
        assertEquals(onlyReal.score, engine.match(real.copy(alternates = listOf(wrong)), f).score, 1e-12)
    }

    // --- storage JSON ---------------------------------------------------------------------------

    private val oldStepJson = """{"id":"n0","name":"A","instruction":"tap_center","polygon":[[0,0],[0.1,0],[0.1,0.1],[0,0.1]],
        "threshold":0.7,"risk":"navigation","pre":[],"post":[],"crop":"n0_crop.png","created_ms":5}"""

    @Test
    fun oldStepJsonLoadsUnchanged() {
        val s = Step.fromJson(Json.parseObject(oldStepJson))
        assertTrue(s.altTemplates.isEmpty())
        assertEquals("n0_crop.png", s.cropFile)
        assertFalse(s.toJson().containsKey("alt_templates"))
        assertEquals(s, Step.fromJson(Json.parseObject(Json.stringify(s.toJson()))))
    }

    @Test
    fun altTemplatesRoundTripThroughGraphHistory() {
        val base = Step.fromJson(Json.parseObject(oldStepJson))
        val alts = listOf(AltTemplate("n0_alt1.png", NRect(0.0, 0.0, 0.05, 0.04)), AltTemplate("n0_alt2.png", NRect(0.1, 0.2, 0.3, 0.4)))
        val s = base.copy(altTemplates = alts)
        val g = StoryboardGraph("g", "G", steps = listOf(s))
        val h = GraphHistory.create(g, 1)
        val back = GraphHistory.fromJson(Json.parseObject(Json.stringify(h.toJson())))
        assertEquals(alts, back.graph.steps.single().altTemplates)
        assertEquals(s, back.graph.steps.single())
    }

    @Test
    fun malformedAltTemplateEntriesAreSkipped() {
        val o = Json.parseObject(oldStepJson.trimEnd('}') +
            ""","alt_templates":[{"crop":"x.png","region":[0,0,0.1,0.1]},{"crop":""},{"region":[0,0,1,1]},"junk"]}""")
        assertEquals(listOf("x.png"), Step.fromJson(o).altTemplates.map { it.cropFile })
    }

    // --- plain Swipe offsets --------------------------------------------------------------------

    @Test
    fun swipeHonoursBeginAndEndOffset() {
        val r = import("""{"action":{"type":"Swipe","param":{"begin":[600,500,10,10],"begin_offset":[20,-10,0,0],
            "end":[600,100,10,10],"end_offset":[-40,30,0,0],"duration":250}}}""")
        val sw = step(r).plannedAction() as Action.Swipe
        assertEquals(625.0 / 1280, sw.x1, 1e-9)
        assertEquals(495.0 / 720, sw.y1, 1e-9)
        assertEquals(565.0 / 1280, sw.x2, 1e-9)
        assertEquals(135.0 / 720, sw.y2, 1e-9)
        assertEquals(250L, sw.durationMs)
        assertTrue(r.notes.isEmpty())
    }

    @Test
    fun swipeIgnoresTargetOffsetWithWarning() {
        val r = import("""{"action":"Swipe","begin":[600,500,10,10],"end":[600,100,10,10],"target_offset":[100,100,0,0]}""")
        val sw = step(r).plannedAction() as Action.Swipe
        assertEquals(605.0 / 1280, sw.x1, 1e-9)
        assertEquals(105.0 / 720, sw.y2, 1e-9)
        assertTrue(warns(r).any { it.contains("target_offset is not a Swipe field") })
    }

    @Test
    fun swipeOffsetOffScreenIsClampedAndReported() {
        val r = import("""{"action":"Swipe","begin":[1200,500,10,10],"begin_offset":[200,0,0,0],"end":[600,10,10,10],"end_offset":[0,-50,0,0]}""")
        val sw = step(r).plannedAction() as Action.Swipe
        assertEquals(1.0, sw.x1, 1e-9)
        assertEquals(0.0, sw.y2, 1e-9)
        val w = warns(r)
        assertTrue(w.toString(), w.any { it.contains("swipe begin begin_offset moves the point off-screen") })
        assertTrue(w.toString(), w.any { it.contains("swipe end end_offset moves the point off-screen") })
    }

    @Test
    fun swipeBeginOffsetMovesTheRecognitionBox() {
        val r = import("""{"roi":[100,100,100,100],"action":"Swipe","begin_offset":[50,0,0,0],"end":[600,100,10,10]}""")
        val sw = step(r).plannedAction() as Action.Swipe
        assertEquals(200.0 / 1280, sw.x1, 1e-9)
        assertEquals(150.0 / 720, sw.y1, 1e-9)
    }

    @Test
    fun clickStillUsesTargetOffset() {
        val r = import("""{"action":"Click","target":[100,100,20,20],"target_offset":[10,10,0,0]}""")
        val tap = step(r).plannedAction() as Action.Tap
        assertEquals(120.0 / 1280, tap.x, 1e-9)
        assertEquals(120.0 / 720, tap.y, 1e-9)
    }
}
