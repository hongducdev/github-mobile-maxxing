package dev.maxxing.github.network

import dev.maxxing.github.model.Achievement
import dev.maxxing.github.model.ProfileHighlightBadge
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.DEFAULT_PORT
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val PROFILE_ACHIEVEMENTS_TIMEOUT_MS = 5_000L

private const val PROFILE_ACHIEVEMENTS_WEB_BASE_URL = "https://github.com"
private const val MAX_ACHIEVEMENT_HTML_CHARS = 4 * 1024 * 1024
private const val MAX_PROFILE_ACHIEVEMENTS = 50
private const val MAX_PROFILE_HIGHLIGHTS = 50
private const val MAX_IMG_TAG_CHARS = 2_048
private const val MAX_HIGHLIGHT_LABEL_CHARS = 80

private val ACHIEVEMENT_ATTRIBUTE_REGEX = Regex(
    """([A-Za-z_:][A-Za-z0-9_:\-.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))"""
)
private val ACHIEVEMENT_PREFIX_REGEX = Regex("""^Achievement\s*:\s*""", RegexOption.IGNORE_CASE)
private val ACHIEVEMENT_TIER_SUFFIX_REGEX = Regex("""(?:^|\s|[\(\[])(x[0-9]{1,3})[\)\]]?\s*$""", RegexOption.IGNORE_CASE)
private val ACHIEVEMENT_TIER_LABEL_REGEX = Regex(
    """class\s*=\s*["'][^"']*achievement-tier-label[^"']*["'][^>]*>\s*([^<]{1,24}?)\s*<""",
    RegexOption.IGNORE_CASE
)
private val ACHIEVEMENT_SHORT_TIER_REGEX = Regex(""">\s*(x[0-9]{1,3})\s*<""", RegexOption.IGNORE_CASE)
private val ACHIEVEMENT_TIER_VALUE_REGEX = Regex("""^x([0-9]{1,3})$""")
private val HTML_ENTITY_REGEX = Regex("""&(?:#([0-9]{1,7})|#[xX]([0-9A-Fa-f]{1,6})|([A-Za-z]{2,10}));""")
private val HIGHLIGHTS_HEADING_REGEX = Regex("""<h2\b[^>]*>\s*Highlights\s*</h2>""", RegexOption.IGNORE_CASE)
private val HIGHLIGHT_LABEL_TITLE_REGEX = Regex(
    """title\s*=\s*(?:"Label:\s*([^"]+)"|'Label:\s*([^']+)')""",
    RegexOption.IGNORE_CASE
)
private val SVG_BLOCK_REGEX = Regex(
    """<svg\b.*?</svg>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)
private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
private val WHITESPACE_REGEX = Regex("""\s+""")

internal data class ParsedProfileHtml(
    val achievements: List<Achievement> = emptyList(),
    val highlights: List<ProfileHighlightBadge> = emptyList()
)

/**
 * Fetches the public GitHub profile HTML used for sidebar achievements and the Highlights section.
 * Returns null on any failure, non-success status, rate limit, timeout or oversized response so
 * callers can simply keep empty lists.
 */
internal suspend fun fetchProfileAchievementsHtml(
    httpClient: HttpClient,
    login: String,
    timeoutMs: Long = PROFILE_ACHIEVEMENTS_TIMEOUT_MS
): String? {
    val cleanLogin = login.trim().removePrefix("@")
    if (cleanLogin.isEmpty()) return null
    val url = "$PROFILE_ACHIEVEMENTS_WEB_BASE_URL/${cleanLogin.encodeURLPathPart()}"
    return try {
        withTimeoutOrNull(timeoutMs) {
            val response = httpClient.get(url) {
                headers[HttpHeaders.Accept] = "text/html,application/xhtml+xml"
                headers.remove("X-GitHub-Api-Version")
            }
            if (!response.status.isSuccess()) return@withTimeoutOrNull null
            val declaredLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (declaredLength != null && declaredLength > MAX_ACHIEVEMENT_HTML_CHARS) return@withTimeoutOrNull null
            val body = response.bodyAsText()
            if (body.length > MAX_ACHIEVEMENT_HTML_CHARS) null else body
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

internal suspend fun parseProfileHtmlOffMain(html: String): ParsedProfileHtml =
    withContext(Dispatchers.Default) {
        runCatching { parseProfileHtml(html) }.getOrDefault(ParsedProfileHtml())
    }

internal fun parseProfileHtml(html: String): ParsedProfileHtml =
    ParsedProfileHtml(
        achievements = parseProfileAchievements(html),
        highlights = parseProfileHighlights(html)
    )

/**
 * Parses sidebar achievement badges from public GitHub profile HTML without a DOM dependency.
 * Entries without a valid githubassets image URL or label are skipped; duplicate desktop/mobile
 * copies are collapsed by title + tier.
 */
internal fun parseProfileAchievements(html: String): List<Achievement> {
    if (html.isBlank() || !html.contains("achievement-badge-sidebar", ignoreCase = true)) return emptyList()
    val results = LinkedHashMap<String, Achievement>()
    var searchFrom = 0
    while (searchFrom < html.length && results.size < MAX_PROFILE_ACHIEVEMENTS) {
        val imgStart = indexOfIgnoreCase(html, "<img", searchFrom)
        if (imgStart < 0) break
        val tagEnd = findTagEnd(html, imgStart)
        if (tagEnd < 0) {
            searchFrom = imgStart + 4
            continue
        }
        val tag = html.substring(imgStart, tagEnd + 1)
        searchFrom = tagEnd + 1
        val attributes = parseHtmlAttributes(tag)
        if (!hasClassToken(attributes["class"].orEmpty(), "achievement-badge-sidebar")) continue

        val imageUrl = attributes["src"]?.let(::decodeHtmlEntities)?.trim().orEmpty()
        if (!isAllowedAchievementImageUrl(imageUrl)) continue

        val label = listOfNotNull(
            attributes["alt"]?.let(::parseAchievementLabel),
            attributes["title"]?.let(::parseAchievementLabel),
            attributes["aria-label"]?.let(::parseAchievementLabel)
        ).firstOrNull { it.first.isNotBlank() } ?: continue

        val tier = label.second
            ?: attributes["data-tier"]?.let(::normalizeAchievementTier)
            ?: attributes["data-achievement-tier"]?.let(::normalizeAchievementTier)
            ?: tierFromMarkupAfterTag(html, tagEnd + 1)

        val key = label.first.lowercase() + "|" + tier.orEmpty()
        if (key !in results) {
            results[key] = Achievement(
                title = label.first,
                tier = tier,
                imageUrl = imageUrl
            )
        }
    }
    return results.values.toList()
}

/**
 * Parses the public profile "Highlights" list (Pro, Developer Program Member, GitHub Star, security
 * highlights, etc.). Labels come from the server markup so unknown future highlights still render.
 */
internal fun parseProfileHighlights(html: String): List<ProfileHighlightBadge> {
    if (html.isBlank() || !html.contains("Highlights", ignoreCase = true)) return emptyList()
    val heading = HIGHLIGHTS_HEADING_REGEX.find(html) ?: return emptyList()
    val afterHeading = heading.range.last + 1
    val section = extractHighlightsSection(html, afterHeading)
    val results = LinkedHashMap<String, ProfileHighlightBadge>()

    fun addLabel(raw: String?) {
        if (results.size >= MAX_PROFILE_HIGHLIGHTS) return
        val label = normalizeHighlightLabel(raw) ?: return
        val id = canonicalHighlightId(label)
        if (id !in results) results[id] = ProfileHighlightBadge(id = id, label = label)
    }

    var searchFrom = 0
    var foundListItem = false
    while (searchFrom < section.length && results.size < MAX_PROFILE_HIGHLIGHTS) {
        val liStart = indexOfIgnoreCase(section, "<li", searchFrom)
        if (liStart < 0) break
        val boundary = section.getOrNull(liStart + 3)
        if (boundary != null && !boundary.isWhitespace() && boundary != '>' && boundary != '/') {
            searchFrom = liStart + 3
            continue
        }
        val liTagEnd = findTagEnd(section, liStart)
        if (liTagEnd < 0) {
            searchFrom = liStart + 3
            continue
        }
        val liEnd = indexOfIgnoreCase(section, "</li>", liTagEnd + 1)
        val contentEnd = if (liEnd >= 0) liEnd else minOf(section.length, liTagEnd + 1 + 2_048)
        val content = section.substring(liTagEnd + 1, contentEnd)
        searchFrom = if (liEnd >= 0) liEnd + 5 else contentEnd
        foundListItem = true
        addLabel(extractHighlightLabel(content))
    }
    if (!foundListItem) {
        for (match in HIGHLIGHT_LABEL_TITLE_REGEX.findAll(section)) {
            addLabel(match.groupValues[1].ifEmpty { match.groupValues[2] })
        }
    }
    return results.values.toList()
}

internal fun canonicalHighlightId(label: String): String {
    val normalized = label.trim().lowercase()
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .trim()
        .replace(' ', '_')
    return when {
        normalized.isEmpty() -> "highlight"
        normalized == "pro" || normalized == "github_pro" -> "pro"
        "developer_program" in normalized || "developerprogram" in normalized -> "developer_program_member"
        "campus_expert" in normalized || "campusexpert" in normalized -> "campus_expert"
        "github_star" in normalized || "githubstar" in normalized -> "github_star"
        "bug_bounty" in normalized || "bugbounty" in normalized -> "security_bug_bounty_hunter"
        "security_advisory" in normalized || "advisory_credit" in normalized -> "security_advisory_credit"
        else -> normalized
    }
}

private fun extractHighlightsSection(html: String, afterHeading: Int): String {
    val ulStart = indexOfIgnoreCase(html, "<ul", afterHeading)
    if (ulStart >= 0 && ulStart - afterHeading <= 512) {
        val ulEnd = indexOfIgnoreCase(html, "</ul>", ulStart)
        return if (ulEnd > ulStart) {
            html.substring(ulStart, ulEnd)
        } else {
            html.substring(ulStart, minOf(html.length, ulStart + 16_000))
        }
    }
    val nextHeading = HIGHLIGHTS_HEADING_REGEX.find(html, afterHeading)?.range?.first
    val end = if (nextHeading != null && nextHeading > afterHeading) {
        nextHeading
    } else {
        minOf(html.length, afterHeading + 8_000)
    }
    return html.substring(afterHeading, end)
}

private fun extractHighlightLabel(content: String): String? {
    HIGHLIGHT_LABEL_TITLE_REGEX.find(content)?.let { match ->
        normalizeHighlightLabel(match.groupValues[1].ifEmpty { match.groupValues[2] })?.let { return it }
    }
    val withoutSvg = SVG_BLOCK_REGEX.replace(content, " ")
    val textOnly = HTML_TAG_REGEX.replace(withoutSvg, " ")
    return normalizeHighlightLabel(textOnly)
}

private fun normalizeHighlightLabel(raw: String?): String? {
    if (raw == null) return null
    val label = decodeHtmlEntities(raw).replace(WHITESPACE_REGEX, " ").trim()
    if (label.isEmpty() || label.length > MAX_HIGHLIGHT_LABEL_CHARS) return null
    return label
}

internal fun isAllowedAchievementImageUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return false
    val parsed = runCatching { Url(trimmed) }.getOrNull() ?: return false
    if (parsed.protocol != URLProtocol.HTTPS) return false
    if (parsed.port != DEFAULT_PORT && parsed.port != 443) return false
    if (!parsed.user.isNullOrEmpty() || !parsed.password.isNullOrEmpty()) return false
    val host = parsed.host.lowercase()
    return host == "github.githubassets.com" || host.endsWith(".githubassets.com")
}

internal fun decodeHtmlEntities(input: String): String {
    if ('&' !in input) return input
    return HTML_ENTITY_REGEX.replace(input) { match ->
        val decimal = match.groupValues[1]
        val hex = match.groupValues[2]
        val name = match.groupValues[3]
        val codePoint = when {
            decimal.isNotEmpty() -> decimal.toIntOrNull()
            hex.isNotEmpty() -> hex.toIntOrNull(16)
            else -> null
        }
        when {
            codePoint != null -> when {
                codePoint <= 0 || codePoint > 0x10FFFF || codePoint in 0xD800..0xDFFF -> match.value
                codePoint <= 0xFFFF -> Char(codePoint).toString()
                else -> {
                    val offset = codePoint - 0x10000
                    "${Char(0xD800 + (offset shr 10))}${Char(0xDC00 + (offset and 0x3FF))}"
                }
            }
            else -> when (name.lowercase()) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> "\u00A0"
                else -> match.value
            }
        }
    }
}

private fun parseAchievementLabel(raw: String): Pair<String, String?> {
    var text = decodeHtmlEntities(raw).replace(Regex("""\s+"""), " ").trim()
    text = ACHIEVEMENT_PREFIX_REGEX.replaceFirst(text, "").trim()
    val tierMatch = ACHIEVEMENT_TIER_SUFFIX_REGEX.find(text)
    if (tierMatch != null) {
        val title = text.substring(0, tierMatch.range.first).trimEnd(' ', '(', '[').trim()
        if (title.isNotEmpty()) {
            return title to normalizeAchievementTier(tierMatch.groupValues[1])
        }
    }
    return text to null
}

private fun normalizeAchievementTier(raw: String): String? {
    val cleaned = decodeHtmlEntities(raw).trim().lowercase()
    if (cleaned.isEmpty()) return null
    ACHIEVEMENT_TIER_VALUE_REGEX.find(cleaned)?.let { return "x${it.groupValues[1]}" }
    if (cleaned.all { it.isDigit() } && cleaned.length <= 3) return "x$cleaned"
    return Regex("""\bx([0-9]{1,3})\b""").find(cleaned)?.let { "x${it.groupValues[1]}" }
}

private fun tierFromMarkupAfterTag(html: String, startIndex: Int): String? {
    if (startIndex >= html.length) return null
    val nextCloseAnchor = indexOfIgnoreCase(html, "</a>", startIndex)
    val nextImg = indexOfIgnoreCase(html, "<img", startIndex)
    val end = listOfNotNull(nextCloseAnchor, nextImg, startIndex + 800)
        .filter { it > startIndex }
        .minOrNull()
        ?: html.length
    if (end <= startIndex) return null
    val scope = html.substring(startIndex, end)
    ACHIEVEMENT_TIER_LABEL_REGEX.find(scope)?.groupValues?.getOrNull(1)?.let { label ->
        return normalizeAchievementTier(label)
    }
    return ACHIEVEMENT_SHORT_TIER_REGEX.find(scope)?.groupValues?.getOrNull(1)?.let(::normalizeAchievementTier)
}

private fun parseHtmlAttributes(tag: String): Map<String, String> {
    val attributes = LinkedHashMap<String, String>()
    for (match in ACHIEVEMENT_ATTRIBUTE_REGEX.findAll(tag)) {
        val name = match.groupValues[1].lowercase()
        if (name in attributes) continue
        attributes[name] = match.groupValues[2]
            .ifEmpty { match.groupValues[3] }
            .ifEmpty { match.groupValues[4] }
    }
    return attributes
}

private fun hasClassToken(classAttribute: String, token: String): Boolean =
    classAttribute.split(Regex("""\s+""")).any { it.equals(token, ignoreCase = true) }

private fun findTagEnd(html: String, tagStart: Int): Int {
    val limit = minOf(html.length, tagStart + MAX_IMG_TAG_CHARS)
    var quote: Char? = null
    var index = tagStart + 1
    while (index < limit) {
        val ch = html[index]
        if (quote != null) {
            if (ch == quote) quote = null
        } else {
            when (ch) {
                '"', '\'' -> quote = ch
                '>' -> return index
                '<' -> return -1
            }
        }
        index += 1
    }
    return -1
}

private fun indexOfIgnoreCase(text: String, needle: String, startIndex: Int): Int {
    if (needle.isEmpty()) return startIndex.coerceIn(0, text.length)
    var index = startIndex.coerceAtLeast(0)
    val lastStart = text.length - needle.length
    while (index <= lastStart) {
        if (text.regionMatches(index, needle, 0, needle.length, ignoreCase = true)) return index
        index += 1
    }
    return -1
}
