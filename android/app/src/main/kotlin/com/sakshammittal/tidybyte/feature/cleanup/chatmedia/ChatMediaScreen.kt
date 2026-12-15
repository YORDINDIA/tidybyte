package com.sakshammittal.tidybyte.feature.cleanup.chatmedia

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries.chatBucketName
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemGrid
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaFilter
import com.sakshammittal.tidybyte.feature.cleanup.common.NoThumbnails
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.common.sampleItem
import com.sakshammittal.tidybyte.feature.cleanup.common.sizeText
import kotlinx.coroutines.CoroutineScope

/**
 * Chat Media (AND-32). The dependencies come from `AppContainer`; [appScope] runs the deletes. No Review with Swipe:
 * PRD §2.1 has no chat media deck.
 */
@Composable
fun ChatMediaScreen(
    media: MediaRepository,
    deleteFlow: CleanupDeleteFlow,
    thumbnails: ThumbnailLoader,
    preferences: Preferences,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val vm = viewModel { ChatMediaViewModel(createSavedStateHandle(), media, deleteFlow, appScope, preferences) }
    ChatMediaScreen(vm, thumbnails, onBack, partialAccess, onSelectMore)
}

@Composable
internal fun ChatMediaScreen(
    vm: ChatMediaViewModel,
    thumbnails: ThumbnailLoader,
    onBack: () -> Unit,
    partialAccess: Boolean = false,
    onSelectMore: () -> Unit = {},
) {
    val items by vm.items.collectAsStateWithLifecycle()
    val visible by vm.visible.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val draft by vm.albumsDraft.collectAsStateWithLifecycle()
    // No chat media is not the end: the results keep Albums and the filters, as iOS (`MediaCleanerView.swift:83-96`).
    val phase = ToolPhase.of(progress = null, error = error, counted = visible != null, resultCount = items?.size)
        .let { if (it == ToolPhase.Empty) ToolPhase.Results else it }
    ItemToolScreen(
        model = vm,
        tool = ChatMediaViewModel.TOOL,
        explainer = stringResource(R.string.review_media_in_chat_albums),
        emptyBody = stringResource(R.string.choose_albums_or_change_your_filters),
        onBack = onBack,
        partialAccess = partialAccess,
        onSelectMore = onSelectMore,
        phase = phase,
        actions = { _ ->
            SortMenu(filter, MediaFilter.entries, { it.label }, vm::setFilter, title = R.string.filter)
            SortMenu(sort, ItemSort.options(includingVideos = filter != MediaFilter.Photos), { it.label }, vm::setSort)
        },
    ) { rows, _ -> ChatResults(vm, rows, thumbnails) }
    val albumReadFailed by vm.albumReadFailed.collectAsStateWithLifecycle()
    if (albumReadFailed) {
        AlertDialog(
            onDismissRequest = vm::cancelAlbums,
            title = { Text(stringResource(R.string.chat_albums)) },
            text = { Text(stringResource(R.string.something_went_wrong)) },
            confirmButton = { TextButton(onClick = vm::openAlbums) { Text(stringResource(R.string.try_again)) } },
            dismissButton = { TextButton(onClick = vm::cancelAlbums) { Text(stringResource(R.string.cancel)) } },
        )
    } else {
        draft?.let { checked ->
            AlbumsDialog(vm.albums.collectAsStateWithLifecycle().value, checked, vm::toggleAlbum, vm::cancelAlbums, vm::saveAlbums)
        }
    }
}

/** The bucket chips, then the grid under the notice, or No Matching Media with Albums. */
@Composable
private fun ChatResults(vm: ChatMediaViewModel, rows: List<MediaItem>, thumbnails: ThumbnailLoader) {
    val buckets by vm.buckets.collectAsStateWithLifecycle()
    val bucket by vm.bucket.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        if (buckets.isNotEmpty()) BucketChips(buckets, bucket, vm::setBucket)
        if (rows.isEmpty()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                Notice(onAlbums = null)
                Text(stringResource(R.string.no_matching_media), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.choose_albums_or_change_your_filters),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = vm::openAlbums, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.albums)) }
            }
        } else {
            ItemGrid(
                summary = pluralStringResource(R.plurals.n_items_x, rows.size, rows.size, sizeText(rows)),
                items = rows,
                loader = thumbnails,
                selection = selection,
                onToggle = vm::toggle,
                onSelectAll = { vm.selectAll(rows) },
                onDeselectAll = { vm.deselectAll(rows) },
                onDelete = { vm.delete.request(listOf(it)) },
                modifier = Modifier.weight(1f),
                top = { Notice(vm::openAlbums) },
            )
        }
    }
}

/** All albums, then each bucket with files, with counts. The row scrolls sideways. */
@Composable
private fun BucketChips(buckets: List<Pair<String, Int>>, open: String?, onSelect: (String?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        FilterChip(
            selected = open == null,
            onClick = { onSelect(null) },
            label = { Text(stringResource(R.string.x_n, stringResource(R.string.all_albums_2), buckets.sumOf { it.second })) },
        )
        buckets.forEach { (entry, count) ->
            FilterChip(
                selected = entry == open,
                onClick = { onSelect(entry) },
                label = { Text(stringResource(R.string.x_n, chatBucketName(entry), count)) },
            )
        }
    }
}

/** The PRD §3.2 notice: the chat app owns these files. Albums changes the folders; null when the screen has its own. */
@Composable
private fun Notice(onAlbums: (() -> Unit)?) {
    // Albums sits beside the notice, not on a row of its own under it.
    FlowRow(
        Modifier.fillMaxWidth().padding(top = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.cleanup_chat_media_notice),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (onAlbums != null) TextButton(onClick = onAlbums) { Text(stringResource(R.string.albums)) }
    }
}

/** iOS Albums sheet: one row per folder, "Name (count)" over its path, checked when its files are chat media. */
@Composable
private fun AlbumsDialog(albums: List<Album>?, checked: List<String>, onToggle: (String) -> Unit, onCancel: () -> Unit, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.chat_albums)) },
        text = {
            if (albums == null) {
                // A dialog restored after a process death: the folders are still being read.
                CircularProgressIndicator()
            } else if (albums.isEmpty()) {
                Text(stringResource(R.string.no_albums_with_photos_were_found))
            } else {
                LazyColumn {
                    items(albums, key = { it.relativePath }) { album ->
                        val on = album.relativePath in checked
                        Row(
                            Modifier.fillMaxWidth()
                                .toggleable(value = on, role = Role.Checkbox, onValueChange = { onToggle(album.relativePath) })
                                .padding(vertical = Spacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.x_n, album.name, album.count), style = MaterialTheme.typography.titleSmall)
                                Text(album.relativePath, style = MaterialTheme.typography.bodySmall)
                            }
                            Checkbox(checked = on, onCheckedChange = null)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone, enabled = albums != null) { Text(stringResource(R.string.done)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

@ThemePreviews
@Composable
private fun ChatMediaPreview() = TidyTheme {
    val items = (1L..4).map { sampleItem(it, 3_000_000L - it * 400_000, "IMG-20260101-WA000$it.jpg", "image/jpeg") }
    val selection = Selection(setOf(items[0].key))
    CleanupToolScreen(
        title = stringResource(R.string.chat_media),
        icon = R.drawable.ic_forum,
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
    ) {
        Column {
            BucketChips(listOf("WhatsApp Images" to 3, "Telegram Images" to 1), "WhatsApp Images") {}
            ItemGrid(
                pluralStringResource(R.plurals.n_items_x, items.size, items.size, sizeText(items)),
                items, NoThumbnails, selection, {}, {}, {}, {},
                top = { Notice {} },
            )
        }
    }
}

@ThemePreviews
@Composable
private fun AlbumsDialogPreview() = TidyTheme {
    AlbumsDialog(
        listOf(
            Album("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/", "WhatsApp Images", 120, null),
            Album("Pictures/Telegram/", "Telegram", 14, null),
        ),
        listOf("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"),
        {}, {}, {},
    )
}
