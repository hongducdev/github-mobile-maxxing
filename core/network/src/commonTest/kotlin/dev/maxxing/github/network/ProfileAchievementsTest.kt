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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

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

    @Test
    fun fetchesProfileHtmlInParallelWithGraphQlAndCachesAchievements() = runTest {
        val graphQlStarted = CompletableDeferred<Unit>()
        val htmlStarted = CompletableDeferred<Unit>()
        var htmlRequests = 0
        var graphQlRequests = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> {
                    graphQlRequests += 1
                    graphQlStarted.complete(Unit)
                    htmlStarted.await()
                    respond(
                        content = profileJson("alice"),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                "/alice" -> {
                    htmlRequests += 1
                    htmlStarted.complete(Unit)
                    graphQlStarted.await()
                    respond(
                        content = """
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
                        """.trimIndent(),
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
        assertEquals(
            listOf(
                Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png"),
                Achievement("Pull Shark", "x3", "https://github.githubassets.com/assets/pull-shark-silver.png")
            ),
            profile.achievements
        )
        assertEquals(
            listOf(
                ProfileHighlightBadge("pro", "Pro"),
                ProfileHighlightBadge("developer_program_member", "Developer Program Member")
            ),
            profile.highlightBadges
        )
        assertEquals(1, graphQlRequests)
        assertEquals(1, htmlRequests)

        val cached = repo.getUserProfile("alice").getOrThrow()
        assertEquals(profile.achievements, cached.achievements)
        assertEquals(profile.highlightBadges, cached.highlightBadges)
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
    fun rateLimitedProfileHtmlReturnsEmptyAchievementsAndProfileSucceeds() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = profileJson("alice"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/alice" -> respond(
                    content = "rate limited",
                    status = HttpStatusCode.TooManyRequests,
                    headers = headersOf(HttpHeaders.ContentType, "text/plain")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = repo.getUserProfile("alice").getOrThrow()

        assertEquals("Alice", profile.name)
        assertTrue(profile.achievements.isEmpty())
    }

    @Test
    fun htmlRequestFailureReturnsEmptyAchievementsAndProfileSucceeds() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = profileJson("alice"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/alice" -> throw IllegalStateException("connection reset")
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = repo.getUserProfile("alice").getOrThrow()

        assertEquals("Alice", profile.name)
        assertTrue(profile.achievements.isEmpty())
    }

    @Test
    fun htmlRequestTimeoutReturnsEmptyAchievementsAndProfileStillSucceeds() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = profileJson("alice"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/alice" -> {
                    delay(10_000)
                    respond(
                        content = "<html></html>",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/html")
                    )
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine, timeoutMs = 50)

        val profile = repo.getUserProfile("alice").getOrThrow()

        assertEquals("Alice", profile.name)
        assertTrue(profile.achievements.isEmpty())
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
        val started = TimeSource.Monotonic.markNow()
        assertNull(fetchProfileAchievementsHtml(http, "alice", timeoutMs = 30))
        val elapsedMs = started.elapsedNow().inWholeMilliseconds
        assertTrue(elapsedMs < 2_000, "timeout should cap the fetch, took ${elapsedMs}ms")
    }

    @Test
    fun localProfileMakesNoHttpRequestsAndHasNoAchievements() = runTest {
        var requests = 0
        val engine = MockEngine { request ->
            requests += 1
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

        assertEquals("someone", profile.login)
        assertTrue(profile.achievements.isEmpty())
        assertEquals(0, requests)
    }
}
