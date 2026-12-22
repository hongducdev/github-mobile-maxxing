package dev.maxxing.github.network

import dev.maxxing.github.auth.DeviceFlowClient
import dev.maxxing.github.auth.NotificationPreferences
import dev.maxxing.github.auth.SessionManager
import dev.maxxing.github.auth.ThemePreferences
import dev.maxxing.github.auth.TokenStore
import dev.maxxing.github.model.AuthMethod
import dev.maxxing.github.model.AuthSession
import dev.maxxing.github.model.ProviderType
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class StarListsTokenStore(
    private var session: AuthSession?
) : TokenStore {
    override suspend fun saveSession(session: AuthSession) { this.session = session }
    override suspend fun loadSession() = session
    override suspend fun clearSession() { session = null }
    override suspend fun saveClientId(clientId: String) {}
    override suspend fun loadClientId(): String? = null
    override suspend fun saveThemePreferences(prefs: ThemePreferences) {}
    override suspend fun loadThemePreferences(): ThemePreferences = ThemePreferences()
    override suspend fun saveNotificationPreferences(prefs: NotificationPreferences) {}
    override suspend fun loadNotificationPreferences(): NotificationPreferences = NotificationPreferences()
    override suspend fun saveSeenNotificationMarkers(markers: Map<String, String>) {}
    override suspend fun loadSeenNotificationMarkers(): Map<String, String> = emptyMap()
}

class StarListsTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun createClient(engine: MockEngine): HttpClient = HttpClient(engine) {
        install(ContentNegotiation) { json(json) }
    }

    private suspend fun createRepository(
        engine: MockEngine,
        session: AuthSession = AuthSession("tok_star_lists", userLogin = "hongducdev")
    ): GitHubRepository {
        val http = createClient(engine)
        val sessionManager = SessionManager(StarListsTokenStore(session), DeviceFlowClient(http))
        sessionManager.initialize()
        return GitHubRepository(sessionManager = sessionManager, httpClient = http)
    }

    private fun bodyText(body: OutgoingContent): String = when (body) {
        is TextContent -> body.text
        is OutgoingContent.ByteArrayContent -> body.bytes().decodeToString()
        else -> ""
    }

    private fun requestJson(body: String): JsonObject = Json.parseToJsonElement(body).jsonObject

    private fun JsonObject.variableText(name: String): String? =
        this["variables"]?.jsonObject?.get(name)?.jsonPrimitive?.contentOrNull

    private fun starListJson(
        id: String,
        name: String,
        count: Int,
        isPrivate: Boolean = false,
        description: String = "List description",
        slug: String = "list"
    ): String = """
        {
          "id": "$id",
          "name": "$name",
          "slug": "$slug",
          "description": "$description",
          "isPrivate": $isPrivate,
          "items": { "totalCount": $count }
        }
    """.trimIndent()

    private fun repoNodeJson(
        id: String,
        fullName: String,
        description: String = "Repo $id",
        stargazerCount: Int = 3
    ): String {
        val owner = fullName.substringBefore('/')
        val name = fullName.substringAfter('/')
        return """
            {
              "id": "$id",
              "name": "$name",
              "nameWithOwner": "$fullName",
              "description": "$description",
              "isPrivate": false,
              "isFork": false,
              "isArchived": false,
              "hasIssuesEnabled": true,
              "stargazerCount": $stargazerCount,
              "forkCount": 0,
              "updatedAt": "2026-12-22T00:00:00Z",
              "owner": { "login": "$owner", "avatarUrl": "" },
              "primaryLanguage": { "name": "Kotlin", "color": "#A97BFF" },
              "defaultBranchRef": { "name": "main" }
            }
        """.trimIndent()
    }

    @Test
    fun viewerListsPaginateDeduplicateMalformedAndStopOnRepeatedCursor() = runTest {
        val requestedAfters = mutableListOf<String?>()
        val queries = mutableListOf<String>()
        val engine = MockEngine { request ->
            val body = bodyText(request.body)
            queries += body
            val parsed = requestJson(body)
            val after = parsed.variableText("after")
            requestedAfters += after
            val lists = when (after) {
                null -> """
                    [
                      ${starListJson("UL_1", "📱 Mobile", 17, description = "Mobile apps")},
                      "not-an-object",
                      { "name": "Missing id" },
                      ${starListJson("UL_1", "📱 Mobile duplicate", 99)}
                    ]
                """.trimIndent()
                "c1" -> """
                    [
                      ${starListJson("UL_2", "🔒 Secret", 2, isPrivate = true, description = "Private list")},
                      ${starListJson("UL_3", "🎨 UI", 5, description = "Design")}
                    ]
                """.trimIndent()
                else -> """
                    [
                      ${starListJson("UL_3", "🎨 UI", 5, description = "Design")}
                    ]
                """.trimIndent()
            }
            val endCursor = when (after) {
                null -> "c1"
                "c1" -> "c2"
                else -> "c2"
            }
            respond(
                content = """
                    {
                      "data": {
                        "viewer": {
                          "lists": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "$endCursor" },
                            "nodes": $lists
                          }
                        }
                      }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val gql = GitHubGraphQlService(createClient(engine))
        val lists = gql.fetchViewerStarLists()

        assertEquals(listOf<String?>(null, "c1", "c2"), requestedAfters)
        assertEquals(listOf("UL_1", "UL_2", "UL_3"), lists.map { it.id })
        assertEquals("📱 Mobile", lists[0].name)
        assertEquals(17, lists[0].itemCount)
        assertEquals("Mobile apps", lists[0].description)
        assertEquals("list", lists[0].slug)
        assertTrue(lists[1].isPrivate)
        assertEquals(2, lists[1].itemCount)
        assertEquals("Private list", lists[1].description)
        assertEquals("🎨 UI", lists[2].name)
        assertEquals(5, lists[2].itemCount)
        queries.forEach { query ->
            assertTrue(query.contains("lists(first: 100"), "query must request 100 lists: $query")
            assertTrue(query.contains("items(first: 0)"), "query must use totalCount-only items: $query")
            assertTrue(query.contains("totalCount"), "query must request list item counts: $query")
        }
    }

    @Test
    fun viewerListsStopWhenCursorIsMissingOrBlank() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond(
                content = """
                    {
                      "data": {
                        "viewer": {
                          "lists": {
                            "pageInfo": { "hasNextPage": true, "endCursor": null },
                            "nodes": [ ${starListJson("UL_1", "📱 Mobile", 17)} ]
                          }
                        }
                      }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val lists = GitHubGraphQlService(createClient(engine)).fetchViewerStarLists()

        assertEquals(1, calls)
        assertEquals(listOf("UL_1"), lists.map { it.id })
    }

    @Test
    fun starListRepositoriesPaginateDeduplicateSkipMalformedAndHandleMissingNode() = runTest {
        val requestedIds = mutableListOf<String?>()
        val requestedAfters = mutableListOf<String?>()
        val queries = mutableListOf<String>()
        val engine = MockEngine { request ->
            val body = bodyText(request.body)
            queries += body
            val parsed = requestJson(body)
            requestedIds += parsed.variableText("id")
            val after = parsed.variableText("after")
            requestedAfters += after
            val payload = when (after) {
                null -> """
                    {
                      "data": {
                        "node": {
                          "items": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "c1" },
                            "nodes": [
                              ${repoNodeJson("R_1", "octo/alpha", "Alpha repo", 11)},
                              "not-an-object",
                              { "id": "R_broken" },
                              ${repoNodeJson("R_2", "octo/beta", "Beta repo", 2)}
                            ]
                          }
                        }
                      }
                    }
                """.trimIndent()
                "c1" -> """
                    {
                      "data": {
                        "node": {
                          "items": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "c2" },
                            "nodes": [
                              ${repoNodeJson("R_2", "OCTO/BETA", "Beta duplicate", 99)},
                              ${repoNodeJson("R_3", "octo/gamma", "Gamma repo", 5)}
                            ]
                          }
                        }
                      }
                    }
                """.trimIndent()
                else -> """{ "data": { "node": null } }"""
            }
            respond(
                content = payload,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val gql = GitHubGraphQlService(createClient(engine))
        val repos = gql.fetchStarListRepositories(" UL_1 ")

        assertEquals(listOf<String?>("UL_1", "UL_1", "UL_1"), requestedIds)
        assertEquals(listOf<String?>(null, "c1", "c2"), requestedAfters)
        assertEquals(listOf("octo/alpha", "octo/beta", "octo/gamma"), repos.map { it.fullName })
        assertEquals("Alpha repo", repos[0].description)
        assertEquals(11, repos[0].stargazersCount)
        assertEquals("Kotlin", repos[0].language)
        assertTrue(repos.all { it.viewerHasStarred })
        queries.forEach { query ->
            assertTrue(query.contains("... on UserList"), "query must target UserList: $query")
            assertTrue(query.contains("items(first: 100"), "query must request 100 items: $query")
            assertTrue(query.contains("nameWithOwner"), "query must request repo summary fields: $query")
        }
    }

    @Test
    fun starListRepositoriesStopOnRepeatedCursor() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            val parsed = requestJson(bodyText(request.body))
            val after = parsed.variableText("after")
            if (after == null) {
                respond(
                    content = """
                        {
                          "data": {
                            "node": {
                              "items": {
                                "pageInfo": { "hasNextPage": true, "endCursor": "stuck" },
                                "nodes": [ ${repoNodeJson("R_1", "octo/one")} ]
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
            } else {
                respond(
                    content = """
                        {
                          "data": {
                            "node": {
                              "items": {
                                "pageInfo": { "hasNextPage": true, "endCursor": "stuck" },
                                "nodes": [ ${repoNodeJson("R_$calls", "octo/repo-$calls")} ]
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
            }
        }

        val repos = GitHubGraphQlService(createClient(engine)).fetchStarListRepositories("UL_1")

        assertEquals(2, calls)
        assertEquals(listOf("octo/one", "octo/repo-2"), repos.map { it.fullName })
    }

    @Test
    fun paginationIsCappedAtMaxPagesForListsAndListRepositories() = runTest {
        var listCalls = 0
        val listEngine = MockEngine {
            listCalls++
            val cursor = "cursor_$listCalls"
            respond(
                content = """
                    {
                      "data": {
                        "viewer": {
                          "lists": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "$cursor" },
                            "nodes": [ ${starListJson("UL_$listCalls", "List $listCalls", listCalls)} ]
                          }
                        }
                      }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val lists = GitHubGraphQlService(createClient(listEngine)).fetchViewerStarLists()
        assertEquals(GitHubGraphQlService.MAX_STAR_LIST_PAGES, listCalls)
        assertEquals(GitHubGraphQlService.MAX_STAR_LIST_PAGES, lists.size)

        var repoCalls = 0
        val repoEngine = MockEngine {
            repoCalls++
            val cursor = "cursor_$repoCalls"
            respond(
                content = """
                    {
                      "data": {
                        "node": {
                          "items": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "$cursor" },
                            "nodes": [ ${repoNodeJson("R_$repoCalls", "octo/repo-$repoCalls")} ]
                          }
                        }
                      }
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val repos = GitHubGraphQlService(createClient(repoEngine)).fetchStarListRepositories("UL_1")
        assertEquals(GitHubGraphQlService.MAX_STAR_LIST_REPO_PAGES, repoCalls)
        assertEquals(GitHubGraphQlService.MAX_STAR_LIST_REPO_PAGES, repos.size)
    }

    @Test
    fun blankListIdReturnsEmptyWithoutNetworkRequest() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond(
                content = """{ "data": { "node": null } }""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val gql = GitHubGraphQlService(createClient(engine))
        assertTrue(gql.fetchStarListRepositories("   ").isEmpty())
        assertEquals(0, calls)

        val repo = createRepository(engine)
        assertTrue(repo.getStarListRepositories("  ").getOrThrow().isEmpty())
        assertNull(repo.peekStarListRepositories("  "))
        assertEquals(0, calls)
    }

    @Test
    fun graphQlErrorsPropagateToServiceAndRepository() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond(
                content = """{ "errors": [{ "message": "Resource not accessible" }] }""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val gql = GitHubGraphQlService(createClient(engine))
        assertFailsWith<GitHubApiException> { gql.fetchViewerStarLists() }
        assertFailsWith<GitHubApiException> { gql.fetchStarListRepositories("UL_1") }

        val repo = createRepository(engine)
        assertTrue(repo.getViewerStarLists().isFailure)
        assertTrue(repo.getStarListRepositories("UL_1").isFailure)
        assertNull(repo.peekViewerStarLists())
        assertNull(repo.peekStarListRepositories("UL_1"))
        assertEquals(4, calls)
    }

    @Test
    fun repositoryCachesStarListsAndListRepositoriesAndClearsOnReset() = runTest {
        var listCalls = 0
        var repoListCalls = 0
        val engine = MockEngine { request ->
            val body = bodyText(request.body)
            val payload = if (body.contains("lists(first:")) {
                listCalls++
                """
                    {
                      "data": {
                        "viewer": {
                          "lists": {
                            "pageInfo": { "hasNextPage": false, "endCursor": null },
                            "nodes": [ ${starListJson("UL_1", "📱 Mobile", 2)} ]
                          }
                        }
                      }
                    }
                """.trimIndent()
            } else {
                repoListCalls++
                """
                    {
                      "data": {
                        "node": {
                          "items": {
                            "pageInfo": { "hasNextPage": false, "endCursor": null },
                            "nodes": [
                              ${repoNodeJson("R_1", "octo/alpha")},
                              ${repoNodeJson("R_2", "octo/beta")}
                            ]
                          }
                        }
                      }
                    }
                """.trimIndent()
            }
            respond(
                content = payload,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val repo = createRepository(engine)

        val lists = repo.getViewerStarLists().getOrThrow()
        assertEquals(listOf("UL_1"), lists.map { it.id })
        assertEquals(1, listCalls)
        assertNotNull(repo.peekViewerStarLists())

        repo.getViewerStarLists().getOrThrow()
        assertEquals(1, listCalls, "fresh cache hit must not hit network")

        repo.getViewerStarLists(forceRefresh = true).getOrThrow()
        assertEquals(2, listCalls, "forceRefresh must bypass cache")

        val listRepos = repo.getStarListRepositories(" UL_1 ").getOrThrow()
        assertEquals(listOf("octo/alpha", "octo/beta"), listRepos.map { it.fullName })
        assertEquals(1, repoListCalls)
        assertNotNull(repo.peekStarListRepositories("UL_1"))
        assertNotNull(repo.peekStarListRepositories(" UL_1 "))

        repo.getStarListRepositories("UL_1").getOrThrow()
        assertEquals(1, repoListCalls, "normalized listId should hit the same cache entry")

        repo.getStarListRepositories("UL_1", forceRefresh = true).getOrThrow()
        assertEquals(2, repoListCalls, "forceRefresh must bypass list repo cache")

        val blank = repo.getStarListRepositories("   ").getOrThrow()
        assertTrue(blank.isEmpty())
        assertEquals(2, repoListCalls, "blank listId must not hit network")

        repo.clearMemoryCaches()
        assertNull(repo.peekViewerStarLists())
        assertNull(repo.peekStarListRepositories("UL_1"))

        repo.getViewerStarLists().getOrThrow()
        repo.getStarListRepositories("UL_1").getOrThrow()
        assertEquals(3, listCalls)
        assertEquals(3, repoListCalls)

        repo.clearCache()
        assertNull(repo.peekViewerStarLists())
        assertNull(repo.peekStarListRepositories("UL_1"))
    }

    @Test
    fun nonGitHubProvidersReturnEmptyWithoutAnyRequest() = runTest {
        val sessions = listOf(
            AuthSession(
                accessToken = "fg_tok",
                scope = "",
                authMethod = AuthMethod.PERSONAL_ACCESS_TOKEN,
                providerType = ProviderType.FORGEJO_GITEA,
                baseUrl = "https://codeberg.org",
                apiBaseUrl = "https://codeberg.org/api/v1",
                userLogin = "cbuser"
            ),
            AuthSession(
                accessToken = "local_tok",
                scope = "",
                authMethod = AuthMethod.PERSONAL_ACCESS_TOKEN,
                providerType = ProviderType.LOCAL,
                userLogin = "localuser"
            )
        )
        for (session in sessions) {
            var calls = 0
            val engine = MockEngine {
                calls++
                respond(
                    content = "{}",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
            }
            val repo = createRepository(engine, session)
            assertEquals(0, calls)
            assertTrue(repo.getViewerStarLists().getOrThrow().isEmpty())
            assertTrue(repo.getStarListRepositories("UL_1").getOrThrow().isEmpty())
            assertEquals(0, calls, "${session.providerType} must not call GitHub GraphQL")
        }
    }

    @Test
    fun setStarredInvalidatesStarListCaches() = runTest {
        var listCalls = 0
        var repoListCalls = 0
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Put && request.url.encodedPath == "/user/starred/octo/app") {
                respond(content = "", status = HttpStatusCode.NoContent)
            } else {
                val body = bodyText(request.body)
                val payload = if (body.contains("lists(first:")) {
                    listCalls++
                    """
                        {
                          "data": {
                            "viewer": {
                              "lists": {
                                "pageInfo": { "hasNextPage": false, "endCursor": null },
                                "nodes": [ ${starListJson("UL_1", "📱 Mobile", 1)} ]
                              }
                            }
                          }
                        }
                    """.trimIndent()
                } else {
                    repoListCalls++
                    """
                        {
                          "data": {
                            "node": {
                              "items": {
                                "pageInfo": { "hasNextPage": false, "endCursor": null },
                                "nodes": [ ${repoNodeJson("R_1", "octo/alpha")} ]
                              }
                            }
                          }
                        }
                    """.trimIndent()
                }
                respond(
                    content = payload,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
            }
        }
        val repo = createRepository(engine)
        repo.getViewerStarLists().getOrThrow()
        repo.getStarListRepositories("UL_1").getOrThrow()
        assertNotNull(repo.peekViewerStarLists())
        assertNotNull(repo.peekStarListRepositories("UL_1"))
        assertEquals(1, listCalls)
        assertEquals(1, repoListCalls)

        repo.setStarred("octo", "app", starred = true).getOrThrow()

        assertNull(repo.peekViewerStarLists())
        assertNull(repo.peekStarListRepositories("UL_1"))

        repo.getViewerStarLists().getOrThrow()
        repo.getStarListRepositories("UL_1").getOrThrow()
        assertEquals(2, listCalls)
        assertEquals(2, repoListCalls)
    }
}
