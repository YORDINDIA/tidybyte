package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing

/** The database guard also checks writes. This flag keeps unavailable actions out of the UI. */
internal val LocalMediaChangesEnabled = staticCompositionLocalOf { true }

/** Panels rise above the canvas in both appearances, including custom wallpaper palettes. */
internal val panelColor: Color
    @Composable get() = with(MaterialTheme.colorScheme) {
        if (surface.luminance() > 0.5f) surfaceContainerLowest else surfaceContainer
    }

internal val canvasColor: Color
    @Composable get() = with(MaterialTheme.colorScheme) {
        if (surface.luminance() > 0.5f) surfaceContainerLow else surface
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryHeader(
    @StringRes title: Int,
    maxWidth: Dp = 640.dp,
    action: @Composable () -> Unit = {},
) {
    Box(
        Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.widthIn(max = maxWidth).fillMaxWidth().heightIn(min = 72.dp)
                .padding(start = Spacing.xl, end = Spacing.lg, top = Spacing.sm, bottom = Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Text(
                stringResource(title),
                Modifier.weight(1f).wrapContentWidth(Alignment.Start).semantics { heading() },
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
            )
            action()
        }
    }
}

@Composable
internal fun SectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(Spacing.xl)).background(panelColor),
        content = content,
    )
}

@Composable
internal fun SummaryPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(Spacing.xxl)).background(
            Brush.linearGradient(
                listOf(accent.copy(alpha = 0.16f).compositeOver(panelColor), accent.copy(alpha = 0.06f).compositeOver(panelColor)),
            ),
        ).padding(Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        content = content,
    )
}

@Composable
internal fun TonalIcon(
    @DrawableRes icon: Int,
    tint: Color = MaterialTheme.colorScheme.primary,
    diameter: Dp = 40.dp,
    description: String? = null,
) {
    Box(
        Modifier.size(diameter).background(tint.copy(alpha = 0.12f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), description, Modifier.size(diameter * 0.56f), tint = tint)
    }
}

@Composable
internal fun Chevron() {
    Icon(
        painterResource(R.drawable.ic_chevron_right),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.outline,
        modifier = Modifier.size(20.dp),
    )
}

@Composable
internal fun RowDivider(start: Dp = Spacing.lg) {
    HorizontalDivider(
        Modifier.padding(start = start, end = Spacing.lg),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )
}

/** The text next to the bar already gives TalkBack the precise position and total. */
@Composable
internal fun ReviewProgress(position: Int, total: Int, modifier: Modifier = Modifier) {
    val progress = if (total > 0) (position.toFloat() / total).coerceIn(0f, 1f) else 0f
    val color = MaterialTheme.colorScheme.primary
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(color.copy(alpha = 0.16f))) {
        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(color, CircleShape))
    }
}

@Composable
internal fun DetailPanel(content: @Composable ColumnScope.() -> Unit) {
    Panel {
        Column(
            Modifier.fillMaxWidth().padding(Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            content = content,
        )
    }
}

@Composable
internal fun NavigationRow(
    @DrawableRes icon: Int,
    title: String,
    onClick: () -> Unit,
    detail: String? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TonalIcon(icon, tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Chevron()
    }
}

@Composable
internal fun LoadingState(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.loading)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = label })
    }
}

@Composable
internal fun LibraryReadError(onRetry: () -> Unit, enabled: Boolean = true) {
    DetailPanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            TonalIcon(R.drawable.ic_warning, tint = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.something_went_wrong), style = MaterialTheme.typography.titleMedium)
        }
        OutlinedButton(onClick = onRetry, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.try_again))
        }
    }
}
