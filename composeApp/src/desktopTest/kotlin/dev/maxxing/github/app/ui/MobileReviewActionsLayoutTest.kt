@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.maxxing.github.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.maxxing.github.model.AppLanguage
import dev.maxxing.github.model.IssueOrPullDetail
import dev.maxxing.github.model.IssueOrPullKind
import dev.maxxing.github.model.IssueOrPullState
import dev.maxxing.github.model.PendingPullReview
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.UserSummary
import dev.maxxing.github.ui.components.MaxxingFullScreenEditorScaffold
import dev.maxxing.github.ui.theme.MaxxingTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobileReviewActionsLayoutTest {

    private data class RenderedSemantics(
        val texts: List<String>,
        val descriptions: List<String>,
        val disabledTexts: List<String>,
        val disabledDescriptions: List<String>,
        val progressIndicators: Int,
        val textBounds: Map<String, Rect>,
        val descriptionBounds: Map<String, Rect>
    )

    private fun renderScene(
        width: Int = 360,
        height: Int = 900,
        content: @androidx.compose.runtime.Composable () -> Unit
    ): RenderedSemantics {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
            MaxxingTheme(
                useDynamicColor = false,
                darkThemeOverride = false,
                language = AppLanguage.DEFAULT
            ) {
                content()
            }
        }
        try {
            scene.render()
            scene.render()
            val texts = mutableListOf<String>()
            val descriptions = mutableListOf<String>()
            val disabledTexts = mutableListOf<String>()
            val disabledDescriptions = mutableListOf<String>()
            var progressIndicators = 0
            val bounds = linkedMapOf<String, Rect>()
            val descriptionBounds = linkedMapOf<String, Rect>()
            fun walk(node: SemanticsNode) {
                val disabled = node.config.getOrNull(SemanticsProperties.Disabled) != null
                if (node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null) {
                    progressIndicators += 1
                }
                node.config.getOrNull(SemanticsProperties.Text)?.let { list ->
                    val joined = list.joinToString("") { it.text }
                    texts += joined
                    bounds.putIfAbsent(joined, node.boundsInRoot)
                    if (disabled) disabledTexts += joined
                }
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.let { list ->
                    descriptions += list
                    if (disabled) disabledDescriptions += list
                    list.forEach { descriptionBounds.putIfAbsent(it, node.boundsInRoot) }
                }
                node.children.forEach { walk(it) }
            }
            scene.semanticsOwners.forEach { walk(it.rootSemanticsNode) }
            return RenderedSemantics(
                texts = texts,
                descriptions = descriptions,
                disabledTexts = disabledTexts,
                disabledDescriptions = disabledDescriptions,
                progressIndicators = progressIndicators,
                textBounds = bounds,
                descriptionBounds = descriptionBounds
            )
        } finally {
            scene.close()
        }
    }

    private fun detail(viewerCanUpdate: Boolean) = IssueOrPullDetail(
        id = "ISSUE_10",
        number = 10,
        title = "Editable issue",
        body = "Body",
        kind = IssueOrPullKind.ISSUE,
        state = IssueOrPullState.OPEN,
        repoFullName = "octo/app",
        repoOwner = "octo",
        repoName = "app",
        author = UserSummary("octo", ""),
        createdAt = "2026-12-01T00:00:00Z",
        updatedAt = "2026-12-02T00:00:00Z",
        viewerCanUpdate = viewerCanUpdate
    )

    private fun comment(id: String, body: String, isPending: Boolean = false) = PullReviewComment(
        id = id,
        path = "src/A.kt",
        line = 10,
        diffSide = "RIGHT",
        body = body,
        author = UserSummary("alice", ""),
        createdAt = "2026-12-19T00:00:00Z",
        isPending = isPending,
        viewerCanUpdate = isPending,
        viewerCanDelete = isPending
    )

    private fun thread(
        id: String,
        comments: List<PullReviewComment>,
        isResolved: Boolean = false,
        isOutdated: Boolean = false,
        canReply: Boolean = false,
        canResolve: Boolean = false,
        canUnresolve: Boolean = false
    ) = PullReviewThread(
        id = id,
        path = "src/A.kt",
        line = 10,
        diffSide = "RIGHT",
        isResolved = isResolved,
        isOutdated = isOutdated,
        viewerCanReply = canReply,
        viewerCanResolve = canResolve,
        viewerCanUnresolve = canUnresolve,
        comments = comments
    )

    @Test
    fun reviewModeCloseButtonDisabledWhileBusyAndEnabledAfter() {
        val busy = renderScene(height = 120) {
            ReviewModeCloseButton(enabled = false, onDismiss = {})
        }
        assertTrue(
            busy.disabledDescriptions.any { it == "Exit review mode" },
            "Close button must be disabled while a review mutation is in flight: ${busy.disabledDescriptions}"
        )

        val idle = renderScene(height = 120) {
            ReviewModeCloseButton(enabled = true, onDismiss = {})
        }
        assertTrue(
            idle.descriptions.any { it == "Exit review mode" },
            "Close button must remain present after busy clears"
        )
        assertFalse(
            idle.disabledDescriptions.any { it == "Exit review mode" },
            "Close button must be enabled after busy clears: ${idle.disabledDescriptions}"
        )
    }

    @Test
    fun reviewModeToolbarDisablesMarkViewedWhileBusy() {
        fun toolbar(actionBusy: Boolean) = renderScene(height = 220) {
            ReviewModeFloatingToolbar(
                hasPrev = true,
                hasNext = true,
                isCurrentViewed = false,
                pendingCount = 0,
                allFilesViewed = false,
                canComment = true,
                actionBusy = actionBusy,
                onPrev = {},
                onToggleViewedAndNext = {},
                onNext = {},
                onFileComment = {},
                onOpenSubmitReview = {}
            )
        }
        val busy = toolbar(actionBusy = true)
        assertTrue(
            busy.disabledTexts.any { it == "Viewed" },
            "Mark Viewed must be disabled while a mutation/refresh is in flight: ${busy.disabledTexts}"
        )
        assertTrue(
            busy.disabledDescriptions.any { it == "Previous file" },
            "Toolbar navigation must be disabled while busy: ${busy.disabledDescriptions}"
        )

        val idle = toolbar(actionBusy = false)
        assertTrue(idle.texts.any { it == "Viewed" })
        assertFalse(
            idle.disabledTexts.any { it == "Viewed" },
            "Mark Viewed must be enabled again after busy clears: ${idle.disabledTexts}"
        )
    }

    @Test
    fun detailHeaderShowsEditChipOnlyWhenViewerCanUpdateAndGraphQlEnabled() {
        val editable = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                val item = detail(viewerCanUpdate = true)
                DetailHeaderCard(
                    item = item,
                    onOpenBranch = { _, _, _ -> },
                    onEditLabels = {},
                    onEditAssignees = {},
                    onEditMilestone = {},
                    onRequestReviewers = {},
                    onToggleDraft = {},
                    onEditContent = if (canEditIssueOrPullContent(item.viewerCanUpdate, supportsGraphQl = true)) {
                        {}
                    } else null
                )
            }
        }
        assertTrue(editable.texts.any { it == "Edit title & body" })

        val readOnly = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                val item = detail(viewerCanUpdate = false)
                DetailHeaderCard(
                    item = item,
                    onOpenBranch = { _, _, _ -> },
                    onEditLabels = {},
                    onEditAssignees = {},
                    onEditMilestone = {},
                    onRequestReviewers = {},
                    onToggleDraft = {},
                    onEditContent = if (canEditIssueOrPullContent(item.viewerCanUpdate, supportsGraphQl = true)) {
                        {}
                    } else null
                )
            }
        }
        assertFalse(readOnly.texts.any { it == "Edit title & body" })

        val nonGitHub = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                val item = detail(viewerCanUpdate = true)
                DetailHeaderCard(
                    item = item,
                    onOpenBranch = { _, _, _ -> },
                    onEditLabels = {},
                    onEditAssignees = {},
                    onEditMilestone = {},
                    onRequestReviewers = {},
                    onToggleDraft = {},
                    onEditContent = if (canEditIssueOrPullContent(item.viewerCanUpdate, supportsGraphQl = false)) {
                        {}
                    } else null
                )
            }
        }
        assertFalse(nonGitHub.texts.any { it == "Edit title & body" })
    }

    @Test
    fun reviewInlineBlockShowsOnlyPermissionAllowedThreadActions() {
        val publishedComment = comment("c1", "Published comment")
        val actions = ReviewThreadActions(enabled = true)

        val allowed = renderScene {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(publishedComment),
                    threads = listOf(thread("PRRT_1", listOf(publishedComment), canReply = true, canResolve = true)),
                    threadActions = actions,
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(allowed.texts.any { it == "Published comment" })
        assertTrue(allowed.texts.any { it == "Reply" })
        assertTrue(allowed.texts.any { it == "Resolve" })
        assertFalse(allowed.texts.any { it == "Unresolve" })

        val noPermissions = renderScene {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(publishedComment),
                    threads = listOf(thread("PRRT_1", listOf(publishedComment))),
                    threadActions = actions,
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(noPermissions.texts.any { it == "Published comment" })
        assertFalse(noPermissions.texts.any { it == "Reply" })
        assertFalse(noPermissions.texts.any { it == "Resolve" })
        assertFalse(noPermissions.texts.any { it == "Unresolve" })

        val pendingComment = comment("c-pending", "Draft comment", isPending = true)
        val pendingOnly = renderScene {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(pendingComment),
                    threads = listOf(
                        thread(
                            "PRRT_pending",
                            listOf(pendingComment),
                            canReply = true,
                            canResolve = true,
                            canUnresolve = true
                        )
                    ),
                    threadActions = ReviewThreadActions(
                        enabled = true,
                        pendingReviewCanUpdate = true,
                        pendingReviewCanDelete = true
                    ),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(pendingOnly.texts.any { it == "Draft comment" })
        assertTrue(pendingOnly.texts.any { it == "Pending" })
        assertTrue(pendingOnly.descriptions.any { it == "Edit pending comment" })
        assertTrue(pendingOnly.descriptions.any { it == "Delete pending comment" })
        assertFalse(pendingOnly.texts.any { it == "Reply" })
        assertFalse(pendingOnly.texts.any { it == "Resolve" })
        assertFalse(pendingOnly.texts.any { it == "Unresolve" })

        val nonGitHub = renderScene {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(publishedComment),
                    threads = listOf(
                        thread(
                            "PRRT_1",
                            listOf(publishedComment),
                            canReply = true,
                            canResolve = true,
                            canUnresolve = true
                        )
                    ),
                    threadActions = ReviewThreadActions(enabled = false),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertFalse(nonGitHub.texts.any { it == "Reply" })
        assertFalse(nonGitHub.texts.any { it == "Resolve" })
    }

    @Test
    fun multipleThreadsOnSameLineRenderAsSeparateGroupedCards() {
        val first = comment("c1", "First thread comment")
        val second = comment("c2", "Second thread comment")
        val rendered = renderScene(height = 1000) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(first, second),
                    threads = listOf(
                        thread(
                            "PRRT_1",
                            listOf(first),
                            isResolved = true,
                            canUnresolve = true
                        ),
                        thread(
                            "PRRT_2",
                            listOf(second),
                            isResolved = false,
                            isOutdated = true,
                            canReply = true,
                            canResolve = true
                        )
                    ),
                    threadActions = ReviewThreadActions(enabled = true),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(rendered.texts.any { it == "First thread comment" })
        assertTrue(rendered.texts.any { it == "Second thread comment" })
        assertEquals(1, rendered.texts.count { it == "Resolved" })
        assertEquals(1, rendered.texts.count { it == "Outdated" })
        assertEquals(1, rendered.texts.count { it == "Unresolve" })
        assertEquals(1, rendered.texts.count { it == "Resolve" })
        assertEquals(1, rendered.texts.count { it == "Reply" })
    }

    @Test
    fun inlineReplyComposerRendersOnlyForMatchingThreadAndShowsErrorAndSubmittingState() {
        val firstComment = comment("c1", "First thread comment")
        val secondComment = comment("c2", "Second thread comment")
        val firstThread = thread("PRRT_1", listOf(firstComment), canReply = true)
        val secondThread = thread("PRRT_2", listOf(secondComment), canReply = true)

        val openReply = ReviewThreadReplyState().open("PRRT_1").updateBody("Draft reply")
        val matching = renderScene(height = 1100) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(firstComment, secondComment),
                    threads = listOf(firstThread, secondThread),
                    threadActions = ReviewThreadActions(enabled = true, replyState = openReply),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertEquals(1, matching.texts.count { it == "Reply to thread" })
        assertEquals(1, matching.texts.count { it == "Post" })
        assertEquals(1, matching.texts.count { it == "Cancel" })
        assertEquals(
            1,
            matching.texts.count { it == "Reply" },
            "The active thread hides its redundant Reply action while the sibling keeps it"
        )
        assertFalse(matching.disabledTexts.any { it == "Cancel" })
        assertFalse(matching.disabledTexts.any { it == "Post" })

        val siblingOnly = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(secondComment),
                    threads = listOf(secondThread),
                    threadActions = ReviewThreadActions(enabled = true, replyState = openReply),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(siblingOnly.texts.any { it == "Second thread comment" })
        assertFalse(siblingOnly.texts.any { it == "Reply to thread" })
        assertFalse(siblingOnly.texts.any { it == "Post" })
        assertTrue(siblingOnly.texts.any { it == "Reply" })

        val failedReply = openReply.beginSubmit().failSubmit("Network error")
        val withError = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(firstComment),
                    threads = listOf(firstThread),
                    threadActions = ReviewThreadActions(enabled = true, replyState = failedReply),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(withError.texts.any { it == "Reply to thread" })
        assertTrue(withError.texts.any { it == "Network error" })

        val busyNotSubmitting = renderScene(height = 1100) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(firstComment, secondComment),
                    threads = listOf(firstThread, secondThread),
                    threadActions = ReviewThreadActions(
                        enabled = true,
                        busyThreadId = "PRRT_1",
                        replyState = openReply
                    ),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(busyNotSubmitting.texts.any { it == "Reply to thread" })
        assertTrue(
            busyNotSubmitting.disabledTexts.any { it == "Cancel" },
            "busyThreadId must disable Cancel even if isSubmitting is false: ${busyNotSubmitting.disabledTexts}"
        )
        assertTrue(
            busyNotSubmitting.disabledTexts.any { it == "Post" },
            "busyThreadId must disable Post even if isSubmitting is false: ${busyNotSubmitting.disabledTexts}"
        )
        assertTrue(
            busyNotSubmitting.disabledTexts.any { it == "Reply" },
            "busyThreadId must disable the sibling Reply action: ${busyNotSubmitting.disabledTexts}"
        )

        val submitting = openReply.beginSubmit()
        val submittingUi = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(firstComment),
                    threads = listOf(firstThread),
                    threadActions = ReviewThreadActions(
                        enabled = true,
                        busyThreadId = "PRRT_1",
                        replyState = submitting
                    ),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(submittingUi.texts.any { it == "Reply to thread" })
        assertTrue(
            submittingUi.disabledTexts.any { it == "Cancel" },
            "Cancel must be disabled while submitting: ${submittingUi.disabledTexts}"
        )
        assertTrue(
            submittingUi.disabledTexts.any { it == "Post" },
            "Post must be disabled while submitting: ${submittingUi.disabledTexts}"
        )
        assertTrue(
            submittingUi.progressIndicators > 0,
            "Submit spinner must render while isSubmitting with busyThreadId set"
        )

        val revokedThread = thread("PRRT_1", listOf(firstComment), canReply = false)
        val revoked = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(firstComment),
                    threads = listOf(revokedThread),
                    threadActions = ReviewThreadActions(enabled = true, replyState = openReply),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(revoked.texts.any { it == "First thread comment" })
        assertFalse(revoked.texts.any { it == "Reply to thread" })
        assertFalse(revoked.texts.any { it == "Post" })
        assertFalse(revoked.texts.any { it == "Reply" })
    }

    @Test
    fun pendingCommentActionsHideWhenPermissionDeniedAndDisableWhileBusy() {
        val hidden = renderScene(height = 160) {
            ReviewPendingCommentActions(
                canEdit = false,
                canDelete = false,
                enabled = true,
                onEdit = {},
                onDelete = {}
            )
        }
        assertFalse(hidden.descriptions.any { it == "Edit pending comment" })
        assertFalse(hidden.descriptions.any { it == "Delete pending comment" })

        val deleteOnly = renderScene(height = 160) {
            ReviewPendingCommentActions(
                canEdit = false,
                canDelete = true,
                enabled = true,
                onEdit = {},
                onDelete = {}
            )
        }
        assertFalse(deleteOnly.descriptions.any { it == "Edit pending comment" })
        assertTrue(deleteOnly.descriptions.any { it == "Delete pending comment" })

        val busy = renderScene(height = 160) {
            ReviewPendingCommentActions(
                canEdit = true,
                canDelete = true,
                enabled = false,
                onEdit = {},
                onDelete = {}
            )
        }
        assertTrue(busy.disabledDescriptions.any { it == "Edit pending comment" })
        assertTrue(busy.disabledDescriptions.any { it == "Delete pending comment" })

        val ready = renderScene(height = 160) {
            ReviewPendingCommentActions(
                canEdit = true,
                canDelete = true,
                enabled = true,
                onEdit = {},
                onDelete = {}
            )
        }
        assertTrue(ready.descriptions.any { it == "Edit pending comment" })
        assertTrue(ready.descriptions.any { it == "Delete pending comment" })
        assertFalse(ready.disabledDescriptions.any { it == "Edit pending comment" })
        assertFalse(ready.disabledDescriptions.any { it == "Delete pending comment" })

        val pending = comment("c-pending", "Draft comment", isPending = true)
        val revoked = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(pending),
                    threads = listOf(thread("PRRT_pending", listOf(pending))),
                    threadActions = ReviewThreadActions(enabled = true),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(revoked.texts.any { it == "Draft comment" })
        assertFalse(revoked.descriptions.any { it == "Edit pending comment" })
        assertFalse(revoked.descriptions.any { it == "Delete pending comment" })

        val busyInline = renderScene(height = 700) {
            Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                ReviewInlineCommentBlock(
                    comments = listOf(pending),
                    threads = listOf(thread("PRRT_pending", listOf(pending))),
                    threadActions = ReviewThreadActions(
                        enabled = true,
                        globalBusy = true,
                        pendingReviewCanUpdate = true,
                        pendingReviewCanDelete = true
                    ),
                    onEditPending = {},
                    onDeletePending = {}
                )
            }
        }
        assertTrue(busyInline.disabledDescriptions.any { it == "Edit pending comment" })
        assertTrue(busyInline.disabledDescriptions.any { it == "Delete pending comment" })
    }

    @Test
    fun fullScreenEditorShowsIconOnlyPreviewAt360dp() {
        val rendered = renderScene(width = 360, height = 640) {
            MaxxingFullScreenEditorScaffold(
                title = "Edit Pull Request",
                subtitle = "realidkroo/Mochy-Music #255",
                saveLabel = "Save",
                canSave = true,
                isSubmitting = false,
                bodyValue = "Body",
                onBodyChange = {},
                bodyLabel = "Body (Markdown)",
                onDismiss = {},
                onSave = {},
                supportsMarkdownPreview = true
            )
        }
        assertTrue(rendered.texts.any { it == "Edit Pull Request" })
        assertFalse(rendered.texts.any { it == "Preview" })
        assertTrue(rendered.descriptions.any { it == "Preview" })
        val titleBounds = rendered.textBounds["Edit Pull Request"]
        assertTrue(titleBounds != null, "Expected title text bounds")
        assertTrue(
            titleBounds.right <= 360f,
            "Edit Pull Request title overflowed the 360dp viewport: $titleBounds"
        )
        val subtitleBounds = rendered.textBounds["realidkroo/Mochy-Music #255"]
        assertTrue(subtitleBounds != null, "Expected subtitle text bounds")
        assertTrue(
            subtitleBounds.right <= 360f,
            "Editor subtitle overflowed the 360dp viewport: $subtitleBounds"
        )
        val previewBounds = rendered.descriptionBounds["Preview"]
        assertTrue(previewBounds != null, "Expected Preview icon bounds")
        assertTrue(
            previewBounds.top >= titleBounds.bottom,
            "Compact header should place Preview below the title row: title=$titleBounds preview=$previewBounds"
        )
    }

    @Test
    fun fullScreenEditorKeepsSingleRowHeaderWithoutMarkdownPreviewAtNarrowWidths() {
        listOf(360, 411).forEach { width ->
            val rendered = renderScene(width = width, height = 640) {
                MaxxingFullScreenEditorScaffold(
                    title = "Edit Pull Request",
                    subtitle = "realidkroo/Mochy-Music #255",
                    saveLabel = "Save",
                    canSave = true,
                    isSubmitting = false,
                    bodyValue = "Body",
                    onBodyChange = {},
                    bodyLabel = "Body",
                    onDismiss = {},
                    onSave = {},
                    supportsMarkdownPreview = false
                )
            }
            assertTrue(rendered.texts.any { it == "Edit Pull Request" })
            assertTrue(rendered.texts.any { it == "Save" })
            assertFalse(rendered.texts.any { it == "Preview" })
            assertFalse(rendered.descriptions.any { it == "Preview" })
            val titleBounds = rendered.textBounds["Edit Pull Request"]
            assertTrue(titleBounds != null, "Expected title text bounds at ${width}dp")
            assertTrue(
                titleBounds.right <= width,
                "Edit Pull Request title overflowed the ${width}dp viewport: $titleBounds"
            )
            val saveBounds = rendered.textBounds["Save"]
            assertTrue(saveBounds != null, "Expected Save text bounds at ${width}dp")
            assertTrue(
                saveBounds.top < titleBounds.bottom,
                "Without Markdown preview the header must stay single-row at ${width}dp: title=$titleBounds save=$saveBounds"
            )
        }
    }

    @Test
    fun reviewModeParentUpdatesNeverExposeRawSnapshotWithoutPendingReply() {
        val pendingReply = comment("c-pending-reply", "Draft reply", isPending = true)
        val thread = thread("PRRT_1", listOf(comment("c1", "Published comment")))
        val pendingReview = PendingPullReview(
            id = "PRR_1",
            viewerCanUpdate = true,
            viewerCanDelete = true,
            comments = listOf(pendingReply)
        )
        val initialParent = PullReviewSyncState(threads = listOf(thread))
        val seededLocal = PullReviewSyncState(
            pendingReview = pendingReview,
            threads = listOf(thread.copy(comments = thread.comments + pendingReply))
        )
        val parentState = mutableStateOf(initialParent)
        var holder: ReviewModeLocalSyncState? = null
        val observedLocalStates = mutableListOf<PullReviewSyncState>()
        val scene = ImageComposeScene(width = 360, height = 200, density = Density(1f)) {
            val localState = rememberReviewModeLocalSyncState(parentState.value) {}
            holder = localState
            observedLocalStates += localState.localSyncStateState.value
        }
        try {
            scene.render()
            scene.render()
            val activeHolder = holder ?: error("Expected local sync state holder")
            activeHolder.pendingLocalRepliesState.value = mapOf("PRRT_1" to listOf(pendingReply))
            activeHolder.localSyncStateState.value = seededLocal
            scene.render()
            scene.render()
            observedLocalStates.clear()

            // A parent update omits the locally retained reply; composition must not briefly reset
            // localSyncState to this raw snapshot before applyParentSyncState runs.
            parentState.value = PullReviewSyncState(
                pendingReview = pendingReview,
                threads = listOf(thread)
            )
            scene.render()
            scene.render()

            assertTrue(observedLocalStates.isNotEmpty(), "Parent update must recompose Review Mode")
            observedLocalStates.forEach { state ->
                assertTrue(
                    state.threads.single().comments.any { it.id == pendingReply.id },
                    "Raw parent snapshot transiently dropped the pending reply: $state"
                )
                assertTrue(
                    checkPendingCommentAction(state, pendingReply.id, PendingCommentAction.EDIT)
                        is PendingCommentActionCheck.Allowed,
                    "Raw parent snapshot transiently cancelled the active pending-comment edit"
                )
            }
            val finalState = activeHolder.localSyncStateState.value
            assertTrue(finalState.threads.single().comments.any { it.id == pendingReply.id })
            assertEquals(
                listOf(pendingReply.id),
                activeHolder.pendingLocalRepliesState.value["PRRT_1"]?.map { it.id }
            )
        } finally {
            scene.close()
        }
    }

    @Test
    fun fullScreenEditorUsesCompactHeaderAndKeepsSubtitleAt411dp() {
        val subtitle = "realidkroo/Mochy-Music #255"
        val rendered = renderScene(width = 411, height = 640) {
            MaxxingFullScreenEditorScaffold(
                title = "Edit Pull Request",
                subtitle = subtitle,
                saveLabel = "Save",
                canSave = true,
                isSubmitting = false,
                bodyValue = "Body",
                onBodyChange = {},
                bodyLabel = "Body (Markdown)",
                onDismiss = {},
                onSave = {},
                supportsMarkdownPreview = true
            )
        }
        val titleBounds = rendered.textBounds["Edit Pull Request"]
        assertTrue(titleBounds != null, "Expected title text bounds")
        assertTrue(titleBounds.right <= 411f, "Title overflowed 411dp viewport: $titleBounds")
        val subtitleBounds = rendered.textBounds[subtitle]
        assertTrue(subtitleBounds != null, "Expected subtitle text bounds")
        assertTrue(subtitleBounds.right <= 411f, "Subtitle overflowed 411dp viewport: $subtitleBounds")
        val previewBounds = rendered.descriptionBounds["Preview"]
        assertTrue(previewBounds != null, "Expected Preview icon bounds")
        assertTrue(
            previewBounds.top >= titleBounds.bottom,
            "Compact header should place Preview below the title row at 411dp: title=$titleBounds preview=$previewBounds"
        )
    }
}
