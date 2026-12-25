package io.github.atuynee.musebridge.engine

/** UI languages the user can pick on the dashboard. English is the default. */
enum class Lang(val code: String) {
    EN("en"),
    ID("id");

    companion object {
        fun fromCode(code: String?): Lang = entries.firstOrNull { it.code == code } ?: EN
    }
}

/**
 * Small string table for the programmatic UI (no XML layouts, so no Android string resources).
 * Keys are grouped by screen; English and Indonesian live in [I18nStrings]. Placeholders are
 * positional `{0}`, `{1}`… so a translation may reorder them. Unknown keys fall back to English,
 * then to the key itself, so a missing entry is visible but never crashes.
 *
 * Pure Kotlin: unit tested on the JVM. Android code sets [lang] from the persisted setting.
 */
object I18n {
    /** Current UI language (process-wide; the dashboard toggle and app start set it). */
    @Volatile var lang: Lang = Lang.EN

    internal val tables: Map<Lang, Map<String, String>> = mapOf(
        Lang.EN to I18nStrings.EN.toMap(),
        Lang.ID to I18nStrings.ID.toMap()
    )

    private val PLACEHOLDER = Regex("\\{(\\d+)\\}")

    fun t(key: String, vararg args: Any?): String = t(lang, key, *args)

    fun t(language: Lang, key: String, vararg args: Any?): String =
        format(lookup(tables[language], tables.getValue(Lang.EN), key), args)

    /** Selected language first, then English, then the key itself. */
    internal fun lookup(selected: Map<String, String>?, english: Map<String, String>, key: String): String =
        selected?.get(key) ?: english[key] ?: key

    fun has(language: Lang, key: String): Boolean = tables[language]?.containsKey(key) == true

    /** Replaces `{n}` with `args[n]`; placeholders without an argument are left as they are. */
    fun format(pattern: String, args: Array<out Any?>): String =
        if (args.isEmpty()) pattern
        else PLACEHOLDER.replace(pattern) { m ->
            val i = m.groupValues[1].toInt()
            if (i < args.size) args[i].toString() else m.value
        }

    /** Placeholder indexes used by [pattern] (for the en/id consistency test). */
    fun placeholders(pattern: String): Set<Int> =
        PLACEHOLDER.findAll(pattern).map { it.groupValues[1].toInt() }.toSet()
}

/** Shorthand used by every screen: `tr("dash.save_settings")`, `tr("sb.created", name)`. */
fun tr(key: String, vararg args: Any?): String = I18n.t(key, *args)

/** Instruction name in the current UI language (the wire name and English [Instruction.label] stay unchanged). */
val Instruction.uiLabel: String get() = tr("instr.$wire")
