package dev.maxxing.github.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.ArrowRight
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.ChevronDown
import com.composables.icons.lucide.CircleCheck
import com.composables.icons.lucide.CircleDot
import com.composables.icons.lucide.Eye
import com.composables.icons.lucide.FileCode
import com.composables.icons.lucide.GitMerge
import com.composables.icons.lucide.ListChecks
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.MessageSquare
import com.composables.icons.lucide.MessageSquarePlus
import com.composables.icons.lucide.Minus
import com.composables.icons.lucide.Paperclip
import com.composables.icons.lucide.Pencil
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.Send
import com.composables.icons.lucide.Sparkles
import com.composables.icons.lucide.Trash2
import com.composables.icons.lucide.Undo2
import com.composables.icons.lucide.X
import dev.maxxing.github.app.AppContainer
import dev.maxxing.github.app.IssuePullTarget
import dev.maxxing.github.app.attachments.EditorAttachmentController
import dev.maxxing.github.model.CheckRunSummary
import dev.maxxing.github.model.DiffHunk
import dev.maxxing.github.model.DiffLine
import dev.maxxing.github.model.DiffLineKind
import dev.maxxing.github.model.FileChangeStatus
import dev.maxxing.github.model.FileViewedState
import dev.maxxing.github.model.IssueOrPullDetail
import dev.maxxing.github.model.IssueOrPullState
import dev.maxxing.github.model.MergeMethod
import dev.maxxing.github.model.PullFileChange
import dev.maxxing.github.model.PullReviewComment
import dev.maxxing.github.model.PullReviewSyncState
import dev.maxxing.github.model.PullReviewThread
import dev.maxxing.github.model.ReviewEvent
import dev.maxxing.github.ui.components.DiffLineRow
import dev.maxxing.github.ui.components.ExpressiveStatusPill
import dev.maxxing.github.ui.components.GitHubMarkdown
import dev.maxxing.github.ui.components.MaxxingConnectedButtonGroup
import dev.maxxing.github.ui.components.MaxxingFloatingToolbar
import dev.maxxing.github.ui.components.MaxxingFloatingToolbarDefaults
import dev.maxxing.github.ui.components.MaxxingPredictiveBackContainer
import dev.maxxing.github.ui.components.MaxxingSplitActionButton
import dev.maxxing.github.ui.components.MaxxingWavyProgress
import dev.maxxing.github.ui.components.SplitActionOption
import dev.maxxing.github.ui.components.UserAvatar
import dev.maxxing.github.ui.components.appendAttachmentMarkdown
import dev.maxxing.github.ui.components.collectWidestDiffLineCandidates
import dev.maxxing.github.ui.components.computeDiffMaxLineDigits
import dev.maxxing.github.ui.components.computeHunkWordHighlights
import dev.maxxing.github.ui.i18n.appStrings
import dev.maxxing.github.ui.theme.GraphiteContrast
import dev.maxxing.github.ui.theme.LocalGraphitePalette
import kotlinx.coroutines.launch

@Composable
internal fun ReviewModeCloseButton(
    enabled: Boolean,
    onDismiss: () -> Unit
) {
    val strings = appStrings()
    IconButton(
        onClick = { if (enabled) onDismiss() },
        enabled = enabled
    ) {
        Icon(Lucide.X, contentDescription = strings.reviewModeCloseDesc)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun PullReviewModeScreen(
    target: IssuePullTarget,
    detail: IssueOrPullDetail,
    files: List<PullFileChange>,
    syncState: PullReviewSyncState?,
    checkRuns: List<CheckRunSummary>?,
    container: AppContainer,
    attachmentController: EditorAttachmentController,
    selectedMergeMethod: MergeMethod,
    onSelectMergeMethod: (MergeMethod) -> Unit,
    onSyncStateUpdated: (PullReviewSyncState) -> Unit,
    onReloadDetail: (refreshReviewSync: Boolean) -> Unit,
    reviewSyncSession: ReviewSyncSession,
    onMergeClick: (MergeMethod) -> Unit,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    initialFilename: String? = null,
    allowedMergeMethods: List<MergeMethod> = MergeMethod.entries
) {
    val strings = appStrings()
    val graphitePalette = LocalGraphitePalette.current
    val scope = rememberCoroutineScope()
    val entries = remember(files) { organizeFilesForReview(files) }
    val initialIndex = remember(entries, initialFilename, syncState) {
        if (!initialFilename.isNullOrBlank()) {
            entries.indexOfFirst { it.file.filename == initialFilename }.takeIf { it >= 0 } ?: 0
        } else {
            val states = syncState?.viewedStates.orEmpty()
            findNextUnviewedFileIndex(entries, states, -1) ?: 0
        }
    }
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0)),
        pageCount = { entries.size.coerceAtLeast(1) }
    )

    var localSyncState by remember(syncState) { mutableStateOf(syncState ?: PullReviewSyncState()) }
    var pendingLocalReplies by remember {
        mutableStateOf<Map<String, List<PullReviewComment>>>(emptyMap())
    }
    var lastPublishedSyncState by remember { mutableStateOf<PullReviewSyncState?>(null) }

    fun publishLocalSyncState(state: PullReviewSyncState) {
        lastPublishedSyncState = state
        onSyncStateUpdated(state)
    }

    LaunchedEffect(syncState) {
        val incoming = syncState ?: return@LaunchedEffect
        val applied = applyParentSyncState(
            incoming = incoming,
            pendingLocalReplies = pendingLocalReplies,
            lastPublishedState = lastPublishedSyncState
        ) ?: return@LaunchedEffect
        localSyncState = applied.localState
        pendingLocalReplies = applied.pendingLocalReplies
        if (applied.shouldPublish) {
            publishLocalSyncState(applied.localState)
        } else {
            lastPublishedSyncState = null
        }
    }

    var wrapLines by remember { mutableStateOf(true) }
    var activeSyncRequests by remember { mutableStateOf(0) }
    var actionBusy by remember { mutableStateOf(false) }
    val manuallyExpandedCollapsed = remember(target) { mutableStateMapOf<String, Boolean>() }

    var showFilesSheet by remember { mutableStateOf(false) }
    var showSubmitSheet by remember { mutableStateOf(false) }
    var showDiscardPendingConfirm by remember { mutableStateOf(false) }
    var completionBannerDismissed by remember { mutableStateOf(false) }

    var composerState by remember { mutableStateOf(ReviewCommentComposerState()) }
    var replyUi by remember { mutableStateOf(ThreadReplyUiState()) }
    var resolvingThreadId by remember { mutableStateOf<String?>(null) }
    val actionsSource = remember(container, target.owner, target.repo, target.number) {
        RepositoryPullReviewActionsSource(container.repository, target)
    }
    val canManageThreads = container.repository.activeCapabilities().supportsGraphQl
    val syncCoordinator = remember(actionsSource, reviewSyncSession) {
        ReviewSyncRefreshCoordinator(reviewSyncSession, actionsSource) { activeSyncRequests = it }
    }
    // Remembered so the single-owner busy gate survives recompositions; every mutation flow
    // claims the same gate and releases only its own claim in finally.
    val mutationGate = remember { ReviewMutationGate { busy -> actionBusy = busy } }
    val threadReplyState = replyUi.replyState
    val threadActionBusyId = replyUi.busyThreadId ?: resolvingThreadId
    val syncBusy = activeSyncRequests > 0

    var reviewEvent by remember { mutableStateOf(ReviewEvent.APPROVE) }
    var reviewSummaryBody by remember { mutableStateOf("") }

    val viewerLogin = remember(container.viewerProfile.value?.login) {
        container.viewerProfile.value?.login ?: container.sessionManager.session.value?.userLogin
    }
    val isOwnPr = viewerLogin != null && detail.author.login.equals(viewerLogin, ignoreCase = true)
    LaunchedEffect(isOwnPr) {
        if (isOwnPr && reviewEvent != ReviewEvent.COMMENT) {
            reviewEvent = ReviewEvent.COMMENT
        }
    }

    val applySyncOutcome: (ReviewSyncRefreshOutcome) -> Unit = { outcome ->
        val error = outcome.error
        if (error != null) {
            // A failed refresh must not roll live state back to a stale pre-refresh snapshot.
            onMessage(strings.errorMessage(error, strings.reviewModeSyncError))
        } else {
            localSyncState = outcome.state
            pendingLocalReplies = outcome.pendingLocalReplies
            publishLocalSyncState(outcome.state)
        }
    }
    val latestApplySyncOutcome = rememberUpdatedState(applySyncOutcome)

    suspend fun refreshSyncStateNow(forceRefresh: Boolean) {
        val outcome = syncCoordinator.run(
            currentState = { localSyncState },
            pendingLocalReplies = { pendingLocalReplies },
            forceRefresh = forceRefresh
        )
        if (outcome.wasLatest) applySyncOutcome(outcome)
    }

    val mutationActions = remember(syncCoordinator, mutationGate) {
        ReviewMutationRefreshController(
            coordinator = syncCoordinator,
            gate = mutationGate,
            currentState = { localSyncState },
            pendingLocalReplies = { pendingLocalReplies },
            applyOutcome = { outcome -> latestApplySyncOutcome.value(outcome) },
            applyPendingLocalReplies = { pendingLocalReplies = it }
        )
    }

    val editingPendingId = composerState.draft?.target?.editingPendingComment?.id
    LaunchedEffect(localSyncState, editingPendingId, composerState.isSubmitting) {
        if (
            editingPendingId != null &&
            !composerState.isSubmitting &&
            checkPendingCommentAction(localSyncState, editingPendingId, PendingCommentAction.EDIT) !is PendingCommentActionCheck.Allowed
        ) {
            composerState = composerState.cancel()
        }
    }

    LaunchedEffect(target.owner, target.repo, target.number) {
        scope.launch { refreshSyncStateNow(forceRefresh = syncState == null) }
    }

    val currentEntry = entries.getOrNull(pagerState.currentPage)
    val currentFilename = currentEntry?.file?.filename
    LaunchedEffect(
        replyUi.replyState.threadId,
        replyUi.isSubmitting,
        replyUi.busyThreadId,
        currentFilename,
        localSyncState.threads,
        canManageThreads
    ) {
        // Switching files (or losing reply permission) discards a non-submitting draft so an
        // invisible composer can never swallow system back or be silently replaced later.
        replyUi = replyUi.reconcile(
            syncState = localSyncState,
            canManageThreads = canManageThreads,
            currentFilename = currentFilename
        )
    }
    val viewedCount = remember(entries, localSyncState.viewedStates) {
        countViewedFiles(entries, localSyncState.viewedStates)
    }
    val totalCount = entries.size
    val allFilesViewed = totalCount > 0 && viewedCount == totalCount
    val animatedProgress by animateFloatAsState(
        targetValue = if (totalCount > 0) viewedCount.toFloat() / totalCount.toFloat() else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec()
    )
    val pendingComments = localSyncState.pendingReview?.comments.orEmpty()

    val isOpenPr = detail.state == IssueOrPullState.OPEN
    val canComment = !detail.headRefOid.isNullOrBlank() && detail.state != IssueOrPullState.MERGED
    val canMergeFromCompletion = isOpenPr &&
        !detail.isDraft &&
        detail.viewerCanMerge &&
        canConfirmPullMerge(detail)

    val toggleCurrentFileViewed: () -> Unit = {
        val entry = currentEntry
        if (entry != null && mutationGate.tryClaim()) {
            try {
                val path = entry.file.filename
                val nextViewed = localSyncState.viewedStates[path] != FileViewedState.VIEWED
                val change = beginFileViewedMutation(
                    currentState = localSyncState,
                    path = path,
                    nextViewed = nextViewed,
                    session = reviewSyncSession
                )
                localSyncState = change.optimisticState
                publishLocalSyncState(localSyncState)

                if (nextViewed) {
                    val nextUnviewed = findNextUnviewedFileIndex(
                        entries,
                        change.optimisticState.viewedStates,
                        pagerState.currentPage
                    )
                    if (nextUnviewed != null && nextUnviewed != pagerState.currentPage) {
                        scope.launch {
                            pagerState.animateScrollToPage(nextUnviewed)
                        }
                    } else if (countViewedFiles(entries, change.optimisticState.viewedStates) == entries.size) {
                        completionBannerDismissed = false
                    }
                }

                scope.launch {
                    try {
                        executeFileViewedMutation(
                            pullRequestId = detail.id,
                            change = change,
                            currentState = { localSyncState },
                            pendingLocalReplies = { pendingLocalReplies },
                            applyState = { localSyncState = it },
                            publishState = { publishLocalSyncState(it) },
                            source = actionsSource,
                            session = reviewSyncSession,
                            coordinator = syncCoordinator,
                            onViewedError = { err ->
                                onMessage(strings.errorMessage(err, strings.reviewModeViewedError))
                            },
                            onSyncError = { err ->
                                onMessage(strings.errorMessage(err, strings.reviewModeSyncError))
                            },
                            applyPendingLocalReplies = { pendingLocalReplies = it }
                        )
                    } finally {
                        mutationGate.release()
                    }
                }
            } catch (err: Throwable) {
                mutationGate.release()
                throw err
            }
        }
    }

    fun openLineComposer(filePath: String, hunk: DiffHunk, lineIdx: Int, line: DiffLine) {
        val lineInfo = extractDiffLineNumberAndSide(line) ?: return
        val (lineNumber, side) = lineInfo
        val (_, selectedLines) = collectLineRangeForSuggestion(hunk, lineIdx, 1)
        composerState = composerState.open(
            ReviewCommentDraft(
                target = ReviewComposerTarget(
                    filePath = filePath,
                    hunk = hunk,
                    endLineIndex = lineIdx,
                    lineNumber = lineNumber,
                    side = side
                ),
                suggestedCode = selectedLines.joinToString("\n") { it.content }
            )
        )
    }

    fun openFileComposer(filePath: String) {
        composerState = composerState.open(
            ReviewCommentDraft(target = ReviewComposerTarget(filePath = filePath))
        )
    }

    fun openEditPendingComposer(comment: PullReviewComment) {
        if (mutationGate.isBusy) return
        val check = checkPendingCommentAction(localSyncState, comment.id, PendingCommentAction.EDIT)
        if (check !is PendingCommentActionCheck.Allowed) {
            if (check != PendingCommentActionCheck.Busy) {
                onMessage(strings.reviewModePendingSaveError)
            }
            return
        }
        val live = check.comment
        composerState = composerState.open(
            ReviewCommentDraft(
                target = ReviewComposerTarget(
                    filePath = live.path,
                    lineNumber = live.line ?: live.originalLine,
                    side = live.diffSide ?: "RIGHT",
                    editingPendingComment = live
                ),
                commentBody = live.body
            )
        )
    }

    fun deletePendingComment(commentId: String) {
        launchPendingCommentAction(
            scope = scope,
            controller = mutationActions,
            state = { localSyncState },
            commentId = commentId,
            action = PendingCommentAction.DELETE,
            onRejected = { check ->
                if (check != PendingCommentActionCheck.Busy) {
                    onMessage(strings.reviewModePendingDeleteError)
                }
            },
            mutation = { live ->
                container.repository.deletePendingReviewComment(
                    target.owner, target.repo, target.number, live.id
                )
            },
            onSuccess = {
                pendingLocalReplies = removePendingLocalReply(pendingLocalReplies, commentId)
                onMessage(strings.reviewModePendingDeleted)
            },
            onFailure = { err ->
                onMessage(strings.errorMessage(err, strings.reviewModePendingDeleteError))
            }
        )
    }

    fun discardPendingReview(pendingId: String) {
        if (mutationGate.isBusy) return
        val pending = localSyncState.pendingReview
        if (
            pending == null ||
            pending.id.isBlank() ||
            pending.id != pendingId ||
            !pending.viewerCanDelete
        ) {
            onMessage(strings.reviewModePendingDiscardError)
            return
        }
        mutationActions.launch(
            scope = scope,
            mutation = {
                container.repository.discardPendingPullReview(
                    target.owner, target.repo, target.number, pending.id
                )
            },
            onSuccess = {
                pendingLocalReplies = emptyMap()
                showSubmitSheet = false
                onMessage(strings.reviewModePendingDiscarded)
            },
            onFailure = { err ->
                onMessage(strings.errorMessage(err, strings.reviewModePendingDiscardError))
            }
        )
    }

    fun submitReviewNow(event: ReviewEvent, summaryBody: String) {
        val pendingReviewId = localSyncState.pendingReview?.id
        mutationActions.launch(
            scope = scope,
            mutation = {
                container.repository.submitPullReview(
                    owner = target.owner,
                    repo = target.repo,
                    number = target.number,
                    event = event,
                    body = summaryBody,
                    pendingReviewId = pendingReviewId
                )
            },
            onSuccess = {
                reviewSummaryBody = ""
                showSubmitSheet = false
                onMessage(strings.issueReviewSubmitted(strings.reviewEventLabel(event)))
            },
            onFailure = { err ->
                onMessage(strings.errorMessage(err, strings.issueReviewFailed))
            },
            onAfterRefresh = {
                // Detail refresh must not fetch review sync too: Review Mode owns the guarded
                // refresh so a delayed parent response cannot overwrite optimistic thread state.
                onReloadDetail(false)
            }
        )
    }

    val resolutionSubmitter = ThreadResolutionSubmissionController(
        source = actionsSource,
        session = reviewSyncSession,
        gate = mutationGate,
        canManageThreads = { canManageThreads },
        currentState = { localSyncState },
        pendingLocalReplies = { pendingLocalReplies },
        setResolvingThreadId = { resolvingThreadId = it },
        onOutcome = { outcome ->
            val error = outcome.error
            if (error != null) {
                onMessage(strings.errorMessage(error, strings.reviewModeThreadUpdateFailed))
            } else {
                localSyncState = outcome.resolveState(localSyncState)
                pendingLocalReplies = outcome.pendingLocalReplies
                publishLocalSyncState(localSyncState)
                onMessage(
                    if (outcome.isResolved == true) strings.reviewModeThreadResolved
                    else strings.reviewModeThreadUnresolved
                )
                outcome.refreshError?.let {
                    onMessage(strings.errorMessage(it, strings.reviewModeSyncError))
                }
            }
        },
        onError = { err ->
            onMessage(strings.errorMessage(err, strings.reviewModeThreadUpdateFailed))
        }
    )

    fun toggleThreadResolved(thread: PullReviewThread) {
        if (threadActionBusyId != null || actionBusy || replyUi.isSubmitting) return
        if (!resolutionSubmitter.claim(thread)) return
        scope.launch { resolutionSubmitter.execute(thread) }
    }

    val replySubmitter = ThreadReplySubmissionController(
        source = actionsSource,
        session = reviewSyncSession,
        gate = mutationGate,
        canManageThreads = { canManageThreads },
        currentState = { localSyncState },
        pendingLocalReplies = { pendingLocalReplies },
        getReplyUi = { replyUi },
        setReplyUi = { replyUi = it },
        errorMessage = { strings.errorMessage(it, strings.reviewModeReplyFailed) },
        syncErrorMessage = { strings.errorMessage(it, strings.reviewModeSyncError) },
        interruptedMessage = strings.reviewModeReplyFailed,
        onPosted = { outcome ->
            val nextState = outcome.resolveState(localSyncState)
            localSyncState = nextState
            pendingLocalReplies = outcome.pendingLocalReplies
            publishLocalSyncState(nextState)
        },
        onPostedMessage = { onMessage(strings.reviewModeReplyPosted) },
        onReplyError = { onMessage(it) },
        onSyncError = { onMessage(it) }
    )

    fun submitThreadReply(thread: PullReviewThread) {
        if (threadActionBusyId != null) return
        val claim = replySubmitter.claim(thread) ?: return
        scope.launch { replySubmitter.execute(thread, claim) }
    }

    val threadActions = ReviewThreadActions(
        enabled = canManageThreads,
        busyThreadId = threadActionBusyId,
        resolvingThreadId = resolvingThreadId,
        globalBusy = actionBusy,
        pendingReviewCanUpdate = localSyncState.pendingReview?.viewerCanUpdate == true,
        pendingReviewCanDelete = localSyncState.pendingReview?.viewerCanDelete == true,
        replyState = threadReplyState,
        onReplyClick = { thread ->
            if (threadActionBusyId == null && !actionBusy &&
                reviewThreadActionPermissions(thread, canManageThreads).canReply
            ) {
                replyUi = replyUi.open(thread.id)
            }
        },
        onReplyBodyChange = { body ->
            replyUi = replyUi.updateBody(body)
        },
        onCancelReply = {
            replyUi = replyUi.cancel()
        },
        onSubmitReply = { thread -> submitThreadReply(thread) },
        onToggleResolved = { thread -> toggleThreadResolved(thread) }
    )

    val hasAnyOverlay = composerState.draft != null || showFilesSheet || showSubmitSheet || showDiscardPendingConfirm
    val replyComposerVisible = isReplyComposerVisible(
        replyState = threadReplyState,
        syncState = localSyncState,
        canManageThreads = canManageThreads,
        currentFilename = currentFilename
    )
    val canDismiss = !mutationGate.isBusy && reviewModeCanDismiss(
        actionBusy = actionBusy,
        resolvingThreadId = resolvingThreadId,
        replyUi = replyUi
    )
    val backDecision = reviewModeBackDecision(
        hasBlockingOverlay = hasAnyOverlay,
        replyState = threadReplyState,
        replyComposerVisible = replyComposerVisible,
        dismissBlocked = !canDismiss
    )

    MaxxingPredictiveBackContainer(
        enabled = backDecision.enabled,
        onBack = {
            when (backDecision.action) {
                ReviewModeBackAction.CANCEL_REPLY -> replyUi = replyUi.cancel()
                ReviewModeBackAction.DISMISS -> if (canDismiss && !mutationGate.isBusy) onDismiss()
                ReviewModeBackAction.NONE -> Unit
            }
        },
        modifier = Modifier.fillMaxSize()
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxSize().imePadding()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Compact one-handed top bar
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ReviewModeCloseButton(
                                    enabled = canDismiss,
                                    onDismiss = { if (!mutationGate.isBusy) onDismiss() }
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(enabled = entries.isNotEmpty()) { showFilesSheet = true }
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = currentEntry?.file?.filename?.substringAfterLast('/') ?: strings.reviewModeTitle,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (entries.isNotEmpty()) {
                                            Icon(
                                                imageVector = Lucide.ChevronDown,
                                                contentDescription = strings.reviewModeFilesListDesc,
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (currentEntry != null) {
                                        Text(
                                            text = "${pagerState.currentPage + 1}/$totalCount · +${currentEntry.file.additions}/-${currentEntry.file.deletions} · ${strings.reviewModeViewedCounter(viewedCount, totalCount)}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                TextButton(onClick = { wrapLines = !wrapLines }) {
                                    Text(
                                        text = if (wrapLines) strings.diffScrollMode else strings.diffWrapMode,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                IconButton(onClick = { showFilesSheet = true }) {
                                    Icon(
                                        imageVector = Lucide.ListChecks,
                                        contentDescription = strings.reviewModeFilesListDesc,
                                        tint = if (allFilesViewed) {
                                            GraphiteContrast.statusAccentColor(
                                                MaterialTheme.colorScheme,
                                                graphitePalette
                                            )
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                            if (syncBusy || actionBusy) {
                                MaxxingWavyProgress()
                            } else if (totalCount > 0) {
                                MaxxingWavyProgress(progress = animatedProgress)
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    // Celebratory MD3E Completion Banner when all files are viewed
                    AnimatedVisibility(
                        visible = allFilesViewed && !completionBannerDismissed,
                        enter = expandVertically(
                            animationSpec = MaterialTheme.motionScheme.slowSpatialSpec()
                        ) + fadeIn(animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec()),
                        exit = shrinkVertically(
                            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
                        ) + fadeOut()
                    ) {
                        ReviewCompletionBanner(
                            viewedCount = viewedCount,
                            totalCount = totalCount,
                            pendingCount = pendingComments.size,
                            isOpenPr = isOpenPr,
                            isOwnPr = isOwnPr,
                            canMerge = canMergeFromCompletion,
                            selectedMergeMethod = selectedMergeMethod,
                            allowedMergeMethods = allowedMergeMethods,
                            actionBusy = actionBusy,
                            onApprove = {
                                if (pendingComments.isNotEmpty() || reviewSummaryBody.isNotBlank()) {
                                    reviewEvent = ReviewEvent.APPROVE
                                    showSubmitSheet = true
                                } else {
                                    submitReviewNow(ReviewEvent.APPROVE, "")
                                }
                            },
                            onRequestChanges = {
                                reviewEvent = ReviewEvent.REQUEST_CHANGES
                                showSubmitSheet = true
                            },
                            onComment = {
                                reviewEvent = ReviewEvent.COMMENT
                                showSubmitSheet = true
                            },
                            onSelectMergeMethod = onSelectMergeMethod,
                            onMerge = onMergeClick,
                            onDismiss = { completionBannerDismissed = true }
                        )
                    }

                    if (entries.isEmpty()) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = strings.noFileDiffs,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            key = { idx -> entries[idx].file.filename }
                        ) { pageIdx ->
                            val entry = entries[pageIdx]
                            val filename = entry.file.filename
                            val viewedState = localSyncState.viewedStates[filename] ?: FileViewedState.UNVIEWED
                            val commentsByLine = remember(localSyncState, filename) {
                                collectReviewCommentsForFile(localSyncState, filename)
                            }
                            val threadsByLine = remember(localSyncState, filename) {
                                actionableThreadsByLine(localSyncState, filename)
                            }
                            val isCollapsed = entry.autoCollapsed && manuallyExpandedCollapsed[filename] != true

                            PullReviewFilePage(
                                entry = entry,
                                viewedState = viewedState,
                                wrapLines = wrapLines,
                                isCollapsed = isCollapsed,
                                canComment = canComment,
                                commentsByLine = commentsByLine,
                                threadsByLine = threadsByLine,
                                threadActions = threadActions,
                                onToggleExpandCollapsed = {
                                    manuallyExpandedCollapsed[filename] = isCollapsed
                                },
                                onCommentFile = if (canComment) {
                                    { openFileComposer(filename) }
                                } else null,
                                onClickLine = if (canComment) {
                                    { hunk, lineIdx, line ->
                                        openLineComposer(filename, hunk, lineIdx, line)
                                    }
                                } else null,
                                onEditPendingComment = { openEditPendingComposer(it) },
                                onDeletePendingComment = { comment -> deletePendingComment(comment.id) }
                            )
                        }
                    }
                }

                // Bottom MD3E Floating Toolbar for one-handed review
                if (entries.isNotEmpty()) {
                    val isCurrentViewed = currentFilename != null &&
                        localSyncState.viewedStates[currentFilename] == FileViewedState.VIEWED
                    val hasPrev = pagerState.currentPage > 0
                    val hasNext = pagerState.currentPage < entries.lastIndex

                    ReviewModeFloatingToolbar(
                        hasPrev = hasPrev,
                        hasNext = hasNext,
                        isCurrentViewed = isCurrentViewed,
                        pendingCount = pendingComments.size,
                        allFilesViewed = allFilesViewed,
                        canComment = canComment,
                        actionBusy = actionBusy,
                        onPrev = {
                            if (hasPrev) {
                                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                            }
                        },
                        onToggleViewedAndNext = toggleCurrentFileViewed,
                        onNext = {
                            if (hasNext) {
                                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                            }
                        },
                        onFileComment = {
                            currentFilename?.let { openFileComposer(it) }
                        },
                        onOpenSubmitReview = {
                            if (allFilesViewed && !isOwnPr) {
                                reviewEvent = ReviewEvent.APPROVE
                            }
                            showSubmitSheet = true
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 16.dp)
                    )
                }
            }
        }
    }

    // File list picker bottom sheet
    if (showFilesSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFilesSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.reviewModeFilesListTitle,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    ExpressiveStatusPill(
                        label = strings.reviewModeViewedCounter(viewedCount, totalCount),
                        containerColor = if (allFilesViewed) {
                            Color(0xFF16A34A).copy(alpha = 0.2f)
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (entries.any { it.category != ReviewFileCategory.PRIMARY }) {
                    Text(
                        text = strings.reviewModeSmartOrderNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(entries, key = { _, e -> e.file.filename }) { idx, entry ->
                        val fname = entry.file.filename
                        val vState = localSyncState.viewedStates[fname] ?: FileViewedState.UNVIEWED
                        val filePendingCount = pendingComments.count { it.path == fname }
                        val isSelected = idx == pagerState.currentPage
                        val rowColors = GraphiteContrast.reviewFileRowColors(
                            MaterialTheme.colorScheme,
                            graphitePalette,
                            isSelected
                        )
                        val rowBorder = rowColors.border
                        val viewedStateLabel = when (vState) {
                            FileViewedState.VIEWED -> strings.reviewModeViewedBadge
                            FileViewedState.DISMISSED -> strings.reviewModeDismissedBadge
                            FileViewedState.UNVIEWED -> strings.reviewModeUnviewedBadge
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = rowColors.container,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (rowBorder != null) {
                                        Modifier.border(
                                            1.5.dp,
                                            rowBorder,
                                            MaterialTheme.shapes.medium
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable {
                                    showFilesSheet = false
                                    scope.launch { pagerState.animateScrollToPage(idx) }
                                }
                                .then(
                                    if (graphitePalette) {
                                        Modifier.semantics(mergeDescendants = true) {
                                            this.selected = isSelected
                                            stateDescription = viewedStateLabel
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = when (vState) {
                                        FileViewedState.VIEWED -> Lucide.CircleCheck
                                        FileViewedState.DISMISSED -> Lucide.CircleDot
                                        FileViewedState.UNVIEWED -> Lucide.FileCode
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = when (vState) {
                                        FileViewedState.VIEWED -> GraphiteContrast.statusAccentColor(
                                            MaterialTheme.colorScheme,
                                            graphitePalette
                                        )
                                        FileViewedState.DISMISSED -> GraphiteContrast.statusAccentColor(
                                            MaterialTheme.colorScheme,
                                            graphitePalette,
                                            isWarning = true
                                        )
                                        FileViewedState.UNVIEWED -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = fname.substringAfterLast('/'),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (graphitePalette) MaterialTheme.colorScheme.onSurface else Color.Unspecified,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = fname,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (filePendingCount > 0) {
                                    ExpressiveStatusPill(
                                        label = strings.reviewModePendingCount(filePendingCount),
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                }
                                Text(
                                    text = "+${entry.file.additions}/-${entry.file.deletions}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Submit Review & Pending Drafts Sheet
    if (showSubmitSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val availableEvents = remember(isOwnPr) {
            if (isOwnPr) listOf(ReviewEvent.COMMENT) else ReviewEvent.entries
        }
        val effectiveEvent = if (reviewEvent in availableEvents) reviewEvent else ReviewEvent.COMMENT
        val pendingReview = localSyncState.pendingReview
        val pendingReviewEditable = pendingReview == null ||
            (pendingReview.id.isNotBlank() && pendingReview.viewerCanUpdate)
        val canSubmitReview = pendingReviewEditable && canSubmitPullReview(
            event = effectiveEvent,
            summaryBody = reviewSummaryBody,
            pendingComments = pendingComments
        )

        ModalBottomSheet(
            onDismissRequest = { if (!actionBusy) showSubmitSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.issueSubmitReviewTitle,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    if (pendingComments.isNotEmpty() && pendingReview != null) {
                        TextButton(
                            enabled = !actionBusy && pendingReview.viewerCanDelete,
                            onClick = {
                                if (!actionBusy && pendingReview.viewerCanDelete) {
                                    showDiscardPendingConfirm = true
                                }
                            }
                        ) {
                            Text(strings.reviewModeDiscardAction, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                if (pendingComments.isNotEmpty()) {
                    Text(
                        text = strings.reviewModePendingCommentsHeader(pendingComments.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        pendingComments.forEach { pending ->
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = buildString {
                                                append(pending.path.substringAfterLast('/'))
                                                val ln = pending.line ?: pending.originalLine
                                                if (ln != null) append(":$ln")
                                            },
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        ReviewPendingCommentActions(
                                            canEdit = checkPendingCommentAction(
                                                localSyncState,
                                                pending.id,
                                                PendingCommentAction.EDIT
                                            ) is PendingCommentActionCheck.Allowed,
                                            canDelete = checkPendingCommentAction(
                                                localSyncState,
                                                pending.id,
                                                PendingCommentAction.DELETE
                                            ) is PendingCommentActionCheck.Allowed,
                                            enabled = !actionBusy,
                                            iconSize = 28.dp,
                                            onEdit = {
                                                if (!mutationGate.isBusy) {
                                                    val check = checkPendingCommentAction(
                                                        localSyncState,
                                                        pending.id,
                                                        PendingCommentAction.EDIT
                                                    )
                                                    when (check) {
                                                        is PendingCommentActionCheck.Allowed -> {
                                                            showSubmitSheet = false
                                                            openEditPendingComposer(check.comment)
                                                        }
                                                        PendingCommentActionCheck.NotFound,
                                                        PendingCommentActionCheck.Revoked -> onMessage(
                                                            strings.reviewModePendingSaveError
                                                        )
                                                        PendingCommentActionCheck.Busy -> Unit
                                                    }
                                                }
                                            },
                                            onDelete = { deletePendingComment(pending.id) }
                                        )
                                    }
                                    Text(
                                        text = pending.body,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = strings.reviewModeNoPendingComments,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (availableEvents.size > 1) {
                    MaxxingConnectedButtonGroup(
                        options = availableEvents,
                        selected = effectiveEvent,
                        onSelect = { reviewEvent = it },
                        labelProvider = { strings.reviewEventLabel(it) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = reviewSummaryBody,
                    onValueChange = { reviewSummaryBody = it },
                    label = { Text(strings.issueReviewSummaryLabel) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    enabled = canSubmitReview && !actionBusy,
                    onClick = { submitReviewNow(effectiveEvent, reviewSummaryBody) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (actionBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        Icon(Lucide.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = if (pendingComments.isNotEmpty()) {
                            strings.reviewModeSubmitPendingLabel(pendingComments.size)
                        } else {
                            strings.reviewEventLabel(effectiveEvent)
                        }
                    )
                }
            }
        }
    }

    if (showDiscardPendingConfirm) {
        val pendingReview = localSyncState.pendingReview
        val pendingId = pendingReview?.id
        AlertDialog(
            onDismissRequest = { showDiscardPendingConfirm = false },
            title = { Text(strings.reviewModeDiscardPendingTitle) },
            text = { Text(strings.reviewModeDiscardPendingConfirm(pendingComments.size)) },
            confirmButton = {
                Button(
                    enabled = !actionBusy &&
                        pendingId != null &&
                        pendingReview.viewerCanDelete,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    onClick = {
                        showDiscardPendingConfirm = false
                        val revId = pendingId ?: return@Button
                        discardPendingReview(revId)
                    }
                ) { Text(strings.reviewModeDiscardAction) }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardPendingConfirm = false }) { Text(strings.cancel) }
            }
        )
    }

    // Mobile Comment & Suggested Change Composer Overlay
    composerState.draft?.let { activeDraft ->
        val activeTarget = activeDraft.target
        ReviewCommentComposerOverlay(
            filePath = activeTarget.filePath,
            hunk = activeTarget.hunk,
            endLineIndex = activeTarget.endLineIndex,
            lineNumber = activeTarget.lineNumber,
            side = activeTarget.side,
            isEditingPending = activeTarget.editingPendingComment != null,
            mode = activeDraft.mode,
            onModeChange = { nextMode ->
                composerState = composerState.updateDraft { draft ->
                    if (
                        nextMode == ComposerMode.SUGGESTION &&
                        draft.suggestedCode.isEmpty() &&
                        activeTarget.hunk != null &&
                        activeTarget.endLineIndex != null
                    ) {
                        val (_, lines) = collectLineRangeForSuggestion(activeTarget.hunk, activeTarget.endLineIndex, draft.lineCount)
                        draft.copy(mode = nextMode, suggestedCode = lines.joinToString("\n") { it.content })
                    } else {
                        draft.copy(mode = nextMode)
                    }
                }
            },
            commentBody = activeDraft.commentBody,
            onCommentBodyChange = { body ->
                composerState = composerState.updateDraft { it.copy(commentBody = body) }
            },
            suggestionNote = activeDraft.suggestionNote,
            onSuggestionNoteChange = { note ->
                composerState = composerState.updateDraft { it.copy(suggestionNote = note) }
            },
            suggestedCode = activeDraft.suggestedCode,
            onSuggestedCodeChange = { code ->
                composerState = composerState.updateDraft { it.copy(suggestedCode = code) }
            },
            lineCount = activeDraft.lineCount,
            onChangeLineCount = { nextCount ->
                if (activeTarget.hunk != null && activeTarget.endLineIndex != null) {
                    composerState = composerState.updateDraft { draft ->
                        val (_, lines) = collectLineRangeForSuggestion(activeTarget.hunk, activeTarget.endLineIndex, nextCount)
                        draft.copy(
                            lineCount = lines.size.coerceAtLeast(1),
                            suggestedCode = lines.joinToString("\n") { it.content }
                        )
                    }
                }
            },
            saveAsPending = activeDraft.saveAsPending,
            onSaveAsPendingChange = { saveAsPending ->
                composerState = composerState.updateDraft { it.copy(saveAsPending = saveAsPending) }
            },
            isSubmitting = actionBusy || composerState.isSubmitting,
            errorMessage = composerState.errorMessage,
            isAttachingMedia = attachmentController.isUploading,
            onAttachMedia = {
                attachmentController.attach { snippet ->
                    composerState = composerState.updateDraft { draft ->
                        if (draft.mode == ComposerMode.SUGGESTION) {
                            draft.copy(suggestionNote = appendAttachmentMarkdown(draft.suggestionNote, snippet))
                        } else {
                            draft.copy(commentBody = appendAttachmentMarkdown(draft.commentBody, snippet))
                        }
                    }
                }
            },
            onDismiss = { if (!actionBusy) composerState = composerState.cancel() },
            onSave = {
                val editing = activeTarget.editingPendingComment
                val finalBody = if (activeDraft.mode == ComposerMode.SUGGESTION) {
                    buildSuggestedChangeComment(activeDraft.suggestionNote, activeDraft.suggestedCode)
                } else {
                    activeDraft.commentBody.trim()
                }
                if (finalBody.isBlank() || actionBusy || composerState.isSubmitting) return@ReviewCommentComposerOverlay

                val sha = detail.headRefOid
                if (editing == null && !activeDraft.saveAsPending && sha.isNullOrBlank()) {
                    val message = strings.failedPostDiffComment
                    composerState = composerState.failSubmit(message)
                    onMessage(message)
                    return@ReviewCommentComposerOverlay
                }

                val startLineForMulti = if (
                    activeDraft.mode == ComposerMode.SUGGESTION &&
                    activeDraft.lineCount > 1 &&
                    activeTarget.hunk != null &&
                    activeTarget.endLineIndex != null
                ) {
                    collectLineRangeForSuggestion(activeTarget.hunk, activeTarget.endLineIndex, activeDraft.lineCount).first
                } else null

                // Keep the composer (and the typed draft) open until the request succeeds so a
                // failure can be retried with the same contents. Only an explicit cancel or a
                // successful submit clears it. The shared gate is claimed synchronously; the
                // composer only enters submitting state after that claim succeeds.
                val pendingReviewIdAtSave = localSyncState.pendingReview?.id
                if (editing != null) {
                    launchPendingCommentAction(
                        scope = scope,
                        controller = mutationActions,
                        state = { localSyncState },
                        commentId = editing.id,
                        action = PendingCommentAction.EDIT,
                        onRejected = { check ->
                            if (check != PendingCommentActionCheck.Busy) {
                                val message = strings.reviewModePendingSaveError
                                composerState = composerState.cancel()
                                onMessage(message)
                            }
                        },
                        onClaim = { composerState = composerState.beginSubmit() },
                        mutation = { live ->
                            container.repository.updatePendingReviewComment(
                                target.owner, target.repo, target.number, live.id, finalBody
                            )
                        },
                        onSuccess = {
                            onMessage(strings.reviewModePendingUpdated)
                            composerState = composerState.succeedSubmit()
                        },
                        onFailure = { err ->
                            val message = strings.errorMessage(err, strings.reviewModePendingSaveError)
                            composerState = composerState.failSubmit(message)
                            onMessage(message)
                        }
                    )
                } else if (activeDraft.saveAsPending) {
                    mutationActions.launch(
                        scope = scope,
                        onClaim = { composerState = composerState.beginSubmit() },
                        mutation = {
                            container.repository.addPendingReviewComment(
                                owner = target.owner,
                                repo = target.repo,
                                number = target.number,
                                pullRequestId = detail.id,
                                commitOid = detail.headRefOid,
                                existingPendingReviewId = pendingReviewIdAtSave,
                                path = activeTarget.filePath,
                                body = finalBody,
                                line = activeTarget.lineNumber,
                                side = activeTarget.side,
                                startLine = startLineForMulti,
                                startSide = if (startLineForMulti != null) activeTarget.side else null
                            )
                        },
                        onSuccess = {
                            onMessage(strings.reviewModePendingAdded)
                            composerState = composerState.succeedSubmit()
                        },
                        onFailure = { err ->
                            val message = strings.errorMessage(err, strings.reviewModePendingSaveError)
                            composerState = composerState.failSubmit(message)
                            onMessage(message)
                        }
                    )
                } else {
                    mutationActions.launch(
                        scope = scope,
                        onClaim = { composerState = composerState.beginSubmit() },
                        mutation = {
                            container.repository.createPullDiffComment(
                                owner = target.owner,
                                repo = target.repo,
                                number = target.number,
                                commitId = sha.orEmpty(),
                                path = activeTarget.filePath,
                                body = finalBody,
                                line = activeTarget.lineNumber,
                                side = activeTarget.side
                            )
                        },
                        onSuccess = {
                            onMessage(strings.addedInlineDiffComment)
                            composerState = composerState.succeedSubmit()
                        },
                        onFailure = { err ->
                            val message = strings.errorMessage(err, strings.failedPostDiffComment)
                            composerState = composerState.failSubmit(message)
                            onMessage(message)
                        }
                    )
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ReviewModeFloatingToolbar(
    hasPrev: Boolean,
    hasNext: Boolean,
    isCurrentViewed: Boolean,
    pendingCount: Int,
    allFilesViewed: Boolean,
    canComment: Boolean,
    actionBusy: Boolean,
    onPrev: () -> Unit,
    onToggleViewedAndNext: () -> Unit,
    onNext: () -> Unit,
    onFileComment: () -> Unit,
    onOpenSubmitReview: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = appStrings()
    val buttonColors = MaxxingFloatingToolbarDefaults.vibrantButtonColors()
    val pillPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)

    MaxxingFloatingToolbar(
        expanded = true,
        vibrant = true,
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = modifier
    ) {
        FilledTonalIconButton(
            onClick = onPrev,
            enabled = hasPrev && !actionBusy
        ) {
            Icon(Lucide.ArrowLeft, contentDescription = strings.reviewModePrevFileDesc)
        }

        Spacer(Modifier.width(4.dp))

        if (isCurrentViewed) {
            FilledTonalButton(
                onClick = onToggleViewedAndNext,
                enabled = !actionBusy,
                contentPadding = pillPadding
            ) {
                Icon(Lucide.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(strings.reviewModeViewedBadge, maxLines = 1, softWrap = false)
            }
        } else {
            Button(
                onClick = onToggleViewedAndNext,
                enabled = !actionBusy,
                colors = buttonColors,
                contentPadding = pillPadding
            ) {
                Icon(Lucide.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(strings.reviewModeMarkViewedAndNext, maxLines = 1, softWrap = false)
            }
        }

        Spacer(Modifier.width(4.dp))

        FilledTonalIconButton(
            onClick = onNext,
            enabled = hasNext && !actionBusy
        ) {
            Icon(Lucide.ArrowRight, contentDescription = strings.reviewModeNextFileDesc)
        }

        if (canComment) {
            FilledTonalIconButton(
                onClick = onFileComment,
                enabled = !actionBusy
            ) {
                Icon(Lucide.MessageSquarePlus, contentDescription = strings.commentOnFile)
            }
        }

        Spacer(Modifier.width(4.dp))

        if (allFilesViewed || pendingCount > 0) {
            Button(
                onClick = onOpenSubmitReview,
                enabled = !actionBusy,
                colors = buttonColors,
                contentPadding = pillPadding
            ) {
                BadgedBox(
                    badge = {
                        if (pendingCount > 0) {
                            Badge { Text(pendingCount.toString()) }
                        }
                    }
                ) {
                    Icon(Lucide.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(strings.reviewModeSubmitReviewButton, maxLines = 1, softWrap = false)
            }
        } else {
            FilledTonalButton(
                onClick = onOpenSubmitReview,
                enabled = !actionBusy,
                contentPadding = pillPadding
            ) {
                Icon(Lucide.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(strings.reviewModeSubmitReviewButton, maxLines = 1, softWrap = false)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewCompletionBanner(
    viewedCount: Int,
    totalCount: Int,
    pendingCount: Int,
    isOpenPr: Boolean,
    isOwnPr: Boolean,
    canMerge: Boolean,
    selectedMergeMethod: MergeMethod,
    actionBusy: Boolean,
    onApprove: () -> Unit,
    onRequestChanges: () -> Unit,
    onComment: () -> Unit,
    onSelectMergeMethod: (MergeMethod) -> Unit,
    onMerge: (MergeMethod) -> Unit,
    onDismiss: () -> Unit,
    allowedMergeMethods: List<MergeMethod> = MergeMethod.entries
) {
    val strings = appStrings()
    val graphitePalette = LocalGraphitePalette.current
    val colorScheme = MaterialTheme.colorScheme
    ElevatedCard(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.elevatedCardColors(
            containerColor = GraphiteContrast.reviewCompletionCardContainer(
                colorScheme,
                graphitePalette
            )
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF16A34A).copy(alpha = 0.18f),
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Lucide.CircleCheck,
                            contentDescription = null,
                            tint = GraphiteContrast.statusAccentColor(
                                colorScheme,
                                graphitePalette
                            ),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.reviewModeAllViewedTitle(viewedCount, totalCount),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (graphitePalette) colorScheme.onSurface else Color.Unspecified,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (pendingCount > 0) {
                            strings.reviewModeAllViewedWithPending(pendingCount)
                        } else {
                            strings.reviewModeAllViewedReady
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Lucide.X, contentDescription = strings.closeAction, modifier = Modifier.size(16.dp))
                }
            }

            if (isOpenPr) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isOwnPr) {
                        Button(
                            onClick = onApprove,
                            enabled = !actionBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Lucide.Check, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(strings.reviewApproveLabel, maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            onClick = onRequestChanges,
                            enabled = !actionBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(strings.reviewRequestChangesLabel, maxLines = 1, softWrap = false)
                        }
                    }
                    OutlinedButton(
                        onClick = onComment,
                        enabled = !actionBusy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(strings.reviewCommentLabel, maxLines = 1, softWrap = false)
                    }
                    if (canMerge) {
                        val validMethods = allowedMergeMethods.ifEmpty { MergeMethod.entries }
                        val mergeOptions = remember(strings, validMethods) {
                            validMethods.map {
                                SplitActionOption(
                                    value = it,
                                    label = strings.mergeMethodLabel(it),
                                    icon = Lucide.GitMerge,
                                    buttonLabel = strings.mergeMethodShortLabel(it)
                                )
                            }
                        }
                        MaxxingSplitActionButton(
                            selectedOption = mergeOptions.firstOrNull { it.value == selectedMergeMethod } ?: mergeOptions.first(),
                            options = mergeOptions,
                            enabled = !actionBusy,
                            onSelectOption = onSelectMergeMethod,
                            onPrimaryClick = onMerge
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PullReviewFilePage(
    entry: ReviewFileEntry,
    viewedState: FileViewedState,
    wrapLines: Boolean,
    isCollapsed: Boolean,
    canComment: Boolean,
    commentsByLine: Map<Int?, List<PullReviewComment>>,
    threadsByLine: Map<Int?, List<PullReviewThread>>,
    threadActions: ReviewThreadActions,
    onToggleExpandCollapsed: () -> Unit,
    onCommentFile: (() -> Unit)?,
    onClickLine: ((DiffHunk, Int, DiffLine) -> Unit)?,
    onEditPendingComment: (PullReviewComment) -> Unit,
    onDeletePendingComment: (PullReviewComment) -> Unit
) {
    val file = entry.file
    val strings = appStrings()
    val graphitePalette = LocalGraphitePalette.current
    val colorScheme = MaterialTheme.colorScheme
    val additionsColor = GraphiteContrast.additionsCounterColor(colorScheme, graphitePalette)
    val lineDigits = remember(file) { computeDiffMaxLineDigits(file) }
    val listState = remember(file.filename) { LazyListState(firstVisibleItemIndex = 0) }
    val hScroll = remember(file.filename) { ScrollState(0) }
    val hunkWordHighlights = remember(file) { file.hunks.map { computeHunkWordHighlights(it) } }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val contentStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = MaterialTheme.typography.bodySmall.fontSize
    )
    val lineNumStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
    val prefixStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold
    )
    val measuredContentWidthDp = remember(file, lineDigits, contentStyle, lineNumStyle, density) {
        val sampleDigits = "0".repeat(lineDigits)
        val numWidthPx = textMeasurer.measure(sampleDigits, lineNumStyle, maxLines = 1, softWrap = false).size.width
        val prefixWidthPx = textMeasurer.measure("+", prefixStyle, maxLines = 1, softWrap = false).size.width
        val maxContentPx = collectWidestDiffLineCandidates(file, limit = 8).maxOfOrNull { text ->
            textMeasurer.measure(text, contentStyle, maxLines = 1, softWrap = false).size.width
        } ?: 0
        val maxHunkPx = file.hunks.maxOfOrNull { hunk ->
            textMeasurer.measure(hunk.header, lineNumStyle, maxLines = 1, softWrap = false).size.width
        } ?: 0
        maxOf(
            with(density) { (numWidthPx * 2 + prefixWidthPx + maxContentPx).toDp() } + 72.dp,
            with(density) { maxHunkPx.toDp() } + 48.dp
        )
    }

    val statusColor = when (file.status) {
        FileChangeStatus.ADDED -> Color(0xFF16A34A)
        FileChangeStatus.REMOVED -> MaterialTheme.colorScheme.error
        FileChangeStatus.RENAMED -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val minRowWidth = maxWidth
        val unifiedWidth = maxOf(minRowWidth, measuredContentWidthDp)
        val diffRowModifier = if (wrapLines) Modifier.fillMaxWidth() else Modifier.width(unifiedWidth)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 116.dp)
        ) {
            item(key = "review_file_hdr_${file.filename}", contentType = "review_file_header") {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ExpressiveStatusPill(
                                label = strings.fileStatusBadge(file.status),
                                containerColor = statusColor.copy(alpha = 0.2f),
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                            if (viewedState == FileViewedState.VIEWED) {
                                ExpressiveStatusPill(
                                    label = strings.reviewModeViewedBadge,
                                    containerColor = Color(0xFF16A34A).copy(alpha = 0.2f),
                                    contentColor = GraphiteContrast.statusAccentColor(
                                        colorScheme,
                                        graphitePalette
                                    ),
                                    icon = Lucide.Check
                                )
                            } else if (viewedState == FileViewedState.DISMISSED) {
                                ExpressiveStatusPill(
                                    label = strings.reviewModeDismissedBadge,
                                    containerColor = Color(0xFFD97706).copy(alpha = 0.2f),
                                    contentColor = GraphiteContrast.statusAccentColor(
                                        colorScheme,
                                        graphitePalette,
                                        isWarning = true
                                    )
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = "+${file.additions}",
                                style = MaterialTheme.typography.labelMedium,
                                color = additionsColor,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "-${file.deletions}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Bold
                            )
                            if (onCommentFile != null) {
                                IconButton(onClick = onCommentFile, modifier = Modifier.size(30.dp)) {
                                    Icon(
                                        Lucide.MessageSquarePlus,
                                        contentDescription = strings.commentOnFile,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = file.filename,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        file.previousFilename?.let { prev ->
                            Text(
                                text = strings.reviewModeRenamedFrom(prev),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (canComment && !isCollapsed && file.hunks.isNotEmpty()) {
                            Text(
                                text = strings.reviewModeLineTapHint,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // File-level comments
            val fileComments = commentsByLine[null].orEmpty()
            val fileThreads = threadsByLine[null].orEmpty()
            if (fileComments.isNotEmpty() || fileThreads.isNotEmpty()) {
                item(key = "review_file_comments_${file.filename}", contentType = "review_comment_block") {
                    ReviewInlineCommentBlock(
                        comments = fileComments,
                        threads = fileThreads,
                        threadActions = threadActions,
                        onEditPending = onEditPendingComment,
                        onDeletePending = onDeletePendingComment,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            if (isCollapsed) {
                item(key = "review_collapsed_${file.filename}", contentType = "review_collapsed") {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Text(
                                text = when {
                                    file.patch == null -> strings.reviewModeAutoCollapsedBinary
                                    entry.category == ReviewFileCategory.LOCK_OR_GENERATED -> strings.reviewModeAutoCollapsedGenerated
                                    else -> strings.reviewModeAutoCollapsedDeleted
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (file.patch != null) {
                                FilledTonalButton(onClick = onToggleExpandCollapsed) {
                                    Icon(Lucide.Eye, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(strings.reviewModeShowDiffAction)
                                }
                            }
                        }
                    }
                }
            } else if (file.hunks.isEmpty()) {
                item(key = "review_empty_${file.filename}", contentType = "review_empty") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (file.patch == null) strings.diffBinaryOrLarge else strings.diffEmptyPatch,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                if (entry.autoCollapsed) {
                    item(key = "review_collapse_btn_${file.filename}") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = onToggleExpandCollapsed) {
                                Text(strings.reviewModeHideDiffAction)
                            }
                        }
                    }
                }

                file.hunks.forEachIndexed { hunkIdx, hunk ->
                    val wordHighlights = hunkWordHighlights.getOrElse(hunkIdx) { emptyMap() }
                    item(key = "rv_hunk_${file.filename}_$hunkIdx", contentType = "rv_hunk") {
                        Box(
                            modifier = if (wrapLines) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().horizontalScroll(hScroll)
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                                modifier = diffRowModifier
                            ) {
                                Text(
                                    text = hunk.header,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = if (wrapLines) Int.MAX_VALUE else 1,
                                    softWrap = wrapLines,
                                    overflow = if (wrapLines) TextOverflow.Clip else TextOverflow.Visible,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    itemsIndexed(
                        items = hunk.lines,
                        key = { lineIdx, _ -> "rv_line_${file.filename}_${hunkIdx}_$lineIdx" },
                        contentType = { _, _ -> "rv_line" }
                    ) { lineIdx, line ->
                        val lineTarget = extractDiffLineNumberAndSide(line)
                        val matchingComments = remember(commentsByLine, lineTarget) {
                            if (lineTarget == null) {
                                emptyList()
                            } else {
                                val (num, side) = lineTarget
                                commentsByLine[num].orEmpty().filter { c ->
                                    c.diffSide == null || c.diffSide.equals(side, ignoreCase = true)
                                }
                            }
                        }
                        val matchingThreads = remember(threadsByLine, lineTarget) {
                            if (lineTarget == null) emptyList()
                            else {
                                val (num, side) = lineTarget
                                threadsByLine[num].orEmpty().filter { t ->
                                    t.diffSide == null || t.diffSide.equals(side, ignoreCase = true)
                                }
                            }
                        }

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Box(
                                modifier = if (wrapLines) {
                                    Modifier.fillMaxWidth()
                                } else {
                                    Modifier.fillMaxWidth().horizontalScroll(hScroll)
                                }
                            ) {
                                SelectionContainer {
                                    DiffLineRow(
                                        line = line,
                                        lineDigits = lineDigits,
                                        wrapLines = wrapLines,
                                        fontSizeSp = 12.5f,
                                        lineHeightSp = 19f,
                                        verticalPaddingDp = 3f,
                                        inlineHighlightRanges = wordHighlights[lineIdx].orEmpty(),
                                        modifier = diffRowModifier,
                                        onClick = if (onClickLine != null && line.kind != DiffLineKind.META) {
                                            { onClickLine(hunk, lineIdx, line) }
                                        } else null
                                    )
                                }
                            }

                            if (matchingComments.isNotEmpty() || matchingThreads.isNotEmpty()) {
                                ReviewInlineCommentBlock(
                                    comments = matchingComments,
                                    threads = matchingThreads,
                                    threadActions = threadActions,
                                    onEditPending = onEditPendingComment,
                                    onDeletePending = onDeletePendingComment,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReviewInlineCommentBlock(
    comments: List<PullReviewComment>,
    threads: List<PullReviewThread>,
    threadActions: ReviewThreadActions,
    onEditPending: (PullReviewComment) -> Unit,
    onDeletePending: (PullReviewComment) -> Unit,
    modifier: Modifier = Modifier
) {
    val publishedThreads = remember(threads) { actionablePublishedThreads(threads) }
    val publishedCommentIds = remember(publishedThreads) {
        publishedThreads.flatMap { it.comments }.mapTo(HashSet()) { it.id }
    }
    val standaloneComments = remember(comments, publishedCommentIds) {
        comments.filter { it.id !in publishedCommentIds }
    }
    val pendingActionsEnabled = !threadActions.globalBusy &&
        threadActions.busyThreadId == null &&
        threadActions.resolvingThreadId == null
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        publishedThreads.forEach { thread ->
            ReviewThreadCommentCard(
                thread = thread,
                threadActions = threadActions,
                onEditPending = onEditPending,
                onDeletePending = onDeletePending
            )
        }
        if (standaloneComments.isNotEmpty()) {
            ReviewPendingCommentsCard(
                comments = standaloneComments,
                canEdit = threadActions.pendingReviewCanUpdate,
                canDelete = threadActions.pendingReviewCanDelete,
                enabled = pendingActionsEnabled,
                onEditPending = onEditPending,
                onDeletePending = onDeletePending
            )
        }
    }
}

@Composable
private fun ReviewThreadCommentCard(
    thread: PullReviewThread,
    threadActions: ReviewThreadActions,
    onEditPending: (PullReviewComment) -> Unit,
    onDeletePending: (PullReviewComment) -> Unit
) {
    val strings = appStrings()
    val graphitePalette = LocalGraphitePalette.current
    val colorScheme = MaterialTheme.colorScheme
    val permissions = reviewThreadActionPermissions(thread, threadActions.enabled)
    val composerVisible = permissions.canReply && threadActions.replyState.threadId == thread.id
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (thread.isResolved || thread.isOutdated) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (thread.isResolved) {
                        ExpressiveStatusPill(
                            label = strings.reviewModeResolvedBadge,
                            containerColor = Color(0xFF16A34A).copy(alpha = 0.16f),
                            contentColor = GraphiteContrast.statusAccentColor(
                                colorScheme,
                                graphitePalette
                            ),
                            icon = Lucide.Check
                        )
                    }
                    if (thread.isOutdated) {
                        ExpressiveStatusPill(
                            label = strings.reviewModeOutdatedBadge,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            val threadBusy = threadActions.globalBusy ||
                threadActions.busyThreadId != null ||
                threadActions.resolvingThreadId != null
            ReviewInlineComments(
                comments = thread.comments,
                canEdit = threadActions.pendingReviewCanUpdate,
                canDelete = threadActions.pendingReviewCanDelete,
                enabled = !threadBusy,
                onEditPending = onEditPending,
                onDeletePending = onDeletePending
            )
            val showReplyAction = permissions.canReply && !composerVisible
            if (showReplyAction || permissions.resolutionAction != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (showReplyAction) {
                        TextButton(
                            enabled = !threadBusy,
                            onClick = { threadActions.onReplyClick(thread) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                Lucide.MessageSquare,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = strings.reviewModeReplyAction,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    when (permissions.resolutionAction) {
                        ReviewThreadResolutionAction.RESOLVE,
                        ReviewThreadResolutionAction.UNRESOLVE -> {
                            val action = permissions.resolutionAction
                            val resolvingThread = threadActions.resolvingThreadId == thread.id
                            TextButton(
                                enabled = !threadBusy,
                                onClick = { threadActions.onToggleResolved(thread) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                if (resolvingThread) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        if (action == ReviewThreadResolutionAction.UNRESOLVE) {
                                            Lucide.Undo2
                                        } else {
                                            Lucide.CircleCheck
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (action == ReviewThreadResolutionAction.UNRESOLVE) {
                                        strings.reviewModeUnresolveAction
                                    } else {
                                        strings.reviewModeResolveAction
                                    },
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                        null -> Unit
                    }
                }
            }
            if (composerVisible) {
                ReviewThreadReplyComposer(
                    thread = thread,
                    threadActions = threadActions,
                    canReply = permissions.canReply
                )
            }
        }
    }
}

@Composable
private fun ReviewPendingCommentsCard(
    comments: List<PullReviewComment>,
    canEdit: Boolean,
    canDelete: Boolean,
    enabled: Boolean,
    onEditPending: (PullReviewComment) -> Unit,
    onDeletePending: (PullReviewComment) -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ReviewInlineComments(
                comments = comments,
                canEdit = canEdit,
                canDelete = canDelete,
                enabled = enabled,
                onEditPending = onEditPending,
                onDeletePending = onDeletePending
            )
        }
    }
}

@Composable
private fun ReviewInlineComments(
    comments: List<PullReviewComment>,
    canEdit: Boolean,
    canDelete: Boolean,
    enabled: Boolean,
    onEditPending: (PullReviewComment) -> Unit,
    onDeletePending: (PullReviewComment) -> Unit
) {
    val strings = appStrings()
    comments.forEachIndexed { idx, comment ->
        if (idx > 0) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                UserAvatar(comment.author.avatarUrl, comment.author.login, sizeDp = 20)
                Text(
                    text = "@${comment.author.login}",
                    style = MaterialTheme.typography.labelMedium
                )
                if (comment.isPending) {
                    ExpressiveStatusPill(
                        label = strings.reviewModePendingBadge,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
                Spacer(Modifier.weight(1f))
                ReviewPendingCommentActions(
                    canEdit = comment.isPending && canEdit && comment.viewerCanUpdate,
                    canDelete = comment.isPending && canDelete && comment.viewerCanDelete,
                    enabled = enabled,
                    iconSize = 26.dp,
                    onEdit = { onEditPending(comment) },
                    onDelete = { onDeletePending(comment) }
                )
            }
            GitHubMarkdown(comment.body)
        }
    }
}

@Composable
internal fun ReviewPendingCommentActions(
    canEdit: Boolean,
    canDelete: Boolean,
    enabled: Boolean,
    iconSize: Dp = 28.dp,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = appStrings()
    if (canEdit) {
        IconButton(
            enabled = enabled,
            onClick = onEdit,
            modifier = Modifier.size(iconSize)
        ) {
            Icon(
                Lucide.Pencil,
                contentDescription = strings.reviewModeEditCommentDesc,
                modifier = Modifier.size(14.dp)
            )
        }
    }
    if (canDelete) {
        IconButton(
            enabled = enabled,
            onClick = onDelete,
            modifier = Modifier.size(iconSize)
        ) {
            Icon(
                Lucide.Trash2,
                contentDescription = strings.reviewModeDeleteCommentDesc,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun ReviewThreadReplyComposer(
    thread: PullReviewThread,
    threadActions: ReviewThreadActions,
    canReply: Boolean
) {
    val strings = appStrings()
    val reply = threadActions.replyState
    val replyBusy = threadActions.globalBusy || threadActions.busyThreadId != null
    val density = LocalDensity.current
    var composerSize by remember(thread.id) { mutableStateOf(IntSize.Zero) }
    val bringIntoViewRequester = remember(thread.id) { BringIntoViewRequester() }
    val imeBottom = WindowInsets.ime.getBottom(density)
    val toolbarClearancePx = with(density) { 96.dp.toPx() }
    LaunchedEffect(thread.id, reply.threadId, imeBottom > 0, composerSize) {
        if (reply.threadId != null && composerSize.height > 0) {
            bringIntoViewRequester.bringIntoView(
                Rect(
                    left = 0f,
                    top = 0f,
                    right = composerSize.width.toFloat(),
                    bottom = composerSize.height + toolbarClearancePx
                )
            )
        }
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { composerSize = it }
            .bringIntoViewRequester(bringIntoViewRequester)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (reply.errorMessage != null) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = reply.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            OutlinedTextField(
                value = reply.body,
                onValueChange = threadActions.onReplyBodyChange,
                enabled = !reply.isSubmitting && !replyBusy,
                label = { Text(strings.reviewModeReplyTitle) },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    enabled = !reply.isSubmitting && !replyBusy,
                    onClick = threadActions.onCancelReply
                ) {
                    Text(strings.cancel)
                }
                Spacer(Modifier.width(6.dp))
                Button(
                    enabled = canReply && reply.canSubmit && !replyBusy,
                    onClick = { threadActions.onSubmitReply(thread) }
                ) {
                    if (reply.isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(strings.issueCommentPost)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ReviewCommentComposerOverlay(
    filePath: String,
    hunk: DiffHunk?,
    endLineIndex: Int?,
    lineNumber: Int?,
    side: String,
    isEditingPending: Boolean,
    mode: ComposerMode,
    onModeChange: (ComposerMode) -> Unit,
    commentBody: String,
    onCommentBodyChange: (String) -> Unit,
    suggestionNote: String,
    onSuggestionNoteChange: (String) -> Unit,
    suggestedCode: String,
    onSuggestedCodeChange: (String) -> Unit,
    lineCount: Int,
    onChangeLineCount: (Int) -> Unit,
    saveAsPending: Boolean,
    onSaveAsPendingChange: (Boolean) -> Unit,
    isSubmitting: Boolean,
    errorMessage: String?,
    isAttachingMedia: Boolean,
    onAttachMedia: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    val strings = appStrings()
    var isPreviewMode by remember { mutableStateOf(false) }
    val supportsSuggestion = !isEditingPending && lineNumber != null && side == "RIGHT" && hunk != null && endLineIndex != null
    val canSave = if (mode == ComposerMode.SUGGESTION && supportsSuggestion) {
        suggestedCode.isNotEmpty()
    } else {
        commentBody.isNotBlank()
    }
    val saveLabel = when {
        isEditingPending -> strings.reviewModeSaveEditAction
        saveAsPending -> strings.reviewModeAddPendingAction
        else -> strings.reviewModePostSingleAction
    }

    MaxxingPredictiveBackContainer(
        enabled = true,
        onBack = { if (!isSubmitting) onDismiss() }
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxSize().imePadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(enabled = !isSubmitting, onClick = onDismiss) {
                                Icon(Lucide.X, contentDescription = strings.closeEditor)
                            }
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                                Text(
                                    text = when {
                                        isEditingPending -> strings.reviewModeEditCommentTitle
                                        lineNumber != null -> strings.reviewCommentLineTitle(filePath.substringAfterLast('/'), lineNumber)
                                        else -> strings.fileCommentTitle(filePath.substringAfterLast('/'))
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = filePath,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                enabled = !isSubmitting,
                                onClick = { isPreviewMode = !isPreviewMode }
                            ) {
                                Icon(
                                    if (isPreviewMode) Lucide.Pencil else Lucide.Eye,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (isPreviewMode) strings.writeMode else strings.previewMode, maxLines = 1, softWrap = false)
                            }
                            IconButton(
                                enabled = !isSubmitting && !isAttachingMedia && !isPreviewMode,
                                onClick = onAttachMedia
                            ) {
                                if (isAttachingMedia) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        Lucide.Paperclip,
                                        contentDescription = strings.editorAttachMedia,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Button(
                                enabled = canSave && !isSubmitting && !isAttachingMedia,
                                onClick = onSave,
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                if (isSubmitting) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Text(saveLabel, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (errorMessage != null) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    if (supportsSuggestion) {
                        MaxxingConnectedButtonGroup(
                            options = ComposerMode.entries,
                            selected = mode,
                            onSelect = onModeChange,
                            enabled = !isSubmitting,
                            labelProvider = { m ->
                                when (m) {
                                    ComposerMode.COMMENT -> strings.reviewModeCommentMode
                                    ComposerMode.SUGGESTION -> strings.reviewModeSuggestionMode
                                }
                            },
                            iconProvider = { m ->
                                when (m) {
                                    ComposerMode.COMMENT -> Lucide.MessageSquare
                                    ComposerMode.SUGGESTION -> Lucide.Sparkles
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (!isEditingPending) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = saveAsPending,
                                enabled = !isSubmitting,
                                onClick = { onSaveAsPendingChange(true) },
                                label = { Text(strings.reviewModeAddPendingAction) },
                                leadingIcon = if (saveAsPending) {
                                    { Icon(Lucide.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                } else null
                            )
                            FilterChip(
                                selected = !saveAsPending,
                                enabled = !isSubmitting,
                                onClick = { onSaveAsPendingChange(false) },
                                label = { Text(strings.reviewModePostSingleAction) },
                                leadingIcon = if (!saveAsPending) {
                                    { Icon(Lucide.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                } else null
                            )
                        }
                    }

                    if (isPreviewMode) {
                        val previewMarkdown = if (mode == ComposerMode.SUGGESTION && supportsSuggestion) {
                            buildSuggestedChangeComment(suggestionNote, suggestedCode)
                        } else {
                            commentBody
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(modifier = Modifier.padding(14.dp)) {
                                if (previewMarkdown.isBlank()) {
                                    Text(
                                        text = strings.nothingToPreview,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    GitHubMarkdown(previewMarkdown)
                                }
                            }
                        }
                    } else if (mode == ComposerMode.SUGGESTION && supportsSuggestion && hunk != null && endLineIndex != null && lineNumber != null) {
                        val (startLineNum, _) = remember(hunk, endLineIndex, lineCount) {
                            collectLineRangeForSuggestion(hunk, endLineIndex, lineCount)
                        }
                        val maxExpandableLines = remember(hunk, endLineIndex) {
                            collectLineRangeForSuggestion(hunk, endLineIndex, hunk.lines.size).second.size.coerceAtLeast(1)
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = if (lineCount > 1 && startLineNum != null && startLineNum < lineNumber) {
                                        strings.reviewModeLineRangeLabel(startLineNum, lineNumber)
                                    } else {
                                        strings.reviewModeLineSingleLabel(lineNumber)
                                    },
                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    enabled = !isSubmitting && lineCount > 1,
                                    onClick = { onChangeLineCount(1) },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Lucide.Minus, contentDescription = strings.reviewModeShrinkRange, modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    enabled = !isSubmitting && lineCount < maxExpandableLines,
                                    onClick = { onChangeLineCount(lineCount + 1) },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Lucide.Plus, contentDescription = strings.reviewModeExpandRangeUp, modifier = Modifier.size(16.dp))
                                }
                            }
                        }

                        OutlinedTextField(
                            value = suggestedCode,
                            onValueChange = onSuggestedCodeChange,
                            enabled = !isSubmitting,
                            label = { Text(strings.reviewModeSuggestedCodeLabel) },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            minLines = 3,
                            maxLines = 12,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = suggestionNote,
                            onValueChange = onSuggestionNoteChange,
                            enabled = !isSubmitting,
                            label = { Text(strings.reviewModeSuggestionNoteLabel) },
                            minLines = 2,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = commentBody,
                            onValueChange = onCommentBodyChange,
                            enabled = !isSubmitting,
                            label = { Text(strings.diffCommentBodyLabel) },
                            minLines = 6,
                            maxLines = 16,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}
