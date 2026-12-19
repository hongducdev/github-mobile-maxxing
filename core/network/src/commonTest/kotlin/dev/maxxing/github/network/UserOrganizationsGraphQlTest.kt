package dev.maxxing.github.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserOrganizationsGraphQlTest {

    private fun createClient(engine: MockEngine): HttpClient = HttpClient(engine) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
    }

    private fun graphQlOrgNode(login: String, description: String? = null): String {
        val descriptionJson = description?.let { "\"$it\"" } ?: "null"
        return """
            {
              "login": "$login",
              "avatarUrl": "https://avatars/$login.png",
              "description": $descriptionJson
            }
        """.trimIndent()
    }

    private fun orgPageJson(nodes: List<String>, hasNextPage: Boolean, endCursor: String?): String {
        val cursorJson = endCursor?.let { "\"$it\"" } ?: "null"
        return """
            {
              "data": {
                "user": {
                  "organizations": {
                    "pageInfo": { "hasNextPage": $hasNextPage, "endCursor": $cursorJson },
                    "nodes": [ ${nodes.joinToString(", ")} ]
                  }
                }
              }
            }
        """.trimIndent()
    }

    @Test
    fun graphQlFetchUserOrganizationsReturnsAllMembershipsIncludingNonPublicOrgs() = runTest {
        val requestBodies = mutableListOf<JsonObject>()
        val engine = MockEngine { request ->
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            requestBodies += body
            respond(
                content = orgPageJson(
                    nodes = listOf(
                        graphQlOrgNode("ElainaTeam", "Team org"),
                        graphQlOrgNode("yourauth"),
                        graphQlOrgNode("SCCTLM-Labs"),
                        graphQlOrgNode("Hong-Duc-Dev-Labs", "Labs")
                    ),
                    hasNextPage = false,
                    endCursor = null
                ),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val orgs = GitHubGraphQlService(createClient(engine)).fetchUserOrganizations("hongducdev")

        assertEquals(
            listOf("ElainaTeam", "yourauth", "SCCTLM-Labs", "Hong-Duc-Dev-Labs"),
            orgs.map { it.login }
        )
        assertEquals("https://avatars/ElainaTeam.png", orgs[0].avatarUrl)
        assertEquals("Team org", orgs[0].description)
        assertNull(orgs[1].description)
        assertEquals("Labs", orgs[3].description)

        val body = requestBodies.single()
        val query = body["query"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(query.contains("user(login:"))
        assertTrue(query.contains("organizations(first: 100"))
        assertEquals(
            "hongducdev",
            body["variables"]?.jsonObject?.get("login")?.jsonPrimitive?.content
        )
        assertNull(body["variables"]?.jsonObject?.get("after"))
    }

    @Test
    fun graphQlFetchUserOrganizationsPaginatesDeduplicatesAndPassesCursor() = runTest {
        val requestedLogins = mutableListOf<String?>()
        val requestedCursors = mutableListOf<String?>()
        val engine = MockEngine { request ->
            val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            val variables = body["variables"]?.jsonObject
            requestedLogins += variables?.get("login")?.jsonPrimitive?.content
            val after = variables?.get("after")?.jsonPrimitive?.content
            requestedCursors += after
            val content = when (after) {
                null -> orgPageJson(
                    nodes = listOf(graphQlOrgNode("alpha"), graphQlOrgNode("beta")),
                    hasNextPage = true,
                    endCursor = "cursor_1"
                )
                "cursor_1" -> orgPageJson(
                    nodes = listOf(graphQlOrgNode("beta"), graphQlOrgNode("gamma")),
                    hasNextPage = true,
                    endCursor = "cursor_2"
                )
                else -> orgPageJson(
                    nodes = listOf(graphQlOrgNode("delta")),
                    hasNextPage = false,
                    endCursor = null
                )
            }
            respond(
                content = content,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val orgs = GitHubGraphQlService(createClient(engine)).fetchUserOrganizations("hongducdev")

        assertEquals(listOf(null, "cursor_1", "cursor_2"), requestedCursors)
        assertEquals(listOf<String?>("hongducdev", "hongducdev", "hongducdev"), requestedLogins)
        assertEquals(listOf("alpha", "beta", "gamma", "delta"), orgs.map { it.login })
    }

    @Test
    fun graphQlFetchUserOrganizationsStopsOnRepeatedCursor() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond(
                content = orgPageJson(
                    nodes = listOf(graphQlOrgNode("org-$calls")),
                    hasNextPage = true,
                    endCursor = "stuck_cursor"
                ),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val orgs = GitHubGraphQlService(createClient(engine)).fetchUserOrganizations("hongducdev")

        assertEquals(2, calls)
        assertEquals(listOf("org-1", "org-2"), orgs.map { it.login })
    }

    @Test
    fun graphQlFetchUserOrganizationsStopsOnMissingCursorAndReturnsEmptyList() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond(
                content = orgPageJson(
                    nodes = emptyList(),
                    hasNextPage = true,
                    endCursor = null
                ),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val orgs = GitHubGraphQlService(createClient(engine)).fetchUserOrganizations("hongducdev")

        assertEquals(1, calls)
        assertTrue(orgs.isEmpty())
    }

    @Test
    fun graphQlFetchUserOrganizationsThrows404WhenUserMissing() = runTest {
        val engine = MockEngine {
            respond(
                content = """
                    {
                      "data": { "user": null },
                      "errors": [{ "message": "Could not resolve to a User with the login of 'ghost'." }]
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }

        val error = assertFailsWith<GitHubApiException> {
            GitHubGraphQlService(createClient(engine)).fetchUserOrganizations("ghost")
        }
        assertEquals(404, error.statusCode)
        assertTrue(error.isSyntheticStatus)
    }
}
