package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GraphTest {
    private fun step(id: String, instr: Instruction = Instruction.TAP_CENTER): Step {
        val poly = Polygon.rect(NRect(0.1, 0.2, 0.3, 0.4))
        val (pre, post) = Step.defaultConditions(id, instr, 0.65, "OK")
        return Step(id, "step $id", instr, poly, 0.65, RiskTier.NAVIGATION, "OK", pre, post)
    }

    private fun graph() = StoryboardGraph("sb1", "Demo", steps = listOf(step("a"), step("b"), step("c", Instruction.WAIT_APPEAR)))

    @Test
    fun plannedActions() {
        val g = graph()
        val tap = g.steps[0].plannedAction() as Action.Tap
        assertEquals(0.2, tap.x, 1e-9)
        assertEquals(0.3, tap.y, 1e-9)
        assertNull(g.steps[2].plannedAction())
        val taught = step("t", Instruction.SWIPE).copy(gesture = Action.Swipe(0.5, 0.8, 0.5, 0.2))
        assertTrue(taught.plannedAction() is Action.Swipe)
        assertEquals(listOf("a" to "b", "b" to "c"), g.edges)
    }

    @Test
    fun blindActRuleOnlyForScreenDependentActions() {
        // Exactly these instructions depend on the current screen's layout.
        assertEquals(setOf(Instruction.TAP_CENTER, Instruction.HOLD, Instruction.SWIPE, Instruction.INPUT_TEXT),
            Instruction.entries.filter { step("x", it).screenDependent }.toSet())
        val gestures = mapOf<Instruction, Action>(
            Instruction.HOLD to Action.Hold(0.2, 0.3), Instruction.SWIPE to Action.Swipe(0.5, 0.8, 0.5, 0.2),
            Instruction.INPUT_TEXT to Action.SetText("hi"), Instruction.START_APP to Action.LaunchApp("com.example.app"))
        fun weak(i: Instruction) = step("x", i).copy(gesture = gestures[i], pre = listOf(WaitCondition.FrameStable()))
        for (i in Instruction.entries) {
            val s = weak(i)
            val expected = s.plannedAction() != null && i in Step.SCREEN_DEPENDENT
            assertEquals("$i with only a weak precondition", expected, s.blindActBlocked())
        }
        // Screen-independent and ask-user steps are never refused for lacking evidence.
        for (i in listOf(Instruction.START_APP, Instruction.BACK, Instruction.HOME, Instruction.RECENTS,
            Instruction.NOTIFICATIONS, Instruction.ASK_USER)) {
            assertFalse("$i", weak(i).copy(pre = emptyList()).blindActBlocked())
        }
        // Screen-dependent steps pass with any strong precondition.
        for (strong in listOf(WaitCondition.TextVisible("OK"), WaitCondition.KeyframeVisible("x"),
            WaitCondition.ColorMatch(NRect(0.0, 0.0, 1.0, 1.0), listOf(ColorRange(listOf(0, 0, 0), listOf(9, 9, 9))), 0.01))) {
            for (i in Step.SCREEN_DEPENDENT) assertFalse("$i + $strong", weak(i).copy(pre = listOf(strong)).blindActBlocked())
        }
        assertTrue(weak(Instruction.TAP_CENTER).copy(pre = emptyList()).blindActBlocked())
    }

    @Test
    fun jsonRoundTrip() {
        val g = graph().withTiming("a", 420).copy(steps = graph().steps.map { it.copy(gesture = Action.Hold(0.1, 0.2, 900)) })
        val back = StoryboardGraph.fromJson(Json.parseObject(Json.stringify(g.toJson())))
        assertEquals(g, back)
        assertEquals(listOf(420L), back.timings["a"])
    }

    @Test
    fun patchOps() {
        val g = GraphPatcher.apply(
            graph(),
            listOf(
                PatchOp.SetThreshold("a", 0.8),
                PatchOp.Move("c", 0),
                PatchOp.Rename("b", "Open menu"),
                PatchOp.SetInstruction("b", Instruction.BACK),
                PatchOp.Delete("a")
            ),
            nowMs = 99
        )
        assertEquals(listOf("c", "b"), g.steps.map { it.id })
        assertEquals("Open menu", g.step("b")!!.name)
        assertEquals(Instruction.BACK, g.step("b")!!.instruction)
        assertEquals(Action.Back, g.step("b")!!.plannedAction())
        assertEquals(99, g.updatedAtMs)
    }

    @Test
    fun thresholdPatchUpdatesKeyframeCondition() {
        val g = GraphPatcher.apply(graph(), listOf(PatchOp.SetThreshold("a", 0.85)), 1)
        val cond = g.step("a")!!.pre.filterIsInstance<WaitCondition.KeyframeVisible>().single()
        assertEquals(0.85, cond.minScore, 1e-9)
    }

    @Test
    fun invalidPatchThrowsAndLeavesGraph() {
        val g = graph()
        try {
            GraphPatcher.apply(g, listOf(PatchOp.Rename("a", "x"), PatchOp.Delete("nope")), 1)
            fail("expected failure")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("nope"))
        }
        assertEquals("step a", g.step("a")!!.name)
    }

    @Test
    fun patchOpJsonParsingAndValidation() {
        val ops = Json.parseObject(
            """{"ops":[{"op":"set_threshold","step":"a","value":0.9},{"op":"set_region","step":"b","polygon":[[0,0],[1,0],[1,1]]},{"op":"set_risk","step":"a","value":"risky"}]}"""
        ).objList("ops").map { PatchOp.fromJson(it) }
        assertEquals(3, ops.size)
        assertEquals(RiskTier.RISKY, (ops[2] as PatchOp.SetRisk).value)
        try {
            PatchOp.fromJson(Json.parseObject("""{"op":"set_threshold","step":"a","value":0.1}"""))
            fail("threshold below floor accepted")
        } catch (e: IllegalArgumentException) { /* expected */ }
        for (op in ops) assertEquals(op, PatchOp.fromJson(Json.parseObject(Json.stringify(op.toJson()))))
    }

    @Test
    fun historyCommitAndUndo() {
        val h = GraphHistory.create(graph(), 0)
        assertEquals(1, h.current.version)
        h.applyPatch(listOf(PatchOp.Delete("a")), "remove a", 10)
        h.applyPatch(listOf(PatchOp.Delete("b")), "remove b", 20)
        assertEquals(listOf("c"), h.graph.steps.map { it.id })
        assertEquals(3, h.current.version)
        assertTrue(h.undo(30))
        assertEquals(listOf("b", "c"), h.graph.steps.map { it.id })
        assertTrue(h.undo(40))
        assertEquals(listOf("a", "b", "c"), h.graph.steps.map { it.id })
        assertFalse(h.undo(50))

        val back = GraphHistory.fromJson(Json.parseObject(Json.stringify(h.toJson())))
        assertEquals(h.current.version, back.current.version)
        assertEquals(h.graph, back.graph)
    }

    @Test
    fun explicitLinksAndDeleteDropsThem() {
        val g = graph().copy(links = listOf(GraphLink("a", "c"), GraphLink("a", "b", GraphLink.KIND_ERROR), GraphLink("b", "c")))
        assertEquals(listOf("c"), g.successors("a"))
        assertEquals(listOf("b"), g.successors("a", GraphLink.KIND_ERROR))
        assertEquals(listOf("a" to "c", "a" to "b", "b" to "c"), g.edges)
        assertEquals(listOf("b"), graph().successors("a"))
        assertTrue(graph().successors("a", GraphLink.KIND_ERROR).isEmpty())
        val after = GraphPatcher.apply(g, listOf(PatchOp.Delete("b")), 1)
        assertEquals(listOf(GraphLink("a", "c")), after.links)
        val back = StoryboardGraph.fromJson(Json.parseObject(Json.stringify(g.toJson())))
        assertEquals(g.links, back.links)
    }

    @Test
    fun newInstructionsPlanActions() {
        val home = step("h", Instruction.HOME)
        assertEquals(Action.Home, home.plannedAction())
        val launch = step("l", Instruction.START_APP).copy(gesture = Action.LaunchApp("com.example.app"))
        assertEquals(Action.LaunchApp("com.example.app"), launch.plannedAction())
        val input = step("i", Instruction.INPUT_TEXT).copy(gesture = Action.SetText("hi"))
        assertEquals(Action.SetText("hi"), input.plannedAction())
    }

    @Test
    fun polygonHelpers() {
        val tri = listOf(NPoint(0.0, 0.0), NPoint(1.0, 0.0), NPoint(0.0, 1.0))
        assertTrue(Polygon.contains(tri, 0.2, 0.2))
        assertFalse(Polygon.contains(tri, 0.8, 0.8))
        assertEquals(0.5, Polygon.area(tri), 1e-9)
        assertEquals(NRect(0.0, 0.0, 1.0, 1.0), Polygon.bounds(tri))
        assertEquals(64, Polygon.simplify((0 until 500).map { NPoint(it / 500.0, 0.0) }).size)
    }
}
