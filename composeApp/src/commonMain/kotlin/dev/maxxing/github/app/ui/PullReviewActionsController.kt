package dev.maxxing.github.app.ui

import dev.maxxing.github.app.IssuePullTarget
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.PullReviewThreadResolution
import dev.maxxing.github.network.GitHubRepository

/**
 * Repository operations used by the review-thread action controller. Kept as a small interface
 * so orchestration tests can drive stale/failed refreshes without GraphQL.
 */
internal interface PullReviewActionsSource {
    suspend fun fetchSyncState(forceRefresh: Boolean): Result<PullReviewSyncState>
    suspend fun reply(threadId: String, body: String): Result<PullReviewComment>
    suspend fun resolve(threadId: String): Result<PullReviewThreadResolution>
    suspend fun unresolve(threadId: String): Result<PullReviewThreadResolution>
    suspend fun setFileViewed(
        pullRequestId: String,
        path: String,
        viewed: Boolean
    ): Result<Unit>
}

internal class RepositoryPullReviewActionsSource(
    private val repository: GitHubRepository,
    private val target: IssuePullTarget
) : PullReviewActionsSource {
    override suspend fun fetchSyncState(forceRefresh: Boolean): Result<PullReviewSyncState> =
        repository.getPullReviewSyncState(target.owner, target.repo, target.number, forceRefresh)

    override suspend fun reply(threadId: String, body: String): Result<PullReviewComment> =
        repository.replyToPullReviewThread(target.owner, target.repo, target.number, threadId, body)

    override suspend fun resolve(threadId: String): Result<PullReviewThreadResolution> =
        repository.resolvePullReviewThread(target.owner, target.repo, target.number, threadId)

    override suspend fun unresolve(threadId: String): Result<PullReviewThreadResolution> =
        repository.unresolvePullReviewThread(target.owner, target.repo, target.number, threadId)

    override suspend fun setFileViewed(
        pullRequestId: String,
        path: String,
        viewed: Boolean
    ): Result<Unit> = repository.setPullFileViewed(
        owner = target.owner,
        repo = target.repo,
        number = target.number,
        pullRequestId = pullRequestId,
        path = path,
        viewed = viewed
    )
}

/**
 * Shared request generation for review-sync refreshes owned by both the parent detail pane and
 * Review Mode. Any newer refresh or local optimistic mutation invalidates older in-flight fetches,
 * so a delayed parent detail refresh cannot overwrite a newer optimistic reply/resolve.
 */
internal class ReviewSyncSession {
    private val guard = LatestRequestGuard()
    private var fileViewedSequence: Long = 0L
    private val latestFileViewedByPath = mutableMapOf<String, Long>()

    fun beginRefresh(): Int = guard.next()

    fun markLocalMutation(): Int = guard.next()

    fun isLatest(token: Int): Boolean = guard.isLatest(token)

    /** Registers a newer local Mark Viewed toggle for [path] and returns its generation. */
    fun registerFileViewedMutation(path: String): Long {
        val generation = ++fileViewedSequence
        latestFileViewedByPath[path] = generation
        return generation
    }

    /** Whether no newer Mark Viewed toggle for [path] has been registered since [generation]. */
    fun isLatestFileViewedMutation(path: String, generation: Long): Boolean =
        latestFileViewedByPath[path] == generation
}

/**
 * Applies a parent detail-branch sync result only when its request token is still the latest.
 */
internal fun applyGuardedReviewSyncRefresh(
    session: ReviewSyncSession,
    token: Int,
    currentState: PullReviewSyncState?,
    refreshed: Result<PullReviewSyncState>
): PullReviewSyncState? {
    if (!session.isLatest(token)) return currentState
    return refreshed.getOrNull() ?: currentState
}

internal data class ReviewSyncRefreshOutcome(
    val state: PullReviewSyncState,
    val pendingLocalReplies: Map<String, List<PullReviewComment>>,
    val wasLatest: Boolean,
    val error: Throwable?
)

/**
 * Runs a review-sync refresh through [session]. A superseded response is dropped without touching
 * state; a failed response keeps the current optimistic state and surfaces the error.
 */
internal suspend fun refreshReviewSyncState(
    session: ReviewSyncSession,
    currentState: PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    source: PullReviewActionsSource,
    forceRefresh: Boolean
): ReviewSyncRefreshOutcome {
    val token = session.beginRefresh()
    val result = source.fetchSyncState(forceRefresh)
    if (!session.isLatest(token)) {
        return ReviewSyncRefreshOutcome(
            state = currentState,
            pendingLocalReplies = pendingLocalReplies,
            wasLatest = false,
            error = null
        )
    }
    return result.fold(
        onSuccess = { refreshed ->
            val merged = mergeReviewSyncRefreshWithLocalReplies(refreshed, pendingLocalReplies)
            ReviewSyncRefreshOutcome(
                state = merged.state,
                pendingLocalReplies = merged.pendingLocalReplies,
                wasLatest = true,
                error = null
            )
        },
        onFailure = { error ->
            ReviewSyncRefreshOutcome(
                state = currentState,
                pendingLocalReplies = pendingLocalReplies,
                wasLatest = true,
                error = error
            )
        }
    )
}

/**
 * Tracks in-flight review-sync refreshes for the top-bar indicator. Each request decrements its
 * own count in `finally`, so a superseded completion cannot leave the progress indicator stuck
 * and cannot clear a newer request's indicator either.
 */
internal class ReviewSyncRefreshCoordinator(
    private val session: ReviewSyncSession,
    private val source: PullReviewActionsSource,
    private val onActiveRequestsChanged: (Int) -> Unit = {}
) {
    var activeRequests: Int = 0
        private set

    val isBusy: Boolean get() = activeRequests > 0

    suspend fun run(
        currentState: () -> PullReviewSyncState,
        pendingLocalReplies: () -> Map<String, List<PullReviewComment>>,
        forceRefresh: Boolean
    ): ReviewSyncRefreshOutcome {
        activeRequests += 1
        onActiveRequestsChanged(activeRequests)
        return try {
            refreshReviewSyncState(
                session = session,
                currentState = currentState(),
                pendingLocalReplies = pendingLocalReplies(),
                source = source,
                forceRefresh = forceRefresh
            )
        } finally {
            activeRequests -= 1
            onActiveRequestsChanged(activeRequests)
        }
    }
}

/**
 * Synchronously validates and claims an inline reply submission. The screen calls this before
 * launching the network coroutine so `isSubmitting` and busy indicators are visible immediately.
 * Returns null for revoked permissions, blank bodies, or an already-submitting duplicate.
 */
internal fun claimThreadReplySubmit(
    thread: PullReviewThread,
    replyState: ReviewThreadReplyState,
    canManageThreads: Boolean
): ReviewThreadReplyState? {
    if (!reviewThreadActionPermissions(thread, canManageThreads).canReply) return null
    if (replyState.threadId != thread.id) return null
    if (!replyState.canSubmit) return null
    if (replyState.body.isBlank()) return null
    return replyState.beginSubmit()
}

internal data class ThreadReplyOutcome(
    val replyState: ReviewThreadReplyState,
    val posted: Boolean,
    val pendingLocalReplies: Map<String, List<PullReviewComment>>,
    val threadId: String? = null,
    val comment: PullReviewComment? = null,
    val refreshedState: PullReviewSyncState? = null,
    val refreshWasLatest: Boolean = false,
    val replyError: Throwable? = null,
    val refreshError: Throwable? = null
) {
    /**
     * Resolves the state to apply against the caller's *live* state. A latest guarded refresh
     * replaces state (and already re-attached pending replies); a superseded or failed refresh
     * merges only the mutation delta so concurrent local changes (e.g. Mark Viewed) are preserved.
     */
    fun resolveState(live: PullReviewSyncState): PullReviewSyncState {
        if (!posted || threadId == null || comment == null) return live
        val refreshed = refreshedState
        if (refreshWasLatest && refreshed != null) return refreshed
        return appendThreadReplyComment(live, threadId, comment)
    }
}

/**
 * Executes an already-claimed reply submission. The caller must pass the submitting state
 * returned by [claimThreadReplySubmit]; permission and thread existence are re-checked against
 * the live state before calling the network.
 */
internal suspend fun executeClaimedThreadReply(
    thread: PullReviewThread,
    submittingState: ReviewThreadReplyState,
    currentState: () -> PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    canManageThreads: Boolean,
    source: PullReviewActionsSource,
    session: ReviewSyncSession
): ThreadReplyOutcome {
    val liveBefore = currentState()
    val liveThread = liveBefore.threads.firstOrNull { it.id == thread.id }
    val body = submittingState.body.trim()
    if (
        !submittingState.isSubmitting ||
        submittingState.threadId != thread.id ||
        liveThread == null ||
        !reviewThreadActionPermissions(liveThread, canManageThreads).canReply ||
        body.isBlank()
    ) {
        return ThreadReplyOutcome(
            replyState = ReviewThreadReplyState(),
            posted = false,
            pendingLocalReplies = pendingLocalReplies
        )
    }
    val result = source.reply(thread.id, body)
    if (result.isFailure) {
        return ThreadReplyOutcome(
            replyState = submittingState,
            posted = false,
            pendingLocalReplies = pendingLocalReplies,
            replyError = result.exceptionOrNull()
        )
    }
    val comment = normalizeThreadReplyComment(liveThread, result.getOrThrow())
    // Read live state again: a concurrent local mutation during the mutation call must survive.
    val optimistic = appendThreadReplyComment(currentState(), thread.id, comment)
    val updatedPending = if (comment.id.isNotBlank()) {
        pendingLocalReplies + (thread.id to (pendingLocalReplies[thread.id].orEmpty() + comment))
    } else {
        pendingLocalReplies
    }
    session.markLocalMutation()
    val refresh = refreshReviewSyncState(
        session = session,
        currentState = optimistic,
        pendingLocalReplies = updatedPending,
        source = source,
        forceRefresh = true
    )
    return ThreadReplyOutcome(
        replyState = submittingState.succeedSubmit(),
        posted = true,
        pendingLocalReplies = refresh.pendingLocalReplies,
        threadId = thread.id,
        comment = comment,
        refreshedState = if (refresh.wasLatest && refresh.error == null) refresh.state else null,
        refreshWasLatest = refresh.wasLatest,
        refreshError = refresh.error
    )
}

/**
 * Convenience entry point that claims the submit and executes it in one call. An already
 * submitting state is rejected as a duplicate without calling the source.
 */
internal suspend fun executeThreadReply(
    thread: PullReviewThread,
    replyState: ReviewThreadReplyState,
    currentState: () -> PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    canManageThreads: Boolean,
    source: PullReviewActionsSource,
    session: ReviewSyncSession
): ThreadReplyOutcome {
    val claimed = claimThreadReplySubmit(thread, replyState, canManageThreads)
        ?: return ThreadReplyOutcome(
            replyState = replyState,
            posted = false,
            pendingLocalReplies = pendingLocalReplies
        )
    return executeClaimedThreadReply(
        thread = thread,
        submittingState = claimed,
        currentState = currentState,
        pendingLocalReplies = pendingLocalReplies,
        canManageThreads = canManageThreads,
        source = source,
        session = session
    )
}

internal data class ThreadResolutionOutcome(
    val pendingLocalReplies: Map<String, List<PullReviewComment>>,
    val threadId: String? = null,
    val resolutionAction: ReviewThreadResolutionAction? = null,
    val isResolved: Boolean? = null,
    val error: Throwable? = null,
    val refreshWasLatest: Boolean = false,
    val refreshedState: PullReviewSyncState? = null,
    val refreshError: Throwable? = null
) {
    val started: Boolean get() = resolutionAction != null

    fun resolveState(live: PullReviewSyncState): PullReviewSyncState {
        if (isResolved == null || threadId == null) return live
        val refreshed = refreshedState
        if (refreshWasLatest && refreshed != null) return refreshed
        return applyThreadResolution(live, threadId, isResolved)
    }
}

/**
 * Re-reads the thread by id from live state, re-checks resolve/unresolve permission, runs the
 * mutation, applies optimistic resolution state, then refreshes through the shared guarded
 * session. A failed mutation or a superseded/failed refresh never rolls back newer local state.
 */
internal suspend fun executeThreadResolution(
    threadId: String,
    currentState: () -> PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    canManageThreads: Boolean,
    source: PullReviewActionsSource,
    session: ReviewSyncSession
): ThreadResolutionOutcome {
    val thread = currentState().threads.firstOrNull { it.id == threadId }
        ?: return ThreadResolutionOutcome(pendingLocalReplies = pendingLocalReplies)
    val action = reviewThreadActionPermissions(thread, canManageThreads).resolutionAction
        ?: return ThreadResolutionOutcome(pendingLocalReplies = pendingLocalReplies)
    val result = if (action == ReviewThreadResolutionAction.RESOLVE) {
        source.resolve(threadId)
    } else {
        source.unresolve(threadId)
    }
    if (result.isFailure) {
        return ThreadResolutionOutcome(
            pendingLocalReplies = pendingLocalReplies,
            threadId = threadId,
            resolutionAction = action,
            error = result.exceptionOrNull()
        )
    }
    val resolution = result.getOrThrow()
    val optimistic = applyThreadResolution(currentState(), threadId, resolution.isResolved)
    session.markLocalMutation()
    val refresh = refreshReviewSyncState(
        session = session,
        currentState = optimistic,
        pendingLocalReplies = pendingLocalReplies,
        source = source,
        forceRefresh = true
    )
    return ThreadResolutionOutcome(
        pendingLocalReplies = refresh.pendingLocalReplies,
        threadId = threadId,
        resolutionAction = action,
        isResolved = resolution.isResolved,
        refreshWasLatest = refresh.wasLatest,
        refreshedState = if (refresh.wasLatest && refresh.error == null) refresh.state else null,
        refreshError = refresh.error
    )
}

/**
 * Whether the active inline reply composer is actually rendered on [currentFilename]. A hidden
 * composer (other file or revoked reply permission) must not consume system back or accept stale
 * permissions.
 */
internal fun isReplyComposerVisible(
    replyState: ReviewThreadReplyState,
    syncState: PullReviewSyncState,
    canManageThreads: Boolean,
    currentFilename: String?
): Boolean {
    val threadId = replyState.threadId ?: return false
    val thread = syncState.threads.firstOrNull { it.id == threadId } ?: return false
    return thread.path == currentFilename &&
        reviewThreadActionPermissions(thread, canManageThreads).canReply
}

/**
 * Clears a non-submitting reply composer when its thread is no longer on the current page or reply
 * permission was revoked. The draft is explicitly discarded on page change so opening Reply on
 * another file cannot silently replace it.
 */
internal fun reconcileThreadReplyState(
    replyState: ReviewThreadReplyState,
    syncState: PullReviewSyncState,
    canManageThreads: Boolean,
    currentFilename: String?
): ReviewThreadReplyState {
    if (replyState.threadId == null || replyState.isSubmitting) return replyState
    return if (isReplyComposerVisible(replyState, syncState, canManageThreads, currentFilename)) {
        replyState
    } else {
        replyState.cancel()
    }
}

/**
 * Screen-level inline reply state holder. Combines the draft with the thread busy state so the
 * synchronous `beginSubmit` transition, cancellation, page-switch reconciliation and failure
 * recovery can be exercised as one state machine.
 */
internal data class ThreadReplyUiState(
    val replyState: ReviewThreadReplyState = ReviewThreadReplyState(),
    val busyThreadId: String? = null,
    val isSubmitting: Boolean = false
) {
    val canInteract: Boolean get() = !isSubmitting && busyThreadId == null

    fun open(threadId: String): ThreadReplyUiState =
        if (!canInteract) this else copy(replyState = replyState.open(threadId))

    fun updateBody(value: String): ThreadReplyUiState =
        if (!canInteract) this else copy(replyState = replyState.updateBody(value))

    fun cancel(): ThreadReplyUiState =
        if (!canInteract) this else copy(replyState = replyState.cancel())

    fun startSubmit(thread: PullReviewThread, canManageThreads: Boolean): ThreadReplyUiState? {
        if (!canInteract) return null
        val claimed = claimThreadReplySubmit(thread, replyState, canManageThreads) ?: return null
        return copy(
            replyState = claimed,
            busyThreadId = thread.id,
            isSubmitting = true
        )
    }

    fun completeSubmit(
        outcome: ThreadReplyOutcome,
        errorMessage: (Throwable) -> String
    ): ThreadReplyUiState {
        val replyError = outcome.replyError
        val nextReplyState = if (replyError != null) {
            outcome.replyState.failSubmit(errorMessage(replyError))
        } else {
            outcome.replyState
        }
        return copy(
            replyState = nextReplyState,
            busyThreadId = null,
            isSubmitting = false
        )
    }

    /** Clears busy/submitting state while keeping the draft for retry after an interrupted submit. */
    fun failSubmission(message: String): ThreadReplyUiState {
        val nextReplyState = if (replyState.threadId != null) {
            replyState.failSubmit(message)
        } else {
            replyState
        }
        return copy(
            replyState = nextReplyState,
            busyThreadId = null,
            isSubmitting = false
        )
    }

    fun reconcile(
        syncState: PullReviewSyncState,
        canManageThreads: Boolean,
        currentFilename: String?
    ): ThreadReplyUiState = if (isSubmitting) {
        this
    } else {
        copy(
            replyState = reconcileThreadReplyState(
                replyState = replyState,
                syncState = syncState,
                canManageThreads = canManageThreads,
                currentFilename = currentFilename
            )
        )
    }
}
