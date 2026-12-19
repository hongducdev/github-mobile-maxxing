package dev.maxxing.github.app.ui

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
}
