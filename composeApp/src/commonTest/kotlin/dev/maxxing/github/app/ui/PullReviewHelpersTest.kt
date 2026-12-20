package dev.maxxing.github.app.ui

import dev.maxxing.github.model.DiffHunk
import dev.maxxing.github.model.DiffLine
import dev.maxxing.github.model.DiffLineKind
import dev.maxxing.github.model.FileChangeStatus
import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.PendingPullReview
import dev.maxxing.github.model.PullFileChange
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.ReviewEvent
import dev.maxxing.github.model.UserSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PullReviewHelpersTest {

    private fun file(
        name: String,
        status: FileChangeStatus = FileChangeStatus.MODIFIED,
        additions: Int = 5,
        deletions: Int = 2,
        patch: String? = "@@ -1 +1 @@\n-a\n+b"
    ) = PullFileChange(
        filename = name,
        status = status,
        additions = additions,
        deletions = deletions,
        patch = patch
    )

    @Test
    fun detectsLockAndGeneratedFiles() {
        assertTrue(isLockOrGeneratedFile("package-lock.json"))
        assertTrue(isLockOrGeneratedFile("iosApp/Podfile.lock"))
        assertTrue(isLockOrGeneratedFile("web/bundle.min.js"))
        assertTrue(isLockOrGeneratedFile("proto/service.pb.kt"))
        assertTrue(isLockOrGeneratedFile("src/generated/Schema.kt"))
        assertFalse(isLockOrGeneratedFile("composeApp/src/commonMain/App.kt"))
    }

    @Test
    fun organizesFilesWithDeletionsAndGeneratedAtTailAndCollapsed() {
        val lock = file("yarn.lock", additions = 200, deletions = 150)
        val deleted = file("old/Unused.kt", status = FileChangeStatus.REMOVED, additions = 0, deletions = 40)
        val codeA = file("src/A.kt")
        val codeB = file("src/B.kt")

        val organized = organizeFilesForReview(listOf(lock, deleted, codeA, codeB))
        assertEquals(
            listOf("src/A.kt", "src/B.kt", "old/Unused.kt", "yarn.lock"),
            organized.map { it.file.filename }
        )
        assertEquals(
            listOf(
                ReviewFileCategory.PRIMARY,
                ReviewFileCategory.PRIMARY,
                ReviewFileCategory.DELETION_ONLY,
                ReviewFileCategory.LOCK_OR_GENERATED
            ),
            organized.map { it.category }
        )
        assertEquals(listOf(false, false, true, true), organized.map { it.autoCollapsed })
    }

    @Test
    fun findsNextUnviewedFileWithWrapAround() {
        val entries = organizeFilesForReview(
            listOf(file("a.kt"), file("b.kt"), file("c.kt"))
        )
        val states = mapOf(
            "a.kt" to FileViewedState.UNVIEWED,
            "b.kt" to FileViewedState.VIEWED,
            "c.kt" to FileViewedState.VIEWED
        )
        assertEquals(0, findNextUnviewedFileIndex(entries, states, currentIndex = 1))
        assertEquals(3, countViewedFiles(entries, mapOf("a.kt" to FileViewedState.VIEWED, "b.kt" to FileViewedState.VIEWED, "c.kt" to FileViewedState.VIEWED)))
        assertNull(findNextUnviewedFileIndex(entries, mapOf("a.kt" to FileViewedState.VIEWED, "b.kt" to FileViewedState.VIEWED, "c.kt" to FileViewedState.VIEWED), 0))
    }

    @Test
    fun findsFirstUnviewedFileWhenStartingReviewMode() {
        val entries = organizeFilesForReview(
            listOf(file("a.kt"), file("b.kt"), file("c.kt"))
        )
        // Regression test for #110: initial scan (currentIndex = -1) must start at index 0, not index 1.
        assertEquals(0, findNextUnviewedFileIndex(entries, emptyMap(), currentIndex = -1))

        val firstViewed = mapOf("a.kt" to FileViewedState.VIEWED)
        assertEquals(1, findNextUnviewedFileIndex(entries, firstViewed, currentIndex = -1))

        val single = organizeFilesForReview(listOf(file("only.kt")))
        assertEquals(0, findNextUnviewedFileIndex(single, emptyMap(), currentIndex = -1))

        val allViewed = mapOf(
            "a.kt" to FileViewedState.VIEWED,
            "b.kt" to FileViewedState.VIEWED,
            "c.kt" to FileViewedState.VIEWED
        )
        assertNull(findNextUnviewedFileIndex(entries, allViewed, currentIndex = -1))
    }

    @Test
    fun buildsSuggestedChangeMarkdownAndHandlesBackticks() {
        assertEquals(
            "```suggestion\nval x = 2\n```",
            buildSuggestedChangeComment("", "val x = 2\n")
        )
        assertEquals(
            "Use constant\n\n````suggestion\nval md = \"```\"\n````",
            buildSuggestedChangeComment("  Use constant ", "val md = \"```\"")
        )
    }

    @Test
    fun collectsLineRangeForSuggestionStoppingAtRemovedLine() {
        val hunk = DiffHunk(
            header = "@@ -1,4 +1,4 @@",
            oldStart = 1,
            oldCount = 4,
            newStart = 1,
            newCount = 4,
            lines = listOf(
                DiffLine(DiffLineKind.CONTEXT, "line1", 1, 1),
                DiffLine(DiffLineKind.REMOVED, "old2", 2, null),
                DiffLine(DiffLineKind.ADDED, "new2", null, 2),
                DiffLine(DiffLineKind.ADDED, "new3", null, 3)
            )
        )

        val (startLine, collected) = collectLineRangeForSuggestion(hunk, endLineIndex = 3, lineCount = 3)
        assertEquals(2, startLine)
        assertEquals(listOf("new2", "new3"), collected.map { it.content })
    }

    @Test
    fun mergesThreadsAndPendingCommentsForFileByLine() {
        val user = UserSummary("alice", "")
        val pendingComment = PullReviewComment(
            id = "c1",
            path = "src/A.kt",
            line = 10,
            diffSide = "RIGHT",
            body = "draft",
            author = user,
            createdAt = "",
            isPending = true
        )
        val fileComment = PullReviewComment(
            id = "c2",
            path = "src/A.kt",
            line = null,
            subjectType = "FILE",
            body = "file note",
            author = user,
            createdAt = "",
            isPending = false
        )
        val syncState = PullReviewSyncState(
            pendingReview = PendingPullReview(id = "r1", comments = listOf(pendingComment)),
            threads = listOf(
                PullReviewThread(id = "t1", path = "src/A.kt", line = 10, diffSide = "RIGHT", comments = listOf(pendingComment)),
                PullReviewThread(id = "t2", path = "src/A.kt", line = null, subjectType = "FILE", comments = listOf(fileComment))
            )
        )

        val grouped = collectReviewCommentsForFile(syncState, "src/A.kt")
        assertEquals(1, grouped[10]?.size)
        assertEquals(1, grouped[null]?.size)
    }

    private fun reviewComment(
        id: String,
        body: String = "comment",
        isPending: Boolean = false,
        viewerCanUpdate: Boolean = false
    ) = PullReviewComment(
        id = id,
        path = "src/A.kt",
        line = 10,
        diffSide = "RIGHT",
        body = body,
        author = UserSummary("alice", ""),
        createdAt = "2026-12-19T00:00:00Z",
        isPending = isPending,
        viewerCanUpdate = viewerCanUpdate,
        viewerCanDelete = viewerCanUpdate
    )

    private fun reviewThread(
        id: String,
        comments: List<PullReviewComment>,
        isResolved: Boolean = false,
        canReply: Boolean = false,
        canResolve: Boolean = false,
        canUnresolve: Boolean = false,
        subjectType: String = "LINE"
    ) = PullReviewThread(
        id = id,
        path = "src/A.kt",
        line = if (subjectType == "FILE") null else 10,
        diffSide = "RIGHT",
        subjectType = subjectType,
        isResolved = isResolved,
        viewerCanReply = canReply,
        viewerCanResolve = canResolve,
        viewerCanUnresolve = canUnresolve,
        comments = comments
    )

    @Test
    fun filtersActionablePublishedThreadsAndPartitionsPendingOnlyThreads() {
        val pendingOnly = reviewThread("t-pending", listOf(reviewComment("c-pending", isPending = true)))
        val published = reviewThread("t-published", listOf(reviewComment("c-published")))
        val mixed = reviewThread(
            "t-mixed",
            listOf(reviewComment("c-published-2"), reviewComment("c-pending-reply", isPending = true))
        )
        val blankId = reviewThread("", listOf(reviewComment("c-blank")))
        val fileThread = reviewThread(
            "t-file",
            listOf(reviewComment("c-file")),
            subjectType = "FILE"
        )
        val all = listOf(pendingOnly, published, mixed, blankId, fileThread)

        assertFalse(isPublishedActionableThread(pendingOnly))
        assertFalse(isPublishedActionableThread(blankId))
        assertTrue(isPublishedActionableThread(published))
        assertTrue(isPublishedActionableThread(mixed))
        assertTrue(isPublishedActionableThread(fileThread))
        assertEquals(
            listOf("t-published", "t-mixed", "t-file"),
            actionablePublishedThreads(all).map { it.id }
        )
    }

    @Test
    fun gatesThreadActionsByPublishedStateAndViewerPermissions() {
        val published = listOf(reviewComment("c1"))
        val pendingOnly = listOf(reviewComment("c1", isPending = true))

        val replyOnly = reviewThreadActionPermissions(
            reviewThread("t1", published, canReply = true, canResolve = false, canUnresolve = true),
            githubActionsEnabled = true
        )
        assertTrue(replyOnly.canReply)
        assertNull(replyOnly.resolutionAction)
        assertTrue(replyOnly.hasAnyAction)

        val resolveOnly = reviewThreadActionPermissions(
            reviewThread("t1", published, isResolved = false, canResolve = true),
            githubActionsEnabled = true
        )
        assertFalse(resolveOnly.canReply)
        assertEquals(ReviewThreadResolutionAction.RESOLVE, resolveOnly.resolutionAction)
        assertTrue(resolveOnly.hasAnyAction)

        val unresolveOnly = reviewThreadActionPermissions(
            reviewThread("t1", published, isResolved = true, canResolve = true, canUnresolve = true),
            githubActionsEnabled = true
        )
        assertEquals(ReviewThreadResolutionAction.UNRESOLVE, unresolveOnly.resolutionAction)

        val resolvedWithoutUnresolve = reviewThreadActionPermissions(
            reviewThread("t1", published, isResolved = true, canResolve = true, canUnresolve = false),
            githubActionsEnabled = true
        )
        assertFalse(resolvedWithoutUnresolve.hasAnyAction)

        val pending = reviewThreadActionPermissions(
            reviewThread("t-pending", pendingOnly, canReply = true, canResolve = true, canUnresolve = true),
            githubActionsEnabled = true
        )
        assertFalse(pending.canReply)
        assertNull(pending.resolutionAction)
        assertFalse(pending.hasAnyAction)

        val blankId = reviewThreadActionPermissions(
            reviewThread("", published, canReply = true, canResolve = true),
            githubActionsEnabled = true
        )
        assertFalse(blankId.hasAnyAction)

        val nonGitHub = reviewThreadActionPermissions(
            reviewThread("t1", published, canReply = true, canResolve = true, canUnresolve = true),
            githubActionsEnabled = false
        )
        assertFalse(nonGitHub.hasAnyAction)
    }

    @Test
    fun appendsReturnedReplyWithThreadContextAndSurvivesFailedRefresh() {
        val originalComment = reviewComment("c1", body = "Original")
        val thread = reviewThread("PRRT_1", listOf(originalComment), canReply = true)
        val otherThread = reviewThread("PRRT_2", listOf(reviewComment("c-other")))
        val state = PullReviewSyncState(threads = listOf(thread, otherThread))
        val rawReply = PullReviewComment(
            id = "c2",
            path = "",
            body = "Reply body",
            author = UserSummary("reviewer", ""),
            createdAt = "2026-12-19T00:01:00Z",
            isPending = true,
            viewerCanUpdate = true,
            viewerCanDelete = true
        )

        val normalized = normalizeThreadReplyComment(thread, rawReply)
        val updated = appendThreadReplyComment(state, thread.id, normalized)
        val updatedThread = updated.threads.first { it.id == "PRRT_1" }
        assertEquals(listOf("c1", "c2"), updatedThread.comments.map { it.id })
        val appended = updatedThread.comments.last()
        assertEquals("src/A.kt", appended.path)
        assertEquals(10, appended.line)
        assertEquals("RIGHT", appended.diffSide)
        assertEquals("LINE", appended.subjectType)
        assertTrue(appended.isPending, "A reply attached to the viewer's pending review must stay pending")
        assertEquals("Reply body", appended.body)
        assertEquals("2026-12-19T00:01:00Z", appended.createdAt)
        assertEquals("reviewer", appended.author.login)
        assertTrue(appended.viewerCanUpdate)
        assertTrue(appended.viewerCanDelete)
        assertEquals(originalComment, updatedThread.comments.first())
        assertEquals(otherThread, updated.threads.first { it.id == "PRRT_2" })

        // Duplicate ids from a retried append are ignored.
        assertEquals(updated, appendThreadReplyComment(updated, thread.id, normalized))
    }

    @Test
    fun pendingReplyMirrorsIntoPendingReviewAndEnablesCommentReviewSubmit() {
        val thread = reviewThread("PRRT_1", listOf(reviewComment("c1")), canReply = true)
        val pendingReview = PendingPullReview(id = "PRR_pending", comments = emptyList())
        val state = PullReviewSyncState(pendingReview = pendingReview, threads = listOf(thread))
        val rawPendingReply = reviewComment("c2", body = "Pending reply", isPending = true)

        assertFalse(
            canSubmitPullReview(ReviewEvent.COMMENT, summaryBody = "", pendingComments = state.pendingReview?.comments.orEmpty())
        )

        val normalized = normalizeThreadReplyComment(thread, rawPendingReply)
        val updated = appendThreadReplyComment(state, thread.id, normalized)
        val mirrored = updated.pendingReview?.comments.orEmpty()
        assertEquals(listOf("c2"), mirrored.map { it.id })
        assertEquals("Pending reply", mirrored.single().body)
        assertTrue(mirrored.single().isPending)
        assertTrue(canSubmitPullReview(ReviewEvent.COMMENT, summaryBody = "", pendingComments = mirrored))

        // Duplicate pending reply append does not duplicate the pending-review entry.
        assertEquals(updated, appendThreadReplyComment(updated, thread.id, normalized))

        // A published reply is not mirrored into pending review drafts.
        val publishedState = PullReviewSyncState(pendingReview = pendingReview, threads = listOf(thread))
        val published = appendThreadReplyComment(
            publishedState,
            thread.id,
            reviewComment("c3", body = "Published", isPending = false)
        )
        assertTrue(published.pendingReview?.comments.orEmpty().isEmpty())

        // Without a pending review (e.g. reply attached to published review) no draft is invented.
        val noPendingState = PullReviewSyncState(threads = listOf(thread))
        val unattached = appendThreadReplyComment(noPendingState, thread.id, normalized)
        assertNull(unattached.pendingReview)
        assertEquals(listOf("c1", "c2"), unattached.threads.single().comments.map { it.id })
    }

    @Test
    fun normalizeThreadReplyCommentPreservesPendingFlagForBothStates() {
        val thread = reviewThread("PRRT_1", listOf(reviewComment("c1")))
        val pendingReply = reviewComment("c2", body = "Draft reply", isPending = true)
        val publishedReply = reviewComment("c3", body = "Published reply", isPending = false)

        assertTrue(normalizeThreadReplyComment(thread, pendingReply).isPending)
        assertFalse(normalizeThreadReplyComment(thread, publishedReply).isPending)
    }

    @Test
    fun mergeRefreshReattachesLocallyAppendedReplyMissingFromTruncatedSnapshot() {
        val thread = reviewThread(
            "PRRT_1",
            (1..20).map { reviewComment("old-$it", body = "comment $it") },
            canReply = true
        )
        val newReply = reviewComment("new-21", body = "Just posted", isPending = true)
        val pendingReview = PendingPullReview(id = "PRR_pending", comments = emptyList())
        val optimistic = PullReviewSyncState(
            pendingReview = pendingReview.copy(comments = listOf(newReply)),
            threads = listOf(thread.copy(comments = thread.comments + newReply))
        )
        val localReplies = mapOf("PRRT_1" to listOf(newReply))

        // Snapshot still only contains the previous 20 comments (reply missing).
        val merged = mergeReviewSyncRefreshWithLocalReplies(
            refreshed = PullReviewSyncState(pendingReview = pendingReview, threads = listOf(thread)),
            pendingLocalReplies = localReplies
        )
        val mergedThread = merged.state.threads.single()
        assertEquals(21, mergedThread.comments.size)
        assertEquals("new-21", mergedThread.comments.last().id)
        assertTrue(mergedThread.comments.last().isPending)
        assertEquals(listOf("new-21"), merged.pendingLocalReplies["PRRT_1"]?.map { it.id })
        assertEquals(listOf("new-21"), merged.state.pendingReview?.comments?.map { it.id })

        // A later snapshot that includes the reply clears the local retention entry.
        val confirmed = mergeReviewSyncRefreshWithLocalReplies(
            refreshed = optimistic,
            pendingLocalReplies = merged.pendingLocalReplies
        )
        assertEquals(optimistic, confirmed.state)
        assertTrue(confirmed.pendingLocalReplies.isEmpty())
    }

    @Test
    fun actionableThreadsByLineFiltersPendingOnlyThreadsAndGroupsFileThreads() {
        val pendingOnly = reviewThread(
            "t-pending",
            listOf(reviewComment("c-pending", isPending = true)),
            canReply = true,
            canResolve = true
        )
        val lineTen = reviewThread("t-line-10", listOf(reviewComment("c10")))
        val fileThread = reviewThread(
            "t-file",
            listOf(reviewComment("c-file")),
            subjectType = "FILE"
        )
        val otherFileThread = reviewThread("t-other", listOf(reviewComment("c-other"))).copy(path = "src/B.kt")
        val state = PullReviewSyncState(threads = listOf(pendingOnly, lineTen, fileThread, otherFileThread))

        val grouped = actionableThreadsByLine(state, "src/A.kt")
        assertEquals(setOf(10, null), grouped.keys)
        assertEquals(listOf("t-line-10"), grouped[10]?.map { it.id })
        assertEquals(listOf("t-file"), grouped[null]?.map { it.id })
    }

    @Test
    fun deletingPendingReplyDropsLocalRetentionSoRefreshCannotResurrectIt() {
        val pendingA = reviewComment("pending-a", body = "Delete me", isPending = true)
        val pendingB = reviewComment("pending-b", body = "Keep me", isPending = true)
        val retention = mapOf("PRRT_1" to listOf(pendingA, pendingB))

        val afterDeleteA = removePendingLocalReply(retention, pendingA.id)
        assertEquals(listOf("pending-b"), afterDeleteA["PRRT_1"]?.map { it.id })

        val afterDeleteAll = removePendingLocalReply(afterDeleteA, pendingB.id)
        assertTrue(afterDeleteAll.isEmpty())
        assertEquals(retention, removePendingLocalReply(retention, "missing-id"))

        // A later server snapshot omitting the deleted reply must not re-attach it.
        val snapshot = PullReviewSyncState(
            threads = listOf(reviewThread("PRRT_1", listOf(reviewComment("c1"))))
        )
        val merged = mergeReviewSyncRefreshWithLocalReplies(snapshot, afterDeleteAll)
        assertEquals(listOf("c1"), merged.state.threads.single().comments.map { it.id })
        assertTrue(merged.state.pendingReview == null)
        assertTrue(merged.pendingLocalReplies.isEmpty())
    }

    @Test
    fun submitAndDiscardDropPendingRepliesButRetainPublishedReplies() {
        val pendingReply = reviewComment("pending-reply", body = "Draft reply", isPending = true)
        val publishedReply = reviewComment("published-reply", body = "Posted reply", isPending = false)
        val retention = mapOf(
            "PRRT_1" to listOf(pendingReply),
            "PRRT_2" to listOf(publishedReply)
        )

        val kept = dropPendingLocalReplies(retention)
        assertNull(kept["PRRT_1"], "Pending replies must be dropped after submit/discard")
        assertEquals(listOf("published-reply"), kept["PRRT_2"]?.map { it.id })
        assertTrue(dropPendingLocalReplies(emptyMap()).isEmpty())

        val snapshot = PullReviewSyncState(
            threads = listOf(
                reviewThread("PRRT_1", listOf(reviewComment("c1"))),
                reviewThread("PRRT_2", listOf(reviewComment("c2")))
            )
        )
        val merged = mergeReviewSyncRefreshWithLocalReplies(snapshot, kept)
        assertEquals(listOf("c1"), merged.state.threads.first { it.id == "PRRT_1" }.comments.map { it.id })
        assertEquals(
            listOf("c2", "published-reply"),
            merged.state.threads.first { it.id == "PRRT_2" }.comments.map { it.id }
        )
        assertEquals(listOf("published-reply"), merged.pendingLocalReplies["PRRT_2"]?.map { it.id })
        assertNull(merged.pendingLocalReplies["PRRT_1"])
    }

    @Test
    fun updatePendingLocalReplyBodyKeepsRetentionInSyncWithEditedBody() {
        val editedReply = reviewComment("pending-reply", body = "Before edit", isPending = true)
        val otherReply = reviewComment("other-reply", body = "Untouched", isPending = true)
        val retention = mapOf("PRRT_1" to listOf(editedReply, otherReply))

        val updated = updatePendingLocalReplyBody(retention, "pending-reply", "After edit")
        assertEquals(listOf("After edit", "Untouched"), updated["PRRT_1"]?.map { it.body })
        assertEquals(listOf("After edit", "Untouched"), updated.getValue("PRRT_1").map { it.body })
        assertTrue(updatePendingLocalReplyBody(retention, "missing", "Nope") === retention)
        assertTrue(updatePendingLocalReplyBody(retention, "pending-reply", "Before edit") === retention)

        val snapshot = PullReviewSyncState(
            threads = listOf(reviewThread("PRRT_1", listOf(reviewComment("c1"))))
        )
        val merged = mergeReviewSyncRefreshWithLocalReplies(snapshot, updated)
        val reattached = merged.state.threads.single().comments.first { it.id == "pending-reply" }
        assertEquals("After edit", reattached.body)
    }
}
