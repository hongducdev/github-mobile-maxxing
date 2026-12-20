package dev.maxxing.github.app.ui

import kotlinx.coroutines.CancellationException

/**
 * Whether the quick-edit title/body action should be exposed for an issue or pull request.
 * The GraphQL update mutations are GitHub-only.
 */
internal fun canEditIssueOrPullContent(
    viewerCanUpdate: Boolean,
    supportsGraphQl: Boolean
): Boolean = viewerCanUpdate && supportsGraphQl

/**
 * Immutable state for the issue/PR title + body editor.
 *
 * [beginSubmit] atomically claims the in-flight submission so a rapid double-tap cannot fire two
 * mutations before recomposition disables the Save button. A failed submission keeps the edited
 * title/body for retry.
 */
internal data class IssuePullContentEditState(
    val title: String = "",
    val body: String = "",
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null
) {
    val canSave: Boolean get() = title.isNotBlank() && !isSubmitting

    fun start(itemTitle: String, itemBody: String): IssuePullContentEditState =
        IssuePullContentEditState(title = itemTitle, body = itemBody)

    fun updateTitle(value: String): IssuePullContentEditState {
        if (isSubmitting) return this
        return copy(title = value, errorMessage = null)
    }

    fun updateBody(value: String): IssuePullContentEditState {
        if (isSubmitting) return this
        return copy(body = value, errorMessage = null)
    }

    fun beginSubmit(): IssuePullContentEditState? {
        if (!canSave) return null
        return copy(isSubmitting = true, errorMessage = null)
    }

    fun failSubmit(message: String): IssuePullContentEditState {
        if (!isSubmitting) return this
        return copy(isSubmitting = false, errorMessage = message)
    }

    /** Clears an interrupted submission while preserving the edited title/body for retry. */
    fun cancelSubmit(): IssuePullContentEditState {
        if (!isSubmitting) return this
        return copy(isSubmitting = false)
    }
}

/**
 * Runs a quick-edit title/body save and owns its submitting lifecycle. Cancellation or exceptions
 * thrown outside [Result] still clear [IssuePullContentEditState.isSubmitting] in `finally`.
 */
internal suspend fun executeIssuePullContentEditSave(
    currentState: () -> IssuePullContentEditState,
    applyState: (IssuePullContentEditState) -> Unit,
    update: suspend () -> Result<Unit>,
    failedMessage: String,
    errorMessage: (Throwable, String) -> String,
    onMessage: (String) -> Unit,
    onUpdated: () -> Unit
) {
    fun fail(err: Throwable) {
        val message = errorMessage(err, failedMessage)
        applyState(currentState().failSubmit(message))
        onMessage(message)
    }
    try {
        update()
            .onSuccess {
                applyState(IssuePullContentEditState())
                onUpdated()
            }
            .onFailure { fail(it) }
    } catch (err: CancellationException) {
        throw err
    } catch (err: Throwable) {
        fail(err)
    } finally {
        applyState(currentState().cancelSubmit())
    }
}
