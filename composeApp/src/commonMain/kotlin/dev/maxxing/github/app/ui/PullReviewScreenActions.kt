package dev.maxxing.github.app.ui

import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import kotlinx.coroutines.CancellationException

internal data class ThreadReplySubmissionClaim(
    val replyUi: ThreadReplyUiState,
    val replyState: ReviewThreadReplyState
)

/**
 * Claims the inline reply submit synchronously before the network coroutine starts. The screen
 * applies [ThreadReplySubmissionClaim.replyUi] immediately so Back, page-switch reconciliation,
 * the composer spinner, and the top-bar busy indicator all observe the submitting state.
 */
internal fun claimThreadReplySubmission(
    replyUi: ThreadReplyUiState,
    thread: PullReviewThread,
    canManageThreads: Boolean
): ThreadReplySubmissionClaim? {
    val claimedUi = replyUi.startSubmit(thread, canManageThreads) ?: return null
    return ThreadReplySubmissionClaim(
        replyUi = claimedUi,
        replyState = claimedUi.replyState
    )
}

/**
 * Production orchestration for the inline reply composer. [claim] runs synchronously in the click
 * handler; [execute] is launched in the screen scope and owns completion, error recovery, and
 * clearing `actionBusy` on every exit including exceptions and cancellation.
 */
internal class ThreadReplySubmissionController(
    private val source: PullReviewActionsSource,
    private val session: ReviewSyncSession,
    private val canManageThreads: () -> Boolean,
    private val isActionBusy: () -> Boolean,
    private val currentState: () -> PullReviewSyncState,
    private val pendingLocalReplies: () -> Map<String, List<PullReviewComment>>,
    private val getReplyUi: () -> ThreadReplyUiState,
    private val setReplyUi: (ThreadReplyUiState) -> Unit,
    private val setActionBusy: (Boolean) -> Unit,
    private val errorMessage: (Throwable) -> String,
    private val syncErrorMessage: (Throwable) -> String,
    private val interruptedMessage: String,
    private val onPosted: (ThreadReplyOutcome) -> Unit,
    private val onPostedMessage: () -> Unit,
    private val onReplyError: (String) -> Unit,
    private val onSyncError: (String) -> Unit
) {
    fun claim(thread: PullReviewThread): ThreadReplySubmissionClaim? {
        if (isActionBusy() || !getReplyUi().canInteract) return null
        val claim = claimThreadReplySubmission(
            replyUi = getReplyUi(),
            thread = thread,
            canManageThreads = canManageThreads()
        ) ?: return null
        setReplyUi(claim.replyUi)
        setActionBusy(true)
        return claim
    }

    suspend fun execute(thread: PullReviewThread, claim: ThreadReplySubmissionClaim) {
        try {
            val outcome = executeClaimedThreadReply(
                thread = thread,
                submittingState = claim.replyState,
                currentState = currentState,
                pendingLocalReplies = pendingLocalReplies(),
                canManageThreads = canManageThreads(),
                source = source,
                session = session
            )
            setReplyUi(getReplyUi().completeSubmit(outcome, errorMessage))
            if (outcome.posted) {
                onPosted(outcome)
                onPostedMessage()
            }
            outcome.replyError?.let { onReplyError(errorMessage(it)) }
            outcome.refreshError?.let { onSyncError(syncErrorMessage(it)) }
        } catch (err: Throwable) {
            val message = errorMessage(err)
            setReplyUi(getReplyUi().failSubmission(message))
            if (err is CancellationException) throw err
            onReplyError(message)
        } finally {
            // Safety net for abnormal exits: never leave the composer/busy state stuck.
            val ui = getReplyUi()
            if (ui.isSubmitting || ui.busyThreadId != null) {
                setReplyUi(ui.failSubmission(interruptedMessage))
            }
            setActionBusy(false)
        }
    }
}

internal data class FileViewedMutationChange(
    val path: String,
    val nextViewed: Boolean,
    val previousViewed: FileViewedState,
    val optimisticViewed: FileViewedState,
    val optimisticState: PullReviewSyncState
)

/**
 * Applies the optimistic Mark Viewed state and invalidates older review-sync requests in one
 * synchronous click-handler step.
 */
internal fun beginFileViewedMutation(
    currentState: PullReviewSyncState,
    path: String,
    nextViewed: Boolean,
    session: ReviewSyncSession
): FileViewedMutationChange {
    val previousViewed = currentState.viewedStates[path] ?: FileViewedState.UNVIEWED
    val optimisticViewed = if (nextViewed) FileViewedState.VIEWED else FileViewedState.UNVIEWED
    val optimisticState = currentState.copy(
        viewedStates = currentState.viewedStates + (path to optimisticViewed)
    )
    session.markLocalMutation()
    return FileViewedMutationChange(
        path = path,
        nextViewed = nextViewed,
        previousViewed = previousViewed,
        optimisticViewed = optimisticViewed,
        optimisticState = optimisticState
    )
}

internal data class FileViewedMutationResult(
    val succeeded: Boolean,
    val error: Throwable? = null,
    val refreshApplied: Boolean = false,
    val refreshError: Throwable? = null
)

/**
 * Completes a Mark Viewed mutation after [beginFileViewedMutation]. On success a guarded refresh
 * replaces any snapshot superseded by the optimistic update. On failure the optimistic viewed
 * state is reverted only if it still matches live state, persistence is invalidated, and a guarded
 * recovery refresh runs so a dropped post-submit-review snapshot is recovered.
 */
internal suspend fun executeFileViewedMutation(
    pullRequestId: String,
    change: FileViewedMutationChange,
    currentState: () -> PullReviewSyncState,
    pendingLocalReplies: () -> Map<String, List<PullReviewComment>>,
    applyState: (PullReviewSyncState) -> Unit,
    publishState: (PullReviewSyncState) -> Unit,
    source: PullReviewActionsSource,
    session: ReviewSyncSession,
    coordinator: ReviewSyncRefreshCoordinator,
    onViewedError: (Throwable) -> Unit,
    onSyncError: (Throwable) -> Unit
): FileViewedMutationResult {
    val mutation = source.setFileViewed(pullRequestId, change.path, change.nextViewed)
    val mutationError = mutation.exceptionOrNull()
    if (mutationError != null) {
        session.markLocalMutation()
        val live = currentState()
        val liveViewed = live.viewedStates[change.path] ?: FileViewedState.UNVIEWED
        if (liveViewed == change.optimisticViewed) {
            val reverted = live.copy(
                viewedStates = live.viewedStates + (change.path to change.previousViewed)
            )
            applyState(reverted)
            publishState(reverted)
        }
        onViewedError(mutationError)
        val recovery = coordinator.run(
            currentState = currentState,
            pendingLocalReplies = pendingLocalReplies,
            forceRefresh = true
        )
        if (!recovery.wasLatest) {
            return FileViewedMutationResult(succeeded = false, error = mutationError)
        }
        applyState(recovery.state)
        val refreshError = recovery.error
        if (refreshError != null) {
            onSyncError(refreshError)
        } else {
            publishState(recovery.state)
        }
        return FileViewedMutationResult(
            succeeded = false,
            error = mutationError,
            refreshApplied = refreshError == null,
            refreshError = refreshError
        )
    }

    val refresh = coordinator.run(
        currentState = currentState,
        pendingLocalReplies = pendingLocalReplies,
        forceRefresh = true
    )
    if (!refresh.wasLatest) {
        return FileViewedMutationResult(succeeded = true, refreshApplied = false)
    }
    applyState(refresh.state)
    val refreshError = refresh.error
    if (refreshError != null) {
        onSyncError(refreshError)
    } else {
        publishState(refresh.state)
    }
    return FileViewedMutationResult(
        succeeded = true,
        refreshApplied = refreshError == null,
        refreshError = refreshError
    )
}

internal data class ParentSyncStateApply(
    val localState: PullReviewSyncState,
    val pendingLocalReplies: Map<String, List<PullReviewComment>>,
    val shouldPublish: Boolean
)

/**
 * Applies a parent `syncState` update. When [incoming] is referentially the exact state last
 * published by Review Mode, it is an echo and must not prune [pendingLocalReplies]; otherwise it
 * is a server/parent snapshot and local pending replies are merged and pruned against it.
 */
internal fun applyParentSyncState(
    incoming: PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    lastPublishedState: PullReviewSyncState?
): ParentSyncStateApply? {
    if (incoming === lastPublishedState) return null
    val merged = mergeReviewSyncRefreshWithLocalReplies(incoming, pendingLocalReplies)
    return ParentSyncStateApply(
        localState = merged.state,
        pendingLocalReplies = merged.pendingLocalReplies,
        shouldPublish = merged.state != incoming
    )
}

/**
 * Review Mode may only be dismissed when no thread/review mutation is in flight. A visible
 * non-submitting composer still cancels itself on Back before this guard applies.
 */
internal fun reviewModeCanDismiss(
    actionBusy: Boolean,
    resolvingThreadId: String?,
    replyUi: ThreadReplyUiState,
    pendingViewedMutations: Int = 0
): Boolean = !actionBusy &&
    resolvingThreadId == null &&
    !replyUi.isSubmitting &&
    replyUi.busyThreadId == null &&
    pendingViewedMutations <= 0
