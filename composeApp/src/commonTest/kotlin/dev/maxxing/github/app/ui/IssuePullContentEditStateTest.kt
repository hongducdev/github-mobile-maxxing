package dev.maxxing.github.app.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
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

    @Test
    fun cancelSubmitClearsSubmittingAndPreservesDraftWithoutAddingError() {
        val submitting = IssuePullContentEditState()
            .start("New title", "New body")
            .beginSubmit()
            .let { assertNotNull(it) }

        val cancelled = submitting.cancelSubmit()
        assertFalse(cancelled.isSubmitting)
        assertEquals("New title", cancelled.title)
        assertEquals("New body", cancelled.body)
        assertNull(cancelled.errorMessage)
        assertEquals(cancelled, cancelled.cancelSubmit())
        assertTrue(cancelled.canSave)
    }

    @Test
    fun editSaveSuccessResetsStateAndRunsUpdateHook() = runTest {
        var state = IssuePullContentEditState().start("New title", "New body").let {
            assertNotNull(it.beginSubmit())
        }
        var updated = 0
        val messages = mutableListOf<String>()

        executeIssuePullContentEditSave(
            currentState = { state },
            applyState = { state = it },
            update = { Result.success(Unit) },
            failedMessage = "failed",
            errorMessage = { err, fallback -> err.message ?: fallback },
            onMessage = { messages += it },
            onUpdated = { updated += 1 }
        )

        assertEquals(IssuePullContentEditState(), state)
        assertEquals(1, updated)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun editSaveFailureResultAndThrownErrorClearSubmittingAndSurfaceMessage() = runTest {
        fun submitting() = IssuePullContentEditState()
            .start("New title", "New body")
            .beginSubmit()
            .let { assertNotNull(it) }

        var failedState = submitting()
        val failedMessages = mutableListOf<String>()
        executeIssuePullContentEditSave(
            currentState = { failedState },
            applyState = { failedState = it },
            update = { Result.failure(IllegalStateException("network down")) },
            failedMessage = "Update failed",
            errorMessage = { err, fallback -> err.message ?: fallback },
            onMessage = { failedMessages += it },
            onUpdated = { error("must not report success") }
        )
        assertFalse(failedState.isSubmitting)
        assertEquals("network down", failedState.errorMessage)
        assertEquals("New title", failedState.title)
        assertEquals("New body", failedState.body)
        assertEquals(listOf("network down"), failedMessages)

        var thrownState = submitting()
        val thrownMessages = mutableListOf<String>()
        executeIssuePullContentEditSave(
            currentState = { thrownState },
            applyState = { thrownState = it },
            update = { throw IllegalStateException("unexpected throw") },
            failedMessage = "Update failed",
            errorMessage = { err, fallback -> err.message ?: fallback },
            onMessage = { thrownMessages += it },
            onUpdated = { error("must not report success") }
        )
        assertFalse(thrownState.isSubmitting)
        assertEquals("unexpected throw", thrownState.errorMessage)
        assertEquals(listOf("unexpected throw"), thrownMessages)
    }

    @Test
    fun editSaveCancellationClearsSubmittingAndRethrows() = runTest {
        var state = IssuePullContentEditState()
            .start("New title", "New body")
            .beginSubmit()
            .let { assertNotNull(it) }
        val messages = mutableListOf<String>()
        val gate = CompletableDeferred<Result<Unit>>()
        val job = launch {
            executeIssuePullContentEditSave(
                currentState = { state },
                applyState = { state = it },
                update = { gate.await() },
                failedMessage = "Update failed",
                errorMessage = { err, fallback -> err.message ?: fallback },
                onMessage = { messages += it },
                onUpdated = { error("must not report success") }
            )
        }
        runCurrent()
        assertTrue(state.isSubmitting)
        job.cancelAndJoin()
        assertFalse(state.isSubmitting, "Cancellation must not leave the editor submitting")
        assertEquals("New title", state.title)
        assertEquals("New body", state.body)
        assertNull(state.errorMessage)
        assertTrue(messages.isEmpty())

        var directState = IssuePullContentEditState()
            .start("New title", "New body")
            .beginSubmit()
            .let { assertNotNull(it) }
        assertFailsWith<CancellationException> {
            executeIssuePullContentEditSave(
                currentState = { directState },
                applyState = { directState = it },
                update = { throw CancellationException("cancelled") },
                failedMessage = "Update failed",
                errorMessage = { err, fallback -> err.message ?: fallback },
                onMessage = { error("cancellation must not surface an error message") },
                onUpdated = { error("must not report success") }
            )
        }
        assertFalse(directState.isSubmitting)
        assertEquals("New title", directState.title)
    }
}
