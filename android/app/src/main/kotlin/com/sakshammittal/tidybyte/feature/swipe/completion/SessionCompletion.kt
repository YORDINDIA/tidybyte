package com.sakshammittal.tidybyte.feature.swipe.completion

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.MediaThumbnail
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.feature.swipe.album.folderName
import com.sakshammittal.tidybyte.feature.swipe.session.SessionStats

private const val MAX_THUMBNAILS = 10

/**
 * The end of a session (PRD §2.9, `SessionCompletionView.swift`): the one decision first (the marks), then the moves
 * that wait, the stats and the exits. [marked] is the loaded subset of the [markedCount] marks. [moveFolders] holds the
 * target `RELATIVE_PATH` of each queued move. [busy]: a commit runs, so every button waits.
 */
@Composable
fun SessionCompletion(
    markedCount: Int,
    marked: List<MediaItem>,
    loader: ThumbnailLoader,
    moveFolders: List<String>,
    stats: SessionStats,
    cardsRemain: Boolean,
    busy: Boolean,
    onReview: () -> Unit,
    onDelete: () -> Unit,
    onKeepAll: () -> Unit,
    onResume: () -> Unit,
    onStartAnother: () -> Unit,
    onCleanup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // A real finish: nothing waits and the deck ran out, or a delete landed (`isFinished`).
    val finished = markedCount == 0 && (stats.deleted > 0 || !cardsRemain)
    val title = when {
        markedCount > 0 -> R.string.review_changes
        cardsRemain -> R.string.session_ended
        else -> R.string.session_complete
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val height = maxHeight
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = height)
                .padding(horizontal = Spacing.lg, vertical = Spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xxl, Alignment.CenterVertically),
        ) {
            if (finished) FinishedMark()
            Text(
                stringResource(title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 560.dp),
            )
            if (markedCount > 0) PendingBlock(markedCount, marked, loader, busy, onReview, onDelete, onKeepAll)
            if (moveFolders.isNotEmpty()) MovesBlock(moveFolders)
            StatsCard(markedCount, stats)
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                if (cardsRemain) {
                    FilledTonalButton(onClick = onResume, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Icon(painterResource(R.drawable.ic_undo), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.resume_session))
                    }
                }
                // One filled button per screen: with marks waiting, the pending block's Delete is the primary action.
                if (markedCount > 0) {
                    OutlinedButton(onClick = onStartAnother, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(stringResource(R.string.start_another_session))
                    }
                } else {
                    Button(onClick = onStartAnother, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(stringResource(R.string.start_another_session))
                    }
                }
                TextButton(onClick = onCleanup, enabled = !busy) { Text(stringResource(R.string.go_to_cleanup_tools)) }
                // Only after a credited delete: a share for a session that freed nothing reads as spam.
                if (stats.deleted > 0) {
                    TextButton(onClick = { context.startActivity(shareIntent(context, stats)) }, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_share), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.share_tidybyte))
                    }
                }
            }
        }
    }
}

/** The check of a real finish. It settles from 80 % with a spring; it is visible from the first frame. */
@Composable
private fun FinishedMark() {
    val scale = remember { Animatable(0.8f) }
    LaunchedEffect(Unit) { scale.animateTo(1f, SwipeMotion.completionCheck()) }
    Icon(
        painterResource(R.drawable.ic_check_circle_fill1),
        contentDescription = null,
        tint = LocalTidyColors.current.keepText,
        modifier = Modifier.size(64.dp).graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        },
    )
}

@Composable
private fun PendingBlock(
    count: Int,
    marked: List<MediaItem>,
    loader: ThumbnailLoader,
    busy: Boolean,
    onReview: () -> Unit,
    onDelete: () -> Unit,
    onKeepAll: () -> Unit,
) {
    val context = LocalContext.current
    val tidy = LocalTidyColors.current
    val reviewLabel = stringResource(R.string.review_marked_items)
    Column(
        Modifier.widthIn(max = 560.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Text(
            stringResource(
                R.string.x_marked_for_deletion_x,
                pluralStringResource(R.plurals.n_item, count, count),
                Formatters.fileSize(context, marked.sumOf { it.sizeBytes }),
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (marked.isNotEmpty()) {
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .clickable(enabled = !busy, onClick = onReview)
                    .clearAndSetSemantics {
                        contentDescription = reviewLabel
                        role = Role.Button
                        if (busy) disabled() else onClick { onReview(); true }
                    },
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                marked.take(MAX_THUMBNAILS).forEach { item ->
                    MediaThumbnail(item, loader, Modifier.size(64.dp).clip(MaterialTheme.shapes.small))
                }
            }
            // A link under the strip, not a second button shape beside Delete.
            TextButton(onClick = onReview, enabled = !busy, modifier = Modifier.heightIn(min = 52.dp)) {
                Text(reviewLabel)
            }
        }
        Button(
            onClick = onDelete,
            enabled = !busy && LocalMediaChangesEnabled.current,
            colors = ButtonDefaults.buttonColors(containerColor = tidy.deleteFill, contentColor = tidy.onFill),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(ButtonDefaults.IconSize), color = LocalContentColor.current, strokeWidth = 2.dp)
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            }
            Text(pluralStringResource(R.plurals.delete_n_item, count, count))
        }
        TextButton(onClick = onKeepAll, enabled = !busy) { Text(stringResource(R.string.keep_all_items)) }
        Text(
            stringResource(R.string.platform_deleted_items_go_to_recently_deleted_in_photos_for_30_days),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** The moves that wait for the end of the session (PRD §2.6): they apply after the trash, or on any exit. */
@Composable
private fun MovesBlock(folders: List<String>) {
    val names = folders.map(::folderName).distinct()
    Row(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Icon(
            painterResource(R.drawable.ic_folder),
            contentDescription = null,
            tint = LocalTidyColors.current.actionText,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(pluralStringResource(R.plurals.swipe_n_items_to_move, folders.size, folders.size), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.swipe_moves_into, names.joinToString(", ")),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatsCard(markedCount: Int, stats: SessionStats) {
    val tidy = LocalTidyColors.current
    val context = LocalContext.current
    Surface(
        color = panelColor,
        shape = RoundedCornerShape(Spacing.xl),
        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            if (markedCount > 0) {
                StatRow(R.drawable.ic_delete, tidy.warningText, stringResource(R.string.marked_for_deletion), items(markedCount))
            } else {
                StatRow(R.drawable.ic_delete, tidy.deleteText, stringResource(R.string.deleted), items(stats.deleted))
            }
            StatRow(R.drawable.ic_check, tidy.keepText, stringResource(R.string.kept), items(stats.kept))
            StatRow(R.drawable.ic_folder, tidy.actionText, stringResource(R.string.added_to_albums), items(stats.filed))
            StatRow(R.drawable.ic_fast_forward, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.skipped), items(stats.skipped))
            if (stats.deletedBytes > 0) {
                StatRow(
                    R.drawable.ic_hard_drive,
                    tidy.keepText,
                    stringResource(R.string.platform_moved_to_recently_deleted),
                    Formatters.fileSize(context, stats.deletedBytes),
                )
            }
        }
    }
}

@Composable
private fun items(count: Int) = pluralStringResource(R.plurals.n_item, count, count)

@Composable
private fun StatRow(@DrawableRes icon: Int, tint: Color, label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), contentDescription = null, tint = tint)
        Spacer(Modifier.width(Spacing.md))
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(Spacing.sm))
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The store link for this app. */
internal fun storeLink(context: Context) = "https://play.google.com/store/apps/details?id=${context.packageName}"

/** "I just cleared 3 items (12 MB) with TidyByte, …" as a plain-text share sheet (`AppStoreLinks.shareMessage`). */
internal fun shareIntent(context: Context, stats: SessionStats): Intent {
    val res = context.resources
    val deed = res.getString(
        R.string.i_just_x,
        res.getQuantityString(R.plurals.cleared_n_item_x, stats.deleted, stats.deleted, Formatters.fileSize(context, stats.deletedBytes)),
    )
    val text = res.getString(R.string.x_with_tidybyte_a_private_on_device_photo_cleanup_app_x, deed, storeLink(context))
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    return Intent.createChooser(send, null)
}
