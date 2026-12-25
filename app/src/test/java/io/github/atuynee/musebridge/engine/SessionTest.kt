package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    private val ok = SessionEnv(a11y = true, paused = false, killSwitch = false, foregroundAllowed = true)
    private fun started() = SessionLogic.start("com.game", "sb1", "Game", 0, "", 1L)

    @Test fun startAndStop() {
        val s = started()
        assertTrue(s.active)
        assertEquals(SessionPhase.IDLE, s.phase)
        val st = SessionLogic.stop(s)
        assertFalse(st.active)
        assertEquals("session_stop", st.lastAction)
    }

    @Test fun sequentialCapturesAppendAndCount() {
        var s = started()
        s = SessionLogic.captured(s, "a", 1)
        s = SessionLogic.captured(s, "b", 2)
        s = SessionLogic.captured(s, "c", 3)
        assertEquals(3, s.keyframeCount)
        assertEquals(3, s.unmarked)
        assertEquals("c", s.lastStepId)
        assertTrue(s.active)
    }

    @Test fun captureCountNeverGoesBackwards() {
        val s = SessionLogic.captured(started().copy(keyframeCount = 5), "x", 2)
        assertEquals(6, s.keyframeCount)
    }

    @Test fun markReducesUnmarkedAndKeepsSession() {
        var s = SessionLogic.captured(started(), "a", 1)
        s = SessionLogic.phase(s, SessionPhase.MARKING)
        s = SessionLogic.marked(s, "a", 1)
        assertEquals(0, s.unmarked)
        assertEquals(SessionPhase.IDLE, s.phase)
        assertTrue(s.active)
    }

    @Test fun pauseResume() {
        val p = SessionLogic.paused(started(), true)
        assertEquals(SessionPhase.PAUSED, p.phase)
        assertEquals(SessionPhase.IDLE, SessionLogic.paused(p, false).phase)
    }

    @Test fun persistenceRoundTripDropsTransientPhase() {
        val s = SessionLogic.phase(SessionLogic.captured(started(), "a", 1), SessionPhase.RUNNING)
        val back = SessionLogic.fromMap(Json.parseObject(Json.stringify(SessionLogic.toMap(s))))
        assertEquals(s.copy(phase = SessionPhase.IDLE), back)
        val paused = SessionLogic.paused(s, true)
        assertEquals(SessionPhase.PAUSED, SessionLogic.fromMap(SessionLogic.toMap(paused)).phase)
    }

    @Test fun blockReasons() {
        assertNull(SessionLogic.blockReason(ok))
        assertEquals("session.block_a11y", SessionLogic.blockReason(ok.copy(a11y = false)))
        assertEquals("session.block_kill", SessionLogic.blockReason(ok.copy(killSwitch = true, paused = true)))
        assertEquals("session.block_paused", SessionLogic.blockReason(ok.copy(paused = true)))
        assertEquals("session.block_allowlist", SessionLogic.blockReason(ok.copy(foregroundAllowed = false)))
        assertEquals("session.block_shots", SessionLogic.blockReason(ok.copy(screenshots = false), needsScreenshot = true))
        assertNull(SessionLogic.blockReason(ok.copy(screenshots = false), needsScreenshot = false))
    }

    @Test fun nextActionRouting() {
        assertEquals(NextAction.ENABLE_A11Y, SessionLogic.next(started(), ok.copy(a11y = false)))
        assertEquals(NextAction.START_SESSION, SessionLogic.next(SessionState(), ok))
        assertEquals(NextAction.RESUME, SessionLogic.next(started(), ok.copy(paused = true)))
        assertEquals(NextAction.ALLOW_TARGET, SessionLogic.next(started(), ok.copy(foregroundAllowed = false)))
        assertEquals(NextAction.CAPTURE, SessionLogic.next(started(), ok))
        val cap = SessionLogic.captured(started(), "a", 1)
        assertEquals(NextAction.MARK, SessionLogic.next(cap, ok))
        val marked = SessionLogic.marked(cap, "a", 1)
        assertEquals(NextAction.SHADOW, SessionLogic.next(marked, ok))
        assertEquals(NextAction.RUN, SessionLogic.next(SessionLogic.action(marked, "shadow_done"), ok))
        assertEquals(NextAction.WAIT, SessionLogic.next(SessionLogic.phase(marked, SessionPhase.RUNNING), ok))
        assertEquals(NextAction.SHADOW, SessionLogic.next(SessionLogic.action(marked, "package_installed"), ok))
    }

    @Test fun wizardSteps() {
        val none = WizardStatus(false, false, false, false, false, false)
        assertEquals(WizardStep.A11Y, WizardLogic.current(none))
        val a = none.copy(a11y = true)
        assertTrue(WizardLogic.done(a, WizardStep.OVERLAY))
        assertEquals(WizardStep.BATTERY, WizardLogic.current(a))
        assertEquals(WizardStep.ALLOWLIST, WizardLogic.current(a.copy(battery = true)))
        assertEquals(WizardStep.SESSION, WizardLogic.current(a.copy(battery = true, hasAllowed = true)))
        assertEquals(WizardStep.TOKEN, WizardLogic.current(a.copy(battery = true, hasAllowed = true, sessionActive = true)))
        assertNull(WizardLogic.current(WizardStatus(true, true, true, true, true, true)))
    }
}

class PolygonEditTest {
    private fun p(x: Double, y: Double) = NPoint(x, y)
    private fun tap(e: PolygonEdit, x: Double, y: Double) { e.down(p(x, y)); e.up(p(x, y)) }

    @Test fun tapsAddPointsAndDownNeverErases() {
        val e = PolygonEdit()
        tap(e, 0.1, 0.1); tap(e, 0.5, 0.1); tap(e, 0.5, 0.5)
        assertEquals(3, e.size)
        e.down(p(0.9, 0.9))
        assertEquals(3, e.size)
        e.up(p(0.9, 0.9))
        assertEquals(4, e.size)
        assertTrue(e.isValid)
    }

    @Test fun dragAppendsToExisting() {
        val e = PolygonEdit()
        tap(e, 0.1, 0.1)
        e.down(p(0.2, 0.2))
        e.move(p(0.3, 0.2), slop = 0.02, minStep = 0.01)
        e.move(p(0.4, 0.3), slop = 0.02, minStep = 0.01)
        e.up(p(0.4, 0.3))
        assertEquals(p(0.1, 0.1), e.points.first())
        assertEquals(4, e.size) // tap + stroke start + 2 moves
    }

    @Test fun smallMoveIsStillATap() {
        val e = PolygonEdit()
        e.down(p(0.5, 0.5)); e.move(p(0.505, 0.5), slop = 0.02, minStep = 0.001); e.up(p(0.505, 0.5))
        assertEquals(1, e.size)
    }

    @Test fun undoClearClose() {
        val e = PolygonEdit()
        tap(e, 0.1, 0.1); tap(e, 0.2, 0.1)
        assertFalse(e.close())
        tap(e, 0.2, 0.2)
        assertTrue(e.close())
        assertTrue(e.closed)
        assertTrue(e.undo())
        assertEquals(2, e.size)
        e.clear()
        assertEquals(0, e.size)
        assertTrue(e.undo()) // clear is undoable
        assertEquals(2, e.size)
    }

    @Test fun rectangleMode() {
        val e = PolygonEdit()
        tap(e, 0.9, 0.9)
        e.rectMode = true
        e.down(p(0.6, 0.2)); e.move(p(0.2, 0.7), slop = 0.02, minStep = 0.01); e.up(p(0.2, 0.7))
        assertEquals(4, e.size)
        val b = Polygon.bounds(e.points)
        assertEquals(0.2, b.left, 1e-9); assertEquals(0.7, b.bottom, 1e-9)
        assertTrue(e.closed)
        assertTrue(e.undo())
        assertEquals(1, e.size)
    }

    @Test fun longStrokeIsSimplified() {
        val e = PolygonEdit(16)
        e.down(p(0.0, 0.0))
        for (i in 1..200) e.move(p(i / 200.0, Math.sin(i / 10.0) * 0.4 + 0.5), slop = 0.001, minStep = 0.0)
        e.up(p(1.0, 0.5))
        assertTrue(e.size <= 16)
    }
}
