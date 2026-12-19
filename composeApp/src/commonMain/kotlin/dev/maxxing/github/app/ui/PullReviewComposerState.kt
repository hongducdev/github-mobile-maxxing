package dev.maxxing.github.app.ui

import dev.maxxing.github.model.DiffHunk
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewThread

internal enum class ComposerMode {
    COMMENT,
    SUGGESTION
}

internal data class ReviewComposerTarget(
    val filePath: String,
    val hunk: DiffHunk? = null,
    val endLineIndex: Int? = null,
    val lineNumber: Int? = null,
    val side: String = "RIGHT",
    val editingPendingComment: PullReviewComment? = null
)

/**
 * Immutable snapshot of everything the user has typed in the PR review comment composer.
 *
 * Keeping the draft in one value means a failed submission can retain the exact text,
 * target line, and suggestion selection instead of reopening an empty composer.
 */
internal data class ReviewCommentDraft(
    val target: ReviewComposerTarget,
    val mode: ComposerMode = ComposerMode.COMMENT,
    val commentBody: String = "",
    val suggestionNote: String = "",
    val suggestedCode: String = "",
    val lineCount: Int = 1,
    val saveAsPending: Boolean = true
)

/**
 * PR Review Mode comment composer lifecycle.
 *
 * The draft survives a failed submit so the same text can be retried, and is cleared only
 * when the submit succeeds or the user explicitly cancels.
 */
internal data class ReviewCommentComposerState(
    val draft: ReviewCommentDraft? = null,
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null
) {
    fun open(draft: ReviewCommentDraft): ReviewCommentComposerState =
        if (isSubmitting) this else ReviewCommentComposerState(draft = draft)

    fun updateDraft(transform: (ReviewCommentDraft) -> ReviewCommentDraft): ReviewCommentComposerState {
        val current = draft ?: return this
        if (isSubmitting) return this
        return copy(draft = transform(current), errorMessage = null)
    }

    fun beginSubmit(): ReviewCommentComposerState {
        if (draft == null || isSubmitting) return this
        return copy(isSubmitting = true, errorMessage = null)
    }

    fun failSubmit(message: String): ReviewCommentComposerState {
        if (draft == null) return this
        return copy(isSubmitting = false, errorMessage = message)
    }

    fun succeedSubmit(): ReviewCommentComposerState {
        if (draft == null) return this
        return ReviewCommentComposerState()
    }

    fun cancel(): ReviewCommentComposerState {
        if (draft == null || isSubmitting) return this
        return ReviewCommentComposerState()
    }
}

/**
 * Inline reply composer for a published pull request review thread.
 *
 * Mirrors [ReviewCommentComposerState]: the body survives a failed submit for retry, while a
 * successful submit or explicit cancel clears it. Edits and cancel are ignored while submitting.
 */
internal data class ReviewThreadReplyState(
    val threadId: String? = null,
    val body: String = "",
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null
) {
    val canSubmit: Boolean get() = !threadId.isNullOrBlank() && body.isNotBlank() && !isSubmitting

    fun open(threadId: String): ReviewThreadReplyState {
        if (threadId.isBlank()) return this
        return if (isSubmitting || this.threadId == threadId) this else ReviewThreadReplyState(threadId = threadId)
    }

    fun updateBody(value: String): ReviewThreadReplyState {
        if (threadId.isNullOrBlank() || isSubmitting) return this
        return copy(body = value, errorMessage = null)
    }

    fun beginSubmit(): ReviewThreadReplyState {
        if (!canSubmit) return this
        return copy(isSubmitting = true, errorMessage = null)
    }

    fun failSubmit(message: String): ReviewThreadReplyState {
        if (threadId.isNullOrBlank()) return this
        return copy(isSubmitting = false, errorMessage = message)
    }

    fun succeedSubmit(): ReviewThreadReplyState = ReviewThreadReplyState()

    fun cancel(): ReviewThreadReplyState {
        if (threadId.isNullOrBlank() || isSubmitting) return this
        return ReviewThreadReplyState()
    }
}

internal enum class ReviewModeBackAction {
    NONE,
    CANCEL_REPLY,
    DISMISS
}

/**
 * Decides what system back should do in Review Mode. An open inline reply composer takes
 * precedence over closing the whole screen; while submitting it consumes back without
 * cancelling the in-flight reply.
 */
internal fun reviewModeBackAction(
    hasBlockingOverlay: Boolean,
    replyState: ReviewThreadReplyState
): ReviewModeBackAction = when {
    hasBlockingOverlay -> ReviewModeBackAction.NONE
    replyState.threadId != null && replyState.isSubmitting -> ReviewModeBackAction.NONE
    replyState.threadId != null -> ReviewModeBackAction.CANCEL_REPLY
    else -> ReviewModeBackAction.DISMISS
}

internal data class ReviewThreadActions(
    val enabled: Boolean,
    val busyThreadId: String? = null,
    val resolvingThreadId: String? = null,
    val globalBusy: Boolean = false,
    val replyState: ReviewThreadReplyState = ReviewThreadReplyState(),
    val onReplyClick: (PullReviewThread) -> Unit = {},
    val onReplyBodyChange: (String) -> Unit = {},
    val onCancelReply: () -> Unit = {},
    val onSubmitReply: (PullReviewThread) -> Unit = {},
    val onToggleResolved: (PullReviewThread) -> Unit = {}
)
