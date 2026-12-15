package com.sakshammittal.tidybyte.feature.swipe.session

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.core.data.db.DeckDao
import com.sakshammittal.tidybyte.core.data.db.MoveDao
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.ReviewProgress
import com.sakshammittal.tidybyte.core.designsystem.component.TidySnackbarHost
import com.sakshammittal.tidybyte.core.designsystem.component.canvasColor
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.feature.swipe.album.SessionAlbumPicker
import com.sakshammittal.tidybyte.feature.swipe.completion.MarkedItemsReview
import com.sakshammittal.tidybyte.feature.swipe.completion.SessionCompletion
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeCardDeck
import com.sakshammittal.tidybyte.feature.swipe.deck.reduceSwipeMotion
import com.sakshammittal.tidybyte.feature.swipe.decks.WorstShotsScanner
import kotlinx.coroutines.CoroutineScope

/** The swipe session (AND-16, AND-19). The ViewModel lives in this route's `NavEntry` store. */
@Composable
fun SwipeSessionScreen(
    filter: SwipeFilter,
    deckKey: String?,
    media: MediaRepository,
    deck: DeckDao,
    moves: MoveDao,
    mutations: MediaMutations,
    cleanupDelete: CleanupDeleteFlow,
    access: AccessRepository,
    preferences: Preferences,
    appScope: CoroutineScope,
    loader: ThumbnailLoader,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    customKeys: (String) -> List<String>? = { null },
    reviewReason: suspend (MediaItem) -> String? = { null },
    worstShots: WorstShotsScanner? = null,
    gate: SessionGate? = null,
    onReplayParked: () -> Unit = {},
    onOpenCleanup: () -> Unit = onExit,
    preparation: SwipeDeckPreparation? = null,
) {
    val vm = viewModel {
        SwipeSessionViewModel(
            createSavedStateHandle(), filter, deckKey, media, deck, moves, mutations, cleanupDelete, access, preferences, appScope,
            customKeys = customKeys, reviewReason = reviewReason, worstShots = worstShots, preparation = preparation,
        )
    }
    SwipeSession(vm, media, loader, onExit, modifier, gate, onReplayParked, onOpenCleanup)
}

/** The deck's wait: an indeterminate ring, or a Worst Shots scan ring that fills with its progress (PRD §2.12). */
@Composable
internal fun LoadingRing(progress: Float?, modifier: Modifier = Modifier) {
    if (progress == null) CircularProgressIndicator(modifier) else CircularProgressIndicator(progress = { progress }, modifier = modifier)
}

/** No trustworthy result is available yet. Keep retry separate from a successfully empty deck. */
@Composable
internal fun WorstShotsRetryNotice(@StringRes message: Int, onTryAgain: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(Spacing.xxl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
        Text(
            stringResource(message),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onTryAgain) { Text(stringResource(R.string.try_again)) }
    }
}

/** Which panel shows when no card is left and the completion screen does not. */
internal enum class SessionEnd { Lost, AllReviewed, CaughtUp, Empty }

internal val SwipeSessionViewModel.end: SessionEnd
    get() = when {
        handoffLost -> SessionEnd.Lost
        filter == SwipeFilter.NotSwipedYet -> SessionEnd.AllReviewed
        canStartOver -> SessionEnd.CaughtUp
        else -> SessionEnd.Empty
    }

/**
 * [onExit] leaves for the swipe home, [onOpenCleanup] for the Cleanup tab. [gate] learns about this session, so a deep
 * link or a tab tap waits for its marks (SAFE-15); [onReplayParked] runs when the marks no longer hold a parked link.
 */
@Composable
internal fun SwipeSession(
    vm: SwipeSessionViewModel,
    media: MediaRepository,
    loader: ThumbnailLoader,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    gate: SessionGate? = null,
    onReplayParked: () -> Unit = {},
    onOpenCleanup: () -> Unit = onExit,
) {
    val settings = vm.settings.collectAsStateWithLifecycle().value
    val startOverBlocked by vm.startOverBlocked.collectAsStateWithLifecycle()
    val sessionMoves by vm.sessionMoves.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var confirmStartOver by rememberSaveable { mutableStateOf(false) }
    var reviewOpen by rememberSaveable { mutableStateOf(false) }
    val cards = vm.upcoming
    val completion = vm.showCompletion
    // The marked files, for the thumbnails, the sizes and the grid. Gone files drop out here; the commit handles them.
    // Read only while the completion screen or the grid shows: a swipe never waits on it.
    val showMarked = completion || reviewOpen
    val marked by produceState(emptyList(), vm.pending, showMarked) {
        if (!showMarked) return@produceState
        val found = media.items(vm.pending)
        value = vm.pending.mapNotNull(found::get)
    }

    if (gate != null) {
        DisposableEffect(gate, vm) {
            gate.active = vm
            onDispose { if (gate.active === vm) gate.active = null }
        }
    }
    // Back and predictive back (targetSdk 36 routes both here): marks open the exit dialog (SAFE-15).
    BackHandler { vm.back() }
    val exitTo = vm.exitTo
    val decided = !vm.needsDeletionDecision
    LaunchedEffect(exitTo, decided) {
        when (exitTo) {
            // The pop replays a parked link.
            ExitTarget.Home -> onExit()
            ExitTarget.Cleanup -> onOpenCleanup()
            null -> if (decided) onReplayParked()
        }
    }
    NoticeEffect(vm, snackbar)

    SessionScaffold(
        position = vm.passed + 1,
        total = if (cards.isNullOrEmpty() || completion) 0 else vm.passed + cards.size,
        marked = vm.pending.size,
        onReview = { reviewOpen = true }.takeIf { !completion },
        onExit = vm::requestExit.takeIf { !completion },
        // With no mark left, Try Again has nothing to send.
        error = (if (vm.deletionLookupUnavailable) stringResource(R.string.something_went_wrong) else vm.deletionError).takeIf { vm.pending.isNotEmpty() },
        onRetry = { vm.commit() },
        onDismissError = vm::dismissError,
        snackbar = snackbar,
        modifier = modifier,
    ) {
        when {
            vm.libraryChanged || vm.analysisFailed -> WorstShotsRetryNotice(
                message = if (vm.libraryChanged) R.string.your_library_changed_during_analysis_try_worst_shots_again
                    else R.string.something_went_wrong,
                onTryAgain = { vm.load() },
                modifier = Modifier.align(Alignment.Center),
            )
            cards == null || settings == null || vm.reversing || vm.committing && !completion ->
                LoadingRing(vm.analysisProgress, Modifier.align(Alignment.Center))
            completion -> SessionCompletion(
                markedCount = vm.pending.size,
                marked = marked,
                loader = loader,
                moveFolders = sessionMoves.map { it.toRelativePath },
                stats = vm.stats,
                cardsRemain = cards.isNotEmpty(),
                busy = vm.committing,
                onReview = { reviewOpen = true },
                onDelete = { vm.commit() },
                onKeepAll = vm::discardMarks,
                onResume = vm::resume,
                onStartAnother = { vm.finish(ExitTarget.Home) },
                onCleanup = { vm.finish(ExitTarget.Cleanup) },
            )
            cards.isEmpty() -> SessionEndPanel(
                end = vm.end,
                startOverBlocked = startOverBlocked,
                onStartOver = { confirmStartOver = true },
                onTryAgain = { vm.load() },
                onLeave = vm::requestExit,
            )
            else -> SwipeCardDeck(
                cards = cards.take(3),
                canUndo = vm.canUndo,
                onDecide = { item, action -> vm.decide(item, action) },
                onUndo = { vm.undo() },
                loader = loader,
                snackbar = snackbar,
                reduceMotion = reduceSwipeMotion(settings.reduceSwipeMotion, context),
                hapticsEnabled = settings.hapticsEnabled,
                showZoomHint = !settings.hasSeenZoomHint,
                onZoomHintShown = vm::zoomHintShown,
                modifier = Modifier.fillMaxSize(),
                reviewReason = vm.reason,
                prefetch = cards.asSequence().drop(3).take(10).map { it.item }.toList(),
            )
        }
    }

    if (completion) {
        // Once per completion with nothing left to decide (PRD §6.2).
        LaunchedEffect(vm.pending.isEmpty()) { vm.completionShown() }
    }
    if (reviewOpen && vm.pending.isNotEmpty()) {
        MarkedItemsReview(
            items = marked,
            loader = loader,
            busy = vm.committing,
            onCancel = { reviewOpen = false },
            onApply = { unchecked ->
                reviewOpen = false
                vm.unmark(unchecked)
            },
            onDelete = { unchecked ->
                reviewOpen = false
                vm.unmark(unchecked)
                vm.commit()
            },
        )
    }
    if (vm.exitDialog != null) {
        ExitDialog(
            count = vm.pending.size,
            saved = vm.deckKey != null,
            onDelete = { vm.commit() },
            onKeepForLater = vm::keepForLater,
            onKeepAll = vm::keepAll,
            onCancel = {
                vm.cancelExit()
                // Cancel is a choice to stay: a parked link must not replay over it later.
                gate?.clearParked()
            },
        )
    }
    if (confirmStartOver) {
        StartOverDialog(
            onConfirm = {
                confirmStartOver = false
                vm.startOver()
            },
            onCancel = { confirmStartOver = false },
        )
    }
    vm.albumFor?.let { item ->
        SessionAlbumPicker(
            item = item,
            folders = vm.albumFolders,
            recents = settings?.recentAlbumIds.orEmpty(),
            chatFolders = settings?.chatAlbumIDs,
            partialAccess = vm.partialAccess,
            onPick = { path -> vm.pickAlbum(path) },
            onKeepWithoutAlbum = { vm.keepWithoutAlbum() },
            onDismiss = vm::dismissAlbum,
            retryFolders = if (vm.albumReadFailed) vm::retryAlbumFolders else null,
        )
    }
}

/** The session frame: "N of M", the trash count, Exit, the "Deletion Error" banner and the snackbars. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionScaffold(
    position: Int,
    total: Int,
    marked: Int,
    onReview: (() -> Unit)?,
    onExit: (() -> Unit)?,
    error: String?,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    snackbar: SnackbarHostState,
    modifier: Modifier = Modifier,
    body: @Composable BoxScope.() -> Unit,
) {
    Scaffold(
        modifier,
        containerColor = canvasColor,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = canvasColor),
                    title = {
                        Text(
                            if (total > 0) stringResource(R.string.n_of_n, minOf(position, total), total)
                            else stringResource(R.string.swipe),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    actions = {
                        if (marked > 0 && onReview != null) TrashCount(marked, onReview)
                        if (onExit != null) {
                            FilledTonalButton(onClick = onExit, modifier = Modifier.padding(horizontal = Spacing.sm)) {
                                Text(stringResource(R.string.exit))
                            }
                        }
                    },
                )
                if (total > 0 && onExit != null) {
                    ReviewProgress(position, total, Modifier.padding(horizontal = Spacing.lg))
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (error != null) DeletionErrorBanner(marked, error, onRetry, onDismissError)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                body()
                // Top: at the bottom the toast would cover the action row.
                TidySnackbarHost(snackbar, Modifier.align(Alignment.TopCenter))
            }
        }
    }
}

@Composable
private fun TrashCount(marked: Int, onClick: () -> Unit) {
    val label = stringResource(R.string.review_marked_items) + ", " + pluralStringResource(R.plurals.n_item_marked_for_deletion, marked, marked)
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = LocalTidyColors.current.deleteText),
        modifier = Modifier.clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
        },
    ) {
        Icon(painterResource(R.drawable.ic_delete), contentDescription = null)
        Spacer(Modifier.width(Spacing.xs))
        Text(stringResource(R.string.n, marked))
    }
}

@Composable
private fun DeletionErrorBanner(count: Int, reason: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
    ) {
        Column(Modifier.padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.md, bottom = Spacing.xs)) {
            Text(stringResource(R.string.deletion_error), style = MaterialTheme.typography.titleMedium)
            Text(
                pluralStringResource(R.plurals.failed_to_delete_n_photo_x, count, count, reason),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = Spacing.sm),
            )
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                TextButton(onClick = onRetry, enabled = LocalMediaChangesEnabled.current) { Text(stringResource(R.string.try_again)) }
            }
        }
    }
}

/** The end of the cards when no completion screen shows: a finished deck, an empty filter or a lost handoff. */
@Composable
internal fun SessionEndPanel(
    end: SessionEnd,
    startOverBlocked: Boolean,
    onStartOver: () -> Unit,
    onTryAgain: () -> Unit,
    onLeave: () -> Unit,
) {
    when (end) {
        // The Custom list lived only in memory: after a process death nothing can rebuild it.
        SessionEnd.Lost -> EndPanel(
            R.drawable.ic_photo_library,
            stringResource(R.string.swipe_deck_gone_title),
            stringResource(R.string.swipe_deck_gone_body),
        ) {
            Button(onClick = onLeave) { Text(stringResource(R.string.swipe_go_back)) }
        }
        SessionEnd.AllReviewed -> EndPanel(
            R.drawable.ic_check_circle,
            stringResource(R.string.all_photos_reviewed),
            stringResource(R.string.you_ve_already_swiped_through_all_your_photos_try_all_media),
        ) {
            Button(onClick = onLeave) { Text(stringResource(R.string.try_another_filter)) }
        }
        SessionEnd.CaughtUp -> EndPanel(
            R.drawable.ic_check_circle,
            stringResource(R.string.all_caught_up),
            stringResource(R.string.every_photo_in_this_deck_has_a_decision_start_over_to_review),
        ) {
            Button(onClick = onStartOver, enabled = !startOverBlocked) { Text(stringResource(R.string.start_over)) }
            if (startOverBlocked) {
                Text(
                    stringResource(R.string.swipe_start_over_after_moves),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        SessionEnd.Empty -> EndPanel(
            R.drawable.ic_check_circle,
            stringResource(R.string.all_caught_up),
            stringResource(R.string.no_more_photos_to_review_with_this_filter),
        ) {
            Button(onClick = onTryAgain) { Text(stringResource(R.string.try_again)) }
        }
    }
}

/** Centered when it fits, scrolls at large text sizes. */
@Composable
private fun EndPanel(@DrawableRes icon: Int, title: String, body: String, actions: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        Box(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height), contentAlignment = Alignment.Center) {
            EmptyState(icon, title, body, action = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.sm), content = actions)
            })
        }
    }
}

/** The exit gate (PRD §2.5 step 3, `SessionCompletionView.swift:165-198`). */
@Composable
internal fun ExitDialog(count: Int, saved: Boolean, onDelete: () -> Unit, onKeepForLater: () -> Unit, onKeepAll: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(pluralStringResource(R.plurals.n_item_marked_for_deletion, count, count)) },
        text = { Text(stringResource(R.string.platform_deleted_items_go_to_recently_deleted_in_photos_where_you_can)) },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onDelete, enabled = LocalMediaChangesEnabled.current, colors = ButtonDefaults.textButtonColors(contentColor = LocalTidyColors.current.deleteText)) {
                    Text(pluralStringResource(R.plurals.delete_n_item, count, count))
                }
                if (saved) TextButton(onClick = onKeepForLater) { Text(stringResource(R.string.keep_for_later)) }
                TextButton(onClick = onKeepAll) { Text(stringResource(R.string.keep_all_items)) }
                TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun StartOverDialog(onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.start_this_deck_over)) },
        text = { Text(stringResource(R.string.photos_you_kept_skipped_or_added_to_albums_here_show_again_p)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.start_over)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Shows the ViewModel's notice. It is consumed only after its snackbar ends, so a rotation shows it again and a
 * Restore stays on offer.
 */
@Composable
private fun NoticeEffect(vm: SwipeSessionViewModel, snackbar: SnackbarHostState) {
    val resources = LocalResources.current
    val notice = vm.notice
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        when (notice) {
            is SessionNotice.Deleted -> {
                val batch = notice.outcome.notice
                val text = deletedText(resources, notice)
                if (text == null) {
                    vm.consume(notice)
                    return@LaunchedEffect
                }
                val restore = batch?.takeIf { it.restoreItems.isNotEmpty() }?.let { resources.getString(R.string.swipe_restore) }
                val answer = snackbar.showSnackbar(text, restore, duration = SnackbarDuration.Long)
                vm.consume(notice)
                if (batch != null) {
                    if (answer == SnackbarResult.ActionPerformed) vm.restore(batch) else vm.dismissDeletion(batch)
                }
            }
            else -> {
                snackbar.showSnackbar(simpleText(resources, notice))
                vm.consume(notice)
            }
        }
    }
}

private fun simpleText(res: Resources, notice: SessionNotice): String = when (notice) {
    SessionNotice.CantUndo -> res.getString(R.string.swipe_cant_undo_photo)
    SessionNotice.MoveBackCancelled -> res.getString(R.string.swipe_move_back_cancelled)
    is SessionNotice.UndoFailed -> res.getString(R.string.failed_to_undo_album_change_x, notice.reason)
    is SessionNotice.Deleted -> error("shown by NoticeEffect")
}

/** PRD §2.5 step 5: the problem first, else "Moved N items to trash"; then the changed-file notes. Null = nothing. */
internal fun deletedText(res: Resources, notice: SessionNotice.Deleted): String? {
    val outcome = notice.outcome
    val credited = outcome.credited.size
    val problem = when (outcome.message) {
        DeleteOutcome.Message.NothingDeleted -> res.getString(R.string.nothing_was_deleted)
        // An error shows in the "Deletion Error" banner instead.
        DeleteOutcome.Message.SomeFailed -> if (outcome.error != null) null else res.getString(
            R.string.deleted_n_of_n_items_n_couldn_t_be_deleted_try_again,
            credited,
            credited + outcome.failed.size,
            outcome.failed.size,
        )
        DeleteOutcome.Message.Dropped, null -> null
    }
    val moved = outcome.notice?.let { res.getQuantityString(R.plurals.swipe_moved_n_items_to_trash, it.itemCount, it.itemCount) }
    val changed = notice.changed.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.swipe_n_changed_not_deleted, it, it) }
    val notMoved = notice.movesChanged.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.swipe_n_changed_not_moved, it, it) }
    return listOfNotNull(problem ?: moved, changed, notMoved).joinToString(" ").ifEmpty { null }
}
