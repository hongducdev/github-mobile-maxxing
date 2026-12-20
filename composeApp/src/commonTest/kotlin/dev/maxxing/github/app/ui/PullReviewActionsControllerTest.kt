package dev.maxxing.github.app.ui

import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.PendingPullReview
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.PullReviewThreadResolution
import dev.maxxing.github.model.UserSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakePullReviewActionsSource : PullReviewActionsSource {
    var fetchCalls = 0
    var replyCalls = 0
    var resolveCalls = 0
    var unresolveCalls = 0
    var setViewedCalls = 0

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
    var setViewedResult: suspend (String, String, Boolean) -> Result<Unit> = { _, _, _ ->
        Result.success(Unit)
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

    override suspend fun setFileViewed(
        pullRequestId: String,
        path: String,
        viewed: Boolean
    ): Result<Unit> {
        setViewedCalls++
        return setViewedResult(pullRequestId, path, viewed)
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
        val optimistic = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED),
            threads = listOf(
                thread(comments = listOf(comment("old"), comment("optimistic", isPending = true)))
            )
        )
        val staleState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("old")))))
        val freshState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED),
            threads = listOf(thread(comments = listOf(comment("new"))))
        )
        var call = 0
        source.fetchSync = {
            call++
            if (call == 1) firstFetchGate.await() else Result.success(freshState)
        }

        val staleJob = async {
            refreshReviewSyncState(session, optimistic, emptyMap(), source, forceRefresh = true)
        }
        runCurrent()
        val freshJob = async {
            refreshReviewSyncState(session, optimistic, emptyMap(), source, forceRefresh = true)
        }
        runCurrent()
        val freshOutcome = freshJob.await()
        firstFetchGate.complete(Result.success(staleState))
        val staleOutcome = staleJob.await()

        assertTrue(freshOutcome.wasLatest)
        assertEquals(freshState, freshOutcome.state)
        assertFalse(staleOutcome.wasLatest, "Superseded sync fetch must hit the early-return path")
        assertEquals(optimistic, staleOutcome.state, "Stale outcome must keep the optimistic local state")
        assertNotEquals(staleState, staleOutcome.state, "Stale snapshot must not replace local state")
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

        var currentState = preReplySnapshot
        val outcome = executeThreadReply(
            thread = original,
            replyState = ReviewThreadReplyState().open(original.id).updateBody("Reply"),
            currentState = { currentState },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertTrue(outcome.posted)
        assertTrue(outcome.refreshWasLatest)
        currentState = outcome.resolveState(currentState)
        assertEquals(listOf("c1", "c2"), currentState.threads.single().comments.map { it.id })
        assertTrue(currentState.threads.single().comments.last().isPending)

        // The delayed parent refresh resolves with the pre-reply snapshot and must be dropped.
        val afterParent = assertNotNull(
            applyGuardedReviewSyncRefresh(
                session = session,
                token = delayedParentToken,
                currentState = currentState,
                refreshed = Result.success(preReplySnapshot)
            )
        )
        assertEquals(currentState, afterParent)
        assertEquals(listOf("c1", "c2"), afterParent.threads.single().comments.map { it.id })
    }

    @Test
    fun supersededReplyRefreshMergesIntoLatestStateWithoutLosingMarkViewed() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val original = thread(comments = listOf(comment("c1")))
        val pendingReply = comment("c2", body = "Reply", isPending = true)
        val staleSnapshot = PullReviewSyncState(threads = listOf(original))
        val refreshGate = CompletableDeferred<Result<PullReviewSyncState>>()
        source.replyResult = { _, _ -> Result.success(pendingReply) }
        source.fetchSync = { refreshGate.await() }

        var currentState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED),
            threads = listOf(original)
        )
        val replyJob = async {
            executeThreadReply(
                thread = original,
                replyState = ReviewThreadReplyState().open(original.id).updateBody("Reply"),
                currentState = { currentState },
                pendingLocalReplies = emptyMap(),
                canManageThreads = true,
                source = source,
                session = session
            )
        }
        runCurrent()

        // Concurrent Mark Viewed while the reply refresh is in flight.
        currentState = currentState.copy(viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED))
        session.markLocalMutation()
        refreshGate.complete(Result.success(staleSnapshot))
        val outcome = replyJob.await()

        assertTrue(outcome.posted)
        assertFalse(outcome.refreshWasLatest, "Reply refresh was superseded by Mark Viewed")
        assertNull(outcome.refreshedState, "Superseded snapshot must not be exposed as refreshed state")
        val merged = outcome.resolveState(currentState)
        assertEquals(FileViewedState.VIEWED, merged.viewedStates["src/A.kt"])
        assertEquals(listOf("c1", "c2"), merged.threads.single().comments.map { it.id })
        assertEquals(listOf("c2"), outcome.pendingLocalReplies["PRRT_1"]?.map { it.id })
    }

    @Test
    fun failedReplyWithConcurrentLocalChangeDoesNotRollBackLiveState() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val original = thread(comments = listOf(comment("c1")))
        val replyGate = CompletableDeferred<Result<PullReviewComment>>()
        source.replyResult = { _, _ -> replyGate.await() }
        var currentState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED),
            threads = listOf(original)
        )
        val replyJob = async {
            executeThreadReply(
                thread = original,
                replyState = ReviewThreadReplyState().open(original.id).updateBody("Reply"),
                currentState = { currentState },
                pendingLocalReplies = emptyMap(),
                canManageThreads = true,
                source = source,
                session = session
            )
        }
        runCurrent()
        currentState = currentState.copy(viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED))
        replyGate.complete(Result.failure(IllegalStateException("network down")))
        val outcome = replyJob.await()

        assertFalse(outcome.posted)
        assertNotNull(outcome.replyError)
        assertTrue(outcome.replyState.isSubmitting, "Failure keeps submitting state for failSubmit()")
        assertNull(outcome.refreshedState)
        assertFalse(outcome.refreshWasLatest)
        assertEquals(0, source.fetchCalls)
        assertEquals(currentState, outcome.resolveState(currentState))
        assertEquals(FileViewedState.VIEWED, outcome.resolveState(currentState).viewedStates["src/A.kt"])
    }

    @Test
    fun optimisticReplySurvivesFailedRefreshAndTruncatedTwentyCommentSnapshot() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val originalComments = (1..20).map { comment("old-$it", body = "comment $it") }
        val originalThread = thread(comments = originalComments)
        var currentState = PullReviewSyncState(threads = listOf(originalThread))
        val pendingReply = comment("new-21", body = "Just posted", isPending = true)
        source.replyResult = { _, _ -> Result.success(pendingReply) }
        source.fetchSync = { Result.failure(IllegalStateException("refresh offline")) }

        val failedRefreshOutcome = executeThreadReply(
            thread = originalThread,
            replyState = ReviewThreadReplyState().open(originalThread.id).updateBody("Just posted"),
            currentState = { currentState },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )

        assertTrue(failedRefreshOutcome.posted)
        assertNotNull(failedRefreshOutcome.refreshError)
        assertTrue(failedRefreshOutcome.refreshWasLatest)
        val afterFailureState = failedRefreshOutcome.resolveState(currentState)
        currentState = afterFailureState
        val afterFailure = afterFailureState.threads.single()
        assertEquals(21, afterFailure.comments.size)
        assertEquals("new-21", afterFailure.comments.last().id)
        assertTrue(afterFailure.comments.last().isPending, "Pending reply state must survive refresh")
        assertEquals(listOf("new-21"), failedRefreshOutcome.pendingLocalReplies["PRRT_1"]?.map { it.id })

        // A later successful refresh returns only the first 20 comments; the posted reply must remain.
        source.fetchSync = { Result.success(PullReviewSyncState(threads = listOf(originalThread))) }
        val truncatedRefresh = refreshReviewSyncState(
            session = session,
            currentState = currentState,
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
    fun replyPreCheckAndDuplicateSubmitRejectBeforeCallingSource() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val state = PullReviewSyncState(threads = listOf(thread()))
        val open = ReviewThreadReplyState().open("PRRT_1").updateBody("Reply body")

        val revoked = executeThreadReply(
            thread = thread(canReply = false),
            replyState = open,
            currentState = { state },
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
            currentState = { state },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(blank.posted)
        assertEquals(0, source.replyCalls)

        val wrongThread = executeThreadReply(
            thread = thread(canReply = true),
            replyState = ReviewThreadReplyState().open("PRRT_OTHER").updateBody("Reply body"),
            currentState = { state },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(wrongThread.posted)
        assertEquals(0, source.replyCalls)

        val alreadySubmitting = open.beginSubmit()
        val duplicate = executeThreadReply(
            thread = thread(canReply = true),
            replyState = alreadySubmitting,
            currentState = { state },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(duplicate.posted)
        assertEquals(0, source.replyCalls, "Already-submitting duplicate must not call the source")
        assertEquals(alreadySubmitting, duplicate.replyState)
    }

    @Test
    fun claimedReplyRechecksLivePermissionBeforeNetwork() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val thread = thread(canReply = true)
        val claimed = assertNotNull(
            claimThreadReplySubmit(
                thread = thread,
                replyState = ReviewThreadReplyState().open("PRRT_1").updateBody("Reply body"),
                canManageThreads = true
            )
        )
        assertTrue(claimed.isSubmitting)
        assertNull(
            claimThreadReplySubmit(
                thread = thread,
                replyState = claimed,
                canManageThreads = true
            ),
            "Claiming an already-submitting reply must be rejected"
        )

        val revokedState = PullReviewSyncState(threads = listOf(thread.copy(viewerCanReply = false)))
        val outcome = executeClaimedThreadReply(
            thread = thread,
            submittingState = claimed,
            currentState = { revokedState },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(outcome.posted)
        assertEquals(0, source.replyCalls)
        assertEquals(ReviewThreadReplyState(), outcome.replyState, "Revoked claim must clear the busy composer")
    }

    @Test
    fun threadReplyUiStateClaimsSubmitSynchronouslyAndRecovers() {
        val thread = thread()
        val state = PullReviewSyncState(threads = listOf(thread))
        val open = ThreadReplyUiState().open("PRRT_1").updateBody("Reply body")

        val submitting = assertNotNull(open.startSubmit(thread, canManageThreads = true))
        assertTrue(submitting.replyState.isSubmitting)
        assertEquals("PRRT_1", submitting.busyThreadId)
        assertTrue(submitting.isSubmitting)
        assertFalse(submitting.canInteract)
        assertNull(submitting.startSubmit(thread, canManageThreads = true))
        assertEquals(submitting, submitting.updateBody("changed"))
        assertEquals(submitting, submitting.cancel())
        assertEquals(
            submitting,
            submitting.reconcile(
                syncState = PullReviewSyncState(threads = listOf(thread(path = "src/B.kt"))),
                canManageThreads = true,
                currentFilename = "src/B.kt"
            ),
            "In-flight submit must survive a page switch"
        )
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.NONE),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = submitting.replyState,
                replyComposerVisible = true
            )
        )

        val successOutcome = ThreadReplyOutcome(
            replyState = submitting.replyState.succeedSubmit(),
            posted = true,
            pendingLocalReplies = emptyMap(),
            threadId = "PRRT_1",
            comment = comment("c2", isPending = true),
            refreshedState = state,
            refreshWasLatest = true
        )
        val completed = submitting.completeSubmit(successOutcome) { "unexpected" }
        assertFalse(completed.isSubmitting)
        assertNull(completed.busyThreadId)
        assertNull(completed.replyState.threadId)

        val second = assertNotNull(open.startSubmit(thread, canManageThreads = true))
        val failureOutcome = ThreadReplyOutcome(
            replyState = second.replyState,
            posted = false,
            pendingLocalReplies = emptyMap(),
            replyError = IllegalStateException("network")
        )
        val failed = second.completeSubmit(failureOutcome) { "Reply failed: ${it.message}" }
        assertFalse(failed.isSubmitting)
        assertNull(failed.busyThreadId)
        assertEquals("Reply body", failed.replyState.body)
        assertEquals("Reply failed: network", failed.replyState.errorMessage)
        assertTrue(failed.replyState.canSubmit)
    }

    @Test
    fun resolutionRejectsMissingOrDeniedThreadBeforeNetwork() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val deniedThread = thread(canResolve = false, canUnresolve = false)
        val allowedThread = thread(canResolve = true, canUnresolve = true)
        val state = PullReviewSyncState(threads = listOf(deniedThread))

        val missing = executeThreadResolution(
            threadId = "PRRT_missing",
            currentState = { state },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertFalse(missing.started)
        assertEquals(0, source.resolveCalls)
        assertEquals(0, source.fetchCalls)

        val denied = executeThreadResolution(
            threadId = deniedThread.id,
            currentState = { state },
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
            threadId = allowedThread.id,
            currentState = { PullReviewSyncState(threads = listOf(allowedThread)) },
            pendingLocalReplies = emptyMap(),
            canManageThreads = false,
            source = source,
            session = session
        )
        assertFalse(nonGitHub.started)
        assertEquals(0, source.resolveCalls)
    }

    @Test
    fun resolutionFailureLeavesStateUntouchedAndUnresolveFlipsState() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val unresolvedThread = thread(canResolve = true)
        var currentState = PullReviewSyncState(threads = listOf(unresolvedThread))
        source.resolveResult = { Result.failure(IllegalStateException("resolve failed")) }

        val failedResolve = executeThreadResolution(
            threadId = unresolvedThread.id,
            currentState = { currentState },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertTrue(failedResolve.started)
        assertEquals(ReviewThreadResolutionAction.RESOLVE, failedResolve.resolutionAction)
        assertNotNull(failedResolve.error)
        assertNull(failedResolve.isResolved)
        assertNull(failedResolve.refreshedState)
        assertFalse(failedResolve.refreshWasLatest)
        assertEquals(0, source.fetchCalls, "Failed mutation must not trigger a refresh")
        assertEquals(currentState, failedResolve.resolveState(currentState))

        val resolvedThread = unresolvedThread.copy(isResolved = true, viewerCanResolve = false, viewerCanUnresolve = true)
        currentState = PullReviewSyncState(threads = listOf(resolvedThread))
        source.unresolveResult = { Result.failure(IllegalStateException("unresolve failed")) }
        val failedUnresolve = executeThreadResolution(
            threadId = resolvedThread.id,
            currentState = { currentState },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertTrue(failedUnresolve.started)
        assertEquals(ReviewThreadResolutionAction.UNRESOLVE, failedUnresolve.resolutionAction)
        assertNotNull(failedUnresolve.error)
        assertNull(failedUnresolve.isResolved)
        assertEquals(1, source.unresolveCalls)
        assertTrue(failedUnresolve.resolveState(currentState).threads.single().isResolved)

        source.unresolveCalls = 0
        source.unresolveResult = { threadId -> Result.success(PullReviewThreadResolution(threadId, isResolved = false)) }
        source.fetchSync = {
            Result.success(PullReviewSyncState(threads = listOf(resolvedThread.copy(isResolved = false))))
        }
        val unresolved = executeThreadResolution(
            threadId = resolvedThread.id,
            currentState = { currentState },
            pendingLocalReplies = emptyMap(),
            canManageThreads = true,
            source = source,
            session = session
        )
        assertTrue(unresolved.started)
        assertEquals(ReviewThreadResolutionAction.UNRESOLVE, unresolved.resolutionAction)
        assertEquals(false, unresolved.isResolved)
        assertTrue(unresolved.refreshWasLatest)
        assertEquals(1, source.unresolveCalls)
        assertFalse(unresolved.resolveState(currentState).threads.single().isResolved)
    }

    @Test
    fun supersededResolutionRefreshPreservesConcurrentMarkViewedAndResolution() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val unresolvedThread = thread(canResolve = true)
        val refreshGate = CompletableDeferred<Result<PullReviewSyncState>>()
        source.resolveResult = { threadId -> Result.success(PullReviewThreadResolution(threadId, isResolved = true)) }
        source.fetchSync = { refreshGate.await() }
        var currentState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED),
            threads = listOf(unresolvedThread)
        )
        val resolveJob = async {
            executeThreadResolution(
                threadId = unresolvedThread.id,
                currentState = { currentState },
                pendingLocalReplies = emptyMap(),
                canManageThreads = true,
                source = source,
                session = session
            )
        }
        runCurrent()
        currentState = currentState.copy(viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED))
        session.markLocalMutation()
        refreshGate.complete(
            Result.success(PullReviewSyncState(threads = listOf(unresolvedThread.copy(isResolved = false))))
        )
        val outcome = resolveJob.await()

        assertTrue(outcome.started)
        assertTrue(outcome.isResolved == true)
        assertFalse(outcome.refreshWasLatest)
        assertNull(outcome.refreshedState)
        val merged = outcome.resolveState(currentState)
        assertTrue(merged.threads.single().isResolved)
        assertEquals(FileViewedState.VIEWED, merged.viewedStates["src/A.kt"])
    }

    @Test
    fun mergeRefreshWithLocalRepliesHandlesBlankAndMissingThreadReplies() {
        val state = PullReviewSyncState(threads = listOf(thread()))

        val blank = mergeReviewSyncRefreshWithLocalReplies(
            refreshed = state,
            pendingLocalReplies = mapOf("PRRT_1" to listOf(comment("")))
        )
        assertEquals(state, blank.state)
        assertTrue(blank.pendingLocalReplies.isEmpty())

        val missingReply = comment("c9", body = "Orphan reply")
        val missing = mergeReviewSyncRefreshWithLocalReplies(
            refreshed = state,
            pendingLocalReplies = mapOf("PRRT_missing" to listOf(missingReply))
        )
        assertEquals(state, missing.state)
        assertEquals(listOf("c9"), missing.pendingLocalReplies["PRRT_missing"]?.map { it.id })
    }

    @Test
    fun supersededRefreshCoordinatorClearsItsOwnBusyWithoutClearingNewerRequest() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val activeHistory = mutableListOf<Int>()
        val coordinator = ReviewSyncRefreshCoordinator(session, source) { activeHistory += it }
        val firstGate = CompletableDeferred<Result<PullReviewSyncState>>()
        val secondGate = CompletableDeferred<Result<PullReviewSyncState>>()
        val optimistic = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("local")))))
        val freshState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("fresh")))))
        val staleState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("stale")))))
        var call = 0
        source.fetchSync = {
            call++
            if (call == 1) firstGate.await() else secondGate.await()
        }

        val firstJob = async { coordinator.run({ optimistic }, { emptyMap() }, forceRefresh = true) }
        runCurrent()
        assertTrue(coordinator.isBusy)
        assertEquals(1, coordinator.activeRequests)

        val secondJob = async { coordinator.run({ optimistic }, { emptyMap() }, forceRefresh = true) }
        runCurrent()
        assertTrue(coordinator.isBusy)
        assertEquals(2, coordinator.activeRequests)

        secondGate.complete(Result.success(freshState))
        val freshOutcome = secondJob.await()
        assertTrue(freshOutcome.wasLatest)
        assertEquals(freshState, freshOutcome.state)
        assertTrue(coordinator.isBusy, "Older in-flight request still owns a busy count")
        assertEquals(1, coordinator.activeRequests)

        firstGate.complete(Result.success(staleState))
        val staleOutcome = firstJob.await()
        assertFalse(staleOutcome.wasLatest)
        assertEquals(optimistic, staleOutcome.state)
        assertFalse(coordinator.isBusy, "Superseded completion must clear its busy count")
        assertEquals(0, coordinator.activeRequests)
        assertEquals(listOf(1, 2, 1, 0), activeHistory)
    }

    @Test
    fun markViewedRightAfterSubmittedReviewRecoversNewestSnapshotAndClearsBusy() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        val draftComment = comment("draft", body = "Pending draft", isPending = true)
        val preReviewState = PullReviewSyncState(
            pendingReview = PendingPullReview(id = "PRR_pending", comments = listOf(draftComment)),
            threads = emptyList()
        )
        val publishedThread = thread(comments = listOf(comment("published", body = "Published thread")))
        val publishedState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED),
            pendingReview = null,
            threads = listOf(publishedThread)
        )
        val submitReviewRefreshGate = CompletableDeferred<Result<PullReviewSyncState>>()
        var call = 0
        source.fetchSync = {
            call++
            if (call == 1) submitReviewRefreshGate.await() else Result.success(publishedState)
        }
        var localState = preReviewState
        val submitReviewRefresh = async {
            coordinator.run({ localState }, { emptyMap() }, forceRefresh = true)
        }
        runCurrent()

        // Mark Viewed while submit-review refresh is in flight: supersedes it, then triggers its own
        // guarded refresh after the mutation succeeds.
        assertTrue(source.setFileViewed("PR_1", "src/A.kt", viewed = true).isSuccess)
        session.markLocalMutation()
        localState = localState.copy(viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED))
        val viewedRefresh = coordinator.run({ localState }, { emptyMap() }, forceRefresh = true)
        assertTrue(viewedRefresh.wasLatest)
        localState = viewedRefresh.state
        assertEquals(publishedState, localState)
        assertNull(localState.pendingReview)
        assertEquals(listOf("PRRT_1"), localState.threads.map { it.id })

        // The delayed submit-review snapshot resolves stale and must be dropped.
        submitReviewRefreshGate.complete(Result.success(preReviewState))
        val submitOutcome = submitReviewRefresh.await()
        assertFalse(submitOutcome.wasLatest)
        assertEquals(publishedState, localState)
        assertFalse(coordinator.isBusy)
        assertEquals(0, coordinator.activeRequests)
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

        val missingThreadState = PullReviewSyncState(threads = listOf(threadB))
        assertFalse(
            isReplyComposerVisible(open, missingThreadState, canManageThreads = true, currentFilename = "src/A.kt")
        )
        assertEquals(
            ReviewThreadReplyState(),
            reconcileThreadReplyState(open, missingThreadState, canManageThreads = true, currentFilename = "src/A.kt"),
            "A thread removed from sync state must close the composer"
        )

        val submitting = open.beginSubmit()
        assertEquals(
            submitting,
            reconcileThreadReplyState(submitting, state, canManageThreads = true, currentFilename = "src/B.kt"),
            "An in-flight reply cannot be cancelled by a page switch"
        )
    }

    @Test
    fun failedReplyRefreshWithNewerLiveStateMergesDeltaInsteadOfRestoringStaleSnapshot() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val original = thread(comments = listOf(comment("c1")))
        val pendingReply = comment("c2", body = "Reply", isPending = true)
        val refreshGate = CompletableDeferred<Result<PullReviewSyncState>>()
        source.replyResult = { _, _ -> Result.success(pendingReply) }
        source.fetchSync = { refreshGate.await() }
        var liveState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED),
            threads = listOf(original)
        )
        val replyJob = async {
            executeThreadReply(
                thread = original,
                replyState = ReviewThreadReplyState().open(original.id).updateBody("Reply"),
                currentState = { liveState },
                pendingLocalReplies = emptyMap(),
                canManageThreads = true,
                source = source,
                session = session
            )
        }
        runCurrent()
        // A newer live state change that did not bump the session token.
        liveState = liveState.copy(viewedStates = mapOf("src/A.kt" to FileViewedState.DISMISSED))
        refreshGate.complete(Result.failure(IllegalStateException("refresh failed")))
        val outcome = replyJob.await()

        assertTrue(outcome.posted)
        assertNotNull(outcome.refreshError)
        assertTrue(outcome.refreshWasLatest)
        assertNull(outcome.refreshedState, "Failed refresh must not be exposed as refreshedState")
        val resolved = outcome.resolveState(liveState)
        assertEquals(FileViewedState.DISMISSED, resolved.viewedStates["src/A.kt"])
        assertEquals(listOf("c1", "c2"), resolved.threads.single().comments.map { it.id })
        assertTrue(resolved.threads.single().comments.last().isPending)
    }

    @Test
    fun failedResolutionRefreshWithNewerLiveStateMergesDeltaInsteadOfRestoringStaleSnapshot() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val unresolvedThread = thread(canResolve = true)
        val refreshGate = CompletableDeferred<Result<PullReviewSyncState>>()
        source.resolveResult = { threadId -> Result.success(PullReviewThreadResolution(threadId, isResolved = true)) }
        source.fetchSync = { refreshGate.await() }
        var liveState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED),
            threads = listOf(unresolvedThread)
        )
        val resolveJob = async {
            executeThreadResolution(
                threadId = unresolvedThread.id,
                currentState = { liveState },
                pendingLocalReplies = emptyMap(),
                canManageThreads = true,
                source = source,
                session = session
            )
        }
        runCurrent()
        liveState = liveState.copy(viewedStates = mapOf("src/A.kt" to FileViewedState.DISMISSED))
        refreshGate.complete(Result.failure(IllegalStateException("refresh failed")))
        val outcome = resolveJob.await()

        assertTrue(outcome.started)
        assertTrue(outcome.refreshWasLatest)
        assertNotNull(outcome.refreshError)
        assertNull(outcome.refreshedState, "Failed refresh must not be exposed as refreshedState")
        val resolved = outcome.resolveState(liveState)
        assertEquals(FileViewedState.DISMISSED, resolved.viewedStates["src/A.kt"])
        assertTrue(resolved.threads.single().isResolved)
    }

    @Test
    fun markViewedSuccessRunsGuardedReplacementRefreshAndAppliesSnapshot() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val activeHistory = mutableListOf<Int>()
        val coordinator = ReviewSyncRefreshCoordinator(session, source) { activeHistory += it }
        val fresh = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED),
            threads = listOf(thread())
        )
        val fetchFlags = mutableListOf<Boolean>()
        source.fetchSync = { force ->
            fetchFlags += force
            Result.success(fresh)
        }
        var liveState = PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED))
        val change = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = true, session = session)
        liveState = change.optimisticState
        val published = mutableListOf<PullReviewSyncState>()

        val result = executeFileViewedMutation(
            pullRequestId = "PR_1",
            change = change,
            currentState = { liveState },
            pendingLocalReplies = { emptyMap() },
            applyState = { liveState = it },
            publishState = { published += it },
            source = source,
            session = session,
            coordinator = coordinator,
            onViewedError = { error("unexpected viewed error") },
            onSyncError = { error("unexpected sync error") }
        )

        assertTrue(result.succeeded)
        assertTrue(result.refreshApplied)
        assertNull(result.refreshError)
        assertEquals(1, source.setViewedCalls)
        assertEquals(listOf(true), fetchFlags)
        assertEquals(fresh, liveState)
        assertEquals(listOf(fresh), published)
        assertEquals(0, coordinator.activeRequests)
        assertEquals(listOf(1, 0), activeHistory)
    }

    @Test
    fun markViewedFailureRevertsMatchingOptimisticStateAndRecoversDroppedPostSubmitSnapshot() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val activeHistory = mutableListOf<Int>()
        val coordinator = ReviewSyncRefreshCoordinator(session, source) { activeHistory += it }
        val thread = thread(comments = listOf(comment("c1")))
        val pendingReply = comment("c2", body = "Just posted", isPending = true)
        val pendingReview = PendingPullReview(id = "PRR_pending", comments = emptyList())
        val initial = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED),
            pendingReview = pendingReview.copy(comments = listOf(pendingReply)),
            threads = listOf(thread.copy(comments = listOf(comment("c1"), pendingReply)))
        )
        val recoveryServer = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED),
            pendingReview = pendingReview,
            threads = listOf(thread, thread(id = "PRRT_new", comments = listOf(comment("new"))))
        )
        var liveState = initial
        val pendingMap = mapOf("PRRT_1" to listOf(pendingReply))
        val published = mutableListOf<PullReviewSyncState>()
        val viewedErrors = mutableListOf<Throwable>()
        var staleParentToken: Int? = null
        source.setViewedResult = { _, _, _ ->
            staleParentToken = session.beginRefresh()
            Result.failure(IllegalStateException("HTTP 403"))
        }
        source.fetchSync = { force ->
            assertTrue(force)
            Result.success(recoveryServer)
        }

        val change = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = true, session = session)
        liveState = change.optimisticState
        assertEquals(FileViewedState.VIEWED, liveState.viewedStates["src/A.kt"])

        val result = executeFileViewedMutation(
            pullRequestId = "PR_1",
            change = change,
            currentState = { liveState },
            pendingLocalReplies = { pendingMap },
            applyState = { liveState = it },
            publishState = { published += it },
            source = source,
            session = session,
            coordinator = coordinator,
            onViewedError = { viewedErrors += it },
            onSyncError = { error("unexpected sync error") }
        )

        assertFalse(result.succeeded)
        assertTrue(result.refreshApplied)
        assertNotNull(result.error)
        assertEquals("HTTP 403", result.error.message)
        assertEquals(1, viewedErrors.size)
        assertEquals(1, source.fetchCalls)
        assertNotNull(staleParentToken)
        assertFalse(session.isLatest(staleParentToken), "Failure revert must invalidate older refreshes")
        assertEquals(2, published.size)
        assertEquals(FileViewedState.UNVIEWED, published.first().viewedStates["src/A.kt"])
        assertEquals(listOf("c1", "c2"), published.first().threads.first().comments.map { it.id })
        val recovered = published.last()
        assertEquals(listOf("PRRT_1", "PRRT_new"), recovered.threads.map { it.id })
        assertEquals(listOf("c1", "c2"), recovered.threads.first().comments.map { it.id })
        assertEquals(listOf("c2"), recovered.pendingReview?.comments?.map { it.id })
        assertEquals(recovered, liveState)
        assertEquals(listOf("c2"), pendingMap["PRRT_1"]?.map { it.id })
        assertEquals(listOf(1, 0), activeHistory)
    }

    @Test
    fun markViewedFailureDoesNotClobberNewerLiveViewedState() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var liveState = PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED))
        val published = mutableListOf<PullReviewSyncState>()
        val syncErrors = mutableListOf<Throwable>()
        source.setViewedResult = { _, _, _ ->
            liveState = liveState.copy(viewedStates = mapOf("src/A.kt" to FileViewedState.DISMISSED))
            Result.failure(IllegalStateException("403"))
        }
        source.fetchSync = { Result.failure(IllegalStateException("recovery offline")) }

        val change = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = true, session = session)
        liveState = change.optimisticState
        val result = executeFileViewedMutation(
            pullRequestId = "PR_1",
            change = change,
            currentState = { liveState },
            pendingLocalReplies = { emptyMap() },
            applyState = { liveState = it },
            publishState = { published += it },
            source = source,
            session = session,
            coordinator = coordinator,
            onViewedError = {},
            onSyncError = { syncErrors += it }
        )

        assertFalse(result.succeeded)
        assertFalse(result.refreshApplied)
        assertNotNull(result.refreshError)
        assertEquals(1, source.fetchCalls, "Recovery refresh must still run after skipped revert")
        assertEquals(1, syncErrors.size)
        assertTrue(published.isEmpty(), "Skipped revert must not publish a stale state")
        assertEquals(FileViewedState.DISMISSED, liveState.viewedStates["src/A.kt"])
    }

    @Test
    fun coordinatorClearsBusyWhenFetchThrowsOrIsCancelled() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val history = mutableListOf<Int>()
        val coordinator = ReviewSyncRefreshCoordinator(session, source) { history += it }

        source.fetchSync = { throw IllegalStateException("fetch boom") }
        assertFailsWith<IllegalStateException> {
            coordinator.run({ PullReviewSyncState() }, { emptyMap() }, forceRefresh = true)
        }
        assertFalse(coordinator.isBusy)
        assertEquals(0, coordinator.activeRequests)
        assertEquals(listOf(1, 0), history)

        val gate = CompletableDeferred<Result<PullReviewSyncState>>()
        source.fetchSync = { gate.await() }
        val job = launch {
            coordinator.run({ PullReviewSyncState() }, { emptyMap() }, forceRefresh = true)
        }
        runCurrent()
        assertTrue(coordinator.isBusy)
        assertEquals(1, coordinator.activeRequests)
        job.cancelAndJoin()
        assertFalse(coordinator.isBusy)
        assertEquals(0, coordinator.activeRequests)
        assertEquals(listOf(1, 0, 1, 0), history)
    }

    @Test
    fun threadReplySubmissionControllerClaimsSynchronouslyBeforeGatedNetwork() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val targetThread = thread(canReply = true)
        val refreshedComment = comment("c2", body = "Reply body", isPending = true)
        var replyUi = ThreadReplyUiState().open(targetThread.id).updateBody("Reply body")
        var actionBusy = false
        val mutationGate = ReviewMutationGate { actionBusy = it }
        var liveState = PullReviewSyncState(threads = listOf(targetThread))
        var pending: Map<String, List<PullReviewComment>> = emptyMap()
        val messages = mutableListOf<String>()
        val posted = mutableListOf<ThreadReplyOutcome>()
        val gate = CompletableDeferred<Result<PullReviewComment>>()
        var observedSubmittingInsideNetwork = false
        var observedBusyInsideNetwork = false
        source.replyResult = { _, _ ->
            observedSubmittingInsideNetwork = replyUi.isSubmitting && replyUi.busyThreadId == targetThread.id
            observedBusyInsideNetwork = actionBusy
            gate.await()
        }
        source.fetchSync = {
            Result.success(
                PullReviewSyncState(
                    threads = listOf(
                        targetThread.copy(comments = targetThread.comments + refreshedComment)
                    )
                )
            )
        }
        val controller = ThreadReplySubmissionController(
            source = source,
            session = session,
            gate = mutationGate,
            canManageThreads = { true },
            currentState = { liveState },
            pendingLocalReplies = { pending },
            getReplyUi = { replyUi },
            setReplyUi = { replyUi = it },
            errorMessage = { it.message ?: "reply failed" },
            syncErrorMessage = { it.message ?: "sync failed" },
            interruptedMessage = "interrupted",
            onPosted = { outcome ->
                posted += outcome
                liveState = outcome.resolveState(liveState)
                pending = outcome.pendingLocalReplies
            },
            onPostedMessage = { messages += "posted" },
            onReplyError = { messages += it },
            onSyncError = { messages += it }
        )

        val claim = assertNotNull(controller.claim(targetThread))
        assertTrue(claim.replyState.isSubmitting)
        assertTrue(replyUi.isSubmitting, "Submit must be claimed synchronously before network launch")
        assertEquals(targetThread.id, replyUi.busyThreadId)
        assertTrue(actionBusy)

        val job = launch { controller.execute(targetThread, claim) }
        runCurrent()
        assertEquals(1, source.replyCalls)
        assertTrue(observedSubmittingInsideNetwork, "Network started before reply submitting state")
        assertTrue(observedBusyInsideNetwork, "Network started before action busy state")
        assertTrue(replyUi.isSubmitting)
        assertTrue(actionBusy)
        assertEquals(0, source.fetchCalls, "Refresh must wait for reply response")

        gate.complete(Result.success(refreshedComment))
        job.join()
        assertFalse(replyUi.isSubmitting)
        assertNull(replyUi.busyThreadId)
        assertFalse(actionBusy)
        assertNull(replyUi.replyState.threadId)
        assertEquals(1, posted.size)
        assertTrue(posted.single().posted)
        assertTrue(messages.contains("posted"))
        assertEquals(listOf("c1", "c2"), liveState.threads.single().comments.map { it.id })
        assertTrue(pending.isEmpty(), "Confirmed reply must leave local retention")
    }

    @Test
    fun threadReplySubmissionControllerClearsBusyAndSurfacesErrorOnException() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val targetThread = thread(canReply = true)
        var replyUi = ThreadReplyUiState().open(targetThread.id).updateBody("Reply body")
        var actionBusy = false
        val mutationGate = ReviewMutationGate { actionBusy = it }
        val messages = mutableListOf<String>()
        source.replyResult = { _, _ -> throw IllegalStateException("network boom") }
        val controller = ThreadReplySubmissionController(
            source = source,
            session = session,
            gate = mutationGate,
            canManageThreads = { true },
            currentState = { PullReviewSyncState(threads = listOf(targetThread)) },
            pendingLocalReplies = { emptyMap() },
            getReplyUi = { replyUi },
            setReplyUi = { replyUi = it },
            errorMessage = { it.message ?: "reply failed" },
            syncErrorMessage = { it.message ?: "sync failed" },
            interruptedMessage = "interrupted",
            onPosted = { error("must not post") },
            onPostedMessage = { error("must not post") },
            onReplyError = { messages += it },
            onSyncError = { messages += it }
        )

        val claim = assertNotNull(controller.claim(targetThread))
        controller.execute(targetThread, claim)

        assertFalse(replyUi.isSubmitting)
        assertNull(replyUi.busyThreadId)
        assertFalse(actionBusy)
        assertEquals(targetThread.id, replyUi.replyState.threadId)
        assertEquals("Reply body", replyUi.replyState.body)
        assertEquals("network boom", replyUi.replyState.errorMessage)
        assertTrue(replyUi.replyState.canSubmit)
        assertEquals(listOf("network boom"), messages)
        assertEquals(0, source.fetchCalls)
    }

    @Test
    fun threadReplySubmissionControllerClearsBusyWhenCancelled() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val targetThread = thread(canReply = true)
        var replyUi = ThreadReplyUiState().open(targetThread.id).updateBody("Reply body")
        var actionBusy = false
        val mutationGate = ReviewMutationGate { actionBusy = it }
        val gate = CompletableDeferred<Result<PullReviewComment>>()
        source.replyResult = { _, _ -> gate.await() }
        val cancelMessages = mutableListOf<String>()
        val controller = ThreadReplySubmissionController(
            source = source,
            session = session,
            gate = mutationGate,
            canManageThreads = { true },
            currentState = { PullReviewSyncState(threads = listOf(targetThread)) },
            pendingLocalReplies = { emptyMap() },
            getReplyUi = { replyUi },
            setReplyUi = { replyUi = it },
            errorMessage = { it.message ?: "reply failed" },
            syncErrorMessage = { it.message ?: "sync failed" },
            interruptedMessage = "interrupted",
            onPosted = { error("must not post") },
            onPostedMessage = { error("must not post") },
            onReplyError = { cancelMessages += it },
            onSyncError = { cancelMessages += it }
        )

        val claim = assertNotNull(controller.claim(targetThread))
        val job = launch { controller.execute(targetThread, claim) }
        runCurrent()
        assertTrue(replyUi.isSubmitting)
        assertTrue(actionBusy)
        job.cancelAndJoin()
        assertFalse(replyUi.isSubmitting)
        assertNull(replyUi.busyThreadId)
        assertFalse(actionBusy)
        assertEquals("Reply body", replyUi.replyState.body)
        assertEquals(
            "interrupted",
            replyUi.replyState.errorMessage,
            "Cancellation must surface the interrupted message instead of a generic failure"
        )
        assertTrue(cancelMessages.isEmpty(), "Cancellation must not report a network error")
    }

    @Test
    fun reviewModeCanDismissRequiresNoInFlightMutations() {
        val idle = ThreadReplyUiState()
        assertTrue(reviewModeCanDismiss(false, null, idle))
        assertFalse(reviewModeCanDismiss(true, null, idle))
        assertFalse(reviewModeCanDismiss(false, "PRRT_1", idle))
        assertFalse(
            reviewModeCanDismiss(false, null, idle.copy(busyThreadId = "PRRT_1", isSubmitting = false))
        )
        val submitting = assertNotNull(
            idle.open("PRRT_1").updateBody("Draft").startSubmit(thread(canReply = true), canManageThreads = true)
        )
        assertFalse(reviewModeCanDismiss(false, null, submitting))
        assertTrue(reviewModeCanDismiss(false, null, idle))
    }

    @Test
    fun parentEchoRetainsPendingReplyUntilServerSnapshotObservesIt() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val targetThread = thread(comments = listOf(comment("c1")))
        val pendingReply = comment("c2", body = "Just posted", isPending = true)
        var pendingMap: Map<String, List<PullReviewComment>> = mapOf("PRRT_1" to listOf(pendingReply))
        var localState = PullReviewSyncState(threads = listOf(targetThread))
        var lastPublished: PullReviewSyncState? = null
        var parentSyncState: PullReviewSyncState? = null

        fun publish(state: PullReviewSyncState) {
            lastPublished = state
            parentSyncState = state
        }

        suspend fun runServerRefresh(server: PullReviewSyncState) {
            source.fetchSync = { Result.success(server) }
            val outcome = refreshReviewSyncState(session, localState, pendingMap, source, forceRefresh = true)
            assertTrue(outcome.wasLatest)
            localState = outcome.state
            pendingMap = outcome.pendingLocalReplies
            publish(localState)
            // First parent update is the echo of our publish: must not prune retention.
            assertNull(
                applyParentSyncState(
                    incoming = parentSyncState ?: error("parent state missing"),
                    pendingLocalReplies = pendingMap,
                    lastPublishedState = lastPublished
                )
            )
        }

        // Two refresh + parent echo cycles where the server snapshot still omits the reply.
        val omittedSnapshot = PullReviewSyncState(threads = listOf(targetThread))
        runServerRefresh(omittedSnapshot)
        assertEquals(listOf("c2"), pendingMap["PRRT_1"]?.map { it.id })
        assertEquals(listOf("c1", "c2"), localState.threads.single().comments.map { it.id })

        runServerRefresh(omittedSnapshot.copy(threads = listOf(targetThread.copy(isResolved = true))))
        assertEquals(listOf("c2"), pendingMap["PRRT_1"]?.map { it.id })
        assertTrue(localState.threads.single().isResolved)
        assertEquals(listOf("c1", "c2"), localState.threads.single().comments.map { it.id })

        // A parent-owned raw snapshot (different reference) that omits the reply reattaches it.
        val rawParentSnapshot = PullReviewSyncState(
            threads = listOf(targetThread.copy(isResolved = true))
        )
        val appliedRaw = assertNotNull(
            applyParentSyncState(rawParentSnapshot, pendingMap, lastPublished)
        )
        assertTrue(appliedRaw.shouldPublish)
        assertEquals(listOf("c1", "c2"), appliedRaw.localState.threads.single().comments.map { it.id })
        assertEquals(listOf("c2"), appliedRaw.pendingLocalReplies["PRRT_1"]?.map { it.id })

        // Eventually the server snapshot includes the reply: retention is pruned.
        val confirmedServer = PullReviewSyncState(
            threads = listOf(
                targetThread.copy(
                    isResolved = true,
                    comments = listOf(comment("c1"), pendingReply)
                )
            )
        )
        val mergedFinal = mergeReviewSyncRefreshWithLocalReplies(confirmedServer, pendingMap)
        assertTrue(mergedFinal.pendingLocalReplies.isEmpty())
        val appliedFinal = assertNotNull(
            applyParentSyncState(confirmedServer, mergedFinal.pendingLocalReplies, lastPublished)
        )
        assertFalse(appliedFinal.shouldPublish)
        assertTrue(appliedFinal.pendingLocalReplies.isEmpty())
        assertEquals(listOf("c1", "c2"), appliedFinal.localState.threads.single().comments.map { it.id })
    }

    @Test
    fun pendingReviewSubmitAndDiscardDropPendingRepliesBeforeFollowUpRefresh() = runTest {
        val pendingReply = comment("pending-reply", body = "Draft reply", isPending = true)
        val publishedReply = comment("published-reply", body = "Posted reply", isPending = false)
        val truncatedSnapshot = PullReviewSyncState(
            threads = listOf(
                thread("PRRT_1", comments = listOf(comment("c1"))),
                thread("PRRT_2", comments = listOf(comment("c2")))
            )
        )

        suspend fun runMutationExpectingDrop() {
            val session = ReviewSyncSession()
            val source = FakePullReviewActionsSource()
            source.fetchSync = { Result.success(truncatedSnapshot) }
            val coordinator = ReviewSyncRefreshCoordinator(session, source)
            var localState = PullReviewSyncState(
                pendingReview = PendingPullReview(
                    id = "PRR_pending",
                    viewerCanUpdate = true,
                    viewerCanDelete = true,
                    comments = listOf(pendingReply)
                ),
                threads = listOf(
                    thread("PRRT_1", comments = listOf(comment("c1"), pendingReply)),
                    thread("PRRT_2", comments = listOf(comment("c2")))
                )
            )
            var pendingMap: Map<String, List<PullReviewComment>> = mapOf(
                "PRRT_1" to listOf(pendingReply),
                "PRRT_2" to listOf(publishedReply)
            )
            val controller = ReviewMutationRefreshController(
                coordinator = coordinator,
                gate = ReviewMutationGate {},
                currentState = { localState },
                pendingLocalReplies = { pendingMap },
                applyOutcome = { outcome ->
                    assertNull(outcome.error)
                    localState = outcome.state
                    pendingMap = outcome.pendingLocalReplies
                },
                applyPendingLocalReplies = { pendingMap = it }
            )
            val job = assertNotNull(
                controller.launch(
                    scope = this,
                    mutation = { Result.success(Unit) },
                    onSuccess = { pendingMap = dropPendingLocalReplies(pendingMap) },
                    onFailure = { error("mutation must not fail") }
                )
            )
            job.join()

            val droppedThread = localState.threads.first { it.id == "PRRT_1" }
            assertEquals(
                listOf("c1"),
                droppedThread.comments.map { it.id },
                "Pending reply must not be re-attached after submit/discard"
            )
            val publishedThread = localState.threads.first { it.id == "PRRT_2" }
            assertEquals(listOf("c2", "published-reply"), publishedThread.comments.map { it.id })
            assertNull(localState.pendingReview)
            assertEquals(listOf("published-reply"), pendingMap["PRRT_2"]?.map { it.id })
            assertNull(pendingMap["PRRT_1"])
        }

        runMutationExpectingDrop() // submit review
        runMutationExpectingDrop() // discard pending review
    }

    @Test
    fun editedPendingReplyBodyUpdatesRetentionBeforeFollowUpRefresh() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val pendingReply = comment("pending-reply", body = "Before edit", isPending = true)
        val truncatedSnapshot = PullReviewSyncState(
            threads = listOf(thread("PRRT_1", comments = listOf(comment("c1"))))
        )
        source.fetchSync = { Result.success(truncatedSnapshot) }
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var localState = PullReviewSyncState(
            pendingReview = PendingPullReview(
                id = "PRR_pending",
                viewerCanUpdate = true,
                comments = listOf(pendingReply)
            ),
            threads = listOf(thread("PRRT_1", comments = listOf(comment("c1"), pendingReply)))
        )
        var pendingMap: Map<String, List<PullReviewComment>> =
            mapOf("PRRT_1" to listOf(pendingReply))
        val controller = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = ReviewMutationGate {},
            currentState = { localState },
            pendingLocalReplies = { pendingMap },
            applyOutcome = { outcome ->
                assertNull(outcome.error)
                localState = outcome.state
                pendingMap = outcome.pendingLocalReplies
            },
            applyPendingLocalReplies = { pendingMap = it }
        )
        val job = assertNotNull(
            controller.launch(
                scope = this,
                mutation = { Result.success(Unit) },
                onSuccess = {
                    pendingMap = updatePendingLocalReplyBody(
                        pendingMap,
                        pendingReply.id,
                        "After edit"
                    )
                },
                onFailure = { error("mutation must not fail") }
            )
        )
        job.join()

        val reattached = localState.threads.single().comments.first { it.id == pendingReply.id }
        assertEquals("After edit", reattached.body)
        assertEquals("After edit", pendingMap.getValue("PRRT_1").single().body)
    }

    @Test
    fun reviewMutationFollowUpRefreshBlocksDismissUntilAppliedAndClearsBusy() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val activeHistory = mutableListOf<Int>()
        val coordinator = ReviewSyncRefreshCoordinator(session, source) { activeHistory += it }
        val refreshGate = CompletableDeferred<Result<PullReviewSyncState>>()
        source.fetchSync = { refreshGate.await() }
        val fresh = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED),
            pendingReview = null,
            threads = listOf(thread(comments = listOf(comment("published"))))
        )
        val preState = PullReviewSyncState(
            pendingReview = PendingPullReview(
                id = "PRR_pending",
                comments = listOf(comment("draft", isPending = true))
            ),
            threads = emptyList()
        )
        var localState = preState
        var parentState: PullReviewSyncState? = null
        var actionBusy = false
        val mutationGate = ReviewMutationGate { actionBusy = it }
        val events = mutableListOf<String>()
        var afterRefreshCount = 0
        val controller = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = mutationGate,
            currentState = { localState },
            pendingLocalReplies = { emptyMap() },
            applyOutcome = { outcome ->
                assertNull(outcome.error)
                localState = outcome.state
                parentState = outcome.state
            }
        )

        val job = assertNotNull(
            controller.launch(
                scope = this,
                mutation = { Result.success(Unit) },
                onSuccess = { events += "submitted" },
                onFailure = { error("mutation must not fail") },
                onAfterRefresh = {
                    afterRefreshCount += 1
                    events += "detail-reload"
                }
            )
        )

        // Busy is claimed synchronously before the coroutine starts.
        assertTrue(actionBusy)
        assertTrue(controller.isBusy)
        assertFalse(reviewModeCanDismiss(actionBusy, null, ThreadReplyUiState()))
        runCurrent()
        assertEquals(listOf("submitted"), events)
        assertEquals(1, coordinator.activeRequests)
        assertTrue(actionBusy)
        assertFalse(
            reviewModeCanDismiss(actionBusy, null, ThreadReplyUiState()),
            "Dismiss must stay blocked while the follow-up refresh carries the mutation result"
        )
        assertNull(parentState)
        assertEquals(0, afterRefreshCount)

        refreshGate.complete(Result.success(fresh))
        job.join()
        assertEquals(fresh, localState)
        assertEquals(fresh, parentState, "Parent must receive the post-mutation refresh snapshot")
        assertEquals(1, afterRefreshCount)
        assertEquals(listOf("submitted", "detail-reload"), events)
        assertFalse(actionBusy)
        assertFalse(controller.isBusy)
        assertTrue(reviewModeCanDismiss(actionBusy, null, ThreadReplyUiState()))
        assertEquals(0, coordinator.activeRequests)
        assertEquals(listOf(1, 0), activeHistory)
    }

    @Test
    fun supersededPendingMutationRefreshClearsBusyAndKeepsNewerParentState() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val activeHistory = mutableListOf<Int>()
        val coordinator = ReviewSyncRefreshCoordinator(session, source) { activeHistory += it }
        val firstGate = CompletableDeferred<Result<PullReviewSyncState>>()
        val staleState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("stale")))))
        val newerState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("fresh")))))
        var calls = 0
        source.fetchSync = {
            calls++
            if (calls == 1) firstGate.await() else Result.success(newerState)
        }
        var localState = PullReviewSyncState(threads = listOf(thread(comments = listOf(comment("old")))))
        var parentState: PullReviewSyncState? = null
        var actionBusy = false
        val mutationGate = ReviewMutationGate { actionBusy = it }
        val applied = mutableListOf<PullReviewSyncState>()
        val deleted = mutableListOf<String>()
        var afterRefresh = 0
        val controller = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = mutationGate,
            currentState = { localState },
            pendingLocalReplies = { emptyMap() },
            applyOutcome = { outcome -> applied += outcome.state }
        )

        val job = assertNotNull(
            controller.launch(
                scope = this,
                mutation = { Result.success("deleted-comment") },
                onSuccess = { value ->
                    deleted += value
                    localState = localState.copy(threads = listOf(thread(comments = listOf(comment("old")))))
                },
                onFailure = { error("pending delete must succeed") },
                onAfterRefresh = { afterRefresh += 1 }
            )
        )
        runCurrent()
        assertEquals(1, coordinator.activeRequests)
        assertTrue(actionBusy)
        assertEquals(listOf("deleted-comment"), deleted)

        // A newer parent refresh supersedes the pending mutation's follow-up refresh.
        val newerJob = async { coordinator.run({ localState }, { emptyMap() }, forceRefresh = true) }
        runCurrent()
        val newerOutcome = newerJob.await()
        assertTrue(newerOutcome.wasLatest)
        localState = newerOutcome.state
        parentState = newerOutcome.state
        assertEquals(1, coordinator.activeRequests)

        firstGate.complete(Result.success(staleState))
        job.join()

        assertTrue(applied.isEmpty(), "Superseded stale refresh must not be applied")
        assertEquals(newerState, parentState)
        assertFalse(actionBusy)
        assertFalse(controller.isBusy)
        assertEquals(1, afterRefresh)
        assertTrue(reviewModeCanDismiss(actionBusy, null, ThreadReplyUiState()))
        assertEquals(0, coordinator.activeRequests)
        assertEquals(listOf(1, 2, 1, 0), activeHistory)
    }

    @Test
    fun reviewMutationFailureAndCancellationClearBusyWithoutStuckState() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var actionBusy = false
        val mutationGate = ReviewMutationGate { actionBusy = it }
        val errors = mutableListOf<Throwable>()
        var afterRefresh = 0
        val controller = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = mutationGate,
            currentState = { PullReviewSyncState() },
            pendingLocalReplies = { emptyMap() },
            applyOutcome = { error("no refresh outcome expected") }
        )

        val failed = assertNotNull(
            controller.launch<Unit>(
                scope = this,
                mutation = { Result.failure(IllegalStateException("HTTP 403")) },
                onSuccess = { error("success must not run") },
                onFailure = { errors += it },
                onAfterRefresh = { afterRefresh += 1 }
            )
        )
        failed.join()
        assertEquals("HTTP 403", errors.single().message)
        assertEquals(0, afterRefresh)
        assertFalse(actionBusy)
        assertFalse(controller.isBusy)
        assertTrue(reviewModeCanDismiss(actionBusy, null, ThreadReplyUiState()))
        assertEquals(0, coordinator.activeRequests)

        val thrown = assertNotNull(
            controller.launch<Unit>(
                scope = this,
                mutation = { throw IllegalStateException("thrown boom") },
                onSuccess = { error("success must not run") },
                onFailure = { errors += it }
            )
        )
        thrown.join()
        assertEquals("thrown boom", errors.last().message)
        assertFalse(actionBusy)
        assertFalse(controller.isBusy)
        assertEquals(0, coordinator.activeRequests)

        val gate = CompletableDeferred<Result<PullReviewSyncState>>()
        source.fetchSync = { gate.await() }
        val cancelled = assertNotNull(
            controller.launch(
                scope = this,
                mutation = { Result.success(Unit) },
                onSuccess = {},
                onFailure = { error("cancellation must not report a mutation failure") },
                onAfterRefresh = { error("cancelled refresh must not run after-refresh") }
            )
        )
        runCurrent()
        assertTrue(actionBusy)
        assertEquals(1, coordinator.activeRequests)
        cancelled.cancelAndJoin()
        assertFalse(actionBusy)
        assertFalse(controller.isBusy)
        assertTrue(reviewModeCanDismiss(actionBusy, null, ThreadReplyUiState()))
        assertEquals(0, coordinator.activeRequests)
    }

    @Test
    fun markViewedAcceptedDeltaSurvivesLaterFollowUpRefreshFailure() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        val gateA = CompletableDeferred<Result<Unit>>()
        val gateB = CompletableDeferred<Result<Unit>>()
        source.setViewedResult = { _, path, _ ->
            when (path) {
                "src/A.kt" -> gateA.await()
                "src/B.kt" -> gateB.await()
                else -> Result.success(Unit)
            }
        }
        val snapshotAfterA = PullReviewSyncState(
            viewedStates = mapOf(
                "src/A.kt" to FileViewedState.VIEWED,
                "src/B.kt" to FileViewedState.UNVIEWED
            )
        )
        var fetchCalls = 0
        source.fetchSync = {
            fetchCalls++
            if (fetchCalls == 1) {
                Result.success(snapshotAfterA)
            } else {
                Result.failure(IllegalStateException("follow-up refresh failed"))
            }
        }
        var liveState = PullReviewSyncState(
            viewedStates = mapOf(
                "src/A.kt" to FileViewedState.UNVIEWED,
                "src/B.kt" to FileViewedState.UNVIEWED
            )
        )
        val changeA = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = true, session = session)
        liveState = changeA.optimisticState
        val changeB = beginFileViewedMutation(liveState, "src/B.kt", nextViewed = true, session = session)
        liveState = changeB.optimisticState
        val published = mutableListOf<PullReviewSyncState>()
        val syncErrors = mutableListOf<Throwable>()

        suspend fun runChange(change: FileViewedMutationChange): FileViewedMutationResult =
            executeFileViewedMutation(
                pullRequestId = "PR_1",
                change = change,
                currentState = { liveState },
                pendingLocalReplies = { emptyMap() },
                applyState = { liveState = it },
                publishState = { published += it },
                source = source,
                session = session,
                coordinator = coordinator,
                onViewedError = { error("viewed mutation should succeed") },
                onSyncError = { syncErrors += it }
            )

        val jobA = async { runChange(changeA) }
        val jobB = async { runChange(changeB) }
        runCurrent()
        gateA.complete(Result.success(Unit))
        val resultA = jobA.await()
        assertTrue(resultA.succeeded)
        assertTrue(resultA.refreshApplied)
        assertEquals(
            FileViewedState.UNVIEWED,
            liveState.viewedStates["src/B.kt"],
            "A's server snapshot overwrites B's optimistic state before B completes"
        )

        gateB.complete(Result.success(Unit))
        val resultB = jobB.await()
        assertTrue(resultB.succeeded)
        assertFalse(resultB.refreshApplied)
        assertNotNull(resultB.refreshError)
        assertEquals(
            FileViewedState.VIEWED,
            liveState.viewedStates["src/B.kt"],
            "Server-accepted Mark Viewed delta must survive a failed follow-up refresh"
        )
        assertEquals(FileViewedState.VIEWED, liveState.viewedStates["src/A.kt"])
        assertEquals(FileViewedState.VIEWED, published.last().viewedStates["src/B.kt"])
        assertEquals(1, syncErrors.size)
        assertEquals(0, coordinator.activeRequests)
    }

    @Test
    fun markViewedSupersededByParentRefreshRetainsDeltaAfterRefreshFailure() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        val staleParentSnapshot = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED)
        )
        val bRefreshGate = CompletableDeferred<Result<PullReviewSyncState>>()
        var fetchCalls = 0
        source.fetchSync = {
            fetchCalls++
            if (fetchCalls == 1) bRefreshGate.await() else Result.success(staleParentSnapshot)
        }
        var liveState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED)
        )
        val change = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = true, session = session)
        liveState = change.optimisticState
        val published = mutableListOf<PullReviewSyncState>()
        val syncErrors = mutableListOf<Throwable>()
        val job = async {
            executeFileViewedMutation(
                pullRequestId = "PR_1",
                change = change,
                currentState = { liveState },
                pendingLocalReplies = { emptyMap() },
                applyState = { liveState = it },
                publishState = { published += it },
                source = source,
                session = session,
                coordinator = coordinator,
                onViewedError = { error("viewed mutation should succeed") },
                onSyncError = { syncErrors += it }
            )
        }
        runCurrent()
        assertEquals(1, coordinator.activeRequests)

        // A parent refresh supersedes Mark Viewed's follow-up refresh and applies a stale
        // snapshot that drops the optimistic viewed state from the live screen state.
        val parentOutcome = coordinator.run({ liveState }, { emptyMap() }, forceRefresh = true)
        assertTrue(parentOutcome.wasLatest)
        liveState = parentOutcome.state
        assertEquals(FileViewedState.UNVIEWED, liveState.viewedStates["src/A.kt"])

        bRefreshGate.complete(Result.failure(IllegalStateException("late refresh failed")))
        val result = job.await()
        assertTrue(result.succeeded)
        assertFalse(result.refreshApplied)
        assertEquals(
            FileViewedState.VIEWED,
            liveState.viewedStates["src/A.kt"],
            "Parent supersede plus refresh failure must retain the accepted delta"
        )
        assertEquals(FileViewedState.VIEWED, published.last().viewedStates["src/A.kt"])
        assertTrue(syncErrors.isEmpty(), "Superseded refresh failure is not surfaced as a sync error")
        assertEquals(0, coordinator.activeRequests)
    }

    @Test
    fun markViewedStaleCompletionDoesNotOverwriteNewerSameFileToggle() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var liveState = PullReviewSyncState(
            viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED)
        )
        val olderChange = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = true, session = session)
        liveState = olderChange.optimisticState
        val newerChange = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = false, session = session)
        liveState = newerChange.optimisticState
        assertEquals(FileViewedState.UNVIEWED, liveState.viewedStates["src/A.kt"])

        source.fetchSync = {
            Result.success(
                PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED))
            )
        }
        val published = mutableListOf<PullReviewSyncState>()

        suspend fun runChange(change: FileViewedMutationChange): FileViewedMutationResult =
            executeFileViewedMutation(
                pullRequestId = "PR_1",
                change = change,
                currentState = { liveState },
                pendingLocalReplies = { emptyMap() },
                applyState = { liveState = it },
                publishState = { published += it },
                source = source,
                session = session,
                coordinator = coordinator,
                onViewedError = { error("viewed mutation should succeed") },
                onSyncError = { error("unexpected sync error") }
            )

        val olderResult = runChange(olderChange)
        assertTrue(olderResult.succeeded)
        assertFalse(olderResult.refreshApplied)
        assertEquals(
            FileViewedState.UNVIEWED,
            liveState.viewedStates["src/A.kt"],
            "An older same-file toggle completion must not clobber the newer toggle"
        )
        assertTrue(published.isEmpty())

        source.fetchSync = {
            Result.success(
                PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED))
            )
        }
        val newerResult = runChange(newerChange)
        assertTrue(newerResult.succeeded)
        assertTrue(newerResult.refreshApplied)
        assertEquals(FileViewedState.UNVIEWED, liveState.viewedStates["src/A.kt"])
        assertEquals(listOf(FileViewedState.UNVIEWED), published.map { it.viewedStates["src/A.kt"] })
    }

    @Test
    fun mutationGateRejectsOverlappingLaunchesAndReleasesOnlyOwnClaim() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        val busyHistory = mutableListOf<Boolean>()
        var actionBusy = false
        val gate = ReviewMutationGate { busy ->
            actionBusy = busy
            busyHistory += busy
        }
        val controller = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = gate,
            currentState = { PullReviewSyncState() },
            pendingLocalReplies = { emptyMap() },
            applyOutcome = {}
        )
        val mutationGate = CompletableDeferred<Result<Unit>>()
        var mutationCalls = 0
        val first = assertNotNull(
            controller.launch(
                scope = this,
                mutation = {
                    mutationCalls += 1
                    mutationGate.await()
                },
                onSuccess = {},
                onFailure = { error("first mutation must succeed") }
            )
        )
        assertTrue(actionBusy)
        assertTrue(controller.isBusy)
        val second = controller.launch(
            scope = this,
            mutation = {
                mutationCalls += 1
                Result.success(Unit)
            },
            onSuccess = {},
            onFailure = { error("overlapping launch must be rejected synchronously") }
        )
        assertNull(second, "Overlapping launch must be rejected synchronously")
        assertTrue(actionBusy)
        assertTrue(controller.isBusy)

        runCurrent()
        assertEquals(1, mutationCalls, "Only the claimed mutation may run")
        mutationGate.complete(Result.success(Unit))
        first.join()
        assertFalse(actionBusy)
        assertFalse(controller.isBusy)
        assertEquals(listOf(true, false), busyHistory)
        assertEquals(0, coordinator.activeRequests)
    }

    @Test
    fun legacyReplyCannotClearAnotherActiveFlowBusy() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var actionBusy = false
        val gate = ReviewMutationGate { actionBusy = it }
        val mutationController = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = gate,
            currentState = { PullReviewSyncState() },
            pendingLocalReplies = { emptyMap() },
            applyOutcome = {}
        )
        val targetThread = thread(canReply = true)
        var replyUi = ThreadReplyUiState().open(targetThread.id).updateBody("Reply body")
        val replyController = ThreadReplySubmissionController(
            source = source,
            session = session,
            gate = gate,
            canManageThreads = { true },
            currentState = { PullReviewSyncState(threads = listOf(targetThread)) },
            pendingLocalReplies = { emptyMap() },
            getReplyUi = { replyUi },
            setReplyUi = { replyUi = it },
            errorMessage = { it.message ?: "reply failed" },
            syncErrorMessage = { it.message ?: "sync failed" },
            interruptedMessage = "interrupted",
            onPosted = { error("must not post") },
            onPostedMessage = { error("must not post") },
            onReplyError = {},
            onSyncError = {}
        )
        val blocking = CompletableDeferred<Result<Unit>>()
        val active = assertNotNull(
            mutationController.launch(
                scope = this,
                mutation = { blocking.await() },
                onSuccess = {},
                onFailure = { error("active mutation must succeed") }
            )
        )
        assertTrue(actionBusy)
        assertNull(replyController.claim(targetThread), "Reply must not start while another flow owns the gate")
        assertFalse(replyUi.isSubmitting)
        assertTrue(actionBusy, "Rejected reply claim must not clear another flow's busy state")
        assertTrue(gate.isBusy)

        blocking.complete(Result.success(Unit))
        active.join()
        assertFalse(actionBusy)
        assertFalse(gate.isBusy)

        // Legacy reply itself owns and releases the shared gate on exceptional exit.
        source.replyResult = { _, _ -> throw IllegalStateException("boom") }
        val claim = assertNotNull(replyController.claim(targetThread))
        assertTrue(actionBusy)
        replyController.execute(targetThread, claim)
        assertFalse(actionBusy)
        assertFalse(gate.isBusy)
    }

    @Test
    fun resolutionControllerRejectsWhileAnotherFlowBusyAndReleasesOwnGate() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var actionBusy = false
        val gate = ReviewMutationGate { actionBusy = it }
        val mutationController = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = gate,
            currentState = { PullReviewSyncState() },
            pendingLocalReplies = { emptyMap() },
            applyOutcome = {}
        )
        val targetThread = thread(canReply = true, canResolve = true)
        var resolvingThreadId: String? = null
        val outcomes = mutableListOf<ThreadResolutionOutcome>()
        var liveState = PullReviewSyncState(threads = listOf(targetThread))
        source.fetchSync = {
            Result.success(liveState.copy(threads = liveState.threads.map { it.copy(isResolved = true) }))
        }
        val resolutionController = ThreadResolutionSubmissionController(
            source = source,
            session = session,
            gate = gate,
            canManageThreads = { true },
            currentState = { liveState },
            pendingLocalReplies = { emptyMap() },
            setResolvingThreadId = { resolvingThreadId = it },
            onOutcome = { outcome ->
                outcomes += outcome
                liveState = outcome.resolveState(liveState)
            },
            onError = { error("unexpected resolution error") }
        )
        val blocking = CompletableDeferred<Result<Unit>>()
        val active = assertNotNull(
            mutationController.launch(
                scope = this,
                mutation = { blocking.await() },
                onSuccess = {},
                onFailure = { error("active mutation must succeed") }
            )
        )
        assertFalse(resolutionController.claim(targetThread))
        assertNull(resolvingThreadId)
        assertTrue(actionBusy, "Rejected resolve must not clear another flow's busy state")
        assertTrue(gate.isBusy)

        blocking.complete(Result.success(Unit))
        active.join()
        assertFalse(actionBusy)

        assertTrue(resolutionController.claim(targetThread))
        assertEquals(targetThread.id, resolvingThreadId)
        assertTrue(actionBusy)
        resolutionController.execute(targetThread)
        assertNull(resolvingThreadId)
        assertFalse(actionBusy)
        assertFalse(gate.isBusy)
        assertEquals(1, outcomes.size)
        assertTrue(outcomes.single().isResolved == true)
        assertTrue(liveState.threads.single().isResolved)
    }

    @Test
    fun pendingCommentActionRechecksLivePermissionAndBusyBeforeAnyNetwork() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var actionBusy = false
        val gate = ReviewMutationGate { actionBusy = it }
        val controller = ReviewMutationRefreshController(
            coordinator = coordinator,
            gate = gate,
            currentState = { PullReviewSyncState() },
            pendingLocalReplies = { emptyMap() },
            applyOutcome = {}
        )
        val editableComment = comment("draft-1", body = "Draft", isPending = true).copy(
            viewerCanUpdate = true,
            viewerCanDelete = true
        )
        val pendingReview = PendingPullReview(
            id = "PRR_pending",
            viewerCanUpdate = true,
            viewerCanDelete = true,
            comments = listOf(editableComment)
        )
        val allowedState = PullReviewSyncState(pendingReview = pendingReview)
        val revokedEditState = allowedState.copy(
            pendingReview = pendingReview.copy(
                comments = listOf(editableComment.copy(viewerCanUpdate = false))
            )
        )
        val revokedDeleteState = allowedState.copy(
            pendingReview = pendingReview.copy(
                comments = listOf(editableComment.copy(viewerCanDelete = false))
            )
        )
        val revokedReviewState = allowedState.copy(
            pendingReview = pendingReview.copy(viewerCanDelete = false)
        )
        val missingState = PullReviewSyncState(pendingReview = pendingReview.copy(comments = emptyList()))

        var mutationCalls = 0
        val rejected = mutableListOf<PendingCommentActionCheck>()
        val succeeded = mutableListOf<String>()
        val testScope = this

        suspend fun runAction(
            state: PullReviewSyncState,
            commentId: String,
            action: PendingCommentAction
        ) {
            val job = launchPendingCommentAction(
                scope = testScope,
                controller = controller,
                state = { state },
                commentId = commentId,
                action = action,
                onRejected = { rejected += it },
                mutation = { live ->
                    mutationCalls += 1
                    Result.success(live.id)
                },
                onSuccess = { succeeded += it },
                onFailure = { error("unexpected mutation failure") }
            )
            job?.join()
        }

        // Revoked/missing/blank ids must reject with zero network calls.
        val rejectedJob = launchPendingCommentAction(
            scope = testScope,
            controller = controller,
            state = { revokedEditState },
            commentId = "draft-1",
            action = PendingCommentAction.EDIT,
            onRejected = { rejected += it },
            mutation = { mutationCalls += 1; Result.success(Unit) },
            onSuccess = {},
            onFailure = { error("revoked edit must not run network") }
        )
        assertNull(rejectedJob)
        assertEquals(PendingCommentActionCheck.Revoked, rejected.last())
        assertEquals(0, mutationCalls)

        val deleteRejected = launchPendingCommentAction(
            scope = testScope,
            controller = controller,
            state = { revokedDeleteState },
            commentId = "draft-1",
            action = PendingCommentAction.DELETE,
            onRejected = { rejected += it },
            mutation = { mutationCalls += 1; Result.success(Unit) },
            onSuccess = {},
            onFailure = { error("revoked delete must not run network") }
        )
        assertNull(deleteRejected)
        assertEquals(PendingCommentActionCheck.Revoked, rejected.last())
        assertEquals(0, mutationCalls)

        val reviewRevoked = launchPendingCommentAction(
            scope = testScope,
            controller = controller,
            state = { revokedReviewState },
            commentId = "draft-1",
            action = PendingCommentAction.DELETE,
            onRejected = { rejected += it },
            mutation = { mutationCalls += 1; Result.success(Unit) },
            onSuccess = {},
            onFailure = { error("review-revoked delete must not run network") }
        )
        assertNull(reviewRevoked)
        assertEquals(PendingCommentActionCheck.Revoked, rejected.last())
        assertEquals(0, mutationCalls)

        val missing = launchPendingCommentAction(
            scope = testScope,
            controller = controller,
            state = { missingState },
            commentId = "draft-1",
            action = PendingCommentAction.DELETE,
            onRejected = { rejected += it },
            mutation = { mutationCalls += 1; Result.success(Unit) },
            onSuccess = {},
            onFailure = { error("missing comment must not run network") }
        )
        assertNull(missing)
        assertEquals(PendingCommentActionCheck.NotFound, rejected.last())
        assertEquals(0, mutationCalls)

        val blankId = launchPendingCommentAction(
            scope = testScope,
            controller = controller,
            state = { allowedState },
            commentId = " ",
            action = PendingCommentAction.EDIT,
            onRejected = { rejected += it },
            mutation = { mutationCalls += 1; Result.success(Unit) },
            onSuccess = {},
            onFailure = { error("blank id must not run network") }
        )
        assertNull(blankId)
        assertEquals(PendingCommentActionCheck.NotFound, rejected.last())
        assertEquals(0, mutationCalls)

        // Authorized edit/delete each execute once with the live pending comment.
        runAction(allowedState, "draft-1", PendingCommentAction.EDIT)
        runAction(allowedState, "draft-1", PendingCommentAction.DELETE)
        assertEquals(2, mutationCalls)
        assertEquals(listOf("draft-1", "draft-1"), succeeded)
        assertFalse(actionBusy)

        // Busy rejection happens before permission validation and network.
        val blocker = CompletableDeferred<Result<Unit>>()
        val active = assertNotNull(
            controller.launch(
                scope = testScope,
                mutation = { blocker.await() },
                onSuccess = {},
                onFailure = { error("blocking mutation must succeed") }
            )
        )
        val whileBusy = launchPendingCommentAction(
            scope = testScope,
            controller = controller,
            state = { allowedState },
            commentId = "draft-1",
            action = PendingCommentAction.EDIT,
            onRejected = { rejected += it },
            mutation = { mutationCalls += 1; Result.success(Unit) },
            onSuccess = {},
            onFailure = { error("busy action must not run network") }
        )
        assertNull(whileBusy)
        assertEquals(PendingCommentActionCheck.Busy, rejected.last())
        assertEquals(2, mutationCalls)
        blocker.complete(Result.success(Unit))
        active.join()
        assertFalse(actionBusy)
    }

    @Test
    fun markViewedSuccessPreservesThirdViewedStateAndOldFailureDoesNotClobberNewerToggle() = runTest {
        val session = ReviewSyncSession()
        val source = FakePullReviewActionsSource()
        val coordinator = ReviewSyncRefreshCoordinator(session, source)
        var liveState = PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.UNVIEWED))
        val change = beginFileViewedMutation(liveState, "src/A.kt", nextViewed = true, session = session)
        liveState = change.optimisticState
        source.fetchSync = {
            Result.success(
                PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.DISMISSED))
            )
        }
        val published = mutableListOf<PullReviewSyncState>()
        val result = executeFileViewedMutation(
            pullRequestId = "PR_1",
            change = change,
            currentState = { liveState },
            pendingLocalReplies = { emptyMap() },
            applyState = { liveState = it },
            publishState = { published += it },
            source = source,
            session = session,
            coordinator = coordinator,
            onViewedError = { error("unexpected viewed error") },
            onSyncError = { error("unexpected sync error") }
        )
        assertTrue(result.succeeded)
        assertTrue(result.refreshApplied)
        assertEquals(FileViewedState.DISMISSED, liveState.viewedStates["src/A.kt"])
        assertEquals(FileViewedState.DISMISSED, published.last().viewedStates["src/A.kt"])

        // Older same-file toggle fails after a newer toggle was registered: no revert/no refresh.
        val session2 = ReviewSyncSession()
        val live2 = PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED))
        val older = beginFileViewedMutation(live2, "src/A.kt", nextViewed = false, session = session2)
        val newer = beginFileViewedMutation(older.optimisticState, "src/A.kt", nextViewed = true, session = session2)
        var live3 = newer.optimisticState
        var fetchCalls = 0
        source.setViewedResult = { _, _, _ -> Result.failure(IllegalStateException("403")) }
        source.fetchSync = {
            fetchCalls += 1
            Result.success(PullReviewSyncState(viewedStates = mapOf("src/A.kt" to FileViewedState.VIEWED)))
        }
        val olderResult = executeFileViewedMutation(
            pullRequestId = "PR_1",
            change = older,
            currentState = { live3 },
            pendingLocalReplies = { emptyMap() },
            applyState = { live3 = it },
            publishState = {},
            source = source,
            session = session2,
            coordinator = ReviewSyncRefreshCoordinator(session2, source),
            onViewedError = {},
            onSyncError = { error("unexpected sync error") }
        )
        assertFalse(olderResult.succeeded)
        assertEquals(FileViewedState.VIEWED, live3.viewedStates["src/A.kt"])
        assertEquals(0, fetchCalls)
    }
}
