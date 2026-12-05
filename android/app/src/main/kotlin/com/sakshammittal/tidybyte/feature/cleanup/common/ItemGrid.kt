package com.sakshammittal.tidybyte.feature.cleanup.common

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters

private val TileShape = RoundedCornerShape(8.dp)

/** The total size of [items], or "Size unknown" when any size is unknown (SAFE-19). */
@Composable
fun sizeText(items: List<MediaItem>): String =
    if (items.any { it.sizeBytes <= 0 }) {
        stringResource(R.string.size_unknown)
    } else {
        Formatters.fileSize(LocalContext.current, items.sumOf { it.sizeBytes })
    }

/** A list tool's header: [summary] (the count and size, iOS "12 screenshots · 48 MB") and Select All or Deselect All. */
@Composable
fun ItemHeader(
    summary: String,
    allSelected: Boolean,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    modifier: Modifier = Modifier,
    inset: Boolean = true,
) {
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = if (inset) Spacing.lg else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            summary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = if (allSelected) onDeselectAll else onSelectAll) {
            Text(stringResource(if (allSelected) R.string.deselect_all else R.string.select_all))
        }
    }
}

/**
 * The results of a grid tool: [ItemHeader] with [summary], then selectable tiles with each item's size under them
 * (iOS `SelectableMediaGridCell`). A tap marks an item; a long press offers Delete for that item alone, which [onDelete]
 * sends to the confirm dialog. Select All acts on [items], the visible rows. [top] scrolls above the header; [detail]
 * goes under each tile's size.
 */
@Composable
fun ItemGrid(
    summary: String,
    items: List<MediaItem>,
    loader: ThumbnailLoader,
    selection: Selection,
    onToggle: (MediaItem) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onDelete: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    top: (@Composable () -> Unit)? = null,
    detail: (@Composable (MediaItem) -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        modifier = modifier,
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        if (top != null) item(key = "top", span = { GridItemSpan(maxLineSpan) }, contentType = "top") { top() }
        // The header scrolls with the tiles, so large text leaves room for them.
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
            ItemHeader(
                summary,
                allSelected = items.isNotEmpty() && items.all { it.key in selection },
                onSelectAll = onSelectAll,
                onDeselectAll = onDeselectAll,
                inset = false,
            )
        }
        items(items, key = { it.key }, contentType = { "item" }) { item ->
            ItemTile(item, loader, item.key in selection, { onToggle(item) }, { onDelete(item) }, detail)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemTile(
    item: MediaItem,
    loader: ThumbnailLoader,
    selected: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    detail: (@Composable (MediaItem) -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    val deleteLabel = stringResource(R.string.delete_2)
    val name = stringResource(if (item.isVideo) R.string.video else R.string.photo)
    val primary = MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .combinedClickable(
                role = Role.Checkbox,
                onLongClickLabel = deleteLabel,
                onLongClick = { menu = true },
                onClick = onToggle,
            )
            .semantics {
                contentDescription = name
                toggleableState = ToggleableState(selected)
            },
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Box(Modifier.aspectRatio(1f).clip(TileShape)) {
            MediaThumbnail(item, loader, Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.TopEnd).padding(Spacing.xs).size(24.dp), contentAlignment = Alignment.Center) {
                if (selected) {
                    // Fills the check cut out of the symbol.
                    Box(Modifier.size(14.dp).background(MaterialTheme.colorScheme.onPrimary, CircleShape))
                    Icon(painterResource(R.drawable.ic_check_circle_fill1), contentDescription = null, tint = primary)
                } else {
                    Box(Modifier.size(22.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f), CircleShape))
                    Icon(
                        painterResource(R.drawable.ic_radio_button_unchecked),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (selected) Box(Modifier.matchParentSize().border(3.dp, primary, TileShape))
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(deleteLabel) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
                    onClick = {
                        menu = false
                        onDelete()
                    },
                )
            }
        }
        Text(
            if (item.sizeBytes > 0) Formatters.fileSize(LocalContext.current, item.sizeBytes) else stringResource(R.string.size_unknown),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.xs),
        )
        detail?.invoke(item)
    }
}

/** Previews have no thumbnails: each tile shows its empty frame. */
internal object NoThumbnails : ThumbnailLoader {
    override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap? = null
    override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap? = null
    override fun evict(keys: Collection<String>) = Unit
    override fun clear() = Unit
}

/** A preview item: a 1080p image, or a video when [mimeType] says so. */
internal fun sampleItem(id: Long, size: Long, name: String = "IMG_$id.jpg", mimeType: String = "image/jpeg") = MediaItem(
    id = id, volume = "external_primary", displayName = name, relativePath = "DCIM/Camera/", bucketId = 1,
    bucketName = "Camera", mimeType = mimeType, sizeBytes = size, dateTakenMs = 1_700_000_000_000 + id * 86_400_000,
    dateModifiedMs = 1_700_000_000_000, width = 1080, height = 1920, orientation = 0,
    durationMs = if (mimeType.startsWith("video/")) 95_000 else 0, isFavorite = false, generationModified = 1,
)
