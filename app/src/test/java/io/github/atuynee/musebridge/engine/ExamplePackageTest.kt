package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the checked-in synthetic example (examples/packages/synthetic-maa-demo.musebridge) through
 * the same verifier and importer the app uses. Skipped if the examples folder is not reachable
 * from the test working directory.
 */
class ExamplePackageTest {
    private fun findExample(): File? {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(6) {
            val f = File(dir, "examples/packages/synthetic-maa-demo.musebridge")
            if (f.isFile) return f
            dir = dir?.parentFile
        }
        return System.getProperty("musebridge.example")?.let(::File)?.takeIf { it.isFile }
    }

    @Test
    fun exampleVerifiesAndImports() {
        val zip = findExample()
        assumeTrue("example package not found from ${System.getProperty("user.dir")}", zip != null)
        val files = PackageArchive.read(zip!!.readBytes())
        val manifest = PackageManifest.fromJson(Json.parseObject(String(files.getValue(PackageArchive.MANIFEST), Charsets.UTF_8)))
        assertEquals(PackageManifest.KIND_MAA, manifest.kind)
        assertEquals(listOf("com.example.demo"), manifest.apps)
        val v = PackageVerifier.verify(manifest, files)
        assertEquals(v.problems.toString(), ChecksumStatus.VERIFIED, v.status)
        assertTrue(v.undeclared.isEmpty())
        assertTrue(v.codeFiles.isEmpty())

        val notes = mutableListOf<ImportNote>()
        val nodes = MaaImporter.parsePipelines(
            files.filterKeys { it.startsWith("pipeline/") }.mapValues { String(it.value, Charsets.UTF_8) }, notes)
        val sizes = mapOf("demo_start.png" to (96 to 40), "demo_close.png" to (32 to 32), "demo_done.png" to (64 to 64))
        val result = MaaImporter.import(nodes, manifest.entries, manifest.resolution, { sizes[it] }, 0L)
        assertEquals(1, result.modes.size)
        val g = result.modes[0].graph
        assertEquals(7, g.steps.size)
        assertEquals(0, result.errors)
        // the RGB ColorMatch node (once the deliberate unsupported example) now imports as a colour wait
        assertEquals(0, result.unsupported)
        assertTrue(g.steps.none { it.note?.startsWith("UNSUPPORTED") == true })
        val color = g.steps.single { it.name == "DemoAlreadyDone" }
        assertEquals(Instruction.WAIT_APPEAR, color.instruction)
        val cond = color.pre.single() as WaitCondition.ColorMatch
        assertEquals(listOf(ColorRange(listOf(0, 120, 0), listOf(80, 255, 80))), cond.ranges)
        // branching survives: two next edges from the start, plus on_error and interrupt
        val start = g.steps[0]
        assertEquals(2, g.successors(start.id).size)
        assertEquals(1, g.successors(start.id, GraphLink.KIND_ERROR).size)
        assertTrue(g.links.any { it.kind == GraphLink.KIND_INTERRUPT })
        // every template node found its image
        assertEquals(3, result.modes[0].templates.size)
        result.modes[0].templates.values.forEach { assertTrue(it, files.containsKey("image/$it") || files.containsKey(it)) }
    }
}
