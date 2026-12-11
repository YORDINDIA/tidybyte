package com.sakshammittal.tidybyte.feature.cleanup.screenrecordings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.QueryGridTool
import com.sakshammittal.tidybyte.feature.cleanup.common.SortedItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.sizeText
import kotlinx.coroutines.CoroutineScope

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
) : SortedItemToolViewModel(
    handle, media, flow, CleanupTool.ScreenRecordings, appScope, ItemSort.Largest, MediaQueries.screenRecordings,
)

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
    QueryGridTool(
        model = viewModel { ScreenRecordingsViewModel(createSavedStateHandle(), media, deleteFlow, appScope) },
        tool = CleanupTool.ScreenRecordings,
        sorts = RecordingSorts,
        explainer = stringResource(R.string.review_recorded_videos),
        emptyBody = stringResource(R.string.no_screen_recordings_were_found),
        summary = { pluralStringResource(R.plurals.n_items_x, it.size, it.size, sizeText(it)) },
        thumbnails = thumbnails,
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
    )
}
