package io.github.atuynee.musebridge.engine

/**
 * The device label is *not secret*: it is sent to the daemon in `hello`, shown in logs and
 * included in the settings backup. A pairing token typed into it by mistake (keyboard shift,
 * stale tap) would leak, so saving refuses a label that is, contains, or looks like a token (pure).
 */
object DeviceLabel {
    const val MAX = 40
    const val DEFAULT = "phone"
    /** Token fragments shorter than this are not matched (too likely to collide with a real name). */
    private const val MIN_TOKEN_MATCH = 6

    enum class Verdict { OK, LOOKS_LIKE_TOKEN }

    /** Control characters removed, whitespace collapsed, at most [MAX] chars; empty → [DEFAULT]. */
    fun normalize(raw: String): String =
        raw.replace(Regex("\\s+"), " ").filterNot { it.isISOControl() }.trim().take(MAX).trimEnd().ifEmpty { DEFAULT }

    /**
     * [tokens] = the stored token and the one currently in the token field (either may be empty).
     * Checked on the raw text, so a long pasted token is caught before [normalize] cuts it.
     */
    fun check(raw: String, tokens: List<String>): Verdict {
        val s = raw.trim()
        if (s.isEmpty()) return Verdict.OK
        val hit = tokens.map { it.trim() }.filter { it.length >= MIN_TOKEN_MATCH }.any { t -> s.contains(t) || (s.length >= 8 && t.contains(s)) }
        return if (hit || looksLikeSecret(s)) Verdict.LOOKS_LIKE_TOKEN else Verdict.OK
    }

    /**
     * Best-effort shape check for random secrets. Real labels ("Redmi Note 12", "Pixel7a-work",
     * "SM-G991B_GalaxyS21_Ultra5G", "RedmiNote12ProPlus5G") pass; long hex strings and
     * strings whose character class (digit/upper/lower, not counting capitalisation) flips at
     * 40 % of the positions or more (typical base64/base64url) do not. Not every random string is caught (e.g. base32), so the
     * exact match against the token above stays the main guard.
     */
    fun looksLikeSecret(s: String): Boolean {
        if (s.any { it.isWhitespace() } || s.length < 16) return false
        if (s.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' } && s.any { it.isDigit() } && s.any { it.isLetter() }) return true
        fun cls(c: Char) = when { c.isDigit() -> 0; c.isUpperCase() -> 1; c.isLowerCase() -> 2; else -> 3 }
        val pairs = s.zipWithNext().filter { (a, b) -> cls(a) != 3 && cls(b) != 3 }
        if (pairs.size < 15) return false
        // Upper→lower is ordinary capitalisation ("Note", "Pro"); every other flip is counted.
        return pairs.count { (a, b) -> cls(a) != cls(b) && !(cls(a) == 1 && cls(b) == 2) }.toDouble() / pairs.size >= 0.4
    }
}
