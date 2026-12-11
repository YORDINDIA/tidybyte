package com.sakshammittal.tidybyte.feature.cleanup.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.QueryGridTool
import com.sakshammittal.tidybyte.feature.cleanup.common.SortedItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.sizeText
import kotlinx.coroutines.CoroutineScope

/** iOS `ScreenshotSortOrder`: Newest is the default. */
internal val ScreenshotSorts = listOf(ItemSort.Newest, ItemSort.Oldest, ItemSort.Largest)

/** The screenshot list (PRD §3.2, iOS `ScreenshotCleanerViewModel`): the §1.3 screenshot rule. */
class ScreenshotsViewModel(
    handle: SavedStateHandle,
    media: MediaRepository,
    flow: CleanupDeleteFlow,
    appScope: CoroutineScope,
) : SortedItemToolViewModel(handle, media, flow, CleanupTool.Screenshots, appScope, ItemSort.Newest, MediaQueries.screenshots)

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
    QueryGridTool(
        model = viewModel { ScreenshotsViewModel(createSavedStateHandle(), media, deleteFlow, appScope) },
        tool = CleanupTool.Screenshots,
        sorts = ScreenshotSorts,
        explainer = stringResource(R.string.review_clean_up_screenshots),
        emptyBody = stringResource(R.string.you_don_t_have_any_screenshots_in_your_library),
        summary = { pluralStringResource(R.plurals.n_screenshots_x, it.size, it.size, sizeText(it)) },
        thumbnails = thumbnails,
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = { onReviewInSwipe(ScreenshotsDeck) },
    )
}
