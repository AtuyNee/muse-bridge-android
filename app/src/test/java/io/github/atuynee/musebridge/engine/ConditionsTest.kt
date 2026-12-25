package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConditionsTest {
    @Test
    fun textAndLoadingConditions() {
        val t = ConditionTracker(listOf(WaitCondition.TextVisible("Done"), WaitCondition.LoadingGone), 0, 5000)
        assertEquals(WaitStatus.WAITING, t.update(Observation(100, texts = listOf("Loading…"))))
        assertEquals(WaitStatus.WAITING, t.update(Observation(200, texts = listOf("Done"), classNames = listOf("android.widget.ProgressBar"))))
        assertEquals(WaitStatus.SATISFIED, t.update(Observation(300, texts = listOf("Done"))))
    }

    @Test
    fun timesOutInsteadOfActing() {
        val t = ConditionTracker(listOf(WaitCondition.TextVisible("Never")), 0, 1000)
        assertEquals(WaitStatus.WAITING, t.update(Observation(500)))
        assertEquals(WaitStatus.TIMED_OUT, t.update(Observation(1000)))
    }

    @Test
    fun frameStableNeedsContinuousStability() {
        val t = ConditionTracker(listOf(WaitCondition.FrameStable(stableMs = 500, maxDiff = 0.02)), 0, 10_000)
        assertEquals(WaitStatus.WAITING, t.update(Observation(0, frameDiff = 0.01)))
        assertEquals(WaitStatus.WAITING, t.update(Observation(300, frameDiff = 0.2)))   // changed: resets
        assertEquals(WaitStatus.WAITING, t.update(Observation(400, frameDiff = 0.0)))
        assertEquals(WaitStatus.WAITING, t.update(Observation(800, frameDiff = 0.0)))
        assertEquals(WaitStatus.SATISFIED, t.update(Observation(900, frameDiff = 0.0)))
    }

    @Test
    fun frameStableWithoutScreenshotsIsUnsupportedAfterTimeout() {
        val t = ConditionTracker(listOf(WaitCondition.FrameStable()), 0, 1000)
        assertEquals(WaitStatus.WAITING, t.update(Observation(100)))
        assertEquals(WaitStatus.UNSUPPORTED, t.update(Observation(1200)))
    }

    @Test
    fun keyframeConditions() {
        val t = ConditionTracker(listOf(WaitCondition.KeyframeVisible("s1", 0.7), WaitCondition.KeyframeGone("s2")), 0, 5000)
        assertEquals(WaitStatus.WAITING, t.update(Observation(1, keyframeScores = mapOf("s1" to 0.69, "s2" to 0.1))))
        assertEquals(WaitStatus.WAITING, t.update(Observation(2, keyframeScores = mapOf("s1" to 0.9, "s2" to 0.5))))
        assertEquals(WaitStatus.SATISFIED, t.update(Observation(3, keyframeScores = mapOf("s1" to 0.9, "s2" to 0.2))))
    }

    @Test
    fun waitBoundsLearnFromObservedDurations() {
        val b = WaitBounds(defaultMs = 5000, minMs = 800, maxMs = 30_000, margin = 1.5)
        assertEquals(5000, b.boundFor("open_menu"))
        listOf(400L, 500L, 600L, 450L, 2000L).forEach { b.record("open_menu", it) }
        // p90 of [400,450,500,600,2000] with index floor((5-1)*0.9)=3 → 600; 600*1.5+300 = 1200
        assertEquals(1200, b.boundFor("open_menu"))
        repeat(25) { b.record("slow", 100_000) }
        assertEquals(30_000, b.boundFor("slow"))
        assertEquals(20, b.samples("slow").size)
        repeat(3) { b.record("fast", 10) }
        assertEquals(800, b.boundFor("fast"))
    }

    @Test
    fun watchdogEscalatesOnUnknownState() {
        val w = Watchdog(maxUnknownObservations = 3, maxUnknownMs = 10_000)
        assertEquals(WatchdogStatus.Ok, w.observe(Observation(0, knownState = false)))
        assertEquals(WatchdogStatus.Ok, w.observe(Observation(10, knownState = false)))
        assertTrue(w.observe(Observation(20, knownState = false)) is WatchdogStatus.Escalate)
        w.reset()
        assertEquals(WatchdogStatus.Ok, w.observe(Observation(30, knownState = true)))
        val timed = Watchdog(maxUnknownObservations = 100, maxUnknownMs = 1000)
        timed.observe(Observation(0, knownState = false))
        assertTrue(timed.observe(Observation(1500, knownState = false)) is WatchdogStatus.Escalate)
    }

    @Test
    fun actionPlanExpiry() {
        val p = ActionPlan("p", listOf(Action.Back), ttlMs = 1000, receivedAtMs = 5000)
        assertFalse(p.isExpired(5900))
        assertTrue(p.isExpired(6001))
    }

    @Test
    fun stepRunnerNeverActsBeforePreconditions() {
        val bounds = WaitBounds(defaultMs = 2000)
        val r = StepRunner(
            pre = listOf(WaitCondition.TextVisible("OK")),
            action = Action.Tap(0.5, 0.5),
            post = listOf(WaitCondition.TextGone("OK")),
            bounds = bounds, transitionKey = "s1", startMs = 0, actionTtlMs = 500
        )
        // Lag: the screen is slow to show "OK" — runner keeps waiting, never acts early.
        assertTrue(r.onObservation(Observation(100, texts = listOf("Loading"))) is RunnerDecision.Wait)
        assertTrue(r.onObservation(Observation(1500, texts = listOf("Loading"))) is RunnerDecision.Wait)
        val act = r.onObservation(Observation(1800, texts = listOf("OK")))
        assertTrue(act is RunnerDecision.Act)
        assertEquals(2300, (act as RunnerDecision.Act).deadlineMs)
        assertTrue(r.onActionDispatched(1900))
        assertTrue(r.onObservation(Observation(2000, texts = listOf("OK"))) is RunnerDecision.Wait)
        assertEquals(RunnerDecision.Done, r.onObservation(Observation(2600, texts = listOf("Next"))))
        assertEquals(listOf(700L), bounds.samples("s1"))
    }

    @Test
    fun stepRunnerEscalatesOnTimeoutAndRefusesExpiredDispatch() {
        val r = StepRunner(listOf(WaitCondition.TextVisible("OK")), Action.Back, emptyList(), WaitBounds(defaultMs = 1000), "k", 0)
        assertTrue(r.onObservation(Observation(1000)) is RunnerDecision.Escalate)

        val r2 = StepRunner(emptyList(), Action.Back, emptyList(), WaitBounds(), "k", 0, actionTtlMs = 100)
        assertTrue(r2.onObservation(Observation(10)) is RunnerDecision.Act)
        assertFalse(r2.onActionDispatched(500)) // too late: refused
        // Next observation re-checks preconditions instead of acting with stale data.
        assertTrue(r2.onObservation(Observation(600)) is RunnerDecision.Wait)
        assertTrue(r2.onObservation(Observation(700)) is RunnerDecision.Act)
    }

    @Test
    fun stepRunnerWatchdog() {
        val r = StepRunner(listOf(WaitCondition.TextVisible("OK")), Action.Back, emptyList(), WaitBounds(), "k", 0,
            watchdog = Watchdog(maxUnknownObservations = 2))
        r.onObservation(Observation(1, knownState = false))
        assertTrue(r.onObservation(Observation(2, knownState = false)) is RunnerDecision.Escalate)
        assertEquals(StepRunner.Phase.ESCALATED, r.phase)
    }

    @Test
    fun conditionJsonRoundTrip() {
        val all = listOf(
            WaitCondition.KeyframeVisible("a", 0.8), WaitCondition.KeyframeGone("b"),
            WaitCondition.TextVisible("x"), WaitCondition.TextGone("y"),
            WaitCondition.LoadingGone, WaitCondition.FrameStable(700, 0.03)
        )
        for (c in all) {
            val back = WaitCondition.fromJson(Json.parseObject(Json.stringify(c.toJson())))
            assertEquals(c, back)
        }
    }
}
