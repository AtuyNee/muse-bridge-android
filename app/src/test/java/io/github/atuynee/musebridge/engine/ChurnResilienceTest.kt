package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.2.4: accessibility churn diagnosis, recording across a short restart, the rail cap with
 * More, and the one-tap recovery path.
 */
class ChurnResilienceTest {
    private fun inputs(
        session: Boolean = true, rec: RecState = RecState.OFF, paused: Boolean = false, fg: FgKind = FgKind.ALLOWED,
        keyframes: Int = 0, unmarked: Int = 0
    ) = HandleInputs(a11y = true, killSwitch = false, paused = paused, sessionActive = session, rec = rec, fg = fg,
        imeVisible = false, unread = 0, readyOptions = 0, newestIncomingAt = 0, now = 1_000, keyframes = keyframes, unmarked = unmarked)

    // ---- rail cap ---------------------------------------------------------------------------------

    @Test fun shadowIsNoLongerCutWhenCaptureMarkRunAreAllThere() {
        // The 0.2.3 device report: Capture + Mark + Run pushed Shadow off the rail silently.
        val i = inputs(keyframes = 2, unmarked = 1)
        val rail = HandlePolicy.railActions(i)
        for (a in listOf(RailAction.CAPTURE, RailAction.MARK, RailAction.RUN, RailAction.SHADOW)) assertTrue("$a missing", a in rail)
        assertEquals(HandlePolicy.FIXED_TAIL, rail.takeLast(3))
        assertFalse(RailAction.MORE in rail)
        assertEquals(emptyList<RailAction>(), HandlePolicy.overflow(i))
    }

    @Test fun noStateProducesMoreContextToolsThanTheNormalCap() {
        // Exhaustive over the inputs that shape the rail: nothing is ever hidden on a normal screen.
        for (rec in RecState.entries) for (paused in listOf(false, true)) for (session in listOf(false, true))
            for (fg in listOf(FgKind.ALLOWED, FgKind.NOT_ALLOWED, FgKind.KEYBOARD, FgKind.NONE))
                for (kf in listOf(0, 3)) for (um in listOf(0, 1)) {
                    val i = inputs(session, rec, paused, fg, kf, um)
                    val ctx = HandlePolicy.contextActions(i)
                    assertTrue("$i → $ctx", ctx.size <= HandlePolicy.MAX_CONTEXT_ACTIONS)
                    val rail = HandlePolicy.railActions(i)
                    if (rail.isEmpty()) continue
                    assertEquals(ctx + HandlePolicy.FIXED_TAIL, rail)
                }
    }

    @Test fun compactScreenPutsLowPriorityToolsBehindMoreAndMoreOpensThem() {
        val i = inputs(keyframes = 2, unmarked = 1) // Capture, Mark, Run, Shadow
        val cap = HandlePolicy.maxContextFor(380) // landscape phone
        assertEquals(HandlePolicy.COMPACT_CONTEXT_ACTIONS, cap)
        val rail = HandlePolicy.railActions(i, maxContext = cap)
        // Shadow (observe only) and Mark (pending work) stay, in display order; the rest is one tap away.
        assertEquals(listOf(RailAction.MARK, RailAction.SHADOW, RailAction.MORE) + HandlePolicy.FIXED_TAIL, rail)
        val hidden = HandlePolicy.overflow(i, cap)
        assertEquals(listOf(RailAction.CAPTURE, RailAction.RUN), hidden)
        // Without unmarked keyframes: Shadow and Run visible, Capture behind More.
        val marked = inputs(keyframes = 2)
        assertEquals(listOf(RailAction.CAPTURE, RailAction.RUN, RailAction.SHADOW), HandlePolicy.contextActions(marked))
        assertEquals(emptyList<RailAction>(), HandlePolicy.overflow(marked, cap)) // three fit in three slots
        val open = HandlePolicy.railActions(i, maxContext = cap, moreOpen = true)
        assertEquals(HandlePolicy.contextActions(i) + HandlePolicy.FIXED_TAIL, open)
        // Every context tool is reachable: visible ∪ overflow = all, and nothing appears twice.
        assertEquals(HandlePolicy.contextActions(i).toSet(), (rail - RailAction.MORE - HandlePolicy.FIXED_TAIL.toSet()).toSet() + hidden)
    }

    @Test fun compactKeepsSafetyAndRecordingControlsFirst() {
        val paused = inputs(keyframes = 2, unmarked = 1, paused = true) // Resume, Capture, Mark, Shadow
        assertEquals(RailAction.RESUME_AUTOMATION, HandlePolicy.railActions(paused, maxContext = 2).first())
        val rec = inputs(rec = RecState.RECORDING, paused = true) // Resume, Pause rec, Stop rec
        val r = HandlePolicy.railActions(rec, maxContext = 2)
        assertEquals(listOf(RailAction.RESUME_AUTOMATION, RailAction.MORE), r.take(2))
        assertEquals(listOf(RailAction.REC_STOP, RailAction.REC_PAUSE), HandlePolicy.overflow(rec, 2).sortedBy { HandlePolicy.CONTEXT_PRIORITY.indexOf(it) })
        // With the real compact cap, Stop recording stays visible next to Resume automation.
        val compact = HandlePolicy.railActions(rec, maxContext = HandlePolicy.COMPACT_CONTEXT_ACTIONS)
        assertTrue(RailAction.RESUME_AUTOMATION in compact && RailAction.REC_STOP in compact)
        assertEquals(emptyList<RailAction>(), HandlePolicy.overflow(rec, HandlePolicy.COMPACT_CONTEXT_ACTIONS))
        // Paused automation in a session on a short screen: Resume + Shadow stay, Capture/Mark behind More.
        val sess = inputs(keyframes = 2, unmarked = 1, paused = true)
        assertEquals(listOf(RailAction.RESUME_AUTOMATION, RailAction.SHADOW, RailAction.MORE),
            HandlePolicy.railActions(sess, maxContext = HandlePolicy.COMPACT_CONTEXT_ACTIONS).take(3))
    }

    @Test fun escapeMenuAndFixedTailUnchanged() {
        assertEquals(listOf(RailAction.PAUSE_AUTOMATION, RailAction.HIDE, RailAction.FINISH),
            HandlePolicy.railActions(inputs(keyframes = 2), escapeOnly = true, maxContext = 2))
        assertEquals(RailAction.FINISH, HandlePolicy.railActions(inputs(keyframes = 2, unmarked = 1), maxContext = 2).last())
    }

    @Test fun compactThresholdAndPriorityTableCoverEveryContextTool() {
        assertEquals(HandlePolicy.MAX_CONTEXT_ACTIONS, HandlePolicy.maxContextFor(780))
        assertEquals(HandlePolicy.MAX_CONTEXT_ACTIONS, HandlePolicy.maxContextFor(0)) // unknown: normal
        assertEquals(HandlePolicy.COMPACT_CONTEXT_ACTIONS, HandlePolicy.maxContextFor(HandlePolicy.COMPACT_HEIGHT_DP - 1))
        val ctxTools = RailAction.entries - HandlePolicy.FIXED_TAIL.toSet() - setOf(RailAction.MORE, RailAction.PAUSE_AUTOMATION, RailAction.OPEN_APP)
        assertEquals(ctxTools.toSet(), HandlePolicy.CONTEXT_PRIORITY.toSet())
    }

    @Test fun railStaysOnScreenOnShortScreens() {
        // Landscape 720 px tall, tab low: the rail ends at the tab bottom but never past the margin.
        assertEquals(500 + 135 - 300, HandlePolicy.railY(500, 135, 300, 720, 90, 45))
        // Taller than the space below an upper tab: pushed up so the footer stays visible.
        assertEquals(720 - 45 - 400, HandlePolicy.railY(300, 135, 400, 720, 90, 45))
        // Never above the top inset, even when it does not fit at all (the cards scroll instead).
        assertEquals(90, HandlePolicy.railY(100, 135, 900, 720, 90, 45))
        // Upper half, fits: starts at the tab.
        assertEquals(150, HandlePolicy.railY(150, 135, 300, 1600, 90, 45))
    }

    // ---- recording across a restart ---------------------------------------------------------------

    @Test fun shortRestartWhileEnabledPausesAndResumes() {
        assertEquals(RecChurn.OnGone.PAUSE_AUTO, RecChurn.onGone(RecState.RECORDING, listed = true, killSwitch = false))
        assertEquals(RecChurn.OnBack.RESUME, RecChurn.onBack(RecState.PAUSED, autoPaused = true, goneAt = 10_000, now = 14_000,
            killSwitch = false, startedAt = 0, maxDurationMs = 600_000))
    }

    @Test fun turnedOffKillSwitchCapAndLongAbsenceStop() {
        assertEquals(RecChurn.OnGone.STOP_OFF, RecChurn.onGone(RecState.RECORDING, listed = false, killSwitch = false))
        assertEquals(RecChurn.OnGone.STOP_KILL, RecChurn.onGone(RecState.RECORDING, listed = true, killSwitch = true))
        assertEquals(RecChurn.OnGone.NOTHING, RecChurn.onGone(RecState.OFF, listed = true, killSwitch = false))
        val gone = 100_000L
        assertEquals(RecChurn.OnBack.STOP_TIMEOUT, RecChurn.onBack(RecState.PAUSED, true, gone, gone + RecChurn.RESUME_WINDOW_MS + 1, false, 0, 10_000_000))
        assertEquals(RecChurn.OnBack.STOP_KILL, RecChurn.onBack(RecState.PAUSED, true, gone, gone + 1000, true, 0, 10_000_000))
        assertEquals(RecChurn.OnBack.STOP_CAP, RecChurn.onBack(RecState.PAUSED, true, gone, 600_000, false, 0, 600_000))
        assertTrue(RecChurn.timedOut(RecState.PAUSED, bound = false, goneAt = gone, now = gone + RecChurn.RESUME_WINDOW_MS))
        assertFalse(RecChurn.timedOut(RecState.PAUSED, bound = true, goneAt = gone, now = gone + RecChurn.RESUME_WINDOW_MS))
        assertFalse(RecChurn.timedOut(RecState.PAUSED, bound = false, goneAt = gone, now = gone + 5_000))
        assertFalse(RecChurn.timedOut(RecState.OFF, bound = false, goneAt = gone, now = gone + RecChurn.RESUME_WINDOW_MS))
    }

    @Test fun aUserPauseIsNeverResumedByAReconnect() {
        assertEquals(RecChurn.OnGone.KEEP_PAUSED, RecChurn.onGone(RecState.PAUSED, listed = true, killSwitch = false))
        assertEquals(RecChurn.OnBack.STAY_PAUSED, RecChurn.onBack(RecState.PAUSED, autoPaused = false, goneAt = 1_000, now = 2_000,
            killSwitch = false, startedAt = 0, maxDurationMs = 600_000))
    }

    @Test fun pauseLeavesAnHonestGapAndResumeRecordsAgain() {
        val l = RecorderLogic()
        l.start(0)
        val env = RecEnv(false, false, FgKind.ALLOWED)
        assertEquals(1, l.accept(RawEvent(TlKind.CLICK, "com.example.notes", 10, "OK"), env).size)
        val gap = l.pause(20, RecChurn.REASON_RESTARTING)!!
        assertEquals(TlKind.GAP, gap.kind)
        assertEquals("accessibility_restarting", gap.note)
        assertTrue(l.accept(RawEvent(TlKind.CLICK, "com.example.notes", 30, "OK"), env).isEmpty()) // paused: nothing
        l.resume()
        assertEquals(1, l.accept(RawEvent(TlKind.CLICK, "com.example.notes", 40, "OK"), env).size)
        // Text fields still never carry content after the resume.
        val edit = l.accept(RawEvent(TlKind.EDIT, "com.example.notes", 50, "secret", isEditable = true, viewId = "x:id/pw"), env).single()
        assertNull(edit.text)
        assertTrue(l.accept(RawEvent(TlKind.EDIT, "com.example.notes", 60, null, isPassword = true), env).isEmpty())
    }

    @Test fun processDeathMarksStoredRecordingInterrupted() {
        val r = Recording("rec_a", "A", startedAt = 1_000)
        assertTrue(RecChurn.interrupted(r, liveId = null))
        assertFalse(RecChurn.interrupted(r, liveId = "rec_a"))
        assertFalse(RecChurn.interrupted(r.copy(endedAt = 2_000), liveId = null))
        assertEquals(5_000, RecChurn.interruptedEnd(r, 5_000))
        assertEquals(1_000, RecChurn.interruptedEnd(r, null))
    }

    // ---- diagnosis ---------------------------------------------------------------------------------

    private val t: (Long) -> String = { "T$it" }

    private fun live(gen: Int = 3, bound: Boolean = true) = DiagLive(4242, 61_000, gen, bound, listed = true, a11yFlag = true, others = 1,
        rec = RecState.PAUSED, recReason = RecChurn.REASON_RESTARTING, batteryExempt = false, backgroundRestricted = null)

    @Test fun causeTellsDisableSelfSettingOffAndSystemUnbindApart() {
        assertEquals(DisconnectCause.DISABLE_SELF, DiagLogic.cause(true, true, true))
        assertEquals(DisconnectCause.SETTING_OFF, DiagLogic.cause(false, false, true))
        assertEquals(DisconnectCause.SETTING_OFF, DiagLogic.cause(false, true, false))
        assertEquals(DisconnectCause.UNBIND_WHILE_ENABLED, DiagLogic.cause(false, true, true))
    }

    @Test fun ringIsBoundedAndRoundTrips() {
        var list = emptyList<DiagEntry>()
        repeat(DiagLogic.CAPACITY + 25) { n -> list = DiagLogic.append(list, DiagEntry(n.toLong(), n.toLong(), 1, n, DiagKind.ACTION, "screenshot")) }
        assertEquals(DiagLogic.CAPACITY, list.size)
        assertEquals(25L, list.first().t)
        val back = DiagLogic.parse(DiagLogic.toLines(list) + "not json\n{\"k\":\"bogus\"}\n")
        assertEquals(list, back)
    }

    @Test fun summaryCountsCausesGapsExitsAndStaysSmall() {
        var l = emptyList<DiagEntry>()
        fun add(k: DiagKind, d: String) { l = DiagLogic.append(l, DiagEntry(l.size * 1000L, l.size * 1000L, 4242, 1, k, d)) }
        add(DiagKind.PREV_EXIT, "reason=user_requested status=0 imp=100 dead_pid=1 at=5 when=x")
        add(DiagKind.PROCESS_START, "prev=connected listed=0 flag=0 others=1")
        add(DiagKind.CONNECT, "first listed=1 others=1 rec=off")
        add(DiagKind.REC, "rec_start frames=0")
        add(DiagKind.UNBIND, "cause=unbind_while_enabled via=unbind listed=1 flag=1 others=1 bound_s=40 rec=recording overlays=2")
        add(DiagKind.REC, "rec_pause_auto reason=accessibility_restarting")
        add(DiagKind.CONNECT, "gap=850ms listed=1 others=1 rec=paused")
        add(DiagKind.UNBIND, "cause=disabled_in_settings via=unbind listed=0 flag=1 others=1 bound_s=3 rec=off overlays=0")
        add(DiagKind.OVERLAY_FAIL, "add:BadTokenException windows=1")
        val s = DiagLogic.summary(l, live(), t)
        assertEquals(mapOf("unbind_while_enabled" to 1, "disabled_in_settings" to 1), s["disconnects"])
        assertEquals("disabled_in_settings", s["last_disconnect"])
        assertEquals(850L, s["last_gap_ms"])
        assertEquals(2, s["connects"])
        assertEquals("user_requested@T0", s["last_exit"])
        assertEquals("add:BadTokenException@T8000", s["last_exception"])
        assertEquals("rec_pause_auto@T5000", s["last_trigger"])
        assertEquals("accessibility_restarting", s["rec_reason"])
        assertEquals(61L, s["proc_uptime_s"])
        assertTrue((s["recent"] as List<*>).size <= DiagLogic.RECENT_IN_STATUS)
        assertTrue(Json.stringify(s).length < 4096)
    }

    @Test fun detailsAreSanitizedAndExceptionsDropTheirMessage() {
        val dirty = DiagLogic.clean("tap \"Pay 50€ to Bob\"\nnext line " + "x".repeat(500))
        assertFalse(dirty.contains('"'))
        assertFalse(dirty.contains('\n'))
        assertTrue(dirty.length <= DiagLogic.DETAIL_MAX)
        val tag = DiagLogic.exceptionTag("rec_event", "java.lang.IllegalStateException",
            listOf(Triple("android.view.View", "draw", 10), Triple("io.github.atuynee.musebridge.record.TimelineRecorder", "onEvent", 171)))
        assertEquals("rec_event:IllegalStateException@TimelineRecorder.onEvent:171", tag)
        assertEquals("main:Throwable", DiagLogic.exceptionTag("main", "", emptyList()))
    }

    @Test fun rateLimiterAndCriticalKinds() {
        val lim = DiagLimiter(10_000)
        assertTrue(lim.allow("action:screenshot", 0))
        assertFalse(lim.allow("action:screenshot", 9_999))
        assertTrue(lim.allow("action:daemon_snapshot", 1))
        assertTrue(lim.allow("action:screenshot", 10_000))
        assertTrue(DiagLogic.critical(DiagKind.UNBIND) && DiagLogic.critical(DiagKind.SETTING) && DiagLogic.critical(DiagKind.CRASH))
        assertFalse(DiagLogic.critical(DiagKind.ACTION) || DiagLogic.critical(DiagKind.REC))
        assertTrue(DiagLogic.limited(DiagKind.ACTION) && !DiagLogic.limited(DiagKind.UNBIND))
        assertEquals("user_requested", DiagLogic.exitReason(10))
        assertEquals("low_memory", DiagLogic.exitReason(3))
        assertEquals("unknown", DiagLogic.exitReason(99))
    }

    @Test fun statusCarriesDiagnosisOnlyWhenPresent() {
        val plain = Msg.Status(false, true, true, 2, true)
        assertFalse(Protocol.encode(plain).contains("a11y_diag"))
        assertFalse(Protocol.encode(plain).contains("recording"))
        val withDiag = Msg.Status(false, false, true, 2, true, a11yGeneration = 5, a11yRestarting = true,
            a11yDiag = mapOf("v" to 1L, "gen" to 5L), recording = "paused", recordingReason = RecChurn.REASON_RESTARTING)
        val back = Protocol.decode(Protocol.encode(withDiag)) as Msg.Status
        assertEquals(withDiag, back)
        assertEquals("paused", back.recording)
        assertEquals(5L, back.a11yDiag?.get("gen"))
    }

    // ---- sources: the gates that must not regress --------------------------------------------------

    private fun src(rel: String): String {
        val base = "src/main/java/io/github/atuynee/musebridge/$rel"
        return (listOf(File(base), File("app/$base")).firstOrNull { it.isFile }
            ?: throw AssertionError("source not found: $base")).readText()
    }

    @Test fun diagnosisNeverReadsScreenContent() {
        val d = src("a11y/A11yDiagnostics.kt").lines().filterNot { it.trimStart().startsWith("import ") }.joinToString("\n")
        for (bad in listOf("rootInActiveWindow", "getText", ".text", "contentDescription", "e.message", ".description", "packageName.")) {
            assertFalse("A11yDiagnostics uses $bad", d.contains(bad))
        }
    }

    @Test fun recoveryOpensSettingsInOneTapWithAFallback() {
        val link = src("a11y/A11ySettingsLink.kt")
        assertTrue(link.contains("ACCESSIBILITY_DETAILS_SETTINGS"))
        assertTrue(link.contains("Settings.ACTION_ACCESSIBILITY_SETTINGS"))
        assertTrue(link.contains("catch (e: SecurityException)"))
        val home = src("ui/MainActivity.kt")
        assertTrue(home.contains("A11ySettingsLink.open(this)"))
        assertFalse("home fix must not need a dialog first", home.contains("dash.a11y_dialog_title"))
    }

    @Test fun serviceNoLongerStopsRecordingOnEveryDisconnect() {
        val svc = src("a11y/MuseAccessibilityService.kt")
        assertFalse(svc.contains("TimelineRecorder.stop(applicationContext, \"accessibility off\")"))
        assertTrue(svc.contains("TimelineRecorder.onServiceGone("))
        assertTrue(svc.contains("TimelineRecorder.onServiceBack("))
        // Emergency stop still turns the service off (now attributed in the diagnosis).
        assertTrue(src("bridge/Safety.kt").contains("disableSelfForEmergency()"))
        assertTrue(svc.contains("svc.disableSelf()"))
    }
}
