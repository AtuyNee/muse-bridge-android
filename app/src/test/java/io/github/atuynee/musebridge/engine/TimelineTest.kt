package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineTest {
    private val ok = RecEnv(paused = false, killSwitch = false, fg = FgKind.ALLOWED)
    private val app = "com.example.notes"
    private val box = NRect(0.1, 0.2, 0.3, 0.25)

    private fun rec(now: Long = 0) = RecorderLogic().also { it.start(now) }
    private fun click(t: Long, text: String? = "Open", bounds: NRect? = box, pw: Boolean = false, edit: Boolean = false) =
        RawEvent(TlKind.CLICK, app, t, text, bounds, isPassword = pw, isEditable = edit)

    @Test fun recordsOnlyWhileRecordingWithIncreasingSequence() {
        val r = RecorderLogic()
        assertTrue(r.accept(click(1), ok).isEmpty()) // not started
        r.start(0)
        val a = r.accept(click(10), ok).single()
        val b = r.accept(RawEvent(TlKind.SCROLL, app, 20, dy = 300), ok).single()
        assertEquals(1, a.seq)
        assertEquals(2, b.seq)
        assertEquals("down", b.scrollDir)
        assertEquals("Open", a.text)
        assertEquals(listOf(app), r.appsSeen)
        r.stop()
        assertTrue(r.accept(click(30), ok).isEmpty())
    }

    @Test fun privacyGatesNeverStoreFieldContentsOrPasswords() {
        val r = rec()
        val pw = r.accept(click(1, text = "hunter2", pw = true), ok).single()
        assertNull(pw.text)
        assertEquals("password field", pw.note)
        val field = r.accept(click(2, text = "typed secret", edit = true), ok).single()
        assertNull(field.text)
        assertTrue(r.accept(RawEvent(TlKind.EDIT, app, 3, text = "secret", isPassword = true), ok).isEmpty())
        val edit = r.accept(RawEvent(TlKind.EDIT, app, 4, text = "my text", viewId = "com.example.notes:id/title"), ok).single()
        assertNull(edit.text)
        assertEquals("title", edit.note)
        assertFalse(Json.stringify(edit.toMap()).contains("my text"))
        // long text is clipped
        assertEquals(80, r.accept(click(5, text = "x".repeat(500)), ok).single().text!!.length)
    }

    @Test fun ownAppSystemUiAndKeyboardAreNeverRecorded() {
        val r = rec()
        for (fg in listOf(FgKind.OWN, FgKind.SYSTEM_UI, FgKind.KEYBOARD)) {
            assertTrue(r.accept(click(1), ok.copy(fg = fg)).isEmpty())
        }
        assertEquals(0, r.seq)
    }

    @Test fun leavingTheAllowlistOrPausingMarksOneGap() {
        val r = rec()
        r.accept(click(1), ok)
        val g = r.accept(click(2), ok.copy(fg = FgKind.NOT_ALLOWED)).single()
        assertEquals(TlKind.GAP, g.kind)
        assertEquals("", g.pkg) // the other app's name is not recorded
        assertTrue(r.accept(click(3), ok.copy(fg = FgKind.NOT_ALLOWED)).isEmpty()) // one gap only
        assertEquals(TlKind.CLICK, r.accept(click(4), ok).single().kind) // back: recording again
        assertEquals("paused", r.accept(click(5), ok.copy(paused = true)).single().note)
        val p = r.pause(6, "user")
        assertNotNull(p)
        assertEquals(RecState.PAUSED, r.state)
        assertTrue(r.accept(click(7), ok).isEmpty())
        r.resume()
        assertEquals(RecState.RECORDING, r.state)
    }

    @Test fun snapshotsAreRateLimitedAndDeduplicatedBySignature() {
        val r = rec()
        val s1 = r.snapshot(1_000, app, listOf("Inbox", "Settings", "Inbox"), ok)
        assertNotNull(s1)
        assertEquals(listOf("Inbox", "Settings"), s1!!.texts)
        assertNull(r.snapshot(1_200, app, listOf("Other"), ok)) // < 500 ms
        assertNull(r.snapshot(1_600, app, listOf("Inbox", "Settings"), ok)) // same signature
        assertNotNull(r.snapshot(2_200, app, listOf("Inbox", "Detail"), ok))
        assertNull(r.snapshot(3_000, app, listOf("x"), ok.copy(fg = FgKind.NOT_ALLOWED)))
        assertEquals(RecorderLogic.signature(app, listOf("a", "b")), RecorderLogic.signature(app, listOf("a", "b")))
        assertNotEquals(RecorderLogic.signature(app, listOf("a", "b")), RecorderLogic.signature(app, listOf("ab")))
        assertEquals(r.caps.maxTexts, r.boundTexts((1..100).map { "t$it" }).size)
    }

    @Test fun frameGatesRateLimitCapAndDedupe() {
        val r = RecorderLogic(RecCaps(maxFrames = 2))
        assertEquals(FrameGate.NOT_RECORDING, r.frameGate(0, ok, true, false, true))
        r.start(0)
        assertEquals(FrameGate.DISABLED, r.frameGate(0, ok, false, false, true))
        assertEquals(FrameGate.PASSWORD, r.frameGate(0, ok, true, true, true))
        assertEquals(FrameGate.PAUSED, r.frameGate(0, ok.copy(paused = true), true, false, true))
        assertEquals(FrameGate.NOT_ALLOWED, r.frameGate(0, ok.copy(fg = FgKind.SYSTEM_UI), true, false, true))
        assertEquals(FrameGate.UNSUPPORTED, r.frameGate(0, ok, true, false, false))
        assertEquals(FrameGate.OK, r.frameGate(0, ok, true, false, true))
        r.frameAttempted(0)
        assertEquals(FrameGate.RATE_LIMITED, r.frameGate(1_000, ok, true, false, true))
        assertNotNull(r.acceptFrame(1_500, app, 0L, "f1.jpg"))
        assertNull(r.acceptFrame(3_000, app, 0b111L, "f2.jpg")) // 3 bits apart: near-duplicate
        assertNotNull(r.acceptFrame(4_500, app, -1L, "f3.jpg"))
        assertEquals(FrameGate.CAP_REACHED, r.frameGate(9_000, ok, true, false, true))
        assertNull(r.acceptFrame(9_000, app, 0x0F0F0F0FL, "f4.jpg"))
    }

    @Test fun dHashAndHamming() {
        val flat = IntArray(72) { 100 }
        assertEquals(0L, RecorderLogic.dHash(flat))
        val ramp = IntArray(72) { i -> 255 - (i % 9) * 20 } // each pixel brighter than its right neighbour
        assertEquals(-1L, RecorderLogic.dHash(ramp))
        assertEquals(64, RecorderLogic.hamming(0L, -1L))
    }

    @Test fun capsStopTheRecording() {
        val r = RecorderLogic(RecCaps(maxEvents = 2, maxDurationMs = 10_000))
        r.start(0)
        assertNull(r.overCaps(1))
        r.accept(click(1), ok); r.accept(click(2), ok)
        assertEquals("max_events", r.overCaps(3))
        assertTrue(r.accept(click(3), ok).isEmpty())
        val d = RecorderLogic(RecCaps(maxDurationMs = 10_000)).also { it.start(0) }
        assertEquals("max_duration", d.overCaps(10_000))
    }

    private fun sample(): List<TlEvent> = listOf(
        TlEvent(1, 0, app, TlKind.WINDOW, "Inbox"),
        TlEvent(2, 10, app, TlKind.FRAME, file = "f2.jpg", sig = "0"),
        TlEvent(3, 20, app, TlKind.CLICK, "Compose", box),
        TlEvent(4, 30, app, TlKind.EDIT, note = "title"),
        TlEvent(5, 40, app, TlKind.CLICK, null, box, note = "text field"),
        TlEvent(6, 50, app, TlKind.SCROLL, dy = 200),
        TlEvent(7, 60, "", TlKind.GAP, note = "outside_allowlist"),
        TlEvent(8, 70, app, TlKind.CLICK, "Send", NRect(0.8, 0.9, 0.95, 0.95))
    )

    @Test fun rangeConversionKeepsOnlyTextGatedTapsActive() {
        val drafts = TimelineConvert.toDrafts(TimelineConvert.range(sample(), 8, 2))
        assertEquals(listOf(3, 4, 5, 6, 8), drafts.map { it.seq })
        assertEquals(Instruction.TAP_CENTER, drafts[0].instruction)
        assertEquals("f2.jpg", drafts[0].frameFile)
        assertTrue(drafts.drop(1).dropLast(1).all { it.instruction == Instruction.NEVER_TAP })
        val step = TimelineConvert.toStep(drafts[0], "s1", 0, "s1_frame.jpg")
        assertEquals(Action.Tap(box.centerX, box.centerY), step.plannedAction())
        assertEquals(listOf<WaitCondition>(WaitCondition.TextVisible("Compose")), step.pre)
        assertEquals("Compose", step.text)
        val guard = TimelineConvert.toStep(drafts[1], "s2", 0, null)
        assertNull(guard.plannedAction()) // never taps
        assertTrue(guard.note!!.contains("not recorded"))
        val segs = TimelineConvert.segments(sample())
        assertEquals(listOf(app, "—", app), segs.map { it.first })
    }

    @Test fun repeatPlanAndOptionFromRecordedTaps() {
        val p = TimelineConvert.repeatPlan(sample(), "p1")!!
        assertEquals(listOf(
            Action.WaitFor(WaitCondition.TextVisible("Compose"), TimelineConvert.REPEAT_WAIT_MS), Action.TapText("Compose"),
            Action.WaitFor(WaitCondition.TextVisible("Send"), TimelineConvert.REPEAT_WAIT_MS), Action.TapText("Send")
        ), p.actions)
        val o = TimelineConvert.repeatOption(sample(), "r1", "Repeat?", "Repeat", 1_000)!!
        assertEquals(OptionSource.LOCAL, o.source)
        assertEquals(ScreenCondition(app, "Compose"), o.screen)
        assertEquals(1_000 + OptionLogic.LOCAL_TTL_MS, o.expiresAt)
        assertNull(TimelineConvert.repeatPlan(sample().filter { it.kind != TlKind.CLICK }, "p2"))
        val sum = TimelineConvert.summary(Recording("r", "Rec", 0, 70), sample())
        assertEquals(listOf("Compose", "Send"), sum["taps"])
        assertEquals(listOf(app), sum["apps"])
    }

    @Test fun eventRoundTripAndRecordingMeta() {
        for (e in sample()) assertEquals(e, TlEvent.fromMap(Json.parseObject(Json.stringify(e.toMap()))))
        val r = Recording("r1", "Rec", 5, 9, 3, 1, listOf(app), localFrames = true, converted = false, stopReason = "user")
        assertEquals(r, Recording.fromMap(Json.parseObject(Json.stringify(r.toMap()))))
    }

    @Test fun batchQueueSendsInOrderMarksDoneOnlyOnAckAndDedupes() {
        val events = (1..450).map { TlEvent(it, it.toLong(), app, TlKind.CLICK, "t$it") }
        val batches = BatchQueueLogic.split("rec1", events, includeFrames = false, now = 100)
        assertEquals(3, batches.size)
        assertEquals(listOf(1 to 200, 201 to 400, 401 to 450), batches.map { it.fromSeq to it.toSeq })
        assertEquals("rec1_1_200", batches[0].id)
        var q = BatchQueueLogic.enqueue(emptyList(), batches)
        q = BatchQueueLogic.enqueue(q, BatchQueueLogic.split("rec1", events, false, 999)) // same content again
        assertEquals(3, q.size)
        assertEquals(batches.map { it.id }, BatchQueueLogic.toSend(q).map { it.id })
        q = BatchQueueLogic.markSent(q, "rec1_1_200")
        assertEquals(BatchStatus.SENT, q[0].status)
        assertEquals(3, BatchQueueLogic.toSend(q).size) // sent but unacked is still pending
        q = BatchQueueLogic.ack(q, "rec1_1_200")
        q = BatchQueueLogic.markSent(q, "rec1_1_200") // late duplicate send never downgrades
        assertEquals(BatchStatus.ACKED, q[0].status)
        q = BatchQueueLogic.markSent(q, "rec1_201_400")
        q = BatchQueueLogic.onDisconnect(q)
        assertEquals(BatchStatus.QUEUED, q[1].status)
        assertEquals(mapOf(BatchStatus.QUEUED to 2, BatchStatus.SENT to 0, BatchStatus.ACKED to 1), BatchQueueLogic.counts(q))
        assertEquals(q, q.map { TlBatch.fromMap(Json.parseObject(Json.stringify(it.toMap()))) })
        assertNotEquals(BatchQueueLogic.batchId("r", 1, 2, true), BatchQueueLogic.batchId("r", 1, 2, false))
    }

    @Test fun payloadHasNoImageBytesUnlessFramesWereChosen() {
        val rec = Recording("r", "Rec", 0)
        val ev = sample()
        val noFrames = BatchQueueLogic.split("r", ev, false, 0).single()
        val p = BatchQueueLogic.payload(noFrames, rec, ev, frames = mapOf(2 to "AAAA"))
        assertFalse(p.containsKey("frames"))
        assertFalse(Json.stringify(p).contains("f2.jpg"))
        val withFrames = BatchQueueLogic.split("r", ev, true, 0).single()
        val p2 = BatchQueueLogic.payload(withFrames, rec, ev, frames = mapOf(2 to "AAAA"))
        assertEquals(1, (p2["frames"] as List<*>).size)
        assertEquals("r_1_8_f", p2["batch"])
    }

    @Test fun pruneKeepsPendingAndRecentAcked() {
        val q = (1..60).map { TlBatch("b$it", "r", it, it, it.toLong(), false, BatchStatus.ACKED) } + TlBatch("p", "r", 99, 99, 0, false)
        val pruned = BatchQueueLogic.prune(q)
        assertEquals(BatchQueueLogic.KEEP_ACKED + 1, pruned.size)
        assertTrue(pruned.any { it.id == "p" })
        assertFalse(pruned.any { it.id == "b1" })
    }
}
