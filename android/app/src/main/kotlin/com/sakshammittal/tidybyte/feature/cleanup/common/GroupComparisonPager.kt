package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import androidx.compose.ui.graphics.ImageBitmap
import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters
import java.text.NumberFormat
import kotlinx.coroutines.launch

/**
 * Pages through one duplicate, similar or burst group (iOS `GroupComparisonView`, PRD §3.0). Each page shows the item,
 * its status (Best, Delete or Keep), resolution, size and date, and the sharpness and exposure bars when [quality] has
 * them. "Keep as Best" makes the item the keeper and unmarks it (SAFE-06); Delete and Keep mark and unmark it.
 */
@Composable
fun GroupComparisonPager(
    group: MediaGroup,
    selection: Selection,
    onSelectionChange: (Selection) -> Unit,
    onSetKeeper: (MediaItem) -> Unit,
    thumbnails: ThumbnailLoader,
    modifier: Modifier = Modifier,
    quality: (MediaItem) -> ImageQuality? = { null },
) {
    val pager = rememberPagerState { group.items.size }
    val scope = rememberCoroutineScope()
    Column(modifier.fillMaxSize()) {
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { group.items[it].key }) { page ->
            val item = group.items[page]
            Page(item, status(item, group, selection), thumbnails, quality(item))
        }
        val current = group.items.getOrNull(pager.currentPage) ?: return@Column
        val isKeeper = current.key == group.keeperKey
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }, enabled = pager.currentPage > 0) {
                        // Drawn as a mirrored "next"; the drawable is auto-mirrored, so both follow the layout direction.
                        Icon(
                            painterResource(R.drawable.ic_chevron_right),
                            contentDescription = stringResource(R.string.previous),
                            modifier = Modifier.graphicsLayer(scaleX = -1f),
                        )
                    }
                    Column {
                        Text(
                            stringResource(R.string.n_of_n, pager.currentPage + 1, group.items.size),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        if (isKeeper) {
                            Text(
                                stringResource(R.string.best_quality),
                                style = MaterialTheme.typography.bodySmall,
                                color = LocalTidyColors.current.keepText,
                            )
                        }
                    }
                    IconButton(
                        onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                        enabled = pager.currentPage < group.items.lastIndex,
                    ) { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = stringResource(R.string.next)) }
                }
                if (!isKeeper) {
                    val tidy = LocalTidyColors.current
                    val marked = current.key in selection
                    Button(
                        onClick = {
                            onSetKeeper(current)
                            onSelectionChange(selection.keeperChanged(current.key, group.keeperKey))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = tidy.keepFill, contentColor = tidy.onFill),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.keep_as_best)) }
                    Button(
                        onClick = { onSelectionChange(selection.toggle(current.key, group)) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (marked) tidy.neutralFill else tidy.deleteFill,
                            contentColor = tidy.onFill,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(if (marked) R.string.keep_2 else R.string.delete_2)) }
                }
            }
        }
    }
}

private enum class Status(@DrawableRes val icon: Int, val label: Int) {
    Best(R.drawable.ic_star_fill1, R.string.best),
    Delete(R.drawable.ic_delete_fill1, R.string.delete_2),
    Keep(R.drawable.ic_check_circle_fill1, R.string.keep_2),
}

private fun status(item: MediaItem, group: MediaGroup, selection: Selection) = when {
    item.key == group.keeperKey -> Status.Best
    item.key in selection -> Status.Delete
    else -> Status.Keep
}

@Composable
private fun Page(item: MediaItem, status: Status, thumbnails: ThumbnailLoader, quality: ImageQuality?) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Box(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            // Fit, not crop, so portraits and wide shots compare edge to edge.
            MediaThumbnail(item, thumbnails, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            StatusLabel(status, Modifier.align(Alignment.TopEnd).padding(Spacing.sm))
        }
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Detail(stringResource(R.string.resolution), "${item.width} × ${item.height}")
            // An unknown size (0, SAFE-19) shows "Size unknown", not "0 B".
            Detail(stringResource(R.string.file_size), if (item.sizeBytes > 0) Formatters.fileSize(context, item.sizeBytes) else stringResource(R.string.size_unknown))
            Detail(stringResource(R.string.date), Formatters.dateTime(item.dateTakenMs ?: item.dateModifiedMs, locale))
            if (quality != null) {
                // blurScore is 0 = sharp, so the sharpness bar is its complement.
                Meter(stringResource(R.string.sharpness), 1f - quality.blurScore, locale)
                Meter(stringResource(R.string.exposure), quality.exposure.meanLuminance, locale)
            }
        }
    }
}

/** The page's status, on a solid fill so it reads over any photo. */
@Composable
private fun StatusLabel(status: Status, modifier: Modifier) {
    val tidy = LocalTidyColors.current
    val fill: Color = if (status == Status.Delete) tidy.deleteFill else tidy.keepFill
    Surface(modifier, shape = MaterialTheme.shapes.small, color = fill, contentColor = tidy.onFill) {
        Row(
            Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(status.icon), contentDescription = null, modifier = Modifier.size(16.dp))
            Text(stringResource(status.label), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun Detail(label: String, value: String) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Meter(label: String, value: Float, locale: java.util.Locale) {
    val fraction = value.coerceIn(0f, 1f)
    val percent = NumberFormat.getPercentInstance(locale).format(fraction.toDouble())
    Column(Modifier.semantics(mergeDescendants = true) { stateDescription = percent }, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Detail(label, percent)
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
    }
}

/** No thumbnails in a preview: the page shows its empty frame. */
private object PreviewThumbnails : ThumbnailLoader {
    override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap? = null
    override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap? = null
    override fun evict(keys: Collection<String>) = Unit
    override fun clear() = Unit
}

private fun previewItem(id: Long, size: Long) = MediaItem(
    id = id, volume = "external_primary", displayName = "IMG_$id.jpg", relativePath = "DCIM/Camera/", bucketId = 1,
    bucketName = "Camera", mimeType = "image/jpeg", sizeBytes = size, dateTakenMs = 1_700_000_000_000 + id * 1_000,
    dateModifiedMs = 1_700_000_000_000, width = 4000, height = 3000, orientation = 0, durationMs = 0,
    isFavorite = false, generationModified = 1,
)

@ThemePreviews
@Composable
private fun GroupComparisonPagerPreview() = TidyTheme {
    val group = MediaGroup("g", listOf(previewItem(1, 3_400_000), previewItem(2, 3_100_000)), keeperKey = "external_primary:2")
    Surface {
        GroupComparisonPager(
            group,
            Selection.suggested(listOf(group)),
            onSelectionChange = {},
            onSetKeeper = {},
            thumbnails = PreviewThumbnails,
            quality = { ImageQuality(210f, Exposure(0.46f, 0f, 0f), BlurSensitivity.Medium) },
        )
    }
}
