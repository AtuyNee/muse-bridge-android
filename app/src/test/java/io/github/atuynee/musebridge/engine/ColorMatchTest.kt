package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MaaFramework ColorMatch import and evaluation, on synthetic pipelines and frames only. */
class ColorMatchTest {
    private val red = 0xFFE01010.toInt()
    private val blue = 0xFF1010E0.toInt()
    private val grey = 0xFF808080.toInt()

    private fun importNode(json: String): MaaImportResult {
        val nodes = MaaImporter.parsePipelines(mapOf("p.json" to """{"N":$json}"""), mutableListOf())
        return MaaImporter.import(nodes, listOf(PackageEntry("N", "N")), 1280 to 720, { null }, 0)
    }

    private fun step(r: MaaImportResult) = r.modes.single().graph.steps.single()

    private fun cond(json: String) = step(importNode(json)).pre.single() as WaitCondition.ColorMatch

    /** 128×72 grey frame (1/10 of the 1280×720 reference) with [color] painted in a rectangle. */
    private fun frame(color: Int, x: Int, y: Int, w: Int, h: Int): Raster {
        val px = IntArray(128 * 72) { grey }
        for (yy in y until y + h) for (xx in x until x + w) px[yy * 128 + xx] = color
        return Raster(128, 72, px)
    }

    @Test
    fun singleRangeMatches() {
        val r = importNode("""{"recognition":"ColorMatch","lower":[200,0,0],"upper":[255,60,60],"count":100,"action":"Click"}""")
        assertEquals(0, r.unsupported)
        val s = step(r)
        assertEquals(Instruction.TAP_CENTER, s.instruction)
        val c = s.pre.single() as WaitCondition.ColorMatch
        assertEquals(NRect.FULL, c.roi)
        assertEquals(listOf(ColorRange(listOf(200, 0, 0), listOf(255, 60, 60))), c.ranges)
        assertEquals(100.0 / (1280 * 720), c.minFraction, 1e-12)
        assertEquals(true, c.evaluate(frame(red, 10, 10, 5, 5)))
        assertEquals(false, c.evaluate(Raster.solid(128, 72, grey)))
        // ...and through the tracker the runner uses
        val t = ConditionTracker(s.pre, 0, 1)
        assertEquals(WaitStatus.SATISFIED, t.update(Observation(0, frame = frame(red, 0, 0, 2, 2))))
        // without a roi the tap goes to the (whole-screen) box centre, and the report says so
        assertTrue(r.notes.any { it.level == ReportLevel.WARN && it.message.contains("roi centre") })
    }

    @Test
    fun noMatchBelowCount() {
        // 400 px of 1280×720 → 400 × (128×72)/(1280×720) = 4 px on the 128×72 frame
        val c = cond("""{"recognition":"ColorMatch","lower":[200,0,0],"upper":[255,60,60],"count":400}""")
        assertEquals(4, c.required(128, 72))
        assertEquals(false, c.evaluate(frame(red, 20, 20, 3, 1)))
        assertEquals(true, c.evaluate(frame(red, 20, 20, 4, 1)))
        // count defaults to 1 → never less than one pixel, even on tiny frames
        val one = cond("""{"recognition":"ColorMatch","lower":[200,0,0],"upper":[255,60,60]}""")
        assertEquals(1, one.required(8, 8))
    }

    @Test
    fun roiRestrictsSearchAndTap() {
        val s = step(importNode("""{"recognition":"ColorMatch","roi":[0,0,640,360],"lower":[200,0,0],"upper":[255,60,60],"action":"Click"}"""))
        val c = s.pre.single() as WaitCondition.ColorMatch
        assertEquals(NRect(0.0, 0.0, 0.5, 0.5), c.roi)
        assertEquals(false, c.evaluate(frame(red, 100, 50, 10, 10)))   // bottom-right: outside roi
        assertEquals(true, c.evaluate(frame(red, 10, 10, 10, 10)))     // top-left: inside roi
        // pixel exactly on the roi's right edge (x = 64) is outside, x = 63 is inside
        assertEquals(false, c.evaluate(frame(red, 64, 0, 1, 36)))
        assertEquals(true, c.evaluate(frame(red, 63, 0, 1, 1)))
        val tap = s.plannedAction() as Action.Tap
        assertEquals(0.25, tap.x, 1e-9)
        assertEquals(0.25, tap.y, 1e-9)
    }

    @Test
    fun nestedRangesAnyRangeCountsAndV2Params() {
        val c = cond("""{"recognition":{"type":"ColorMatch","param":{"method":4,
            "lower":[[200,0,0],[0,0,200]],"upper":[[255,60,60],[60,60,255]],"count":200}}}""")
        assertEquals(2, c.ranges.size)
        // 1 red + 1 blue pixel: 2 ≥ required 2 only because a pixel in either range counts
        val px = IntArray(128 * 72) { grey }
        px[0] = red
        px[1] = blue
        assertEquals(2, c.required(128, 72))
        assertEquals(true, c.evaluate(Raster(128, 72, px)))
        px[1] = grey
        assertEquals(false, c.evaluate(Raster(128, 72, px)))
    }

    @Test
    fun inverseAndMissingFrame() {
        val c = cond("""{"recognition":"ColorMatch","inverse":true,"lower":[200,0,0],"upper":[255,60,60]}""")
        assertTrue(c.inverse)
        assertEquals(true, c.evaluate(Raster.solid(128, 72, grey)))
        assertEquals(false, c.evaluate(frame(red, 0, 0, 1, 1)))
        // no screenshot (Android 8–10): unobservable, never treated as met
        assertNull(c.evaluate(null))
        val t = ConditionTracker(listOf(c), 0, 1000)
        assertEquals(WaitStatus.WAITING, t.update(Observation(100)))
        assertEquals(WaitStatus.UNSUPPORTED, t.update(Observation(1200)))
        assertEquals(listOf<WaitCondition>(c), WaitCondition.withoutFrames(listOf(c)))
        assertTrue(WaitCondition.needsFrame(listOf(c)))
    }

    @Test
    fun malformedDefinitionsAreReportedUnsupported() {
        val bad = mapOf(
            """{"recognition":"ColorMatch","upper":[255,60,60],"action":"Click"}""" to "lower",
            """{"recognition":"ColorMatch","lower":[200,0],"upper":[255,60,60]}""" to "lower",
            """{"recognition":"ColorMatch","lower":[200,0,0],"upper":"red"}""" to "upper",
            """{"recognition":"ColorMatch","lower":[[200,0,0],[0,0,200]],"upper":[255,60,60]}""" to "2 lower but 1 upper",
            """{"recognition":"ColorMatch","lower":[200,0,0],"upper":[300,60,60]}""" to "0..255",
            """{"recognition":"ColorMatch","lower":[255,0,0],"upper":[200,60,60]}""" to "lower must not exceed upper",
            """{"recognition":"ColorMatch","lower":[200,0,0],"upper":[255,60,60],"count":"many"}""" to "count must be a number",
            """{"recognition":"ColorMatch","lower":[200,0,0],"upper":[255,60,60],"count":0}""" to "at least 1",
            """{"recognition":"ColorMatch","method":66,"lower":[0,0,0],"upper":[255,255,255]}""" to "method 66"
        )
        for ((json, reason) in bad) {
            val r = importNode(json)
            val s = step(r)
            assertEquals(json, 1, r.unsupported)
            assertEquals(json, Instruction.ASK_USER, s.instruction)
            assertTrue(json, s.pre.isEmpty())
            assertNull(json, s.plannedAction())
            assertTrue("$json → ${s.note}", s.note!!.startsWith("UNSUPPORTED: ColorMatch") && s.note!!.contains(reason))
            assertTrue(json, r.modes.single().graph.report.any { it.startsWith("UNSUPPORTED [N]") && it.contains(reason) })
        }
    }

    @Test
    fun partialDefinitionsWarn() {
        val r = importNode("""{"recognition":"ColorMatch","roi":[0,0,10,10],"lower":[200,0,0],"upper":[255,60,60],"count":500,"connected":true}""")
        assertEquals(0, r.unsupported)
        val warns = r.notes.filter { it.level == ReportLevel.WARN }.map { it.message }
        assertTrue(warns.toString(), warns.any { it.contains("connected") })
        assertTrue(warns.toString(), warns.any { it.contains("larger than the roi") })
    }

    @Test
    fun conditionRoundTripsAndSurvivesInstructionChange() {
        val c = cond("""{"recognition":"ColorMatch","roi":[640,0,640,360],"lower":[[200,0,0],[0,0,200]],"upper":[[255,60,60],[60,60,255]],"count":3}""")
        val back = WaitCondition.fromJson(Json.parseObject(Json.stringify(c.toJson())))
        assertEquals(c, back)

        val g = StoryboardGraph("g", "g", steps = listOf(Step("s", "s", Instruction.WAIT_APPEAR, Polygon.rect(c.roi), pre = listOf(c))))
        val tapped = GraphPatcher.apply(g, listOf(PatchOp.SetInstruction("s", Instruction.TAP_CENTER)), 1).steps.single()
        assertTrue("colour recognition must stay a precondition", tapped.pre.contains(c))
        val guard = GraphPatcher.apply(g, listOf(PatchOp.SetInstruction("s", Instruction.NEVER_TAP)), 1).steps.single()
        assertFalse(guard.pre.contains(c))
    }
}
