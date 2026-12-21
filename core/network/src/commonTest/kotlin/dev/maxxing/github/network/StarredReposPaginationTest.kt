package dev.maxxing.github.network

import dev.maxxing.github.auth.DeviceFlowClient
import dev.maxxing.github.auth.NotificationPreferences
import dev.maxxing.github.auth.SessionManager
import dev.maxxing.github.auth.ThemePreferences
import dev.maxxing.github.auth.TokenStore
import dev.maxxing.github.model.AuthSession
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class StarredRecordingPersistentCacheStore : PersistentCacheStore {
    val entries = LinkedHashMap<String, String>()
    override suspend fun read(key: String): String? = entries[key]
    override suspend fun write(key: String, payload: String) {
        entries[key] = payload
    }
    override suspend fun clearAll() {
        entries.clear()
    }
}

private class StarredPaginationTokenStore : TokenStore {
    var session: AuthSession? = AuthSession("tok_starred_pagination", userLogin = "octocat")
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

class StarredReposPaginationTest {

    private fun createClient(engine: MockEngine): HttpClient = HttpClient(engine) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
    }

    private suspend fun createRepository(
        engine: MockEngine,
        diskCache: PersistentCacheStore = NoOpPersistentCacheStore,
        diskPersistScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    ): GitHubRepository {
        val http = createClient(engine)
        val sessionManager = SessionManager(StarredPaginationTokenStore(), DeviceFlowClient(http))
        sessionManager.initialize()
        return GitHubRepository(
            sessionManager = sessionManager,
            httpClient = http,
            diskCache = diskCache,
            diskPersistScope = diskPersistScope
        )
    }

    private fun graphQlStarredPageJson(
        fullName: String,
        hasNextPage: Boolean,
        endCursor: String?
    ): String {
        val id = "R_${fullName.replace('/', '_')}"
        val pageInfo = if (hasNextPage) {
            """{ "hasNextPage": true, "endCursor": "$endCursor" }"""
        } else {
            """{ "hasNextPage": false, "endCursor": null }"""
        }
        return """
            {
              "data": {
                "viewer": {
                  "starredRepositories": {
                    "pageInfo": $pageInfo,
                    "nodes": [ ${graphQlRepoNode(id, fullName)} ]
                  }
                }
              }
            }
        """.trimIndent()
    }

    private fun graphQlAfter(request: io.ktor.client.request.HttpRequestData): String? {
        val bodyText = (request.body as TextContent).text
        val bodyJson = Json.parseToJsonElement(bodyText).jsonObject
        return bodyJson["variables"]?.jsonObject?.get("after")?.jsonPrimitive?.content
    }

    private fun restRepoJson(id: Int, fullName: String): String {
        val owner = fullName.substringBefore('/')
        val name = fullName.substringAfter('/')
        return """
            {
              "id": $id,
              "name": "$name",
              "full_name": "$fullName",
              "owner": { "login": "$owner", "avatar_url": "" },
              "description": "Repo $id",
              "stargazers_count": $id,
              "forks_count": 0,
              "private": false,
              "default_branch": "main",
              "updated_at": "2026-12-08T00:00:00Z"
            }
        """.trimIndent()
    }

    private fun graphQlRepoNode(id: String, fullName: String): String {
        val owner = fullName.substringBefore('/')
        val name = fullName.substringAfter('/')
        return """
            {
              "id": "$id",
              "name": "$name",
              "nameWithOwner": "$fullName",
              "description": "Starred $id",
              "isPrivate": false,
              "stargazerCount": 1,
              "forkCount": 0,
              "updatedAt": "2026-12-08T00:00:00Z",
              "viewerHasStarred": true,
              "owner": { "login": "$owner", "avatarUrl": "" },
              "primaryLanguage": null,
              "defaultBranchRef": { "name": "main" }
            }
        """.trimIndent()
    }

    @Test
    fun graphQlFetchStarredRepositoriesPaginatesAndDeduplicates() = runTest {
        val requestedCursors = mutableListOf<String?>()
        val engine = MockEngine { request ->
            val bodyText = (request.body as TextContent).text
            val bodyJson = Json.parseToJsonElement(bodyText).jsonObject
            val after = bodyJson["variables"]?.jsonObject?.get("after")?.jsonPrimitive?.content
            requestedCursors += after
            val responseJson = when (after) {
                null -> """
                    {
                      "data": {
                        "viewer": {
                          "starredRepositories": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "cursor_1" },
                            "nodes": [
                              ${graphQlRepoNode("R_1", "octo/alpha")},
                              ${graphQlRepoNode("R_2", "octo/beta")}
                            ]
                          }
                        }
                      }
                    }
                """.trimIndent()
                "cursor_1" -> """
                    {
                      "data": {
                        "viewer": {
                          "starredRepositories": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "cursor_2" },
                            "nodes": [
                              ${graphQlRepoNode("R_2", "octo/beta")},
                              ${graphQlRepoNode("R_3", "octo/gamma")}
                            ]
                          }
                        }
                      }
                    }
                """.trimIndent()
                else -> """
                    {
                      "data": {
                        "viewer": {
                          "starredRepositories": {
                            "pageInfo": { "hasNextPage": false, "endCursor": null },
                            "nodes": [
                              ${graphQlRepoNode("R_4", "octo/delta")}
                            ]
                          }
                        }
                      }
                    }
                """.trimIndent()
            }
            respond(
                content = responseJson,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val gql = GitHubGraphQlService(createClient(engine))
        val repos = gql.fetchStarredRepositories()

        assertEquals(listOf(null, "cursor_1", "cursor_2"), requestedCursors)
        assertEquals(listOf("octo/alpha", "octo/beta", "octo/gamma", "octo/delta"), repos.map { it.fullName })
        assertTrue(repos.all { it.viewerHasStarred })
    }

    @Test
    fun graphQlFetchStarredRepositoriesStopsOnRepeatedCursor() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond(
                content = """
                    {
                      "data": {
                        "viewer": {
                          "starredRepositories": {
                            "pageInfo": { "hasNextPage": true, "endCursor": "stuck_cursor" },
                            "nodes": [ ${graphQlRepoNode("R_$calls", "octo/repo-$calls")} ]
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
        val repos = gql.fetchStarredRepositories()

        assertEquals(2, calls)
        assertEquals(2, repos.size)
    }

    @Test
    fun restFetchStarredRepositoriesFollowsNextLinkHeaders() = runTest {
        val requestedUrls = mutableListOf<String>()
        val engine = MockEngine { request ->
            requestedUrls += request.url.toString()
            val page = request.url.parameters["page"]?.toIntOrNull() ?: 1
            val headers = if (page < 3) {
                headersOf(
                    HttpHeaders.ContentType to listOf("application/json"),
                    HttpHeaders.Link to listOf(
                        """<https://api.github.com/user/starred?sort=created&direction=desc&per_page=100&page=${page + 1}>; rel="next""""
                    )
                )
            } else {
                headersOf(HttpHeaders.ContentType, "application/json")
            }
            val items = when (page) {
                1 -> "[${restRepoJson(1, "octo/one")}, ${restRepoJson(2, "octo/two")}]"
                2 -> "[${restRepoJson(2, "octo/two")}, ${restRepoJson(3, "octo/three")}]"
                else -> "[${restRepoJson(4, "octo/four")}]"
            }
            respond(content = items, status = HttpStatusCode.OK, headers = headers)
        }

        val rest = GitHubRestService(createClient(engine), baseUrl = "https://api.github.com")
        val repos = rest.fetchStarredRepositoriesRest()

        assertEquals(3, requestedUrls.size)
        assertEquals(listOf("octo/one", "octo/two", "octo/three", "octo/four"), repos.map { it.fullName })
        assertTrue(repos.all { it.viewerHasStarred })
    }

    @Test
    fun restFetchUserStarredRepositoriesFollowsNextLinkHeaders() = runTest {
        val requestedUrls = mutableListOf<String>()
        val engine = MockEngine { request ->
            requestedUrls += request.url.toString()
            val page = request.url.parameters["page"]?.toIntOrNull() ?: 1
            val headers = if (page == 1) {
                headersOf(
                    HttpHeaders.ContentType to listOf("application/json"),
                    HttpHeaders.Link to listOf(
                        """<https://api.github.com/users/alice/starred?per_page=100&page=2>; rel="next""""
                    )
                )
            } else {
                headersOf(HttpHeaders.ContentType, "application/json")
            }
            val items = if (page == 1) {
                "[${restRepoJson(10, "alice/first")}]"
            } else {
                "[${restRepoJson(11, "alice/second")}]"
            }
            respond(content = items, status = HttpStatusCode.OK, headers = headers)
        }

        val rest = GitHubRestService(createClient(engine), baseUrl = "https://api.github.com")
        val repos = rest.fetchUserStarredRepositories("alice")

        assertEquals(2, requestedUrls.size)
        assertEquals(listOf("alice/first", "alice/second"), repos.map { it.fullName })
    }

    @Test
    fun repositoryStarredPageFailureKeepsCursorForRetry() = runTest {
        val requestedCursors = mutableListOf<String?>()
        var pageTwoAttempts = 0
        val engine = MockEngine { request ->
            val after = graphQlAfter(request)
            requestedCursors += after
            when (after) {
                null -> respond(
                    content = graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "cursor_1" -> {
                    pageTwoAttempts++
                    if (pageTwoAttempts == 1) {
                        respond(
                            content = """{"message":"offline"}""",
                            status = HttpStatusCode.InternalServerError,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    } else {
                        respond(
                            content = graphQlStarredPageJson("octo/two", hasNextPage = false, endCursor = null),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    }
                }
                else -> error("Unexpected cursor: $after")
            }
        }
        val repo = createRepository(engine)

        val firstPage = repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        assertEquals(listOf("octo/one"), firstPage.map { it.fullName })
        assertTrue(repo.hasMoreStarredRepositories())

        val failedPage = repo.loadMoreStarredRepositories()
        assertTrue(failedPage.isFailure)
        assertTrue(repo.hasMoreStarredRepositories(), "a failed page must not exhaust pagination")
        assertEquals(listOf("octo/one"), repo.peekStarredRepositories()?.map { it.fullName })

        val retriedPage = repo.loadMoreStarredRepositories().getOrThrow()
        assertEquals(listOf("octo/one", "octo/two"), retriedPage.map { it.fullName })
        assertFalse(repo.hasMoreStarredRepositories())
        assertEquals(listOf(null, "cursor_1", "cursor_1"), requestedCursors)
    }

    @Test
    fun repositoryRefreshInvalidatesInFlightStarredAppend() = runTest {
        val appendStarted = CompletableDeferred<Unit>()
        val appendGate = CompletableDeferred<Unit>()
        val requestedCursors = mutableListOf<String?>()
        var firstPageRequests = 0
        val engine = MockEngine { request ->
            val after = graphQlAfter(request)
            requestedCursors += after
            when (after) {
                null -> {
                    firstPageRequests++
                    val payload = if (firstPageRequests == 1) {
                        graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1")
                    } else {
                        graphQlStarredPageJson("octo/fresh", hasNextPage = true, endCursor = "cursor_refresh")
                    }
                    respond(
                        content = payload,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                "cursor_1" -> {
                    appendStarted.complete(Unit)
                    appendGate.await()
                    respond(
                        content = graphQlStarredPageJson("octo/stale", hasNextPage = true, endCursor = "cursor_2"),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                "cursor_refresh" -> respond(
                    content = graphQlStarredPageJson("octo/two", hasNextPage = false, endCursor = null),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> error("Unexpected cursor: $after")
            }
        }
        val repo = createRepository(engine)

        val firstPage = repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        assertEquals(listOf("octo/one"), firstPage.map { it.fullName })

        val appendJob = async { repo.loadMoreStarredRepositories() }
        appendStarted.await()

        val refreshed = repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        assertEquals(listOf("octo/fresh"), refreshed.map { it.fullName })
        assertTrue(repo.hasMoreStarredRepositories())

        appendGate.complete(Unit)
        val appendResult = appendJob.await().getOrThrow()
        assertEquals(
            listOf("octo/fresh"),
            appendResult.map { it.fullName },
            "a stale append must not merge into the refreshed cache"
        )
        assertEquals(listOf("octo/fresh"), repo.peekStarredRepositories()?.map { it.fullName })
        assertTrue(repo.hasMoreStarredRepositories())

        val nextPage = repo.loadMoreStarredRepositories().getOrThrow()
        assertEquals(listOf("octo/fresh", "octo/two"), nextPage.map { it.fullName })
        assertFalse(repo.hasMoreStarredRepositories())
        assertEquals(listOf(null, "cursor_1", null, "cursor_refresh"), requestedCursors)
    }

    @Test
    fun repositoryStarredAppendCancellationKeepsCursorForResume() = runTest {
        val appendStarted = CompletableDeferred<Unit>()
        val appendGate = CompletableDeferred<Unit>()
        val requestedCursors = mutableListOf<String?>()
        var appendAttempts = 0
        val engine = MockEngine { request ->
            val after = graphQlAfter(request)
            requestedCursors += after
            when (after) {
                null -> respond(
                    content = graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "cursor_1" -> {
                    appendAttempts++
                    if (appendAttempts == 1) {
                        appendStarted.complete(Unit)
                        appendGate.await()
                    }
                    respond(
                        content = graphQlStarredPageJson("octo/two", hasNextPage = false, endCursor = null),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                else -> error("Unexpected cursor: $after")
            }
        }
        val repo = createRepository(engine)
        repo.getStarredRepositories(forceRefresh = true).getOrThrow()

        val appendJob = launch { repo.loadMoreStarredRepositories() }
        appendStarted.await()
        appendJob.cancel()
        appendJob.join()

        assertTrue(appendJob.isCancelled)
        assertTrue(repo.hasMoreStarredRepositories())
        assertEquals(listOf("octo/one"), repo.peekStarredRepositories()?.map { it.fullName })

        val resumed = repo.loadMoreStarredRepositories().getOrThrow()
        assertEquals(listOf("octo/one", "octo/two"), resumed.map { it.fullName })
        assertFalse(repo.hasMoreStarredRepositories())
        assertEquals(listOf(null, "cursor_1", "cursor_1"), requestedCursors)
    }

    @Test
    fun repositorySetStarredDuringInFlightAppendResetsPaginationAndCaches() = runTest {
        val appendStarted = CompletableDeferred<Unit>()
        val appendGate = CompletableDeferred<Unit>()
        val requestedCursors = mutableListOf<String?>()
        var starCalls = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/user/starred/octo/one" -> {
                    starCalls++
                    respond(content = "", status = HttpStatusCode.NoContent)
                }
                "/graphql" -> {
                    val after = graphQlAfter(request)
                    requestedCursors += after
                    when (after) {
                        null -> respond(
                            content = graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1"),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                        "cursor_1" -> {
                            appendStarted.complete(Unit)
                            appendGate.await()
                            respond(
                                content = graphQlStarredPageJson("octo/stale", hasNextPage = true, endCursor = "cursor_2"),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/json")
                            )
                        }
                        else -> error("Unexpected cursor: $after")
                    }
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val store = StarredRecordingPersistentCacheStore()
        val repo = createRepository(
            engine = engine,
            diskCache = store,
            diskPersistScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        val appendJob = async { repo.loadMoreStarredRepositories() }
        appendStarted.await()

        repo.setStarred("octo", "one", starred = false).getOrThrow()
        assertEquals(1, starCalls)
        assertNull(repo.peekStarredRepositories())
        assertFalse(repo.hasMoreStarredRepositories())

        appendGate.complete(Unit)
        val staleAppend = appendJob.await().getOrThrow()
        assertTrue(staleAppend.isEmpty(), "a stale append must not resurrect invalidated cache")
        assertNull(repo.peekStarredRepositories())
        assertFalse(repo.hasMoreStarredRepositories())
        assertEquals(listOf(null, "cursor_1"), requestedCursors)
        assertTrue(
            store.entries.values.none { it.contains("octo/stale") },
            "stale page two must not overwrite the disk cache after invalidation"
        )

        val afterInvalidation = repo.loadMoreStarredRepositories().getOrThrow()
        assertTrue(afterInvalidation.isEmpty())
        assertEquals(listOf(null, "cursor_1"), requestedCursors, "reset pagination must not fetch another page")
    }

    @Test
    fun repositorySetStarredDuringInFlightRefreshDropsStaleRefresh() = runTest {
        val refreshStarted = CompletableDeferred<Unit>()
        val refreshGate = CompletableDeferred<Unit>()
        var firstPageRequests = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/user/starred/octo/one" -> respond(content = "", status = HttpStatusCode.NoContent)
                "/graphql" -> {
                    val after = graphQlAfter(request)
                    if (after == null) {
                        firstPageRequests++
                        if (firstPageRequests == 1) {
                            respond(
                                content = graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1"),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/json")
                            )
                        } else {
                            refreshStarted.complete(Unit)
                            refreshGate.await()
                            respond(
                                content = graphQlStarredPageJson("octo/stale", hasNextPage = true, endCursor = "cursor_stale"),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/json")
                            )
                        }
                    } else {
                        error("Unexpected cursor: $after")
                    }
                }
                else -> error("Unexpected path: ${request.url.encodedPath}")
            }
        }
        val store = StarredRecordingPersistentCacheStore()
        val repo = createRepository(
            engine = engine,
            diskCache = store,
            diskPersistScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        val refreshJob = async { repo.getStarredRepositories(forceRefresh = true) }
        refreshStarted.await()

        repo.setStarred("octo", "one", starred = false).getOrThrow()
        assertNull(repo.peekStarredRepositories())
        assertFalse(repo.hasMoreStarredRepositories())

        refreshGate.complete(Unit)
        val staleRefresh = refreshJob.await().getOrThrow()
        assertTrue(staleRefresh.isEmpty())
        assertNull(repo.peekStarredRepositories())
        assertFalse(repo.hasMoreStarredRepositories())
        assertTrue(store.entries.values.none { it.contains("octo/stale") })
    }

    @Test
    fun repositoryCancelledContendedRefreshCleansUpInFlightState() = runTest {
        val hangStarted = CompletableDeferred<Unit>()
        val hangGate = CompletableDeferred<Unit>()
        val requestedCursors = mutableListOf<String?>()
        var firstPageRequests = 0
        val engine = MockEngine { request ->
            val after = graphQlAfter(request)
            requestedCursors += after
            when {
                after == null && firstPageRequests++ == 0 -> respond(
                    content = graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                after == null -> {
                    hangStarted.complete(Unit)
                    hangGate.await()
                    respond(
                        content = graphQlStarredPageJson("octo/hung", hasNextPage = false, endCursor = null),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                after == "cursor_1" -> respond(
                    content = graphQlStarredPageJson("octo/two", hasNextPage = false, endCursor = null),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> error("Unexpected cursor: $after")
            }
        }
        val repo = createRepository(engine)
        repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        assertTrue(repo.hasMoreStarredRepositories())

        val refreshJob = launch { repo.getStarredRepositories(forceRefresh = true) }
        hangStarted.await()

        repo.viewerStarredMutex.lock()
        try {
            refreshJob.cancel()
            testScheduler.runCurrent()
            assertFalse(
                refreshJob.isCompleted,
                "refresh cleanup must wait for the contended mutex instead of dropping cleanup on cancellation"
            )
        } finally {
            repo.viewerStarredMutex.unlock()
        }
        refreshJob.join()
        assertTrue(refreshJob.isCancelled)

        val resumed = repo.loadMoreStarredRepositories().getOrThrow()
        assertEquals(listOf("octo/one", "octo/two"), resumed.map { it.fullName })
        assertFalse(repo.hasMoreStarredRepositories())
        assertEquals(listOf(null, null, "cursor_1"), requestedCursors)
    }

    @Test
    fun repositoryConcurrentLoadMoreRejectsDuplicateAppend() = runTest {
        val appendStarted = CompletableDeferred<Unit>()
        val appendGate = CompletableDeferred<Unit>()
        var cursorOneRequests = 0
        val engine = MockEngine { request ->
            val after = graphQlAfter(request)
            when (after) {
                null -> respond(
                    content = graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "cursor_1" -> {
                    cursorOneRequests++
                    appendStarted.complete(Unit)
                    appendGate.await()
                    respond(
                        content = graphQlStarredPageJson("octo/two", hasNextPage = false, endCursor = null),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                else -> error("Unexpected cursor: $after")
            }
        }
        val repo = createRepository(engine)
        repo.getStarredRepositories(forceRefresh = true).getOrThrow()

        val first = async { repo.loadMoreStarredRepositories() }
        appendStarted.await()
        val concurrent = repo.loadMoreStarredRepositories().getOrThrow()
        assertEquals(listOf("octo/one"), concurrent.map { it.fullName })
        assertEquals(1, cursorOneRequests, "concurrent loadMore must not issue a duplicate page request")

        appendGate.complete(Unit)
        val completed = first.await().getOrThrow()
        assertEquals(listOf("octo/one", "octo/two"), completed.map { it.fullName })
        assertFalse(repo.hasMoreStarredRepositories())
        assertEquals(1, cursorOneRequests)
    }

    @Test
    fun repositoryOutOfOrderRefreshCannotOverwriteNewerState() = runTest {
        val firstRefreshStarted = CompletableDeferred<Unit>()
        val firstRefreshGate = CompletableDeferred<Unit>()
        val requestedCursors = mutableListOf<String?>()
        var firstPageRequests = 0
        val engine = MockEngine { request ->
            val after = graphQlAfter(request)
            requestedCursors += after
            when (after) {
                null -> {
                    firstPageRequests++
                    if (firstPageRequests == 1) {
                        firstRefreshStarted.complete(Unit)
                        firstRefreshGate.await()
                        respond(
                            content = graphQlStarredPageJson("octo/old", hasNextPage = true, endCursor = "cursor_old"),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    } else {
                        respond(
                            content = graphQlStarredPageJson("octo/new", hasNextPage = true, endCursor = "cursor_new"),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    }
                }
                "cursor_new" -> respond(
                    content = graphQlStarredPageJson("octo/tail", hasNextPage = false, endCursor = null),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "cursor_old" -> error("older refresh must not rewind the cursor")
                else -> error("Unexpected cursor: $after")
            }
        }
        val repo = createRepository(engine)

        val staleRefreshJob = async { repo.getStarredRepositories(forceRefresh = true) }
        firstRefreshStarted.await()
        val fresh = repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        assertEquals(listOf("octo/new"), fresh.map { it.fullName })
        assertTrue(repo.hasMoreStarredRepositories())

        firstRefreshGate.complete(Unit)
        val stale = staleRefreshJob.await().getOrThrow()
        assertEquals(listOf("octo/new"), stale.map { it.fullName })
        assertEquals(listOf("octo/new"), repo.peekStarredRepositories()?.map { it.fullName })
        assertTrue(repo.hasMoreStarredRepositories())

        val nextPage = repo.loadMoreStarredRepositories().getOrThrow()
        assertEquals(listOf("octo/new", "octo/tail"), nextPage.map { it.fullName })
        assertFalse(repo.hasMoreStarredRepositories())
        assertEquals(listOf(null, null, "cursor_new"), requestedCursors)
    }

    @Test
    fun repositoryHasMoreStarredRepositoriesTracksCursorAndResets() = runTest {
        var pageTwoAttempts = 0
        val engine = MockEngine { request ->
            when (graphQlAfter(request)) {
                null -> respond(
                    content = graphQlStarredPageJson("octo/one", hasNextPage = true, endCursor = "cursor_1"),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "cursor_1" -> {
                    pageTwoAttempts++
                    if (pageTwoAttempts == 1) {
                        respond(
                            content = """{"message":"offline"}""",
                            status = HttpStatusCode.InternalServerError,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    } else {
                        respond(
                            content = graphQlStarredPageJson("octo/two", hasNextPage = false, endCursor = null),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    }
                }
                else -> error("Unexpected cursor")
            }
        }
        val repo = createRepository(engine)
        assertFalse(repo.hasMoreStarredRepositories())

        repo.getStarredRepositories(forceRefresh = true).getOrThrow()
        assertTrue(repo.hasMoreStarredRepositories())

        assertTrue(repo.loadMoreStarredRepositories().isFailure)
        assertTrue(repo.hasMoreStarredRepositories(), "failed page keeps pagination cursor")

        repo.loadMoreStarredRepositories().getOrThrow()
        assertFalse(repo.hasMoreStarredRepositories(), "final page clears hasMore")

        repo.clearMemoryCaches()
        assertFalse(repo.hasMoreStarredRepositories())
    }

    @Test
    fun forgejoFetchStarredRepositoriesPaginatesUntilShortPage() = runTest {
        val requestedPages = mutableListOf<Int>()
        val engine = MockEngine { request ->
            val page = request.url.parameters["page"]?.toIntOrNull() ?: 1
            requestedPages += page
            val items = when (page) {
                1 -> "[${restRepoJson(1, "forge/a")}, ${restRepoJson(2, "forge/b")}]"
                2 -> "[${restRepoJson(3, "forge/c")}]"
                else -> "[]"
            }
            respond(
                content = items,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val forgejo = ForgejoGiteaService(createClient(engine))
        val repos = forgejo.fetchStarredRepositories("https://codeberg.org/api/v1", limit = 2)

        assertEquals(listOf(1, 2), requestedPages)
        assertEquals(listOf("forge/a", "forge/b", "forge/c"), repos.map { it.fullName })
    }
}
