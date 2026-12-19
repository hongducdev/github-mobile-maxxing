package dev.maxxing.github.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IssuePullContentEditStateTest {

    @Test
    fun editActionRequiresViewerCanUpdateAndGitHubGraphQl() {
        assertTrue(canEditIssueOrPullContent(viewerCanUpdate = true, supportsGraphQl = true))
        assertFalse(canEditIssueOrPullContent(viewerCanUpdate = false, supportsGraphQl = true))
        assertFalse(canEditIssueOrPullContent(viewerCanUpdate = true, supportsGraphQl = false))
        assertFalse(canEditIssueOrPullContent(viewerCanUpdate = false, supportsGraphQl = false))
    }

    @Test
    fun beginSubmitSynchronouslyClaimsOnlyOneSubmission() {
        val ready = IssuePullContentEditState().start("Title", "Body")
        assertTrue(ready.canSave)

        val submitting = ready.beginSubmit()
        assertNotNull(submitting)
        assertTrue(submitting.isSubmitting)
        assertFalse(submitting.canSave)
        assertNull(submitting.beginSubmit(), "A rapid second save must be rejected")

        // Edits are ignored while the save is in flight.
        assertEquals(submitting, submitting.updateTitle("Changed"))
        assertEquals(submitting, submitting.updateBody("Changed"))
    }

    @Test
    fun blankTitleCannotBeSubmitted() {
        val blank = IssuePullContentEditState().start("   ", "Body")
        assertFalse(blank.canSave)
        assertNull(blank.beginSubmit())
    }

    @Test
    fun failedSubmitKeepsEditedContentAndAllowsRetry() {
        val submitting = IssuePullContentEditState()
            .start("New title", "New body")
            .beginSubmit()
            .let { assertNotNull(it) }

        val failed = submitting.failSubmit("Network error")
        assertFalse(failed.isSubmitting)
        assertEquals("Network error", failed.errorMessage)
        assertEquals("New title", failed.title)
        assertEquals("New body", failed.body)

        val edited = failed.updateTitle("Retry title")
        assertNull(edited.errorMessage)
        assertEquals("Retry title", edited.title)
        assertEquals("New body", edited.body)
        assertNotNull(edited.beginSubmit())
    }
}
