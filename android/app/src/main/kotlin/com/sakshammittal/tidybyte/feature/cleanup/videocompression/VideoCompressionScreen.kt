package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.iconRes
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionBar
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionHistoryButton
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessageDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRowLabel
import com.sakshammittal.tidybyte.feature.cleanup.common.DeleteOriginalsSwitch
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemHeader
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepScreenOn
import com.sakshammittal.tidybyte.feature.cleanup.common.NoThumbnails
import com.sakshammittal.tidybyte.feature.cleanup.common.OriginalsKeptDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.PresetMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.deviceEncoderTypes
import com.sakshammittal.tidybyte.feature.cleanup.common.replaceOriginalsExplainer
import com.sakshammittal.tidybyte.feature.cleanup.common.sampleItem
import com.sakshammittal.tidybyte.feature.cleanup.common.sizeText
import kotlinx.coroutines.CoroutineScope

/** AND-35. The batch runs in [compression], so it goes on when this screen closes; the deletes run in [appScope]. */
@Composable
fun VideoCompressionScreen(
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    thumbnails: ThumbnailLoader,
    preferences: Preferences,
    compression: CompressionRunner,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    onOpenHistory: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext
    val vm = viewModel {
        val transcoder = Media3Transcoder(app) { width, height -> deviceEncoderTypes(width, height) }
        VideoCompressionViewModel(
            createSavedStateHandle(), media, deleteFlow, appScope, compression, preferences, transcoder, transcoder.fraction,
        )
    }
    VideoCompressionScreen(vm, thumbnails, onBack, onOpenHistory, partialAccess, onSelectMore)
}

@Composable
internal fun VideoCompressionScreen(
    vm: VideoCompressionViewModel,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    onOpenHistory: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val sort by vm.sort.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val rows by vm.rows.collectAsStateWithLifecycle()
    val deleteOriginals by vm.deleteOriginals.collectAsStateWithLifecycle()
    val progress by vm.session.progress.collectAsStateWithLifecycle()
    val kept by vm.session.kept.collectAsStateWithLifecycle()
    val message by vm.session.message.collectAsStateWithLifecycle()
    val running = progress?.running == true
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (running) KeepScreenOn()
    ItemToolScreen(
        model = vm,
        tool = VideoCompressionViewModel.TOOL,
        explainer = stringResource(R.string.compress_videos_to_save_space),
        emptyBody = stringResource(R.string.you_don_t_have_any_videos_in_your_library),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        actions = {
            SortMenu(sort, VideoCompressionPolicy.sorts, { it.label }, vm::setSort)
        },
        alwaysActions = { CompressionHistoryButton(onOpenHistory) },
        bottomBar = { selected ->
            CompressionBar(selected, progress, onCompress = { confirm = true }, onCancel = vm::stop) {
                QualityMenu(selected, presets, deleteOriginals) { vm.setPreset(selected, it) }
            }
        },
    ) { visible, selected ->
        VideoResults(
            visible = visible,
            selection = selection,
            presets = presets,
            rows = rows,
            showSwitch = selected.isNotEmpty() && !running,
            deleteOriginals = deleteOriginals,
            thumbnails = thumbnails,
            onDeleteOriginals = vm::setDeleteOriginals,
            onToggle = vm::toggle,
            onSelectAll = { vm.selectAll(visible) },
            onDeselectAll = { vm.deselectAll(visible) },
            onPreset = vm::setPreset,
        )
        if (confirm && selected.isNotEmpty()) {
            ConfirmDialog(selected.size, deleteOriginals, onConfirm = { confirm = false; vm.compress(selected) }, onDismiss = { confirm = false })
        }
    }
    // One dialog at a time: the failure summary first, then the kept originals.
    if (kept.isNotEmpty() && !running && message == null) {
        OriginalsKeptDialog(kept.size, vm.session::tryAgain, vm.session::removeCopies, vm.session::keepBoth)
    }
    message?.let { CompressionMessageDialog(it, R.string.there_isn_t_enough_free_space_to_compress_the_selected_video, vm.session::dismissMessage) }
}

@Composable
private fun ConfirmDialog(count: Int, deleteOriginals: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.compress_videos)) },
    text = {
        Text(
            if (deleteOriginals) {
                replaceOriginalsExplainer(stringResource(R.string.a_new_smaller_copy_of_each_video), stringResource(R.string.the_original_videos))
            } else {
                stringResource(R.string.cleanup_video_copies_keep_originals)
            },
        )
    },
    confirmButton = { TextButton(onClick = onConfirm, enabled = LocalMediaChangesEnabled.current) { Text(pluralStringResource(R.plurals.compress_n_videos, count, count)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
)

private val presetGroups = listOf(null to VideoPreset.entries)

/** The bar's one preset for every mark: "Quality: 720p", or "Mixed" when the marks differ. */
@Composable
private fun QualityMenu(selected: List<MediaItem>, presets: VideoPresets, deleteOriginals: Boolean, onPick: (VideoPreset) -> Unit) {
    val chosen = selected.map(presets::of).distinct().singleOrNull()
    val label = chosen?.let { stringResource(it.label) } ?: stringResource(R.string.mixed)
    val description = stringResource(R.string.quality_for_selected_items)
    PresetMenu(
        stringResource(if (deleteOriginals) R.string.quality_x else R.string.quality_x_keep_originals, label),
        presetGroups,
        chosen,
        { stringResource(it.label) },
        onPick,
        modifier = Modifier.semantics { contentDescription = description },
        description = { stringResource(it.description) },
    )
}

/** The count and size, the Delete Originals switch with marks, then one row per video (iOS `contentView`). */
@Composable
private fun VideoResults(
    visible: List<MediaItem>,
    selection: Selection,
    presets: VideoPresets,
    rows: Map<String, CompressionRow>,
    showSwitch: Boolean,
    deleteOriginals: Boolean,
    thumbnails: ThumbnailLoader,
    onDeleteOriginals: (Boolean) -> Unit,
    onToggle: (MediaItem) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onPreset: (MediaItem, VideoPreset) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "header", contentType = "header") {
            Column(Modifier.padding(horizontal = Spacing.lg)) {
                ItemHeader(
                    summary = pluralStringResource(R.plurals.n_items_x, visible.size, visible.size, sizeText(visible)),
                    allSelected = visible.isNotEmpty() && visible.all { it.key in selection },
                    onSelectAll = onSelectAll,
                    onDeselectAll = onDeselectAll,
                )
                if (showSwitch) DeleteOriginalsSwitch(deleteOriginals, onDeleteOriginals)
            }
        }
        items(visible, key = { it.key }, contentType = { "row" }) { item ->
            VideoRow(
                item = item,
                preset = presets.of(item),
                row = rows[item.key],
                selected = item.key in selection,
                thumbnails = thumbnails,
                onToggle = { onToggle(item) },
                onPreset = { onPreset(item, it) },
            )
        }
    }
}

/** One video: a tap marks it. The preset menu, the size and length, the estimate and the state (iOS `videoRow`). */
@Composable
private fun VideoRow(
    item: MediaItem,
    preset: VideoPreset,
    row: CompressionRow?,
    selected: Boolean,
    thumbnails: ThumbnailLoader,
    onToggle: () -> Unit,
    onPreset: (VideoPreset) -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        MediaThumbnail(item, thumbnails, Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f)) {
            Text(Formatters.mediumDate(item.dateMs, locale), style = MaterialTheme.typography.bodyMedium)
            PresetMenu(stringResource(preset.label), presetGroups, preset, { stringResource(it.label) }, onPreset)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (item.width > 0 && item.height > 0) {
                    Text(stringResource(R.string.cleanup_dimensions, item.width, item.height), style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Text(DateUtils.formatElapsedTime(item.durationMs / 1000), style = MaterialTheme.typography.bodySmall, color = muted)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown),
                    style = MaterialTheme.typography.titleSmall,
                )
                // A bitrate guess, so muted and labelled; shown only when the export saves space.
                if (VideoCompressionPolicy.showsEstimate(item, preset)) {
                    val estimate = VideoCompressionPolicy.estimate(item, preset)
                    Text(stringResource(R.string.est_x, Formatters.fileSize(context, estimate)), style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
            CompressionRowLabel(row, Modifier.padding(top = Spacing.xs))
        }
        Checkbox(checked = selected, onCheckedChange = null)
    }
}

private val previewItems = listOf(
    sampleItem(1, 412_000_000, "VID_20260102_181502.mp4", "video/mp4"),
    sampleItem(2, 96_500_000, "VID_20251224_093011.mp4", "video/mp4"),
    sampleItem(3, 24_800_000, "VID_20251101_120000.mp4", "video/mp4"),
)

@ThemePreviews
@Composable
private fun VideoCompressionPreview() = TidyTheme {
    val selected = previewItems.take(2)
    CleanupToolScreen(
        title = stringResource(R.string.video_compression),
        icon = VideoCompressionViewModel.TOOL.iconRes,
        explainer = "",
        emptyBody = "",
        phase = ToolPhase.Results,
        selected = selected,
        onDelete = {},
        snackbar = remember { SnackbarHostState() },
        onScan = {},
        onCancel = {},
        onBack = {},
        actions = {
            SortMenu(ItemSort.Largest, VideoCompressionPolicy.sorts, { it.label }, {})
            CompressionHistoryButton {}
        },
        bottomBar = { CompressionBar(selected, null, {}, {}) { QualityMenu(selected, VideoPresets(), deleteOriginals = true) {} } },
    ) {
        VideoResults(
            visible = previewItems,
            selection = Selection(selected.mapTo(HashSet()) { it.key }),
            presets = VideoPresets(mapOf(previewItems[1].key to VideoPreset.Hd720)),
            rows = mapOf(previewItems[0].key to CompressionRow.Exporting(0.4f), previewItems[1].key to CompressionRow.Waiting),
            showSwitch = true,
            deleteOriginals = true,
            thumbnails = NoThumbnails,
            onDeleteOriginals = {},
            onToggle = {},
            onSelectAll = {},
            onDeselectAll = {},
            onPreset = { _, _ -> },
        )
    }
}
