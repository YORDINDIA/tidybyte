package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem as Media3MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionBar
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionHistoryButton
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessageDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRow
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionRowLabel
import com.sakshammittal.tidybyte.feature.cleanup.common.DeleteOriginalsSwitch
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepReason
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.replaceOriginalsExplainer
import com.sakshammittal.tidybyte.feature.cleanup.common.KeepScreenOn
import com.sakshammittal.tidybyte.feature.cleanup.common.NoThumbnails
import com.sakshammittal.tidybyte.feature.cleanup.common.OriginalsKeptDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.sampleItem
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
/** Motion Photos (AND-34, iOS `LivePhotosConverterView`): list, Convert, Convert All, one-player preview. */
@Composable
fun MotionPhotoScreen(
    vm: MotionPhotoViewModel,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    onOpenHistory: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
    onReviewInSwipe: suspend (List<String>) -> Boolean = { false },
) {
    val scope = rememberCoroutineScope()
    var openingReview by remember { mutableStateOf(false) }
    var couldNotOpenReview by remember { mutableStateOf(false) }
    val selection by vm.selection.collectAsStateWithLifecycle()
    val infos by vm.infos.collectAsStateWithLifecycle()
    val rows by vm.rows.collectAsStateWithLifecycle()
    val visibleItems by vm.visible.collectAsStateWithLifecycle()
    val deleteOriginals by vm.deleteOriginals.collectAsStateWithLifecycle()
    val progress by vm.session.progress.collectAsStateWithLifecycle()
    val kept by vm.session.kept.collectAsStateWithLifecycle()
    val message by vm.session.message.collectAsStateWithLifecycle()
    val playing by vm.playingFile.collectAsStateWithLifecycle()
    val playError by vm.playError.collectAsStateWithLifecycle()
    val running = progress?.running == true
    if (running) KeepScreenOn()
    // The swipe review takes the photos not converted yet. Nothing is offered while a batch runs.
    val reviewable = visibleItems.orEmpty().filter {
        val row = rows[it.key]
        row != CompressionRow.Completed && row != CompressionRow.KeptOriginal(KeepReason.BothVersions)
    }
    ItemToolScreen(
        model = vm,
        tool = MotionPhotoViewModel.TOOL,
        explainer = if (deleteOriginals) replaceOriginalsExplainer(
            stringResource(R.string.a_new_smaller_copy_of_each_photo),
            stringResource(R.string.the_original_photos),
        ) else stringResource(R.string.cleanup_motion_explainer),
        emptyBody = stringResource(R.string.cleanup_motion_empty),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        onReviewInSwipe = if (running || openingReview || reviewable.isEmpty()) null else ({
            if (!openingReview) {
                openingReview = true
                scope.launch {
                    try {
                        couldNotOpenReview = !onReviewInSwipe(reviewable.map { it.key })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        couldNotOpenReview = true
                    } finally {
                        openingReview = false
                    }
                }
            }
        }),
        alwaysActions = { CompressionHistoryButton(onOpenHistory) },
        phase = ToolPhase.Results.takeIf { running },
        bottomBar = { selected ->
            CompressionBar(selected, progress, onCompress = { vm.convert(selected) }, onCancel = vm::stop, action = R.string.cleanup_motion_convert) {}
        },
    ) { visible, selected ->
        MotionResults(
            visible = visible,
            running = running,
            onConvertAll = vm::convertAll,
            selection = selection,
            infos = infos,
            rows = rows,
            showSwitch = selected.isNotEmpty() && !running,
            deleteOriginals = deleteOriginals,
            thumbnails = thumbnails,
            onDeleteOriginals = vm::setDeleteOriginals,
            onToggle = vm::toggle,
            onConvert = { vm.convert(listOf(it)) },
            onPlay = vm::play,
        )
    }
    // One dialog at a time: the failure summary first, then the kept originals.
    if (kept.isNotEmpty() && !running && message == null) {
        OriginalsKeptDialog(kept.size, vm.session::tryAgain, vm.session::removeCopies, vm.session::keepBoth)
    }
    message?.let { CompressionMessageDialog(it, R.string.there_isn_t_enough_free_space_to_compress_the_selected_photo, vm.session::dismissMessage) }
    playing?.let { MotionPlayerDialog(it, vm::closePlayer) }
    if (couldNotOpenReview) {
        AlertDialog(
            onDismissRequest = { couldNotOpenReview = false },
            text = { Text(stringResource(R.string.something_went_wrong)) },
            confirmButton = {
                TextButton(onClick = { couldNotOpenReview = false }) { Text(stringResource(R.string.cleanup_motion_close)) }
            },
        )
    }
    if (playError) {
        AlertDialog(
            onDismissRequest = vm::dismissPlayError,
            text = { Text(stringResource(R.string.platform_couldn_t_load_the_video_it_may_still_be_in_icloud_please_try)) },
            confirmButton = { TextButton(onClick = vm::dismissPlayError) { Text(stringResource(R.string.cleanup_motion_close)) } },
        )
    }
}

@Composable
private fun MotionResults(
    visible: List<MediaItem>,
    running: Boolean,
    onConvertAll: () -> Unit,
    selection: Selection,
    infos: Map<String, MotionPhotoInfo>,
    rows: Map<String, CompressionRow>,
    showSwitch: Boolean,
    deleteOriginals: Boolean,
    thumbnails: ThumbnailLoader,
    onDeleteOriginals: (Boolean) -> Unit,
    onToggle: (MediaItem) -> Unit,
    onConvert: (MediaItem) -> Unit,
    onPlay: (MediaItem) -> Unit,
) {
    LazyColumn {
        if (showSwitch) {
            item { DeleteOriginalsSwitch(deleteOriginals, onDeleteOriginals, Modifier.padding(horizontal = Spacing.lg)) }
        }
        if (visible.any { rows[it.key] != CompressionRow.Completed }) {
            item {
                TextButton(onClick = onConvertAll, enabled = !running, modifier = Modifier.padding(horizontal = Spacing.sm)) {
                    Text(stringResource(R.string.platform_convert_all_live_photos))
                }
            }
        }
        items(visible, key = { it.key }) { item ->
            MotionRow(
                item = item,
                info = infos[item.key],
                row = rows[item.key],
                running = running,
                selected = item.key in selection.keys,
                thumbnails = thumbnails,
                onToggle = { onToggle(item) },
                onConvert = { onConvert(item) },
                onPlay = { onPlay(item) },
            )
        }
    }
}

@Composable
private fun MotionRow(
    item: MediaItem,
    info: MotionPhotoInfo?,
    row: CompressionRow?,
    running: Boolean,
    selected: Boolean,
    thumbnails: ThumbnailLoader,
    onToggle: () -> Unit,
    onConvert: () -> Unit,
    onPlay: () -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // A converted row stays listed for this session but cannot be selected again.
    val converted = row == CompressionRow.Completed
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (converted) Modifier else Modifier.clickable(role = Role.Checkbox, onClick = onToggle))
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaThumbnail(item, thumbnails, Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f)) {
            Text(Formatters.mediumDate(item.dateMs, locale), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (item.width > 0 && item.height > 0) {
                    Text(stringResource(R.string.cleanup_dimensions, item.width, item.height), style = MaterialTheme.typography.bodySmall, color = muted)
                }
                Text(
                    if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            // The estimate is the exact video length from the metadata, not a guess.
            if (info != null) {
                Text(
                    stringResource(R.string.cleanup_motion_saves_x, Formatters.fileSize(context, info.videoLength)),
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                )
            }
            CompressionRowLabel(row, Modifier.padding(top = Spacing.xs))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                // One batch at a time: no single Convert while one runs.
                if (row == null && !running) {
                    TextButton(onClick = onConvert) { Text(stringResource(R.string.cleanup_motion_convert)) }
                }
                TextButton(onClick = onPlay) { Text(stringResource(R.string.swipe_play_motion)) }
            }
        }
        if (!converted) Checkbox(checked = selected, onCheckedChange = null)
    }
}

/** One player for one video. Released when the dialog leaves the composition. */
@Composable
private fun MotionPlayerDialog(file: File, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val player = remember(file) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(Media3MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { PlayerTexture(player, Modifier.fillMaxWidth().height(360.dp)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cleanup_motion_close)) } },
    )
}

/** The frame, drawn on a TextureView so it clips and moves like the rest of the dialog. */
@Composable
private fun PlayerTexture(player: ExoPlayer, modifier: Modifier) {
    AndroidView(modifier = modifier, factory = { TextureView(it) }, update = { player.setVideoTextureView(it) })
}

private val previewItems = listOf(
    sampleItem(1, 9_400_000, "PXL_20260102_181502123.MP.jpg"),
    sampleItem(2, 6_100_000, "PXL_20251224_093011456.MP.jpg"),
)

@ThemePreviews
@Composable
private fun MotionPhotoPreview() = TidyTheme {
    Column {
        MotionRow(
            item = previewItems[0],
            info = MotionPhotoInfo(videoOffsetFromEnd = 3_200_000, videoLength = 3_200_000, presentationTimestampUs = 0),
            row = null,
            running = false,
            selected = true,
            thumbnails = NoThumbnails,
            onToggle = {},
            onConvert = {},
            onPlay = {},
        )
        MotionRow(
            item = previewItems[1],
            info = MotionPhotoInfo(videoOffsetFromEnd = 2_100_000, videoLength = 2_100_000, presentationTimestampUs = null),
            row = CompressionRow.CopySaved,
            running = false,
            selected = false,
            thumbnails = NoThumbnails,
            onToggle = {},
            onConvert = {},
            onPlay = {},
        )
    }
}
