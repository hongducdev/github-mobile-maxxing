package dev.maxxing.github.network

import dev.maxxing.github.model.CheckRollupSummary
import dev.maxxing.github.model.ContributionCalendar
import dev.maxxing.github.model.ContributionDay
import dev.maxxing.github.model.ContributionWeek
import dev.maxxing.github.model.DiscussionCategory
import dev.maxxing.github.model.DiscussionComment
import dev.maxxing.github.model.DiscussionDetail
import dev.maxxing.github.model.DiscussionListData
import dev.maxxing.github.model.DiscussionReply
import dev.maxxing.github.model.DiscussionSummary
import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.IssueFilterPreset
import dev.maxxing.github.model.IssueOrPullDetail
import dev.maxxing.github.model.IssueOrPullKind
import dev.maxxing.github.model.IssueOrPullState
import dev.maxxing.github.model.IssueOrPullSummary
import dev.maxxing.github.model.IssueStateFilter
import dev.maxxing.github.model.LabelTag
import dev.maxxing.github.model.MergeMethod
import dev.maxxing.github.model.MilestoneSummary
import dev.maxxing.github.model.OrganizationSummary
import dev.maxxing.github.model.PendingPullReview
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.PullReviewThreadResolution
import dev.maxxing.github.model.ReactionSummary
import dev.maxxing.github.model.RepoDetail
import dev.maxxing.github.model.RepoPage
import dev.maxxing.github.model.RepoParentSummary
import dev.maxxing.github.model.RepoSummary
import dev.maxxing.github.model.ReviewEvent
import dev.maxxing.github.model.SocialAccount
import dev.maxxing.github.model.StarListSummary
import dev.maxxing.github.model.TimelineEvent
import dev.maxxing.github.model.UserProfile
import dev.maxxing.github.model.UserSummary
import dev.maxxing.github.model.ViewerProfile
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
private data class GraphQlRequest(
    val query: String,
    val variables: JsonObject = buildJsonObject {}
)

@Serializable
private data class GraphQlResponse(
    val data: JsonObject? = null,
    val errors: List<GraphQlError>? = null
)

@Serializable
private data class GraphQlError(
    val message: String
)

class GitHubGraphQlService(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://api.github.com"
) {
    private suspend fun execute(
        query: String,
        variables: Map<String, String> = emptyMap()
    ): JsonObject = executeJson(
        query = query,
        variables = buildJsonObject {
            variables.forEach { (key, value) -> put(key, value) }
        }
    )

    private suspend fun executeMutation(
        query: String,
        variables: Map<String, String> = emptyMap()
    ): JsonObject = executeMutationJson(
        query = query,
        variables = buildJsonObject {
            variables.forEach { (key, value) -> put(key, value) }
        }
    )

    private suspend fun executeJson(
        query: String,
        variables: JsonObject = buildJsonObject {}
    ): JsonObject = executeJsonInternal(query, variables, failOnAnyError = false)

    private suspend fun executeMutationJson(
        query: String,
        variables: JsonObject = buildJsonObject {}
    ): JsonObject = executeJsonInternal(query, variables, failOnAnyError = true)

    private suspend fun executeJsonInternal(
        query: String,
        variables: JsonObject,
        failOnAnyError: Boolean
    ): JsonObject {
        val response = httpClient.post("$baseUrl/graphql") {
            contentType(ContentType.Application.Json)
            setBody(GraphQlRequest(query = query, variables = variables))
        }
        if (!response.status.isSuccess()) {
            throw GitHubApiException(response.status.value, "GraphQL HTTP ${response.status.value}")
        }
        val body = response.body<GraphQlResponse>()
        if (!body.errors.isNullOrEmpty() && (failOnAnyError || body.data == null)) {
            throw GitHubApiException(422, body.errors.joinToString("; ") { it.message }, isSyntheticStatus = true)
        }
        return body.data ?: throw GitHubApiException(500, "Empty GraphQL response", isSyntheticStatus = true)
    }

    suspend fun fetchViewerProfile(): ViewerProfile {
        val data = execute(
            """
            query {
              viewer {
                login
                name
                avatarUrl
                bio
                company
                location
                url
                followers { totalCount }
                following { totalCount }
                repositories(ownerAffiliations: OWNER) { totalCount }
              }
            }
            """.trimIndent()
        )
        val v = data.obj("viewer") ?: throw GitHubApiException(500, "Missing viewer in GraphQL response", isSyntheticStatus = true)
        return ViewerProfile(
            login = v.str("login") ?: "",
            name = v.str("name"),
            avatarUrl = v.str("avatarUrl") ?: "",
            bio = v.str("bio"),
            company = v.str("company"),
            location = v.str("location"),
            followersCount = v.obj("followers")?.int("totalCount") ?: 0,
            followingCount = v.obj("following")?.int("totalCount") ?: 0,
            publicReposCount = v.obj("repositories")?.int("totalCount") ?: 0,
            htmlUrl = v.str("url") ?: ""
        )
    }

    suspend fun fetchUserProfile(login: String): UserProfile {
        val cleanLogin = login.trim().removePrefix("@")
        val data = execute(
            query = """
                query(${'$'}login: String!) {
                  user(login: ${'$'}login) {
                    ...UserProfileFields
                  }
                  organization(login: ${'$'}login) {
                    ...OrganizationProfileFields
                  }
                }

                fragment UserProfileFields on User {
                  login
                  name
                  avatarUrl
                  bio
                  company
                  location
                  websiteUrl
                  twitterUsername
                  email
                  createdAt
                  url
                  viewerIsFollowing
                  isDeveloperProgramMember
                  isCampusExpert
                  isGitHubStar
                  followers { totalCount }
                  following { totalCount }
                  repositories(ownerAffiliations: OWNER, privacy: PUBLIC) { totalCount }
                  gists(privacy: PUBLIC) { totalCount }
                  socialAccounts(first: 20) {
                    nodes {
                      provider
                      url
                      displayName
                    }
                  }
                }

                fragment OrganizationProfileFields on Organization {
                  login
                  name
                  avatarUrl
                  description
                  email
                  location
                  websiteUrl
                  createdAt
                  url
                  repositories(privacy: PUBLIC) { totalCount }
                }
            """.trimIndent(),
            variables = mapOf("login" to cleanLogin)
        )
        data.obj("user")?.takeIf { it.str("login") != null }?.let { u ->
            val socialAccounts = u.obj("socialAccounts")
                ?.arr("nodes")
                ?.mapNotNull { element ->
                    val node = element as? JsonObject ?: return@mapNotNull null
                    val provider = node.str("provider")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val url = node.str("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    SocialAccount(
                        provider = provider,
                        url = url,
                        displayName = node.str("displayName")?.takeIf { it.isNotBlank() }
                    )
                }
                .orEmpty()
            return UserProfile(
                login = u.str("login") ?: cleanLogin,
                name = u.str("name")?.takeIf { it.isNotBlank() },
                avatarUrl = u.str("avatarUrl") ?: "",
                bio = u.str("bio")?.takeIf { it.isNotBlank() },
                company = u.str("company")?.takeIf { it.isNotBlank() },
                location = u.str("location")?.takeIf { it.isNotBlank() },
                blogUrl = u.str("websiteUrl")?.takeIf { it.isNotBlank() },
                twitterUsername = u.str("twitterUsername")?.takeIf { it.isNotBlank() },
                email = u.str("email")?.takeIf { it.isNotBlank() },
                followersCount = u.obj("followers")?.int("totalCount") ?: 0,
                followingCount = u.obj("following")?.int("totalCount") ?: 0,
                publicReposCount = u.obj("repositories")?.int("totalCount") ?: 0,
                publicGistsCount = u.obj("gists")?.int("totalCount") ?: 0,
                isOrganization = false,
                viewerIsFollowing = u.bool("viewerIsFollowing") ?: false,
                createdAt = u.str("createdAt") ?: "",
                htmlUrl = u.str("url") ?: "",
                socialAccounts = socialAccounts,
                isDeveloperProgramMember = u.bool("isDeveloperProgramMember") ?: false,
                isCampusExpert = u.bool("isCampusExpert") ?: false,
                isGitHubStar = u.bool("isGitHubStar") ?: false
            )
        }
        data.obj("organization")?.takeIf { it.str("login") != null }?.let { o ->
            return UserProfile(
                login = o.str("login") ?: cleanLogin,
                name = o.str("name")?.takeIf { it.isNotBlank() },
                avatarUrl = o.str("avatarUrl") ?: "",
                bio = o.str("description")?.takeIf { it.isNotBlank() },
                company = null,
                location = o.str("location")?.takeIf { it.isNotBlank() },
                blogUrl = o.str("websiteUrl")?.takeIf { it.isNotBlank() },
                twitterUsername = null,
                email = o.str("email")?.takeIf { it.isNotBlank() },
                followersCount = 0,
                followingCount = 0,
                publicReposCount = o.obj("repositories")?.int("totalCount") ?: 0,
                publicGistsCount = 0,
                isOrganization = true,
                viewerIsFollowing = false,
                createdAt = o.str("createdAt") ?: "",
                htmlUrl = o.str("url") ?: ""
            )
        }
        throw GitHubApiException(404, "Failed to load user @$cleanLogin (not found)", isSyntheticStatus = true)
    }

    suspend fun fetchIssuesAndPulls(
        preset: IssueFilterPreset,
        viewerLogin: String,
        stateFilter: IssueStateFilter = IssueStateFilter.OPEN
    ): List<IssueOrPullSummary> {
        val qualifier = when (preset) {
            IssueFilterPreset.CREATED -> "author:$viewerLogin"
            IssueFilterPreset.ASSIGNED -> "assignee:$viewerLogin"
            IssueFilterPreset.REVIEW_REQUESTED -> "is:pr review-requested:$viewerLogin"
            IssueFilterPreset.MENTIONED -> "mentions:$viewerLogin"
        }
        val stateQualifier = when (stateFilter) {
            IssueStateFilter.OPEN -> "is:open "
            IssueStateFilter.CLOSED -> "is:closed "
            IssueStateFilter.ALL -> ""
        }
        val searchQuery = "$stateQualifier$qualifier sort:updated-desc"

        val data = execute(
            query = """
                query(${'$'}q: String!) {
                  search(query: ${'$'}q, type: ISSUE, first: 35) {
                    nodes {
                      __typename
                      ... on Issue {
                        id
                        number
                        title
                        state
                        createdAt
                        updatedAt
                        author { login avatarUrl url }
                        repository { nameWithOwner name owner { login } }
                        comments { totalCount }
                        labels(first: 6) { nodes { name color description } }
                      }
                      ... on PullRequest {
                        id
                        number
                        title
                        state
                        isDraft
                        createdAt
                        updatedAt
                        reviewDecision
                        author { login avatarUrl url }
                        repository { nameWithOwner name owner { login } }
                        comments { totalCount }
                        labels(first: 6) { nodes { name color description } }
                        commits(last: 1) {
                          nodes {
                            commit {
                              statusCheckRollup { state }
                            }
                          }
                        }
                      }
                    }
                  }
                }
            """.trimIndent(),
            variables = mapOf("q" to searchQuery)
        )

        val nodes = data.obj("search")?.arr("nodes") ?: return emptyList()
        return nodes.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val typeName = obj.str("__typename") ?: return@mapNotNull null
            if (typeName != "Issue" && typeName != "PullRequest") return@mapNotNull null
            val repoObj = obj.obj("repository") ?: return@mapNotNull null
            val authorObj = obj.obj("author")
            val stateStr = obj.str("state") ?: "OPEN"
            val statusState = (obj.obj("commits")
                ?.arr("nodes")
                ?.firstOrNull() as? JsonObject)
                ?.obj("commit")
                ?.obj("statusCheckRollup")
                ?.str("state")

            IssueOrPullSummary(
                id = obj.str("id") ?: "",
                number = obj.int("number") ?: 0,
                title = obj.str("title") ?: "",
                kind = if (typeName == "PullRequest") IssueOrPullKind.PULL_REQUEST else IssueOrPullKind.ISSUE,
                state = parseState(stateStr),
                isDraft = obj.bool("isDraft") ?: false,
                repoFullName = repoObj.str("nameWithOwner") ?: "",
                repoOwner = repoObj.obj("owner")?.str("login") ?: "",
                repoName = repoObj.str("name") ?: "",
                author = parseUser(authorObj),
                createdAt = obj.str("createdAt") ?: "",
                updatedAt = obj.str("updatedAt") ?: "",
                commentCount = obj.obj("comments")?.int("totalCount") ?: 0,
                labels = parseLabels(obj.obj("labels")?.arr("nodes")),
                checkRollup = statusState?.let { CheckRollupSummary(state = it) },
                reviewDecision = obj.str("reviewDecision")
            )
        }
    }

    suspend fun fetchIssueOrPullDetail(
        owner: String,
        repo: String,
        number: Int
    ): IssueOrPullDetail {
        val query = """
            query(${'$'}owner: String!, ${'$'}name: String!) {
              repository(owner: ${'$'}owner, name: ${'$'}name) {
                viewerPermission
                mergeCommitAllowed
                squashMergeAllowed
                rebaseMergeAllowed
                issueOrPullRequest(number: $number) {
                  __typename
                  ... on Issue {
                    id
                    number
                    title
                    body
                    state
                    url
                    viewerCanUpdate
                    createdAt
                    updatedAt
                    author { login avatarUrl url }
                    labels(first: 10) { nodes { name color description } }
                    assignees(first: 6) { nodes { login avatarUrl url } }
                    milestone { number title description state dueOn }
                    reactionGroups { content viewerHasReacted reactors { totalCount } }
                    timelineItems(first: 50, itemTypes: [ISSUE_COMMENT, CLOSED_EVENT, REOPENED_EVENT]) {
                      nodes {
                        __typename
                        ... on IssueComment {
                          id
                          createdAt
                          body
                          authorAssociation
                          viewerCanUpdate
                          viewerCanDelete
                          author { login avatarUrl url }
                          reactionGroups { content viewerHasReacted reactors { totalCount } }
                        }
                        ... on ClosedEvent {
                          id
                          createdAt
                          actor { login avatarUrl url }
                        }
                        ... on ReopenedEvent {
                          id
                          createdAt
                          actor { login avatarUrl url }
                        }
                      }
                    }
                  }
                  ... on PullRequest {
                    id
                    number
                    title
                    body
                    state
                    isDraft
                    url
                    viewerCanUpdate
                    createdAt
                    updatedAt
                    headRefName
                    headRefOid
                    headRepository {
                      name
                      owner { login }
                    }
                    baseRefName
                    additions
                    deletions
                    changedFiles
                    mergeable
                    mergeStateStatus
                    reviewDecision
                    author { login avatarUrl url }
                    labels(first: 10) { nodes { name color description } }
                    assignees(first: 6) { nodes { login avatarUrl url } }
                    reviewRequests(first: 10) {
                      nodes {
                        requestedReviewer {
                          ... on User { login avatarUrl url }
                        }
                      }
                    }
                    milestone { number title description state dueOn }
                    reactionGroups { content viewerHasReacted reactors { totalCount } }
                    commits(last: 1) {
                      nodes {
                        commit {
                          statusCheckRollup { state }
                        }
                      }
                    }
                    timelineItems(first: 60, itemTypes: [ISSUE_COMMENT, PULL_REQUEST_REVIEW, PULL_REQUEST_COMMIT, MERGED_EVENT, CLOSED_EVENT, REOPENED_EVENT]) {
                      nodes {
                        __typename
                        ... on IssueComment {
                          id
                          createdAt
                          body
                          authorAssociation
                          viewerCanUpdate
                          viewerCanDelete
                          author { login avatarUrl url }
                          reactionGroups { content viewerHasReacted reactors { totalCount } }
                        }
                        ... on PullRequestReview {
                          id
                          createdAt
                          state
                          body
                          author { login avatarUrl url }
                        }
                        ... on PullRequestCommit {
                          id
                          commit {
                            abbreviatedOid
                            messageHeadline
                            committedDate
                            author { name }
                          }
                        }
                        ... on MergedEvent {
                          id
                          createdAt
                          actor { login avatarUrl url }
                          mergeRefName
                        }
                        ... on ClosedEvent {
                          id
                          createdAt
                          actor { login avatarUrl url }
                        }
                        ... on ReopenedEvent {
                          id
                          createdAt
                          actor { login avatarUrl url }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val data = execute(query, variables = mapOf("owner" to owner, "name" to repo))
        val repoNode = data.obj("repository")
        val viewerPermission = repoNode?.str("viewerPermission")?.uppercase()
        val item = repoNode?.obj("issueOrPullRequest")
            ?: throw GitHubApiException(404, "Issue or PR #$number not found in $owner/$repo", isSyntheticStatus = true)

        val viewerCanUpdate = item.bool("viewerCanUpdate") ?: false
        val canTriage = viewerPermission in TRIAGE_OR_HIGHER_PERMS
        val canWrite = viewerPermission in WRITE_OR_HIGHER_PERMS
        val mergeCommitAllowed = repoNode.bool("mergeCommitAllowed") ?: true
        val squashMergeAllowed = repoNode.bool("squashMergeAllowed") ?: true
        val rebaseMergeAllowed = repoNode.bool("rebaseMergeAllowed") ?: true
        val allowedMergeMethods = buildList {
            if (squashMergeAllowed) add(MergeMethod.SQUASH)
            if (mergeCommitAllowed) add(MergeMethod.MERGE)
            if (rebaseMergeAllowed) add(MergeMethod.REBASE)
        }.ifEmpty { MergeMethod.entries }

        val typeName = item.str("__typename") ?: "Issue"
        val isPr = typeName == "PullRequest"
        val authorObj = item.obj("author")
        val statusState = (item.obj("commits")
            ?.arr("nodes")
            ?.firstOrNull() as? JsonObject)
            ?.obj("commit")
            ?.obj("statusCheckRollup")
            ?.str("state")

        val timelineNodes = item.obj("timelineItems")?.arr("nodes") ?: JsonArray(emptyList())
        val timeline = timelineNodes.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            when (obj.str("__typename")) {
                "IssueComment" -> TimelineEvent.CommentEvent(
                    id = obj.str("id") ?: "",
                    createdAt = obj.str("createdAt") ?: "",
                    author = parseUser(obj.obj("author")),
                    body = obj.str("body") ?: "",
                    authorAssociation = obj.str("authorAssociation"),
                    reactions = parseReactionGroups(obj.arr("reactionGroups")),
                    viewerCanUpdate = obj.bool("viewerCanUpdate") ?: false,
                    viewerCanDelete = obj.bool("viewerCanDelete") ?: false
                )
                "PullRequestReview" -> TimelineEvent.ReviewEventItem(
                    id = obj.str("id") ?: "",
                    createdAt = obj.str("createdAt") ?: "",
                    author = parseUser(obj.obj("author")),
                    state = obj.str("state") ?: "COMMENTED",
                    body = obj.str("body") ?: ""
                )
                "PullRequestCommit" -> {
                    val commit = obj.obj("commit")
                    TimelineEvent.CommitEvent(
                        id = obj.str("id") ?: "",
                        createdAt = commit?.str("committedDate") ?: "",
                        oidShort = commit?.str("abbreviatedOid") ?: "",
                        messageHeadline = commit?.str("messageHeadline") ?: "",
                        authorName = commit?.obj("author")?.str("name") ?: ""
                    )
                }
                "MergedEvent" -> TimelineEvent.StateChangeEvent(
                    id = obj.str("id") ?: "",
                    createdAt = obj.str("createdAt") ?: "",
                    actor = parseUser(obj.obj("actor")),
                    actionLabel = "merged into ${obj.str("mergeRefName") ?: "base"}"
                )
                "ClosedEvent" -> TimelineEvent.StateChangeEvent(
                    id = obj.str("id") ?: "",
                    createdAt = obj.str("createdAt") ?: "",
                    actor = parseUser(obj.obj("actor")),
                    actionLabel = "closed this"
                )
                "ReopenedEvent" -> TimelineEvent.StateChangeEvent(
                    id = obj.str("id") ?: "",
                    createdAt = obj.str("createdAt") ?: "",
                    actor = parseUser(obj.obj("actor")),
                    actionLabel = "reopened this"
                )
                else -> null
            }
        }

        val assignees = item.obj("assignees")?.arr("nodes")
            ?.mapNotNull { (it as? JsonObject)?.let(::parseUser) } ?: emptyList()

        val milestone = item.obj("milestone")?.let { ms ->
            val num = ms.int("number")
            val mTitle = ms.str("title")
            if (num != null && mTitle != null) {
                MilestoneSummary(
                    number = num,
                    title = mTitle,
                    description = ms.str("description"),
                    state = ms.str("state") ?: "OPEN",
                    dueOn = ms.str("dueOn")
                )
            } else null
        }

        val requestedReviewers = item.obj("reviewRequests")?.arr("nodes").orEmpty().mapNotNull { el ->
            val reviewer = (el as? JsonObject)?.obj("requestedReviewer") ?: return@mapNotNull null
            if (reviewer.str("login").isNullOrBlank()) null else parseUser(reviewer)
        }

        return IssueOrPullDetail(
            id = item.str("id") ?: "",
            number = item.int("number") ?: number,
            title = item.str("title") ?: "",
            body = item.str("body") ?: "",
            kind = if (isPr) IssueOrPullKind.PULL_REQUEST else IssueOrPullKind.ISSUE,
            state = parseState(item.str("state") ?: "OPEN"),
            isDraft = item.bool("isDraft") ?: false,
            repoFullName = "$owner/$repo",
            repoOwner = owner,
            repoName = repo,
            author = parseUser(authorObj),
            createdAt = item.str("createdAt") ?: "",
            updatedAt = item.str("updatedAt") ?: "",
            labels = parseLabels(item.obj("labels")?.arr("nodes")),
            assignees = assignees,
            milestone = milestone,
            headRefName = item.str("headRefName"),
            baseRefName = item.str("baseRefName"),
            headRepoOwner = item.obj("headRepository")?.obj("owner")?.str("login"),
            headRepoName = item.obj("headRepository")?.str("name"),
            additions = item.int("additions") ?: 0,
            deletions = item.int("deletions") ?: 0,
            changedFilesCount = item.int("changedFiles") ?: 0,
            mergeable = item.str("mergeable"),
            mergeStateStatus = item.str("mergeStateStatus"),
            reviewDecision = item.str("reviewDecision"),
            checkRollup = statusState?.let { CheckRollupSummary(state = it) },
            htmlUrl = item.str("url") ?: "",
            timeline = timeline,
            viewerPermission = viewerPermission,
            viewerCanUpdate = viewerCanUpdate,
            viewerCanCloseOrReopen = viewerCanUpdate || canTriage,
            viewerCanMerge = canWrite,
            viewerCanEditMetadata = canTriage,
            headRefOid = item.str("headRefOid"),
            reactions = parseReactionGroups(item.arr("reactionGroups")),
            requestedReviewers = requestedReviewers,
            allowedMergeMethods = allowedMergeMethods
        )
    }

    suspend fun toggleReaction(
        subjectId: String,
        content: String,
        currentlyReacted: Boolean
    ): Boolean {
        val safeContent = content.uppercase()
        require(safeContent in VALID_REACTION_CONTENTS) { "Unsupported reaction: $content" }
        val op = if (currentlyReacted) "removeReaction" else "addReaction"
        val mutation = """
            mutation(${"$"}subjectId: ID!) {
              $op(input: { subjectId: ${"$"}subjectId, content: $safeContent }) {
                reaction { content }
              }
            }
        """.trimIndent()
        val data = executeMutation(mutation, mapOf("subjectId" to subjectId))
        data.obj(op)?.obj("reaction")
            ?: throw GitHubApiException(422, "Failed to update reaction", isSyntheticStatus = true)
        return !currentlyReacted
    }

    suspend fun updateIssueComment(commentId: String, body: String) {
        val mutation = """
            mutation(${"$"}id: ID!, ${"$"}body: String!) {
              updateIssueComment(input: { id: ${"$"}id, body: ${"$"}body }) {
                issueComment { id }
              }
            }
        """.trimIndent()
        val data = executeMutation(mutation, mapOf("id" to commentId, "body" to body))
        data.obj("updateIssueComment")?.obj("issueComment")
            ?: throw GitHubApiException(422, "Failed to update comment", isSyntheticStatus = true)
    }

    suspend fun deleteIssueComment(commentId: String) {
        val mutation = """
            mutation(${"$"}id: ID!) {
              deleteIssueComment(input: { id: ${"$"}id }) {
                clientMutationId
              }
            }
        """.trimIndent()
        val data = executeMutation(mutation, mapOf("id" to commentId))
        data.obj("deleteIssueComment")
            ?: throw GitHubApiException(422, "Failed to delete comment", isSyntheticStatus = true)
    }

    suspend fun setPullRequestDraftState(pullRequestId: String, draft: Boolean) {
        val op = if (draft) "convertPullRequestToDraft" else "markPullRequestReadyForReview"
        val mutation = """
            mutation(${"$"}pullRequestId: ID!) {
              $op(input: { pullRequestId: ${"$"}pullRequestId }) {
                pullRequest { id isDraft }
              }
            }
        """.trimIndent()
        val data = executeMutation(mutation, mapOf("pullRequestId" to pullRequestId))
        data.obj(op)?.obj("pullRequest")
            ?: throw GitHubApiException(422, "Failed to update draft state", isSyntheticStatus = true)
    }

    suspend fun fetchPullReviewSyncState(
        owner: String,
        repo: String,
        number: Int
    ): PullReviewSyncState {
        val firstQuery = """
            query(${"$"}owner: String!, ${"$"}name: String!, ${"$"}number: Int!) {
              repository(owner: ${"$"}owner, name: ${"$"}name) {
                pullRequest(number: ${"$"}number) {
                  files(first: 100) {
                    pageInfo { hasNextPage endCursor }
                    nodes {
                      path
                      viewerViewedState
                    }
                  }
                  reviews(first: 10, states: [PENDING]) {
                    nodes {
                      id
                      body
                      viewerCanUpdate
                      viewerCanDelete
                      comments(first: 100) {
                        nodes {
                          id
                          path
                          line
                          originalLine
                          startLine
                          subjectType
                          body
                          createdAt
                          viewerCanUpdate
                          viewerCanDelete
                          author { login avatarUrl url }
                        }
                      }
                    }
                  }
                  reviewThreads(first: 100) {
                    nodes {
                      id
                      path
                      line
                      originalLine
                      startLine
                      diffSide
                      subjectType
                      isResolved
                      isOutdated
                      viewerCanReply
                      viewerCanResolve
                      viewerCanUnresolve
                      comments(last: 20) {
                        nodes {
                          id
                          body
                          createdAt
                          state
                          viewerCanUpdate
                          viewerCanDelete
                          author { login avatarUrl url }
                          pullRequestReview { id state }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val firstData = executeJson(
            query = firstQuery,
            variables = buildJsonObject {
                put("owner", owner)
                put("name", repo)
                put("number", number)
            }
        )
        val prNode = firstData.obj("repository")?.obj("pullRequest")
            ?: throw GitHubApiException(404, "Pull Request #$number not found in $owner/$repo", isSyntheticStatus = true)

        val viewedStates = linkedMapOf<String, FileViewedState>()
        fun collectViewedFiles(filesObj: JsonObject?): String? {
            filesObj?.arr("nodes").orEmpty().forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val path = obj.str("path") ?: return@forEach
                val state = when (obj.str("viewerViewedState")?.uppercase()) {
                    "VIEWED" -> FileViewedState.VIEWED
                    "DISMISSED" -> FileViewedState.DISMISSED
                    else -> FileViewedState.UNVIEWED
                }
                viewedStates[path] = state
            }
            val pageInfo = filesObj?.obj("pageInfo")
            val hasNext = pageInfo?.bool("hasNextPage") == true
            val endCursor = pageInfo?.str("endCursor")
            return if (hasNext && !endCursor.isNullOrBlank()) endCursor else null
        }

        var nextCursor = collectViewedFiles(prNode.obj("files"))
        var pagesFetched = 1
        val nextFilesQuery = """
            query(${"$"}owner: String!, ${"$"}name: String!, ${"$"}number: Int!, ${"$"}after: String!) {
              repository(owner: ${"$"}owner, name: ${"$"}name) {
                pullRequest(number: ${"$"}number) {
                  files(first: 100, after: ${"$"}after) {
                    pageInfo { hasNextPage endCursor }
                    nodes {
                      path
                      viewerViewedState
                    }
                  }
                }
              }
            }
        """.trimIndent()
        while (nextCursor != null && pagesFetched < MAX_REVIEW_FILES_PAGES) {
            val pageData = executeJson(
                query = nextFilesQuery,
                variables = buildJsonObject {
                    put("owner", owner)
                    put("name", repo)
                    put("number", number)
                    put("after", nextCursor)
                }
            )
            val pageFiles = pageData.obj("repository")?.obj("pullRequest")?.obj("files")
            nextCursor = collectViewedFiles(pageFiles)
            pagesFetched++
        }

        val sideByCommentId = mutableMapOf<String, String>()
        val threads = prNode.obj("reviewThreads")?.arr("nodes").orEmpty().mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val threadId = obj.str("id") ?: return@mapNotNull null
            val path = obj.str("path") ?: return@mapNotNull null
            val line = obj.int("line")
            val originalLine = obj.int("originalLine")
            val startLine = obj.int("startLine")
            val diffSide = obj.str("diffSide")
            val subjectType = obj.str("subjectType") ?: "LINE"
            val comments = obj.obj("comments")?.arr("nodes").orEmpty().mapNotNull { cEl ->
                val cObj = cEl as? JsonObject ?: return@mapNotNull null
                val cId = cObj.str("id") ?: return@mapNotNull null
                if (!diffSide.isNullOrBlank()) {
                    sideByCommentId[cId] = diffSide
                }
                val reviewState = cObj.obj("pullRequestReview")?.str("state")?.uppercase()
                val commentState = cObj.str("state")?.uppercase()
                PullReviewComment(
                    id = cId,
                    path = path,
                    line = line,
                    originalLine = originalLine,
                    startLine = startLine,
                    diffSide = diffSide,
                    subjectType = subjectType,
                    body = cObj.str("body") ?: "",
                    author = parseUser(cObj.obj("author")),
                    createdAt = cObj.str("createdAt") ?: "",
                    isPending = commentState == "PENDING" || reviewState == "PENDING",
                    viewerCanUpdate = cObj.bool("viewerCanUpdate") ?: false,
                    viewerCanDelete = cObj.bool("viewerCanDelete") ?: false
                )
            }
            PullReviewThread(
                id = threadId,
                path = path,
                line = line,
                originalLine = originalLine,
                startLine = startLine,
                diffSide = diffSide,
                subjectType = subjectType,
                isResolved = obj.bool("isResolved") ?: false,
                isOutdated = obj.bool("isOutdated") ?: false,
                viewerCanReply = obj.bool("viewerCanReply") ?: false,
                viewerCanResolve = obj.bool("viewerCanResolve") ?: false,
                viewerCanUnresolve = obj.bool("viewerCanUnresolve") ?: false,
                comments = comments
            )
        }

        val pendingReviewNode = prNode.obj("reviews")?.arr("nodes")?.firstOrNull() as? JsonObject
        val pendingReview = pendingReviewNode?.let { revObj ->
            val revId = revObj.str("id") ?: return@let null
            val revComments = revObj.obj("comments")?.arr("nodes").orEmpty().mapNotNull { cEl ->
                val cObj = cEl as? JsonObject ?: return@mapNotNull null
                val cId = cObj.str("id") ?: return@mapNotNull null
                PullReviewComment(
                    id = cId,
                    path = cObj.str("path") ?: "",
                    line = cObj.int("line"),
                    originalLine = cObj.int("originalLine"),
                    startLine = cObj.int("startLine"),
                    diffSide = sideByCommentId[cId],
                    subjectType = cObj.str("subjectType") ?: "LINE",
                    body = cObj.str("body") ?: "",
                    author = parseUser(cObj.obj("author")),
                    createdAt = cObj.str("createdAt") ?: "",
                    isPending = true,
                    viewerCanUpdate = cObj.bool("viewerCanUpdate") ?: false,
                    viewerCanDelete = cObj.bool("viewerCanDelete") ?: false
                )
            }
            PendingPullReview(
                id = revId,
                body = revObj.str("body") ?: "",
                viewerCanUpdate = revObj.bool("viewerCanUpdate") ?: false,
                viewerCanDelete = revObj.bool("viewerCanDelete") ?: false,
                comments = revComments
            )
        }

        return PullReviewSyncState(
            viewedStates = viewedStates,
            pendingReview = pendingReview,
            threads = threads
        )
    }

    suspend fun addPullRequestReviewThreadReply(
        threadId: String,
        body: String
    ): PullReviewComment {
        if (threadId.isBlank()) {
            throw GitHubApiException(422, "Thread id cannot be blank", isSyntheticStatus = true)
        }
        if (body.isBlank()) {
            throw GitHubApiException(422, "Reply body cannot be blank", isSyntheticStatus = true)
        }
        val mutation = """
            mutation(${"$"}threadId: ID!, ${"$"}body: String!) {
              addPullRequestReviewThreadReply(input: { pullRequestReviewThreadId: ${"$"}threadId, body: ${"$"}body }) {
                comment {
                  id
                  path
                  line
                  originalLine
                  startLine
                  subjectType
                  body
                  createdAt
                  state
                  viewerCanUpdate
                  viewerCanDelete
                  author { login avatarUrl url }
                  pullRequestReview { id state }
                }
              }
            }
        """.trimIndent()
        val data = executeMutation(mutation, mapOf("threadId" to threadId, "body" to body))
        val commentObj = data.obj("addPullRequestReviewThreadReply")?.obj("comment")
            ?: throw GitHubApiException(422, "Failed to reply to review thread", isSyntheticStatus = true)
        val commentState = commentObj.str("state")?.uppercase()
        val reviewState = commentObj.obj("pullRequestReview")?.str("state")?.uppercase()
        return PullReviewComment(
            id = commentObj.str("id") ?: "",
            path = commentObj.str("path") ?: "",
            line = commentObj.int("line"),
            originalLine = commentObj.int("originalLine"),
            startLine = commentObj.int("startLine"),
            subjectType = commentObj.str("subjectType") ?: "LINE",
            body = commentObj.str("body") ?: body,
            author = parseUser(commentObj.obj("author")),
            createdAt = commentObj.str("createdAt") ?: "",
            isPending = commentState == "PENDING" || reviewState == "PENDING",
            viewerCanUpdate = commentObj.bool("viewerCanUpdate") ?: false,
            viewerCanDelete = commentObj.bool("viewerCanDelete") ?: false
        )
    }

    suspend fun resolveReviewThread(threadId: String): PullReviewThreadResolution =
        setReviewThreadResolved(threadId, resolved = true)

    suspend fun unresolveReviewThread(threadId: String): PullReviewThreadResolution =
        setReviewThreadResolved(threadId, resolved = false)

    private suspend fun setReviewThreadResolved(
        threadId: String,
        resolved: Boolean
    ): PullReviewThreadResolution {
        if (threadId.isBlank()) {
            throw GitHubApiException(422, "Thread id cannot be blank", isSyntheticStatus = true)
        }
        val op = if (resolved) "resolveReviewThread" else "unresolveReviewThread"
        val mutation = """
            mutation(${"$"}threadId: ID!) {
              $op(input: { threadId: ${"$"}threadId }) {
                thread { id isResolved }
              }
            }
        """.trimIndent()
        val data = executeMutation(mutation, mapOf("threadId" to threadId))
        val threadObj = data.obj(op)?.obj("thread")
            ?: throw GitHubApiException(422, "Failed to update review thread", isSyntheticStatus = true)
        return PullReviewThreadResolution(
            threadId = threadObj.str("id") ?: threadId,
            isResolved = threadObj.bool("isResolved") ?: resolved
        )
    }

    suspend fun updateIssueOrPullContent(
        nodeId: String,
        kind: IssueOrPullKind,
        title: String,
        body: String
    ) {
        if (nodeId.isBlank()) {
            throw GitHubApiException(422, "Node id cannot be blank", isSyntheticStatus = true)
        }
        if (title.isBlank()) {
            throw GitHubApiException(422, "Title cannot be blank", isSyntheticStatus = true)
        }
        if (kind == IssueOrPullKind.PULL_REQUEST) {
            val mutation = """
                mutation(${"$"}pullRequestId: ID!, ${"$"}title: String!, ${"$"}body: String) {
                  updatePullRequest(input: { pullRequestId: ${"$"}pullRequestId, title: ${"$"}title, body: ${"$"}body }) {
                    pullRequest { id title body updatedAt }
                  }
                }
            """.trimIndent()
            val data = executeMutation(
                mutation,
                mapOf("pullRequestId" to nodeId, "title" to title, "body" to body)
            )
            data.obj("updatePullRequest")?.obj("pullRequest")
                ?: throw GitHubApiException(422, "Failed to update pull request", isSyntheticStatus = true)
        } else {
            val mutation = """
                mutation(${"$"}id: ID!, ${"$"}title: String!, ${"$"}body: String) {
                  updateIssue(input: { id: ${"$"}id, title: ${"$"}title, body: ${"$"}body }) {
                    issue { id title body updatedAt }
                  }
                }
            """.trimIndent()
            val data = executeMutation(
                mutation,
                mapOf("id" to nodeId, "title" to title, "body" to body)
            )
            data.obj("updateIssue")?.obj("issue")
                ?: throw GitHubApiException(422, "Failed to update issue", isSyntheticStatus = true)
        }
    }

    suspend fun markFileAsViewed(pullRequestId: String, path: String) {
        val mutation = """
            mutation(${"$"}pullRequestId: ID!, ${"$"}path: String!) {
              markFileAsViewed(input: { pullRequestId: ${"$"}pullRequestId, path: ${"$"}path }) {
                pullRequest { id }
              }
            }
        """.trimIndent()
        executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("pullRequestId", pullRequestId)
                put("path", path)
            }
        )
    }

    suspend fun unmarkFileAsViewed(pullRequestId: String, path: String) {
        val mutation = """
            mutation(${"$"}pullRequestId: ID!, ${"$"}path: String!) {
              unmarkFileAsViewed(input: { pullRequestId: ${"$"}pullRequestId, path: ${"$"}path }) {
                pullRequest { id }
              }
            }
        """.trimIndent()
        executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("pullRequestId", pullRequestId)
                put("path", path)
            }
        )
    }

    suspend fun createPendingPullReview(
        pullRequestId: String,
        commitOid: String?,
        body: String = ""
    ): PendingPullReview {
        val mutation = """
            mutation(${"$"}pullRequestId: ID!, ${"$"}commitOID: GitObjectID, ${"$"}body: String) {
              addPullRequestReview(input: { pullRequestId: ${"$"}pullRequestId, commitOID: ${"$"}commitOID, body: ${"$"}body }) {
                pullRequestReview {
                  id
                  body
                  state
                  viewerCanUpdate
                  viewerCanDelete
                }
              }
            }
        """.trimIndent()
        val data = executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("pullRequestId", pullRequestId)
                if (!commitOid.isNullOrBlank()) put("commitOID", commitOid)
                if (body.isNotBlank()) put("body", body)
            }
        )
        val reviewObj = data.obj("addPullRequestReview")?.obj("pullRequestReview")
            ?: throw GitHubApiException(422, "Failed to create pending review", isSyntheticStatus = true)
        return PendingPullReview(
            id = reviewObj.str("id") ?: throw GitHubApiException(422, "Missing pending review id", isSyntheticStatus = true),
            body = reviewObj.str("body") ?: "",
            viewerCanUpdate = reviewObj.bool("viewerCanUpdate") ?: false,
            viewerCanDelete = reviewObj.bool("viewerCanDelete") ?: false
        )
    }

    suspend fun addPendingReviewThread(
        pullRequestReviewId: String,
        path: String,
        body: String,
        line: Int? = null,
        side: String = "RIGHT",
        startLine: Int? = null,
        startSide: String? = null
    ): PullReviewComment {
        val hasLine = line != null && line > 0
        val hasMultiLine = hasLine && startLine != null && startLine > 0 && startLine < line
        val mutation = if (hasMultiLine) {
            """
                mutation(
                  ${"$"}reviewId: ID!,
                  ${"$"}path: String!,
                  ${"$"}body: String!,
                  ${"$"}line: Int!,
                  ${"$"}side: DiffSide!,
                  ${"$"}startLine: Int!,
                  ${"$"}startSide: DiffSide!,
                  ${"$"}subjectType: PullRequestReviewThreadSubjectType!
                ) {
                  addPullRequestReviewThread(input: {
                    pullRequestReviewId: ${"$"}reviewId,
                    path: ${"$"}path,
                    body: ${"$"}body,
                    line: ${"$"}line,
                    side: ${"$"}side,
                    startLine: ${"$"}startLine,
                    startSide: ${"$"}startSide,
                    subjectType: ${"$"}subjectType
                  }) {
                    thread {
                      id
                      comments(first: 1) {
                        nodes {
                          id
                          path
                          line
                          originalLine
                          startLine
                          subjectType
                          body
                          createdAt
                          viewerCanUpdate
                          viewerCanDelete
                          author { login avatarUrl url }
                        }
                      }
                    }
                  }
                }
            """.trimIndent()
        } else if (hasLine) {
            """
                mutation(
                  ${"$"}reviewId: ID!,
                  ${"$"}path: String!,
                  ${"$"}body: String!,
                  ${"$"}line: Int!,
                  ${"$"}side: DiffSide!,
                  ${"$"}subjectType: PullRequestReviewThreadSubjectType!
                ) {
                  addPullRequestReviewThread(input: {
                    pullRequestReviewId: ${"$"}reviewId,
                    path: ${"$"}path,
                    body: ${"$"}body,
                    line: ${"$"}line,
                    side: ${"$"}side,
                    subjectType: ${"$"}subjectType
                  }) {
                    thread {
                      id
                      comments(first: 1) {
                        nodes {
                          id
                          path
                          line
                          originalLine
                          startLine
                          subjectType
                          body
                          createdAt
                          viewerCanUpdate
                          viewerCanDelete
                          author { login avatarUrl url }
                        }
                      }
                    }
                  }
                }
            """.trimIndent()
        } else {
            """
                mutation(
                  ${"$"}reviewId: ID!,
                  ${"$"}path: String!,
                  ${"$"}body: String!,
                  ${"$"}subjectType: PullRequestReviewThreadSubjectType!
                ) {
                  addPullRequestReviewThread(input: {
                    pullRequestReviewId: ${"$"}reviewId,
                    path: ${"$"}path,
                    body: ${"$"}body,
                    subjectType: ${"$"}subjectType
                  }) {
                    thread {
                      id
                      comments(first: 1) {
                        nodes {
                          id
                          path
                          line
                          originalLine
                          startLine
                          subjectType
                          body
                          createdAt
                          viewerCanUpdate
                          viewerCanDelete
                          author { login avatarUrl url }
                        }
                      }
                    }
                  }
                }
            """.trimIndent()
        }

        val normalizedSide = if (side.equals("LEFT", ignoreCase = true)) "LEFT" else "RIGHT"
        val normalizedStartSide = if ((startSide ?: normalizedSide).equals("LEFT", ignoreCase = true)) "LEFT" else "RIGHT"
        val data = executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("reviewId", pullRequestReviewId)
                put("path", path)
                put("body", body)
                put("subjectType", if (hasLine) "LINE" else "FILE")
                if (hasLine) {
                    put("line", line!!)
                    put("side", normalizedSide)
                }
                if (hasMultiLine) {
                    put("startLine", startLine!!)
                    put("startSide", normalizedStartSide)
                }
            }
        )
        val commentObj = data.obj("addPullRequestReviewThread")
            ?.obj("thread")
            ?.obj("comments")
            ?.arr("nodes")
            ?.firstOrNull() as? JsonObject
            ?: throw GitHubApiException(422, "Failed to add pending review comment", isSyntheticStatus = true)
        return PullReviewComment(
            id = commentObj.str("id") ?: "",
            path = commentObj.str("path") ?: path,
            line = commentObj.int("line") ?: line,
            originalLine = commentObj.int("originalLine"),
            startLine = commentObj.int("startLine") ?: startLine,
            diffSide = if (hasLine) normalizedSide else null,
            subjectType = commentObj.str("subjectType") ?: if (hasLine) "LINE" else "FILE",
            body = commentObj.str("body") ?: body,
            author = parseUser(commentObj.obj("author")),
            createdAt = commentObj.str("createdAt") ?: "",
            isPending = true,
            viewerCanUpdate = commentObj.bool("viewerCanUpdate") ?: false,
            viewerCanDelete = commentObj.bool("viewerCanDelete") ?: false
        )
    }

    suspend fun updatePullRequestReviewComment(commentId: String, body: String) {
        val mutation = """
            mutation(${"$"}commentId: ID!, ${"$"}body: String!) {
              updatePullRequestReviewComment(input: { pullRequestReviewCommentId: ${"$"}commentId, body: ${"$"}body }) {
                pullRequestReviewComment { id body }
              }
            }
        """.trimIndent()
        executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("commentId", commentId)
                put("body", body)
            }
        )
    }

    suspend fun deletePullRequestReviewComment(commentId: String) {
        val mutation = """
            mutation(${"$"}id: ID!) {
              deletePullRequestReviewComment(input: { id: ${"$"}id }) {
                pullRequestReviewComment { id }
              }
            }
        """.trimIndent()
        executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("id", commentId)
            }
        )
    }

    suspend fun submitPullRequestReview(
        pullRequestReviewId: String,
        event: ReviewEvent,
        body: String
    ) {
        val mutation = """
            mutation(${"$"}reviewId: ID!, ${"$"}event: PullRequestReviewEvent!, ${"$"}body: String) {
              submitPullRequestReview(input: { pullRequestReviewId: ${"$"}reviewId, event: ${"$"}event, body: ${"$"}body }) {
                pullRequestReview { id state }
              }
            }
        """.trimIndent()
        executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("reviewId", pullRequestReviewId)
                put("event", event.apiValue)
                if (body.isNotBlank()) put("body", body)
            }
        )
    }

    suspend fun deletePullRequestReview(pullRequestReviewId: String) {
        val mutation = """
            mutation(${"$"}reviewId: ID!) {
              deletePullRequestReview(input: { pullRequestReviewId: ${"$"}reviewId }) {
                pullRequestReview { id }
              }
            }
        """.trimIndent()
        executeMutationJson(
            query = mutation,
            variables = buildJsonObject {
                put("reviewId", pullRequestReviewId)
            }
        )
    }

    private fun parseReactionGroups(array: JsonArray?): List<ReactionSummary> {
        if (array == null) return emptyList()
        return array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val content = obj.str("content") ?: return@mapNotNull null
            val count = obj.obj("reactors")?.int("totalCount") ?: 0
            val viewerReacted = obj.bool("viewerHasReacted") ?: false
            if (count <= 0 && !viewerReacted) return@mapNotNull null
            ReactionSummary(
                content = content,
                count = count,
                viewerHasReacted = viewerReacted
            )
        }
    }

    suspend fun fetchViewerRepositories(): List<RepoSummary> {
        val data = execute(
            """
            query {
              viewer {
                repositories(first: 40, orderBy: { field: UPDATED_AT, direction: DESC }, ownerAffiliations: [OWNER, COLLABORATOR, ORGANIZATION_MEMBER]) {
                  nodes { $REPO_LIST_FIELDS }
                }
              }
            }
            """.trimIndent()
        )
        val nodes = data.obj("viewer")?.obj("repositories")?.arr("nodes")
            ?: return emptyList()
        return nodes.mapNotNull { (it as? JsonObject)?.let(::parseRepoSummary) }
    }

    suspend fun fetchStarredRepositoriesPage(
        after: String? = null,
        pageSize: Int = STARRED_REPOS_PAGE_SIZE
    ): RepoPage {
        val data = if (after.isNullOrBlank()) {
            execute(
                """
                query {
                  viewer {
                    starredRepositories(first: $pageSize, orderBy: { field: STARRED_AT, direction: DESC }) {
                      pageInfo { hasNextPage endCursor }
                      nodes { $REPO_LIST_CORE_FIELDS }
                    }
                  }
                }
                """.trimIndent()
            )
        } else {
            executeJson(
                query = """
                    query(${"$"}after: String!) {
                      viewer {
                        starredRepositories(first: $pageSize, after: ${"$"}after, orderBy: { field: STARRED_AT, direction: DESC }) {
                          pageInfo { hasNextPage endCursor }
                          nodes { $REPO_LIST_CORE_FIELDS }
                        }
                      }
                    }
                """.trimIndent(),
                variables = buildJsonObject {
                    put("after", after)
                }
            )
        }
        val starredObj = data.obj("viewer")?.obj("starredRepositories")
        val items = starredObj?.arr("nodes").orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let { parseRepoSummary(it, defaultViewerHasStarred = true) }
        }
        val pageInfo = starredObj?.obj("pageInfo")
        val hasNext = pageInfo?.bool("hasNextPage") == true
        val endCursor = pageInfo?.str("endCursor")?.takeIf { it.isNotBlank() }
        return RepoPage(
            items = items,
            nextCursor = if (hasNext) endCursor else null,
            hasNextPage = hasNext && endCursor != null
        )
    }

    suspend fun fetchStarredRepositories(): List<RepoSummary> {
        val repos = mutableListOf<RepoSummary>()
        val seenKeys = mutableSetOf<String>()
        val seenCursors = mutableSetOf<String>()
        var nextCursor: String? = null
        var pagesFetched = 0

        while (pagesFetched < MAX_STARRED_REPOS_PAGES) {
            if (nextCursor != null && !seenCursors.add(nextCursor)) break
            val page = fetchStarredRepositoriesPage(after = nextCursor)
            page.items.forEach { repo ->
                val dedupeKey = repo.fullName.lowercase().ifBlank { repo.id }
                if (seenKeys.add(dedupeKey)) {
                    repos += repo
                }
            }
            pagesFetched++
            if (!page.hasNextPage || page.nextCursor == null) break
            nextCursor = page.nextCursor
        }
        return repos
    }

    suspend fun fetchViewerStarLists(): List<StarListSummary> {
        val lists = mutableListOf<StarListSummary>()
        val seenIds = mutableSetOf<String>()
        val seenCursors = mutableSetOf<String>()
        var nextCursor: String? = null
        var pagesFetched = 0

        while (pagesFetched < MAX_STAR_LIST_PAGES) {
            if (nextCursor != null && !seenCursors.add(nextCursor)) break
            val data = if (nextCursor == null) {
                execute(
                    query = """
                        query {
                          viewer {
                            lists(first: $STAR_LIST_PAGE_SIZE) {
                              pageInfo { hasNextPage endCursor }
                              nodes {
                                id
                                name
                                slug
                                description
                                isPrivate
                                items(first: 0) { totalCount }
                              }
                            }
                          }
                        }
                    """.trimIndent()
                )
            } else {
                executeJson(
                    query = """
                        query(${"$"}after: String!) {
                          viewer {
                            lists(first: $STAR_LIST_PAGE_SIZE, after: ${"$"}after) {
                              pageInfo { hasNextPage endCursor }
                              nodes {
                                id
                                name
                                slug
                                description
                                isPrivate
                                items(first: 0) { totalCount }
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    variables = buildJsonObject {
                        put("after", nextCursor.orEmpty())
                    }
                )
            }
            val listsObj = data.obj("viewer")?.obj("lists") ?: break
            listsObj.arr("nodes").orEmpty().forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val list = parseStarListSummary(obj) ?: return@forEach
                if (seenIds.add(list.id)) lists += list
            }
            pagesFetched++
            val pageInfo = listsObj.obj("pageInfo")
            val hasNext = pageInfo?.bool("hasNextPage") == true
            val endCursor = pageInfo?.str("endCursor")?.takeIf { it.isNotBlank() }
            if (!hasNext || endCursor == null) break
            nextCursor = endCursor
        }
        return lists
    }

    suspend fun fetchStarListRepositories(listId: String): List<RepoSummary> {
        val id = listId.trim()
        if (id.isEmpty()) return emptyList()
        val repos = mutableListOf<RepoSummary>()
        val seenKeys = mutableSetOf<String>()
        val seenCursors = mutableSetOf<String>()
        var nextCursor: String? = null
        var pagesFetched = 0

        while (pagesFetched < MAX_STAR_LIST_REPO_PAGES) {
            if (nextCursor != null && !seenCursors.add(nextCursor)) break
            val data = if (nextCursor == null) {
                execute(
                    query = """
                        query(${"$"}id: ID!) {
                          node(id: ${"$"}id) {
                            ... on UserList {
                              items(first: $STAR_LIST_REPOS_PAGE_SIZE) {
                                pageInfo { hasNextPage endCursor }
                                nodes {
                                  ... on Repository {
                                    $REPO_LIST_CORE_FIELDS
                                  }
                                }
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    variables = mapOf("id" to id)
                )
            } else {
                executeJson(
                    query = """
                        query(${"$"}id: ID!, ${"$"}after: String!) {
                          node(id: ${"$"}id) {
                            ... on UserList {
                              items(first: $STAR_LIST_REPOS_PAGE_SIZE, after: ${"$"}after) {
                                pageInfo { hasNextPage endCursor }
                                nodes {
                                  ... on Repository {
                                    $REPO_LIST_CORE_FIELDS
                                  }
                                }
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    variables = buildJsonObject {
                        put("id", id)
                        put("after", nextCursor.orEmpty())
                    }
                )
            }
            val itemsObj = data.obj("node")?.obj("items") ?: break
            itemsObj.arr("nodes").orEmpty().forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val repo = parseStarListRepo(obj) ?: return@forEach
                val dedupeKey = repo.fullName.lowercase().ifBlank { repo.id }
                if (seenKeys.add(dedupeKey)) repos += repo
            }
            pagesFetched++
            val pageInfo = itemsObj.obj("pageInfo")
            val hasNext = pageInfo?.bool("hasNextPage") == true
            val endCursor = pageInfo?.str("endCursor")?.takeIf { it.isNotBlank() }
            if (!hasNext || endCursor == null) break
            nextCursor = endCursor
        }
        return repos
    }

    private fun parseStarListSummary(obj: JsonObject): StarListSummary? {
        val id = obj.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return null
        return StarListSummary(
            id = id,
            name = name,
            slug = obj.str("slug").orEmpty(),
            description = obj.str("description"),
            isPrivate = obj.bool("isPrivate") ?: false,
            itemCount = obj.obj("items")?.int("totalCount")?.coerceAtLeast(0) ?: 0
        )
    }

    private fun parseStarListRepo(obj: JsonObject): RepoSummary? {
        val parsed = parseRepoSummary(obj, defaultViewerHasStarred = true)
        if (parsed.fullName.isBlank()) return null
        return if (parsed.id.isBlank()) parsed.copy(id = parsed.fullName) else parsed
    }

    suspend fun searchRepositories(query: String): List<RepoSummary> {
        val data = execute(
            query = """
                query(${'$'}q: String!) {
                  search(query: ${'$'}q, type: REPOSITORY, first: 30) {
                    nodes {
                      ... on Repository { $REPO_LIST_FIELDS }
                    }
                  }
                }
            """.trimIndent(),
            variables = mapOf("q" to query)
        )
        val nodes = data.obj("search")?.arr("nodes") ?: return emptyList()
        return nodes.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            if (obj.str("nameWithOwner").isNullOrBlank()) return@mapNotNull null
            parseRepoSummary(obj)
        }
    }

    suspend fun fetchRepoDetail(owner: String, name: String): RepoDetail {
        val data = execute(
            query = """
                query(${'$'}owner: String!, ${'$'}name: String!) {
                  repository(owner: ${'$'}owner, name: ${'$'}name) {
                    $REPO_FIELDS
                    homepageUrl
                    licenseInfo { name }
                    watchers { totalCount }
                    repositoryTopics(first: 10) {
                      nodes { topic { name } }
                    }
                    parent {
                      name
                      nameWithOwner
                      owner { login avatarUrl }
                      defaultBranchRef { name }
                    }
                  }
                }
            """.trimIndent(),
            variables = mapOf("owner" to owner, "name" to name)
        )
        val repoObj = data.obj("repository")
            ?: throw GitHubApiException(404, "Repository $owner/$name not found", isSyntheticStatus = true)
        val topics = repoObj.obj("repositoryTopics")?.arr("nodes")
            ?.mapNotNull { (it as? JsonObject)?.obj("topic")?.str("name") } ?: emptyList()

        return RepoDetail(
            summary = parseRepoSummary(repoObj),
            homepageUrl = repoObj.str("homepageUrl"),
            licenseName = repoObj.obj("licenseInfo")?.str("name"),
            topics = topics,
            watchersCount = repoObj.obj("watchers")?.int("totalCount") ?: 0
        )
    }

    suspend fun fetchRepoStargazers(owner: String, name: String, first: Int = 40): List<UserSummary> {
        val count = first.coerceIn(1, 100)
        val data = execute(
            query = """
                query(${'$'}owner: String!, ${'$'}name: String!) {
                  repository(owner: ${'$'}owner, name: ${'$'}name) {
                    stargazers(first: $count, orderBy: { field: STARRED_AT, direction: DESC }) {
                      nodes {
                        login
                        avatarUrl
                        url
                      }
                    }
                  }
                }
            """.trimIndent(),
            variables = mapOf("owner" to owner, "name" to name)
        )
        val nodes = data.obj("repository")?.obj("stargazers")?.arr("nodes")
            ?: throw GitHubApiException(404, "Repository $owner/$name not found", isSyntheticStatus = true)
        return nodes.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            if (obj.str("login").isNullOrBlank()) return@mapNotNull null
            parseUser(obj)
        }
    }

    suspend fun fetchContributionCalendar(login: String): ContributionCalendar {
        val data = execute(
            query = """
                query(${'$'}login: String!) {
                  user(login: ${'$'}login) {
                    contributionsCollection {
                      contributionCalendar {
                        totalContributions
                        weeks {
                          contributionDays {
                            date
                            contributionCount
                            contributionLevel
                          }
                        }
                      }
                    }
                  }
                }
            """.trimIndent(),
            variables = mapOf("login" to login)
        )
        val calendar = data.obj("user")
            ?.obj("contributionsCollection")
            ?.obj("contributionCalendar")
            ?: throw GitHubApiException(404, "Contribution calendar not found for @$login", isSyntheticStatus = true)

        val total = calendar.int("totalContributions") ?: 0
        val weeks = calendar.arr("weeks")?.mapNotNull { weekEl ->
            val weekObj = weekEl as? JsonObject ?: return@mapNotNull null
            val days = weekObj.arr("contributionDays")?.mapNotNull { dayEl ->
                val dayObj = dayEl as? JsonObject ?: return@mapNotNull null
                ContributionDay(
                    date = dayObj.str("date") ?: return@mapNotNull null,
                    count = dayObj.int("contributionCount") ?: 0,
                    level = parseContributionLevel(dayObj.str("contributionLevel"))
                )
            } ?: emptyList()
            ContributionWeek(days = days)
        } ?: emptyList()

        return ContributionCalendar(totalContributions = total, weeks = weeks)
    }

    suspend fun fetchUserOrganizations(login: String): List<OrganizationSummary> {
        val organizations = mutableListOf<OrganizationSummary>()
        val seenLogins = mutableSetOf<String>()
        val seenCursors = mutableSetOf<String>()
        var nextCursor: String? = null
        var pagesFetched = 0

        while (pagesFetched < MAX_USER_ORGS_PAGES) {
            if (nextCursor != null && !seenCursors.add(nextCursor)) break
            val data = executeJson(
                query = """
                    query(${'$'}login: String!, ${'$'}after: String) {
                      user(login: ${'$'}login) {
                        organizations(first: $USER_ORGS_PAGE_SIZE, after: ${'$'}after) {
                          pageInfo { hasNextPage endCursor }
                          nodes { login avatarUrl description }
                        }
                      }
                    }
                """.trimIndent(),
                variables = buildJsonObject {
                    put("login", login)
                    nextCursor?.let { put("after", it) }
                }
            )
            // GitHub returns HTTP 200 with a GraphQL error and null `user` for unknown logins.
            val userObj = data.obj("user")
                ?: throw GitHubApiException(404, "Organizations not found for @$login", isSyntheticStatus = true)
            val connection = userObj.obj("organizations")
            connection?.arr("nodes").orEmpty().forEach { el ->
                val node = el as? JsonObject ?: return@forEach
                val orgLogin = node.str("login")?.takeIf { it.isNotBlank() } ?: return@forEach
                if (seenLogins.add(orgLogin.lowercase())) {
                    organizations += OrganizationSummary(
                        login = orgLogin,
                        avatarUrl = node.str("avatarUrl") ?: "",
                        description = node.str("description")
                    )
                }
            }
            pagesFetched++
            val pageInfo = connection?.obj("pageInfo")
            val hasNext = pageInfo?.bool("hasNextPage") == true
            val endCursor = pageInfo?.str("endCursor")?.takeIf { it.isNotBlank() }
            if (!hasNext || endCursor == null) break
            nextCursor = endCursor
        }
        return organizations
    }

    private fun parseContributionLevel(raw: String?): Int = when (raw?.uppercase()) {
        "FIRST_QUARTILE" -> 1
        "SECOND_QUARTILE" -> 2
        "THIRD_QUARTILE" -> 3
        "FOURTH_QUARTILE" -> 4
        else -> 0
    }

    suspend fun fetchRepoIssuesAndPulls(
        owner: String,
        name: String,
        pullRequests: Boolean,
        stateFilter: IssueStateFilter = IssueStateFilter.OPEN
    ): List<IssueOrPullSummary> {
        val field = if (pullRequests) "pullRequests" else "issues"
        val statesClause = when (stateFilter) {
            IssueStateFilter.OPEN -> "[OPEN]"
            IssueStateFilter.CLOSED -> if (pullRequests) "[CLOSED, MERGED]" else "[CLOSED]"
            IssueStateFilter.ALL -> if (pullRequests) "[OPEN, CLOSED, MERGED]" else "[OPEN, CLOSED]"
        }
        val data = execute(
            """
            query(${'$'}owner: String!, ${'$'}name: String!) {
              repository(owner: ${'$'}owner, name: ${'$'}name) {
                $field(first: 30, states: $statesClause, orderBy: { field: UPDATED_AT, direction: DESC }) {
                  nodes {
                    id
                    number
                    title
                    state
                    ${if (pullRequests) "isDraft reviewDecision" else ""}
                    createdAt
                    updatedAt
                    author { login avatarUrl url }
                    comments { totalCount }
                    labels(first: 6) { nodes { name color description } }
                  }
                }
              }
            }
            """.trimIndent(),
            variables = mapOf("owner" to owner, "name" to name)
        )
        val nodes = data.obj("repository")?.obj(field)?.arr("nodes")
            ?: return emptyList()
        return nodes.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            IssueOrPullSummary(
                id = obj.str("id") ?: "",
                number = obj.int("number") ?: 0,
                title = obj.str("title") ?: "",
                kind = if (pullRequests) IssueOrPullKind.PULL_REQUEST else IssueOrPullKind.ISSUE,
                state = parseState(obj.str("state") ?: "OPEN"),
                isDraft = obj.bool("isDraft") ?: false,
                repoFullName = "$owner/$name",
                repoOwner = owner,
                repoName = name,
                author = parseUser(obj.obj("author")),
                createdAt = obj.str("createdAt") ?: "",
                updatedAt = obj.str("updatedAt") ?: "",
                commentCount = obj.obj("comments")?.int("totalCount") ?: 0,
                labels = parseLabels(obj.obj("labels")?.arr("nodes")),
                reviewDecision = obj.str("reviewDecision")
            )
        }
    }

    private fun parseRepoSummary(
        obj: JsonObject,
        defaultViewerHasStarred: Boolean = false
    ): RepoSummary {
        val ownerObj = obj.obj("owner")
        val langObj = obj.obj("primaryLanguage")
        val defaultBranch = obj.obj("defaultBranchRef")?.str("name") ?: "main"
        val hasPermField = "viewerPermission" in obj
        val viewerPermission = obj.str("viewerPermission")?.uppercase()
        val parentObj = obj.obj("parent")
        val parentSummary = parentObj?.str("nameWithOwner")?.takeIf { it.isNotBlank() }?.let { parentFullName ->
            val parentOwnerObj = parentObj.obj("owner")
            val parentOwner = parentOwnerObj?.str("login")?.takeIf { it.isNotBlank() }
                ?: parentFullName.substringBefore('/')
            val parentName = parentObj.str("name")?.takeIf { it.isNotBlank() }
                ?: parentFullName.substringAfter('/')
            RepoParentSummary(
                name = parentName,
                owner = parentOwner,
                fullName = parentFullName,
                defaultBranch = parentObj.obj("defaultBranchRef")?.str("name") ?: "main",
                ownerAvatarUrl = parentOwnerObj?.str("avatarUrl").orEmpty()
            )
        }
        return RepoSummary(
            id = obj.str("id") ?: "",
            name = obj.str("name") ?: "",
            owner = ownerObj?.str("login") ?: "",
            fullName = obj.str("nameWithOwner") ?: "",
            description = obj.str("description"),
            language = langObj?.str("name"),
            languageColorHex = langObj?.str("color"),
            stargazersCount = obj.int("stargazerCount") ?: 0,
            forksCount = obj.int("forkCount") ?: 0,
            openIssuesCount = obj.obj("issues")?.int("totalCount") ?: 0,
            openPullRequestsCount = obj.obj("pullRequests")?.int("totalCount"),
            isPrivate = obj.bool("isPrivate") ?: false,
            isFork = obj.bool("isFork") ?: false,
            defaultBranch = defaultBranch,
            updatedAt = obj.str("updatedAt") ?: "",
            ownerAvatarUrl = ownerObj?.str("avatarUrl") ?: "",
            viewerHasStarred = obj.bool("viewerHasStarred") ?: defaultViewerHasStarred,
            viewerPermission = viewerPermission,
            hasKnownPermission = hasPermField,
            isArchived = obj.bool("isArchived") ?: false,
            hasIssuesEnabled = obj.bool("hasIssuesEnabled") ?: true,
            parent = parentSummary
        )
    }

    private fun parseUser(obj: JsonObject?): UserSummary = UserSummary(
        login = obj?.str("login") ?: "ghost",
        avatarUrl = obj?.str("avatarUrl") ?: "",
        htmlUrl = obj?.str("url") ?: ""
    )

    private fun parseLabels(array: JsonArray?): List<LabelTag> {
        if (array == null) return emptyList()
        return array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            LabelTag(
                name = obj.str("name") ?: return@mapNotNull null,
                colorHex = obj.str("color") ?: "6750A4",
                description = obj.str("description")
            )
        }
    }

    private fun parseState(raw: String): IssueOrPullState = when (raw.uppercase()) {
        "MERGED" -> IssueOrPullState.MERGED
        "CLOSED" -> IssueOrPullState.CLOSED
        else -> IssueOrPullState.OPEN
    }

    suspend fun fetchDiscussions(
        owner: String,
        name: String,
        categoryId: String? = null,
        first: Int = 30
    ): DiscussionListData {
        val hasCategory = !categoryId.isNullOrBlank()
        val query = if (hasCategory) {
            """
                query(${"$"}owner: String!, ${"$"}name: String!, ${"$"}categoryId: ID!) {
                  repository(owner: ${"$"}owner, name: ${"$"}name) {
                    id
                    discussionCategories(first: 25) {
                      nodes { id name emoji description isAnswerable }
                    }
                    discussions(first: $first, categoryId: ${"$"}categoryId, orderBy: { field: UPDATED_AT, direction: DESC }) {
                      nodes { $DISCUSSION_SUMMARY_FIELDS }
                    }
                  }
                }
            """.trimIndent()
        } else {
            """
                query(${"$"}owner: String!, ${"$"}name: String!) {
                  repository(owner: ${"$"}owner, name: ${"$"}name) {
                    id
                    discussionCategories(first: 25) {
                      nodes { id name emoji description isAnswerable }
                    }
                    discussions(first: $first, orderBy: { field: UPDATED_AT, direction: DESC }) {
                      nodes { $DISCUSSION_SUMMARY_FIELDS }
                    }
                  }
                }
            """.trimIndent()
        }
        val vars = buildMap {
            put("owner", owner)
            put("name", name)
            if (hasCategory) put("categoryId", categoryId!!)
        }
        val data = executeJsonInternal(
            query = query,
            variables = buildJsonObject { vars.forEach { (k, v) -> put(k, v) } },
            failOnAnyError = true
        )
        val repoObj = data.obj("repository")
            ?: throw GitHubApiException(404, "Repository $owner/$name not found", isSyntheticStatus = true)
        val categories = parseDiscussionCategories(repoObj.obj("discussionCategories")?.arr("nodes"))
        val discussions = repoObj.obj("discussions")?.arr("nodes").orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let(::parseDiscussionSummary)
        }
        return DiscussionListData(
            repositoryId = repoObj.str("id") ?: "",
            categories = categories,
            discussions = discussions
        )
    }

    suspend fun fetchDiscussionDetail(
        owner: String,
        name: String,
        number: Int
    ): DiscussionDetail {
        val query = """
            query(${"$"}owner: String!, ${"$"}name: String!) {
              repository(owner: ${"$"}owner, name: ${"$"}name) {
                discussionCategories(first: 25) {
                  nodes { id name emoji description isAnswerable }
                }
                discussion(number: $number) {
                  $DISCUSSION_BASE_FIELDS
                  comments(first: 50) {
                    totalCount
                    nodes {
                      id
                      body
                      createdAt
                      isAnswer
                      upvoteCount
                      viewerHasUpvoted
                      author { login avatarUrl }
                      replies(first: 20) {
                        nodes {
                          id
                          body
                          createdAt
                          isAnswer
                          author { login avatarUrl }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val data = executeJsonInternal(
            query = query,
            variables = buildJsonObject {
                put("owner", owner)
                put("name", name)
            },
            failOnAnyError = true
        )
        val repoObj = data.obj("repository")
            ?: throw GitHubApiException(404, "Repository $owner/$name not found", isSyntheticStatus = true)
        val discussionObj = repoObj.obj("discussion")
            ?: throw GitHubApiException(404, "Discussion #$number not found", isSyntheticStatus = true)
        val categories = parseDiscussionCategories(repoObj.obj("discussionCategories")?.arr("nodes"))
        val comments = discussionObj.obj("comments")?.arr("nodes").orEmpty().mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val replies = obj.obj("replies")?.arr("nodes").orEmpty().mapNotNull { rEl ->
                val rObj = rEl as? JsonObject ?: return@mapNotNull null
                val rAuthor = rObj.obj("author")
                DiscussionReply(
                    id = rObj.str("id") ?: return@mapNotNull null,
                    body = rObj.str("body") ?: "",
                    authorLogin = rAuthor?.str("login") ?: "ghost",
                    authorAvatarUrl = rAuthor?.str("avatarUrl") ?: "",
                    createdAt = rObj.str("createdAt") ?: "",
                    isAnswer = rObj.bool("isAnswer") ?: false
                )
            }
            val author = obj.obj("author")
            DiscussionComment(
                id = obj.str("id") ?: return@mapNotNull null,
                body = obj.str("body") ?: "",
                authorLogin = author?.str("login") ?: "ghost",
                authorAvatarUrl = author?.str("avatarUrl") ?: "",
                createdAt = obj.str("createdAt") ?: "",
                isAnswer = obj.bool("isAnswer") ?: false,
                upvoteCount = obj.int("upvoteCount") ?: 0,
                viewerHasUpvoted = obj.bool("viewerHasUpvoted") ?: false,
                replies = replies
            )
        }
        return DiscussionDetail(
            summary = parseDiscussionSummary(discussionObj),
            comments = comments,
            categories = categories
        )
    }

    suspend fun createDiscussion(
        repositoryId: String,
        categoryId: String,
        title: String,
        body: String
    ): DiscussionSummary {
        val mutation = """
            mutation(${"$"}repositoryId: ID!, ${"$"}categoryId: ID!, ${"$"}title: String!, ${"$"}body: String!) {
              createDiscussion(input: { repositoryId: ${"$"}repositoryId, categoryId: ${"$"}categoryId, title: ${"$"}title, body: ${"$"}body }) {
                discussion { $DISCUSSION_SUMMARY_FIELDS }
              }
            }
        """.trimIndent()
        val data = executeMutation(
            mutation,
            mapOf(
                "repositoryId" to repositoryId,
                "categoryId" to categoryId,
                "title" to title,
                "body" to body
            )
        )
        val created = data.obj("createDiscussion")?.obj("discussion")
            ?: throw GitHubApiException(422, "Failed to create discussion", isSyntheticStatus = true)
        return parseDiscussionSummary(created)
    }

    suspend fun addDiscussionComment(
        discussionId: String,
        body: String,
        replyToId: String? = null
    ): DiscussionComment {
        val hasReply = !replyToId.isNullOrBlank()
        val mutation = if (hasReply) {
            """
                mutation(${"$"}discussionId: ID!, ${"$"}body: String!, ${"$"}replyToId: ID!) {
                  addDiscussionComment(input: { discussionId: ${"$"}discussionId, body: ${"$"}body, replyToId: ${"$"}replyToId }) {
                    comment {
                      id
                      body
                      createdAt
                      isAnswer
                      upvoteCount
                      viewerHasUpvoted
                      author { login avatarUrl }
                    }
                  }
                }
            """.trimIndent()
        } else {
            """
                mutation(${"$"}discussionId: ID!, ${"$"}body: String!) {
                  addDiscussionComment(input: { discussionId: ${"$"}discussionId, body: ${"$"}body }) {
                    comment {
                      id
                      body
                      createdAt
                      isAnswer
                      upvoteCount
                      viewerHasUpvoted
                      author { login avatarUrl }
                    }
                  }
                }
            """.trimIndent()
        }
        val vars = buildMap {
            put("discussionId", discussionId)
            put("body", body)
            if (hasReply) put("replyToId", replyToId!!)
        }
        val data = executeMutation(mutation, vars)
        val cObj = data.obj("addDiscussionComment")?.obj("comment")
            ?: throw GitHubApiException(422, "Failed to add discussion comment", isSyntheticStatus = true)
        val author = cObj.obj("author")
        return DiscussionComment(
            id = cObj.str("id") ?: "",
            body = cObj.str("body") ?: body,
            authorLogin = author?.str("login") ?: "you",
            authorAvatarUrl = author?.str("avatarUrl") ?: "",
            createdAt = cObj.str("createdAt") ?: "",
            isAnswer = cObj.bool("isAnswer") ?: false,
            upvoteCount = cObj.int("upvoteCount") ?: 0,
            viewerHasUpvoted = cObj.bool("viewerHasUpvoted") ?: false
        )
    }

    suspend fun toggleDiscussionUpvote(
        subjectId: String,
        currentlyUpvoted: Boolean
    ): Pair<Boolean, Int> {
        val op = if (currentlyUpvoted) "removeUpvote" else "addUpvote"
        val mutation = """
            mutation(${"$"}subjectId: ID!) {
              $op(input: { subjectId: ${"$"}subjectId }) {
                subject {
                  upvoteCount
                  viewerHasUpvoted
                }
              }
            }
        """.trimIndent()
        val data = executeMutation(mutation, mapOf("subjectId" to subjectId))
        val subjectObj = data.obj(op)?.obj("subject")
            ?: throw GitHubApiException(422, "Failed to update discussion upvote", isSyntheticStatus = true)
        val upvoted = subjectObj.bool("viewerHasUpvoted") ?: !currentlyUpvoted
        val count = subjectObj.int("upvoteCount") ?: 0
        return upvoted to count
    }

    private fun parseDiscussionCategories(array: JsonArray?): List<DiscussionCategory> {
        if (array == null) return emptyList()
        return array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            DiscussionCategory(
                id = obj.str("id") ?: return@mapNotNull null,
                name = obj.str("name") ?: return@mapNotNull null,
                emoji = obj.str("emoji") ?: "",
                description = obj.str("description") ?: "",
                isAnswerable = obj.bool("isAnswerable") ?: false
            )
        }
    }

    private fun parseDiscussionSummary(obj: JsonObject): DiscussionSummary {
        val catObj = obj.obj("category")
        val authorObj = obj.obj("author")
        return DiscussionSummary(
            id = obj.str("id") ?: "",
            number = obj.int("number") ?: 0,
            title = obj.str("title") ?: "",
            body = obj.str("body") ?: "",
            category = DiscussionCategory(
                id = catObj?.str("id") ?: "",
                name = catObj?.str("name") ?: "General",
                emoji = catObj?.str("emoji") ?: "",
                description = catObj?.str("description") ?: "",
                isAnswerable = catObj?.bool("isAnswerable") ?: false
            ),
            authorLogin = authorObj?.str("login") ?: "ghost",
            authorAvatarUrl = authorObj?.str("avatarUrl") ?: "",
            createdAt = obj.str("createdAt") ?: "",
            updatedAt = obj.str("updatedAt") ?: "",
            commentsCount = obj.obj("comments")?.int("totalCount") ?: 0,
            upvoteCount = obj.int("upvoteCount") ?: 0,
            viewerHasUpvoted = obj.bool("viewerHasUpvoted") ?: false,
            isAnswered = obj.bool("isAnswered") ?: false,
            isClosed = obj.bool("closed") ?: false,
            htmlUrl = obj.str("url") ?: ""
        )
    }

    internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

    internal fun JsonObject.str(key: String): String? =
        this[key]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.contentOrNull }

    internal fun JsonObject.int(key: String): Int? =
        this[key]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.intOrNull }

    internal fun JsonObject.bool(key: String): Boolean? =
        this[key]?.let { if (it is kotlinx.serialization.json.JsonNull) null else it.jsonPrimitive.booleanOrNull }

    companion object {
        private const val MAX_REVIEW_FILES_PAGES = 30
        internal const val STARRED_REPOS_PAGE_SIZE = 50
        internal const val MAX_STARRED_REPOS_PAGES = 30
        internal const val STAR_LIST_PAGE_SIZE = 100
        internal const val MAX_STAR_LIST_PAGES = 30
        internal const val STAR_LIST_REPOS_PAGE_SIZE = 100
        internal const val MAX_STAR_LIST_REPO_PAGES = 30
        private const val USER_ORGS_PAGE_SIZE = 100
        private const val MAX_USER_ORGS_PAGES = 30
        private val TRIAGE_OR_HIGHER_PERMS = setOf("ADMIN", "MAINTAIN", "WRITE", "TRIAGE")
        private val WRITE_OR_HIGHER_PERMS = setOf("ADMIN", "MAINTAIN", "WRITE")
        private val VALID_REACTION_CONTENTS = setOf(
            "THUMBS_UP", "THUMBS_DOWN", "LAUGH", "HOORAY", "CONFUSED", "HEART", "ROCKET", "EYES"
        )

        private const val REPO_LIST_CORE_FIELDS = """
            id
            name
            nameWithOwner
            description
            isPrivate
            isFork
            isArchived
            hasIssuesEnabled
            stargazerCount
            forkCount
            updatedAt
            owner { login avatarUrl }
            primaryLanguage { name color }
            defaultBranchRef { name }
        """

        private const val REPO_LIST_FIELDS = """
            $REPO_LIST_CORE_FIELDS
            viewerHasStarred
        """

        private const val REPO_FIELDS = """
            $REPO_LIST_CORE_FIELDS
            viewerPermission
            viewerHasStarred
            issues(states: OPEN) { totalCount }
            pullRequests(states: OPEN) { totalCount }
        """

        private const val DISCUSSION_BASE_FIELDS = """
            id
            number
            title
            body
            createdAt
            updatedAt
            upvoteCount
            viewerHasUpvoted
            isAnswered
            closed
            url
            author { login avatarUrl }
            category { id name emoji description isAnswerable }
        """

        private const val DISCUSSION_SUMMARY_FIELDS = """
            $DISCUSSION_BASE_FIELDS
            comments { totalCount }
        """
    }
}
