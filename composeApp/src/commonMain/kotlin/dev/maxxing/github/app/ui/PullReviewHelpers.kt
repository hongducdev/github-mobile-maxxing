package dev.maxxing.github.app.ui

import dev.maxxing.github.model.DiffHunk
import dev.maxxing.github.model.DiffLine
import dev.maxxing.github.model.DiffLineKind
import dev.maxxing.github.model.FileChangeStatus
import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.PullFileChange
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.ReviewEvent

enum class ReviewFileCategory {
    PRIMARY,
    DELETION_ONLY,
    LOCK_OR_GENERATED
}

data class ReviewFileEntry(
    val file: PullFileChange,
    val category: ReviewFileCategory,
    val autoCollapsed: Boolean
)

private val EXACT_LOCK_FILENAMES = setOf(
    "package-lock.json",
    "yarn.lock",
    "pnpm-lock.yaml",
    "gemfile.lock",
    "podfile.lock",
    "cargo.lock",
    "poetry.lock",
    "composer.lock",
    "uv.lock",
    "flake.lock",
    "pubspec.lock",
    "gradle.lockfile",
    "mix.lock",
    "packages.resolved",
    "npm-shrinkwrap.json"
)

private val GENERATED_FILENAME_SUFFIXES = listOf(
    ".lock",
    ".lockb",
    ".lockfile",
    ".min.js",
    ".min.css",
    ".js.map",
    ".css.map",
    ".pb.go",
    ".pb.swift",
    ".pb.kt",
    ".g.dart",
    ".freezed.dart",
    ".gr.dart",
    ".snap"
)

private val GENERATED_PATH_SEGMENTS = listOf(
    "/generated/",
    "/__snapshots__/",
    "/node_modules/"
)

/**
 * Returns true for lockfiles, minified bundles, snapshot files, and generated artifacts
 * that add noise during mobile one-handed code review.
 */
fun isLockOrGeneratedFile(filename: String): Boolean {
    val normalized = filename.trim().replace('\\', '/').lowercase()
    if (normalized.isEmpty()) return false
    val base = normalized.substringAfterLast('/')
    if (base in EXACT_LOCK_FILENAMES) return true
    if (GENERATED_FILENAME_SUFFIXES.any { base.endsWith(it) }) return true
    if (base.contains(".generated.") || base.contains(".gen.")) return true
    if (base.startsWith("generated") && (base.endsWith(".kt") || base.endsWith(".java") || base.endsWith(".ts"))) {
        return true
    }
    if (GENERATED_PATH_SEGMENTS.any { segment -> normalized.contains(segment) || normalized.startsWith(segment.removePrefix("/")) }) {
        return true
    }
    return false
}

/**
 * Returns true when a file only deletes code (or is removed altogether) so it can be
 * folded and placed after active code additions/modifications.
 */
fun isDeletionOnlyFile(file: PullFileChange): Boolean {
    if (file.status == FileChangeStatus.REMOVED) return true
    if (file.additions > 0 || file.deletions == 0) return false
    if (file.hunks.isEmpty()) return true
    return file.hunks.all { hunk -> hunk.lines.none { it.kind == DiffLineKind.ADDED } }
}

/**
 * Orders changed files for mobile review:
 * 1. Primary code/content files (original order)
 * 2. Deletion-only files (original order, auto-collapsed)
 * 3. Lock/generated files (original order, auto-collapsed)
 */
fun organizeFilesForReview(files: List<PullFileChange>): List<ReviewFileEntry> {
    if (files.isEmpty()) return emptyList()
    val primary = mutableListOf<ReviewFileEntry>()
    val deletions = mutableListOf<ReviewFileEntry>()
    val generated = mutableListOf<ReviewFileEntry>()

    for (file in files) {
        when {
            isLockOrGeneratedFile(file.filename) -> {
                generated += ReviewFileEntry(
                    file = file,
                    category = ReviewFileCategory.LOCK_OR_GENERATED,
                    autoCollapsed = true
                )
            }
            isDeletionOnlyFile(file) -> {
                deletions += ReviewFileEntry(
                    file = file,
                    category = ReviewFileCategory.DELETION_ONLY,
                    autoCollapsed = true
                )
            }
            else -> {
                primary += ReviewFileEntry(
                    file = file,
                    category = ReviewFileCategory.PRIMARY,
                    autoCollapsed = file.patch == null
                )
            }
        }
    }
    return primary + deletions + generated
}

fun countViewedFiles(
    entries: List<ReviewFileEntry>,
    viewedStates: Map<String, FileViewedState>
): Int = entries.count { viewedStates[it.file.filename] == FileViewedState.VIEWED }

/**
 * Finds the next file not yet marked VIEWED after [currentIndex], wrapping around to earlier
 * files if everything after [currentIndex] is already viewed. Returns null when every file is viewed.
 */
fun findNextUnviewedFileIndex(
    entries: List<ReviewFileEntry>,
    viewedStates: Map<String, FileViewedState>,
    currentIndex: Int
): Int? {
    if (entries.isEmpty()) return null
    val start = if (currentIndex < 0) -1 else currentIndex.coerceAtMost(entries.lastIndex)
    for (offset in 1..entries.size) {
        val candidate = (start + offset) % entries.size
        if (viewedStates[entries[candidate].file.filename] != FileViewedState.VIEWED) {
            return candidate
        }
    }
    return null
}

/**
 * Extracts `(lineNumber, diffSide)` for GitHub review comments from a [DiffLine].
 * `REMOVED` lines target `"LEFT"` with `oldLineNumber`; `ADDED` and `CONTEXT` lines target `"RIGHT"` with `newLineNumber`.
 */
fun extractDiffLineNumberAndSide(line: DiffLine): Pair<Int, String>? {
    if (line.kind == DiffLineKind.META) return null
    return if (line.kind == DiffLineKind.REMOVED) {
        line.oldLineNumber?.let { it to "LEFT" }
    } else {
        line.newLineNumber?.let { it to "RIGHT" }
    }
}

/**
 * Collects up to [lineCount] contiguous lines ending at [endLineIndex] on the same diff side
 * (`RIGHT` for `ADDED`/`CONTEXT`, or single `LEFT` line for `REMOVED`) so Suggested Changes
 * pre-fills cleanly and supports multi-line suggestions.
 */
fun collectLineRangeForSuggestion(
    hunk: DiffHunk,
    endLineIndex: Int,
    lineCount: Int = 1
): Pair<Int?, List<DiffLine>> {
    val lines = hunk.lines
    if (endLineIndex !in lines.indices) return null to emptyList()
    val endLine = lines[endLineIndex]
    val targetSide = extractDiffLineNumberAndSide(endLine)?.second ?: return null to emptyList()
    if (targetSide == "LEFT") {
        // GitHub suggestions apply to the head (RIGHT) side; fall back to single-line content for reference.
        return endLine.oldLineNumber to listOf(endLine)
    }

    val clampedCount = lineCount.coerceAtLeast(1)
    val collected = mutableListOf<DiffLine>()
    var idx = endLineIndex
    while (idx >= 0 && collected.size < clampedCount) {
        val candidate = lines[idx]
        if (candidate.kind == DiffLineKind.ADDED || candidate.kind == DiffLineKind.CONTEXT) {
            if (candidate.newLineNumber != null) {
                collected.add(0, candidate)
            } else {
                break
            }
        } else {
            break
        }
        idx--
    }
    val startLineNum = collected.firstOrNull()?.newLineNumber
    return startLineNum to collected
}

/**
 * Formats a GitHub Suggested Change Markdown block (` ```suggestion `) with optional explanatory [note].
 * Uses a 4-backtick fence if [suggestedCode] itself contains triple backticks.
 */
fun buildSuggestedChangeComment(note: String, suggestedCode: String): String {
    val normalizedCode = suggestedCode.trimEnd('\r', '\n')
    val fence = if ("```" in normalizedCode) "````" else "```"
    val suggestionBlock = "$fence" + "suggestion\n$normalizedCode\n$fence"
    val cleanNote = note.trim()
    return if (cleanNote.isEmpty()) {
        suggestionBlock
    } else {
        "$cleanNote\n\n$suggestionBlock"
    }
}

/**
 * A review thread is actionable only once it is published (has a non-blank node id and at least
 * one non-pending comment). Threads belonging only to the viewer's pending review are drafts and
 * must keep draft edit/delete behavior without thread actions.
 */
fun isPublishedActionableThread(thread: PullReviewThread): Boolean =
    thread.id.isNotBlank() && thread.comments.any { !it.isPending }

fun actionablePublishedThreads(threads: List<PullReviewThread>): List<PullReviewThread> =
    threads.filter(::isPublishedActionableThread)

enum class ReviewThreadResolutionAction {
    RESOLVE,
    UNRESOLVE
}

data class ReviewThreadActionPermissions(
    val canReply: Boolean = false,
    val resolutionAction: ReviewThreadResolutionAction? = null
) {
    val hasAnyAction: Boolean get() = canReply || resolutionAction != null
}

/**
 * Combines GitHub's per-thread permissions with provider capability gating. Pending-only threads
 * never expose thread actions, and an already-resolved thread only allows Unresolve (and vice versa).
 */
fun reviewThreadActionPermissions(
    thread: PullReviewThread,
    githubActionsEnabled: Boolean
): ReviewThreadActionPermissions {
    if (!githubActionsEnabled || !isPublishedActionableThread(thread)) {
        return ReviewThreadActionPermissions()
    }
    val resolutionAction = when {
        !thread.isResolved && thread.viewerCanResolve -> ReviewThreadResolutionAction.RESOLVE
        thread.isResolved && thread.viewerCanUnresolve -> ReviewThreadResolutionAction.UNRESOLVE
        else -> null
    }
    return ReviewThreadActionPermissions(
        canReply = thread.viewerCanReply,
        resolutionAction = resolutionAction
    )
}

/**
 * Normalizes a reply returned by `addPullRequestReviewThreadReply` into the same thread context
 * (path, line, side). The pending flag is preserved: when the viewer has a pending review GitHub
 * attaches the reply to it, so local state must keep the Pending badge and draft actions.
 */
fun normalizeThreadReplyComment(
    thread: PullReviewThread,
    comment: PullReviewComment
): PullReviewComment = comment.copy(
    path = comment.path.ifBlank { thread.path },
    line = comment.line ?: thread.line,
    originalLine = comment.originalLine ?: thread.originalLine,
    startLine = comment.startLine ?: thread.startLine,
    diffSide = comment.diffSide?.takeIf { it.isNotBlank() } ?: thread.diffSide,
    subjectType = comment.subjectType.ifBlank { thread.subjectType }
)

private fun mirrorPendingReply(
    state: PullReviewSyncState,
    comment: PullReviewComment
): PullReviewSyncState {
    if (!comment.isPending) return state
    val pending = state.pendingReview ?: return state
    if (comment.id.isNotBlank() && pending.comments.any { it.id == comment.id }) return state
    return state.copy(pendingReview = pending.copy(comments = pending.comments + comment))
}

fun appendThreadReplyComment(
    state: PullReviewSyncState,
    threadId: String,
    comment: PullReviewComment
): PullReviewSyncState {
    val updatedThreads = state.threads.map { existing ->
        if (existing.id != threadId) {
            existing
        } else if (comment.id.isNotBlank() && existing.comments.any { it.id == comment.id }) {
            existing
        } else {
            existing.copy(comments = existing.comments + comment)
        }
    }
    return mirrorPendingReply(state.copy(threads = updatedThreads), comment)
}

/**
 * Whether the submit-review action can run for the selected event. Pending drafts, including
 * inline replies attached to the pending review, satisfy COMMENT event requirements.
 */
fun canSubmitPullReview(
    event: ReviewEvent,
    summaryBody: String,
    pendingComments: List<PullReviewComment>
): Boolean = event == ReviewEvent.APPROVE ||
    summaryBody.isNotBlank() ||
    pendingComments.isNotEmpty()

fun applyThreadResolution(
    state: PullReviewSyncState,
    threadId: String,
    isResolved: Boolean
): PullReviewSyncState = state.copy(
    threads = state.threads.map { existing ->
        if (existing.id == threadId) existing.copy(isResolved = isResolved) else existing
    }
)

/**
 * Drops locally retained replies that belonged to a pending review once that review is submitted
 * or discarded. Already-published local replies stay retained until a server snapshot confirms them.
 */
fun dropPendingLocalReplies(
    pendingLocalReplies: Map<String, List<PullReviewComment>>
): Map<String, List<PullReviewComment>> {
    if (pendingLocalReplies.isEmpty()) return pendingLocalReplies
    return pendingLocalReplies.mapNotNull { (threadId, replies) ->
        val remaining = replies.filterNot { it.isPending }
        if (remaining.isEmpty()) null else threadId to remaining
    }.toMap()
}

/**
 * Applies an edited pending comment body to locally retained replies so a later truncated server
 * snapshot cannot re-attach the stale body.
 */
fun updatePendingLocalReplyBody(
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    commentId: String,
    body: String
): Map<String, List<PullReviewComment>> {
    if (pendingLocalReplies.isEmpty() || commentId.isBlank()) return pendingLocalReplies
    var changed = false
    val updated = pendingLocalReplies.mapValues { (_, replies) ->
        replies.map { reply ->
            if (reply.id == commentId && reply.body != body) {
                changed = true
                reply.copy(body = body)
            } else {
                reply
            }
        }
    }
    return if (changed) updated else pendingLocalReplies
}

/**
 * Drops a deleted/discarded pending comment from local reply retention so a later server snapshot
 * cannot re-attach it as a "missing" just-posted reply.
 */
fun removePendingLocalReply(
    pendingLocalReplies: Map<String, List<PullReviewComment>>,
    commentId: String
): Map<String, List<PullReviewComment>> {
    if (pendingLocalReplies.isEmpty()) return pendingLocalReplies
    return pendingLocalReplies.mapNotNull { (threadId, replies) ->
        val remaining = replies.filterNot { it.id == commentId }
        if (remaining.isEmpty()) null else threadId to remaining
    }.toMap()
}

data class ReviewSyncMergeResult(
    val state: PullReviewSyncState,
    val pendingLocalReplies: Map<String, List<PullReviewComment>>
)

/**
 * Applies a fresh sync snapshot while re-attaching locally appended replies that the server
 * snapshot does not yet contain (for example a reply beyond a truncated newest-comments page).
 * Replies present in the snapshot are dropped from [pendingLocalReplies].
 */
fun mergeReviewSyncRefreshWithLocalReplies(
    refreshed: PullReviewSyncState,
    pendingLocalReplies: Map<String, List<PullReviewComment>>
): ReviewSyncMergeResult {
    if (pendingLocalReplies.isEmpty()) {
        return ReviewSyncMergeResult(state = refreshed, pendingLocalReplies = emptyMap())
    }
    val remaining = linkedMapOf<String, List<PullReviewComment>>()
    var merged = refreshed
    pendingLocalReplies.forEach { (threadId, replies) ->
        val validReplies = replies.filter { it.id.isNotBlank() }
        if (validReplies.isEmpty()) return@forEach
        val thread = merged.threads.firstOrNull { it.id == threadId }
        if (thread == null) {
            remaining[threadId] = validReplies
            return@forEach
        }
        val existingIds = thread.comments.mapTo(HashSet()) { it.id }
        val missing = validReplies.filter { it.id !in existingIds }
        if (missing.isNotEmpty()) {
            merged = merged.copy(
                threads = merged.threads.map { existing ->
                    if (existing.id == threadId) {
                        existing.copy(comments = existing.comments + missing)
                    } else {
                        existing
                    }
                }
            )
            missing.forEach { reply -> merged = mirrorPendingReply(merged, reply) }
            remaining[threadId] = missing
        }
    }
    return ReviewSyncMergeResult(state = merged, pendingLocalReplies = remaining)
}

/**
 * Filters published actionable threads for [filename] and groups them by target line
 * (`null` for file-level threads). Pending-only draft threads are excluded.
 */
fun actionableThreadsByLine(
    syncState: PullReviewSyncState,
    filename: String
): Map<Int?, List<PullReviewThread>> =
    actionablePublishedThreads(syncState.threads.filter { it.path == filename })
        .groupBy { if (it.subjectType == "FILE") null else (it.line ?: it.originalLine) }

/**
 * Indexes all pending + submitted comments for a given [filename] by target line number (`null` for file-level).
 */
fun collectReviewCommentsForFile(
    syncState: PullReviewSyncState?,
    filename: String
): Map<Int?, List<PullReviewComment>> {
    if (syncState == null) return emptyMap()
    val byId = linkedMapOf<String, PullReviewComment>()
    syncState.threads
        .filter { it.path == filename }
        .forEach { thread ->
            thread.comments.forEach { comment ->
                byId[comment.id] = comment.copy(
                    line = comment.line ?: thread.line,
                    originalLine = comment.originalLine ?: thread.originalLine,
                    diffSide = comment.diffSide ?: thread.diffSide
                )
            }
        }
    syncState.pendingReview?.comments
        .orEmpty()
        .filter { it.path == filename }
        .forEach { comment ->
            byId[comment.id] = comment
        }
    return byId.values.groupBy { comment ->
        if (comment.subjectType == "FILE") null else (comment.line ?: comment.originalLine)
    }
}
