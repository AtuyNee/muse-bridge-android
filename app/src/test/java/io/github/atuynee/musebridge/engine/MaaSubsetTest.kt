package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Wider MaaFramework subset: ColorMatch HSV / grey, MultiSwipe and the extra key codes.
 * Synthetic pipelines and frames only.
 */
class MaaSubsetTest {
    private val red = 0xFFE01010.toInt()        // HSV (0, 237, 224)
    private val blue = 0xFF1010E0.toInt()       // HSV (120, 237, 224)
    private val grey = 0xFF808080.toInt()       // HSV (0, 0, 128), grey 128
    private val white = 0xFFFFFFFF.toInt()
    private val magentaRed = 0xFFFF0028.toInt() // hue 350.6° → 175
    private val orange = 0xFFFFAA00.toInt()     // hue 40° → 20

    private fun importNode(json: String): MaaImportResult {
        val nodes = MaaImporter.parsePipelines(mapOf("p.json" to """{"N":$json}"""), mutableListOf())
        return MaaImporter.import(nodes, listOf(PackageEntry("N", "N")), 1280 to 720, { null }, 0)
    }

    private fun step(r: MaaImportResult) = r.modes.single().graph.steps.single()

    private fun cond(json: String) = step(importNode(json)).pre.single() as WaitCondition.ColorMatch

    private fun frame(color: Int, x: Int = 10, y: Int = 10, w: Int = 4, h: Int = 4, bg: Int = grey): Raster {
        val px = IntArray(128 * 72) { bg }
        for (yy in y until y + h) for (xx in x until x + w) px[yy * 128 + xx] = color
        return Raster(128, 72, px)
    }

    private fun unpack(v: Int) = listOf((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)

    private fun assertUnsupported(json: String, reason: String) {
        val r = importNode(json)
        val s = step(r)
        assertEquals(json, 1, r.unsupported)
        assertEquals(json, Instruction.ASK_USER, s.instruction)
        assertNull(json, s.plannedAction())
        assertTrue("$json → ${s.note}", s.note!!.startsWith("UNSUPPORTED") && s.note!!.contains(reason))
        assertTrue(json, r.modes.single().graph.report.any { it.startsWith("UNSUPPORTED [N]") && it.contains(reason) })
    }

    // --- HSV -----------------------------------------------------------------------------------

    @Test
    fun hsvConversionUsesOpenCvScale() {
        assertEquals(listOf(0, 255, 255), unpack(ColorMethod.hsv(255, 0, 0)))
        assertEquals(listOf(60, 255, 255), unpack(ColorMethod.hsv(0, 255, 0)))
        assertEquals(listOf(120, 255, 255), unpack(ColorMethod.hsv(0, 0, 255)))
        assertEquals(listOf(0, 0, 255), unpack(ColorMethod.hsv(255, 255, 255)))
        assertEquals(listOf(0, 0, 0), unpack(ColorMethod.hsv(0, 0, 0)))
        assertEquals(listOf(0, 128, 128), unpack(ColorMethod.hsv(128, 64, 64)))
        assertEquals(listOf(175, 255, 255), unpack(ColorMethod.hsv(255, 0, 40)))
        // 359.8° rounds to 180 and wraps to 0 (8-bit hue never exceeds 179)
        assertEquals(0, unpack(ColorMethod.hsv(255, 0, 1))[0])
        assertEquals(listOf(0, 237, 224), unpack(ColorMethod.HSV.convert(red)))
    }

    @Test
    fun hsvRangesImportAndMatch() {
        val r = importNode("""{"recognition":{"type":"ColorMatch","param":{"method":40,
            "lower":[[0,100,100],[170,100,100]],"upper":[[10,255,255],[179,255,255]]}},"action":"Click"}""")
        assertEquals(0, r.unsupported)
        val c = step(r).pre.single() as WaitCondition.ColorMatch
        assertEquals(ColorMethod.HSV, c.method)
        assertEquals(listOf(ColorRange(listOf(0, 100, 100), listOf(10, 255, 255), ColorMethod.HSV),
            ColorRange(listOf(170, 100, 100), listOf(179, 255, 255), ColorMethod.HSV)), c.ranges)
        assertEquals(true, c.evaluate(frame(red)))
        assertEquals(true, c.evaluate(frame(magentaRed)))
        assertEquals(false, c.evaluate(frame(blue)))
        assertEquals(false, c.evaluate(Raster.solid(128, 72, grey)))   // saturation 0
        assertTrue(r.modes.single().graph.report.any { it.contains("HSV is computed from the downscaled") })
        // string form, as some tools write it
        assertEquals(c, cond("""{"recognition":"ColorMatch","method":"hsv","lower":[[0,100,100],[170,100,100]],"upper":[[10,255,255],[179,255,255]],"action":"Click"}"""))
    }

    @Test
    fun hsvHueWrapsAroundRed() {
        val r = importNode("""{"recognition":"ColorMatch","method":40,"lower":[170,100,100],"upper":[10,255,255]}""")
        assertEquals(0, r.unsupported)
        assertTrue(r.notes.any { it.level == ReportLevel.WARN && it.message.contains("wraps through red") })
        val c = step(r).pre.single() as WaitCondition.ColorMatch
        assertTrue(c.ranges.single().wrapsHue)
        assertEquals(true, c.evaluate(frame(red)))          // hue 0
        assertEquals(true, c.evaluate(frame(magentaRed)))   // hue 175
        assertEquals(false, c.evaluate(frame(orange)))      // hue 20
        assertEquals(false, c.evaluate(frame(blue)))        // hue 120
        // non-wrapping range: lower ≤ upper as usual
        val plain = ColorRange(listOf(100, 100, 100), listOf(130, 255, 255), ColorMethod.HSV)
        assertFalse(plain.wrapsHue)
        assertTrue(plain.contains(blue))
        assertFalse(plain.contains(red))
        // only hue may wrap; S/V and RGB channels still need lower ≤ upper
        assertThrows { ColorRange(listOf(0, 200, 0), listOf(10, 100, 255), ColorMethod.HSV) }
        assertThrows { ColorRange(listOf(200, 0, 0), listOf(100, 255, 255)) }
    }

    // --- grey ----------------------------------------------------------------------------------

    @Test
    fun greyRangesImportAndMatch() {
        assertEquals(255, unpack(ColorMethod.GRAY.convert(white))[0])
        assertEquals(128, unpack(ColorMethod.GRAY.convert(grey))[0])
        assertEquals(78, unpack(ColorMethod.GRAY.convert(red))[0])   // round(0.299·224 + 0.587·16 + 0.114·16)
        val r = importNode("""{"recognition":"ColorMatch","method":6,"lower":[200],"upper":[255],"count":100}""")
        assertEquals(0, r.unsupported)
        val c = step(r).pre.single() as WaitCondition.ColorMatch
        assertEquals(ColorMethod.GRAY, c.method)
        assertEquals(listOf(ColorRange(listOf(200), listOf(255), ColorMethod.GRAY)), c.ranges)
        assertEquals(true, c.evaluate(frame(white, w = 1, h = 1)))
        assertEquals(false, c.evaluate(frame(red)))
        assertEquals(false, c.evaluate(Raster.solid(128, 72, grey)))
        // nested ranges and the name form
        val two = cond("""{"recognition":"ColorMatch","method":"GREY","lower":[[0],[250]],"upper":[[90],[255]]}""")
        assertEquals(2, two.ranges.size)
        assertEquals(true, two.evaluate(frame(red, bg = 0xFFA0A0A0.toInt())))   // red's grey 78 is in 0..90
        assertEquals(false, two.evaluate(Raster.solid(128, 72, 0xFFA0A0A0.toInt())))
    }

    @Test
    fun malformedHsvAndGreyAreUnsupported() {
        assertUnsupported("""{"recognition":"ColorMatch","method":40,"lower":[0,0],"upper":[10,255,255]}""", "lower must be [h,s,v]")
        assertUnsupported("""{"recognition":"ColorMatch","method":6,"lower":[10,20,30],"upper":[200]}""", "lower must be [v]")
        assertUnsupported("""{"recognition":"ColorMatch","method":6,"lower":[10],"upper":"white"}""", "upper must be [v]")
        assertUnsupported("""{"recognition":"ColorMatch","method":40,"lower":[0,0,0],"upper":[10,300,255]}""", "0..255")
        assertUnsupported("""{"recognition":"ColorMatch","method":40,"lower":[0,200,0],"upper":[10,100,255]}""", "lower must not exceed upper")
        assertUnsupported("""{"recognition":"ColorMatch","method":6,"lower":[200],"upper":[100]}""", "lower must not exceed upper")
        assertUnsupported("""{"recognition":"ColorMatch","method":"LAB","lower":[0,0,0],"upper":[1,1,1]}""", "method LAB")
        assertUnsupported("""{"recognition":"ColorMatch","method":66,"lower":[0,0,0],"upper":[1,1,1]}""", "method 66")
        assertUnsupported("""{"recognition":"ColorMatch","method":true,"lower":[0,0,0],"upper":[1,1,1]}""", "method true")
        assertEquals(ColorMethod.RGB, MaaImporter.colorMethod(null))
        assertEquals(ColorMethod.RGB, MaaImporter.colorMethod(4))
        assertEquals(ColorMethod.HSV, MaaImporter.colorMethod(40.0))
        assertEquals(ColorMethod.GRAY, MaaImporter.colorMethod(" gray "))
        assertNull(MaaImporter.colorMethod(0))
        assertNull(MaaImporter.colorMethod(2))
    }

    @Test
    fun colourMethodSerializesBackwardCompatibly() {
        val rgb = cond("""{"recognition":"ColorMatch","lower":[200,0,0],"upper":[255,60,60]}""")
        assertFalse("RGB conditions serialize as before", rgb.toJson().containsKey("method"))
        val hsv = cond("""{"recognition":"ColorMatch","method":40,"lower":[170,100,100],"upper":[10,255,255]}""")
        assertEquals("hsv", hsv.toJson()["method"])
        assertEquals(hsv, WaitCondition.fromJson(Json.parseObject(Json.stringify(hsv.toJson()))))
        val gray = cond("""{"recognition":"ColorMatch","method":6,"lower":[[0],[250]],"upper":[[90],[255]]}""")
        assertEquals(listOf(listOf(0, 90), listOf(250, 255)), gray.toJson()["ranges"])
        assertEquals(gray, WaitCondition.fromJson(Json.parseObject(Json.stringify(gray.toJson()))))
        // a condition written before methods existed still reads as RGB
        val old = WaitCondition.fromJson(Json.parseObject("""{"cond":"color_match","ranges":[[200,0,0,255,60,60]],"min_fraction":0.001}""")) as WaitCondition.ColorMatch
        assertEquals(ColorMethod.RGB, old.method)
        assertThrows { WaitCondition.fromJson(Json.parseObject("""{"cond":"color_match","method":"lab","ranges":[[0,0,0,1,1,1]]}""")) }
        assertThrows { WaitCondition.fromJson(Json.parseObject("""{"cond":"color_match","method":"gray","ranges":[[0,0,0,1,1,1]]}""")) }
        assertThrows {
            WaitCondition.ColorMatch(NRect.FULL, listOf(ColorRange(listOf(0, 0, 0), listOf(1, 1, 1)), ColorRange(listOf(0), listOf(1), ColorMethod.GRAY)), 0.0)
        }
    }

    @Test
    fun runnerSandboxAndDaemonWaitShareTheEngine() {
        val c = cond("""{"recognition":"ColorMatch","method":40,"lower":[170,100,100],"upper":[10,255,255]}""")
        val hit = frame(red)
        // runner / step-by-step: ConditionTracker
        assertEquals(WaitStatus.SATISFIED, ConditionTracker(listOf(c), 0, 1000).update(Observation(0, frame = hit)))
        assertEquals(WaitStatus.WAITING, ConditionTracker(listOf(c), 0, 1000).update(Observation(0, frame = frame(blue))))
        // shadow mode
        val check = ShadowPlan.evaluate(c, hit)
        assertTrue(check.matched)
        assertEquals(16, check.pixels)
        assertFalse(ShadowPlan.evaluate(c, frame(orange)).matched)
        // daemon wait action: same condition from JSON, same tracker
        val wait = Action.fromJson(Json.parseObject(
            """{"do":"wait","until":{"cond":"color_match","method":"gray","roi":[0,0,0.5,0.5],"ranges":[[250,255]],"min_fraction":0.0001},"timeout_ms":1000}"""
        )) as Action.WaitFor
        val gc = wait.condition as WaitCondition.ColorMatch
        assertEquals(ColorMethod.GRAY, gc.method)
        assertEquals(WaitStatus.SATISFIED, ConditionTracker(listOf(gc), 0, 1000).update(Observation(0, frame = frame(white))))
        assertEquals(WaitStatus.WAITING, ConditionTracker(listOf(gc), 0, 1000).update(Observation(0, frame = frame(white, x = 100, y = 60))))
        assertTrue(WaitCondition.needsFrame(listOf(gc)))
    }

    // --- MultiSwipe ----------------------------------------------------------------------------

    @Test
    fun multiSwipeImportsAsOneGesture() {
        val r = importNode("""{"action":{"type":"MultiSwipe","param":{"swipes":[
            {"begin":[100,100,10,10],"end":[300,100,10,10],"duration":300},
            {"starting":500,"begin":[600,600,10,10],"begin_offset":[10,-10,0,0],"end":[600,200,10,10]}
        ]}}}""")
        assertEquals(0, r.unsupported)
        val s = step(r)
        assertEquals(Instruction.SWIPE, s.instruction)
        val ms = s.plannedAction() as Action.MultiSwipe
        assertEquals(2, ms.strokes.size)
        val a = ms.strokes[0]
        assertEquals(105.0 / 1280, a.x1, 1e-9)
        assertEquals(105.0 / 720, a.y1, 1e-9)
        assertEquals(305.0 / 1280, a.x2, 1e-9)
        assertEquals(0L, a.startMs)
        assertEquals(300L, a.durationMs)
        val b = ms.strokes[1]
        assertEquals(615.0 / 1280, b.x1, 1e-9)   // begin_offset applied
        assertEquals(595.0 / 720, b.y1, 1e-9)
        assertEquals(205.0 / 720, b.y2, 1e-9)
        assertEquals(500L, b.startMs)
        assertEquals(200L, b.durationMs)          // MaaFramework default duration
        assertEquals(700L, ms.totalMs)
        assertEquals(listOf(WaitCondition.FrameStable()), s.post)
        assertFalse("sequential strokes do not overlap", r.modes.single().graph.report.any { it.contains("overlap") })
    }

    @Test
    fun multiSwipeDefaultsAndWarnings() {
        // flat v1 style; no `starting` → simultaneous (multi-finger); begin defaults to the node box
        val r = importNode("""{"roi":[0,0,640,720],"action":"MultiSwipe","swipes":[
            {"end":[640,360,1,1],"end_hold":300},
            {"begin":[1000,360,1,1],"end":[700,360,1,1],"contact":1}
        ]}""")
        assertEquals(0, r.unsupported)
        val ms = step(r).plannedAction() as Action.MultiSwipe
        assertEquals(0.25, ms.strokes[0].x1, 1e-9)
        assertEquals(0.5, ms.strokes[0].y1, 1e-9)
        assertTrue(ms.strokes.all { it.startMs == 0L })
        assertTrue(r.notes.any { it.level == ReportLevel.WARN && it.message.contains("end_hold ignored") })
        assertTrue(r.modes.single().graph.report.any { it.contains("overlap in time") })
    }

    @Test
    fun malformedMultiSwipeIsUnsupported() {
        val stroke = """{"begin":[0,0,1,1],"end":[10,10,1,1]}"""
        assertUnsupported("""{"action":"MultiSwipe"}""", "non-empty swipes")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[]}""", "non-empty swipes")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[$stroke, 5]}""", "swipe 2 is not an object")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[{"begin":[0,0,1,1]}]}""", "without a fixed end")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[{"begin":[0,0,1,1],"end":"Other"}]}""", "without a fixed end")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[{"begin":[0,0,1,1],"end":[[1,2],[3,4]]}]}""", "several points")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[{"begin":[0,0,1,1],"end":[10,10,1,1],"only_hover":true}]}""", "only_hover")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[{"begin":[0,0,1,1],"end":[10,10,1,1],"starting":-5}]}""", "starting")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[{"begin":[0,0,1,1],"end":[10,10,1,1],"duration":"fast"}]}""", "duration")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[{"begin":[0,0,1,1],"end":[10,10,1,1],"starting":9900,"duration":200}]}""", "10000ms")
        assertUnsupported("""{"action":"MultiSwipe","swipes":[${List(11) { stroke }.joinToString(",")}]}""", "11 swipes")
    }

    @Test
    fun multiSwipeExecutionModel() {
        val ms = Action.MultiSwipe(listOf(
            SwipeStroke(0.1, 0.5, 0.4, 0.5, 0, 300),
            SwipeStroke(0.9, 0.5, 0.6, 0.5, 100, 300)
        ))
        assertEquals(400L, ms.totalMs)
        val json = ms.toJson()
        assertEquals("multi_swipe", json["do"])
        assertEquals(ms, Action.fromJson(Json.parseObject(Json.stringify(json))))
        // a plan carrying it, as the daemon would send
        val plan = ActionPlan.fromJson(Json.parseObject("""{"id":"p","actions":[{"do":"multi_swipe","swipes":[
            {"x1":0.5,"y1":0.8,"x2":0.5,"y2":0.2}]}]}"""), 0)
        val only = (plan.actions.single() as Action.MultiSwipe).strokes.single()
        assertEquals(0L, only.startMs)
        assertEquals(300L, only.durationMs)
        // validation
        assertThrows { Action.fromJson(Json.parseObject("""{"do":"multi_swipe","swipes":[]}""")) }
        assertThrows { Action.fromJson(Json.parseObject("""{"do":"multi_swipe","swipes":[{"x1":2,"y1":0,"x2":0,"y2":0}]}""")) }
        assertThrows { Action.fromJson(Json.parseObject("""{"do":"multi_swipe","swipes":[{"x1":0,"y1":0,"x2":0,"y2":0,"start_ms":-1}]}""")) }
        assertThrows { Action.fromJson(Json.parseObject("""{"do":"multi_swipe","swipes":[{"x1":0,"y1":0,"x2":0,"y2":0,"start_ms":9000,"ms":2000}]}""")) }
        assertThrows { Action.fromJson(Json.parseObject("""{"do":"multi_swipe","swipes":[1]}""")) }
        assertThrows { Action.MultiSwipe(List(11) { SwipeStroke(0.0, 0.0, 1.0, 1.0) }) }
        // a step with an imported MultiSwipe round-trips and is what the runner acts with
        val st = Step("s", "s", Instruction.SWIPE, Polygon.rect(NRect.FULL), gesture = ms)
        assertEquals(ms, st.plannedAction())
        val back = Step.fromJson(Json.parseObject(Json.stringify(st.toJson())))
        assertEquals(ms, back.plannedAction())
        val runner = StepRunner(emptyList(), st.plannedAction(), emptyList(), WaitBounds(), "k", 0)
        assertEquals(ms, (runner.onObservation(Observation(0)) as RunnerDecision.Act).action)
    }

    // --- key codes -----------------------------------------------------------------------------

    @Test
    fun keyCodesMapToGlobalActions() {
        val expected = mapOf(3 to Action.Home, 4 to Action.Back, 187 to Action.Recents, 83 to Action.Notifications)
        for ((code, action) in expected) {
            val r = importNode("""{"action":"Key","key":$code}""")
            assertEquals("$code", 0, r.unsupported)
            assertEquals("$code", action, step(r).plannedAction())
            assertEquals("$code", listOf(WaitCondition.FrameStable()), step(r).post)
        }
        val v2 = importNode("""{"action":{"type":"ClickKey","param":{"key":[187]}}}""")
        assertEquals(Instruction.RECENTS, step(v2).instruction)
        val many = importNode("""{"action":"ClickKey","key":[83, 4]}""")
        assertEquals(Action.Notifications, step(many).plannedAction())
        assertTrue(many.notes.any { it.level == ReportLevel.WARN && it.message.contains("only the first") })
    }

    @Test
    fun otherKeyCodesStayUnsupported() {
        assertUnsupported("""{"action":"Key","key":24}""", "key code 24")
        assertUnsupported("""{"action":"Key","key":66}""", "187 RECENTS")
        assertUnsupported("""{"action":"Key"}""", "key code null")
    }

    @Test
    fun newGlobalActionsRoundTrip() {
        for (a in listOf(Action.Recents, Action.Notifications)) {
            assertEquals(a, Action.fromJson(Json.parseObject(Json.stringify(a.toJson()))))
        }
        assertEquals(Instruction.RECENTS, Instruction.fromWire("recents"))
        assertEquals(Instruction.NOTIFICATIONS, Instruction.fromWire("notifications"))
        val (pre, post) = Step.defaultConditions("s", Instruction.RECENTS, 0.65, null)
        assertTrue(pre.single() is WaitCondition.KeyframeVisible)
        assertEquals(listOf(WaitCondition.FrameStable()), post)
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        fail("expected IllegalArgumentException")
    }
}
