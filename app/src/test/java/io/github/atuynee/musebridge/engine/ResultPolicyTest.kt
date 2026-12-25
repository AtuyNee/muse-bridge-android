package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Temporary choice result on the edge handle (after an affirmation). */
class ResultPolicyTest {
    private fun inputs(
        session: Boolean = false, rec: RecState = RecState.OFF, options: Int = 0, unread: Int = 0, newest: Long = 0,
        now: Long = 1_000, hiddenUntil: Long = 0, finishedAt: Long = 0, fg: FgKind = FgKind.ALLOWED, ime: Boolean = false,
        kill: Boolean = false, a11y: Boolean = true, paused: Boolean = false, result: ChoiceResult? = null
    ) = HandleInputs(a11y, kill, paused, session, rec, fg, ime, unread, options, newest, now, hiddenUntil, finishedAt,
        result = result)

    private fun res(status: String, at: Long = 1_000, label: String = "Open app") =
        ResultPolicy.started("o1", label, status, "detail", at)

    @Test fun classifiesStatusesHonestly() {
        assertEquals(ResultKind.RUNNING, ResultPolicy.kindFor("running"))
        assertEquals(ResultKind.EXECUTED, ResultPolicy.kindFor("executed"))
        assertEquals(ResultKind.EXECUTED, ResultPolicy.kindFor("ok"))
        assertEquals(ResultKind.ANSWERED, ResultPolicy.kindFor("chosen"))
        // Every failure, rejection and unknown status is a failure, never success.
        for (s in listOf("failed", "blocked", "paused", "expired", "cancelled", "kill_switch", "bad_choice",
            "not_allowed", "screen_changed", "no_accessibility", "timeout", "dismissed", "", "weird")) {
            assertEquals(s, ResultKind.FAILED, ResultPolicy.kindFor(s))
        }
        assertEquals(HandleGlyph.RESULT_RUNNING, ResultPolicy.glyph(ResultKind.RUNNING))
        assertEquals(HandleGlyph.RESULT_EXECUTED, ResultPolicy.glyph(ResultKind.EXECUTED))
        assertEquals(HandleGlyph.RESULT_ANSWERED, ResultPolicy.glyph(ResultKind.ANSWERED))
        assertEquals(HandleGlyph.RESULT_FAILED, ResultPolicy.glyph(ResultKind.FAILED))
    }

    @Test fun answerOnlyIsNotExecutedAndRunningIsNotACheck() {
        val answered = HandlePolicy.view(inputs(result = res("chosen")))
        assertEquals(HandleGlyph.RESULT_ANSWERED, answered.glyph)
        assertNotEquals(HandleGlyph.RESULT_EXECUTED, answered.glyph)
        val running = HandlePolicy.view(inputs(result = res("running")))
        assertEquals(HandleGlyph.RESULT_RUNNING, running.glyph)
        val failed = HandlePolicy.view(inputs(result = res("blocked")))
        assertEquals(HandleGlyph.RESULT_FAILED, failed.glyph)
        assertEquals(HandleGlyph.RESULT_EXECUTED, HandlePolicy.view(inputs(result = res("executed"))).glyph)
    }

    @Test fun resultKeepsHandleForSeveralSecondsThenGoesWhenNothingRemains() {
        // The reported case: affirmation executed, no session/recording/options/unread left.
        val r = res("executed", at = 1_000)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = 1_000)).mode) // old behaviour without a result
        val v = HandlePolicy.view(inputs(now = 1_000, result = r))
        assertEquals(HandleMode.NORMAL, v.mode)
        assertTrue(v.wide)
        assertTrue(HandlePolicy.view(inputs(now = 1_000 + ResultPolicy.SHOW_MS - 1, result = r)).mode != HandleMode.GONE)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = 1_000 + ResultPolicy.SHOW_MS, result = r)).mode)
        assertTrue(ResultPolicy.SHOW_MS >= 5_000) // readable
    }

    @Test fun afterExpiryRemainingWorkReturnsToNormalCollapsedState() {
        val r = res("executed", at = 1_000)
        val later = 1_000 + ResultPolicy.SHOW_MS
        val sess = HandlePolicy.view(inputs(session = true, now = later, result = r))
        assertEquals(HandleMode.NORMAL, sess.mode)
        assertEquals(HandleGlyph.IDLE, sess.glyph)
        assertNull(sess.result)
        assertFalse(sess.wide)
        assertEquals(HandleGlyph.RECORDING, HandlePolicy.view(inputs(rec = RecState.RECORDING, now = later, result = r)).glyph)
        assertEquals(HandleGlyph.OPTIONS, HandlePolicy.view(inputs(options = 1, newest = 900, now = later, result = r)).glyph)
        // While visible, the result outranks the steady glyph but the badge still counts.
        val during = HandlePolicy.view(inputs(options = 1, newest = 900, now = 2_000, result = r))
        assertEquals(HandleGlyph.RESULT_EXECUTED, during.glyph)
        assertEquals(1, during.badge)
    }

    @Test fun failuresStayLongerThanSuccess() {
        val f = res("failed", at = 100)
        val ok = res("executed", at = 100)
        assertTrue(ResultPolicy.visible(f, 100 + ResultPolicy.SHOW_MS, 0))
        assertFalse(ResultPolicy.visible(ok, 100 + ResultPolicy.SHOW_MS, 0))
        assertFalse(ResultPolicy.visible(f, 100 + ResultPolicy.SHOW_FAILED_MS, 0))
        assertEquals(100 + ResultPolicy.SHOW_FAILED_MS, ResultPolicy.nextCheckAt(f, 200, 0))
    }

    @Test fun runningStaysUntilCompletionThenShowsTheRealOutcome() {
        val run = res("running", at = 1_000)
        // Still running long after SHOW_MS: shown as running, never as done.
        assertTrue(ResultPolicy.visible(run, 1_000 + 60_000, 0))
        assertEquals(1_000 + ResultPolicy.RUNNING_MAX_MS, ResultPolicy.nextCheckAt(run, 2_000, 0))
        assertFalse(ResultPolicy.visible(run, 1_000 + ResultPolicy.RUNNING_MAX_MS, 0)) // safety cap
        val done = ResultPolicy.completed(run, "executed", "Done", 5_000)
        assertEquals(ResultKind.EXECUTED, done.kind)
        assertEquals(1_000, done.startedAt)
        assertEquals(5_000 + ResultPolicy.SHOW_MS, done.shownUntil)
        val failed = ResultPolicy.completed(run, "failed", "x", 5_000)
        assertEquals(ResultKind.FAILED, failed.kind)
        // A completion cannot be completed again, and a "running" completion is a failure.
        assertEquals(done, ResultPolicy.completed(done, "failed", "x", 9_000))
        assertEquals(ResultKind.FAILED, ResultPolicy.completed(run, "running", "?", 5_000).kind)
        // Dismissed while running: the real outcome is new information and shows again.
        val back = ResultPolicy.completed(run.copy(dismissed = true), "executed", "Done", 5_000)
        assertTrue(ResultPolicy.visible(back, 5_001, 0))
    }

    @Test fun oldResultDoesNotReviveAfterFinish() {
        val r = res("executed", at = 1_000)
        // Finish at 1_500: the result from 1_000 is gone at once.
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = 1_600, finishedAt = 1_500, result = r)).mode)
        // A plan tapped before Finish that completes after it still does not come back.
        val run = res("running", at = 1_000)
        val late = ResultPolicy.completed(run, "executed", "Done", 3_000)
        assertFalse(ResultPolicy.visible(late, 3_001, 1_500))
        assertFalse(HandlePolicy.wanted(inputs(now = 3_001, finishedAt = 1_500, result = late)))
        assertNull(ResultPolicy.current(listOf(late), 3_001, 1_500))
        assertTrue(ResultPolicy.earlier(listOf(late), null, 1_500).isEmpty())
        // A new choice after Finish shows normally.
        assertTrue(ResultPolicy.visible(res("chosen", at = 2_000), 2_001, 1_500))
    }

    @Test fun hideAndSafetyRulesStillWin() {
        val r = res("executed", at = 1_000)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = 1_100, hiddenUntil = 9_000, result = r)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(fg = FgKind.OWN, result = r)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(fg = FgKind.SYSTEM_UI, result = r)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(kill = true, result = r)).mode)
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(a11y = false, result = r)).mode)
        // Keyboard up: compact glyph only (no strip), never expands.
        val ime = HandlePolicy.view(inputs(ime = true, result = r))
        assertEquals(HandleGlyph.RESULT_EXECUTED, ime.glyph)
        assertFalse(ime.wide)
        assertFalse(ime.canExpand)
        // Not-allowed app in front (e.g. the app the choice opened): still shown, dimmed mode.
        val dim = HandlePolicy.view(inputs(fg = FgKind.NOT_ALLOWED, result = r))
        assertEquals(HandleMode.DIMMED, dim.mode)
        assertEquals(HandleGlyph.RESULT_EXECUTED, dim.glyph)
    }

    @Test fun hideAndFinishStayReachableWithOnlyAResult() {
        val i = inputs(result = res("executed"))
        val rail = HandlePolicy.railActions(i)
        assertEquals(RailAction.FINISH, rail.last())
        assertEquals(RailAction.HIDE, rail[rail.size - 2])
        assertEquals(listOf(RailAction.PAUSE_AUTOMATION, RailAction.HIDE, RailAction.FINISH), HandlePolicy.railActions(i, escapeOnly = true))
    }

    @Test fun notificationOnlyForRunningResults() {
        assertFalse(HandlePolicy.notifyWanted(inputs(result = res("executed"))))
        assertTrue(HandlePolicy.notifyWanted(inputs(result = res("running"))))
        assertTrue(HandlePolicy.notifyWanted(inputs(session = true, result = res("executed"))))
        assertTrue(HandlePolicy.wanted(inputs(result = res("executed"))))
    }

    @Test fun dismissHoldAndHistory() {
        val a = ResultPolicy.started("a", "Open", "executed", "", 1_000)
        val b = ResultPolicy.started("b", "Skip", "chosen", "", 2_000)
        var h = ResultPolicy.record(ResultPolicy.record(emptyList(), a), b)
        assertEquals(listOf("b", "a"), h.map { it.optionId })
        assertEquals("b", ResultPolicy.current(h, 2_500, 0)?.optionId)
        assertEquals(listOf("a"), ResultPolicy.earlier(h, ResultPolicy.current(h, 2_500, 0), 0).map { it.optionId })
        // Replacing the same tap does not duplicate it; the newest change becomes current.
        val run = ResultPolicy.started("c", "Go", "running", "", 3_000)
        h = ResultPolicy.record(h, run)
        h = ResultPolicy.record(h, ResultPolicy.completed(run, "failed", "", 4_000))
        assertEquals(1, h.count { it.optionId == "c" })
        assertEquals(ResultKind.FAILED, ResultPolicy.current(h, 4_100, 0)?.kind)
        // History is bounded.
        var big = emptyList<ChoiceResult>()
        for (n in 0 until 9) big = ResultPolicy.record(big, ResultPolicy.started("x$n", "L", "executed", "", n * 10L))
        assertEquals(ResultPolicy.HISTORY, big.size)
        assertEquals("x8", big.first().optionId)
        // Dismiss takes everything off the tab.
        val d = ResultPolicy.dismissAll(h)
        assertNull(ResultPolicy.current(d, 4_100, 0))
        assertNull(ResultPolicy.nextCheckAt(d.first(), 4_100, 0))
        // Hold (rail open) extends a finished result but never a running one or a dismissed one.
        val held = ResultPolicy.hold(a, 8_500)
        assertEquals(8_500 + ResultPolicy.HOLD_GRACE_MS, held.shownUntil)
        assertEquals(a.shownUntil, ResultPolicy.hold(a, 0).shownUntil)
        assertEquals(run, ResultPolicy.hold(run, 9_999))
        assertEquals(d.first(), ResultPolicy.hold(d.first(), 9_999))
    }

    @Test fun shortLabelFitsTheStrip() {
        assertEquals("Buka Aplikasi", ResultPolicy.shortLabel("  Buka   Aplikasi "))
        val long = ResultPolicy.shortLabel("Open the settings screen and then Wi-Fi")
        assertTrue(long.length <= ResultPolicy.LABEL_MAX)
        assertTrue(long.endsWith("…"))
    }

    private val plan = ActionPlan("p1", listOf(Action.Back), receivedAtMs = 0)

    private fun option(id: String = "q1", runs: Boolean = true, createdAt: Long = 1_000, source: OptionSource = OptionSource.MUSE) =
        ReadyOption(id, source, "Open Wi-Fi settings?", listOf(ReadyChoice("Open", if (runs) plan else null), ReadyChoice("Skip")),
            createdAt = createdAt, expiresAt = createdAt + 20_000)

    @Test fun executableOptionTimeoutShowsTimedOutAndNothingRan() {
        val now = 21_000L
        val r = ResultPolicy.timedOut(option(), now, dismissed = false, detail = "timed out")!!
        assertEquals(ResultKind.FAILED, r.kind)
        assertEquals(ResultPolicy.TIMEOUT, r.status)
        assertEquals("result.timeout", ResultPolicy.wordKey(r))
        assertNotEquals(ResultPolicy.wordKey(r.kind), ResultPolicy.wordKey(r)) // distinct from "Not done"
        assertEquals("q1", r.optionId)
        // Readable for the failure time, then gone; the handle shows it with nothing else pending.
        val v = HandlePolicy.view(inputs(now = now + 1, result = r))
        assertEquals(HandleGlyph.RESULT_FAILED, v.glyph)
        assertTrue(v.wide)
        assertTrue(ResultPolicy.visible(r, now + ResultPolicy.SHOW_FAILED_MS - 1, 0))
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = now + ResultPolicy.SHOW_FAILED_MS, result = r)).mode)
        // Never a check, never "running": no action happened. The same works for the old `affirm`.
        assertNotEquals(HandleGlyph.RESULT_EXECUTED, v.glyph)
        assertEquals(ResultKind.FAILED, ResultPolicy.timedOut(option(source = OptionSource.AFFIRM), now, false, "")!!.kind)
    }

    @Test fun answerOnlyOrDismissedTimeoutStaysSilent() {
        assertNull(ResultPolicy.timedOut(option(runs = false), 21_000, dismissed = false, detail = ""))
        assertNull(ResultPolicy.timedOut(option(), 21_000, dismissed = true, detail = ""))
        // Empty plan = answer only as well.
        val empty = option().let { it.copy(choices = listOf(ReadyChoice("Open", plan.copy(actions = emptyList())))) }
        assertNull(ResultPolicy.timedOut(empty, 21_000, false, ""))
    }

    @Test fun timeoutOfAnOptionFromBeforeFinishDoesNotReviveTheHandle() {
        // Option arrived at 1_000, user tapped Finish at 5_000, option expires at 21_000.
        val r = ResultPolicy.timedOut(option(createdAt = 1_000), 21_000, false, "")!!
        assertFalse(ResultPolicy.visible(r, 21_001, finishedAt = 5_000))
        assertFalse(HandlePolicy.wanted(inputs(now = 21_001, finishedAt = 5_000, result = r)))
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = 21_001, finishedAt = 5_000, result = r)).mode)
        // Hide still wins; a dismissed result stays gone.
        assertEquals(HandleMode.GONE, HandlePolicy.view(inputs(now = 21_001, hiddenUntil = 90_000, result = r)).mode)
        assertNull(ResultPolicy.current(ResultPolicy.dismissAll(listOf(r)), 21_001, 0))
        // An option that arrived after Finish shows its timeout normally.
        assertTrue(ResultPolicy.visible(ResultPolicy.timedOut(option(createdAt = 6_000), 26_000, false, "")!!, 26_001, 5_000))
    }

    @Test fun resultHistoryRoundTripsThroughJson() {
        val r = ResultPolicy.started("res_1", "Shadow", ResultPolicy.SHADOW_WOULD_ACT, "Would run: Next", 1_000)
        val back = ChoiceResult.fromMap(Json.parseObject(Json.stringify(r.toMap())))
        assertEquals(r, back)
        assertNull(ChoiceResult.fromMap(Json.parseObject("{}")))
    }

    @Test fun resultWordsAndGlyphsAreTranslated() {
        val keys = ResultKind.entries.map { ResultPolicy.wordKey(it) } +
            ResultKind.entries.map { "handle.glyph_${ResultPolicy.glyph(it).name.lowercase()}" } +
            listOf("opt.result_chosen", "handle.cd_result", "result.head", "result.earlier", "result.dismiss",
                "result.timeout", "opt.result_timeout", "rail.finish_confirm",
                "result.shadow_would_act", "result.shadow_no_act", "handle.glyph_result_shadow")
        for (lang in Lang.entries) assertEquals("$lang", emptyList<String>(), keys.filterNot { I18n.has(lang, it) })
    }

    @Test fun shadowIsNeverExecutedOrChosen() {
        // A shadow check taps nothing: neither verdict may read as success or as an answer.
        for (acting in listOf(true, false)) {
            val st = ResultPolicy.shadowStatus(acting)
            assertNotEquals("executed", st)
            assertNotEquals("chosen", st)
            val r = res(st)
            assertEquals(ResultKind.ANSWERED, r.kind) // neutral kind: nothing ran on the phone
            assertEquals(HandleGlyph.RESULT_SHADOW, ResultPolicy.glyph(r))
            assertEquals(HandleGlyph.RESULT_SHADOW, HandlePolicy.view(inputs(result = r)).glyph)
            assertNotEquals("result.executed", ResultPolicy.wordKey(r))
            assertNotEquals("result.answered", ResultPolicy.wordKey(r))
            assertEquals(ResultPolicy.SHOW_MS, r.shownUntil - r.startedAt)
        }
        assertEquals(ResultPolicy.SHADOW_WOULD_ACT, ResultPolicy.shadowStatus(true))
        assertEquals(ResultPolicy.SHADOW_NO_ACT, ResultPolicy.shadowStatus(false))
        assertEquals("result.shadow_would_act", ResultPolicy.wordKey(res(ResultPolicy.SHADOW_WOULD_ACT)))
        assertEquals("result.shadow_no_act", ResultPolicy.wordKey(res(ResultPolicy.SHADOW_NO_ACT)))
        // A shadow check that could not run is an honest failure.
        val err = res(ResultPolicy.SHADOW_ERROR)
        assertEquals(ResultKind.FAILED, err.kind)
        assertEquals(HandleGlyph.RESULT_FAILED, ResultPolicy.glyph(err))
        // Option results keep their kind-based glyphs.
        assertEquals(HandleGlyph.RESULT_ANSWERED, ResultPolicy.glyph(res("chosen")))
        assertEquals(HandleGlyph.RESULT_EXECUTED, ResultPolicy.glyph(res("executed")))
    }

    @Test fun attachMergesMemoryWithPersistedHistory() {
        val persisted = listOf(
            ResultPolicy.started("a", "A", "executed", "", 1_000),
            ResultPolicy.started("b", "B", "running", "", 2_000),
            ResultPolicy.started("c", "C", "failed", "", 3_000)
        )
        // Recorded in memory before the first attach: a new one, and a newer copy of "c".
        val newer = ResultPolicy.started("d", "D", "timeout", "", 9_000)
        val cNewer = ResultPolicy.completed(ResultPolicy.started("c", "C", "running", "", 3_000), "executed", "", 8_000)
        val merged = ResultPolicy.merge(listOf(newer, cNewer), persisted)
        assertEquals(listOf("d", "c", "b", "a"), merged.map { it.optionId })
        // Memory wins for the same option + tap (never overwritten by the disk copy).
        assertEquals(ResultKind.EXECUTED, merged.first { it.optionId == "c" }.kind)
        // A persisted RUNNING never reported back: interrupted, dismissed, never revives the handle.
        val b = merged.first { it.optionId == "b" }
        assertEquals(ResultKind.FAILED, b.kind)
        assertEquals("interrupted", b.status)
        assertTrue(b.dismissed)
        // Capped, newest first, stable for equal timestamps.
        val many = (1..8).map { ResultPolicy.started("m$it", "M", "executed", "", it * 100L) }
        val capped = ResultPolicy.merge(many.take(4), many.drop(4))
        assertEquals(ResultPolicy.HISTORY, capped.size)
        assertEquals("m8", capped.first().optionId)
        assertEquals(listOf("x1", "x2"), ResultPolicy.merge(
            listOf(ResultPolicy.started("x1", "", "executed", "", 5)), listOf(ResultPolicy.started("x2", "", "executed", "", 5))
        ).map { it.optionId })
        // Nothing in memory: same as loading from disk; nothing anywhere: empty.
        assertEquals(3, ResultPolicy.merge(emptyList(), persisted).size)
        assertTrue(ResultPolicy.merge(emptyList(), emptyList()).isEmpty())
    }

    @Test fun onceFiresExactlyOnce() {
        val o = Once()
        assertFalse(o.done)
        assertTrue(o.fire())   // e.g. Check → Cancel
        assertFalse(o.fire())  // then a reconnect: no second callback
        assertFalse(o.fire())
        assertTrue(o.done)
    }
}
