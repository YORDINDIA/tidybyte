package com.sakshammittal.tidybyte.feature.swipe.album

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.LibraryReadError
import com.sakshammittal.tidybyte.core.designsystem.component.SectionTitle
import com.sakshammittal.tidybyte.core.designsystem.component.TonalIcon
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries

private const val PICTURES = "Pictures/"

/** The `Pictures/<name>/` folders of [paths], by name. Queued-move targets count: a New Album from earlier in the session shows. */
internal fun picturesFolders(paths: List<String>): List<String> =
    paths
        .filter { path -> path.startsWith(PICTURES, ignoreCase = true) && path.length > PICTURES.length && path.dropLast(1).indexOf('/', PICTURES.length) < 0 }
        .distinctBy { it.lowercase() }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, ::folderName))

/** "Pictures/Trips/" -> "Trips". */
internal fun folderName(relativePath: String): String = relativePath.trimEnd('/').substringAfterLast('/')

/** PRD §2.6: a New Album name is not empty, has no `/` and does not start with a period. */
internal fun isValidAlbumName(name: String): Boolean {
    val trimmed = name.trim()
    return trimmed.isNotEmpty() && '/' !in trimmed && !trimmed.startsWith('.')
}

/** The target of a New Album: an existing folder with the same name, else `Pictures/<name>/`. */
internal fun newAlbumPath(name: String, folders: List<String>): String {
    val trimmed = name.trim()
    return folders.firstOrNull { folderName(it).equals(trimmed, ignoreCase = true) } ?: "$PICTURES$trimmed/"
}

// shortcut: the app label of each default bucket; the match is MediaQueries.chatBucket. Move the labels with Chat Media (AND-32).
private val CHAT_APP_LABELS = mapOf(
    "WhatsApp Images" to "WhatsApp", "WhatsApp Video" to "WhatsApp", "WhatsApp Animated Gifs" to "WhatsApp", "WhatsApp" to "WhatsApp",
    "WhatsApp Business Images" to "WhatsApp Business", "WhatsApp Business Video" to "WhatsApp Business",
    "Telegram Images" to "Telegram", "Telegram Video" to "Telegram", "Telegram" to "Telegram",
    "Signal" to "Signal", "Messenger" to "Messenger", "LINE" to "LINE", "WeiXin" to "WeChat", "WeChat" to "WeChat",
    "Viber Images" to "Viber", "Viber Videos" to "Viber",
)

/**
 * The chat app that owns [item], or null (PRD §2.6, §3.2). [chatFolders] is the user's `chatAlbumIDs`; null = the
 * default buckets, matched on the bucket name or the last folder of the path.
 */
internal fun chatApp(item: MediaItem, chatFolders: Set<String>?): String? {
    val known = MediaQueries.chatBucket(item, MediaQueries.DEFAULT_CHAT_BUCKETS)?.let { CHAT_APP_LABELS[it] ?: it }
    if (chatFolders == null) return known
    val chosen = MediaQueries.chatBucket(item, chatFolders) != null
    return if (chosen) known ?: item.bucketName.ifEmpty { folderName(item.relativePath) } else null
}

/**
 * The swipe album picker (PRD §2.6, `AlbumPickerSheet.swift`): recent folders first, then the folders under `Pictures`,
 * search and New Album. A pick only queues a move; nothing is written before the session ends (SAFE-14). [recents] are
 * `RELATIVE_PATH`s, newest first; [folders] is null while the session loads them. Dismiss puts the card back on top;
 * "Keep Without Album" keeps it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionAlbumPicker(
    item: MediaItem,
    folders: List<String>?,
    recents: List<String>,
    chatFolders: Set<String>?,
    partialAccess: Boolean,
    onPick: (String) -> Unit,
    onKeepWithoutAlbum: () -> Unit,
    onDismiss: () -> Unit,
    retryFolders: (() -> Unit)? = null,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        containerColor = panelColor,
    ) {
        AlbumPickerContent(item, folders, recents, chatFolders, partialAccess, onPick, onKeepWithoutAlbum, retryFolders)
    }
}

@Composable
internal fun AlbumPickerContent(
    item: MediaItem,
    folders: List<String>?,
    recents: List<String>,
    chatFolders: Set<String>?,
    partialAccess: Boolean,
    onPick: (String) -> Unit,
    onKeepWithoutAlbum: () -> Unit,
    retryFolders: (() -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val chat = chatApp(item, chatFolders)
    Column(Modifier.padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        SectionTitle(stringResource(R.string.add_to_album))
        if (chat != null) {
            Text(stringResource(R.string.swipe_album_chat_warning, chat), style = MaterialTheme.typography.bodyMedium, color = LocalTidyColors.current.warningText)
        }
        if (partialAccess) {
            Text(stringResource(R.string.swipe_album_partial), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (retryFolders != null) {
            LibraryReadError(onRetry = retryFolders)
            OutlinedButton(onClick = onKeepWithoutAlbum, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.keep_without_album))
            }
            return@Column
        }
        if (naming) {
            NewAlbumField(
                name = name,
                onName = { name = it },
                onCreate = { if (isValidAlbumName(name)) onPick(newAlbumPath(name, folders.orEmpty())) },
                onCancel = {
                    naming = false
                    name = ""
                },
            )
        } else {
            TextButton(onClick = { naming = true }) {
                Icon(painterResource(R.drawable.ic_create_new_folder), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.new_album))
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(Spacing.lg),
            placeholder = { Text(stringResource(R.string.search)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
            singleLine = true,
        )
        when (folders) {
            null -> Row(
                Modifier.fillMaxWidth().padding(Spacing.xxl),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Text(stringResource(R.string.loading_albums_2), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> FolderList(folders, recents, query, onPick, Modifier.weight(1f, fill = false))
        }
        OutlinedButton(onClick = onKeepWithoutAlbum, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.keep_without_album))
        }
    }
}

@Composable
private fun NewAlbumField(name: String, onName: (String) -> Unit, onCreate: () -> Unit, onCancel: () -> Unit) {
    val broken = name.isNotBlank() && !isValidAlbumName(name)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            modifier = Modifier.weight(1f),
            label = { Text(stringResource(R.string.album_name)) },
            isError = broken,
            supportingText = if (broken) ({ Text(stringResource(R.string.swipe_album_name_rule)) }) else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onCreate() }),
        )
        Button(onClick = onCreate, enabled = isValidAlbumName(name)) { Text(stringResource(R.string.create)) }
        IconButton(onClick = onCancel) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.cancel_new_album))
        }
    }
}

@Composable
private fun FolderList(folders: List<String>, recents: List<String>, query: String, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val needle = query.trim()
    val shown = folders.filter { needle.isEmpty() || folderName(it).contains(needle, ignoreCase = true) }
    val recent = if (needle.isEmpty()) recents.take(5) else emptyList()
    if (shown.isEmpty() && recent.isEmpty()) {
        val body = if (folders.isEmpty()) R.string.no_albums_with_photos_were_found else R.string.try_a_different_search_term
        EmptyState(R.drawable.ic_folder, stringResource(R.string.no_albums), stringResource(body), modifier.fillMaxWidth())
        return
    }
    LazyColumn(modifier.heightIn(max = 560.dp)) {
        if (recent.isNotEmpty()) {
            item(key = "recent") { SectionHeader(stringResource(R.string.recent)) }
            items(recent, key = { "recent:$it" }) { path -> FolderRow(path) { onPick(path) } }
        }
        if (shown.isNotEmpty()) {
            item(key = "all") { SectionHeader(stringResource(R.string.all_albums)) }
            items(shown, key = { "all:$it" }) { path -> FolderRow(path) { onPick(path) } }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Spacing.sm, bottom = Spacing.xs).semantics { heading() },
    )
}

@Composable
private fun FolderRow(path: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TonalIcon(R.drawable.ic_folder)
        Column(Modifier.weight(1f)) {
            Text(folderName(path), style = MaterialTheme.typography.titleMedium)
            Text(path.trimEnd('/'), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
