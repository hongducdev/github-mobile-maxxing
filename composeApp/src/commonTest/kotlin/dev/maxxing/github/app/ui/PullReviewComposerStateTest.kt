package dev.maxxing.github.app.ui

import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.UserSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PullReviewComposerStateTest {

    private fun lineTarget() = ReviewComposerTarget(
        filePath = "composeApp/src/commonMain/App.kt",
        lineNumber = 42,
        side = "RIGHT"
    )

    private fun comment() = PullReviewComment(
        id = "pending-1",
        path = "composeApp/src/commonMain/App.kt",
        line = 42,
        diffSide = "RIGHT",
        body = "Old pending body",
        author = UserSummary(login = "reviewer"),
        createdAt = "2026-11-20T00:00:00Z",
        isPending = true
    )

    @Test
    fun failedDirectDiffCommentSubmissionKeepsDraftForRetry() {
        val draft = ReviewCommentDraft(
            target = lineTarget(),
            commentBody = "Please rename this.\nSecond line stays intact.",
            saveAsPending = false
        )

        val submitting = ReviewCommentComposerState().open(draft).beginSubmit()
        assertTrue(submitting.isSubmitting)
        assertEquals(draft, submitting.draft)

        val failed = submitting.failSubmit("Failed to post diff comment")
        assertFalse(failed.isSubmitting)
        assertEquals("Failed to post diff comment", failed.errorMessage)
        assertEquals(draft, failed.draft, "A failed submission must retain the exact draft")

        val retrying = failed.beginSubmit()
        assertTrue(retrying.isSubmitting)
        assertNull(retrying.errorMessage, "Retry starts without the previous error")
        assertEquals(draft, retrying.draft)

        val succeeded = retrying.succeedSubmit()
        assertNull(succeeded.draft, "A successful submission clears the draft")
        assertFalse(succeeded.isSubmitting)
        assertNull(succeeded.errorMessage)
    }

    @Test
    fun failedPendingReviewCommentSubmissionKeepsBodyAndSelection() {
        val draft = ReviewCommentDraft(
            target = lineTarget(),
            commentBody = "Draft pending review comment",
            saveAsPending = true
        )

        val failed = ReviewCommentComposerState()
            .open(draft)
            .beginSubmit()
            .failSubmit("Failed to save pending comment")

        assertEquals(draft, failed.draft)
        assertEquals(true, failed.draft?.saveAsPending)
        assertEquals("Draft pending review comment", failed.draft?.commentBody)
    }

    @Test
    fun failedSuggestedChangeSubmissionKeepsNoteCodeAndLineRange() {
        val draft = ReviewCommentDraft(
            target = lineTarget(),
            mode = ComposerMode.SUGGESTION,
            suggestionNote = "Use the helper",
            suggestedCode = "val value = helper()",
            lineCount = 3,
            saveAsPending = false
        )

        val failed = ReviewCommentComposerState()
            .open(draft)
            .beginSubmit()
            .failSubmit("Failed to post diff comment")

        assertEquals(draft, failed.draft)
        assertEquals(ComposerMode.SUGGESTION, failed.draft?.mode)
        assertEquals("Use the helper", failed.draft?.suggestionNote)
        assertEquals("val value = helper()", failed.draft?.suggestedCode)
        assertEquals(3, failed.draft?.lineCount)
    }

    @Test
    fun failedEditOfPendingCommentKeepsOriginalTargetAndBody() {
        val pending = comment()
        val draft = ReviewCommentDraft(
            target = ReviewComposerTarget(
                filePath = pending.path,
                lineNumber = pending.line,
                side = pending.diffSide ?: "RIGHT",
                editingPendingComment = pending
            ),
            commentBody = "Edited body that must survive"
        )

        val failed = ReviewCommentComposerState()
            .open(draft)
            .beginSubmit()
            .failSubmit("Failed to save pending comment")

        assertEquals(draft, failed.draft)
        assertEquals(pending, failed.draft?.target?.editingPendingComment)
        assertEquals("Edited body that must survive", failed.draft?.commentBody)
    }

    @Test
    fun explicitCancelClearsDraftButIsIgnoredWhileSubmitting() {
        val draft = ReviewCommentDraft(target = lineTarget(), commentBody = "Cancel me")
        val open = ReviewCommentComposerState().open(draft)

        val cancelled = open.cancel()
        assertNull(cancelled.draft, "Explicit cancel clears the draft")

        val submitting = open.beginSubmit()
        val cancelDuringSubmit = submitting.cancel()
        assertEquals(submitting, cancelDuringSubmit, "The composer cannot be cancelled mid-submit")
        assertEquals(draft, cancelDuringSubmit.draft)
    }

    @Test
    fun submittingIgnoresEditsAndReplacementUntilTheResultArrives() {
        val draft = ReviewCommentDraft(target = lineTarget(), commentBody = "Submitted body")
        val submitting = ReviewCommentComposerState().open(draft).beginSubmit()

        assertEquals(submitting, submitting.updateDraft { it.copy(commentBody = "Changed body") })
        assertEquals(submitting, submitting.open(draft.copy(commentBody = "Replacement draft")))

        val failed = submitting.failSubmit("Network error")
        assertEquals("Submitted body", failed.draft?.commentBody)
        val edited = failed.updateDraft { it.copy(commentBody = "Changed body") }
        assertEquals("Changed body", edited.draft?.commentBody)
        assertNull(edited.errorMessage)
    }

    @Test
    fun editingAfterFailureClearsErrorButKeepsUpdatedDraft() {
        val draft = ReviewCommentDraft(target = lineTarget(), commentBody = "First attempt")
        val failed = ReviewCommentComposerState()
            .open(draft)
            .beginSubmit()
            .failSubmit("Network error")

        val edited = failed.updateDraft { it.copy(commentBody = "First attempt, revised") }

        assertNull(edited.errorMessage)
        assertEquals("First attempt, revised", edited.draft?.commentBody)
        assertEquals(draft.target, edited.draft?.target)
    }

    @Test
    fun threadReplyComposerRetainsBodyAcrossFailureAndClearsOnSuccess() {
        val opened = ReviewThreadReplyState().open("PRRT_1")
        assertEquals("PRRT_1", opened.threadId)
        assertFalse(opened.canSubmit)
        val submitting = opened.updateBody("  Fixed typo  ").beginSubmit()
        assertTrue(submitting.isSubmitting)
        assertFalse(submitting.canSubmit)
        assertEquals(submitting, submitting.updateBody("Changed"))
        assertEquals(submitting, submitting.cancel())
        assertEquals(submitting, submitting.open("PRRT_2"))
        val failed = submitting.failSubmit("Network error")
        assertFalse(failed.isSubmitting)
        assertEquals("  Fixed typo  ", failed.body)
        assertEquals("Network error", failed.errorMessage)
        val edited = failed.updateBody("  Fixed typo, retry  ")
        assertNull(edited.errorMessage)
        assertEquals("PRRT_1", edited.threadId)
        assertEquals(ReviewThreadReplyState(), edited.beginSubmit().succeedSubmit())
    }

    @Test
    fun threadReplyComposerSwitchesThreadsAndDisallowsBlankSubmit() {
        val opened = ReviewThreadReplyState().open("PRRT_1").updateBody("First thread reply")
        val switched = opened.open("PRRT_2")
        assertEquals("PRRT_2", switched.threadId)
        assertEquals("", switched.body)
        assertEquals(opened, opened.open("PRRT_1"))
        val blank = ReviewThreadReplyState().open("PRRT_1").updateBody("   ")
        assertFalse(blank.canSubmit)
        assertEquals(blank, blank.beginSubmit())
        assertEquals(ReviewThreadReplyState(), opened.cancel())
    }

    @Test
    fun threadReplyComposerRejectsBlankThreadIds() {
        val initial = ReviewThreadReplyState()
        assertEquals(initial, initial.open(""))
        assertEquals(initial, initial.open("   "))
        assertFalse(ReviewThreadReplyState(threadId = "  ").canSubmit)
        assertFalse(ReviewThreadReplyState(threadId = "PRRT_1").updateBody("   ").canSubmit)
        val blankState = ReviewThreadReplyState(threadId = "  ").updateBody("ignored")
        assertEquals("  ", blankState.threadId)
        assertEquals("", blankState.body)
    }

    @Test
    fun reviewModeBackCancelsVisibleReplyAndIgnoresHiddenSubmittingOrOverlay() {
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.DISMISS),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = ReviewThreadReplyState(),
                replyComposerVisible = false
            )
        )
        assertEquals(
            ReviewModeBackDecision(enabled = false, action = ReviewModeBackAction.NONE),
            reviewModeBackDecision(
                hasBlockingOverlay = true,
                replyState = ReviewThreadReplyState(),
                replyComposerVisible = false
            )
        )
        val open = ReviewThreadReplyState().open("PRRT_1").updateBody("Draft reply")
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.CANCEL_REPLY),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = open,
                replyComposerVisible = true
            )
        )
        // Hidden composer on another file must not swallow system back.
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.DISMISS),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = open,
                replyComposerVisible = false
            )
        )
        val submitting = open.beginSubmit()
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.NONE),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = submitting,
                replyComposerVisible = true
            )
        )
        assertEquals(open.body, submitting.body)
        assertTrue(submitting.cancel().isSubmitting)
        assertEquals(submitting, submitting.cancel())

        // While a mutation is in flight, back cannot dismiss Review Mode. A visible
        // non-submitting composer still cancels itself first; a hidden one is consumed.
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.NONE),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = ReviewThreadReplyState(),
                replyComposerVisible = false,
                dismissBlocked = true
            )
        )
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.CANCEL_REPLY),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = open,
                replyComposerVisible = true,
                dismissBlocked = true
            )
        )
        assertEquals(
            ReviewModeBackDecision(enabled = true, action = ReviewModeBackAction.NONE),
            reviewModeBackDecision(
                hasBlockingOverlay = false,
                replyState = open,
                replyComposerVisible = false,
                dismissBlocked = true
            )
        )
    }
}
