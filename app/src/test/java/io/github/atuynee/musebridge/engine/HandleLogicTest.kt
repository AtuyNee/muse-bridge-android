package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandleLogicTest {
    private fun inputs(
        fg: FgKind = FgKind.ALLOWED, session: Boolean = true, rec: RecState = RecState.OFF, paused: Boolean = false,
        ime: Boolean = false, unread: Int = 0, options: Int = 0, newest: Long = 0, now: Long = 1_000,
        hiddenUntil: Long = 0, finishedAt: Long = 0, lastExpanded: Long = 0, a11y: Boolean = true, kill: Boolean = false,
        keyframes: Int = 0, unmarked: Int = 0, unstable: Boolean = false
    ) = HandleInputs(a11y, kill, paused, session, rec, fg, ime, unread, options, newest, now, hiddenUntil, finishedAt, lastExpanded,
        unstable, keyframes, unmarked)

    @Test fun classifiesForegroundWindows() {
        val ime = setOf("com.example.keyboard")
        assertEquals(FgKind.OWN, HandlePolicy.classify("io.mb", "io.mb", true, ime))
        assertEquals(FgKind.SYSTEM_UI, HandlePolicy.classify("com.android.systemui", "io.mb", true, ime))
        assertEquals(FgKind.KEYBOARD, HandlePolicy.classify("com.example.keyboard", "io.mb", true, ime))
        assertEquals(FgKind.ALLOWED, HandlePolicy.classify("com.example.notes", "io.mb", true, ime))
        assertEquals(FgKind.NOT_ALLOWED, HandlePolicy.classify("com.example.notes", "io.mb", false, ime))
        assertEquals(FgKind.NONE, HandlePolicy.classify(null, "io.mb", false, ime))
    }

    @Test fun goneWhenNothingToStandForOrOwnAppOrSystemUi() {
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(session = false)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(a11y = false)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(kill = true)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(fg = FgKind.OWN)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(fg = FgKind.SYSTEM_UI)).mode)
        assertEquals(HandleMode.NORMAL, HandlePolicy.view(inputs()).mode)
        // recording alone keeps it
        assertEquals(HandleMode.NORMAL, HandlePolicy.view(inputs(session = false, rec = RecState.RECORDING)).mode)
    }

    @Test fun notAllowedAppDimsAndOffersOnlyAllowAndEscape() {
        val i = inputs(fg = FgKind.NOT_ALLOWED)
        val v = HandlePolicy.view(i)
        assertEquals(HandleMode.DIMMED, v.mode)
        assertEquals(HandleGlyph.BLOCKED, v.glyph)
        val rail = HandlePolicy.railActions(i)
        assertEquals(RailAction.ALLOW_APP, rail.first())
        assertEquals(RailAction.FINISH, rail.last())
        assertFalse(RailAction.RUN in rail)
        assertFalse(RailAction.CAPTURE in rail)
        assertFalse(RailAction.REC_START in rail)
    }

    @Test fun finishIsAlwaysLastAndContextIsCapped() {
        val cases = listOf(
            inputs(), inputs(keyframes = 3, unmarked = 2), inputs(rec = RecState.RECORDING), inputs(rec = RecState.PAUSED, paused = true),
            inputs(session = false, options = 1, newest = 10), inputs(fg = FgKind.NOT_ALLOWED, rec = RecState.RECORDING)
        )
        for (c in cases) {
            val rail = HandlePolicy.railActions(c)
            assertEquals(RailAction.FINISH, rail.last())
            assertEquals(RailAction.HIDE, rail[rail.size - 2])
            assertTrue(rail.size <= HandlePolicy.MAX_CONTEXT_ACTIONS + HandlePolicy.FIXED_TAIL.size)
        }
        val esc = HandlePolicy.railActions(inputs(), escapeOnly = true)
        assertEquals(listOf(RailAction.PAUSE_AUTOMATION, RailAction.HIDE, RailAction.FINISH), esc)
        assertEquals(RailAction.RESUME_AUTOMATION, HandlePolicy.railActions(inputs(paused = true), escapeOnly = true).first())
    }

    @Test fun recordingControlsReplaceSessionTools() {
        val rail = HandlePolicy.railActions(inputs(rec = RecState.RECORDING, keyframes = 2))
        assertEquals(listOf(RailAction.REC_PAUSE, RailAction.REC_STOP), rail.take(2))
        val idle = HandlePolicy.railActions(inputs(keyframes = 2, unmarked = 1))
        assertTrue(RailAction.CAPTURE in idle && RailAction.MARK in idle && RailAction.RUN in idle)
        val paused = HandlePolicy.railActions(inputs(keyframes = 2, paused = true))
        assertEquals(RailAction.RESUME_AUTOMATION, paused.first())
        assertFalse(RailAction.RUN in paused)
        assertEquals(RailAction.REC_START, HandlePolicy.railActions(inputs(session = false, options = 1, newest = 5)).first())
    }

    @Test fun keyboardCollapsesAndAvoidsIme() {
        val v = HandlePolicy.view(inputs(ime = true))
        assertEquals(HandleMode.NORMAL, v.mode)
        assertFalse(v.canExpand)
        assertTrue(v.avoidIme)
        assertFalse(HandlePolicy.view(inputs(fg = FgKind.KEYBOARD)).canExpand)
        assertTrue(HandlePolicy.view(inputs()).canExpand)
    }

    @Test fun hideForFiveMinutesThenBack() {
        val until = 1_000 + HandlePolicy.HIDE_MS
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = 2_000, hiddenUntil = until)).mode)
        assertEquals(HandleMode.NORMAL, HandlePolicy.view(inputs(now = until, hiddenUntil = until)).mode)
    }

    @Test fun badgePulsesForNewItemsButOldOnesDoNotReviveAfterFinish() {
        val v = HandlePolicy.view(inputs(unread = 2, options = 1, newest = 500, lastExpanded = 100))
        assertEquals(3, v.badge)
        assertTrue(v.pulse)
        assertEquals(HandleGlyph.OPTIONS, v.glyph)
        assertFalse(HandlePolicy.view(inputs(unread = 2, newest = 500, lastExpanded = 600)).pulse)
        // finished at 700: an option from 500 does not bring the handle back; a newer one does
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(session = false, options = 1, newest = 500, finishedAt = 700)).mode)
        assertEquals(HandleMode.NORMAL, HandlePolicy.view(inputs(session = false, options = 1, newest = 800, finishedAt = 700)).mode)
    }

    @Test fun autoCollapseAfterIdle() {
        assertFalse(HandlePolicy.shouldCollapse(true, 0, 5_999, optionsShown = false))
        assertTrue(HandlePolicy.shouldCollapse(true, 0, 6_000, optionsShown = false))
        assertFalse(HandlePolicy.shouldCollapse(true, 0, 6_000, optionsShown = true))
        assertTrue(HandlePolicy.shouldCollapse(true, 0, 12_000, optionsShown = true))
        assertFalse(HandlePolicy.shouldCollapse(false, 0, 60_000, optionsShown = false))
    }

    @Test fun snapAndClampKeepHandleClearOfGesturesAndKeyboard() {
        assertEquals(Edge.LEFT, HandlePolicy.snapEdge(100, 1080))
        assertEquals(Edge.RIGHT, HandlePolicy.snapEdge(900, 1080))
        // bottom reserve
        assertEquals(2400 - 300 - 200 - 8, HandlePolicy.clampY(5000, 200, 2400, 80, 300, null))
        assertEquals(80, HandlePolicy.clampY(-50, 200, 2400, 80, 300, null))
        // keyboard top at 1400: handle ends above it
        val y = HandlePolicy.clampY(1500, 200, 2400, 80, 300, 1400)
        assertTrue(y + 200 <= 1400)
        assertTrue(HandlePolicy.isTap(3f, 4f, 10f))
        assertFalse(HandlePolicy.isTap(30f, 4f, 10f))
        assertEquals(Edge.RIGHT, Edge.fromWire(null))
    }

    @Test fun reconnectStormMarksUnstable() {
        val t = ReconnectTracker(windowMs = 120_000, limit = 3)
        assertFalse(t.connected(0)) // first connect is not a reconnect
        assertFalse(t.connected(5_000)) // duplicate connect, no disconnect between: not counted
        t.disconnected(); assertFalse(t.connected(10_000))
        t.disconnected(); assertFalse(t.connected(20_000))
        t.disconnected(); assertFalse(t.connected(25_000))
        t.disconnected(); assertTrue(t.connected(30_000)) // 4th reconnect within 2 minutes
        assertFalse(t.unstable(200_000)) // window passed
        assertEquals(HandleGlyph.UNSTABLE, HandlePolicy.view(inputs(unstable = true)).glyph)
    }
}
