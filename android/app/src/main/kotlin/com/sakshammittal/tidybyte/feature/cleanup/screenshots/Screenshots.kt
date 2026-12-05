package com.sakshammittal.tidybyte.feature.cleanup.screenshots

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
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.deckKey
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

/** iOS `ScreenshotSortOrder`: Newest is the default. */
internal val ScreenshotSorts = listOf(ItemSort.Newest, ItemSort.Oldest, ItemSort.Largest)

/** The screenshot list (PRD §3.2, iOS `ScreenshotCleanerViewModel`): the §1.3 screenshot rule. */
class ScreenshotsViewModel(
    handle: SavedStateHandle,
    media: MediaRepository,
    flow: CleanupDeleteFlow,
    appScope: CoroutineScope,
) : ItemToolViewModel(handle, media, flow, CleanupTool.Screenshots, appScope, ItemSort.Newest, { query(MediaQueries.screenshots) }) {
    override val visible: StateFlow<List<MediaItem>?> =
        combine(items, sort, ::sorted).stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

/** The Review with Swipe target: the saved `screenshots` deck (PRD §2.1). */
val ScreenshotsDeck = Route.SwipeSession(SwipeFilter.Screenshots, SwipeFilter.Screenshots.deckKey)

/** AND-29. [onReviewInSwipe] gets [ScreenshotsDeck]. Delete and Restore run in [appScope]. */
@Composable
fun ScreenshotsScreen(
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    thumbnails: ThumbnailLoader,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    onReviewInSwipe: (Route.SwipeSession) -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val model = viewModel { ScreenshotsViewModel(createSavedStateHandle(), media, deleteFlow, appScope) }
    val sort by model.sort.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    ItemToolScreen(
        model = model,
        tool = CleanupTool.Screenshots,
        explainer = stringResource(R.string.review_clean_up_screenshots),
        emptyBody = stringResource(R.string.you_don_t_have_any_screenshots_in_your_library),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = { onReviewInSwipe(ScreenshotsDeck) },
        actions = { _ -> SortMenu(sort, ScreenshotSorts, { it.label }, model::setSort) },
    ) { visible, _ ->
        ItemGrid(
            summary = pluralStringResource(R.plurals.n_screenshots_x, visible.size, visible.size, sizeText(visible)),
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
private fun ScreenshotsPreview() = TidyTheme {
    val items = (1L..7).map { sampleItem(it, 900_000L + it * 150_000, "Screenshot_2026010$it.png", "image/png") }
    val selection = Selection(setOf(items[0].key, items[3].key))
    CleanupToolScreen(
        title = stringResource(R.string.screenshots),
        icon = R.drawable.ic_screenshot,
        explainer = "",
        emptyBody = "",
        phase = ToolPhase.Results,
        selected = items.filter { it.key in selection },
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        onReviewInSwipe = {},
        actions = { SortMenu(ItemSort.Newest, ScreenshotSorts, { it.label }, {}) },
    ) {
        val summary = pluralStringResource(R.plurals.n_screenshots_x, items.size, items.size, sizeText(items))
        ItemGrid(summary, items, NoThumbnails, selection, {}, {}, {}, {})
    }
}
