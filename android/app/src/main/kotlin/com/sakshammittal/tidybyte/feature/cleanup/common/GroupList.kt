package com.sakshammittal.tidybyte.feature.cleanup.common

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters

/**
 * The result list of a group tool (iOS duplicate and burst rows): one card per group with its size, [caption], a row of
 * thumbnails that mark and unmark on a tap, Select for the whole group, Compare (the [GroupComparisonPager]) and,
 * when [onDeleteGroup] is set, a delete of every member but the keeper. The keeper shows Best and takes no mark
 * (SAFE-06). [header] items go above the cards.
 */
@Composable
fun GroupList(
    groups: List<MediaGroup>,
    selection: Selection,
    thumbnails: ThumbnailLoader,
    caption: @Composable (MediaGroup) -> String,
    onToggle: (MediaGroup, MediaItem) -> Unit,
    onToggleGroup: (MediaGroup) -> Unit,
    onOpen: (MediaGroup) -> Unit,
    modifier: Modifier = Modifier,
    onDeleteGroup: ((MediaGroup) -> Unit)? = null,
    header: LazyListScope.() -> Unit = {},
) {
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        header()
        items(groups, key = { it.id }, contentType = { "group" }) { group ->
            GroupCard(group, selection, thumbnails, caption(group), onToggle, onToggleGroup, onOpen, onDeleteGroup)
        }
    }
}

@Composable
private fun GroupCard(
    group: MediaGroup,
    selection: Selection,
    thumbnails: ThumbnailLoader,
    caption: String,
    onToggle: (MediaGroup, MediaItem) -> Unit,
    onToggleGroup: (MediaGroup) -> Unit,
    onOpen: (MediaGroup) -> Unit,
    onDeleteGroup: ((MediaGroup) -> Unit)?,
) {
    val context = LocalContext.current
    val count = group.items.size
    // An unknown size (0) makes the total unknown: the card then shows the count only (SAFE-19).
    val size = if (group.items.any { it.sizeBytes <= 0 }) null else Formatters.fileSize(context, group.items.sumOf { it.sizeBytes })
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(vertical = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    val items = pluralStringResource(R.plurals.n_items, count, count)
                    Text(if (size == null) items else "$items · $size", style = MaterialTheme.typography.titleSmall)
                    Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { onToggleGroup(group) }) {
                    Text(stringResource(if (selection.isGroupMarked(group)) R.string.cleanup_deselect else R.string.select))
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                items(group.items, key = { it.key }) { item ->
                    Thumb(item, item.key == group.keeperKey, item.key in selection, thumbnails) { onToggle(group, item) }
                }
            }
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { onOpen(group) }) { Text(stringResource(R.string.compare)) }
                if (onDeleteGroup != null) {
                    val tidy = LocalTidyColors.current
                    // Outlined, not filled: a list of red filled buttons outshouts the bottom Delete bar.
                    OutlinedButton(
                        onClick = { onDeleteGroup(group) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = tidy.deleteText),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(pluralStringResource(R.plurals.delete_n, count - 1, count - 1)) }
                }
            }
        }
    }
}

/** One member: the photo, and its mark at the top end. The keeper is not a toggle. */
@Composable
private fun Thumb(item: MediaItem, isKeeper: Boolean, marked: Boolean, thumbnails: ThumbnailLoader, onToggle: () -> Unit) {
    val tidy = LocalTidyColors.current
    val name = stringResource(if (item.isVideo) R.string.video else R.string.photo)
    val state = stringResource(
        when {
            isKeeper -> R.string.best
            marked -> R.string.delete_2
            else -> R.string.keep_2
        },
    )
    val toggle = if (isKeeper) Modifier else Modifier.toggleable(value = marked, role = Role.Checkbox, onValueChange = { onToggle() })
    Box(
        Modifier
            .size(96.dp)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(toggle)
            .semantics(mergeDescendants = true) {
                contentDescription = name
                stateDescription = state
            },
    ) {
        MediaThumbnail(item, thumbnails, Modifier.fillMaxSize())
        // Keeps the white mark legible on bright photos.
        Box(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent))),
        )
        Box(Modifier.align(Alignment.TopEnd).padding(Spacing.xs).size(24.dp), contentAlignment = Alignment.Center) {
            when {
                isKeeper -> Box(Modifier.size(24.dp).background(tidy.keepFill, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_star_fill1), contentDescription = null, tint = tidy.onFill, modifier = Modifier.size(16.dp))
                }
                marked -> Box(Modifier.size(24.dp).background(tidy.deleteFill, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_delete_fill1), contentDescription = null, tint = tidy.onFill, modifier = Modifier.size(16.dp))
                }
                else -> Icon(painterResource(R.drawable.ic_radio_button_unchecked), contentDescription = null, tint = Color.White)
            }
        }
    }
}

private object PreviewLoader : ThumbnailLoader {
    override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap? = null
    override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap? = null
    override fun evict(keys: Collection<String>) = Unit
    override fun clear() = Unit
}

private fun previewItem(id: Long, favorite: Boolean = false) = MediaItem(
    id = id, volume = "external_primary", displayName = "IMG_$id.jpg", relativePath = "DCIM/Camera/", bucketId = 1,
    bucketName = "Camera", mimeType = "image/jpeg", sizeBytes = 3_000_000, dateTakenMs = 1_700_000_000_000 + id * 1_000,
    dateModifiedMs = 1_700_000_000_000, width = 4000, height = 3000, orientation = 0, durationMs = 0,
    isFavorite = favorite, generationModified = 1,
)

@ThemePreviews
@Composable
private fun GroupListPreview() = TidyTheme {
    val groups = listOf(
        MediaGroup("a", (1L..3).map { previewItem(it) }, "external_primary:3"),
        MediaGroup("b", listOf(previewItem(4), previewItem(5, favorite = true)), "external_primary:5"),
    )
    Surface {
        GroupList(
            groups,
            Selection.suggested(groups.take(1)),
            PreviewLoader,
            caption = { stringResource(R.string.exact) },
            onToggle = { _, _ -> },
            onToggleGroup = {},
            onOpen = {},
            onDeleteGroup = {},
            header = { item { Row(Modifier.padding(vertical = Spacing.sm)) { Text("Header") } } },
        )
    }
}
