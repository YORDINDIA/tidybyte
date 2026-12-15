package com.sakshammittal.tidybyte.feature.swipe.completion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.MediaGrid
import com.sakshammittal.tidybyte.core.designsystem.component.canvasColor
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters

/**
 * The Review Marked Items grid (`BatchDeletionReviewSheet`): every mark starts checked; an unchecked item leaves the
 * marks. Cancel changes nothing. [onApply] and [onDelete] get the unchecked keys; [onDelete] then trashes the rest.
 */
@Composable
fun MarkedItemsReview(
    items: List<MediaItem>,
    loader: ThumbnailLoader,
    busy: Boolean,
    onCancel: () -> Unit,
    onApply: (unchecked: Set<String>) -> Unit,
    onDelete: (unchecked: Set<String>) -> Unit,
) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MarkedItemsReviewContent(items, loader, busy, onCancel, onApply, onDelete)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MarkedItemsReviewContent(
    items: List<MediaItem>,
    loader: ThumbnailLoader,
    busy: Boolean,
    onCancel: () -> Unit,
    onApply: (unchecked: Set<String>) -> Unit,
    onDelete: (unchecked: Set<String>) -> Unit,
) {
    // The unchecked keys, not the checked ones: items that load late start checked, so nothing leaves the marks unseen.
    val keySaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })
    var unchecked by rememberSaveable(stateSaver = keySaver) { mutableStateOf(emptySet()) }
    val all = items.mapTo(HashSet()) { it.key }
    val checked = all - unchecked
    Scaffold(
        containerColor = canvasColor,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = canvasColor),
                title = {
                    Text(
                        stringResource(R.string.review_marked_items),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancel) { Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.cancel)) }
                },
                actions = {
                    val allChecked = items.isNotEmpty() && checked.size == all.size
                    TextButton(onClick = { unchecked = if (allChecked) all else emptySet() }, enabled = !busy && items.isNotEmpty()) {
                        Text(stringResource(if (allChecked) R.string.deselect_all else R.string.select_all))
                    }
                },
            )
        },
        bottomBar = { ReviewBar(items, checked, busy, onKeepAll = { onApply(all) }, onDone = { onApply(unchecked intersect all) }, onDelete = { onDelete(unchecked intersect all) }) },
    ) { padding ->
        MediaGrid(
            items = items,
            loader = loader,
            selectedKeys = checked,
            onToggle = { item -> if (!busy) unchecked = if (item.key in unchecked) unchecked - item.key else unchecked + item.key },
            modifier = Modifier.padding(padding).fillMaxSize(),
        )
    }
}

@Composable
private fun ReviewBar(items: List<MediaItem>, checked: Set<String>, busy: Boolean, onKeepAll: () -> Unit, onDone: () -> Unit, onDelete: () -> Unit) {
    val tidy = LocalTidyColors.current
    val bytes = items.filter { it.key in checked }.sumOf { it.sizeBytes }
    val size = Formatters.fileSize(LocalContext.current, bytes)
    Surface(color = panelColor) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(horizontal = Spacing.lg, vertical = Spacing.md)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            if (checked.isEmpty()) {
                OutlinedButton(onClick = onKeepAll, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.keep_all_items))
                }
            } else {
                val count = checked.size
                Text(
                    if (count == items.size) {
                        pluralStringResource(R.plurals.n_items_x, count, count, size)
                    } else {
                        pluralStringResource(R.plurals.n_selected_x, count, count, size)
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDone, enabled = !busy) { Text(stringResource(R.string.done)) }
                    Button(
                        onClick = onDelete,
                        enabled = !busy && LocalMediaChangesEnabled.current,
                        colors = ButtonDefaults.buttonColors(containerColor = tidy.deleteFill, contentColor = tidy.onFill),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(pluralStringResource(R.plurals.delete_n_item, count, count))
                    }
                }
            }
        }
    }
}
