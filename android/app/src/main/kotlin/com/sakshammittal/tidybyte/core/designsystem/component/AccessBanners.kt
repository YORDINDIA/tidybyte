package com.sakshammittal.tidybyte.core.designsystem.component

import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import androidx.compose.ui.tooling.preview.Preview
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.LocalTidyColors
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing

/**
 * The partial-access notice (iOS `LimitedLibraryBanner`, PRD §1.4): first on Swipe home and on each tool. [firstTime]
 * shows the longer explanation; after that the short reminder is enough (`hasSeenLimitedLibraryNotice`).
 */
@Composable
fun LimitedAccessBanner(onSelectMore: () -> Unit, modifier: Modifier = Modifier, firstTime: Boolean = false) {
    Banner(R.drawable.ic_photo_library, modifier) {
        Text(
            stringResource(R.string.limited_photo_access),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(
                if (firstTime) {
                    R.string.you_shared_some_photos_with_tidybyte_to_clean_up_your_whole
                } else {
                    R.string.tidybyte_can_only_see_the_photos_you_selected
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Actions { TextButton(onClick = onSelectMore) { Text(stringResource(R.string.add_more_photos)) } }
    }
}

/**
 * The Swipe home "N moves waiting" banner (PRD §2.6). Shows nothing when [queued] and [failed] are 0. "Try Again"
 * puts failed moves back in the queue and applies all of it, so it replaces "Move Now" while a move failed.
 */
@Composable
fun MovesWaitingBanner(
    queued: Int,
    failed: Int,
    onMoveNow: () -> Unit,
    onDiscard: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (queued <= 0 && failed <= 0) return
    Banner(R.drawable.ic_create_new_folder, modifier) {
        if (queued > 0) {
            Text(
                pluralStringResource(R.plurals.access_n_moves_waiting, queued, queued),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.access_moves_waiting_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (failed > 0) {
            Text(
                pluralStringResource(R.plurals.access_couldn_t_move_n_items, failed, failed),
                style = if (queued > 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
                color = LocalTidyColors.current.warningText,
            )
        }
        Actions {
            if (queued > 0) TextButton(onClick = onDiscard) { Text(stringResource(R.string.discard)) }
            if (failed > 0) {
                FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
            } else {
                FilledTonalButton(onClick = onMoveNow) { Text(stringResource(R.string.access_move_now)) }
            }
        }
    }
}

/** A tonal surface with a bare leading glyph: no tile, no border, no shadow. */
@Composable
private fun Banner(@DrawableRes icon: Int, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.padding(start = Spacing.lg, top = Spacing.lg, end = Spacing.lg, bottom = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs), content = content)
        }
    }
}

/** Actions at the end edge; they wrap under each other at large font sizes instead of clipping. */
@Composable
private fun Actions(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End),
        verticalArrangement = Arrangement.Center,
    ) { content() }
}

/** Light, dark and Arabic (RTL). */
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(name = "Arabic", locale = "ar")
private annotation class ThemePreviews

@ThemePreviews
@Composable
private fun AccessBannersPreview() = TidyTheme {
    Surface {
        Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            LimitedAccessBanner(onSelectMore = {}, firstTime = true)
            LimitedAccessBanner(onSelectMore = {})
            MovesWaitingBanner(queued = 3, failed = 0, onMoveNow = {}, onDiscard = {}, onRetry = {})
            MovesWaitingBanner(queued = 2, failed = 1, onMoveNow = {}, onDiscard = {}, onRetry = {})
        }
    }
}
