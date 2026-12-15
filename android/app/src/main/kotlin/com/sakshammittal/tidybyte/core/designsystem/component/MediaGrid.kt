package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader

private val CellShape = RoundedCornerShape(Spacing.md)

/**
 * Square thumbnails, 110 dp or wider, keyed by asset key. A tap toggles selection: a primary ring and a
 * filled check when selected, an open circle when not. Favorites show a heart. [header] spans the full width above
 * the cells; [caption] goes under each cell.
 */
@Composable
fun MediaGrid(
    items: List<MediaItem>,
    loader: ThumbnailLoader,
    selectedKeys: Set<String>,
    onToggle: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(Spacing.lg),
    header: (@Composable () -> Unit)? = null,
    caption: (@Composable (MediaItem) -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (header != null) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "header") { header() }
        }
        items(items, key = { it.key }, contentType = { "media" }) { item ->
            if (caption == null) {
                MediaGridCell(item, loader, item.key in selectedKeys) { onToggle(item) }
            } else {
                Column {
                    MediaGridCell(item, loader, item.key in selectedKeys) { onToggle(item) }
                    caption(item)
                }
            }
        }
    }
}

@Composable
private fun MediaGridCell(item: MediaItem, loader: ThumbnailLoader, selected: Boolean, onToggle: () -> Unit) {
    val name = stringResource(if (item.isVideo) R.string.video else R.string.photo)
    val primary = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(CellShape)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { contentDescription = name },
    ) {
        MediaThumbnail(item, loader, Modifier.fillMaxSize())
        // Keeps the white marks legible on bright photos.
        Box(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent))),
        )
        if (item.isFavorite) {
            Icon(
                painterResource(R.drawable.ic_favorite_fill1),
                contentDescription = stringResource(R.string.favorite),
                tint = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(Spacing.sm).size(16.dp),
            )
        }
        SelectionMark(selected, Modifier.align(Alignment.TopEnd))
        if (selected) Box(Modifier.matchParentSize().border(3.dp, primary, CellShape))
    }
}


/** A fixed-contrast backing keeps the selection visible on both bright and dark thumbnails. */
@Composable
internal fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.padding(6.dp).size(24.dp)
            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.42f), CircleShape)
            .border(1.5.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                painterResource(R.drawable.ic_check), null,
                modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}
