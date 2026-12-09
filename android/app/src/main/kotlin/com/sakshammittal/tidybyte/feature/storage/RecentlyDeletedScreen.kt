package com.sakshammittal.tidybyte.feature.storage

import android.content.res.Configuration
import android.text.format.Formatter
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import kotlinx.coroutines.CoroutineScope

/**
 * Recently deleted (AND-50). The ViewModel is made here; the caller passes its dependencies. The screen has no
 * permanent delete: the only write is Restore of the selection.
 */
@Composable
fun RecentlyDeletedScreen(
    media: MediaRepository,
    flow: CleanupDeleteFlow,
    thumbnails: ThumbnailLoader,
    appScope: CoroutineScope,
    onBack: () -> Unit,
) {
    val viewModel = viewModel { RecentlyDeletedViewModel(createSavedStateHandle(), media, flow, appScope) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    RecentlyDeletedContent(
        state = state,
        thumbnails = thumbnails,
        onToggle = viewModel::toggle,
        onSelectAll = viewModel::selectAll,
        onClearSelection = viewModel::clearSelection,
        onRestore = viewModel::restoreSelected,
        onBack = onBack,
    )
}

/** The screen without its ViewModel. */
@Composable
fun RecentlyDeletedContent(
    state: RecentlyDeletedState,
    thumbnails: ThumbnailLoader,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onRestore: () -> Unit,
    onBack: () -> Unit,
) {
    val title = stringResource(R.string.platform_recently_deleted)
    val toolState = when {
        !state.loaded -> ToolState.Scanning
        state.rows.isEmpty() -> ToolState.Empty
        else -> ToolState.Idle
    }
    ToolScaffold(
        title = title,
        state = toolState,
        onBack = onBack,
        bottomBar = {
            if (state.rows.isNotEmpty()) {
                RestoreBar(state, onSelectAll, onClearSelection, onRestore)
            }
        },
        idle = {
            TrashGrid(state, thumbnails, onToggle)
        },
        empty = {
            EmptyState(R.drawable.ic_delete, title, stringResource(R.string.storage_trash_empty), Modifier.fillMaxSize())
        },
    )
}

@Composable
private fun TrashGrid(state: RecentlyDeletedState, thumbnails: ThumbnailLoader, onToggle: (String) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(112.dp),
        modifier = Modifier.fillMaxSize().testTag(TRASH_GRID_TAG),
        contentPadding = PaddingValues(Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { Header(state) }
        items(state.rows, key = { it.item.key }) { row ->
            TrashCell(row, selected = row.item.key in state.selected, thumbnails = thumbnails, onToggle = onToggle)
        }
    }
}

@Composable
private fun Header(state: RecentlyDeletedState) {
    val count = state.rows.size
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(
            pluralStringResource(R.plurals.storage_trash_detail, count, count, sizeText(state.totalBytes)),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(R.string.storage_recently_deleted_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.restored > 0) {
            Text(
                pluralStringResource(R.plurals.storage_trash_restored, state.restored, state.restored),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun TrashCell(row: TrashRow, selected: Boolean, thumbnails: ThumbnailLoader, onToggle: (String) -> Unit) {
    val key = row.item.key
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle(key) }),
        ) {
            MediaThumbnail(row.item, thumbnails, Modifier.fillMaxSize())
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                modifier = Modifier.align(Alignment.TopStart).padding(Spacing.xs),
            )
        }
        Text(sizeText(row.item.sizeBytes), style = MaterialTheme.typography.labelLarge)
        Text(
            expiryText(row),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun expiryText(row: TrashRow): String {
    val days = row.daysLeft ?: return stringResource(R.string.storage_trash_expiry_unknown)
    return if (days == 0) {
        stringResource(R.string.storage_trash_expires_today)
    } else {
        pluralStringResource(R.plurals.storage_trash_expires_in, days, days)
    }
}

@Composable
private fun RestoreBar(
    state: RecentlyDeletedState,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onRestore: () -> Unit,
) {
    val allSelected = state.selected.size == state.rows.size
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (allSelected) {
            TextButton(onClick = onClearSelection) { Text(stringResource(R.string.cleanup_deselect)) }
        } else {
            TextButton(onClick = onSelectAll) { Text(stringResource(R.string.storage_trash_select_all)) }
        }
        Spacer(Modifier.weight(1f))
        Text(
            pluralStringResource(R.plurals.storage_trash_selected, state.selected.size, state.selected.size),
            style = MaterialTheme.typography.labelLarge,
        )
        Spacer(Modifier.width(Spacing.md))
        Button(onClick = onRestore, enabled = state.selected.isNotEmpty() && !state.restoring) {
            Text(stringResource(R.string.cleanup_restore))
        }
    }
}

@Composable
private fun sizeText(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

/** Light, dark and Arabic (RTL). Private to this package, like the Storage previews. */
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(name = "Arabic", locale = "ar")
private annotation class RecentlyDeletedPreviews

@RecentlyDeletedPreviews
@Composable
private fun RecentlyDeletedPreview() {
    val rows = listOf(
        TrashRow(previewItem(1, "IMG_1.jpg", 4_000_000), 1_900_000_000L, 20),
        TrashRow(previewItem(2, "VID_2.mp4", 80_000_000), null, null),
    )
    TidyTheme(Appearance.System) {
        RecentlyDeletedContent(
            state = RecentlyDeletedState(rows = rows, selected = setOf(rows[0].item.key), loaded = true),
            thumbnails = object : ThumbnailLoader {
                override suspend fun load(item: MediaItem, sizePx: Int) = null
                override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int) = null
                override fun evict(keys: Collection<String>) {}
                override fun clear() {}
            },
            onToggle = {},
            onSelectAll = {},
            onClearSelection = {},
            onRestore = {},
            onBack = {},
        )
    }
}

private fun previewItem(id: Long, name: String, size: Long) = MediaItem(
    id = id,
    volume = "external_primary",
    displayName = name,
    relativePath = "DCIM/Camera/",
    bucketId = 1,
    bucketName = "Camera",
    mimeType = "image/jpeg",
    sizeBytes = size,
    dateTakenMs = null,
    dateModifiedMs = 1,
    width = 1,
    height = 1,
    orientation = 0,
    durationMs = 0,
    isFavorite = false,
    generationModified = 1,
)

private const val TRASH_GRID_TAG = "storage.trash.grid"
