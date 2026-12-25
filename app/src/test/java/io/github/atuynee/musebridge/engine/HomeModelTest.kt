package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeModelTest {
    private fun h(
        a11y: Boolean = true, listed: Boolean = true, kill: Boolean = false, paused: Boolean = false, allowed: Boolean = true,
        session: Boolean = false, rec: RecState = RecState.OFF, tasks: Int = 0, recordings: Int = 0, options: Int = 0,
        unread: Int = 0, configured: Boolean = false, connected: Boolean = false, restarting: Boolean = false
    ) = HomeInputs(a11y, listed, kill, paused, allowed, session, rec, tasks, recordings, options, unread, configured, connected, restarting)

    @Test fun oneBlockerAtATimeMostFundamentalFirst() {
        assertEquals(HomeBlocker.A11Y_OFF, HomeLogic.blocker(h(a11y = false, listed = false, allowed = false)))
        assertEquals(HomeBlocker.A11Y_STUCK, HomeLogic.blocker(h(a11y = false, listed = true)))
        assertEquals(HomeBlocker.KILL_SWITCH, HomeLogic.blocker(h(kill = true, allowed = false)))
        assertEquals(HomeBlocker.NO_APPS, HomeLogic.blocker(h(allowed = false)))
        assertEquals(HomeBlocker.NONE, HomeLogic.blocker(h()))
        // Enabled and only just disconnected (system rebinding): attention, not blocked.
        assertEquals(HomeBlocker.NONE, HomeLogic.blocker(h(a11y = false, listed = true, restarting = true)))
        assertEquals(Readiness.ATTENTION, HomeLogic.readiness(h(a11y = false, listed = true, restarting = true)))
        // Turned off in settings (by the user or the emergency stop) just now: off, not "restarting".
        assertEquals(HomeBlocker.A11Y_OFF, HomeLogic.blocker(h(a11y = false, listed = false, restarting = true)))
        assertEquals(Readiness.BLOCKED, HomeLogic.readiness(h(a11y = false, listed = false, restarting = true)))
        assertFalse(HomeLogic.restarting(h(a11y = false, listed = false, restarting = true)))
        assertTrue(HomeLogic.restarting(h(a11y = false, listed = true, restarting = true)))
        assertFalse(HomeLogic.restarting(h(a11y = true, listed = true, restarting = true)))
        // Restarting does not hide the blockers behind it.
        assertEquals(HomeBlocker.KILL_SWITCH, HomeLogic.blocker(h(a11y = false, listed = true, restarting = true, kill = true)))
    }

    @Test fun blockerOwnsThePrimaryAction() {
        assertEquals(HomePrimary.FIX_BLOCKER, HomeLogic.primary(h(a11y = false, options = 3, rec = RecState.RECORDING)))
        assertEquals(Readiness.BLOCKED, HomeLogic.readiness(h(a11y = false)))
    }

    @Test fun exactlyOneNextActionInPriorityOrder() {
        assertEquals(HomePrimary.RESUME_AUTOMATION, HomeLogic.primary(h(paused = true, options = 1)))
        assertEquals(HomePrimary.ANSWER, HomeLogic.primary(h(options = 1, rec = RecState.RECORDING)))
        assertEquals(HomePrimary.STOP_RECORDING, HomeLogic.primary(h(rec = RecState.RECORDING, session = true)))
        assertEquals(HomePrimary.RESUME_RECORDING, HomeLogic.primary(h(rec = RecState.PAUSED)))
        assertEquals(HomePrimary.CONTINUE, HomeLogic.primary(h(session = true, tasks = 2)))
        assertEquals(HomePrimary.REVIEW_RECORDING, HomeLogic.primary(h(recordings = 1)))
        assertEquals(HomePrimary.RECORD_FIRST, HomeLogic.primary(h()))
        assertEquals(HomePrimary.RECORD_NEW, HomeLogic.primary(h(tasks = 3, recordings = 2)))
    }

    @Test fun readinessAndMuseStrip() {
        assertEquals(Readiness.READY, HomeLogic.readiness(h()))
        assertEquals(Readiness.BUSY, HomeLogic.readiness(h(rec = RecState.RECORDING)))
        assertEquals(Readiness.ATTENTION, HomeLogic.readiness(h(options = 2, rec = RecState.RECORDING)))
        assertEquals(Readiness.ATTENTION, HomeLogic.readiness(h(paused = true)))
        assertFalse(HomeLogic.showMuseStrip(h()))
        assertTrue(HomeLogic.showMuseStrip(h(configured = true)))
    }

    @Test fun everyEnumKeyIsTranslated() {
        val keys = HomeBlocker.entries.filter { it != HomeBlocker.NONE }.flatMap { listOf(it.key, it.fixKey) } +
            HomePrimary.entries.map { it.key } + Readiness.entries.map { it.key } + RailAction.entries.map { it.key } +
            // Keys built at runtime by the handle, the option rail and the session status line.
            HandleGlyph.entries.map { "handle.glyph_${it.name.lowercase()}" } +
            OptionCheck.entries.filter { it != OptionCheck.OK }.map { "opt.check_${it.wire}" } +
            listOf("executed", "failed", "blocked", "paused", "expired", "cancelled", "other", "chosen").map { "opt.result_$it" } +
            ResultKind.entries.map { ResultPolicy.wordKey(it) } +
            listOf("result.shadow_would_act", "result.shadow_no_act")
        for (lang in Lang.entries) {
            assertEquals("$lang", emptyList<String>(), keys.filterNot { I18n.has(lang, it) })
        }
    }
}
