package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every literal key passed to `tr("…")` / `I18n.t("…")` anywhere in the app must exist in both
 * languages. A missing key would not crash (it falls back to the key itself) but would show a
 * raw key such as `tl.send` on screen. Computed keys (enum-derived) are checked in HomeModelTest.
 */
class I18nUsageTest {
    private fun root(): File {
        val base = "src/main/java/io/github/atuynee/musebridge"
        return listOf(File(base), File("app/$base")).firstOrNull { it.isDirectory }
            ?: throw AssertionError("sources not found: $base (cwd=${File(".").absolutePath})")
    }

    private val call = Regex("""\b(?:tr|I18n\.t)\(\s*"([a-z0-9_]+(?:\.[a-z0-9_]+)+)"""")

    @Test fun everyLiteralKeyExistsInBothLanguages() {
        val used = sortedSetOf<String>()
        root().walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            call.findAll(f.readText()).forEach { used += it.groupValues[1] }
        }
        assertTrue("expected to find tr(\"…\") calls in the sources", used.size > 300)
        val missingEn = used.filterNot { I18n.has(Lang.EN, it) }
        val missingId = used.filterNot { I18n.has(Lang.ID, it) }
        assertTrue("keys used but missing in English: $missingEn", missingEn.isEmpty())
        assertTrue("keys used but missing in Indonesian: $missingId", missingId.isEmpty())
    }
}
