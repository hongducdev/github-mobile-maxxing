package dev.maxxing.github.model

private val HIGHLIGHT_TOKEN_SPLIT = Regex("""[^a-z0-9]+""")

private fun normalizeHighlightTokens(raw: String?): String =
    raw.orEmpty().trim().lowercase().replace(HIGHLIGHT_TOKEN_SPLIT, " ").trim()

/** Canonical key shared by profile HTML parsing and UI highlight rendering. */
fun canonicalProfileHighlightId(id: String? = null, label: String? = null): String {
    val normalizedId = normalizeHighlightTokens(id)
    val normalizedLabel = normalizeHighlightTokens(label)
    fun matches(vararg exact: String): Boolean = normalizedId in exact || normalizedLabel in exact

    return when {
        normalizedId.isEmpty() && normalizedLabel.isEmpty() -> "highlight"
        matches("pro", "github pro") -> "pro"
        matches("developer program member") -> "developer_program_member"
        matches("campus expert", "github campus expert") -> "campus_expert"
        matches("github star") -> "github_star"
        matches("security bug bounty hunter") -> "security_bug_bounty_hunter"
        matches("security advisory credit", "security advisory") -> "security_advisory_credit"
        else -> normalizedLabel.ifEmpty { normalizedId }.replace(' ', '_')
    }
}
