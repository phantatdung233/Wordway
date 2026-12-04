package com.wordway.shared.core.cards

internal object TermNormalizer {
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val LEADING_ENGLISH_ARTICLE_REGEX = Regex("""^(?:a|an|the)\s+(.+)$""")

    /**
     * Normalizes a Term / canonical_term per EC-11:
     * trim, lowercase, collapse internal whitespace, and strip leading English articles (a/an/the)
     * when followed by non-empty content.
     */
    fun normalizeCanonicalTerm(raw: String): String {
        val collapsed = raw.trim().lowercase().replace(WHITESPACE_REGEX, " ")
        if (collapsed.isEmpty()) return ""
        val match = LEADING_ENGLISH_ARTICLE_REGEX.matchEntire(collapsed)
        return match?.groupValues?.get(1)?.trim() ?: collapsed
    }

    fun normalizeSense(raw: String): String =
        raw.trim().lowercase().replace(WHITESPACE_REGEX, " ")
}
