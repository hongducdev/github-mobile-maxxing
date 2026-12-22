package dev.maxxing.github.network

import dev.maxxing.github.auth.DeviceFlowClient
import dev.maxxing.github.auth.NotificationPreferences
import dev.maxxing.github.auth.SessionManager
import dev.maxxing.github.auth.ThemePreferences
import dev.maxxing.github.auth.TokenStore
import dev.maxxing.github.model.Achievement
import dev.maxxing.github.model.AuthSession
import dev.maxxing.github.model.ProfileHighlightBadge
import dev.maxxing.github.model.SocialAccount
import dev.maxxing.github.model.UserProfile
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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

private class ProfileDetailsTokenStore : TokenStore {
    var session: AuthSession? = AuthSession("tok_profile_details", userLogin = "octocat")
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

class UserProfileGraphQlTest {

    private fun createClient(engine: MockEngine): HttpClient = HttpClient(engine) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
    }

    private suspend fun createRepository(engine: MockEngine): GitHubRepository {
        val http = createClient(engine)
        val sessionManager = SessionManager(ProfileDetailsTokenStore(), DeviceFlowClient(http))
        sessionManager.initialize()
        return GitHubRepository(sessionManager, httpClient = http)
    }

    private suspend fun loadProfile(repo: GitHubRepository, login: String): UserProfile =
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { repo.getUserProfile(login).getOrThrow() }
        }

    @Test
    fun graphQlProfileParsesSocialProvidersFlagsEmailAndCounts() = runTest {
        var capturedBody = ""
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> {
                    capturedBody = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                    respond(
                        content = """
                            {
                              "data": {
                                "user": {
                                  "login": "torvalds",
                                  "name": "Linus Torvalds",
                                  "avatarUrl": "https://avatars/torvalds.png",
                                  "bio": "Creator of Linux",
                                  "company": "Linux Foundation",
                                  "location": "Portland, OR",
                                  "websiteUrl": "https://kernel.org",
                                  "twitterUsername": "torvalds",
                                  "email": "torvalds@example.com",
                                  "createdAt": "2011-09-03T15:26:22Z",
                                  "url": "https://github.com/torvalds",
                                  "viewerIsFollowing": true,
                                  "isDeveloperProgramMember": true,
                                  "isCampusExpert": false,
                                  "isGitHubStar": true,
                                  "followers": { "totalCount": 210000 },
                                  "following": { "totalCount": 3 },
                                  "repositories": { "totalCount": 8 },
                                  "gists": { "totalCount": 2 },
                                  "socialAccounts": {
                                    "nodes": [
                                      { "provider": "TWITTER", "url": "https://x.com/torvalds", "displayName": "@torvalds" },
                                      { "provider": "FACEBOOK", "url": "https://facebook.com/torvalds", "displayName": "Linus" },
                                      { "provider": "LINKEDIN", "url": "https://linkedin.com/in/torvalds", "displayName": null },
                                      { "provider": "BLUESKY", "url": "https://bsky.app/profile/torvalds", "displayName": "" },
                                      { "provider": "MASTODON", "url": "https://mastodon.social/@torvalds", "displayName": "Toots" },
                                      { "provider": "THREADS", "url": "https://threads.net/@torvalds", "displayName": null }
                                    ]
                                  }
                                },
                                "organization": null
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                "/torvalds" -> {
                    assertEquals("text/html", request.headers[HttpHeaders.Accept]?.substringBefore(','))
                    respond(
                        content = """
                            <div class="achievements">
                              <a href="/torvalds?achievement=quickdraw&amp;tab=achievements">
                                <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                                     alt="Achievement: Quickdraw"
                                     class="achievement-badge-sidebar" />
                              </a>
                              <a href="/torvalds?achievement=pull-shark&amp;tab=achievements">
                                <img src="https://github.githubassets.com/assets/pull-shark-silver.png"
                                     alt="Achievement: Pull Shark"
                                     class="achievement-badge-sidebar" />
                                <span class="Label achievement-tier-label">x3</span>
                              </a>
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

        val profile = loadProfile(repo, "torvalds")

        assertTrue(capturedBody.contains("socialAccounts(first: 20)"))
        assertTrue(capturedBody.contains("organization(login:"))
        assertTrue(capturedBody.contains("\"login\":\"torvalds\""))
        assertEquals("torvalds", profile.login)
        assertEquals("Linus Torvalds", profile.name)
        assertEquals("https://avatars/torvalds.png", profile.avatarUrl)
        assertEquals("Creator of Linux", profile.bio)
        assertEquals("Linux Foundation", profile.company)
        assertEquals("Portland, OR", profile.location)
        assertEquals("https://kernel.org", profile.blogUrl)
        assertEquals("torvalds", profile.twitterUsername)
        assertEquals("torvalds@example.com", profile.email)
        assertEquals(210000, profile.followersCount)
        assertEquals(3, profile.followingCount)
        assertEquals(8, profile.publicReposCount)
        assertEquals(2, profile.publicGistsCount)
        assertFalse(profile.isOrganization)
        assertTrue(profile.viewerIsFollowing)
        assertEquals("2011-09-03T15:26:22Z", profile.createdAt)
        assertEquals("https://github.com/torvalds", profile.htmlUrl)
        assertTrue(profile.isDeveloperProgramMember)
        assertFalse(profile.isCampusExpert)
        assertTrue(profile.isGitHubStar)
        assertEquals(
            listOf("TWITTER", "FACEBOOK", "LINKEDIN", "BLUESKY", "MASTODON", "THREADS"),
            profile.socialAccounts.map { it.provider }
        )
        assertEquals(
            listOf("@torvalds", "Linus", null, null, "Toots", null),
            profile.socialAccounts.map { it.displayName }
        )
        assertEquals("https://bsky.app/profile/torvalds", profile.socialAccounts[3].url)
        assertTrue(profile.achievements.isEmpty())

        val enriched = withContext(Dispatchers.Default) {
            repo.loadUserProfileAchievements("torvalds").getOrThrow()
        }
        assertEquals(
            listOf(
                Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png"),
                Achievement("Pull Shark", "x3", "https://github.githubassets.com/assets/pull-shark-silver.png")
            ),
            enriched.achievements
        )
    }

    @Test
    fun graphQlBooleanFlagsFalseAndEmptySocialAccountsParse() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = """
                        {
                          "data": {
                            "user": {
                              "login": "plain",
                              "isDeveloperProgramMember": false,
                              "isCampusExpert": false,
                              "isGitHubStar": false,
                              "socialAccounts": { "nodes": [] },
                              "followers": { "totalCount": 1 },
                              "following": { "totalCount": 2 }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/plain" -> respond(
                    content = "<html><body>No achievements</body></html>",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = loadProfile(repo, "plain")

        assertFalse(profile.isDeveloperProgramMember)
        assertFalse(profile.isCampusExpert)
        assertFalse(profile.isGitHubStar)
        assertTrue(profile.socialAccounts.isEmpty())
        assertTrue(profile.achievements.isEmpty())
        assertTrue(profile.highlightBadges.isEmpty())
        assertEquals(1, profile.followersCount)
        assertEquals(2, profile.followingCount)
    }

    @Test
    fun restFallbackStripsAtPrefixFromLogin() = runTest {
        val paths = TestRequestLog()
        val engine = MockEngine { request ->
            paths.record(request.url.encodedPath)
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = """{"data": null, "errors": [{"message": "Bad credentials"}]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/users/alice" -> respond(
                    content = """{"login":"alice","name":"Alice","type":"User","followers":2,"following":1,"public_repos":4}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/user/following/alice" -> respond("", HttpStatusCode.NoContent)
                "/alice" -> respond(
                    content = "<html></html>",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = loadProfile(repo, "@alice")

        assertEquals("alice", profile.login)
        val beforeAchievements = paths.values()
        assertTrue("/users/alice" in beforeAchievements)
        assertTrue("/graphql" in beforeAchievements)
        assertTrue(beforeAchievements.none { it.contains("%40", ignoreCase = true) })

        withContext(Dispatchers.Default) { repo.loadUserProfileAchievements("alice").getOrThrow() }
        val recordedPaths = paths.values()
        assertTrue("/alice" in recordedPaths)
        assertTrue(recordedPaths.none { it.contains("%40", ignoreCase = true) })
    }

    @Test
    fun graphQlErrorsFallBackToRestProfile() = runTest {
        val paths = TestRequestLog()
        val engine = MockEngine { request ->
            paths.record(request.url.encodedPath)
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = """
                        {
                          "data": null,
                          "errors": [{ "message": "Resource not accessible by integration" }]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/users/alice" -> respond(
                    content = """
                        {
                          "login": "alice",
                          "name": "Alice",
                          "avatar_url": "https://avatars/alice.png",
                          "bio": "Dev",
                          "company": "Acme",
                          "location": "Earth",
                          "blog": "https://alice.dev",
                          "twitter_username": "alice",
                          "email": "alice@example.com",
                          "followers": 10,
                          "following": 5,
                          "public_repos": 3,
                          "public_gists": 1,
                          "type": "User",
                          "created_at": "2020-01-01T00:00:00Z",
                          "html_url": "https://github.com/alice"
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/user/following/alice" -> respond("", HttpStatusCode.NoContent)
                "/alice" -> respond(
                    content = """
                        <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                             alt="Achievement: Quickdraw"
                             class="achievement-badge-sidebar" />
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = loadProfile(repo, "alice")

        assertEquals(
            listOf("/graphql", "/user/following/alice", "/users/alice"),
            paths.values().sorted()
        )
        assertEquals("alice", profile.login)
        assertEquals("Alice", profile.name)
        assertEquals("https://alice.dev", profile.blogUrl)
        assertEquals("alice", profile.twitterUsername)
        assertEquals("alice@example.com", profile.email)
        assertEquals(10, profile.followersCount)
        assertEquals(5, profile.followingCount)
        assertEquals(3, profile.publicReposCount)
        assertEquals(1, profile.publicGistsCount)
        assertTrue(profile.viewerIsFollowing)
        assertTrue(profile.socialAccounts.isEmpty())
        assertFalse(profile.isDeveloperProgramMember)
        assertFalse(profile.isCampusExpert)
        assertFalse(profile.isGitHubStar)
        assertTrue(profile.achievements.isEmpty())

        val enriched = withContext(Dispatchers.Default) {
            repo.loadUserProfileAchievements("alice").getOrThrow()
        }
        assertEquals(
            listOf(Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png")),
            enriched.achievements
        )
        assertEquals(
            listOf("/alice", "/graphql", "/user/following/alice", "/users/alice"),
            paths.values().sorted()
        )
    }

    @Test
    fun graphQlHttpFailureFallsBackToRestProfile() = runTest {
        val paths = TestRequestLog()
        val engine = MockEngine { request ->
            paths.record(request.url.encodedPath)
            when (request.url.encodedPath) {
                "/graphql" -> respond(
                    content = """{"message":"Bad Gateway"}""",
                    status = HttpStatusCode.BadGateway,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/users/bob" -> respond(
                    content = """{"login":"bob","name":"Bob","type":"User","followers":2,"following":1,"public_repos":4}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/user/following/bob" -> respond("", HttpStatusCode.NotFound)
                "/bob" -> respond(
                    content = "<html><body>No badges</body></html>",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = loadProfile(repo, "bob")

        assertEquals(
            listOf("/graphql", "/user/following/bob", "/users/bob"),
            paths.values().sorted()
        )
        assertEquals("Bob", profile.name)
        assertEquals(2, profile.followersCount)
        assertEquals(1, profile.followingCount)
        assertFalse(profile.viewerIsFollowing)
        assertTrue(profile.socialAccounts.isEmpty())
        assertTrue(profile.achievements.isEmpty())

        val enriched = withContext(Dispatchers.Default) {
            repo.loadUserProfileAchievements("bob").getOrThrow()
        }
        assertTrue(enriched.achievements.isEmpty())
        assertEquals(
            listOf("/bob", "/graphql", "/user/following/bob", "/users/bob"),
            paths.values().sorted()
        )
    }

    @Test
    fun graphQlOrganizationProfileStaysSupportedWithoutRestFallback() = runTest {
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
                              "description": "Developer tools",
                              "email": "info@jetbrains.com",
                              "location": "Prague",
                              "websiteUrl": "https://jetbrains.com",
                              "createdAt": "2011-01-01T00:00:00Z",
                              "url": "https://github.com/JetBrains",
                              "repositories": { "totalCount": 400 }
                            }
                          },
                          "errors": [
                            { "message": "Could not resolve to a User with the login of 'JetBrains'." }
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/JetBrains" -> respond(
                    content = """
                        <img src="https://github.githubassets.com/assets/quickdraw-default.png"
                             alt="Achievement: Quickdraw"
                             class="achievement-badge-sidebar" />
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html")
                )
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        val profile = loadProfile(repo, "JetBrains")

        val recordedPaths = paths.values()
        assertEquals(listOf("/graphql"), recordedPaths)
        assertFalse("/JetBrains" in recordedPaths)
        assertFalse("/users/JetBrains" in recordedPaths)
        assertFalse("/user/following/JetBrains" in recordedPaths)
        assertEquals("JetBrains", profile.login)
        assertEquals("JetBrains", profile.name)
        assertTrue(profile.isOrganization)
        assertEquals("Developer tools", profile.bio)
        assertEquals("https://jetbrains.com", profile.blogUrl)
        assertEquals("info@jetbrains.com", profile.email)
        assertEquals("Prague", profile.location)
        assertEquals(400, profile.publicReposCount)
        assertEquals("https://github.com/JetBrains", profile.htmlUrl)
        assertFalse(profile.viewerIsFollowing)
        assertTrue(profile.socialAccounts.isEmpty())
        assertFalse(profile.isDeveloperProgramMember)
        assertTrue(profile.achievements.isEmpty())

        val loaded = withContext(Dispatchers.Default) {
            repo.loadUserProfileAchievements("JetBrains").getOrThrow()
        }
        assertTrue(loaded.isOrganization)
        assertTrue(loaded.achievements.isEmpty())
        assertEquals(listOf("/graphql"), paths.values())
    }

    @Test
    fun graphQlCancellationPropagatesWithoutRestOrHtmlFallback() = runTest {
        var restCalled = false
        var htmlCalled = false
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post && request.url.encodedPath == "/graphql") {
                throw CancellationException("cancelled while loading profile")
            }
            if (request.url.encodedPath == "/alice") {
                htmlCalled = true
                respond(
                    content = "<html></html>",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html")
                )
            } else {
                restCalled = true
                error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val repo = createRepository(engine)

        var caughtCancellation: CancellationException? = null
        try {
            repo.getUserProfile("alice")
        } catch (e: CancellationException) {
            caughtCancellation = e
        }

        assertNotNull(caughtCancellation)
        assertFalse(restCalled)
        assertFalse(htmlCalled)
    }

    @Test
    fun cachedUserProfileJsonWithoutNewFieldsStillDecodesWithDefaults() {
        val oldJson = """
            {
              "login": "octocat",
              "name": "The Octocat",
              "avatarUrl": "https://avatars/octocat.png",
              "bio": "Mascot",
              "company": "GitHub",
              "location": "San Francisco",
              "blogUrl": "https://github.blog",
              "twitterUsername": "octocat",
              "email": "octo@example.com",
              "followersCount": 71,
              "followingCount": 63,
              "publicReposCount": 8,
              "publicGistsCount": 2,
              "isOrganization": false,
              "viewerIsFollowing": true,
              "createdAt": "2011-01-25T18:44:36Z",
              "htmlUrl": "https://github.com/octocat"
            }
        """.trimIndent()

        val decoded = decodeSwrPayload<UserProfile>(oldJson)
        assertNotNull(decoded)
        assertEquals("octocat", decoded.login)
        assertEquals("The Octocat", decoded.name)
        assertEquals("https://github.blog", decoded.blogUrl)
        assertEquals("octocat", decoded.twitterUsername)
        assertEquals("octo@example.com", decoded.email)
        assertEquals(71, decoded.followersCount)
        assertEquals(63, decoded.followingCount)
        assertTrue(decoded.socialAccounts.isEmpty())
        assertFalse(decoded.isDeveloperProgramMember)
        assertFalse(decoded.isCampusExpert)
        assertFalse(decoded.isGitHubStar)
        assertTrue(decoded.achievements.isEmpty())
        assertTrue(decoded.highlightBadges.isEmpty())

        val full = decoded.copy(
            socialAccounts = listOf(SocialAccount("BLUESKY", "https://bsky.app/profile/octo", "Octo")),
            isDeveloperProgramMember = true,
            isCampusExpert = true,
            isGitHubStar = true,
            achievements = listOf(
                Achievement("Quickdraw", null, "https://github.githubassets.com/assets/quickdraw-default.png"),
                Achievement("Pull Shark", "x3", "https://github.githubassets.com/assets/pull-shark-silver.png")
            ),
            highlightBadges = listOf(
                ProfileHighlightBadge("pro", "Pro"),
                ProfileHighlightBadge("developer_program_member", "Developer Program Member")
            )
        )
        val encoded = encodeSwrPayload(full)
        assertNotNull(encoded)
        assertEquals(full, decodeSwrPayload<UserProfile>(encoded))
    }

    @Test
    fun forgejoUserProfileKeepsExistingFieldsAndNewDefaults() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/users/gitea-user" -> respond(
                    content = """
                        {
                          "id": 7,
                          "login": "gitea-user",
                          "full_name": "Gitea User",
                          "avatar_url": "https://gitea.example/avatars/u.png",
                          "description": "Self-hosted dev",
                          "location": "Berlin",
                          "website": "https://gitea.example/u",
                          "email": "u@gitea.example",
                          "followers_count": 12,
                          "following_count": 4,
                          "html_url": "https://gitea.example/gitea-user",
                          "created": "2022-02-02T00:00:00Z"
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/api/v1/user/following/gitea-user" -> respond("", HttpStatusCode.NoContent)
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val http = createClient(engine)
        val service = ForgejoGiteaService(http)

        val profile = service.fetchUserProfile("https://gitea.example/api/v1/", "gitea-user")

        assertEquals("gitea-user", profile.login)
        assertEquals("Gitea User", profile.name)
        assertEquals("Self-hosted dev", profile.bio)
        assertEquals("Berlin", profile.location)
        assertEquals("https://gitea.example/u", profile.blogUrl)
        assertEquals("u@gitea.example", profile.email)
        assertEquals(12, profile.followersCount)
        assertEquals(4, profile.followingCount)
        assertTrue(profile.viewerIsFollowing)
        assertFalse(profile.isOrganization)
        assertNull(profile.twitterUsername)
        assertTrue(profile.socialAccounts.isEmpty())
        assertFalse(profile.isDeveloperProgramMember)
        assertFalse(profile.isCampusExpert)
        assertFalse(profile.isGitHubStar)
        assertTrue(profile.achievements.isEmpty())
    }
}
