@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.maxxing.github.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import dev.maxxing.github.model.PullReviewComment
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
            val bounds = linkedMapOf<String, Rect>()
            val descriptionBounds = linkedMapOf<String, Rect>()
            fun walk(node: SemanticsNode) {
                node.config.getOrNull(SemanticsProperties.Text)?.let { list ->
                    val joined = list.joinToString("") { it.text }
                    texts += joined
                    bounds.putIfAbsent(joined, node.boundsInRoot)
                }
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.let { list ->
                    descriptions += list
                    list.forEach { descriptionBounds.putIfAbsent(it, node.boundsInRoot) }
                }
                node.children.forEach { walk(it) }
            }
            scene.semanticsOwners.forEach { walk(it.rootSemanticsNode) }
            return RenderedSemantics(texts, descriptions, bounds, descriptionBounds)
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
                    threadActions = actions,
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
}
