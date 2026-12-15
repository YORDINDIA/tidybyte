package com.sakshammittal.tidybyte.feature.cleanup.largefiles

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemHeader
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolViewModel
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaFilter
import com.sakshammittal.tidybyte.feature.cleanup.common.NoThumbnails
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.sampleItem
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The slider of iOS `LargeFilesView` and of Settings (PRD §3.1): 5 to 500 MB in steps of 5. */
private const val MIN_MB = 5f
private const val MAX_MB = 500f
private const val STEP_MB = 5f

/**
 * The large file list (PRD §3.1, iOS `LargeFilesViewModel`). It holds the whole library, so a new threshold needs no
 * new query (LF-06) and unknown sizes can be counted (LF-10). The list is the §1.3 `largeFiles` rule, which leaves out
 * unknown sizes (SAFE-19), then the media filter and the sort.
 */
class LargeFilesViewModel(
    handle: SavedStateHandle,
    media: MediaRepository,
    flow: CleanupDeleteFlow,
    appScope: CoroutineScope,
    private val preferences: Preferences,
) : ItemToolViewModel(handle, media, flow, CleanupTool.LargeFiles, appScope, ItemSort.Largest, MediaQueries.all) {
    private val state = handle

    /** Followed live, so this screen and Settings never disagree on the threshold (LF-06). */
    val settings: StateFlow<AppSettings?> = preferences.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val filter: StateFlow<MediaFilter> = handle.getStateFlow(FILTER, MediaFilter.All)

    override val visible: StateFlow<List<MediaItem>?> =
        combine(items, settings, filter, sort) { items, settings, filter, sort ->
            if (items == null || settings == null) return@combine null
            val large = MediaQueries.largeFiles(settings.largeFileThresholdBytes)
            sort.sort(filter.apply(items.filter(large::matches)))
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Items of unknown size, which the list leaves out (LF-10, SAFE-19). */
    val unknownSizes: StateFlow<Int> =
        items.map { items -> items.orEmpty().count { it.sizeBytes <= 0 } }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    fun setFilter(filter: MediaFilter) {
        state[FILTER] = filter
        // Photos have no length (iOS `LargeFilesViewModel.mediaFilter`).
        if (filter == MediaFilter.Photos && sort.value == ItemSort.Longest) setSort(ItemSort.Largest)
    }

    fun setThreshold(megabytes: Float) {
        viewModelScope.launch { preferences.set(PrefKeys.largeFileThresholdMB, megabytes.toDouble()) }
    }

    private companion object {
        const val FILTER = "filter"
    }
}

/**
 * iOS `ShareSheet` without its export step (PRD §3.1): `ACTION_SEND_MULTIPLE` with the `content://` URIs of [items],
 * which the receiver may read. The URIs go in `EXTRA_STREAM` and in the clip data, which the grant covers; the chooser
 * copies both.
 */
fun shareIntent(items: List<MediaItem>): Intent {
    val uris = items.map { it.uri }
    val types = items.map { it.mimeType }.distinct()
    val type = types.singleOrNull()
        ?: types.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" }
        ?: "*/*"
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        setType(type)
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, null)
}

/** AND-26. Delete, Restore and the threshold write run in [appScope] or the ViewModel, never in this screen. */
@Composable
fun LargeFilesScreen(
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    thumbnails: ThumbnailLoader,
    preferences: Preferences,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val model = viewModel { LargeFilesViewModel(createSavedStateHandle(), media, deleteFlow, appScope, preferences) }
    val context = LocalContext.current
    val sort by model.sort.collectAsStateWithLifecycle()
    val filter by model.filter.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val unknown by model.unknownSizes.collectAsStateWithLifecycle()
    ItemToolScreen(
        model = model,
        tool = CleanupTool.LargeFiles,
        explainer = stringResource(R.string.biggest_files_in_your_library),
        emptyBody = stringResource(
            R.string.no_files_larger_than_n_mb_lower_the_threshold_to_see_more,
            (settings?.largeFileThresholdMB ?: 10.0).toInt(),
        ),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        actions = { selected ->
            SortMenu(filter, MediaFilter.entries, { it.label }, model::setFilter, title = R.string.filter)
            SortMenu(sort, ItemSort.options(includingVideos = filter != MediaFilter.Photos), { it.label }, model::setSort)
            IconButton(onClick = { context.startActivity(shareIntent(selected)) }, enabled = selected.isNotEmpty()) {
                Icon(painterResource(R.drawable.ic_share), contentDescription = stringResource(R.string.share_selected))
            }
        },
    ) { visible, _ ->
        LargeFileResults(
            visible = visible,
            selection = selection,
            thresholdMb = settings?.largeFileThresholdMB?.toFloat() ?: return@ItemToolScreen,
            filter = filter,
            unknown = unknown,
            thumbnails = thumbnails,
            onThreshold = model::setThreshold,
            onToggle = model::toggle,
            onSelectAll = { model.selectAll(visible) },
            onDeselectAll = { model.deselectAll(visible) },
            onDelete = { model.delete.request(listOf(it)) },
        )
    }
}

@Composable
private fun LargeFileResults(
    visible: List<MediaItem>,
    selection: Selection,
    thresholdMb: Float,
    filter: MediaFilter,
    unknown: Int,
    thumbnails: ThumbnailLoader,
    onThreshold: (Float) -> Unit,
    onToggle: (MediaItem) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onDelete: (MediaItem) -> Unit,
) {
    val context = LocalContext.current
    // The slider moves at once; the setting is written when the drag ends.
    val slider = remember(thresholdMb) {
        SliderState(thresholdMb.coerceIn(MIN_MB, MAX_MB), 0, MIN_MB..MAX_MB)
    }
    val megabytes = slider.value
    // The same formatter as the rows, so the stated minimum matches how a file of that size reads (LF-05).
    val minSize = stringResource(R.string.min_size_x, Formatters.fileSize(context, (megabytes * 1_000_000).toLong()))
    LazyColumn(
        Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 720.dp).fillMaxWidth(),
        contentPadding = PaddingValues(bottom = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        item(key = "controls", contentType = "controls") {
            Column(Modifier.padding(horizontal = Spacing.lg)) {
                Text(minSize, style = MaterialTheme.typography.titleSmall)
                Slider(
                    state = slider,
                    // 5 MB steps (PRD §3.1) without `steps`: 98 tick marks would turn the track into a row of dots.
                    onValueChange = { slider.value = (it / STEP_MB).roundToInt() * STEP_MB },
                    onValueChangeFinished = { onThreshold(slider.value) },
                    modifier = Modifier.semantics { stateDescription = minSize },
                )
                ItemHeader(
                    summary = pluralStringResource(
                        R.plurals.n_files_x,
                        visible.size,
                        visible.size,
                        Formatters.fileSize(context, visible.sumOf { it.sizeBytes }),
                    ),
                    allSelected = visible.isNotEmpty() && visible.all { it.key in selection },
                    onSelectAll = onSelectAll,
                    onDeselectAll = onDeselectAll,
                )
            }
        }
        if (visible.isEmpty()) {
            item(key = "none", contentType = "note") { Note(emptyMessage(filter, megabytes.toInt())) }
        }
        items(visible, key = { it.key }, contentType = { "row" }) { item ->
            LargeFileRow(item, thumbnails, item.key in selection, { onToggle(item) }, { onDelete(item) })
        }
        if (unknown > 0) {
            item(key = "unknown", contentType = "note") {
                Note(pluralStringResource(R.plurals.n_items_with_unknown_size_are_not_listed, unknown, unknown))
            }
        }
    }
}

@Composable
private fun emptyMessage(filter: MediaFilter, megabytes: Int): String = stringResource(
    when (filter) {
        MediaFilter.All -> R.string.no_files_larger_than_n_mb_lower_the_threshold_to_see_more
        MediaFilter.Photos -> R.string.no_photos_larger_than_n_mb_lower_the_threshold_or_switch_to
        MediaFilter.Videos -> R.string.no_videos_larger_than_n_mb_lower_the_threshold_or_switch_to
    },
    megabytes,
)

@Composable
private fun Note(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md),
)

/** One file: a tap marks it; a swipe toward the start, or the accessibility action, asks to delete it alone. */
@Composable
private fun LargeFileRow(item: MediaItem, thumbnails: ThumbnailLoader, selected: Boolean, onToggle: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val tidy = LocalTidyColors.current
    val canDelete = LocalMediaChangesEnabled.current
    val deleteLabel = stringResource(R.string.delete_2)
    val swipe = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    SwipeToDismissBox(
        state = swipe,
        modifier = Modifier.padding(horizontal = Spacing.lg).clip(RoundedCornerShape(Spacing.lg)),
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = canDelete,
        onDismiss = {
            // The row stays until the confirm dialog is answered and the trash confirms it.
            scope.launch { swipe.reset() }
            if (canDelete) onDelete()
        },
        backgroundContent = {
            if (swipe.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                Box(
                    Modifier.fillMaxSize().background(tidy.deleteFill).padding(horizontal = Spacing.xxl),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = null, tint = tidy.onFill)
                }
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else panelColor)
                .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
                .semantics {
                    if (canDelete) customActions = listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true })
                }
                .padding(horizontal = Spacing.md, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            MediaThumbnail(item, thumbnails, Modifier.size(48.dp).clip(RoundedCornerShape(Spacing.md)))
            Column(Modifier.weight(1f)) {
                Text(
                    item.displayName, style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(
                        R.string.cleanup_size_and_date,
                        Formatters.fileSize(context, item.sizeBytes),
                        Formatters.mediumDate(item.dateMs, locale),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Checkbox(checked = selected, onCheckedChange = null)
        }
    }
}

@ThemePreviews
@Composable
private fun LargeFilesPreview() = TidyTheme {
    val items = listOf(
        sampleItem(1, 412_000_000, "VID_20260102_181502.mp4", "video/mp4"),
        sampleItem(2, 96_500_000, "PXL_20251224_RAW.dng", "image/x-adobe-dng"),
        sampleItem(3, 24_800_000, "PANO_20251101.jpg"),
    )
    val selection = Selection(setOf(items[0].key))
    CleanupToolScreen(
        title = stringResource(R.string.large_files),
        icon = R.drawable.ic_hard_drive,
        explainer = "",
        emptyBody = "",
        phase = ToolPhase.Results,
        selected = items.filter { it.key in selection },
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        actions = { SortMenu(ItemSort.Largest, ItemSort.entries, { it.label }, {}) },
    ) { LargeFileResults(items, selection, 10f, MediaFilter.All, 2, NoThumbnails, {}, {}, {}, {}, {}) }
}
