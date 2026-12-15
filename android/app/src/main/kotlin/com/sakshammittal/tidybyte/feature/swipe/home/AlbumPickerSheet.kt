package com.sakshammittal.tidybyte.feature.swipe.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.LibraryReadError
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.component.SectionTitle
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.Album
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import kotlinx.coroutines.CancellationException

/** Folders that hold photos now, matched on name or path; a folder only queued moves target has count 0 and is left out. */
internal fun List<Album>.matching(query: String): List<Album> =
    filter { it.count > 0 }
        .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) || it.relativePath.contains(query.trim(), ignoreCase = true) }

/** The searchable folder list for "Specific Album" (iOS `SwipeAlbumPickerSheet.swift`). [onPick] gets a `RELATIVE_PATH`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumPickerSheet(media: MediaRepository, loader: ThumbnailLoader, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var attempt by remember(media) { mutableIntStateOf(0) }
    val loaded by produceState<Result<Pair<List<Album>, Map<String, MediaItem>>>?>(null, media, attempt) {
        value = null
        value = try {
            val albums = media.albums().sortedBy { it.name.lowercase() }
            Result.success(albums to media.items(albums.mapNotNull { it.coverKey }))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        containerColor = panelColor,
    ) {
        Column(Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SectionTitle(stringResource(R.string.select_album))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Spacing.lg),
                placeholder = { Text(stringResource(R.string.search)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                singleLine = true,
            )
            val current = loaded
            when {
                current == null -> Row(
                    Modifier.fillMaxWidth().padding(Spacing.xxl),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text(stringResource(R.string.loading_albums_2), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                current.isFailure -> LibraryReadError(onRetry = { attempt++ })
                else -> {
                    val (albums, covers) = current.getOrThrow()
                    val shown = albums.matching(query)
                    if (shown.isEmpty()) {
                        val body = if (albums.matching("").isEmpty()) R.string.no_albums_with_photos_were_found else R.string.try_a_different_search_term
                        EmptyState(R.drawable.ic_folder, stringResource(R.string.no_albums), stringResource(body), Modifier.fillMaxWidth().padding(vertical = Spacing.xxl))
                    } else {
                        LazyColumn(Modifier.heightIn(max = 560.dp)) {
                            items(shown, key = { it.relativePath }) { album -> AlbumRow(album, covers[album.coverKey], loader) { onPick(album.relativePath) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumRow(album: Album, cover: MediaItem?, loader: ThumbnailLoader, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumb = Modifier.size(56.dp).clip(RoundedCornerShape(Spacing.md))
        if (cover != null) {
            MediaThumbnail(cover, loader, thumb)
        } else {
            Box(thumb, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_folder), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(album.name, style = MaterialTheme.typography.titleMedium)
            Text(
                pluralStringResource(R.plurals.n_items, album.count, album.count),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
