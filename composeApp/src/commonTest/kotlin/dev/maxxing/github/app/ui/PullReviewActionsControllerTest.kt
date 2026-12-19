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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
        assertEquals(0, activeHistory.last())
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
}
