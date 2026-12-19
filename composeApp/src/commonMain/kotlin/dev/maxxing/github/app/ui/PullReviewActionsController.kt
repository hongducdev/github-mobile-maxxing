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
}

/**
 * Shared request generation for review-sync refreshes owned by both the parent detail pane and
 * Review Mode. Any newer refresh or local optimistic mutation invalidates older in-flight fetches,
 * so a delayed parent detail refresh cannot overwrite a newer optimistic reply/resolve.
 */
internal class ReviewSyncSession {
    private val guard = LatestRequestGuard()

    fun beginRefresh(): Int = guard.next()

    fun markLocalMutation(): Int = guard.next()

    fun isLatest(token: Int): Boolean = guard.isLatest(token)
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

internal data class ThreadReplyOutcome(
    val replyState: ReviewThreadReplyState,
    val pendingLocalReplies: Map<String, List<PullReviewComment>>,
    val syncState: PullReviewSyncState,
    val posted: Boolean,
    val replyError: Throwable? = null,
    val refreshError: Throwable? = null
)

/**
 * Posts a reply through [source], appends it optimistically (preserving its pending state), records
 * it so a truncated/stale refresh cannot drop it, then runs a guarded sync refresh.
 */
internal suspend fun executeThreadReply(
    thread: PullReviewThread,
    replyState: ReviewThreadReplyState,
    currentState: PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    canManageThreads: Boolean,
    source: PullReviewActionsSource,
    session: ReviewSyncSession
): ThreadReplyOutcome {
    val canReply = reviewThreadActionPermissions(thread, canManageThreads).canReply
    if (replyState.threadId != thread.id || !canReply || !replyState.canSubmit) {
        return ThreadReplyOutcome(
            replyState = replyState,
            pendingLocalReplies = pendingLocalReplies,
            syncState = currentState,
            posted = false
        )
    }
    val body = replyState.body.trim()
    if (body.isBlank()) {
        return ThreadReplyOutcome(
            replyState = replyState,
            pendingLocalReplies = pendingLocalReplies,
            syncState = currentState,
            posted = false
        )
    }
    val submitting = replyState.beginSubmit()
    val result = source.reply(thread.id, body)
    if (result.isFailure) {
        return ThreadReplyOutcome(
            replyState = submitting,
            pendingLocalReplies = pendingLocalReplies,
            syncState = currentState,
            posted = false,
            replyError = result.exceptionOrNull()
        )
    }
    val comment = normalizeThreadReplyComment(thread, result.getOrThrow())
    val optimistic = appendThreadReply(currentState, thread, comment)
    val updatedLocalReplies = if (comment.id.isNotBlank()) {
        pendingLocalReplies + (thread.id to (pendingLocalReplies[thread.id].orEmpty() + comment))
    } else {
        pendingLocalReplies
    }
    session.markLocalMutation()
    val refresh = refreshReviewSyncState(
        session = session,
        currentState = optimistic,
        pendingLocalReplies = updatedLocalReplies,
        source = source,
        forceRefresh = true
    )
    return ThreadReplyOutcome(
        replyState = submitting.succeedSubmit(),
        pendingLocalReplies = refresh.pendingLocalReplies,
        syncState = refresh.state,
        posted = true,
        refreshError = refresh.error
    )
}

internal data class ThreadResolutionOutcome(
    val syncState: PullReviewSyncState,
    val pendingLocalReplies: Map<String, List<PullReviewComment>>,
    val resolutionAction: ReviewThreadResolutionAction? = null,
    val isResolved: Boolean? = null,
    val error: Throwable? = null,
    val refreshError: Throwable? = null
) {
    val started: Boolean get() = resolutionAction != null
}

/**
 * Re-checks resolve/unresolve permission, runs the mutation, applies optimistic resolution state,
 * then refreshes through the shared guarded session.
 */
internal suspend fun executeThreadResolution(
    thread: PullReviewThread,
    currentState: PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    canManageThreads: Boolean,
    source: PullReviewActionsSource,
    session: ReviewSyncSession
): ThreadResolutionOutcome {
    val action = reviewThreadActionPermissions(thread, canManageThreads).resolutionAction
        ?: return ThreadResolutionOutcome(
            syncState = currentState,
            pendingLocalReplies = pendingLocalReplies
        )
    val result = if (action == ReviewThreadResolutionAction.RESOLVE) {
        source.resolve(thread.id)
    } else {
        source.unresolve(thread.id)
    }
    if (result.isFailure) {
        return ThreadResolutionOutcome(
            syncState = currentState,
            pendingLocalReplies = pendingLocalReplies,
            resolutionAction = action,
            error = result.exceptionOrNull()
        )
    }
    val resolution = result.getOrThrow()
    val optimistic = currentState.copy(
        threads = currentState.threads.map { existing ->
            if (existing.id == thread.id) existing.copy(isResolved = resolution.isResolved) else existing
        }
    )
    session.markLocalMutation()
    val refresh = refreshReviewSyncState(
        session = session,
        currentState = optimistic,
        pendingLocalReplies = pendingLocalReplies,
        source = source,
        forceRefresh = true
    )
    return ThreadResolutionOutcome(
        syncState = refresh.state,
        pendingLocalReplies = refresh.pendingLocalReplies,
        resolutionAction = action,
        isResolved = resolution.isResolved,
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
