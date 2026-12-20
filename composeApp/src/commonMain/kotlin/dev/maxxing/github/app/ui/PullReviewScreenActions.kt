package dev.maxxing.github.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
 * Single-owner gate for every Review Mode mutation (thread reply/resolve, Mark Viewed, pending
 * draft add/edit/delete/discard, submit review). The first flow claims synchronously before
 * launching; overlapping taps are rejected and a completing flow only releases its own claim.
 */
internal class ReviewMutationGate(
    private val onBusyChange: (Boolean) -> Unit = {}
) {
    var inFlight: Int = 0
        private set

    val isBusy: Boolean get() = inFlight > 0

    fun tryClaim(): Boolean {
        if (inFlight > 0) return false
        inFlight = 1
        onBusyChange(true)
        return true
    }

    fun release() {
        if (inFlight == 0) return
        inFlight = 0
        onBusyChange(false)
    }
}

/**
 * Production orchestration for the inline reply composer. [claim] runs synchronously in the click
 * handler; [execute] is launched in the screen scope and owns completion, error recovery, and
 * releasing the shared mutation gate on every exit including exceptions and cancellation.
 */
internal class ThreadReplySubmissionController(
    private val source: PullReviewActionsSource,
    private val session: ReviewSyncSession,
    private val gate: ReviewMutationGate,
    private val canManageThreads: () -> Boolean,
    private val currentState: () -> PullReviewSyncState,
    private val pendingLocalReplies: () -> Map<String, List<PullReviewComment>>,
    private val getReplyUi: () -> ThreadReplyUiState,
    private val setReplyUi: (ThreadReplyUiState) -> Unit,
    private val errorMessage: (Throwable) -> String,
    private val syncErrorMessage: (Throwable) -> String,
    private val interruptedMessage: String,
    private val onPosted: (ThreadReplyOutcome) -> Unit,
    private val onPostedMessage: () -> Unit,
    private val onReplyError: (String) -> Unit,
    private val onSyncError: (String) -> Unit
) {
    fun claim(thread: PullReviewThread): ThreadReplySubmissionClaim? {
        if (!getReplyUi().canInteract) return null
        if (!gate.tryClaim()) return null
        val claim = claimThreadReplySubmission(
            replyUi = getReplyUi(),
            thread = thread,
            canManageThreads = canManageThreads()
        )
        if (claim == null) {
            gate.release()
            return null
        }
        setReplyUi(claim.replyUi)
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
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            val message = errorMessage(err)
            setReplyUi(getReplyUi().failSubmission(message))
            onReplyError(message)
        } finally {
            // Safety net for abnormal exits: never leave the composer/busy state stuck.
            val ui = getReplyUi()
            if (ui.isSubmitting || ui.busyThreadId != null) {
                setReplyUi(ui.failSubmission(interruptedMessage))
            }
            gate.release()
        }
    }
}

/**
 * Production orchestration for thread resolve/unresolve. [claim] claims the shared mutation gate
 * synchronously; [execute] owns the follow-up refresh and releases the gate in `finally` on every
 * exit, so a resolving thread can never clear another flow's busy state.
 */
internal class ThreadResolutionSubmissionController(
    private val source: PullReviewActionsSource,
    private val session: ReviewSyncSession,
    private val gate: ReviewMutationGate,
    private val canManageThreads: () -> Boolean,
    private val currentState: () -> PullReviewSyncState,
    private val pendingLocalReplies: () -> Map<String, List<PullReviewComment>>,
    private val setResolvingThreadId: (String?) -> Unit,
    private val onOutcome: (ThreadResolutionOutcome) -> Unit,
    private val onError: (Throwable) -> Unit
) {
    fun claim(thread: PullReviewThread): Boolean {
        if (!gate.tryClaim()) return false
        if (reviewThreadActionPermissions(thread, canManageThreads()).resolutionAction == null) {
            gate.release()
            return false
        }
        setResolvingThreadId(thread.id)
        return true
    }

    suspend fun execute(thread: PullReviewThread) {
        try {
            val outcome = executeThreadResolution(
                threadId = thread.id,
                currentState = currentState,
                pendingLocalReplies = pendingLocalReplies(),
                canManageThreads = canManageThreads(),
                source = source,
                session = session
            )
            if (outcome.started) onOutcome(outcome)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            onError(err)
        } finally {
            setResolvingThreadId(null)
            gate.release()
        }
    }
}

/**
 * Production orchestration for review mutations that must complete a guarded follow-up sync
 * refresh before returning to idle. [launch] claims the shared gate synchronously before the
 * coroutine starts (rejecting overlapping actions with `null`), awaits the follow-up refresh
 * while busy stays true, and releases the gate in `finally` on success, failure, supersession,
 * thrown error, or cancellation.
 */
internal class ReviewMutationRefreshController(
    private val coordinator: ReviewSyncRefreshCoordinator,
    private val gate: ReviewMutationGate,
    private val currentState: () -> PullReviewSyncState,
    private val pendingLocalReplies: () -> Map<String, List<PullReviewComment>>,
    private val applyOutcome: (ReviewSyncRefreshOutcome) -> Unit,
    private val applyPendingLocalReplies: (Map<String, List<PullReviewComment>>) -> Unit = {}
) {
    val isBusy: Boolean get() = gate.isBusy

    fun <T> launch(
        scope: CoroutineScope,
        onClaim: () -> Unit = {},
        mutation: suspend () -> Result<T>,
        onSuccess: suspend (T) -> Unit,
        onFailure: (Throwable) -> Unit,
        onAfterRefresh: () -> Unit = {}
    ): Job? {
        if (!gate.tryClaim()) return null
        return try {
            onClaim()
            scope.launch {
                try {
                    val result = mutation()
                    val error = result.exceptionOrNull()
                    if (error != null) {
                        onFailure(error)
                    } else {
                        onSuccess(result.getOrThrow())
                        val outcome = coordinator.run(
                            currentState = currentState,
                            pendingLocalReplies = pendingLocalReplies,
                            forceRefresh = true
                        )
                        if (outcome.wasLatest) {
                            applyPendingLocalReplies(outcome.pendingLocalReplies)
                            applyOutcome(outcome)
                        }
                        onAfterRefresh()
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (err: Throwable) {
                    onFailure(err)
                } finally {
                    gate.release()
                }
            }
        } catch (err: Throwable) {
            gate.release()
            throw err
        }
    }
}

internal enum class PendingCommentAction {
    EDIT,
    DELETE
}

internal sealed class PendingCommentActionCheck {
    data class Allowed(val comment: PullReviewComment) : PendingCommentActionCheck()
    data object NotFound : PendingCommentActionCheck()
    data object Revoked : PendingCommentActionCheck()
    data object Busy : PendingCommentActionCheck()
}

/**
 * Validates a pending draft comment against live sync state before an edit/delete control or
 * mutation callback can proceed. Fails closed when the pending review/comment is missing, no
 * longer pending, or the review/comment permission is false.
 */
internal fun checkPendingCommentAction(
    state: PullReviewSyncState,
    commentId: String,
    action: PendingCommentAction
): PendingCommentActionCheck {
    if (commentId.isBlank()) return PendingCommentActionCheck.NotFound
    val review = state.pendingReview ?: return PendingCommentActionCheck.NotFound
    val comment = review.comments.firstOrNull { it.id == commentId }
        ?: return PendingCommentActionCheck.NotFound
    if (!comment.isPending) return PendingCommentActionCheck.NotFound
    val allowed = when (action) {
        PendingCommentAction.EDIT -> review.viewerCanUpdate && comment.viewerCanUpdate
        PendingCommentAction.DELETE -> review.viewerCanDelete && comment.viewerCanDelete
    }
    return if (allowed) {
        PendingCommentActionCheck.Allowed(comment)
    } else {
        PendingCommentActionCheck.Revoked
    }
}

/**
 * Synchronous claim + live permission recheck for pending comment edit/delete actions. Rejects
 * with no network call when another mutation is in flight or the comment is gone/revoked.
 */
internal fun <T> launchPendingCommentAction(
    scope: CoroutineScope,
    controller: ReviewMutationRefreshController,
    state: () -> PullReviewSyncState,
    commentId: String,
    action: PendingCommentAction,
    onRejected: (PendingCommentActionCheck) -> Unit = {},
    onClaim: () -> Unit = {},
    mutation: suspend (PullReviewComment) -> Result<T>,
    onSuccess: suspend (T) -> Unit,
    onFailure: (Throwable) -> Unit,
    onAfterRefresh: () -> Unit = {}
): Job? {
    if (controller.isBusy) {
        onRejected(PendingCommentActionCheck.Busy)
        return null
    }
    val check = checkPendingCommentAction(state(), commentId, action)
    if (check !is PendingCommentActionCheck.Allowed) {
        onRejected(check)
        return null
    }
    val comment = check.comment
    return controller.launch(
        scope = scope,
        onClaim = onClaim,
        mutation = { mutation(comment) },
        onSuccess = onSuccess,
        onFailure = onFailure,
        onAfterRefresh = onAfterRefresh
    )
}

internal data class FileViewedMutationChange(
    val path: String,
    val nextViewed: Boolean,
    val previousViewed: FileViewedState,
    val optimisticViewed: FileViewedState,
    val optimisticState: PullReviewSyncState,
    val generation: Long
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
    val generation = session.registerFileViewedMutation(path)
    return FileViewedMutationChange(
        path = path,
        nextViewed = nextViewed,
        previousViewed = previousViewed,
        optimisticViewed = optimisticViewed,
        optimisticState = optimisticState,
        generation = generation
    )
}

/**
 * Re-applies a server-accepted Mark Viewed delta when a snapshot still reflects the previous
 * state. A third state or a newer same-path toggle wins.
 */
private fun mergeSuccessfulFileViewedDelta(
    state: PullReviewSyncState,
    change: FileViewedMutationChange,
    session: ReviewSyncSession
): PullReviewSyncState {
    if (!session.isLatestFileViewedMutation(change.path, change.generation)) return state
    val current = state.viewedStates[change.path] ?: FileViewedState.UNVIEWED
    if (current == change.optimisticViewed) return state
    if (current != change.previousViewed) return state
    return state.copy(viewedStates = state.viewedStates + (change.path to change.optimisticViewed))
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
    onSyncError: (Throwable) -> Unit,
    applyPendingLocalReplies: (Map<String, List<PullReviewComment>>) -> Unit = {}
): FileViewedMutationResult {
    val mutation = source.setFileViewed(pullRequestId, change.path, change.nextViewed)
    val mutationError = mutation.exceptionOrNull()
    if (mutationError != null) {
        val stillLatestToggle = session.isLatestFileViewedMutation(change.path, change.generation)
        session.markLocalMutation()
        if (!stillLatestToggle) {
            onViewedError(mutationError)
            return FileViewedMutationResult(succeeded = false, error = mutationError)
        }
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
        applyPendingLocalReplies(recovery.pendingLocalReplies)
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
        currentState = { mergeSuccessfulFileViewedDelta(currentState(), change, session) },
        pendingLocalReplies = pendingLocalReplies,
        forceRefresh = true
    )
    val refreshError = refresh.error
    if (refresh.wasLatest) applyPendingLocalReplies(refresh.pendingLocalReplies)
    if (!session.isLatestFileViewedMutation(change.path, change.generation)) {
        if (refreshError != null) onSyncError(refreshError)
        return FileViewedMutationResult(
            succeeded = true,
            refreshApplied = false,
            refreshError = refreshError
        )
    }
    val sourceState = if (refresh.wasLatest && refreshError == null) {
        refresh.state
    } else {
        currentState()
    }
    val finalState = mergeSuccessfulFileViewedDelta(sourceState, change, session)
    applyState(finalState)
    publishState(finalState)
    if (refreshError != null) {
        onSyncError(refreshError)
    }
    return FileViewedMutationResult(
        succeeded = true,
        refreshApplied = refresh.wasLatest && refreshError == null,
        refreshError = refreshError
    )
}

/**
 * Holds Review Mode's local sync snapshot and pending-reply retention. Parent snapshots always go
 * through [applyParentSyncState] instead of resetting the local state, so retained pending replies
 * and an active pending-comment edit never observe a raw parent snapshot.
 */
@Stable
internal class ReviewModeLocalSyncState(
    initialParentSyncState: PullReviewSyncState?,
    private val onSyncStateUpdated: (PullReviewSyncState) -> Unit
) {
    val localSyncStateState: MutableState<PullReviewSyncState> = mutableStateOf(
        initialParentSyncState?.let { incoming ->
            applyParentSyncState(
                incoming = incoming,
                pendingLocalReplies = emptyMap(),
                lastPublishedState = null
            )?.localState ?: incoming
        } ?: PullReviewSyncState()
    )
    val pendingLocalRepliesState: MutableState<Map<String, List<PullReviewComment>>> =
        mutableStateOf(emptyMap())
    private val lastPublishedSyncStateState = mutableStateOf<PullReviewSyncState?>(null)

    fun publishLocalSyncState(state: PullReviewSyncState) {
        lastPublishedSyncStateState.value = state
        onSyncStateUpdated(state)
    }

    fun updateFromParent(incoming: PullReviewSyncState?) {
        if (incoming == null) return
        val applied = applyParentSyncState(
            incoming = incoming,
            pendingLocalReplies = pendingLocalRepliesState.value,
            lastPublishedState = lastPublishedSyncStateState.value
        ) ?: return
        localSyncStateState.value = applied.localState
        pendingLocalRepliesState.value = applied.pendingLocalReplies
        if (applied.shouldPublish) {
            publishLocalSyncState(applied.localState)
        } else {
            lastPublishedSyncStateState.value = null
        }
    }
}

@Composable
internal fun rememberReviewModeLocalSyncState(
    parentSyncState: PullReviewSyncState?,
    onSyncStateUpdated: (PullReviewSyncState) -> Unit
): ReviewModeLocalSyncState {
    val latestOnSyncStateUpdated = rememberUpdatedState(onSyncStateUpdated)
    val holder = remember {
        ReviewModeLocalSyncState(
            initialParentSyncState = parentSyncState,
            onSyncStateUpdated = { latestOnSyncStateUpdated.value(it) }
        )
    }
    LaunchedEffect(parentSyncState) {
        holder.updateFromParent(parentSyncState)
    }
    return holder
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
    replyUi: ThreadReplyUiState
): Boolean = !actionBusy &&
    resolvingThreadId == null &&
    !replyUi.isSubmitting &&
    replyUi.busyThreadId == null
