package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OptionsTest {
    private val plan = ActionPlan("p", listOf(Action.TapText("Next"), Action.Back), 15_000)
    private fun opt(expires: Long? = 10_000, screen: ScreenCondition = ScreenCondition("com.example.notes", "Inbox"),
                    risk: String = "navigation", id: String = "o1", created: Long = 0, urgent: Boolean = false) =
        ReadyOption(id, OptionSource.MUSE, "Open the next item?",
            listOf(ReadyChoice("Next", plan, risk), ReadyChoice("Not now", null)), screen, created, expires, urgent)

    private fun env(now: Long = 1_000, a11y: Boolean = true, paused: Boolean = false, kill: Boolean = false,
                    fg: String = "com.example.notes", allowed: Boolean = true, texts: List<String>? = listOf("Inbox (3)", "Settings")) =
        OptionEnv(now, a11y, paused, kill, fg, allowed, texts)

    @Test fun okOnlyWhenEveryGateHolds() {
        assertEquals(OptionCheck.OK, OptionLogic.check(opt(), 0, env()))
        assertEquals(OptionCheck.EXPIRED, OptionLogic.check(opt(), 0, env(now = 10_000)))
        assertEquals(OptionCheck.KILL_SWITCH, OptionLogic.check(opt(), 0, env(kill = true, paused = true)))
        assertEquals(OptionCheck.PAUSED, OptionLogic.check(opt(), 0, env(paused = true)))
        assertEquals(OptionCheck.NO_ACCESSIBILITY, OptionLogic.check(opt(), 0, env(a11y = false)))
        assertEquals(OptionCheck.NOT_ALLOWED, OptionLogic.check(opt(), 0, env(allowed = false)))
        assertEquals(OptionCheck.BAD_CHOICE, OptionLogic.check(opt(), 7, env()))
    }

    @Test fun screenChangedMeansNoAction() {
        assertEquals(OptionCheck.SCREEN_CHANGED, OptionLogic.check(opt(), 0, env(fg = "com.example.other")))
        assertEquals(OptionCheck.SCREEN_CHANGED, OptionLogic.check(opt(), 0, env(texts = listOf("Settings"))))
        // unreadable screen never satisfies a text condition
        assertEquals(OptionCheck.SCREEN_CHANGED, OptionLogic.check(opt(), 0, env(texts = null)))
        // case-insensitive contains
        assertTrue(OptionLogic.screenMatches(ScreenCondition(null, "inbox"), "x", listOf("INBOX")))
        assertTrue(OptionLogic.screenMatches(ScreenCondition(), "x", null))
        assertTrue(OptionLogic.check(opt(), 0, env(fg = "com.example.other")).retryable)
        assertFalse(OptionCheck.EXPIRED.retryable)
    }

    @Test fun answerOnlyChoiceRunsNothingAndNeedsNoScreen() {
        assertEquals(OptionCheck.OK, OptionLogic.check(opt(), 1, env(paused = true, allowed = false, fg = "other")))
        assertFalse(opt().choices[1].runs)
        assertEquals(OptionCheck.EXPIRED, OptionLogic.check(opt(), 1, env(now = 20_000)))
    }

    @Test fun timeoutIsNoActionAndPruned() {
        val (keep, gone) = OptionLogic.prune(listOf(opt(id = "a", expires = 500), opt(id = "b", expires = null)), 1_000)
        assertEquals(listOf("b"), keep.map { it.id })
        assertEquals(listOf("a"), gone.map { it.id })
        assertEquals(9L, OptionLogic.secondsLeft(opt(), 1_000))
        assertEquals(0.9, OptionLogic.fractionLeft(opt(), 1_000)!!, 1e-9)
        assertNull(OptionLogic.secondsLeft(opt(expires = null), 1_000))
    }

    @Test fun riskyChoicesNeedAHold() {
        val c = ReadyChoice("Pay", plan, "payment")
        assertEquals(600L, c.holdMs)
        assertFalse(OptionLogic.holdSatisfied(c, 0, 599))
        assertTrue(OptionLogic.holdSatisfied(c, 0, 600))
        assertTrue(OptionLogic.holdSatisfied(ReadyChoice("Go", plan), 0, 0))
        assertEquals("navigation", OptionLogic.normRisk("bogus"))
        assertEquals("account", OptionLogic.normRisk("ACCOUNT"))
    }

    @Test fun relevantFiltersByAppOrdersUrgentFirstAndCapsAtThree() {
        val list = listOf(
            opt(id = "old", created = 1), opt(id = "new", created = 5), opt(id = "urgent", created = 0, urgent = true),
            opt(id = "otherApp", screen = ScreenCondition("com.example.other")), opt(id = "any", created = 3, screen = ScreenCondition()),
            opt(id = "expired", expires = 10)
        )
        val r = OptionLogic.relevant(list, "com.example.notes", 100, dismissed = setOf("old"))
        assertEquals(listOf("urgent", "new", "any"), r.map { it.id })
    }

    @Test fun planIsFreshAtTapTime() {
        val p = OptionLogic.planForRun(plan.copy(receivedAtMs = 0), 50_000)
        assertFalse(p.isExpired(50_000 + 14_000))
        assertEquals(plan.actions, p.actions)
    }

    @Test fun builtFromMessageAndAffirmAndRoundTrips() {
        val m = ThreadMsg("m1", "t1", MsgDir.TO_USER, MsgType.AFFIRMATION, "Next item?",
            listOf(MsgOption("Next", run = plan, risk = "normal"), MsgOption("Skip")), urgent = true, createdAt = 10,
            status = MsgStatus.DELIVERED_TO_DAEMON, deadline = 20_010, screen = ScreenCondition("com.example.notes"))
        val o = OptionLogic.fromMessage(m)!!
        assertEquals(OptionSource.MUSE, o.source)
        assertTrue(o.choices[0].runs)
        assertFalse(o.choices[1].runs)
        assertEquals(20_010L, o.expiresAt)
        assertEquals("com.example.notes", o.screen.pkg)
        assertNull(OptionLogic.fromMessage(m.copy(status = MsgStatus.REPLIED)))
        val a = OptionLogic.fromAffirm("a1", "Scroll?", listOf(AffirmOption("Down", plan, "risky")), 15_000, 100)
        assertEquals(15_100L, a.expiresAt)
        assertEquals(600L, a.choices[0].holdMs)
        val back = ReadyOption.fromMap(Json.parseObject(Json.stringify(o.toMap())))
        assertNotNull(back)
        assertEquals(o.copy(choices = o.choices.map { it.copy(plan = it.plan?.copy(receivedAtMs = 0)) }), back)
    }
}
