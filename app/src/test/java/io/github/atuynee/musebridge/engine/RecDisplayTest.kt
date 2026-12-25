package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.5: one honest recording label across home, timeline, rail, notification and daemon. */
class RecDisplayTest {
    private fun of(state: RecState, reason: String? = null, auto: Boolean = false, away: Boolean = false,
                   paused: Boolean = false, kill: Boolean = false) =
        RecDisplayPolicy.of(state, reason, auto, away, paused, kill)

    @Test fun matrixPriorities() {
        assertEquals(RecDisplayKind.STOPPED, of(RecState.OFF).kind)
        assertEquals(RecDisplayKind.STOPPED, of(RecState.OFF, paused = true).kind)
        assertTrue(of(RecState.OFF, paused = true).offerResumeAutomation)
        assertEquals(RecDisplayKind.RECORDING, of(RecState.RECORDING).kind)
        assertEquals(null, of(RecState.RECORDING).wireReason)

        val byAutomation = of(RecState.RECORDING, paused = true)
        assertEquals(RecDisplayKind.PAUSED_AUTOMATION, byAutomation.kind)
        assertEquals("automation_paused", byAutomation.wireReason)
        assertTrue(byAutomation.offerResumeAutomation)

        // User paused first, automation paused second: the user's pause stays the label and
        // the wire reason does not change; automation is the secondary fact.
        val byUser = of(RecState.PAUSED, reason = "user", paused = true)
        assertEquals(RecDisplayKind.PAUSED_USER, byUser.kind)
        assertEquals("user", byUser.wireReason)
        assertTrue(byUser.automationPaused)
        assertTrue(byUser.offerResumeAutomation)

        // Restarting outranks both pauses: the 90 s window can end in a stop.
        val restarting = of(RecState.PAUSED, reason = RecChurn.REASON_RESTARTING, auto = true, away = true, paused = true)
        assertEquals(RecDisplayKind.RESTARTING, restarting.kind)
        assertEquals(RecChurn.REASON_RESTARTING, restarting.wireReason)
        assertTrue(restarting.automationPaused)

        // User pause, then the service goes away: still restarting (off-timer is running).
        assertEquals(RecDisplayKind.RESTARTING, of(RecState.PAUSED, reason = "user", away = true).kind)
        // Reconnect resumes the recorder into RECORDING; with automation paused the label
        // becomes paused-by-automation, never active recording, and automation stays paused.
        assertEquals(RecDisplayKind.PAUSED_AUTOMATION, of(RecState.RECORDING, paused = true).kind)

        // Kill switch: never "recording", even in the instant before the stop lands.
        assertEquals(RecDisplayKind.STOPPING, of(RecState.RECORDING, kill = true).kind)
        assertEquals(RecDisplayKind.STOPPING, of(RecState.PAUSED, reason = "user", kill = true).kind)
        assertFalse(of(RecState.RECORDING, kill = true).offerResumeAutomation)
    }

    @Test fun notificationAndLabelKeysExistInBothLanguages() {
        val displays = listOf(
            of(RecState.OFF), of(RecState.RECORDING), of(RecState.RECORDING, paused = true),
            of(RecState.PAUSED, reason = "user"), of(RecState.PAUSED, auto = true, away = true),
            of(RecState.RECORDING, kill = true)
        )
        val keys = displays.flatMap { listOf(it.labelKey, it.notificationKey(false), it.notificationKey(true)) }.toSet()
        for (lang in Lang.entries) assertEquals("$lang", emptyList<String>(), keys.filterNot { I18n.has(lang, it) })
        assertEquals("hn.rec_automation_paused", of(RecState.RECORDING, paused = true).notificationKey(false))
    }

    private fun inputs(fg: FgKind = FgKind.ALLOWED, rec: RecState, paused: Boolean = false,
                       reason: String? = null, auto: Boolean = false, away: Boolean = false) =
        HandleInputs(a11y = true, killSwitch = false, paused = paused, sessionActive = false, rec = rec, fg = fg,
            imeVisible = false, unread = 0, readyOptions = 0, newestIncomingAt = 0, now = 1_000,
            recPauseReason = reason, recAutoPaused = auto, recServiceAway = away)

    @Test fun railGlyphAndActionsFollowDisplay() {
        val waiting = inputs(rec = RecState.RECORDING, paused = true)
        assertEquals(HandleGlyph.REC_PAUSED, HandlePolicy.view(waiting).glyph)
        assertEquals(RecDisplayKind.PAUSED_AUTOMATION, HandlePolicy.view(waiting).recDisplay.kind)
        assertEquals(
            listOf(RailAction.RESUME_AUTOMATION, RailAction.REC_PAUSE, RailAction.REC_STOP),
            HandlePolicy.contextActions(waiting)
        )
        // Dimmed (app not allowlisted): resume automation is reachable without long-press.
        val dimmed = inputs(fg = FgKind.NOT_ALLOWED, rec = RecState.RECORDING, paused = true)
        assertEquals(RailAction.RESUME_AUTOMATION, HandlePolicy.contextActions(dimmed).first())
        assertTrue(RailAction.REC_STOP in HandlePolicy.contextActions(dimmed))

        val userPaused = inputs(rec = RecState.PAUSED, reason = "user", paused = true)
        assertEquals(
            listOf(RailAction.RESUME_AUTOMATION, RailAction.REC_RESUME, RailAction.REC_STOP),
            HandlePolicy.contextActions(userPaused)
        )
        val restarting = inputs(rec = RecState.PAUSED, reason = RecChurn.REASON_RESTARTING, auto = true, away = true)
        assertEquals(listOf(RailAction.REC_STOP), HandlePolicy.contextActions(restarting))
        assertEquals(HandleGlyph.RECORDING, HandlePolicy.view(inputs(rec = RecState.RECORDING)).glyph)
    }

    @Test fun daemonStatusCarriesAutomationPausedReason() {
        val st = Msg.Status(true, true, true, 1, true, recording = "recording",
            recordingReason = RecDisplayPolicy.REASON_AUTOMATION_PAUSED)
        val back = Protocol.decode(Protocol.encode(st)) as Msg.Status
        assertEquals("recording", back.recording) // wire state unchanged for old daemons
        assertEquals("automation_paused", back.recordingReason)
        assertTrue(back.paused)
    }
}
