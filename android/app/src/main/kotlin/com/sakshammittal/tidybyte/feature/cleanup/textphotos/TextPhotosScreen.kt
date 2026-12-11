package com.sakshammittal.tidybyte.feature.cleanup.textphotos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemGrid
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.NoThumbnails
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.rememberToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.sampleItem
import kotlinx.coroutines.CoroutineScope

/**
 * Text Photos (AND-30). The dependencies come from `AppContainer`; [appScope] runs the scan and the deletes. Review in
 * Swipe hands the visible keys to [handoff] and opens the saved `textPhotos.<age>` deck (PRD §2.1).
 */
@Composable
fun TextPhotosScreen(
    scans: ScanRepository,
    media: MediaRepository,
    access: AccessRepository,
    analysis: AnalysisEngine,
    thumbnails: ThumbnailLoader,
    deleteFlow: CleanupDeleteFlow,
    handoff: IdHandoff,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    onReviewInSwipe: (Route.SwipeSession) -> Unit,
    onSelectMore: () -> Unit = {},
) {
    val vm = viewModel {
        TextPhotosViewModel(createSavedStateHandle(), scans, media, access, deleteFlow, appScope, TextPhotoScanner.of(analysis, thumbnails))
    }
    TextPhotosScreen(
        vm, scans, access, thumbnails, onBack,
        onReviewInSwipe = { keys, deckKey -> onReviewInSwipe(Route.SwipeSession(SwipeFilter.Custom(handoff.put(keys)), deckKey)) },
        onSelectMore = onSelectMore,
    )
}

/** [onReviewInSwipe] gets the visible keys and the deck key, on the click. */
@Composable
internal fun TextPhotosScreen(
    vm: TextPhotosViewModel,
    scans: ScanRepository,
    access: AccessRepository,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    onReviewInSwipe: (keys: List<String>, deckKey: String) -> Unit,
    onSelectMore: () -> Unit = {},
) {
    val accessState by access.state.collectAsStateWithLifecycle()
    val toolPhase = rememberToolPhase(scans, TextPhotosViewModel.TOOL, vm.resultCount)
    val newScan by vm.newScan.collectAsStateWithLifecycle()
    // "New Scan" shows the start screen again over the saved result.
    val phase = if (newScan && (toolPhase == ToolPhase.Results || toolPhase == ToolPhase.Empty)) ToolPhase.Idle else toolPhase
    val visible by vm.visible.collectAsStateWithLifecycle()
    val age by vm.age.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val skipped by vm.skipped.collectAsStateWithLifecycle()
    val failed by vm.failed.collectAsStateWithLifecycle()
    val shown = visible.orEmpty()
    ItemToolScreen(
        model = vm,
        tool = TextPhotosViewModel.TOOL,
        explainer = stringResource(R.string.notes_tickets_receipts_and_boards_you_photographed_are_often),
        emptyBody = stringResource(R.string.no_photos_full_of_text_are_this_old),
        onBack = onBack,
        partialAccess = accessState.media == MediaAccess.Partial,
        onSelectMore = onSelectMore,
        onReviewInSwipe = if (shown.isEmpty()) null else ({ onReviewInSwipe(shown.map { it.key }, age.deckKey) }),
        phase = phase,
        onCancel = vm::cancel,
        idleOptions = { Footnote() },
        actions = { SortMenu(sort, TextPhotoPolicy.sorts, { it.label }, vm::setSort) },
    ) { rows, _ ->
        TextPhotoResults(
            age = age,
            onAge = vm::chooseAge,
            visible = rows,
            skipped = skipped,
            failed = failed,
            selection = selection,
            thumbnails = thumbnails,
            onToggle = vm::toggle,
            onSelectAll = { vm.selectAll(rows) },
            onDeselectAll = { vm.deselectAll(rows) },
            onDelete = { vm.delete.request(listOf(it)) },
            onNewScan = vm::showNewScan,
        )
    }
}

/** What the scan leaves out, under the explainer. */
@Composable
private fun Footnote() = Text(
    stringResource(R.string.screenshots_and_favorites_are_not_included),
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
)

/** The tool on [CleanupToolScreen] for the previews: [ItemToolScreen] needs a ViewModel. */
@Composable
private fun PreviewScaffold(
    phase: ToolPhase,
    selected: List<MediaItem> = emptyList(),
    onReviewInSwipe: (() -> Unit)? = null,
    results: @Composable () -> Unit = {},
) = CleanupToolScreen(
    title = stringResource(R.string.text_photos),
    icon = R.drawable.ic_document_scanner,
    explainer = stringResource(R.string.notes_tickets_receipts_and_boards_you_photographed_are_often),
    emptyBody = stringResource(R.string.no_photos_full_of_text_are_this_old),
    phase = phase,
    selected = selected,
    onDelete = {},
    snackbar = remember { SnackbarHostState() },
    onScan = {},
    onCancel = {},
    onBack = {},
    onReviewInSwipe = onReviewInSwipe,
    idleOptions = { Footnote() },
    actions = { SortMenu(TextPhotoPolicy.defaultSort, TextPhotoPolicy.sorts, { it.label }, {}) },
    results = results,
)

/**
 * The age choice and New Scan, the photos the scan could not load or read, then the grid. An age with no match shows
 * "All Clear" under the age choice, so a wider age stays one tap away (iOS `resultsView`).
 */
@Composable
private fun TextPhotoResults(
    age: TextPhotoAge,
    onAge: (TextPhotoAge) -> Unit,
    visible: List<MediaItem>,
    skipped: Int,
    failed: Int,
    selection: Selection,
    thumbnails: ThumbnailLoader,
    onToggle: (MediaItem) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onDelete: (MediaItem) -> Unit,
    onNewScan: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            SortMenu(age, TextPhotoAge.entries, { it.label }, onAge, title = age.label)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onNewScan) { Text(stringResource(R.string.new_scan)) }
        }
        val notes = buildList {
            if (skipped > 0) add(pluralStringResource(R.plurals.platform_n_photo_had_no_local_analysis_image, skipped, skipped))
            if (failed > 0) add(pluralStringResource(R.plurals.n_photo_could_not_be_analyzed, failed, failed))
        }
        notes.forEach {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.lg),
            )
        }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                EmptyState(R.drawable.ic_check_circle, stringResource(R.string.all_clear), stringResource(R.string.no_photos_full_of_text_are_this_old))
            }
        } else {
            ItemGrid(
                summary = pluralStringResource(R.plurals.n_text_photo, visible.size, visible.size),
                items = visible,
                loader = thumbnails,
                selection = selection,
                onToggle = onToggle,
                onSelectAll = onSelectAll,
                onDeselectAll = onDeselectAll,
                onDelete = onDelete,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@ThemePreviews
@Composable
private fun TextPhotosIdlePreview() = TidyTheme { PreviewScaffold(ToolPhase.Idle) }

@ThemePreviews
@Composable
private fun TextPhotosResultsPreview() = TidyTheme {
    val items = (1L..6).map { sampleItem(it, 1_200_000L + it * 90_000, "IMG_2025031$it.jpg") }
    val selection = Selection(setOf(items[1].key))
    PreviewScaffold(ToolPhase.Results, items.filter { it.key in selection }, onReviewInSwipe = {}) {
        TextPhotoResults(TextPhotoAge.OneMonth, {}, items, 2, 1, selection, NoThumbnails, {}, {}, {}, {}, {})
    }
}

@ThemePreviews
@Composable
private fun TextPhotosNoneThisOldPreview() = TidyTheme {
    PreviewScaffold(ToolPhase.Results) {
        TextPhotoResults(TextPhotoAge.OneYear, {}, emptyList(), 0, 0, Selection(), NoThumbnails, {}, {}, {}, {}, {})
    }
}
