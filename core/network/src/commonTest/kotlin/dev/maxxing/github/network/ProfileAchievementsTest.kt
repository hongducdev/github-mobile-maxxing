package dev.maxxing.github.network

import dev.maxxing.github.auth.DeviceFlowClient
import dev.maxxing.github.auth.NotificationPreferences
import dev.maxxing.github.auth.SessionManager
import dev.maxxing.github.auth.ThemePreferences
import dev.maxxing.github.auth.TokenStore
import dev.maxxing.github.model.Achievement
import dev.maxxing.github.model.AuthSession
import dev.maxxing.github.model.ProfileHighlightBadge
import dev.maxxing.github.model.ProviderType
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class AchievementsTestTokenStore(
    var session: AuthSession? = AuthSession("tok_achievements", userLogin = "octocat")
) : TokenStore {
    override suspend fun saveSession(session: AuthSession) { this.session = session }
    override suspend fun loadSession() = session
    override suspend fun clearSession() { session = null }
    override suspend fun saveClientId(clientId: String) {}
    override suspend fun loadClientId(): String? = null
    override suspend fun saveThemePreferences(prefs: ThemePreferences) {}
    override suspend fun loadThemePreferences() = ThemePreferences()
    override suspend fun saveNotificationPreferences(prefs: NotificationPreferences) {}
    override suspend fun loadNotificationPreferences() = NotificationPreferences()
    override suspend fun saveSeenNotificationMarkers(markers: Map<String, String>) {}
    override suspend fun loadSeenNotificationMarkers() = emptyMap<String, String>()
}

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileAchievementsTest {

    private fun createClient(engine: MockEngine): HttpClient = HttpClient(engine) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
    }

    private suspend fun createRepository(
        engine: MockEngine,
        timeoutMs: Long = PROFILE_ACHIEVEMENTS_TIMEOUT_MS
    ): GitHubRepository {
        val http = createClient(engine)
        val sessionManager = SessionManager(AchievementsTestTokenStore(), DeviceFlowClient(http))
        sessionManager.initialize()
        return GitHubRepository(
            sessionManager = sessionManager,
            httpClient = http,
            profileAchievementsTimeoutMs = timeoutMs
        )
    }

    private fun profileJson(login: String, name: String = "Alice") = """
        {
          "data": {
            "user": {
              "login": "$login",
              "name": "$name",
              "socialAccounts": { "nodes": [] }
            },
            "organization": null
          }
        }
    """.trimIndent()

    private val multiBadgeHtml = """
        <div class="achievements">
          <a href="/octocat?achievement=quickdraw&amp;tab=achievements">
            <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                 alt="Achievement: Quickdraw"
                 class="achievement-badge-sidebar" />
          </a>
          <a href="/octocat?achievement=pull-shark&amp;tab=achievements">
            <img src="https://github.githubassets.com/assets/pull-shark-silver.png"
                 alt="Achievement: Pull Shark"
                 class="achievement-badge-sidebar" />
            <span class="Label achievement-tier-label achievement-tier-label--silver">x3</span>
          </a>
          <a href="/octocat?achievement=pair-extraordinaire&amp;tab=achievements">
            <img class='achievement-badge-sidebar extra' src='https://github.githubassets.com/assets/pair-extraordinaire-bronze.png' alt='Achievement: Pair Extraordinaire' />
            <span class="Label achievement-tier-label">x2</span>
          </a>
          <a href="/octocat?achievement=starstruck&amp;tab=achievements">
            <img src="https://github.githubassets.com/assets/starstruck-default.png"
                 alt="Achievement: Starstruck (x2)"
                 class="achievement-badge-sidebar" />
          </a>
          <img src="https://github.githubassets.com/assets/galaxy-brain.png"
               alt="Achievement: Galaxy &amp; Brain"
               class="achievement-badge-sidebar" />
          <a href="/octocat?achievement=yolo&amp;tab=achievements">
            <img src="https://github.githubassets.com/assets/yolo.png"
                 alt="Achievement: YOLO"
                 data-tier="x2"
                 class="achievement-badge-sidebar"></a>
          <img src="https://github.githubassets.com/assets/title-fallback.png"
               title="Achievement: Title Fallback"
               class="achievement-badge-sidebar" />
          <img src="https://github.githubassets.com/assets/contributors.png"
               alt="Achievement: Contributor&#39;s Badge"
               class="achievement-badge-sidebar" />
          <img src="https://github.githubassets.com/assets/query.png?v=1&amp;x=2"
               alt="Achievement: Query &amp; Badge"
               aria-label="Achievement: Query &amp; More"
               class="achievement-badge-sidebar" />
          <a href="/octocat?achievement=quickdraw&amp;tab=achievements">
            <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                 alt="Achievement: Quickdraw"
                 class="achievement-badge-sidebar" />
          </a>
          <img src="https://evil.example/assets/badge.png" alt="Achievement: Evil" class="achievement-badge-sidebar" />
          <img src="javascript:alert(1)" alt="Achievement: XSS" class="achievement-badge-sidebar" />
          <img src="https://github.githubassets.com/assets/no-alt.png" class="achievement-badge-sidebar" />
          <img class="achievement-badge-sidebar" alt="Achievement: Missing Src" />
          <img class="achievement-badge-sidebar" alt="Achievement: Broken" src="https://github.githubassets.com/assets/broken.png"
          <a href="/octocat?achievement=after&amp;tab=achievements">
            <img src="https://github.githubassets.com/assets/after-malformed.png"
                 alt="Achievement: After Malformed"
                 class="achievement-badge-sidebar" />
          </a>
        </div>
    """.trimIndent()

    @Test
    fun parsesMultipleBadgesTiersEntitiesAndMalformedMarkup() {
        val achievements = parseProfileAchievements(multiBadgeHtml)

        assertEquals(
            listOf(
                Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png"),
                Achievement("Pull Shark", "x3", "https://github.githubassets.com/assets/pull-shark-silver.png"),
                Achievement("Pair Extraordinaire", "x2", "https://github.githubassets.com/assets/pair-extraordinaire-bronze.png"),
                Achievement("Starstruck", "x2", "https://github.githubassets.com/assets/starstruck-default.png"),
                Achievement("Galaxy & Brain", null, "https://github.githubassets.com/assets/galaxy-brain.png"),
                Achievement("YOLO", "x2", "https://github.githubassets.com/assets/yolo.png"),
                Achievement("Title Fallback", null, "https://github.githubassets.com/assets/title-fallback.png"),
                Achievement("Contributor's Badge", null, "https://github.githubassets.com/assets/contributors.png"),
                Achievement("Query & Badge", null, "https://github.githubassets.com/assets/query.png?v=1&x=2"),
                Achievement("After Malformed", null, "https://github.githubassets.com/assets/after-malformed.png")
            ),
            achievements
        )
        assertTrue(achievements.none { it.title == "Evil" || it.title == "XSS" })
        assertEquals(1, achievements.count { it.title == "Quickdraw" })
    }

    @Test
    fun parserReturnsEmptyForBlankOrUnrelatedHtml() {
        assertTrue(parseProfileAchievements("").isEmpty())
        assertTrue(parseProfileAchievements("   ").isEmpty())
        assertTrue(parseProfileAchievements("<html><body><img src=\"https://github.githubassets.com/a.png\" alt=\"Achievement: Nope\"></body></html>").isEmpty())
        assertTrue(parseProfileAchievements("<html><body>no badges</body></html>").isEmpty())
    }

    @Test
    fun trailingBadgeWithoutClosingAnchorOrNextImgDoesNotThrow() {
        val html = """
            <div class="achievements">
              <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                   alt="Achievement: Quickdraw"
                   class="achievement-badge-sidebar" />
            </div>
        """.trimIndent()

        assertEquals(
            listOf(Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png")),
            parseProfileAchievements(html)
        )
        assertEquals(
            ParsedProfileHtml(
                achievements = listOf(
                    Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png")
                )
            ),
            parseProfileHtml(html)
        )
        val withHighlights = """
            <div class="profile">
              <div class="achievements">
                <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                     alt="Achievement: Quickdraw"
                     class="achievement-badge-sidebar" />
              </div>
              <div class="border-top">
                <h2 class="h4 mb-2">Highlights</h2>
                <ul class="list-style-none">
                  <li class="mt-2"><span title="Label: Pro" class="Label Label--purple text-uppercase"> Pro </span></li>
                </ul>
              </div>
            </div>
        """.trimIndent()
        val parsed = parseProfileHtml(withHighlights)
        assertEquals(1, parsed.achievements.size)
        assertEquals(listOf(ProfileHighlightBadge("pro", "Pro")), parsed.highlights)
    }

    @Test
    fun decodesCommonAndNumericHtmlEntities() {
        assertEquals("Tom & Jerry's <badge> \"x\"\u00A0A B", decodeHtmlEntities("Tom &amp; Jerry&#39;s &lt;badge&gt; &quot;x&quot;&nbsp;A&#32;B"))
        assertEquals("&#xZZ;", decodeHtmlEntities("&#xZZ;"))
        assertEquals("Badge & More", decodeHtmlEntities("Badge &amp; More"))
        assertEquals("A😀B", decodeHtmlEntities("A&#128512;B"))
    }

    @Test
    fun achievementImageUrlValidationAllowsOnlyGithubAssetsHttps() {
        assertTrue(isAllowedAchievementImageUrl("https://github.githubassets.com/assets/quickdraw-default.png"))
        assertTrue(isAllowedAchievementImageUrl("https://foo.githubassets.com/assets/a.png?v=1"))
        assertFalse(isAllowedAchievementImageUrl(""))
        assertFalse(isAllowedAchievementImageUrl("http://github.githubassets.com/assets/a.png"))
        assertFalse(isAllowedAchievementImageUrl("https://evil.example/assets/a.png"))
        assertFalse(isAllowedAchievementImageUrl("https://githubassets.com.evil.example/a.png"))
        assertFalse(isAllowedAchievementImageUrl("https://github.githubassets.com@evil.example/a.png"))
        assertFalse(isAllowedAchievementImageUrl("javascript:alert(1)"))
        assertFalse(isAllowedAchievementImageUrl("data:image/png;base64,AAAA"))
        assertFalse(isAllowedAchievementImageUrl("//github.githubassets.com/assets/a.png"))
    }

    private val fullProfileHtml = """
        <a href="/alice?achievement=quickdraw&amp;tab=achievements">
          <img src="https://github.githubassets.com/assets/quickdraw-default.png"
               alt="Achievement: Quickdraw"
               class="achievement-badge-sidebar" />
        </a>
        <a href="/alice?achievement=pull-shark&amp;tab=achievements">
          <img src="https://github.githubassets.com/assets/pull-shark-silver.png"
               alt="Achievement: Pull Shark"
               class="achievement-badge-sidebar" />
          <span class="Label achievement-tier-label">x3</span>
        </a>
        <div class="border-top">
          <h2 class="h4 mb-2">Highlights</h2>
          <ul class="list-style-none">
            <li class="mt-2">
              <svg class="octicon octicon-star"><path d="M8 0"></path></svg>
              <span title="Label: Pro" class="Label Label--purple text-uppercase"> Pro </span>
            </li>
            <li class="mt-2">
              <a href="https://docs.github.com/developers/overview/github-developer-program">
                <svg class="octicon octicon-cpu"><path d="M6 0"></path></svg>
                Developer Program Member
              </a>
            </li>
          </ul>
        </div>
    """.trimIndent()

    private val fullProfileAchievements = listOf(
        Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png"),
        Achievement("Pull Shark", "x3", "https://github.githubassets.com/assets/pull-shark-silver.png")
    )

    private val fullProfileHighlights = listOf(
        ProfileHighlightBadge("pro", "Pro"),
        ProfileHighlightBadge("developer_program_member", "Developer Program Member")
    )

    @Test
    fun profileLoadDoesNotWaitForHtmlAndAchievementsLoadSeparately() = runTest {
        var htmlRequests = 0
        var graphQlRequests = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> {
                    graphQlRequests += 1
                    respond(
                        content = profileJson("alice"),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                "/alice" -> {
                    htmlRequests += 1
                    respond(
                        content = fullProfileHtml,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/html")
                    )
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = withContext(Dispatchers.Default) {
            withTimeout(5_000) { repo.getUserProfile("alice").getOrThrow() }
        }

        assertEquals("Alice", profile.name)
        assertTrue(profile.achievements.isEmpty())
        assertTrue(profile.highlightBadges.isEmpty())
        assertEquals(1, graphQlRequests)
        assertEquals(0, htmlRequests)

        val enriched = withContext(Dispatchers.Default) {
            withTimeout(5_000) { repo.loadUserProfileAchievements("alice").getOrThrow() }
        }
        assertEquals(fullProfileAchievements, enriched.achievements)
        assertEquals(fullProfileHighlights, enriched.highlightBadges)
        assertEquals(1, htmlRequests)

        // Successful HTML results are cached and merged into later profile reads with no extra request.
        val cached = repo.getUserProfile("alice").getOrThrow()
        assertEquals(fullProfileAchievements, cached.achievements)
        assertEquals(fullProfileHighlights, cached.highlightBadges)
        assertEquals(fullProfileAchievements, repo.peekUserProfile("alice")?.achievements)
        val normalizedCacheHit = repo.loadUserProfileAchievements("@ALICE").getOrThrow()
        assertEquals(fullProfileAchievements, normalizedCacheHit.achievements)
        assertEquals(1, graphQlRequests)
        assertEquals(1, htmlRequests)
    }

    @Test
    fun parsesProHighlightFromMojomboLikeHtml() {
        val html = """
            <div class="border-top color-border-muted tmp-pt-3 tmp-mt-3 d-none d-md-block">
              <h2 class="h4 mb-2">Highlights</h2>
              <ul class="list-style-none"><li class="mt-2">
                <svg aria-hidden="true" data-component="Octicon" height="16" viewBox="0 0 16 16"
                     width="16" data-view-component="true" class="octicon octicon-star color-fg-muted">
                  <path d="M8 .25a.75.75 0 0 1 .673.418l1.882 3.815z"></path>
                </svg>
                <span title="Label: Pro" data-view-component="true" class="Label Label--purple text-uppercase">
                  Pro
                </span>
              </li></ul>
            </div>
        """.trimIndent()

        val highlights = parseProfileHighlights(html)

        assertEquals(listOf(ProfileHighlightBadge("pro", "Pro")), highlights)
        assertEquals(ParsedProfileHtml(highlights = highlights), parseProfileHtml(html))
    }

    @Test
    fun nonProProfileHighlightsYieldNoProBadge() {
        val developerProgramHtml = """
            <div class="border-top">
              <h2 class="h4 mb-2">Highlights</h2>
              <ul class="list-style-none"><li class="mt-2">
                <a class="Link--primary" href="https://docs.github.com/developers/overview/github-developer-program">
                  <svg aria-hidden="true" class="octicon octicon-cpu color-fg-muted mr-1 tmp-mr-1">
                    <path d="M6.5.75V2h3V.75a.75.75 0 0 1 1.5 0V2z"></path>
                  </svg>Developer Program Member
                </a>
              </li></ul>
            </div>
        """.trimIndent()

        val highlights = parseProfileHighlights(developerProgramHtml)
        assertEquals(
            listOf(ProfileHighlightBadge("developer_program_member", "Developer Program Member")),
            highlights
        )
        assertTrue(highlights.none { it.id == "pro" })
        assertTrue(parseProfileHighlights("<html><body>No Highlights section</body></html>").isEmpty())
        assertTrue(parseProfileHighlights("<div><h2>Contribution activity</h2></div>").isEmpty())
    }

    @Test
    fun parsesCombinedHighlightsDeduplicatedWithEntities() {
        val html = """
            <h2 class="mb-2 h4">Highlights</h2>
            <ul class="list-style-none">
              <li class="mt-2">
                <span title="Label: Pro" class="Label Label--purple text-uppercase"> Pro </span>
              </li>
              <li class="mt-2">
                <a href="#"><svg class="octicon octicon-cpu"><path d="M0"></path></svg>Developer Program Member</a>
              </li>
              <li class="mt-2">
                <a href="#"><svg class="octicon octicon-mortar-board"><path d="M0"></path></svg>GitHub Campus Expert</a>
              </li>
              <li class="mt-2">
                <a href="#"><svg class="octicon octicon-star"><path d="M0"></path></svg>GitHub Star</a>
              </li>
              <li class="mt-2">
                <a href="#"><svg class="octicon octicon-shield"><path d="M0"></path></svg>Security Bug Bounty Hunter</a>
              </li>
              <li class="mt-2">
                <span title="Label: Security &amp; Advisory Credit"></span>
              </li>
              <li class="mt-2">
                <span title="Label: Pro">Pro</span>
              </li>
            </ul>
        """.trimIndent()

        val highlights = parseProfileHighlights(html)

        assertEquals(
            listOf(
                ProfileHighlightBadge("pro", "Pro"),
                ProfileHighlightBadge("developer_program_member", "Developer Program Member"),
                ProfileHighlightBadge("campus_expert", "GitHub Campus Expert"),
                ProfileHighlightBadge("github_star", "GitHub Star"),
                ProfileHighlightBadge("security_bug_bounty_hunter", "Security Bug Bounty Hunter"),
                ProfileHighlightBadge("security_advisory_credit", "Security & Advisory Credit")
            ),
            highlights
        )
    }

    @Test
    fun readmeHighlightsHeadingIsNotScrapedAsOfficialHighlights() {
        val readmeSpoof = """
            <article class="markdown-body entry-content container-lg" itemprop="text">
              <div class="markdown-heading">
                <h2 tabindex="-1" class="heading-element" dir="auto">Highlights</h2>
              </div>
              <ul>
                <li><span title="Label: Pro">Pro</span></li>
                <li>GitHub Star</li>
                <li>Developer Program Member</li>
              </ul>
            </article>
        """.trimIndent()
        assertTrue(parseProfileHighlights(readmeSpoof).isEmpty())

        val plainReadmeHeadingInsideMarkdownBody = """
            <article class="markdown-body entry-content">
              <h2>Highlights</h2>
              <ul class="list-style-none">
                <li><span title="Label: Pro">Pro</span></li>
              </ul>
            </article>
        """.trimIndent()
        assertTrue(parseProfileHighlights(plainReadmeHeadingInsideMarkdownBody).isEmpty())

        val headingWithSpoofClass = """
            <h2 class="heading-element mb-2">Highlights</h2>
            <ul class="list-style-none"><li><span title="Label: Pro">Pro</span></li></ul>
        """.trimIndent()
        assertTrue(parseProfileHighlights(headingWithSpoofClass).isEmpty())

        val nestedMarkdownBodyReadme = """
            <main>
              <div class="markdown-body entry-content">
                <div class="readme-block">Closed README block</div>
                <div class="inner-wrapper">
                  <div class="code-block">
                    <h2>Highlights</h2>
                    <ul class="list-style-none">
                      <li><span title="Label: Pro">Pro</span></li>
                    </ul>
                  </div>
                </div>
              </div>
              <aside class="sidebar">
                <h2>Highlights</h2>
                <ul class="list-style-none">
                  <li><span title="Label: Developer Program Member">Developer Program Member</span></li>
                </ul>
              </aside>
            </main>
        """.trimIndent()
        assertEquals(
            listOf(ProfileHighlightBadge("developer_program_member", "Developer Program Member")),
            parseProfileHighlights(nestedMarkdownBodyReadme)
        )

        val readmeOnlyWithClosedInnerDiv = """
            <div class="markdown-body entry-content">
              <div class="wrapper">
                <div class="closed-inner">Closed inner block</div>
                <h2>Highlights</h2>
                <ul class="list-style-none">
                  <li><span title="Label: Pro">Pro</span></li>
                </ul>
              </div>
            </div>
        """.trimIndent()
        assertTrue(parseProfileHighlights(readmeOnlyWithClosedInnerDiv).isEmpty())

        val selfClosingContainerBeforeSidebar = """
            <div class="markdown-body entry-content">
              <div class="decorative-spacer" />
              <h2>Highlights</h2>
              <ul class="list-style-none">
                <li><span title="Label: Pro">Pro</span></li>
              </ul>
            </div>
            <aside class="sidebar">
              <h2>Highlights</h2>
              <ul class="list-style-none">
                <li><span title="Label: GitHub Star">GitHub Star</span></li>
              </ul>
            </aside>
        """.trimIndent()
        assertEquals(
            listOf(ProfileHighlightBadge("github_star", "GitHub Star")),
            parseProfileHighlights(selfClosingContainerBeforeSidebar)
        )

        val markdownBodyLikeComponentClass = """
            <div class="markdown-body-container">
              <h2>Highlights</h2>
              <ul class="list-style-none">
                <li><span title="Label: Pro">Pro</span></li>
              </ul>
            </div>
        """.trimIndent()
        assertEquals(
            listOf(ProfileHighlightBadge("pro", "Pro")),
            parseProfileHighlights(markdownBodyLikeComponentClass)
        )
    }

    @Test
    fun fallbackHighlightsAreBoundedAndOnlyUseExplicitTitleLabels() {
        val html = """
            <div class="sidebar">
              <h2 class="h4 mb-2">Highlights</h2>
              <div class="broken">
                <span title="Label: Pro">Pro</span>
                <span>Fake Badge Without Title</span>
              </div>
              <h2>Next Section</h2>
              <span title="Label: GitHub Star">GitHub Star</span>
              <div><span title="Label: Campus Expert">Campus Expert</span></div>
            </div>
        """.trimIndent()

        val highlights = parseProfileHighlights(html)

        assertEquals(listOf(ProfileHighlightBadge("pro", "Pro")), highlights)
    }

    @Test
    fun malformedOrMissingHighlightsDoNotCrashOrInventBadges() {
        assertEquals(emptyList(), parseProfileHighlights(""))
        assertEquals(emptyList(), parseProfileHighlights("<h2>Highlights</h2>"))
        assertEquals(emptyList(), parseProfileHighlights("<h2>Highlights</h2><ul><li>"))
        assertEquals(emptyList(), parseProfileHighlights("""<h2>Highlights</h2><ul><li><svg class="octicon"><path d="M0"/></svg></li></ul>"""))
        assertEquals(emptyList(), parseProfileHighlights("""<h2>Highlights</h2><ul><li><span></span></li></ul>"""))

        val fallback = parseProfileHighlights(
            """<h2>Highlights</h2><div class="broken"><span title="Label: Pro">Pro</span></div>"""
        )
        assertEquals(listOf(ProfileHighlightBadge("pro", "Pro")), fallback)

        val unclosedList = parseProfileHighlights(
            """<h2>Highlights</h2><ul><li class="mt-2"><span title="Label: Pro">Pro</span>"""
        )
        assertEquals(listOf(ProfileHighlightBadge("pro", "Pro")), unclosedList)
    }

    @Test
    fun transientHtmlFailureIsNotCachedAndRetriesOnNextLoad() = runTest {
        var htmlMode = "rate-limit"
        var htmlRequests = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = profileJson("alice"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/alice" -> {
                    htmlRequests += 1
                    when (htmlMode) {
                        "rate-limit" -> respond(
                            content = "rate limited",
                            status = HttpStatusCode.TooManyRequests,
                            headers = headersOf(HttpHeaders.ContentType, "text/plain")
                        )
                        "exception" -> throw IllegalStateException("connection reset")
                        else -> respond(
                            content = fullProfileHtml,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "text/html")
                        )
                    }
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = withContext(Dispatchers.Default) { repo.getUserProfile("alice").getOrThrow() }
        assertEquals("Alice", profile.name)
        assertTrue(profile.achievements.isEmpty())
        assertEquals(0, htmlRequests)

        assertTrue(withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("alice") }.isFailure)
        assertEquals(1, htmlRequests)
        assertTrue(repo.getUserProfile("alice").getOrThrow().achievements.isEmpty())

        htmlMode = "exception"
        assertTrue(withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("alice") }.isFailure)
        assertEquals(2, htmlRequests)

        htmlMode = "ok"
        val recovered = withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("alice").getOrThrow() }
        assertEquals(fullProfileAchievements, recovered.achievements)
        assertEquals(fullProfileHighlights, recovered.highlightBadges)
        assertEquals(3, htmlRequests)
    }

    @Test
    fun htmlRequestTimeoutDoesNotBlockProfileAndRetriesLater() = runTest {
        var htmlMode = "timeout"
        var htmlRequests = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = profileJson("alice"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/alice" -> {
                    htmlRequests += 1
                    if (htmlMode == "timeout") {
                        delay(10_000)
                        respond(
                            content = "<html></html>",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "text/html")
                        )
                    } else {
                        respond(
                            content = fullProfileHtml,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "text/html")
                        )
                    }
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine, timeoutMs = 100)

        val profile = withContext(Dispatchers.Default) { repo.getUserProfile("alice").getOrThrow() }

        assertEquals("Alice", profile.name)
        assertTrue(profile.achievements.isEmpty())
        assertEquals(0, htmlRequests)

        val timedOut = withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("alice") }
        assertTrue(timedOut.isFailure)
        assertEquals(1, htmlRequests)
        assertEquals("Alice", withContext(Dispatchers.Default) { repo.getUserProfile("alice").getOrThrow().name })

        htmlMode = "ok"
        val recovered = withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("alice").getOrThrow() }
        assertEquals(fullProfileAchievements, recovered.achievements)
        assertEquals(fullProfileHighlights, recovered.highlightBadges)
        assertEquals(2, htmlRequests)
    }

    @Test
    fun unclosedInnerDivInsideMarkdownBodyDoesNotHideSidebarHighlights() {
        val html = """
            <article class="markdown-body entry-content">
              <div class="readme-block">
                <h2>Highlights</h2>
                <ul class="list-style-none">
                  <li><span title="Label: Pro">Pro</span></li>
                </ul>
            </article>
            <aside class="sidebar">
              <h2>Highlights</h2>
              <ul class="list-style-none">
                <li><span title="Label: GitHub Star">GitHub Star</span></li>
                <li><span title="Label: Pro">Pro</span></li>
              </ul>
            </aside>
        """.trimIndent()

        assertEquals(
            listOf(
                ProfileHighlightBadge("github_star", "GitHub Star"),
                ProfileHighlightBadge("pro", "Pro")
            ),
            parseProfileHighlights(html)
        )
    }

    @Test
    fun directHtmlFetchReturnsNullOnNonSuccessOrTimeout() = runTest {
        var mode = "failure"
        val engine = MockEngine { request ->
            when (mode) {
                "failure" -> respond("nope", HttpStatusCode.InternalServerError)
                else -> {
                    delay(10_000)
                    respond("<html></html>", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html"))
                }
            }
        }
        val http = createClient(engine)

        assertNull(fetchProfileAchievementsHtml(http, "alice", timeoutMs = 50))

        mode = "timeout"
        val timeoutStart = testScheduler.currentTime
        assertNull(fetchProfileAchievementsHtml(http, "alice", timeoutMs = 30))
        assertEquals(timeoutStart + 30L, testScheduler.currentTime)
    }

    @Test
    fun directHtmlFetchRejectsDeclaredContentLengthOverCap() = runTest {
        val engine = MockEngine { _ ->
            respond(
                content = "<html></html>",
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("text/html"),
                    HttpHeaders.ContentLength to listOf("1001")
                )
            )
        }
        val http = createClient(engine)

        withContext(Dispatchers.Default) {
            assertNull(fetchProfileAchievementsHtml(http, "alice", timeoutMs = 1_000, maxChars = 1_000))
        }

        val atCapEngine = MockEngine { _ ->
            respond(
                content = "0123456789",
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("text/html"),
                    HttpHeaders.ContentLength to listOf("10")
                )
            )
        }
        withContext(Dispatchers.Default) {
            assertEquals(
                "0123456789",
                fetchProfileAchievementsHtml(createClient(atCapEngine), "alice", timeoutMs = 1_000, maxChars = 10)
            )
        }
    }

    @Test
    fun directHtmlFetchEnforcesCharCapIncrementallyWithoutContentLength() = runTest {
        fun streamingEngine(chunks: List<ByteArray>): MockEngine = MockEngine { _ ->
            val channel = ByteChannel()
            for (chunk in chunks) {
                channel.writeFully(chunk)
                channel.flush()
            }
            channel.flushAndClose()
            respond(
                content = channel,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "text/html")
            )
        }

        val exact = "0123456789".encodeToByteArray()
        val exactText = withContext(Dispatchers.Default) {
            fetchProfileAchievementsHtml(
                createClient(streamingEngine(listOf(exact.copyOfRange(0, 4), exact.copyOfRange(4, exact.size)))),
                "alice",
                timeoutMs = 1_000,
                maxChars = 10
            )
        }
        assertEquals("0123456789", exactText)

        val over = "0123456789A".encodeToByteArray()
        val overText = withContext(Dispatchers.Default) {
            fetchProfileAchievementsHtml(
                createClient(streamingEngine(listOf(over.copyOfRange(0, 5), over.copyOfRange(5, over.size)))),
                "alice",
                timeoutMs = 1_000,
                maxChars = 10
            )
        }
        assertNull(overText)
    }

    @Test
    fun directHtmlFetchDecodesUtf8SplitAcrossStreamChunks() = runTest {
        val payload = "<p>日本語✓🚀</p>"
        val bytes = payload.encodeToByteArray()
        val chunkSizes = listOf(1, 2, 3, 1, 4, 2, 3)
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        var index = 0
        while (offset < bytes.size) {
            val size = minOf(chunkSizes[index % chunkSizes.size], bytes.size - offset)
            chunks += bytes.copyOfRange(offset, offset + size)
            offset += size
            index++
        }
        val engine = MockEngine { _ ->
            val channel = ByteChannel()
            for (chunk in chunks) {
                channel.writeFully(chunk)
                channel.flush()
            }
            channel.flushAndClose()
            respond(
                content = channel,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "text/html")
            )
        }

        assertEquals(
            payload,
            withContext(Dispatchers.Default) {
                fetchProfileAchievementsHtml(createClient(engine), "alice", timeoutMs = 1_000, maxChars = 1_024)
            }
        )
    }

    @Test
    fun productionNetworkConfigKeepsTokenAndApiVersionOffProfileHtml() = runTest {
        var graphQlAuthorization: String? = null
        var graphQlApiVersion: String? = null
        var htmlAuthorization: String? = "unset"
        var htmlApiVersion: String? = "unset"
        var htmlAccept: String? = null
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> {
                    graphQlAuthorization = request.headers[HttpHeaders.Authorization]
                    graphQlApiVersion = request.headers["X-GitHub-Api-Version"]
                    respond(
                        content = profileJson("alice"),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                "/alice" -> {
                    htmlAuthorization = request.headers[HttpHeaders.Authorization]
                    htmlApiVersion = request.headers["X-GitHub-Api-Version"]
                    htmlAccept = request.headers[HttpHeaders.Accept]
                    respond(
                        content = "<html><body>no badges</body></html>",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/html")
                    )
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val sessionManager = SessionManager(AchievementsTestTokenStore(), DeviceFlowClient(HttpClient(engine)))
        sessionManager.initialize()
        val http = GitHubNetworkConfig(sessionManager).createHttpClient(engine)
        val repo = GitHubRepository(sessionManager = sessionManager, httpClient = http)

        withContext(Dispatchers.Default) {
            repo.getUserProfile("alice").getOrThrow()
            repo.loadUserProfileAchievements("alice").getOrThrow()
        }

        assertEquals("Bearer tok_achievements", graphQlAuthorization)
        assertEquals("2022-11-28", graphQlApiVersion)
        assertNull(htmlAuthorization)
        assertNull(htmlApiVersion)
        assertEquals("text/html", htmlAccept?.substringBefore(','))
    }

    @Test
    fun concurrentProfileLoadsShareOneGraphQlAndConcurrentAchievementLoadsShareOneHtmlRequest() = runTest {
        val graphQlStarted = CompletableDeferred<Unit>()
        val releaseGraphQl = CompletableDeferred<Unit>()
        val htmlStarted = CompletableDeferred<Unit>()
        val releaseHtml = CompletableDeferred<Unit>()
        var graphQlRequests = 0
        var htmlRequests = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath.lowercase()) {
                "/graphql" -> {
                    graphQlRequests += 1
                    graphQlStarted.complete(Unit)
                    releaseGraphQl.await()
                    respond(
                        content = profileJson("torvalds", "Linus"),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                "/torvalds" -> {
                    htmlRequests += 1
                    htmlStarted.complete(Unit)
                    releaseHtml.await()
                    respond(
                        content = """
                            <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                                 alt="Achievement: Quickdraw"
                                 class="achievement-badge-sidebar" />
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/html")
                    )
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        withContext(Dispatchers.Default) {
            val first = async { repo.getUserProfile("Torvalds") }
            val second = async { repo.getUserProfile("@torvalds") }
            graphQlStarted.await()
            delay(50)
            releaseGraphQl.complete(Unit)
            val firstProfile = first.await().getOrThrow()
            val secondProfile = second.await().getOrThrow()
            assertEquals("Linus", firstProfile.name)
            assertEquals("Linus", secondProfile.name)
            assertTrue(firstProfile.achievements.isEmpty())
            assertEquals(0, htmlRequests)

            val firstEnriched = async { repo.loadUserProfileAchievements("Torvalds") }
            val secondEnriched = async { repo.loadUserProfileAchievements("@torvalds") }
            htmlStarted.await()
            delay(50)
            releaseHtml.complete(Unit)
            val expected = listOf(
                Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png")
            )
            assertEquals(expected, firstEnriched.await().getOrThrow().achievements)
            assertEquals(expected, secondEnriched.await().getOrThrow().achievements)
        }
        assertEquals(1, graphQlRequests)
        assertEquals(1, htmlRequests)
    }

    @Test
    fun profileCacheAndFollowInvalidationNormalizeLoginCaseAndPrefix() = runTest {
        var graphQlRequests = 0
        var htmlRequests = 0
        val paths = TestRequestLog()
        val engine = MockEngine { request ->
            paths.record(request.url.encodedPath)
            when {
                request.url.encodedPath == "/graphql" -> {
                    graphQlRequests += 1
                    respond(
                        content = profileJson("torvalds", "Linus"),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                request.url.encodedPath.equals("/torvalds", ignoreCase = true) -> {
                    htmlRequests += 1
                    respond(
                        content = "<html><body>no badges</body></html>",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/html")
                    )
                }
                request.url.encodedPath.equals("/user/following/torvalds", ignoreCase = true) -> {
                    respond("", HttpStatusCode.NoContent)
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = withContext(Dispatchers.Default) { repo.getUserProfile("Torvalds").getOrThrow() }

        assertEquals("torvalds", profile.login)
        assertEquals(1, graphQlRequests)
        assertEquals(0, htmlRequests)
        assertNotNull(repo.peekUserProfile("torvalds"))
        assertNotNull(repo.peekUserProfile("@TORVALDS"))

        val enriched = withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("@torvalds").getOrThrow() }
        assertEquals("torvalds", enriched.login)
        assertEquals(1, htmlRequests)

        val cached = withContext(Dispatchers.Default) { repo.getUserProfile("@torvalds").getOrThrow() }
        assertEquals("torvalds", cached.login)
        assertEquals(1, graphQlRequests)
        assertEquals(1, htmlRequests)

        repo.clearMemoryCaches()
        assertNull(repo.peekUserProfile("torvalds"))
        withContext(Dispatchers.Default) {
            repo.getUserProfile("torvalds").getOrThrow()
            repo.loadUserProfileAchievements("torvalds").getOrThrow()
        }
        assertEquals(2, graphQlRequests)
        assertEquals(2, htmlRequests)

        repo.setFollowingUser("@TORVALDS", follow = true).getOrThrow()
        assertNull(repo.peekUserProfile("torvalds"))
        assertTrue(paths.values().any { it.equals("/user/following/torvalds", ignoreCase = true) })
    }

    @Test
    fun organizationProfileNeverRequestsHtmlOrRestFallback() = runTest {
        val paths = TestRequestLog()
        val engine = MockEngine { request ->
            paths.record(request.url.encodedPath)
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = """
                        {
                          "data": {
                            "user": null,
                            "organization": {
                              "login": "JetBrains",
                              "name": "JetBrains",
                              "avatarUrl": "https://avatars/jb.png",
                              "url": "https://github.com/JetBrains",
                              "repositories": { "totalCount": 400 }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = withContext(Dispatchers.Default) { repo.getUserProfile("JetBrains").getOrThrow() }
        assertTrue(profile.isOrganization)
        val loaded = withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("JetBrains").getOrThrow() }
        assertTrue(loaded.isOrganization)
        assertTrue(loaded.achievements.isEmpty())
        assertTrue(loaded.highlightBadges.isEmpty())
        assertEquals(listOf("/graphql"), paths.values())
    }

    @Test
    fun unknownLoginSkipsRestFallbackAndHtmlRequests() = runTest {
        val paths = TestRequestLog()
        val engine = MockEngine { request ->
            paths.record(request.url.encodedPath)
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = """
                        {
                          "data": { "user": null, "organization": null },
                          "errors": [
                            {
                              "type": "NOT_FOUND",
                              "path": ["user"],
                              "message": "Could not resolve to a User with the login of 'ghost'."
                            },
                            {
                              "type": "NOT_FOUND",
                              "path": ["organization"],
                              "message": "Could not resolve to an Organization with the login of 'ghost'."
                            }
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val failure = withContext(Dispatchers.Default) { repo.getUserProfile("ghost").exceptionOrNull() }
        assertTrue(failure is GitHubApiException)
        assertEquals(404, failure.statusCode)
        assertEquals(listOf("/graphql"), paths.values())

        assertTrue(withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("ghost") }.isFailure)
        assertTrue(paths.values().all { it == "/graphql" })
    }

    @Test
    fun repositoryForgejoProfileDoesNotFetchGithubHtml() = runTest {
        val requestedUrls = TestRequestLog()
        val engine = MockEngine { request ->
            requestedUrls.record("${request.url.host}${request.url.encodedPath}")
            when (request.url.encodedPath) {
                "/api/v1/users/gitea-user" -> respond(
                    content = """
                        {
                          "id": 7,
                          "login": "gitea-user",
                          "full_name": "Gitea User",
                          "avatar_url": "https://gitea.example/avatars/u.png",
                          "followers_count": 12,
                          "following_count": 4
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/api/v1/user/following/gitea-user" -> respond("", HttpStatusCode.NoContent)
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val store = AchievementsTestTokenStore(
            AuthSession(
                accessToken = "fg_token",
                userLogin = "gitea-user",
                providerType = ProviderType.FORGEJO_GITEA,
                baseUrl = "https://gitea.example",
                apiBaseUrl = "https://gitea.example/api/v1"
            )
        )
        val http = createClient(engine)
        val sessionManager = SessionManager(store, DeviceFlowClient(http))
        sessionManager.initialize()
        val repo = GitHubRepository(sessionManager = sessionManager, httpClient = http)

        val profile = repo.getUserProfile("gitea-user").getOrThrow()
        val loaded = repo.loadUserProfileAchievements("gitea-user").getOrThrow()

        assertEquals("Gitea User", profile.name)
        assertEquals("Gitea User", loaded.name)
        assertEquals(12, profile.followersCount)
        assertTrue(profile.achievements.isEmpty())
        assertTrue(profile.highlightBadges.isEmpty())
        val recordedUrls = requestedUrls.values()
        assertEquals(
            listOf(
                "gitea.example/api/v1/users/gitea-user",
                "gitea.example/api/v1/user/following/gitea-user"
            ),
            recordedUrls
        )
        assertTrue(recordedUrls.none { it.startsWith("github.com") || it.contains("/graphql") })
    }

    @Test
    fun localProfileMakesNoHttpRequestsAndHasNoAchievements() = runTest {
        val requestedUrls = TestRequestLog()
        val engine = MockEngine { request ->
            requestedUrls.record("${request.url.host}${request.url.encodedPath}")
            error("Unexpected path: ${request.url.encodedPath}")
        }
        val http = createClient(engine)
        val store = AchievementsTestTokenStore(
            AuthSession(
                accessToken = "local",
                userLogin = "local",
                providerType = ProviderType.LOCAL
            )
        )
        val sessionManager = SessionManager(store, DeviceFlowClient(http))
        sessionManager.initialize()
        val repo = GitHubRepository(sessionManager = sessionManager, httpClient = http)

        val profile = repo.getUserProfile("someone").getOrThrow()
        val loaded = repo.loadUserProfileAchievements("someone").getOrThrow()

        assertEquals("someone", profile.login)
        assertEquals("someone", loaded.login)
        assertTrue(profile.achievements.isEmpty())
        assertTrue(loaded.achievements.isEmpty())
        assertTrue(requestedUrls.values().isEmpty())
    }
}
