package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProtocolTest {
    @Test
    fun proofMatchesKnownHmacVector() {
        // RFC 4231 test case 2: key "Jefe", data "what do ya want for nothing?"
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            Protocol.proof("Jefe", "what do ya want for nothing?")
        )
        assertNotEquals(Protocol.proof("change-me", "n1"), Protocol.proof("change-me", "n2"))
        assertEquals(32, Protocol.newNonce().length)
    }

    @Test
    fun everyMessageRoundTrips() {
        val plan = ActionPlan("p1", listOf(Action.Tap(0.5, 0.25), Action.Swipe(0.5, 0.8, 0.5, 0.2, 250), Action.Back,
            Action.SetText("hello", "Search"), Action.TapText("OK"), Action.LaunchApp("com.example.app"), Action.WaitFor(WaitCondition.TextVisible("Done"), 3000)), 8000)
        val msgs: List<Msg> = listOf(
            Msg.Challenge("abc"), Msg.HelloOk("s1"), Msg.AuthError("bad proof"), Msg.Ping("1"),
            Msg.RequestState("2"), Msg.ActionCmd(plan),
            Msg.Affirm("a1", "Continue?", listOf(AffirmOption("Yes", plan), AffirmOption("No", null)), 12_000),
            Msg.GraphPatch("g1", "sb1", listOf(PatchOp.SetThreshold("s1", 0.8)), "stricter"),
            Msg.Pause("user"), Msg.Resume, Msg.Stop("done"),
            Msg.Hello("phone", "0.1.0", "ff", 1, listOf("layout", "gestures")),
            Msg.State("2", "com.example.app", mapOf("c" to "FrameLayout"), paused = false, allowed = true),
            Msg.Event("window_changed", mapOf("package" to "com.example.app")),
            Msg.ActionResult("p1", "ok", "", 6), Msg.AffirmResult("a1", 0, "Yes", "executed", ""),
            Msg.AffirmResult("a2", null, null, "timeout", "no action"),
            Msg.GraphPatchResult("g1", "applied", 3, ""), Msg.Pong("1"),
            Msg.Status(false, true, true, 2, true), Msg.Error("bad_message", "x"),
            Msg.Chat("c1", "make step 2 stricter", "user", mapOf("storyboard" to "sb1")),
            Msg.InstallPackage("i1", "https://github.com/example-org/demo-pkg", null, "ab".repeat(32), "demo"),
            Msg.InstallPackage("i2", null, "UEsDBA==", null, ""),
            Msg.ListModes("l1"), Msg.RunMode("r1", "sb1", 50), Msg.StopMode("r1"),
            Msg.InstallResult("i1", "installed", "Demo", "1.0.0", listOf(mapOf("id" to "pk0", "name" to "Daily")), listOf("WARN: x"), ""),
            Msg.Modes("l1", listOf(mapOf("id" to "sb1", "name" to "Daily", "steps" to 3L))),
            Msg.RunResult("r1", "sb1", "done", 4, "")
        )
        for (m in msgs) {
            val line = Protocol.encode(m)
            assertTrue("no newline inside a frame", !line.contains('\n'))
            val back = Protocol.decode(line, nowMs = 0)
            assertEquals(m, back)
        }
    }

    @Test
    fun decodesDaemonStyleJson() {
        val line = """{"type":"affirm","id":"a9","question":"Open settings?","timeout_ms":5000,
            "options":[{"label":"Open","plan":{"id":"p","ttl_ms":20000,"actions":[{"do":"tap_text","text":"Settings"}]}},{"label":"Skip"}]}"""
            .replace("\n", "")
        val m = Protocol.decode(line, nowMs = 1000) as Msg.Affirm
        assertEquals(2, m.options.size)
        assertEquals(Action.TapText("Settings"), m.options[0].plan!!.actions[0])
        assertEquals(1000, m.options[0].plan!!.receivedAtMs)
        assertNull(m.options[1].plan)
    }

    @Test
    fun rejectsBadMessages() {
        val bad = listOf(
            "not json",
            """{"type":"nope"}""",
            """{"type":"action","plan":{"actions":[{"do":"tap","x":2,"y":0.5}]}}""",
            """{"type":"action","plan":{"actions":[{"do":"teleport"}]}}""",
            """{"type":"affirm","id":"a","question":"q","options":[]}""",
            """{"type":"challenge","nonce":""}""",
            """{"type":"install_package","id":"i"}""",
            """{"type":"run_mode","id":"r"}""",
            """{"type":"action","plan":{"actions":[{"do":"launch_app","package":"not a package"}]}}"""
        )
        for (b in bad) {
            try {
                Protocol.decode(b)
                fail("accepted: $b")
            } catch (e: IllegalArgumentException) { /* expected */ }
        }
    }
}
