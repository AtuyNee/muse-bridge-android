package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The UI string table: complete in both languages, consistent placeholders, safe fallbacks. */
class I18nTest {
    private val en = I18nStrings.EN
    private val id = I18nStrings.ID

    private fun dups(list: List<Pair<String, String>>) =
        list.groupingBy { it.first }.eachCount().filterValues { it > 1 }.keys

    @Test
    fun noDuplicateKeysInEitherLanguage() {
        assertEquals(emptySet<String>(), dups(en))
        assertEquals(emptySet<String>(), dups(id))
    }

    @Test
    fun everyKeyExistsInBothLanguages() {
        val enKeys = en.map { it.first }.toSet()
        val idKeys = id.map { it.first }.toSet()
        assertEquals("missing in Indonesian", emptySet<String>(), enKeys - idKeys)
        assertEquals("extra in Indonesian (missing in English)", emptySet<String>(), idKeys - enKeys)
        assertTrue("table unexpectedly small", enKeys.size > 500)
    }

    @Test
    fun placeholdersMatchPerKey() {
        val idMap = id.toMap()
        val bad = en.filter { (k, v) -> I18n.placeholders(v) != I18n.placeholders(idMap.getValue(k)) }.map { it.first }
        assertEquals("placeholder sets differ", emptyList<String>(), bad)
    }

    @Test
    fun placeholdersAreContiguousFromZero() {
        // {0}..{n-1} with no gaps, so a caller passing n arguments fills every slot.
        val bad = en.filter { (_, v) ->
            val p = I18n.placeholders(v)
            p.isNotEmpty() && p != (0 until p.size).toSet()
        }.map { it.first }
        assertEquals(emptyList<String>(), bad)
    }

    @Test
    fun formattingFillsEveryPlaceholderInBothLanguages() {
        for (lang in Lang.entries) {
            for ((key, pattern) in I18n.tables.getValue(lang)) {
                val n = I18n.placeholders(pattern).size
                val out = I18n.t(lang, key, *Array<Any?>(n) { "ARG$it" })
                assertFalse("$lang $key left a placeholder: $out", Regex("\\{\\d+\\}").containsMatchIn(out))
                for (i in 0 until n) assertTrue("$lang $key lost ARG$i", out.contains("ARG$i"))
            }
        }
    }

    @Test
    fun dynamicPlaceholdersWorkInBothLanguages() {
        assertEquals("Created Daily flow. Add keyframes below.", I18n.t(Lang.EN, "sb.created", "Daily flow"))
        assertEquals("Daily flow dibuat. Tambahkan keyframe di bawah.", I18n.t(Lang.ID, "sb.created", "Daily flow"))
        // Reordered / repeated-type arguments keep their positions.
        assertEquals("Step 2/5: Open \nTap center · plan: tap", I18n.t(Lang.EN, "sbs.step_msg", 2, 5, "Open ", "Tap center", "tap"))
        assertEquals("Langkah 2/5: Buka \nKetuk tengah · rencana: tap", I18n.t(Lang.ID, "sbs.step_msg", 2, 5, "Buka ", "Ketuk tengah", "tap"))
        assertEquals("Allowlist: 3 aplikasi", I18n.t(Lang.ID, "dash.allow_count", 3))
    }

    @Test
    fun unknownKeysFallBackToEnglishThenToTheKey() {
        val english = mapOf("only.en" to "English {0}")
        assertEquals("English {0}", I18n.lookup(emptyMap(), english, "only.en"))
        assertEquals("English {0}", I18n.lookup(null, english, "only.en"))
        assertEquals("Indonesia", I18n.lookup(mapOf("only.en" to "Indonesia"), english, "only.en"))
        assertEquals("no.such.key", I18n.lookup(emptyMap(), english, "no.such.key"))
        assertEquals("no.such.key", I18n.t(Lang.ID, "no.such.key"))
        assertEquals("no.such.key", I18n.t(Lang.EN, "no.such.key", "unused"))
    }

    @Test
    fun formatLeavesMissingArgumentsVisible() {
        assertEquals("a {1}", I18n.format("{0} {1}", arrayOf("a")))
        assertEquals("{0}", I18n.format("{0}", emptyArray()))
        assertEquals("null", I18n.format("{0}", arrayOf(null)))
    }

    @Test
    fun languageCodesAndDefault() {
        assertEquals(Lang.EN, Lang.fromCode(null))
        assertEquals(Lang.EN, Lang.fromCode("fr"))
        assertEquals(Lang.ID, Lang.fromCode("id"))
        // Dashboard toggle labels exist for every language.
        for (l in Lang.entries) assertTrue(I18n.has(Lang.EN, "dash.lang_${l.code}"))
    }

    @Test
    fun enumAndStateLabelsAreAllCovered() {
        val keys = Instruction.entries.map { "instr.${it.wire}" } +
            TokenState.entries.map { "token.${it.name}" } +
            ChecksumStatus.entries.map { "checksum.${it.name}" } +
            (0..3).map { "adb.state$it" } +
            listOf("conn.STOPPED", "conn.CONNECTING", "conn.AUTHENTICATING", "conn.CONNECTED", "conn.BACKOFF", "conn.AUTH_FAILED")
        for (lang in Lang.entries) {
            val missing = keys.filterNot { I18n.has(lang, it) }
            assertEquals("$lang", emptyList<String>(), missing)
        }
    }

    @Test
    fun englishLabelsMatchTheEngineEnglish() {
        // The table mirrors the engine's own English so logs and UI agree.
        for (i in Instruction.entries) assertEquals(i.label, I18n.t(Lang.EN, "instr.${i.wire}"))
        for (s in TokenState.entries) assertEquals(s.label, I18n.t(Lang.EN, "token.${s.name}"))
        for (c in ChecksumStatus.entries) assertEquals(c.label, I18n.t(Lang.EN, "checksum.${c.name}"))
    }

    @Test
    fun indonesianIsActuallyTranslated() {
        // Guards against copy-pasted English. Some values are legitimately identical
        // (technical terms, brand names, "Status", "Log"), so only the share is checked.
        val enMap = en.toMap()
        val same = id.count { (k, v) -> v == enMap[k] }
        assertTrue("$same of ${id.size} Indonesian strings equal the English", same * 10 < id.size)
    }

    @Test
    fun notificationWordingMatchesAndroidResources() {
        // values/strings.xml and values-in/strings.xml carry the same text for system surfaces.
        assertEquals("Muse Bridge running", I18n.t(Lang.EN, "notif.title"))
        assertEquals("Muse Bridge berjalan", I18n.t(Lang.ID, "notif.title"))
        assertEquals("STOP", I18n.t(Lang.ID, "notif.stop"))
    }
}
