package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaaImporterTest {
    // Synthetic pipeline in the flat (v1) style, with a // comment as MaaFramework allows.
    private val flat = """
    {
      "${'$'}schema": "ignored",
      "StartDemo": {
        "recognition": "TemplateMatch",
        "template": "demo/start.png",
        "roi": [640, 360, 640, 360],
        "threshold": 0.8,
        "action": "Click",
        "next": ["OpenMenu", "ErrorDialog"],
        "on_error": ["GoBack"],
        "post_delay": 500
      },
      // comment line
      "OpenMenu": {
        "recognition": "OCR",
        "expected": "Menu",
        "action": "Click",
        "target": [100, 100, 200, 100],
        "next": "StopHere"
      },
      "ErrorDialog": { "recognition": "ColorMatch", "method": 66, "lower": [0,0,0], "upper": [255,255,255], "action": "Click" },
      "GoBack": { "action": "Key", "key": 4 },
      "StopHere": { "action": "StopTask", "next": ["StartDemo"] },
      "Unreached": { "action": "Click" }
    }
    """.trimIndent()

    private val sizes: (String) -> Pair<Int, Int>? = { if (it == "demo/start.png") 128 to 64 else null }

    private fun importFlat(): MaaImportResult {
        val notes = mutableListOf<ImportNote>()
        val nodes = MaaImporter.parsePipelines(mapOf("pipeline/demo.json" to flat), notes)
        assertTrue(notes.toString(), notes.isEmpty())
        return MaaImporter.import(nodes, listOf(PackageEntry("Demo", "StartDemo")), 1280 to 720, sizes, 0, "t")
    }

    @Test
    fun mapsNodesToStepsAndLinks() {
        val r = importFlat()
        val g = r.modes.single().graph
        assertEquals(listOf("StartDemo", "OpenMenu", "ErrorDialog", "GoBack", "StopHere"), g.steps.map { it.name })
        val start = g.steps[0]
        assertEquals(Instruction.TAP_CENTER, start.instruction)
        assertEquals(NRect(0.5, 0.5, 1.0, 1.0), start.roi)
        assertEquals(0.5, start.region.left, 1e-9)
        assertEquals(0.1, start.region.width, 1e-9)   // 128 / 1280
        assertEquals(0.8, start.threshold, 1e-9)
        assertTrue(start.pre.single() is WaitCondition.KeyframeVisible)
        assertEquals("demo/start.png", r.modes.single().templates[start.id])

        val byName = g.steps.associateBy { it.name }
        fun id(n: String) = byName.getValue(n).id
        assertEquals(listOf(id("OpenMenu"), id("ErrorDialog")), g.successors(id("StartDemo")))
        assertEquals(listOf(id("GoBack")), g.successors(id("StartDemo"), GraphLink.KIND_ERROR))
        assertEquals(listOf(id("StopHere")), g.successors(id("OpenMenu")))
        assertTrue("StopTask has no outgoing links", g.successors(id("StopHere")).isEmpty())
        assertTrue(g.isBranching)
    }

    @Test
    fun ocrFixedTargetKeyAndUnsupported() {
        val g = importFlat().modes.single().graph.steps.associateBy { it.name }
        val menu = g.getValue("OpenMenu")
        assertEquals("Menu", menu.text)
        assertEquals(WaitCondition.TextVisible("Menu"), menu.pre.single())
        val tap = menu.plannedAction() as Action.Tap
        assertEquals(200.0 / 1280, tap.x, 1e-9)
        assertEquals(150.0 / 720, tap.y, 1e-9)

        assertEquals(Action.Back, g.getValue("GoBack").plannedAction())

        val err = g.getValue("ErrorDialog")
        assertEquals(Instruction.ASK_USER, err.instruction)
        assertTrue(err.note!!.startsWith("UNSUPPORTED"))
        assertNull(err.plannedAction())
    }

    @Test
    fun reportListsUnsupportedAndDelays() {
        val r = importFlat()
        assertEquals(1, r.unsupported)
        val report = r.modes.single().graph.report
        // HSV_FULL (method 66) ColorMatch is not supported; RGB (4), HSV (40) and GRAY (6) are.
        assertTrue(report.any { it.startsWith("UNSUPPORTED [ErrorDialog]") && it.contains("ColorMatch method 66") })
        assertTrue(report.any { it.contains("post_delay") })
    }

    @Test
    fun v2StyleParamsAndSwipeAndStartApp() {
        val v2 = """
        {
          "Launch": { "recognition": {"type":"DirectHit"}, "action": {"type":"StartApp","param":{"package":"com.example.game/.Main"}}, "next": ["Scroll"] },
          "Scroll": { "recognition": {"type":"TemplateMatch","param":{"template":["a.png","b.png"],"roi":[0,0,1280,720]}},
                      "action": {"type":"Swipe","param":{"begin":[600,500,10,10],"end":[600,100,10,10],"duration":300}},
                      "next": ["[JumpBack]Type"] },
          "Type": { "action": {"type":"InputText","param":{"input_text":"hello"}}, "next": ["Missing"] }
        }
        """.trimIndent()
        val notes = mutableListOf<ImportNote>()
        val nodes = MaaImporter.parsePipelines(mapOf("p.json" to v2), notes)
        val r = MaaImporter.import(nodes, listOf(PackageEntry("Run", "Launch")), 1280 to 720, { 64 to 64 }, 0)
        val s = r.modes.single().graph.steps.associateBy { it.name }
        assertEquals(Action.LaunchApp("com.example.game"), s.getValue("Launch").plannedAction())
        val swipe = s.getValue("Scroll").plannedAction() as Action.Swipe
        assertEquals(605.0 / 1280, swipe.x1, 1e-9)
        assertEquals(105.0 / 720, swipe.y2, 1e-9)
        assertEquals(300L, swipe.durationMs)
        assertEquals(Action.SetText("hello"), s.getValue("Type").plannedAction())
        val lines = r.notes.map { it.line() }
        // Both templates are kept now: the second becomes an alternate of the step.
        val mode = r.modes.single()
        val scrollId = s.getValue("Scroll").id
        assertEquals("a.png", mode.templates[scrollId])
        assertEquals(listOf("b.png"), mode.alternates.getValue(scrollId).map { it.path })
        assertTrue(mode.graph.report.any { it.startsWith("INFO [Scroll]") && it.contains("best-scoring") })
        assertTrue(lines.any { it.contains("JumpBack") })
        assertTrue(lines.any { it.startsWith("ERROR") && it.contains("Missing") })
    }

    @Test
    fun missingTemplateBecomesPlaceholder() {
        val nodes = MaaImporter.parsePipelines(mapOf("p.json" to """{"A":{"recognition":"TemplateMatch","template":"nope.png","action":"Click"}}"""), mutableListOf())
        val r = MaaImporter.import(nodes, listOf(PackageEntry("A", "A")), 1280 to 720, { null }, 0)
        val step = r.modes.single().graph.steps.single()
        assertEquals(Instruction.ASK_USER, step.instruction)
        assertTrue(step.note!!.contains("nope.png"))
        assertEquals(1, r.unsupported)
    }

    @Test
    fun entriesFromInterfaceRootsDisabledAndOverrides() {
        val iface = Json.parseObject("""{"task":[{"name":"Daily","entry":"A"},{"name":"bad"}]}""")
        assertEquals(listOf(PackageEntry("Daily", "A")), MaaImporter.entriesFromInterface(iface))

        val notes = mutableListOf<ImportNote>()
        val nodes = MaaImporter.parsePipelines(
            mapOf(
                "a.json" to """{"A":{"next":["B","C"]},"B":{"enabled":false},"C":{"action":"Click"}}""",
                "b.json" to """{"C":{"action":"DoNothing"}}"""
            ), notes
        )
        assertEquals("DoNothing", nodes.getValue("C")["action"])
        assertEquals(listOf("A"), MaaImporter.roots(nodes))
        val r = MaaImporter.import(nodes, emptyList(), 1280 to 720, { null }, 0)
        assertEquals(listOf("A", "C"), r.modes.single().graph.steps.map { it.name })
        assertTrue(r.notes.any { it.message.contains("no entries") })
    }

    @Test
    fun badEntryAndBrokenJsonAreReported() {
        val notes = mutableListOf<ImportNote>()
        val nodes = MaaImporter.parsePipelines(mapOf("x.json" to "{ not json"), notes)
        assertTrue(nodes.isEmpty())
        assertEquals(ReportLevel.ERROR, notes.single().level)
        val r = MaaImporter.import(mapOf("A" to emptyMap()), listOf(PackageEntry("X", "Nope")), 1280 to 720, { null }, 0)
        assertTrue(r.modes.isEmpty())
        assertEquals(1, r.errors)
    }

    @Test
    fun importedGraphRoundTripsThroughJson() {
        val g = importFlat().modes.single().graph
        val json = Json.stringify(g.toJson())
        val back = StoryboardGraph.fromJson(Json.parseObject(json))
        assertEquals(json, Json.stringify(back.toJson()))
        assertEquals(g.links, back.links)
        assertNotNull(back.steps[0].roi)
    }

    @Test
    fun commentStripperKeepsStrings() {
        assertEquals("{\"a\":\"x//y\"}", MaaImporter.stripJsonComments("{\"a\":\"x//y\"} // c").trim())
        assertEquals("{ }", MaaImporter.stripJsonComments("{ /* c */}").replace("  ", " "))
    }
}
