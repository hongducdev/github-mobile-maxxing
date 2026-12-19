package dev.maxxing.github.network

import dev.maxxing.github.auth.DeviceFlowClient
import dev.maxxing.github.auth.NotificationPreferences
import dev.maxxing.github.auth.SessionManager
import dev.maxxing.github.auth.ThemePreferences
import dev.maxxing.github.auth.TokenStore
import dev.maxxing.github.model.AuthSession
import dev.maxxing.github.model.IssueFilterPreset
import dev.maxxing.github.model.IssueOrPullKind
import dev.maxxing.github.model.ProviderType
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
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class MobileReviewActionsTokenStore(
    var session: AuthSession? = AuthSession("tok_mobile_review", userLogin = "reviewer")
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

class MobileReviewActionsNetworkTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun createClient(engine: MockEngine): HttpClient = HttpClient(engine) {
        install(ContentNegotiation) { json(json) }
    }

    private suspend fun createRepository(
        engine: MockEngine,
        session: AuthSession = AuthSession("tok_mobile_review", userLogin = "reviewer")
    ): GitHubRepository {
        val client = createClient(engine)
        val sessionManager = SessionManager(MobileReviewActionsTokenStore(session), DeviceFlowClient(client))
        sessionManager.initialize()
        return GitHubRepository(sessionManager = sessionManager, httpClient = client)
    }

    @Test
    fun threadReplyResolveAndUnresolveMutationsParseAndInvalidateSyncCache() = runTest {
        var threadResolved = false
        var syncRequests = 0
        val mutations = mutableListOf<String>()

        val engine = MockEngine { request ->
            assertEquals("/graphql", request.url.encodedPath)
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            val vars = req["variables"]?.jsonObject ?: error("missing variables")

            when {
                query.contains("reviewThreads") && query.contains("viewerViewedState") -> {
                    syncRequests++
                    respond(
                        content = """
                            {
                              "data": {
                                "repository": {
                                  "pullRequest": {
                                    "files": {
                                      "pageInfo": { "hasNextPage": false, "endCursor": null },
                                      "nodes": [{ "path": "src/A.kt", "viewerViewedState": "UNVIEWED" }]
                                    },
                                    "reviews": { "nodes": [] },
                                    "reviewThreads": {
                                      "nodes": [{
                                        "id": "PRRT_1",
                                        "path": "src/A.kt",
                                        "line": 12,
                                        "originalLine": 12,
                                        "startLine": null,
                                        "diffSide": "RIGHT",
                                        "subjectType": "LINE",
                                        "isResolved": $threadResolved,
                                        "isOutdated": false,
                                        "viewerCanReply": true,
                                        "viewerCanResolve": true,
                                        "viewerCanUnresolve": true,
                                        "comments": {
                                          "nodes": [{
                                            "id": "PRC_1",
                                            "path": "src/A.kt",
                                            "line": 12,
                                            "originalLine": 12,
                                            "startLine": null,
                                            "subjectType": "LINE",
                                            "body": "Original thread comment",
                                            "createdAt": "2026-12-19T00:00:00Z",
                                            "state": "SUBMITTED",
                                            "viewerCanUpdate": false,
                                            "viewerCanDelete": false,
                                            "author": { "login": "alice", "avatarUrl": "", "url": "" },
                                            "pullRequestReview": { "id": "PRR_done", "state": "COMMENTED" }
                                          }]
                                        }
                                      }]
                                    }
                                  }
                                }
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("addPullRequestReviewThreadReply") -> {
                    mutations += "reply"
                    assertEquals("PRRT_1", vars["threadId"]?.jsonPrimitive?.contentOrNull)
                    assertEquals("Reply body", vars["body"]?.jsonPrimitive?.contentOrNull)
                    assertTrue(
                        query.contains("addPullRequestReviewThreadReply(input: { pullRequestReviewThreadId: \$threadId, body: \$body })")
                    )
                    respond(
                        content = """
                            {
                              "data": {
                                "addPullRequestReviewThreadReply": {
                                  "comment": {
                                    "id": "PRC_2",
                                    "path": "src/A.kt",
                                    "line": 12,
                                    "originalLine": 12,
                                    "startLine": null,
                                    "subjectType": "LINE",
                                    "body": "Reply body",
                                    "createdAt": "2026-12-19T00:01:00Z",
                                    "state": "SUBMITTED",
                                    "viewerCanUpdate": true,
                                    "viewerCanDelete": true,
                                    "author": { "login": "reviewer", "avatarUrl": "", "url": "" },
                                    "pullRequestReview": { "id": "PRR_done", "state": "COMMENTED" }
                                  }
                                }
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("unresolveReviewThread") -> {
                    mutations += "unresolve"
                    assertEquals("PRRT_1", vars["threadId"]?.jsonPrimitive?.contentOrNull)
                    assertTrue(query.contains("unresolveReviewThread(input: { threadId: \$threadId })"))
                    threadResolved = false
                    respond(
                        content = """{ "data": { "unresolveReviewThread": { "thread": { "id": "PRRT_1", "isResolved": false } } } }""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("resolveReviewThread") -> {
                    mutations += "resolve"
                    assertEquals("PRRT_1", vars["threadId"]?.jsonPrimitive?.contentOrNull)
                    assertFalse(query.contains("unresolveReviewThread"))
                    assertTrue(query.contains("resolveReviewThread(input: { threadId: \$threadId })"))
                    threadResolved = true
                    respond(
                        content = """{ "data": { "resolveReviewThread": { "thread": { "id": "PRRT_1", "isResolved": true } } } }""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                else -> error("Unexpected GraphQL query: $query")
            }
        }

        val repo = createRepository(engine)

        val initialState = repo.getPullReviewSyncState("octo", "app", 74).getOrThrow()
        assertEquals(1, syncRequests)
        val initialThread = initialState.threads.single()
        assertFalse(initialThread.isResolved)
        assertTrue(initialThread.viewerCanReply)
        assertTrue(initialThread.viewerCanResolve)
        assertTrue(initialThread.viewerCanUnresolve)

        val reply = repo.replyToPullReviewThread("octo", "app", 74, "PRRT_1", "Reply body").getOrThrow()
        assertEquals("PRC_2", reply.id)
        assertEquals("Reply body", reply.body)
        assertEquals("reviewer", reply.author.login)
        assertFalse(reply.isPending)
        assertNull(repo.peekPullReviewSyncState("octo", "app", 74))

        val resolved = repo.resolvePullReviewThread("octo", "app", 74, "PRRT_1").getOrThrow()
        assertEquals("PRRT_1", resolved.threadId)
        assertTrue(resolved.isResolved)
        assertNull(repo.peekPullReviewSyncState("octo", "app", 74))

        val refreshed = repo.getPullReviewSyncState("octo", "app", 74).getOrThrow()
        assertEquals(2, syncRequests)
        assertTrue(refreshed.threads.single().isResolved)

        val unresolved = repo.unresolvePullReviewThread("octo", "app", 74, "PRRT_1").getOrThrow()
        assertEquals("PRRT_1", unresolved.threadId)
        assertFalse(unresolved.isResolved)
        assertNull(repo.peekPullReviewSyncState("octo", "app", 74))

        assertEquals(listOf("reply", "resolve", "unresolve"), mutations)
    }

    @Test
    fun issueAndPullEditMutationsSendExpectedVariablesAndInvalidateDetailAndListCaches() = runTest {
        var issueTitle = "Old issue"
        var issueBody = "Old issue body"
        var prTitle = "Old PR"
        var prBody = "Old PR body"
        var issueDetailRequests = 0
        var prDetailRequests = 0
        var searchRequests = 0
        var repoIssuesRequests = 0
        var issueMutationRequests = 0
        var prMutationRequests = 0

        val engine = MockEngine { request ->
            assertEquals("/graphql", request.url.encodedPath)
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            val vars = req["variables"]?.jsonObject ?: error("missing variables")

            when {
                query.contains("issueOrPullRequest(number: 10)") -> {
                    issueDetailRequests++
                    respond(
                        content = """
                            {
                              "data": {
                                "repository": {
                                  "viewerPermission": "WRITE",
                                  "mergeCommitAllowed": true,
                                  "squashMergeAllowed": true,
                                  "rebaseMergeAllowed": true,
                                  "issueOrPullRequest": {
                                    "__typename": "Issue",
                                    "id": "ISSUE_10",
                                    "number": 10,
                                    "title": "$issueTitle",
                                    "body": "$issueBody",
                                    "state": "OPEN",
                                    "url": "https://github.com/octo/app/issues/10",
                                    "viewerCanUpdate": true,
                                    "createdAt": "2026-12-01T00:00:00Z",
                                    "updatedAt": "2026-12-02T00:00:00Z",
                                    "author": { "login": "alice", "avatarUrl": "", "url": "" },
                                    "labels": { "nodes": [] },
                                    "assignees": { "nodes": [] },
                                    "milestone": null,
                                    "reactionGroups": [],
                                    "timelineItems": { "nodes": [] }
                                  }
                                }
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("issueOrPullRequest(number: 20)") -> {
                    prDetailRequests++
                    respond(
                        content = """
                            {
                              "data": {
                                "repository": {
                                  "viewerPermission": "WRITE",
                                  "mergeCommitAllowed": true,
                                  "squashMergeAllowed": true,
                                  "rebaseMergeAllowed": true,
                                  "issueOrPullRequest": {
                                    "__typename": "PullRequest",
                                    "id": "PR_20",
                                    "number": 20,
                                    "title": "$prTitle",
                                    "body": "$prBody",
                                    "state": "OPEN",
                                    "isDraft": false,
                                    "url": "https://github.com/octo/app/pull/20",
                                    "viewerCanUpdate": true,
                                    "createdAt": "2026-12-01T00:00:00Z",
                                    "updatedAt": "2026-12-02T00:00:00Z",
                                    "headRefName": "feat/change",
                                    "headRefOid": "sha20",
                                    "headRepository": { "name": "app", "owner": { "login": "octo" } },
                                    "baseRefName": "main",
                                    "additions": 3,
                                    "deletions": 1,
                                    "changedFiles": 1,
                                    "mergeable": "MERGEABLE",
                                    "mergeStateStatus": "CLEAN",
                                    "reviewDecision": null,
                                    "author": { "login": "alice", "avatarUrl": "", "url": "" },
                                    "labels": { "nodes": [] },
                                    "assignees": { "nodes": [] },
                                    "reviewRequests": { "nodes": [] },
                                    "milestone": null,
                                    "reactionGroups": [],
                                    "commits": { "nodes": [] },
                                    "timelineItems": { "nodes": [] }
                                  }
                                }
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("search(query:") -> {
                    searchRequests++
                    respond(
                        content = """{ "data": { "search": { "nodes": [] } } }""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("issues(first: 30") -> {
                    repoIssuesRequests++
                    respond(
                        content = """{ "data": { "repository": { "issues": { "nodes": [] } } } }""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("updateIssue(") -> {
                    issueMutationRequests++
                    assertEquals("ISSUE_10", vars["id"]?.jsonPrimitive?.contentOrNull)
                    assertEquals("New issue", vars["title"]?.jsonPrimitive?.contentOrNull)
                    assertEquals("  Body line  \n", vars["body"]?.jsonPrimitive?.contentOrNull)
                    assertTrue(query.contains("updateIssue(input: { id: \$id, title: \$title, body: \$body })"))
                    issueTitle = "New issue"
                    issueBody = "  Body line  \n"
                    respond(
                        content = """{ "data": { "updateIssue": { "issue": { "id": "ISSUE_10", "title": "New issue" } } } }""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("updatePullRequest(") -> {
                    prMutationRequests++
                    assertEquals("PR_20", vars["pullRequestId"]?.jsonPrimitive?.contentOrNull)
                    assertEquals("New PR title", vars["title"]?.jsonPrimitive?.contentOrNull)
                    assertEquals("New PR body\nwith lines", vars["body"]?.jsonPrimitive?.contentOrNull)
                    assertTrue(query.contains("updatePullRequest(input: { pullRequestId: \$pullRequestId, title: \$title, body: \$body })"))
                    prTitle = "New PR title"
                    prBody = "New PR body\nwith lines"
                    respond(
                        content = """{ "data": { "updatePullRequest": { "pullRequest": { "id": "PR_20", "title": "New PR title" } } } }""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                else -> error("Unexpected GraphQL query: $query")
            }
        }

        val repo = createRepository(engine)

        val issueBefore = repo.getIssueOrPullDetail("octo", "app", 10).getOrThrow()
        assertEquals("Old issue", issueBefore.title)
        assertEquals("Old issue body", issueBefore.body)
        repo.getRepoIssuesOrPulls("octo", "app", pullRequests = false).getOrThrow()
        repo.getMyIssuesAndPulls(IssueFilterPreset.CREATED, "reviewer").getOrThrow()
        assertNotNull(repo.peekIssueOrPullDetail("octo", "app", 10))
        assertNotNull(repo.peekRepoIssuesOrPulls("octo", "app", pullRequests = false))
        assertNotNull(repo.peekMyIssuesAndPulls(IssueFilterPreset.CREATED, "reviewer"))

        repo.updateIssueOrPullContent(
            owner = "octo",
            repo = "app",
            number = 10,
            nodeId = "ISSUE_10",
            kind = IssueOrPullKind.ISSUE,
            title = "New issue",
            body = "  Body line  \n"
        ).getOrThrow()
        assertEquals(1, issueMutationRequests)
        assertNull(repo.peekIssueOrPullDetail("octo", "app", 10))
        assertNull(repo.peekRepoIssuesOrPulls("octo", "app", pullRequests = false))
        assertNull(repo.peekMyIssuesAndPulls(IssueFilterPreset.CREATED, "reviewer"))

        val issueAfter = repo.getIssueOrPullDetail("octo", "app", 10).getOrThrow()
        assertEquals("New issue", issueAfter.title)
        assertEquals("  Body line  \n", issueAfter.body)
        assertEquals(2, issueDetailRequests)
        assertNotNull(repo.getRepoIssuesOrPulls("octo", "app", pullRequests = false).getOrThrow())
        assertEquals(2, repoIssuesRequests)
        assertNotNull(repo.getMyIssuesAndPulls(IssueFilterPreset.CREATED, "reviewer").getOrThrow())
        assertEquals(2, searchRequests)

        val prBefore = repo.getIssueOrPullDetail("octo", "app", 20).getOrThrow()
        assertEquals("Old PR", prBefore.title)
        repo.updateIssueOrPullContent(
            owner = "octo",
            repo = "app",
            number = 20,
            nodeId = "PR_20",
            kind = IssueOrPullKind.PULL_REQUEST,
            title = "New PR title",
            body = "New PR body\nwith lines"
        ).getOrThrow()
        assertEquals(1, prMutationRequests)
        assertNull(repo.peekIssueOrPullDetail("octo", "app", 20))

        val prAfter = repo.getIssueOrPullDetail("octo", "app", 20).getOrThrow()
        assertEquals("New PR title", prAfter.title)
        assertEquals("New PR body\nwith lines", prAfter.body)
        assertEquals(2, prDetailRequests)

        val blankTitle = repo.updateIssueOrPullContent(
            owner = "octo",
            repo = "app",
            number = 10,
            nodeId = "ISSUE_10",
            kind = IssueOrPullKind.ISSUE,
            title = "   ",
            body = "body"
        )
        assertTrue(blankTitle.isFailure)
        assertTrue(blankTitle.exceptionOrNull() is GitHubApiException)
        assertEquals(422, (blankTitle.exceptionOrNull() as GitHubApiException).statusCode)
        assertEquals(1, issueMutationRequests)
    }

    @Test
    fun allNewMutationsPropagateGraphQlErrors() = runTest {
        var requests = 0
        val engine = MockEngine {
            requests++
            respond(
                content = """
                    {
                      "data": {
                        "addPullRequestReviewThreadReply": null,
                        "resolveReviewThread": null,
                        "unresolveReviewThread": null,
                        "updateIssue": null,
                        "updatePullRequest": null
                      },
                      "errors": [{ "message": "Forbidden mutation" }]
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val gql = GitHubGraphQlService(createClient(engine))

        val failures = listOf(
            assertFailsWith<GitHubApiException> { gql.addPullRequestReviewThreadReply("PRRT_1", "Reply") },
            assertFailsWith<GitHubApiException> { gql.resolveReviewThread("PRRT_1") },
            assertFailsWith<GitHubApiException> { gql.unresolveReviewThread("PRRT_1") },
            assertFailsWith<GitHubApiException> { gql.updateIssueOrPullContent("ISSUE_10", IssueOrPullKind.ISSUE, "Title", "Body") },
            assertFailsWith<GitHubApiException> { gql.updateIssueOrPullContent("PR_20", IssueOrPullKind.PULL_REQUEST, "Title", "Body") }
        )
        assertEquals(5, requests)
        failures.forEach { error ->
            assertTrue(error.message.contains("Forbidden mutation"), "Unexpected error: ${error.message}")
        }
    }

    @Test
    fun serviceBlankArgumentGuardsRejectBeforeNetworkAndAllowEmptyBodyEdit() = runTest {
        var requests = 0
        var lastUpdateBody: String? = null
        val engine = MockEngine { request ->
            requests++
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            val vars = req["variables"]?.jsonObject ?: error("missing variables")
            lastUpdateBody = vars["body"]?.jsonPrimitive?.contentOrNull
            when {
                query.contains("updateIssue(") -> respond(
                    content = """{ "data": { "updateIssue": { "issue": { "id": "ISSUE_10", "title": "Title", "body": "" } } } }""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                query.contains("updatePullRequest(") -> respond(
                    content = """{ "data": { "updatePullRequest": { "pullRequest": { "id": "PR_20", "title": "Title", "body": "" } } } }""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> error("Unexpected query: $query")
            }
        }
        val gql = GitHubGraphQlService(createClient(engine))

        suspend fun expectBlankRejection(block: suspend () -> Unit) {
            val error = assertFailsWith<GitHubApiException> { block() }
            assertEquals(422, error.statusCode)
        }

        expectBlankRejection { gql.addPullRequestReviewThreadReply("", "Reply") }
        expectBlankRejection { gql.addPullRequestReviewThreadReply("   ", "Reply") }
        expectBlankRejection { gql.addPullRequestReviewThreadReply("PRRT_1", "") }
        expectBlankRejection { gql.addPullRequestReviewThreadReply("PRRT_1", "   \n") }
        expectBlankRejection { gql.resolveReviewThread("") }
        expectBlankRejection { gql.resolveReviewThread("  ") }
        expectBlankRejection { gql.unresolveReviewThread("") }
        expectBlankRejection { gql.updateIssueOrPullContent("", IssueOrPullKind.ISSUE, "Title", "Body") }
        expectBlankRejection { gql.updateIssueOrPullContent("  ", IssueOrPullKind.PULL_REQUEST, "Title", "Body") }
        expectBlankRejection { gql.updateIssueOrPullContent("ISSUE_10", IssueOrPullKind.ISSUE, "", "Body") }
        expectBlankRejection { gql.updateIssueOrPullContent("ISSUE_10", IssueOrPullKind.ISSUE, "   ", "Body") }
        assertEquals(0, requests)

        gql.updateIssueOrPullContent("ISSUE_10", IssueOrPullKind.ISSUE, "Title", "")
        assertEquals(1, requests)
        assertEquals("", lastUpdateBody)
        gql.updateIssueOrPullContent("PR_20", IssueOrPullKind.PULL_REQUEST, "Title", "")
        assertEquals(2, requests)
        assertEquals("", lastUpdateBody)
    }

    @Test
    fun repositoryMutationFailuresPreserveCachedSyncDetailAndListState() = runTest {
        var failureMode: String? = null
        var syncRequests = 0
        val graphqlHeaders = headersOf(HttpHeaders.ContentType, "application/json")
        val engine = MockEngine { request ->
            assertEquals("/graphql", request.url.encodedPath)
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            val isMutation = listOf(
                "addPullRequestReviewThreadReply",
                "resolveReviewThread",
                "unresolveReviewThread",
                "updateIssue(",
                "updatePullRequest("
            ).any { query.contains(it) }
            if (isMutation && failureMode != null) {
                when (failureMode) {
                    "http403" -> respond("""{ "message": "Forbidden" }""", HttpStatusCode.Forbidden, graphqlHeaders)
                    "http500" -> respond("""{ "message": "Server error" }""", HttpStatusCode.InternalServerError, graphqlHeaders)
                    "graphql" -> respond(
                        """{ "errors": [{ "message": "Forbidden mutation" }] }""",
                        HttpStatusCode.OK,
                        graphqlHeaders
                    )
                    "nullPayload" -> respond(
                        """
                        {
                          "data": {
                            "addPullRequestReviewThreadReply": null,
                            "resolveReviewThread": null,
                            "unresolveReviewThread": null,
                            "updateIssue": null,
                            "updatePullRequest": null
                          }
                        }
                        """.trimIndent(),
                        HttpStatusCode.OK,
                        graphqlHeaders
                    )
                    else -> error("Unknown failure mode: $failureMode")
                }
            } else {
                when {
                    query.contains("reviewThreads") && query.contains("viewerViewedState") -> {
                        syncRequests++
                        respond(
                            content = """
                                {
                                  "data": {
                                    "repository": {
                                      "pullRequest": {
                                        "files": {
                                          "pageInfo": { "hasNextPage": false, "endCursor": null },
                                          "nodes": [{ "path": "src/A.kt", "viewerViewedState": "UNVIEWED" }]
                                        },
                                        "reviews": { "nodes": [] },
                                        "reviewThreads": {
                                          "nodes": [{
                                            "id": "PRRT_1",
                                            "path": "src/A.kt",
                                            "line": 12,
                                            "originalLine": 12,
                                            "startLine": null,
                                            "diffSide": "RIGHT",
                                            "subjectType": "LINE",
                                            "isResolved": false,
                                            "isOutdated": false,
                                            "viewerCanReply": true,
                                            "viewerCanResolve": true,
                                            "viewerCanUnresolve": true,
                                            "comments": {
                                              "nodes": [{
                                                "id": "PRC_1",
                                                "body": "Original comment",
                                                "createdAt": "2026-12-19T00:00:00Z",
                                                "state": "SUBMITTED",
                                                "viewerCanUpdate": false,
                                                "viewerCanDelete": false,
                                                "author": { "login": "alice", "avatarUrl": "", "url": "" },
                                                "pullRequestReview": { "id": "PRR_done", "state": "COMMENTED" }
                                              }]
                                            }
                                          }]
                                        }
                                      }
                                    }
                                  }
                                }
                            """.trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = graphqlHeaders
                        )
                    }

                    query.contains("issueOrPullRequest(number: 10)") -> respond(
                        content = """
                            {
                              "data": {
                                "repository": {
                                  "viewerPermission": "WRITE",
                                  "mergeCommitAllowed": true,
                                  "squashMergeAllowed": true,
                                  "rebaseMergeAllowed": true,
                                  "issueOrPullRequest": {
                                    "__typename": "Issue",
                                    "id": "ISSUE_10",
                                    "number": 10,
                                    "title": "Cached issue",
                                    "body": "Cached issue body",
                                    "state": "OPEN",
                                    "url": "https://github.com/octo/app/issues/10",
                                    "viewerCanUpdate": true,
                                    "createdAt": "2026-12-01T00:00:00Z",
                                    "updatedAt": "2026-12-02T00:00:00Z",
                                    "author": { "login": "alice", "avatarUrl": "", "url": "" },
                                    "labels": { "nodes": [] },
                                    "assignees": { "nodes": [] },
                                    "milestone": null,
                                    "reactionGroups": [],
                                    "timelineItems": { "nodes": [] }
                                  }
                                }
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = graphqlHeaders
                    )

                    query.contains("issueOrPullRequest(number: 20)") -> respond(
                        content = """
                            {
                              "data": {
                                "repository": {
                                  "viewerPermission": "WRITE",
                                  "mergeCommitAllowed": true,
                                  "squashMergeAllowed": true,
                                  "rebaseMergeAllowed": true,
                                  "issueOrPullRequest": {
                                    "__typename": "PullRequest",
                                    "id": "PR_20",
                                    "number": 20,
                                    "title": "Cached PR",
                                    "body": "Cached PR body",
                                    "state": "OPEN",
                                    "isDraft": false,
                                    "url": "https://github.com/octo/app/pull/20",
                                    "viewerCanUpdate": true,
                                    "createdAt": "2026-12-01T00:00:00Z",
                                    "updatedAt": "2026-12-02T00:00:00Z",
                                    "headRefName": "feat/change",
                                    "headRefOid": "sha20",
                                    "headRepository": { "name": "app", "owner": { "login": "octo" } },
                                    "baseRefName": "main",
                                    "additions": 3,
                                    "deletions": 1,
                                    "changedFiles": 1,
                                    "mergeable": "MERGEABLE",
                                    "mergeStateStatus": "CLEAN",
                                    "reviewDecision": null,
                                    "author": { "login": "alice", "avatarUrl": "", "url": "" },
                                    "labels": { "nodes": [] },
                                    "assignees": { "nodes": [] },
                                    "reviewRequests": { "nodes": [] },
                                    "milestone": null,
                                    "reactionGroups": [],
                                    "commits": { "nodes": [] },
                                    "timelineItems": { "nodes": [] }
                                  }
                                }
                              }
                            }
                        """.trimIndent(),
                        status = HttpStatusCode.OK,
                        headers = graphqlHeaders
                    )

                    query.contains("search(query:") -> respond(
                        """{ "data": { "search": { "nodes": [] } } }""",
                        HttpStatusCode.OK,
                        graphqlHeaders
                    )

                    query.contains("issues(first: 30") -> respond(
                        """{ "data": { "repository": { "issues": { "nodes": [] } } } }""",
                        HttpStatusCode.OK,
                        graphqlHeaders
                    )

                    else -> error("Unexpected GraphQL query: $query")
                }
            }
        }
        val repo = createRepository(engine)

        val seededSync = repo.getPullReviewSyncState("octo", "app", 74).getOrThrow()
        val seededIssue = repo.getIssueOrPullDetail("octo", "app", 10).getOrThrow()
        val seededPr = repo.getIssueOrPullDetail("octo", "app", 20).getOrThrow()
        val seededMyIssues = repo.getMyIssuesAndPulls(IssueFilterPreset.CREATED, "reviewer").getOrThrow()
        val seededRepoIssues = repo.getRepoIssuesOrPulls("octo", "app", pullRequests = false).getOrThrow()
        assertEquals(1, syncRequests)
        assertEquals("Cached issue", seededIssue.title)
        assertEquals("Cached PR", seededPr.title)

        val failuresByMode = listOf(
            "http403" to 403,
            "http500" to 500,
            "graphql" to 422,
            "nullPayload" to 422
        )
        for ((mode, expectedStatus) in failuresByMode) {
            failureMode = mode
            val results = listOf(
                repo.replyToPullReviewThread("octo", "app", 74, "PRRT_1", "Reply"),
                repo.resolvePullReviewThread("octo", "app", 74, "PRRT_1"),
                repo.unresolvePullReviewThread("octo", "app", 74, "PRRT_1"),
                repo.updateIssueOrPullContent(
                    "octo", "app", 10, "ISSUE_10", IssueOrPullKind.ISSUE, "New", "Body"
                ),
                repo.updateIssueOrPullContent(
                    "octo", "app", 20, "PR_20", IssueOrPullKind.PULL_REQUEST, "New", "Body"
                )
            )
            results.forEach { result ->
                assertTrue(result.isFailure, "Expected failure in mode $mode")
                val error = assertNotNull(
                    result.exceptionOrNull() as? GitHubApiException,
                    "Expected GitHubApiException in mode $mode, got ${result.exceptionOrNull()}"
                )
                assertEquals(expectedStatus, error.statusCode, "Unexpected status in mode $mode")
            }
            assertEquals(seededSync, repo.peekPullReviewSyncState("octo", "app", 74), "sync cache changed in $mode")
            assertEquals(seededIssue, repo.peekIssueOrPullDetail("octo", "app", 10), "issue detail cache changed in $mode")
            assertEquals(seededPr, repo.peekIssueOrPullDetail("octo", "app", 20), "PR detail cache changed in $mode")
            assertEquals(
                seededMyIssues,
                repo.peekMyIssuesAndPulls(IssueFilterPreset.CREATED, "reviewer"),
                "my issues cache changed in $mode"
            )
            assertEquals(
                seededRepoIssues,
                repo.peekRepoIssuesOrPulls("octo", "app", pullRequests = false),
                "repo issues cache changed in $mode"
            )
        }
    }

    @Test
    fun forgejoAndLocalRejectNewGitHubOnlyMutationsWith501AndNoNetworkCalls() = runTest {
        var requests = 0
        val engine = MockEngine {
            requests++
            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val sessions = listOf(
            AuthSession(
                accessToken = "fg_token",
                userLogin = "jdoe",
                providerType = ProviderType.FORGEJO_GITEA,
                baseUrl = "https://codeberg.org",
                apiBaseUrl = "https://codeberg.org/api/v1"
            ),
            AuthSession(
                accessToken = "local_token",
                userLogin = "localuser",
                providerType = ProviderType.LOCAL,
                baseUrl = "",
                apiBaseUrl = ""
            )
        )

        for (session in sessions) {
            val repo = createRepository(engine = engine, session = session)
            val failures = listOf(
                repo.replyToPullReviewThread("jdoe", "demo", 1, "PRRT_1", "Reply"),
                repo.resolvePullReviewThread("jdoe", "demo", 1, "PRRT_1"),
                repo.unresolvePullReviewThread("jdoe", "demo", 1, "PRRT_1"),
                repo.updateIssueOrPullContent(
                    "jdoe", "demo", 1, "ISSUE_1", IssueOrPullKind.ISSUE, "Title", "Body"
                ),
                repo.updateIssueOrPullContent(
                    "jdoe", "demo", 2, "PR_2", IssueOrPullKind.PULL_REQUEST, "Title", "Body"
                )
            )
            failures.forEach { result ->
                assertTrue(result.isFailure, "Expected failure for ${session.providerType}")
                val error = assertNotNull(
                    result.exceptionOrNull() as? GitHubApiException,
                    "Expected GitHubApiException for ${session.providerType}"
                )
                assertEquals(501, error.statusCode, "Expected synthetic 501 for ${session.providerType}")
            }
        }
        assertEquals(0, requests)
    }

    @Test
    fun syncQuerySelectsPermissionFieldsNewestCommentsAndParsesFlagsIndependently() = runTest {
        var syncQuery = ""
        val engine = MockEngine { request ->
            assertEquals("/graphql", request.url.encodedPath)
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            if (query.contains("reviewThreads") && query.contains("viewerViewedState")) {
                syncQuery = query
                val newestComments = (6..25).joinToString(",") { n ->
                    """
                    {
                      "id": "PRC_$n",
                      "body": "Comment $n",
                      "createdAt": "2026-12-19T00:00:00Z",
                      "state": "SUBMITTED",
                      "viewerCanUpdate": false,
                      "viewerCanDelete": false,
                      "author": { "login": "alice", "avatarUrl": "", "url": "" },
                      "pullRequestReview": { "id": "PRR_done", "state": "COMMENTED" }
                    }
                    """.trimIndent()
                }
                respond(
                    content = """
                        {
                          "data": {
                            "repository": {
                              "pullRequest": {
                                "files": {
                                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                                  "nodes": [{ "path": "src/A.kt", "viewerViewedState": "UNVIEWED" }]
                                },
                                "reviews": { "nodes": [] },
                                "reviewThreads": {
                                  "nodes": [
                                    {
                                      "id": "PRRT_mixed_a",
                                      "path": "src/A.kt",
                                      "line": 10,
                                      "originalLine": 10,
                                      "startLine": null,
                                      "diffSide": "RIGHT",
                                      "subjectType": "LINE",
                                      "isResolved": false,
                                      "isOutdated": false,
                                      "viewerCanReply": true,
                                      "viewerCanResolve": false,
                                      "viewerCanUnresolve": true,
                                      "comments": { "nodes": [$newestComments] }
                                    },
                                    {
                                      "id": "PRRT_mixed_b",
                                      "path": "src/A.kt",
                                      "line": 20,
                                      "originalLine": 20,
                                      "startLine": null,
                                      "diffSide": "RIGHT",
                                      "subjectType": "LINE",
                                      "isResolved": false,
                                      "isOutdated": false,
                                      "viewerCanReply": false,
                                      "viewerCanResolve": true,
                                      "viewerCanUnresolve": false,
                                      "comments": {
                                        "nodes": [{
                                          "id": "PRC_other",
                                          "body": "Other",
                                          "createdAt": "2026-12-19T00:00:00Z",
                                          "state": "SUBMITTED",
                                          "viewerCanUpdate": false,
                                          "viewerCanDelete": false,
                                          "author": { "login": "alice", "avatarUrl": "", "url": "" },
                                          "pullRequestReview": { "id": "PRR_done", "state": "COMMENTED" }
                                        }]
                                      }
                                    }
                                  ]
                                }
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
            } else {
                error("Unexpected query: $query")
            }
        }
        val repo = createRepository(engine)

        val state = repo.getPullReviewSyncState("octo", "app", 74).getOrThrow()

        assertTrue(syncQuery.contains("viewerCanReply"), "Sync query must select viewerCanReply")
        assertTrue(syncQuery.contains("viewerCanResolve"), "Sync query must select viewerCanResolve")
        assertTrue(syncQuery.contains("viewerCanUnresolve"), "Sync query must select viewerCanUnresolve")
        assertTrue(syncQuery.contains("comments(last: 20)"), "Sync query must fetch newest thread comments")
        assertFalse(syncQuery.contains("comments(first: 20)"), "Sync query must not fetch oldest-only thread comments")

        val threadA = state.threads.first { it.id == "PRRT_mixed_a" }
        assertTrue(threadA.viewerCanReply)
        assertFalse(threadA.viewerCanResolve)
        assertTrue(threadA.viewerCanUnresolve)
        assertEquals(20, threadA.comments.size)
        assertEquals("PRC_6", threadA.comments.first().id)
        assertEquals("PRC_25", threadA.comments.last().id)

        val threadB = state.threads.first { it.id == "PRRT_mixed_b" }
        assertFalse(threadB.viewerCanReply)
        assertTrue(threadB.viewerCanResolve)
        assertFalse(threadB.viewerCanUnresolve)
    }

    @Test
    fun threadReplyMutationPreservesPendingFlagFromCommentAndPendingReview() = runTest {
        var call = 0
        val engine = MockEngine { request ->
            assertEquals("/graphql", request.url.encodedPath)
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            assertTrue(query.contains("addPullRequestReviewThreadReply"))
            call++
            val (commentState, reviewState) = when (call) {
                1 -> "PENDING" to "PENDING"
                2 -> "SUBMITTED" to "PENDING"
                else -> "SUBMITTED" to "COMMENTED"
            }
            respond(
                content = """
                    {
                      "data": {
                        "addPullRequestReviewThreadReply": {
                          "comment": {
                            "id": "PRC_pending_$call",
                            "path": "src/A.kt",
                            "line": 12,
                            "originalLine": 12,
                            "startLine": null,
                            "subjectType": "LINE",
                            "body": "Reply body",
                            "createdAt": "2026-12-19T00:01:00Z",
                            "state": "$commentState",
                            "viewerCanUpdate": true,
                            "viewerCanDelete": true,
                            "author": { "login": "reviewer", "avatarUrl": "", "url": "" },
                            "pullRequestReview": { "id": "PRR_$call", "state": "$reviewState" }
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

        val pendingByState = gql.addPullRequestReviewThreadReply("PRRT_1", "Reply body")
        assertTrue(pendingByState.isPending, "PENDING comment state must mark the reply pending")
        val pendingByReview = gql.addPullRequestReviewThreadReply("PRRT_1", "Reply body")
        assertTrue(pendingByReview.isPending, "PENDING pullRequestReview state must mark the reply pending")
        val published = gql.addPullRequestReviewThreadReply("PRRT_1", "Reply body")
        assertFalse(published.isPending, "Submitted comment on a published review must stay non-pending")
    }

    @Test
    fun olderInFlightSyncFetchCannotOverwriteFreshCacheAfterMutationInvalidation() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var syncRequests = 0

        val engine = MockEngine { request ->
            assertEquals("/graphql", request.url.encodedPath)
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            when {
                query.contains("reviewThreads") -> {
                    syncRequests++
                    val requestNumber = syncRequests
                    if (requestNumber == 1) {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                    val body = if (requestNumber == 1) "stale-comment" else "fresh-comment"
                    respond(
                        content = reviewSyncTestResponse(body),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }

                query.contains("addPullRequestReviewThreadReply") -> respond(
                    content = """
                        {
                          "data": {
                            "addPullRequestReviewThreadReply": {
                              "comment": {
                                "id": "PRC_2",
                                "path": "src/A.kt",
                                "line": 12,
                                "originalLine": 12,
                                "startLine": null,
                                "subjectType": "LINE",
                                "body": "Reply body",
                                "createdAt": "2026-12-19T00:01:00Z",
                                "state": "SUBMITTED",
                                "viewerCanUpdate": false,
                                "viewerCanDelete": false,
                                "author": { "login": "reviewer", "avatarUrl": "", "url": "" },
                                "pullRequestReview": { "id": "PRR_done", "state": "COMMENTED" }
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )

                else -> error("Unexpected query: $query")
            }
        }
        val repo = createRepository(engine)

        val olderFetch = async { repo.getPullReviewSyncState("octo", "app", 74, forceRefresh = true) }
        firstStarted.await()
        assertTrue(repo.replyToPullReviewThread("octo", "app", 74, "PRRT_1", "Reply body").isSuccess)

        val fresh = repo.getPullReviewSyncState("octo", "app", 74, forceRefresh = true).getOrThrow()
        assertEquals("fresh-comment", fresh.threads.single().comments.single().body)
        assertEquals(
            "fresh-comment",
            repo.peekPullReviewSyncState("octo", "app", 74)?.threads?.single()?.comments?.single()?.body
        )

        releaseFirst.complete(Unit)
        val staleResult = olderFetch.await().getOrThrow()
        assertEquals("stale-comment", staleResult.threads.single().comments.single().body)
        assertEquals(
            "fresh-comment",
            repo.peekPullReviewSyncState("octo", "app", 74)?.threads?.single()?.comments?.single()?.body,
            "Older in-flight fetch must not overwrite the cache after invalidation"
        )
    }

    @Test
    fun inFlightSyncFetchCannotRepopulateCacheAfterClearMemoryCaches() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            assertEquals("/graphql", request.url.encodedPath)
            val raw = (request.body as? TextContent)?.text.orEmpty()
            val req = json.parseToJsonElement(raw).jsonObject
            val query = req["query"]?.jsonPrimitive?.content.orEmpty()
            check(query.contains("reviewThreads")) { "Unexpected query: $query" }
            if (!firstStarted.isCompleted) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            } else {
                error("Only one gated fetch expected")
            }
            respond(
                content = reviewSyncTestResponse("stale-after-clear"),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val repo = createRepository(engine)

        val olderFetch = async { repo.getPullReviewSyncState("octo", "app", 74, forceRefresh = true) }
        firstStarted.await()
        repo.clearMemoryCaches()
        releaseFirst.complete(Unit)
        val result = olderFetch.await().getOrThrow()
        assertEquals("stale-after-clear", result.threads.single().comments.single().body)
        assertNull(
            repo.peekPullReviewSyncState("octo", "app", 74),
            "Stale in-flight fetch must not repopulate sync cache after clearMemoryCaches"
        )
    }
}

private fun reviewSyncTestResponse(commentBody: String): String = """
    {
      "data": {
        "repository": {
          "pullRequest": {
            "files": {
              "pageInfo": { "hasNextPage": false, "endCursor": null },
              "nodes": [{ "path": "src/A.kt", "viewerViewedState": "UNVIEWED" }]
            },
            "reviews": { "nodes": [] },
            "reviewThreads": {
              "nodes": [{
                "id": "PRRT_1",
                "path": "src/A.kt",
                "line": 12,
                "originalLine": 12,
                "startLine": null,
                "diffSide": "RIGHT",
                "subjectType": "LINE",
                "isResolved": false,
                "isOutdated": false,
                "viewerCanReply": true,
                "viewerCanResolve": true,
                "viewerCanUnresolve": true,
                "comments": {
                  "nodes": [{
                    "id": "PRC_1",
                    "path": "src/A.kt",
                    "line": 12,
                    "originalLine": 12,
                    "startLine": null,
                    "subjectType": "LINE",
                    "body": "$commentBody",
                    "createdAt": "2026-12-19T00:00:00Z",
                    "state": "SUBMITTED",
                    "viewerCanUpdate": false,
                    "viewerCanDelete": false,
                    "author": { "login": "alice", "avatarUrl": "", "url": "" },
                    "pullRequestReview": { "id": "PRR_done", "state": "COMMENTED" }
                  }]
                }
              }]
            }
          }
        }
      }
    }
""".trimIndent()
