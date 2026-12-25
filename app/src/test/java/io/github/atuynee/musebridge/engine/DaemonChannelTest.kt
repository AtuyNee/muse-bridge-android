package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Daemon screenshot command and keyframe conditions in daemon waits (synthetic values only). */
class DaemonChannelTest {
    @Test
    fun screenshotMessagesRoundTrip() {
        val msgs: List<Msg> = listOf(
            Msg.Screenshot("x1", 480),
            Msg.ScreenshotResult("x1", "ok", "", "com.example.app", "jpeg", 480, 1066, "/9j/AA=="),
            Msg.ScreenshotResult("x2", "refused", "disabled: off", "com.example.app"),
            Msg.Status(false, true, true, 2, true, daemonScreenshots = true)
        )
        for (m in msgs) {
            val line = Protocol.encode(m)
            assertFalse(line.contains('\n'))
            assertEquals(m, Protocol.decode(line))
        }
    }

    @Test
    fun screenshotRequestIsClampedAndNeedsId() {
        assertEquals(DaemonScreenshot.MAX_WIDTH, (Protocol.decode("""{"type":"screenshot","id":"a","max_width":5000}""") as Msg.Screenshot).maxWidth)
        assertEquals(DaemonScreenshot.MIN_WIDTH, (Protocol.decode("""{"type":"screenshot","id":"a","max_width":1}""") as Msg.Screenshot).maxWidth)
        assertEquals(DaemonScreenshot.DEFAULT_WIDTH, (Protocol.decode("""{"type":"screenshot","id":"a"}""") as Msg.Screenshot).maxWidth)
        try {
            Protocol.decode("""{"type":"screenshot"}""")
            fail("screenshot without id must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("id"))
        }
        // Older daemons/phones without the new status field still decode (defaults to off).
        val st = Protocol.decode("""{"type":"status","paused":false,"accessibility":true,"overlay":false,"allowlist":1,"screenshots":true}""") as Msg.Status
        assertFalse(st.daemonScreenshots)
    }

    private val ok = DaemonScreenshot.Gates(
        userAllowed = true, killSwitch = false, paused = false, accessibility = true,
        supported = true, foregroundAllowed = true, passwordOnScreen = false
    )

    @Test
    fun everyScreenshotGateRefuses() {
        assertNull(DaemonScreenshot.refusal(ok))
        val cases = listOf(
            ok.copy(userAllowed = false) to "disabled",
            ok.copy(killSwitch = true) to "kill_switch",
            ok.copy(paused = true) to "paused",
            ok.copy(accessibility = false) to "accessibility_off",
            ok.copy(supported = false) to "unsupported",
            ok.copy(foregroundAllowed = false) to "blocked",
            ok.copy(passwordOnScreen = true) to "password_field"
        )
        for ((g, code) in cases) assertEquals(code, DaemonScreenshot.refusal(g)?.first)
        // The user toggle is checked first: with it off nothing else is even reported.
        val allBad = DaemonScreenshot.Gates(false, true, true, false, false, false, true)
        assertEquals("disabled", DaemonScreenshot.refusal(allBad)?.first)
    }

    @Test
    fun screenshotIsDownscaledNeverUpscaled() {
        assertEquals(540 to 1200, DaemonScreenshot.scaledSize(1080, 2400, 540))
        assertEquals(720 to 1600, DaemonScreenshot.scaledSize(1080, 2400, 9999))
        assertEquals(400 to 800, DaemonScreenshot.scaledSize(400, 800, 540))
        assertEquals(160 to 355, DaemonScreenshot.scaledSize(1080, 2400, 10))
    }

    @Test
    fun rateLimiterAllowsOnePerSecond() {
        val r = RateLimiter(1000)
        assertTrue(r.tryAcquire(10_000))
        assertFalse(r.tryAcquire(10_400))
        assertEquals(400L, r.waitMs(10_600))
        assertFalse(r.tryAcquire(10_999))   // refused calls do not extend the window
        assertTrue(r.tryAcquire(11_000))
        assertEquals(0L, r.waitMs(13_000))
    }

    @Test
    fun legacyKeyframeConditionsStayUnchanged() {
        val c = WaitCondition.fromJson(Json.parseObject("""{"cond":"keyframe_visible","step":"s1","min_score":0.7}"""))
        assertEquals(WaitCondition.KeyframeVisible("s1", 0.7), c)
        assertFalse(c.toJson().containsKey("graph"))
        val g = WaitCondition.fromJson(Json.parseObject("""{"cond":"keyframe_gone","step":"s2","graph":""}"""))
        assertEquals(WaitCondition.KeyframeGone("s2"), g)
        // Inside storyboard runs there is no graph and KeyframeRef is not consulted.
        try {
            KeyframeRef.of(c)
            fail("daemon keyframe waits need a graph")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("graph"))
        }
        assertNull(KeyframeRef.of(WaitCondition.TextVisible("Done")))
    }

    @Test
    fun graphKeyframeConditionRoundTripsInsideADaemonPlan() {
        val line = """{"type":"action","plan":{"id":"p1","ttl_ms":20000,"actions":[{"do":"wait","timeout_ms":8000,
            "until":{"cond":"keyframe_visible","graph":"sbdemo","step":"s1","min_score":0.8}}]}}""".replace("\n", "")
        val plan = (Protocol.decode(line, nowMs = 0) as Msg.ActionCmd).plan
        val w = plan.actions[0] as Action.WaitFor
        assertEquals(WaitCondition.KeyframeVisible("s1", 0.8, "sbdemo"), w.condition)
        assertEquals(8000L, w.timeoutMs)
        assertEquals("sbdemo" to "s1", KeyframeRef.of(w.condition))
        assertEquals("sbdemo", w.condition.toJson()["graph"])
        assertEquals(Msg.ActionCmd(plan), Protocol.decode(Protocol.encode(Msg.ActionCmd(plan)), nowMs = 0))
        assertTrue(w.condition.describe().contains("sbdemo/s1"))
    }

    @Test
    fun unknownGraphOrStepIsAnError() {
        val step = Step("s1", "Start", Instruction.WAIT_APPEAR, listOf(NPoint(0.1, 0.1), NPoint(0.3, 0.1), NPoint(0.2, 0.3)))
        val graph = StoryboardGraph("sbdemo", "Demo", steps = listOf(step))
        assertEquals(step, KeyframeRef.resolve(graph, "sbdemo", "s1"))
        for ((g, s, want) in listOf(Triple(null, "s1", "unknown storyboard"), Triple(graph, "nope", "unknown step"))) {
            try {
                KeyframeRef.resolve(g, "sbdemo", s)
                fail("expected an error for $s")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message, e.message!!.contains(want))
            }
        }
    }

    @Test
    fun graphKeyframeScoresHonourBoundsAndTimeouts() {
        val visible = ConditionTracker(listOf(WaitCondition.KeyframeVisible("s1", 0.8, "sbdemo")), 0, 3000)
        assertEquals(WaitStatus.WAITING, visible.update(Observation(100, keyframeScores = mapOf("s1" to 0.79))))
        assertEquals(WaitStatus.WAITING, visible.update(Observation(200)))   // no frame: not met
        assertEquals(WaitStatus.SATISFIED, visible.update(Observation(300, keyframeScores = mapOf("s1" to 0.8))))

        val gone = ConditionTracker(listOf(WaitCondition.KeyframeGone("s1", 0.5, "sbdemo")), 0, 1000)
        assertEquals(WaitStatus.WAITING, gone.update(Observation(100, keyframeScores = mapOf("s1" to 0.5))))
        assertEquals(WaitStatus.SATISFIED, gone.update(Observation(200, keyframeScores = mapOf("s1" to 0.49))))

        // Without any score (no screenshot / app not allowlisted) "gone" never passes.
        val blind = ConditionTracker(listOf(WaitCondition.KeyframeGone("s1", 0.5, "sbdemo")), 0, 1000)
        assertEquals(WaitStatus.WAITING, blind.update(Observation(500)))
        assertEquals(WaitStatus.UNSUPPORTED, blind.update(Observation(1000)))

        val slow = ConditionTracker(listOf(WaitCondition.KeyframeVisible("s1", 0.8, "sbdemo")), 0, 1000)
        assertEquals(WaitStatus.TIMED_OUT, slow.update(Observation(1000, keyframeScores = mapOf("s1" to 0.6))))
    }
}
