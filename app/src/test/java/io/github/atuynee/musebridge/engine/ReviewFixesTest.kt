package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Regression tests for bugs found in the review pass (one test per fix). */
class ReviewFixesTest {
    private fun step(id: String, instr: Instruction = Instruction.TAP_CENTER, text: String? = "OK", crop: String? = "${id}_crop.png"): Step {
        val (pre, post) = Step.defaultConditions(id, instr, 0.65, text)
        return Step(id, "step $id", instr, Polygon.rect(NRect(0.1, 0.2, 0.3, 0.4)), 0.65, RiskTier.NAVIGATION, text, pre, post, cropFile = crop)
    }

    // --- backup restore settings -------------------------------------------------------------

    private val local = mapOf("host" to "192.0.2.10", "port" to 8765, "device_label" to "phone", "paused" to true,
        "allow_all" to false, "allowlist" to listOf("com.example.app"), "adb_address" to "", "adb_status" to 0, "adb_notes" to "")
    private val backup = mapOf("host" to "192.0.2.20", "port" to 9000, "device_label" to "tablet", "paused" to false,
        "allow_all" to true, "allowlist" to listOf("com.example.other", "not a package", "com.example.app"),
        "adb_address" to "192.0.2.30:5555", "adb_status" to 9, "adb_notes" to "n", "token" to "change-me")

    @Test
    fun replaceNeverUnpausesAndDropsInvalidAppIds() {
        val r = RestorePolicy.settings(local, backup, replace = true)
        assertEquals(true, r["paused"])
        assertEquals(listOf("com.example.app", "com.example.other"), r["allowlist"])
        assertEquals("192.0.2.20", r["host"])
        assertEquals(3, r["adb_status"]) // clamped
        assertFalse(r.containsKey("token"))
        // a paused backup pauses an unpaused phone
        assertEquals(true, RestorePolicy.settings(local + ("paused" to false), backup + ("paused" to true), true)["paused"])
    }

    @Test
    fun mergeKeepsLocalAndUnionsAllowlist() {
        val r = RestorePolicy.settings(local + ("host" to ""), backup, replace = false)
        assertEquals(true, r["paused"])
        assertEquals(false, r["allow_all"])
        assertEquals(8765, r["port"])
        assertEquals("192.0.2.20", r["host"]) // blank local host filled
        assertEquals(listOf("com.example.app", "com.example.other"), r["allowlist"])
    }

    @Test
    fun restoreWarnsAboutAllowAll() {
        val w = RestorePolicy.warnings(local, backup)
        assertTrue(w.any { it.contains("allow all apps") })
        assertTrue(w.any { it.contains("1 invalid allowlist entry") })
        assertTrue(w.any { it.contains("stays paused") })
    }

    // --- plan gate ---------------------------------------------------------------------------

    @Test
    fun finishedPlanReportsOkEvenAfterTtl() {
        val p = ActionPlan("p", listOf(Action.Back), ttlMs = 1000, receivedAtMs = 0)
        assertNull(p.gate(0, cancelled = false, paused = false, nowMs = 500))
        assertEquals("ok", p.gate(1, cancelled = false, paused = false, nowMs = 5000)?.first)
        assertEquals("expired", p.gate(0, cancelled = false, paused = false, nowMs = 5000)?.first)
        assertEquals("paused", p.gate(0, cancelled = false, paused = true, nowMs = 0)?.first)
        assertEquals("cancelled", p.gate(1, cancelled = true, paused = false, nowMs = 0)?.first)
    }

    // --- conditions without screenshots ------------------------------------------------------

    @Test
    fun frameStableFallsBackToLoadingGone() {
        val l = listOf(WaitCondition.FrameStable(), WaitCondition.TextVisible("Done"), WaitCondition.LoadingGone)
        assertEquals(listOf(WaitCondition.LoadingGone, WaitCondition.TextVisible("Done")), WaitCondition.withoutFrames(l))
        val t = ConditionTracker(WaitCondition.withoutFrames(listOf(WaitCondition.FrameStable())), 0, 1000)
        assertEquals(WaitStatus.SATISFIED, t.update(Observation(10, frameDiff = null)))
    }

    // --- graph edits -------------------------------------------------------------------------

    @Test
    fun undoMovesUpdatedAtForward() {
        val h = GraphHistory.create(StoryboardGraph("sb", "x", steps = listOf(step("a")), updatedAtMs = 1), 1)
        h.commit(h.graph.copy(name = "y"), "rename", 100)
        assertTrue(h.undo(200))
        assertEquals("x", h.graph.name)
        assertEquals(200L, h.graph.updatedAtMs)
    }

    @Test
    fun setTextUpdatesTextConditions() {
        val g = StoryboardGraph("sb", "x", steps = listOf(step("a")))
        val g2 = GraphPatcher.apply(g, listOf(PatchOp.SetText("a", "Done")), 5)
        val s = g2.steps[0]
        assertEquals("Done", s.text)
        assertTrue(s.pre.contains(WaitCondition.TextVisible("Done")))
        assertFalse(s.pre.contains(WaitCondition.TextVisible("OK")))
        val g3 = GraphPatcher.apply(g2, listOf(PatchOp.SetText("a", null)), 6)
        assertTrue(g3.steps[0].pre.none { it is WaitCondition.TextVisible })
        assertNull(g3.steps[0].text)
    }

    @Test
    fun setInstructionWithoutKeyframeImageKeepsStepRecognizable() {
        val g = StoryboardGraph("sb", "x", steps = listOf(step("a", Instruction.WAIT_APPEAR, text = "Menu", crop = null)))
        val s = GraphPatcher.apply(g, listOf(PatchOp.SetInstruction("a", Instruction.TAP_CENTER)), 5).steps[0]
        assertTrue(s.pre.none { it is WaitCondition.KeyframeVisible || it is WaitCondition.KeyframeGone })
        assertTrue(s.pre.contains(WaitCondition.TextVisible("Menu")))
        // with an image the keyframe condition stays
        val withImg = StoryboardGraph("sb", "x", steps = listOf(step("b", Instruction.WAIT_APPEAR)))
        assertTrue(GraphPatcher.apply(withImg, listOf(PatchOp.SetInstruction("b", Instruction.TAP_CENTER)), 5)
            .steps[0].pre.any { it is WaitCondition.KeyframeVisible })
    }

    // --- share sanitizing --------------------------------------------------------------------

    @Test
    fun stripTextsAlsoCleansStepNames() {
        val taught = step("a", text = "Inbox (3)").copy(name = "Taught tap center #1 \"Inbox (3)\"", frameFile = "f.jpg",
            lastScore = 0.9, gesture = Action.SetText("hello"))
        val plain = step("b", text = null).copy(name = "Open menu")
        val g = StoryboardGraph("sb", "x", steps = listOf(taught, plain), packageId = "pkg1",
            report = listOf("INFO: installed from local file (checksum verified)", "WARN [n1]: something"))
        val s = ShareSanitizer.sanitize(g, stripTexts = true)
        assertEquals("Step 1 (tap center)", s.steps[0].name)
        assertEquals("Open menu", s.steps[1].name)
        assertNull(s.steps[0].text)
        assertNull(s.steps[0].frameFile)
        assertNull(s.steps[0].lastScore)
        assertNull(s.steps[0].gesture)
        assertTrue(s.steps[0].pre.none { it is WaitCondition.TextVisible })
        assertNull(s.packageId)
        assertEquals(listOf("WARN [n1]: something"), s.report)
        assertTrue(Json.stringify(s.toJson()).let { !it.contains("Inbox") && !it.contains("hello") })
        // without stripping, texts and names stay (the export preview lists them)
        val keep = ShareSanitizer.sanitize(g, stripTexts = false)
        assertEquals("Inbox (3)", keep.steps[0].text)
        assertNull(keep.steps[0].frameFile)
    }

    // --- package / crypto hardening ----------------------------------------------------------

    @Test
    fun secretBoxRejectsAbsurdIterationCount() {
        val box = SecretBox.encrypt("correct horse", "change-me", iterations = 1000)
        val t0 = System.currentTimeMillis()
        try {
            SecretBox.decrypt("correct horse", box + ("iterations" to 2_000_000_000))
            fail("expected rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("cost"))
        }
        assertTrue("must fail fast", System.currentTimeMillis() - t0 < 2000)
        assertEquals("change-me", SecretBox.decrypt("correct horse", box))
    }

    @Test
    fun urlHostHidesCredentials() {
        assertEquals("example.org", PackageUrls.host("https://user:secret@example.org/pkg.zip"))
        assertEquals("example.org:8443", PackageUrls.host("https://example.org:8443/a?b#c"))
    }

    @Test
    fun blankExpectedShaMeansNone() {
        val m = Protocol.decode("""{"type":"install_package","id":"i1","url":"https://example.org/a.zip","sha256":"  "}""") as Msg.InstallPackage
        assertNull(m.sha256)
        val m2 = Protocol.decode("""{"type":"install_package","id":"i1","data_b64":"UEs=","sha256":" ABCD "}""") as Msg.InstallPackage
        assertEquals("abcd", m2.sha256)
    }
}
