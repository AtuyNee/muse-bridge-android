package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesTest {
    private val ctx = MsgContext("com.example.game", "sb1", 3, "idle")

    private fun incoming(id: String, type: MsgType = MsgType.QUESTION, deadline: Long? = null, urgent: Boolean = false,
                         options: List<MsgOption> = emptyList(), at: Long = 100) =
        ThreadMsg(id, "th_$id", MsgDir.TO_USER, type, "q $id", options, urgent, at, MsgStatus.DELIVERED_TO_DAEMON, deadline = deadline)

    @Test fun replyRoutesToQuestionThread() {
        var s = MessageLogic.receive(ThreadStore(), incoming("m1"))
        val (s2, r) = MessageLogic.reply(s, "m1", "yes, level 3", null, 200, ctx, "r1")
        s = s2
        assertNotNull(r)
        assertEquals("th_m1", r!!.threadId)
        assertEquals("m1", r.replyToId)
        assertEquals(MsgDir.TO_MUSE, r.dir)
        assertEquals(MsgStatus.QUEUED_LOCALLY, r.status)
        assertEquals(MsgStatus.REPLIED, MessageLogic.find(s, "m1")!!.status)
        val (kind, data) = MessageLogic.wire(s, r)
        assertEquals("msg_reply", kind)
        assertEquals("m1", data["id"])
        assertEquals("r1", data["reply_id"])
        assertEquals("sb1", (data["context"] as Map<*, *>)["storyboard"])
        // second answer refused
        assertNull(MessageLogic.reply(s, "m1", "again", null, 300, ctx, "r2").second)
    }

    @Test fun quickChoiceCarriesPreparedPlan() {
        val s = MessageLogic.receive(ThreadStore(), incoming("m1", MsgType.QUICK_CHOICE,
            options = listOf(MsgOption("Retry"), MsgOption("Skip", "plan_skip_level"))))
        val (s2, r) = MessageLogic.reply(s, "m1", "", 1, 200, ctx, "r1")
        assertEquals("Skip", r!!.text)
        val data = MessageLogic.wire(s2, r).second
        assertEquals(1, data["choice"])
        assertEquals("plan_skip_level", data["plan"])
        assertNull(MessageLogic.reply(s, "m1", "", 5, 200, ctx, "rX").second)
    }

    @Test fun executableOptionReplyCarriesLocalResult() {
        val plan = ActionPlan("p_next", listOf(Action.TapText("Next")), 20_000)
        val q = incoming("m1", MsgType.AFFIRMATION, options = listOf(MsgOption("Next", run = plan), MsgOption("Not now")))
        val s = MessageLogic.receive(ThreadStore(), q.copy(screen = ScreenCondition("com.example.game")))
        assertEquals("com.example.game", MessageLogic.find(s, "m1")!!.screen.pkg)
        val result = mapOf("status" to "executed", "detail" to "", "executed" to 1L) // Long: what the JSON parser yields
        val (s2, r) = MessageLogic.reply(s, "m1", "", 0, 200, ctx, "r1", result)
        val data = MessageLogic.wire(s2, r!!).second
        assertEquals("p_next", data["plan"]) // label falls back to the plan id
        assertEquals(result, data["result"])
        // persisted thread keeps plan + screen; a corrupt stored plan is dropped, not fatal
        val back = MessageLogic.fromMap(Json.parseObject(Json.stringify(MessageLogic.toMap(s2))))
        assertEquals(plan.actions, MessageLogic.find(back, "m1")!!.options[0].run!!.actions)
        assertEquals(result, MessageLogic.find(back, "r1")!!.result)
        val bad = MsgOption.fromAny(mapOf("label" to "Go", "action_plan" to mapOf("actions" to listOf(mapOf("do" to "teleport")))))
        assertEquals("Go", bad!!.label)
        assertNull(bad.run)
    }

    @Test fun reusedIdOfFinishedQuestionIsNotDeduplicatedAway() {
        // Old daemon CLI ids repeated across processes ("m2"): the new question must still show.
        var s = MessageLogic.receive(ThreadStore(), incoming("m2", deadline = 1000))
        s = MessageLogic.expire(s, 1000).first
        val again = incoming("m2", at = 2000).copy(text = "a different question")
        s = MessageLogic.receive(s, again)
        assertEquals(1, MessageLogic.waiting(s).size)
        assertEquals("a different question", MessageLogic.waiting(s)[0].text)
        // A true resend of the same message is still ignored.
        val resent = MessageLogic.receive(s, again.copy(createdAt = 2100))
        assertEquals(s.messages.size, resent.messages.size)
    }

    @Test fun timeoutMeansNoActionAndNoLateAnswer() {
        val s = MessageLogic.receive(ThreadStore(), incoming("m1", deadline = 1000))
        val (s2, gone) = MessageLogic.expire(s, 1000)
        assertEquals(listOf("m1"), gone.map { it.id })
        assertEquals(MsgStatus.TIMED_OUT, MessageLogic.find(s2, "m1")!!.status)
        assertTrue(MessageLogic.waiting(s2).isEmpty())
        // late reply (even a choice) produces nothing to send
        val (s3, r) = MessageLogic.reply(s2, "m1", "go", null, 1200, ctx, "r1")
        assertNull(r)
        assertTrue(MessageLogic.pendingOutgoing(s3).isEmpty())
        // reply after deadline but before a tick also expires instead of answering
        val (s4, r2) = MessageLogic.reply(s, "m1", "go", null, 1500, ctx, "r2")
        assertNull(r2)
        assertEquals(MsgStatus.TIMED_OUT, MessageLogic.find(s4, "m1")!!.status)
        // info never expires
        assertTrue(MessageLogic.expire(MessageLogic.receive(ThreadStore(), incoming("i", MsgType.INFO, deadline = 1)), 99).second.isEmpty())
    }

    @Test fun statusOnlyMovesForwardAndReadNeedsExplicitAck() {
        var s = MessageLogic.compose(ThreadStore(), "do level 4 next", 10, ctx, "u1").first
        assertEquals(MsgStatus.QUEUED_LOCALLY, MessageLogic.find(s, "u1")!!.status)
        s = MessageLogic.ack(s, "u1", read = false)
        assertEquals(MsgStatus.DELIVERED_TO_DAEMON, MessageLogic.find(s, "u1")!!.status)
        s = MessageLogic.ack(s, "u1", read = true)
        assertEquals(MsgStatus.READ_BY_MUSE, MessageLogic.find(s, "u1")!!.status)
        s = MessageLogic.ack(s, "u1", read = false)
        assertEquals(MsgStatus.READ_BY_MUSE, MessageLogic.find(s, "u1")!!.status)
        assertEquals("msg_user", MessageLogic.wire(s, MessageLogic.find(s, "u1")!!).first)
        // acks for incoming or unknown ids change nothing
        val s2 = MessageLogic.receive(s, incoming("m1"))
        assertEquals(s2, MessageLogic.ack(s2, "m1", true))
        assertEquals(s2, MessageLogic.ack(s2, "nope", true))
    }

    @Test fun offlineQueueFlushesInOrderAndSurvivesPersistence() {
        var s = ThreadStore()
        s = MessageLogic.compose(s, "first", 30, ctx, "u1").first
        s = MessageLogic.receive(s, incoming("m1", at = 35))
        s = MessageLogic.compose(s, "second", 40, ctx, "u2").first
        s = MessageLogic.reply(s, "m1", "third", null, 50, ctx, "r3").first
        assertFalse(MessageLogic.compose(s, "   ", 60, ctx, "u4").second != null)
        val restored = MessageLogic.fromMap(Json.parseObject(Json.stringify(MessageLogic.toMap(s))))
        assertEquals(listOf("u1", "u2", "r3"), MessageLogic.pendingOutgoing(restored).map { it.id })
        val acked = MessageLogic.ack(restored, "u1", false)
        assertEquals(listOf("u2", "r3"), MessageLogic.pendingOutgoing(acked).map { it.id })
    }

    @Test fun unreadCountAndDuplicates() {
        var s = MessageLogic.receive(ThreadStore(), incoming("m1"))
        s = MessageLogic.receive(s, incoming("m2", MsgType.INFO))
        s = MessageLogic.receive(s, incoming("m1"))
        assertEquals(2, MessageLogic.unread(s))
        s = MessageLogic.compose(s, "hi", 5, ctx, "u1").first
        assertEquals(2, MessageLogic.unread(s))
        s = MessageLogic.markSeen(s)
        assertEquals(0, MessageLogic.unread(s))
        assertEquals(1, MessageLogic.waiting(s).size)
    }

    @Test fun urgentWaitingFirst() {
        var s = MessageLogic.receive(ThreadStore(), incoming("a", at = 1))
        s = MessageLogic.receive(s, incoming("b", urgent = true, at = 2))
        assertEquals(listOf("b", "a"), MessageLogic.waiting(s).map { it.id })
    }

    @Test fun protocolDecodesMsgSendAndAck() {
        val m = Protocol.decode("""{"type":"msg_send","id":"m9","thread":"t1","msg_type":"choice","text":"Which?","options":["A",{"label":"B","plan":"p"}],"urgent":true,"timeout_s":60}""")
        m as Msg.MsgSend
        assertEquals(MsgType.QUICK_CHOICE, MsgType.fromWire(m.msgType))
        assertEquals(listOf(MsgOption("A"), MsgOption("B", "p")), m.options)
        assertEquals(60, m.timeoutS)
        val a = Protocol.decode("""{"type":"msg_ack","id":"u1","read":true}""") as Msg.MsgAck
        assertTrue(a.read)
        assertEquals(m, Protocol.decode(Protocol.encode(m)))
    }
}
