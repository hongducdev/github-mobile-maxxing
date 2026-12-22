package dev.maxxing.github.network

import dev.maxxing.github.model.Achievement
import dev.maxxing.github.model.ProfileHighlightBadge
import dev.maxxing.github.model.canonicalProfileHighlightId
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.DEFAULT_PORT
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val PROFILE_ACHIEVEMENTS_TIMEOUT_MS = 5_000L

private const val PROFILE_ACHIEVEMENTS_WEB_BASE_URL = "https://github.com"
private const val MAX_ACHIEVEMENT_HTML_CHARS = 4 * 1024 * 1024
private const val PROFILE_HTML_READ_BUFFER_BYTES = 8 * 1024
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
private val ACHIEVEMENT_TIER_IN_TEXT_REGEX = Regex("""\bx([0-9]{1,3})\b""")
private val HTML_ENTITY_REGEX = Regex("""&(?:#([0-9]{1,7})|#[xX]([0-9A-Fa-f]{1,6})|([A-Za-z]{2,10}));""")
private val HIGHLIGHTS_HEADING_REGEX = Regex("""<h2\b[^>]*>\s*Highlights\s*</h2>""", RegexOption.IGNORE_CASE)
private val ANY_H2_START_REGEX = Regex("""<h2\b""", RegexOption.IGNORE_CASE)
private val HTML_CONTAINER_TAG_REGEX = Regex("""<(/?)(article|div)\b[^>]*>""", RegexOption.IGNORE_CASE)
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
 *
 * The body is decoded incrementally and the limit is enforced while streaming, so a chunked or
 * compressed response without `Content-Length` is bounded without reading it into memory first.
 */
internal suspend fun fetchProfileAchievementsHtml(
    httpClient: HttpClient,
    login: String,
    timeoutMs: Long = PROFILE_ACHIEVEMENTS_TIMEOUT_MS,
    maxChars: Int = MAX_ACHIEVEMENT_HTML_CHARS
): String? {
    require(maxChars > 0) { "maxChars must be positive" }
    val cleanLogin = login.trim().removePrefix("@")
    if (cleanLogin.isEmpty()) return null
    val url = "$PROFILE_ACHIEVEMENTS_WEB_BASE_URL/${cleanLogin.encodeURLPathPart()}"
    return try {
        withTimeoutOrNull(timeoutMs) {
            httpClient.prepareGet(url) {
                headers[HttpHeaders.Accept] = "text/html,application/xhtml+xml"
                headers.remove(HttpHeaders.Authorization)
                headers.remove("X-GitHub-Api-Version")
            }.execute { response ->
                if (!response.status.isSuccess()) return@execute null
                val declaredLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (declaredLength != null && declaredLength > maxChars.toLong()) return@execute null
                readBoundedProfileHtml(response, maxChars)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private suspend fun readBoundedProfileHtml(response: HttpResponse, maxChars: Int): String? {
    val channel = response.bodyAsChannel()
    val buffer = ByteArray(PROFILE_HTML_READ_BUFFER_BYTES)
    val decoder = Utf8ChunkDecoder()
    val html = StringBuilder()
    var exceeded = false
    fun appendChunk(chunk: String) {
        if (exceeded || chunk.isEmpty()) return
        if (html.length + chunk.length > maxChars) {
            exceeded = true
        } else {
            html.append(chunk)
        }
    }
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read < 0) break
            if (read == 0) continue
            decoder.feed(buffer, read, ::appendChunk)
            if (exceeded) {
                channel.cancel(CancellationException("Profile HTML exceeded size limit"))
                return null
            }
        }
        decoder.finish(::appendChunk)
    } catch (cause: Throwable) {
        // Release the body channel immediately; `HttpStatement.execute` also cleans up the response.
        channel.cancel(cause)
        throw cause
    }
    return if (exceeded) null else html.toString()
}

internal suspend fun parseProfileHtmlOffMain(html: String): ParsedProfileHtml =
    withContext(Dispatchers.Default) {
        runCatching { parseProfileHtml(html) }.getOrDefault(ParsedProfileHtml())
    }

internal fun parseProfileHtml(html: String): ParsedProfileHtml =
    ParsedProfileHtml(
        achievements = runCatching { parseProfileAchievements(html) }.getOrDefault(emptyList()),
        highlights = runCatching { parseProfileHighlights(html) }.getOrDefault(emptyList())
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
        if (!tag.contains("achievement-badge-sidebar", ignoreCase = true)) continue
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
 * Parses the public profile "Highlights" sidebar list (Pro, Developer Program Member, GitHub Star,
 * security highlights, etc.). User-authored README headings are rejected; labels come from the
 * server markup so unknown future highlights still render.
 */
internal fun parseProfileHighlights(html: String): List<ProfileHighlightBadge> {
    if (html.isBlank() || !html.contains("Highlights", ignoreCase = true)) return emptyList()
    val markdownRanges = markdownBodyRanges(html)
    var searchFrom = 0
    while (searchFrom < html.length) {
        val heading = HIGHLIGHTS_HEADING_REGEX.find(html, searchFrom) ?: break
        searchFrom = heading.range.last + 1
        val headingStart = heading.range.first
        val headingTagEnd = html.indexOf('>', headingStart)
        if (headingTagEnd < 0 || headingTagEnd >= html.length) continue
        val headingAttributes = parseHtmlAttributes(html.substring(headingStart, headingTagEnd + 1))
        val headingClasses = headingAttributes["class"].orEmpty()
        if (hasClassToken(headingClasses, "heading-element") || hasClassToken(headingClasses, "markdown-body")) {
            continue
        }
        if (markdownRanges.any { headingStart in it }) continue

        val afterHeading = heading.range.last + 1
        val listStart = immediateHighlightsListStart(html, afterHeading)
        if (listStart != null) {
            return parseSidebarHighlightList(html, listStart)
        }
        val fallback = parseFallbackHighlightTitles(html, afterHeading)
        if (fallback.isNotEmpty()) return fallback
    }
    return emptyList()
}

private fun immediateHighlightsListStart(html: String, afterHeading: Int): Int? {
    var index = afterHeading
    while (index < html.length && html[index].isWhitespace()) index += 1
    if (!html.regionMatches(index, "<ul", 0, 3, ignoreCase = true)) return null
    val tagEnd = findTagEnd(html, index)
    if (tagEnd < 0) return null
    val attributes = parseHtmlAttributes(html.substring(index, tagEnd + 1))
    return if (hasClassToken(attributes["class"].orEmpty(), "list-style-none")) index else null
}

private fun parseSidebarHighlightList(html: String, listStart: Int): List<ProfileHighlightBadge> {
    val closeList = indexOfIgnoreCase(html, "</ul>", listStart)
    val sectionEnd = if (closeList > listStart) closeList else minOf(html.length, listStart + 16_000)
    val section = html.substring(listStart, sectionEnd)
    val results = LinkedHashMap<String, ProfileHighlightBadge>()

    fun addLabel(raw: String?) {
        if (results.size >= MAX_PROFILE_HIGHLIGHTS) return
        val label = normalizeHighlightLabel(raw) ?: return
        val id = canonicalProfileHighlightId(label = label)
        if (id !in results) results[id] = ProfileHighlightBadge(id = id, label = label)
    }

    var searchFrom = 0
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
        val liEnd = indexOfIgnoreCase(section, "</li>", liTagEnd + 1).takeIf { it > liTagEnd + 1 }
        val nextLi = indexOfIgnoreCase(section, "<li", liTagEnd + 1).takeIf { it > liTagEnd + 1 }
        val contentEnd = listOfNotNull(liEnd, nextLi, section.length)
            .filter { it > liTagEnd }
            .minOrNull() ?: section.length
        val content = section.substring(liTagEnd + 1, contentEnd)
        searchFrom = if (liEnd != null && liEnd == contentEnd) liEnd + 5 else contentEnd.coerceAtLeast(liTagEnd + 1)
        addLabel(extractHighlightLabel(content))
    }
    return results.values.toList()
}

private fun parseFallbackHighlightTitles(html: String, afterHeading: Int): List<ProfileHighlightBadge> {
    val nextH2 = ANY_H2_START_REGEX.find(html, afterHeading)?.range?.first ?: Int.MAX_VALUE
    val closingDiv = indexOfIgnoreCase(html, "</div>", afterHeading).takeIf { it >= 0 } ?: Int.MAX_VALUE
    val end = minOf(html.length, afterHeading + 8_000, nextH2, closingDiv)
    if (end <= afterHeading) return emptyList()
    val section = html.substring(afterHeading, end)
    val results = LinkedHashMap<String, ProfileHighlightBadge>()
    for (match in HIGHLIGHT_LABEL_TITLE_REGEX.findAll(section)) {
        if (results.size >= MAX_PROFILE_HIGHLIGHTS) break
        val label = normalizeHighlightLabel(match.groupValues[1].ifEmpty { match.groupValues[2] }) ?: continue
        val id = canonicalProfileHighlightId(label = label)
        if (id !in results) results[id] = ProfileHighlightBadge(id = id, label = label)
    }
    return results.values.toList()
}

/**
 * Character ranges covered by `class="markdown-body"` containers, computed in one pass over the HTML.
 *
 * Closing tags pop through the nearest matching open tag, so an unclosed inner `<div>` inside a README
 * cannot leave the surrounding `<article class="markdown-body">` open and hide the sidebar Highlights.
 */
private fun markdownBodyRanges(html: String): List<IntRange> {
    val ranges = ArrayList<IntRange>()
    val open = ArrayDeque<Pair<String, Int>>()
    for (match in HTML_CONTAINER_TAG_REGEX.findAll(html)) {
        if (match.value.endsWith("/>")) continue
        val tagName = match.groupValues[2].lowercase()
        if (match.groupValues[1].isEmpty()) {
            val attributes = parseHtmlAttributes(match.value)
            val markdownStart = if (hasClassToken(attributes["class"].orEmpty(), "markdown-body")) {
                match.range.first
            } else {
                -1
            }
            open.addLast(tagName to markdownStart)
        } else {
            var matchIndex = open.size - 1
            while (matchIndex >= 0 && open[matchIndex].first != tagName) matchIndex -= 1
            if (matchIndex >= 0) {
                for (index in open.size - 1 downTo matchIndex) {
                    val (_, markdownStart) = open.removeLast()
                    if (markdownStart >= 0) ranges += markdownStart..match.range.last
                }
            }
        }
    }
    for ((_, markdownStart) in open) {
        if (markdownStart >= 0) ranges += markdownStart..html.lastIndex
    }
    return ranges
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
    var text = decodeHtmlEntities(raw).replace(WHITESPACE_REGEX, " ").trim()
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
    return ACHIEVEMENT_TIER_IN_TEXT_REGEX.find(cleaned)?.let { "x${it.groupValues[1]}" }
}

private fun tierFromMarkupAfterTag(html: String, startIndex: Int): String? {
    if (startIndex >= html.length) return null
    val nextCloseAnchor = indexOfIgnoreCase(html, "</a>", startIndex)
    val nextImg = indexOfIgnoreCase(html, "<img", startIndex)
    val end = listOfNotNull(nextCloseAnchor, nextImg, minOf(html.length, startIndex + 800))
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
    classAttribute.split(WHITESPACE_REGEX).any { it.equals(token, ignoreCase = true) }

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
