package com.sakshammittal.tidybyte.feature.cleanup.screenrecordings

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemGrid
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.NoThumbnails
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.sampleItem
import com.sakshammittal.tidybyte.feature.cleanup.common.sizeText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** Every sort applies: the list holds videos only. */
internal val RecordingSorts = ItemSort.options(includingVideos = true)

/**
 * The screen recording list (PRD §3.1, iOS `MediaCleanerViewModel`): the §1.3 rule, Largest first. No media filter:
 * iOS shows it for Chat Media only (`MediaCleanerView.swift:37`), and every screen recording is a video.
 */
class ScreenRecordingsViewModel(
    handle: SavedStateHandle,
    media: MediaRepository,
    flow: CleanupDeleteFlow,
    appScope: CoroutineScope,
) : ItemToolViewModel(
    handle, media, flow, CleanupTool.ScreenRecordings, appScope, ItemSort.Largest, { query(MediaQueries.screenRecordings) },
) {
    override val visible: StateFlow<List<MediaItem>?> =
        combine(items, sort, ::sorted).stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

/** AND-28. No Review with Swipe: PRD §2.1 has no screen recording deck. Delete and Restore run in [appScope]. */
@Composable
fun ScreenRecordingsScreen(
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    thumbnails: ThumbnailLoader,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val model = viewModel { ScreenRecordingsViewModel(createSavedStateHandle(), media, deleteFlow, appScope) }
    val sort by model.sort.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    ItemToolScreen(
        model = model,
        tool = CleanupTool.ScreenRecordings,
        explainer = stringResource(R.string.review_recorded_videos),
        emptyBody = stringResource(R.string.no_screen_recordings_were_found),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        actions = { _ -> SortMenu(sort, RecordingSorts, { it.label }, model::setSort) },
    ) { visible, _ ->
        ItemGrid(
            summary = pluralStringResource(R.plurals.n_items_x, visible.size, visible.size, sizeText(visible)),
            items = visible,
            loader = thumbnails,
            selection = selection,
            onToggle = model::toggle,
            onSelectAll = { model.selectAll(visible) },
            onDeselectAll = { model.deselectAll(visible) },
            onDelete = { model.delete.request(listOf(it)) },
        )
    }
}

@ThemePreviews
@Composable
private fun ScreenRecordingsPreview() = TidyTheme {
    val items = (1L..5).map { sampleItem(it, 40_000_000L - it * 6_000_000, "Screen_recording_$it.mp4", "video/mp4") }
    val selection = Selection(setOf(items[0].key))
    CleanupToolScreen(
        title = stringResource(R.string.screen_recordings),
        icon = R.drawable.ic_radio_button_checked,
        explainer = "",
        emptyBody = "",
        phase = ToolPhase.Results,
        selected = items.filter { it.key in selection },
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        actions = { SortMenu(ItemSort.Largest, RecordingSorts, { it.label }, {}) },
    ) {
        val summary = pluralStringResource(R.plurals.n_items_x, items.size, items.size, sizeText(items))
        ItemGrid(summary, items, NoThumbnails, selection, {}, {}, {}, {})
    }
}
