package com.sakshammittal.tidybyte.feature.cleanup.photocompression

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.res.painterResource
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
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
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
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessageDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRowLabel
import com.sakshammittal.tidybyte.feature.cleanup.common.DeleteOriginalsSwitch
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemHeader
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import com.sakshammittal.tidybyte.feature.cleanup.common.NoThumbnails
import com.sakshammittal.tidybyte.feature.cleanup.common.OriginalsKeptDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.deviceEncoderTypes
import com.sakshammittal.tidybyte.feature.cleanup.common.replaceOriginalsExplainer
import com.sakshammittal.tidybyte.feature.cleanup.common.sampleItem
import kotlinx.coroutines.CoroutineScope

/** AND-36. The batch runs in [compression], so it goes on when this screen closes; the deletes run in [appScope]. */
@Composable
fun PhotoCompressionScreen(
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
        val codec = PhotoCodec(app, PhotoFormat.choose(deviceEncoderTypes()))
        PhotoCompressionViewModel(createSavedStateHandle(), media, deleteFlow, appScope, compression, preferences, codec, app.cacheDir)
    }
    PhotoCompressionScreen(vm, thumbnails, onBack, onOpenHistory, partialAccess, onSelectMore)
}

@Composable
internal fun PhotoCompressionScreen(
    vm: PhotoCompressionViewModel,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    onOpenHistory: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val showAll by vm.showAll.collectAsStateWithLifecycle()
    val sort by vm.photoSort.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val measured by vm.measured.collectAsStateWithLifecycle()
    val measuring by vm.measuring.collectAsStateWithLifecycle()
    val rows by vm.rows.collectAsStateWithLifecycle()
    val deleteOriginals by vm.deleteOriginals.collectAsStateWithLifecycle()
    val progress by vm.session.progress.collectAsStateWithLifecycle()
    val kept by vm.session.kept.collectAsStateWithLifecycle()
    val message by vm.session.message.collectAsStateWithLifecycle()
    val running = progress?.running == true
    var confirm by rememberSaveable { mutableStateOf(false) }
    ItemToolScreen(
        model = vm,
        tool = PhotoCompressionViewModel.TOOL,
        explainer = stringResource(R.string.re_encode_photos_to_save_space),
        emptyBody = stringResource(R.string.you_don_t_have_any_photos_to_compress),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        actions = {
            SortMenu(sort, PhotoSort.entries, { it.label }, vm::setPhotoSort)
            HistoryButton(onOpenHistory)
        },
        bottomBar = { selected ->
            CompressionBar(selected, progress, onCompress = { confirm = true }, onCancel = vm::stop) {
                QualityMenu(selected, presets, deleteOriginals) { vm.setPreset(selected, it) }
            }
        },
    ) { visible, selected ->
        PhotoResults(
            visible = visible,
            showAll = showAll,
            selection = selection,
            presets = presets,
            measured = measured,
            rows = rows,
            running = running,
            measuring = measuring,
            deleteOriginals = deleteOriginals,
            hasMarks = selected.isNotEmpty(),
            thumbnails = thumbnails,
            onShowAll = vm::setShowAll,
            onDeleteOriginals = vm::setDeleteOriginals,
            onMeasure = { vm.measure(selected) },
            onToggle = vm::toggle,
            onSelectAll = { vm.selectAll(visible) },
            onDeselectAll = { vm.deselectAll(visible) },
            onPreset = vm::setPreset,
        )
        if (confirm && selected.isNotEmpty()) {
            ConfirmDialog(selected.size, deleteOriginals, onConfirm = { confirm = false; vm.compress(selected) }, onDismiss = { confirm = false })
        }
    }
    if (kept.isNotEmpty() && !running) {
        OriginalsKeptDialog(kept.size, vm.session::tryAgain, vm.session::removeCopies, vm.session::keepBoth)
    }
    message?.let { CompressionMessageDialog(it, R.string.there_isn_t_enough_free_space_to_compress_the_selected_photo, vm.session::dismissMessage) }
}

/** Compression History (iOS: the clock button of the three Shrink tools). */
@Composable
internal fun HistoryButton(onOpenHistory: () -> Unit) = IconButton(onClick = onOpenHistory) {
    Icon(painterResource(R.drawable.ic_history), contentDescription = stringResource(R.string.compression_history))
}

@Composable
private fun ConfirmDialog(count: Int, deleteOriginals: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.compress_photos)) },
    text = {
        Text(
            if (deleteOriginals) {
                replaceOriginalsExplainer(stringResource(R.string.a_new_smaller_copy_of_each_photo), stringResource(R.string.the_original_photos))
            } else {
                stringResource(R.string.tidybyte_saves_a_new_smaller_copy_of_each_photo_and_keeps_th)
            },
        )
    },
    confirmButton = { TextButton(onClick = onConfirm) { Text(pluralStringResource(R.plurals.compress_n_photos, count, count)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
)

/** The bar's one preset for every mark: "Quality: Balanced", or "Mixed" when the marks differ. */
@Composable
private fun QualityMenu(selected: List<MediaItem>, presets: PhotoPresets, deleteOriginals: Boolean, onPick: (PhotoPreset) -> Unit) {
    val chosen = selected.map(presets::of).distinct().singleOrNull()
    val label = chosen?.label() ?: stringResource(R.string.mixed)
    val description = stringResource(R.string.quality_for_selected_items)
    PresetMenu(
        stringResource(if (deleteOriginals) R.string.quality_x else R.string.quality_x_keep_originals, label),
        chosen,
        onPick,
        descriptions = true,
        modifier = Modifier.semantics { contentDescription = description },
    )
}

/**
 * [label] opens the presets, then the "Max File Size" choices (iOS preset `Menu`). [current] has the check. Plain
 * text, not a button: a wrapped label at large font stays whole and lines up with the row's text.
 */
@Composable
private fun PresetMenu(
    label: String,
    current: PhotoPreset?,
    onPick: (PhotoPreset) -> Unit,
    descriptions: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable(role = Role.Button) { open = true }
                .heightIn(min = 48.dp)
                .wrapContentHeight(),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun Choice(preset: PhotoPreset) = DropdownMenuItem(
                text = {
                    Column {
                        Text(preset.label())
                        if (descriptions && preset.targetBytes == null) {
                            Text(
                                stringResource(preset.descriptionRes()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                onClick = {
                    open = false
                    onPick(preset)
                },
                trailingIcon = if (preset == current) {
                    { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                } else {
                    null
                },
            )
            PhotoPreset.qualities.forEach { Choice(it) }
            Text(
                stringResource(R.string.max_file_size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
            )
            PhotoPreset.maxSizesMb.forEach { Choice(PhotoPreset.maxSize(it)) }
        }
    }
}

/**
 * The list (iOS `contentView`): the count, Show All, and with marks the Delete Originals switch and Check Result Sizes;
 * then one row per photo. When the 2 MB filter hides every photo: "No Large Photos" with Show All Photos.
 */
@Composable
private fun PhotoResults(
    visible: List<MediaItem>,
    showAll: Boolean,
    selection: Selection,
    presets: PhotoPresets,
    measured: Map<String, Long>,
    rows: Map<String, CompressionRow>,
    running: Boolean,
    measuring: Boolean,
    deleteOriginals: Boolean,
    hasMarks: Boolean,
    thumbnails: ThumbnailLoader,
    onShowAll: (Boolean) -> Unit,
    onDeleteOriginals: (Boolean) -> Unit,
    onMeasure: () -> Unit,
    onToggle: (MediaItem) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onPreset: (MediaItem, PhotoPreset) -> Unit,
) {
    if (visible.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(
                PhotoCompressionViewModel.TOOL.iconRes,
                stringResource(R.string.no_large_photos),
                stringResource(R.string.platform_no_photos_over_n_mb_are_left_to_compress_heic_photos_are_alr, PhotoCompressionPolicy.MIN_MB),
            ) { Button(onClick = { onShowAll(true) }) { Text(stringResource(R.string.show_all_photos)) } }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "header", contentType = "header") {
            Column(Modifier.padding(horizontal = Spacing.lg)) {
                ItemHeader(
                    summary = if (showAll) {
                        pluralStringResource(R.plurals.n_photos, visible.size, visible.size)
                    } else {
                        pluralStringResource(R.plurals.n_photos_over_n_mb_that_can_shrink, visible.size, visible.size, PhotoCompressionPolicy.MIN_MB)
                    },
                    allSelected = visible.all { it.key in selection },
                    onSelectAll = onSelectAll,
                    onDeselectAll = onDeselectAll,
                    inset = false,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { onShowAll(!showAll) }, enabled = !running) {
                        Text(stringResource(if (showAll) R.string.show_large_only else R.string.show_all))
                    }
                    if (hasMarks && !running) {
                        DeleteOriginalsSwitch(deleteOriginals, onDeleteOriginals)
                        TextButton(onClick = onMeasure, enabled = !measuring) {
                            Text(stringResource(if (measuring) R.string.checking_sizes else R.string.check_result_sizes))
                        }
                    }
                }
            }
        }
        items(visible, key = { it.key }, contentType = { "row" }) { item ->
            val preset = presets.of(item)
            PhotoRow(
                item = item,
                preset = preset,
                measured = measured[PhotoCompressionViewModel.sizeKey(item, preset)],
                row = rows[item.key],
                selected = item.key in selection,
                thumbnails = thumbnails,
                onToggle = { onToggle(item) },
                onPreset = { onPreset(item, it) },
            )
        }
    }
}

/** One photo: a tap marks it. The preset menu, the size with its result, and the state under it (iOS `photoRow`). */
@Composable
private fun PhotoRow(
    item: MediaItem,
    preset: PhotoPreset,
    measured: Long?,
    row: CompressionRow?,
    selected: Boolean,
    thumbnails: ThumbnailLoader,
    onToggle: () -> Unit,
    onPreset: (PhotoPreset) -> Unit,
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
            PresetMenu(preset.label(), preset, onPreset)
            if (item.width > 0 && item.height > 0) {
                Text(stringResource(R.string.cleanup_dimensions, item.width, item.height), style = MaterialTheme.typography.bodySmall, color = muted)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown),
                    style = MaterialTheme.typography.titleSmall,
                )
                resultText(item, preset, measured)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            }
            CompressionRowLabel(row, Modifier.padding(top = Spacing.xs))
        }
        Checkbox(checked = selected, onCheckedChange = null)
    }
}

/** The measured size ("→ 1.2 MB", or "Can't fit"), else "Already under limit", else the estimate when it saves. */
@Composable
private fun resultText(item: MediaItem, preset: PhotoPreset, measured: Long?): String? {
    val context = LocalContext.current
    return when {
        measured != null -> if (measured > 0) stringResource(R.string.x_2, Formatters.fileSize(context, measured)) else stringResource(R.string.can_t_fit)
        PhotoCompressionPolicy.alreadyUnder(item, preset) -> stringResource(R.string.already_under_limit)
        item.sizeBytes > 0 && PhotoCompressionPolicy.showsEstimate(item, preset) ->
            stringResource(R.string.est_x, Formatters.fileSize(context, PhotoCompressionPolicy.estimate(item, preset)))
        else -> null
    }
}

private val previewItems = listOf(
    sampleItem(1, 6_400_000, "PXL_20260301.jpg"),
    sampleItem(2, 4_100_000, "PXL_20260214.jpg"),
    sampleItem(3, 2_600_000, "PXL_20260102.jpg"),
    sampleItem(4, 0, "IMG_UNKNOWN.jpg"),
)

@Composable
private fun PreviewScaffold(selected: List<MediaItem>, content: @Composable () -> Unit) = CleanupToolScreen(
    title = stringResource(R.string.photo_compression),
    icon = PhotoCompressionViewModel.TOOL.iconRes,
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
        SortMenu(PhotoSort.RecentlyAdded, PhotoSort.entries, { it.label }, {})
        HistoryButton {}
    },
    bottomBar = {
        CompressionBar(selected, null, {}, {}) { QualityMenu(selected, PhotoPresets(), deleteOriginals = true) {} }
    },
    results = content,
)

@ThemePreviews
@Composable
private fun PhotoCompressionPreview() = TidyTheme {
    val selection = Selection(setOf(previewItems[0].key, previewItems[1].key))
    val presets = PhotoPresets(mapOf(previewItems[1].key to PhotoPreset.maxSize(2.0)))
    PreviewScaffold(previewItems.take(2)) {
        PhotoResults(
            visible = previewItems,
            showAll = true,
            selection = selection,
            presets = presets,
            measured = mapOf(PhotoCompressionViewModel.sizeKey(previewItems[1], presets.of(previewItems[1])) to 1_800_000L),
            rows = mapOf(
                previewItems[0].key to CompressionRow.CopySaved,
                previewItems[2].key to CompressionRow.KeptOriginal(KeepReason.CannotFit),
                previewItems[3].key to CompressionRow.KeptOriginal(KeepReason.SizeUnknown),
            ),
            running = false,
            measuring = false,
            deleteOriginals = true,
            hasMarks = true,
            thumbnails = NoThumbnails,
            onShowAll = {},
            onDeleteOriginals = {},
            onMeasure = {},
            onToggle = {},
            onSelectAll = {},
            onDeselectAll = {},
            onPreset = { _, _ -> },
        )
    }
}

@ThemePreviews
@Composable
private fun PhotoCompressionNoLargePhotosPreview() = TidyTheme {
    PreviewScaffold(emptyList()) {
        PhotoResults(
            emptyList(), false, Selection(), PhotoPresets(), emptyMap(), emptyMap(), running = false, measuring = false,
            deleteOriginals = true, hasMarks = false, thumbnails = NoThumbnails, onShowAll = {}, onDeleteOriginals = {}, onMeasure = {},
            onToggle = {}, onSelectAll = {}, onDeselectAll = {}, onPreset = { _, _ -> },
        )
    }
}
