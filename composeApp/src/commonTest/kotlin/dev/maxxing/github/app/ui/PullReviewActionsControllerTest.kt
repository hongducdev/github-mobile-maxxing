package dev.maxxing.github.app.ui

import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.PullReviewThreadResolution
import dev.maxxing.github.model.UserSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakePullReviewActionsSource : PullReviewActionsSource {
    var fetchCalls = 0
    var replyCalls = 0
    var resolveCalls = 0
    var unresolveCalls = 0

    var fetchSync: suspend (Boolean) -> Result<PullReviewSyncState> = {
        Result.success(PullReviewSyncState())
    }
    var replyResult: suspend (String, String) -> Result<PullReviewComment> = { _, _ ->
        Result.failure(IllegalStateException("reply not configured"))
    }
    var resolveResult: suspend (String) -> Result<PullReviewThreadResolution> = { threadId ->
        Result.success(PullReviewThreadResolution(threadId = threadId, isResolved = true))
    }
    var unresolveResult: suspend (String) -> Result<PullReviewThreadResolution> = { threadId ->
        Result.success(PullReviewThreadResolution(threadId = threadId, isResolved = false))
    }

    override suspend fun fetchSyncState(forceRefresh: Boolean): Result<PullReviewSyncState> {
        fetchCalls++
        return fetchSync(forceRefresh)
    }

    override suspend fun reply(threadId: String, body: String): Result<PullReviewComment> {
        replyCalls++
        return replyResult(threadId, body)
    }

    override suspend fun resolve(threadId: String): Result<PullReviewThreadResolution> {
        resolveCalls++
        return resolveResult(threadId)
    }

    override suspend fun unresolve(threadId: String): Result<PullReviewThreadResolution> {
        unresolveCalls++
        return unresolveResult(threadId)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PullReviewActionsControllerTest {

    private fun comment(
        id: String,
        body: String = "comment",
        isPending: Boolean = false,
        path: String = "src/A.kt"
    ) = PullReviewComment(
        id = id,
        path = path,
        line = 10,
        diffSide = "RIGHT",
        body = body,
        author = UserSummary("alice", ""),
        createdAt = "2026-12-19T00:00:00Z",
        isPending = isPending
    )

    private fun thread(
        id: String = "PRRT_1",
        comments: List<PullReviewComment> = listOf(comment("c1")),
        path: String = "src/A.kt",
        isResolved: Boolean = false,
        canReply: Boolean = true,
        canResolve: Boolean = true,
        canUnresolve: Boolean = true
    ) = PullReviewThread(
        id = id,
        path = path,
        line = 10,
        diffSide = "RIGHT",
        isResolved = isResolved,
        viewerCanReply = canReply,
        viewerCanResolve = canResolve,
        viewerCanUnresolve = canUnresolve,
        comments = comments
    )

    @Test
    fun staleRefreshResponseIsDroppedWhenNewerRefreshStarts() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val firstFetchGate = CompletableDeferred<Result<PullReviewSyncState>>()
        val staleState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("old")))))
        val freshState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("new")))))
        var call = 0
        source.fetchSync = {
            call++
            if (call == 1) firstFetchGate.await() else Result.success(freshState)
        }

        val staleJob = async {
            refreshReviewSyncState(session, staleState, emptyMap(), source, forceRefresh = true)
        }
        runCurrent()
        val freshJob = async {
            refreshReviewSyncState(session, staleState, emptyMap(), source, forceRefresh = true)
        }
        runCurrent()
        val freshOutcome = freshJob.await()
        firstFetchGate.complete(Result.success(staleState))
        val staleOutcome = staleJob.await()

        assertTrue(freshOutcome.wasLatest)
        assertEquals(freshState, freshOutcome.state)
        assertFalse(staleOutcome.wasLatest, "Superseded sync fetch must hit the early-return path")
        assertEquals(staleState, staleOutcome.state, "Stale outcome must not replace local state")
    }

    @Test
    fun delayedParentDetailRefreshCannotOverwriteOptimisticReply() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val original = thread(comments = listOf(comment("c1")))
        val preReplySnapshot = PullReviewSyncState(threads = listOf(original))
        val pendingReply = comment("c2", body = "Reply", isPending = true)
        val postReplySnapshot = PullReviewSyncState(
            threads = listOf(original.copy(comments = original.comments + pendingReply))
        )
        source.replyResult = { _, _ -> Result.success(pendingReply) }
        source.fetchSync = { Result.success(postReplySnapshot) }

        // Parent detail refresh started before the reply and is still in flight.
        val delayedParentToken = session.beginRefresh()

        val outcome = executeThreadReply(
            thread = original,
            replyState = ReviewThreadReplyState().open(original.id).updateBody("Reply"),
            currentState = preReplySnapshot,
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertTrue(outcome.posted)
        assertEquals(listOf("c1", "c2"), outcome.syncState.threads.single().comments.map { it.id })
        assertTrue(outcome.syncState.threads.single().comments.last().isPending)

        // The delayed parent refresh resolves with the pre-reply snapshot and must be dropped.
        val afterParent = assertNotNull(
            applyGuardedReviewSyncRefresh(
                session = session,
                token = delayedParentToken,
                currentState = outcome.syncState,
                refreshed = Result.success(preReplySnapshot)
            )
        )
        assertEquals(outcome.syncState, afterParent)
        assertEquals(listOf("c1", "c2"), afterParent.threads.single().comments.map { it.id })
    }

    @Test
    fun optimisticReplySurvivesFailedRefreshAndTruncatedTwentyCommentSnapshot() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val originalComments = (1..20).map { comment("old-$it", body = "comment $it") }
        val originalThread = thread(comments = originalComments)
        val initialState = PullReviewSyncState(threads = listOf(originalThread))
        val pendingReply = comment("new-21", body = "Just posted", isPending = true)
        source.replyResult = { _, _ -> Result.success(pendingReply) }
        source.fetchSync = { Result.failure(IllegalStateException("refresh offline")) }

        val failedRefreshOutcome = executeThreadReply(
            thread = originalThread,
            replyState = ReviewThreadReplyState().open(originalThread.id).updateBody("Just posted"),
            currentState = initialState,
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )

        assertTrue(failedRefreshOutcome.posted)
        assertNotNull(failedRefreshOutcome.refreshError)
        val afterFailure = failedRefreshOutcome.syncState.threads.single()
        assertEquals(21, afterFailure.comments.size)
        assertEquals("new-21", afterFailure.comments.last().id)
        assertTrue(afterFailure.comments.last().isPending, "Pending reply state must survive refresh")
        assertEquals(listOf("new-21"), failedRefreshOutcome.pendingLocalReplies["PRRT_1"]?.map { it.id })

        // A later successful refresh returns only the first 20 comments; the posted reply must remain.
        source.fetchSync = { Result.success(PullReviewSyncState(threads = listOf(originalThread))) }
        val truncatedRefresh = refreshReviewSyncState(
            session = session,
            currentState = failedRefreshOutcome.syncState,
            pendingLocalReplies = failedRefreshOutcome.pendingLocalReplies,
            source = source,
            forceRefresh = true
        )
        assertNull(truncatedRefresh.error)
        val afterTruncated = truncatedRefresh.state.threads.single()
        assertEquals(21, afterTruncated.comments.size)
        assertEquals("new-21", afterTruncated.comments.last().id)
        assertEquals(listOf("new-21"), truncatedRefresh.pendingLocalReplies["PRRT_1"]?.map { it.id })
    }

    @Test
    fun replyPreCheckRejectsRevokedPermissionAndBlankBodyBeforeCallingSource() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val state = PullReviewSyncState(threads = listOf(thread()))
        val open = ReviewThreadReplyState().open("PRRT_1").updateBody("Reply body")

        val revoked = executeThreadReply(
            thread = thread(canReply = false),
            replyState = open,
            currentState = state,
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(revoked.posted)
        assertEquals(0, source.replyCalls)
        assertEquals(open, revoked.replyState)

        val blank = executeThreadReply(
            thread = thread(canReply = true),
            replyState = open.updateBody("   "),
            currentState = state,
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(blank.posted)
        assertEquals(0, source.replyCalls)
    }

    @Test
    fun resolutionChecksPermissionBeforeNetworkAndKeepsOptimisticResolveOnRefreshFailure() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val deniedThread = thread(canResolve = false)
        val state = PullReviewSyncState(threads = listOf(deniedThread))

        val denied = executeThreadResolution(
            thread = deniedThread,
            currentState = state,
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(denied.started)
        assertNull(denied.resolutionAction)
        assertEquals(0, source.resolveCalls)
        assertEquals(0, source.fetchCalls)

        val nonGitHub = executeThreadResolution(
            thread = thread(canResolve = true),
            currentState = state,
            pendingLocalReplies = emptyMap(),
            canManageThreads = false,
            source = source,
            session = session
        )
        assertFalse(nonGitHub.started)
        assertEquals(0, source.resolveCalls)

        source.resolveResult = { Result.success(PullReviewThreadResolution("PRRT_1", isResolved = true)) }
        source.fetchSync = { Result.failure(IllegalStateException("refresh offline")) }
        val allowedThread = thread(canResolve = true)
        val resolved = executeThreadResolution(
            thread = allowedThread,
            currentState = PullReviewSyncState(threads = listOf(allowedThread)),
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertTrue(resolved.started)
        assertEquals(ReviewThreadResolutionAction.RESOLVE, resolved.resolutionAction)
        assertTrue(resolved.isResolved == true)
        assertNotNull(resolved.refreshError)
        assertTrue(resolved.syncState.threads.single().isResolved)
        assertEquals(1, source.resolveCalls)
    }

    @Test
    fun replyComposerClearsOnPageSwitchAndPermissionRevocationButNotWhileSubmitting() {
        val threadA = thread(id = "PRRT_A", path = "src/A.kt", canReply = true)
        val threadB = thread(id = "PRRT_B", path = "src/B.kt", canReply = true)
        val state = PullReviewSyncState(threads = listOf(threadA, threadB))
        val open = ReviewThreadReplyState().open("PRRT_A").updateBody("Draft on A")

        assertTrue(isReplyComposerVisible(open, state, canManageThreads = true, currentFilename = "src/A.kt"))
        assertFalse(isReplyComposerVisible(open, state, canManageThreads = true, currentFilename = "src/B.kt"))
        assertEquals(open, reconcileThreadReplyState(open, state, true, "src/A.kt"))
        assertEquals(
            ReviewThreadReplyState(),
            reconcileThreadReplyState(open, state, true, "src/B.kt"),
            "Page switch must clear the hidden draft so it cannot be replaced or swallow back"
        )

        val revokedState = PullReviewSyncState(
            threads = listOf(threadA.copy(viewerCanReply = false), threadB)
        )
        assertFalse(isReplyComposerVisible(open, revokedState, canManageThreads = true, currentFilename = "src/A.kt"))
        assertEquals(
            ReviewThreadReplyState(),
            reconcileThreadReplyState(open, revokedState, canManageThreads = true, currentFilename = "src/A.kt"),
            "Revoked reply permission must close the composer"
        )

        val submitting = open.beginSubmit()
        assertEquals(
            submitting,
            reconcileThreadReplyState(submitting, state, canManageThreads = true, currentFilename = "src/B.kt"),
            "An in-flight reply cannot be cancelled by a page switch"
        )
    }
}
