package com.sakshammittal.tidybyte.feature.activity

import android.content.res.Configuration
import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import com.sakshammittal.tidybyte.core.designsystem.component.DetailPanel
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.LoadingState
import com.sakshammittal.tidybyte.core.designsystem.component.RowDivider
import com.sakshammittal.tidybyte.core.designsystem.component.SectionTitle
import com.sakshammittal.tidybyte.core.designsystem.component.SummaryPanel
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.designsystem.titleRes
import com.sakshammittal.tidybyte.core.platform.Formatters

/** Activity and savings (AND-39). The ViewModel is made here from the ledger the caller passes. */
@Composable
fun ActivityScreen(ledger: CleanupLedger, onBack: () -> Unit) {
    val viewModel = viewModel { ActivityViewModel(ledger) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    ActivityContent(state = state, onBack = onBack)
}

/** The screen without its ViewModel. */
@Composable
fun ActivityContent(state: ActivityState, onBack: () -> Unit) {
    val title = stringResource(R.string.activity_savings)
    val summary = state.summary
    val toolState = when {
        summary == null -> ToolState.Scanning
        summary.lifetimeItemCount <= 0 -> ToolState.Empty
        else -> ToolState.Idle
    }
    ToolScaffold(
        title = title,
        state = toolState,
        onBack = onBack,
        scanning = { LoadingState() },
        idle = { if (summary != null) Body(summary, state.stale) },
        empty = {
            EmptyState(R.drawable.ic_bar_chart, stringResource(R.string.activity_empty), stringResource(R.string.activity_empty_detail), Modifier.fillMaxSize())
        },
    )
}

@Composable
private fun Body(summary: LedgerSummary, stale: Boolean) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 640.dp).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        if (stale) {
            item {
                Text(
                    stringResource(R.string.activity_cached_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item { Hero(summary) }
        item { DailyChart(summary) }
        item { ByKind(summary) }
        item { RecentList(ActivityFigures.recent(summary)) }
    }
}

@Composable
private fun Hero(summary: LedgerSummary) {
    // shortcut: a restore of trash the app never credited debits the ledger below zero, so the figures clamp at
    // zero; debit only credited keys once the ledger can tell them apart (CR on core.data.api)
    val size = Formatters.fileSize(LocalContext.current, summary.lifetimeFreedBytes.coerceAtLeast(0))
    SummaryPanel {
        Text(stringResource(R.string.activity_hero_freed, size), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(
            stringResource(R.string.activity_hero_detail),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // PRD §5, iOS ActivityView: trashed items keep their space until the trash empties.
        if (summary.lifetimeFreedBytes > 0) {
            Text(
                stringResource(R.string.platform_space_comes_back_after_photos_empties_recently_deleted_up_to),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RowDivider(start = 0.dp)
        Text(
            pluralStringResource(R.plurals.activity_items_all_time, summary.lifetimeItemCount, summary.lifetimeItemCount),
            style = MaterialTheme.typography.bodyLarge,
        )
        val activeDays = ActivityFigures.activeDays(summary)
        Text(
            pluralStringResource(R.plurals.activity_active_days, activeDays, activeDays),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            stringResource(R.string.activity_this_month, Formatters.fileSize(LocalContext.current, summary.monthFreedBytes.coerceAtLeast(0))),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

/** The last 30 days, one bar per day from the oldest. Days with no cleanup draw nothing. */
@Composable
private fun DailyChart(summary: LedgerSummary) {
    val bar = MaterialTheme.colorScheme.primary
    val baseline = MaterialTheme.colorScheme.outlineVariant
    val days = summary.daily
    DetailPanel {
        SectionTitle(stringResource(R.string.activity_chart_title))
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val top = 4.dp.toPx()
            val height = size.height - top
            val max = days.maxOfOrNull { it.bytes }?.coerceAtLeast(1L) ?: 1L
            val slot = size.width / maxOf(days.size, 1)
            val barWidth = slot * 0.6f
            days.forEachIndexed { index, day ->
                if (day.bytes <= 0) return@forEachIndexed
                val barHeight = (day.bytes.toFloat() / max) * height
                val column = if (layoutDirection == LayoutDirection.Rtl) days.lastIndex - index else index
                drawRoundRect(
                    bar,
                    cornerRadius = CornerRadius(barWidth / 3),
                    topLeft = Offset(column * slot + (slot - barWidth) / 2, size.height - barHeight),
                    size = Size(barWidth, barHeight),
                )
            }
            drawLine(baseline, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.activity_chart_start),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                stringResource(R.string.activity_chart_today),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ByKind(summary: LedgerSummary) {
    if (summary.byKind.isEmpty()) return
    DetailPanel {
        SectionTitle(stringResource(R.string.activity_by_kind))
        summary.byKind.forEach { total ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(kindLabel(total.kind), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(
                    pluralStringResource(R.plurals.activity_items, total.itemCount, total.itemCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(Spacing.md))
                Text(Formatters.fileSize(LocalContext.current, total.bytes), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun RecentList(events: List<LedgerEvent>) {
    if (events.isEmpty()) return
    val context = LocalContext.current
    DetailPanel {
        SectionTitle(stringResource(R.string.activity_recent))
        events.forEach { event ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(kindLabel(event.kind), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        DateUtils.formatDateTime(context, event.atMs, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(Formatters.fileSize(LocalContext.current, event.freedBytes), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun kindLabel(kind: CleanupKind): String = when (kind) {
    CleanupKind.Swipe -> stringResource(R.string.activity_kind_swipe)
    CleanupKind.Restored -> stringResource(R.string.activity_kind_restored)
    else -> kind.tool?.let { stringResource(it.titleRes) } ?: kind.name
}

/** Light, dark and Arabic (RTL), private to this package. */
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(name = "Arabic", locale = "ar")
private annotation class ActivityPreviews

@ActivityPreviews
@Composable
private fun ActivityPreview() {
    TidyTheme(Appearance.System) {
        ActivityContent(
            state = ActivityState(summary = LedgerSummary.build(emptyList(), 0L, java.time.ZoneOffset.UTC)),
            onBack = {},
        )
    }
}
