package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.designsystem.component.EmptyState
import com.sakshammittal.tidybyte.core.designsystem.component.LoadingState
import com.sakshammittal.tidybyte.core.designsystem.component.SummaryPanel
import com.sakshammittal.tidybyte.core.designsystem.component.ToolScaffold
import com.sakshammittal.tidybyte.core.designsystem.component.ToolState
import com.sakshammittal.tidybyte.core.designsystem.component.panelColor
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.MotionPhotoEncoder
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.SortMenu
import com.sakshammittal.tidybyte.feature.cleanup.common.ThemePreviews
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoPreset
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.label
import kotlinx.coroutines.flow.Flow

/** The history totals (iOS `CompressionHistoryView`). COMP-01: only `Completed` rows count. */
data class CompressionTotals(val compressions: Int, val savedBytes: Long) {
    companion object {
        fun of(records: List<CompressionRecord>) = CompressionTotals(
            records.count { it.outcome == CompressionOutcome.Completed },
            records.sumOf { it.savedBytes },
        )
    }
}

/** The history orders (iOS: Newest, Oldest, Largest original). [records] come newest first. */
val historySorts = listOf(ItemSort.Newest, ItemSort.Oldest, ItemSort.Largest)

fun historyOrder(records: List<CompressionRecord>, sort: ItemSort): List<CompressionRecord> = when (sort) {
    ItemSort.Oldest -> records.sortedBy { it.compressedAt }
    ItemSort.Largest -> records.sortedByDescending { it.originalSizeBytes }
    else -> records.sortedByDescending { it.compressedAt }
}

/** Compression history (`Route.CompressionHistory`, PRD §3.3): every journal row of both tools. */
@Composable
fun CompressionHistoryScreen(history: Flow<List<CompressionRecord>>, onBack: () -> Unit) {
    val records by history.collectAsStateWithLifecycle(initialValue = null)
    var sort by rememberSaveable { mutableStateOf(ItemSort.Newest) }
    CompressionHistoryScreen(records, sort, { sort = it }, onBack)
}

@Composable
internal fun CompressionHistoryScreen(records: List<CompressionRecord>?, sort: ItemSort, onSort: (ItemSort) -> Unit, onBack: () -> Unit) {
    val state = when {
        records == null -> ToolState.Idle
        records.isEmpty() -> ToolState.Empty
        else -> ToolState.Results
    }
    ToolScaffold(
        title = stringResource(R.string.compression_history),
        state = state,
        onBack = onBack,
        idle = { LoadingState() },
        actions = { if (records.orEmpty().size > 1) SortMenu(sort, historySorts, { it.label }, onSort) },
        empty = {
            EmptyState(
                R.drawable.ic_history,
                stringResource(R.string.no_history),
                stringResource(R.string.compressed_photos_and_videos_will_appear_here),
                Modifier.fillMaxSize(),
            )
        },
        results = { History(records.orEmpty(), sort) },
    )
}

@Composable
private fun History(records: List<CompressionRecord>, sort: ItemSort) {
    val context = LocalContext.current
    val totals = CompressionTotals.of(records)
    LazyColumn(
        Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 680.dp).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        item(key = "totals", contentType = "totals") {
            SummaryPanel(Modifier.semantics(mergeDescendants = true) {}) {
                Text(pluralStringResource(R.plurals.n_compressions, totals.compressions, totals.compressions), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.total_saved_x, Formatters.fileSize(context, totals.savedBytes)),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        items(historyOrder(records, sort), key = { it.id }, contentType = { "row" }) { HistoryRow(it) }
    }
}

/** One journal row: the date, the preset, the sizes and the outcome (iOS history row). */
@Composable
private fun HistoryRow(record: CompressionRecord) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().background(panelColor, RoundedCornerShape(Spacing.lg))
            .padding(Spacing.lg).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(Formatters.dateTime(record.compressedAt, locale), style = MaterialTheme.typography.bodyMedium)
            Text(presetLabel(record), style = MaterialTheme.typography.bodySmall, color = muted)
        }
        Column(horizontalAlignment = Alignment.End) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(Formatters.fileSize(context, record.originalSizeBytes), style = MaterialTheme.typography.bodySmall, color = muted)
                if (record.outcome == CompressionOutcome.Completed || record.replacementKey != null) {
                    Text(stringResource(R.string.x_2, Formatters.fileSize(context, record.compressedSizeBytes)), style = MaterialTheme.typography.bodySmall)
                }
            }
            val (outcome, color) = when (record.outcome) {
                CompressionOutcome.Failed -> stringResource(R.string.failed) to MaterialTheme.colorScheme.error
                CompressionOutcome.Pending -> stringResource(R.string.cleanup_compression_in_progress) to muted
                CompressionOutcome.Kept -> stringResource(R.string.kept) to muted
                CompressionOutcome.Completed, CompressionOutcome.Skipped -> if (record.savedBytes > 0) {
                    stringResource(R.string.saved_x, Formatters.fileSize(context, record.savedBytes)) to MaterialTheme.colorScheme.onSurface
                } else {
                    stringResource(R.string.no_savings) to muted
                }
            }
            Text(outcome, style = MaterialTheme.typography.labelLarge, color = color)
        }
    }
}

/** The journal's preset id as the tools name it; an unknown id as it is (iOS `presetLabel`). */
@Composable
private fun presetLabel(record: CompressionRecord): String = when {
    record.preset == MotionPhotoEncoder.PRESET_STILL -> stringResource(R.string.still_image)
    record.mediaType == CompressionMediaType.Photo -> PhotoPreset.of(record.preset)?.label()
    else -> VideoPreset.entries.firstOrNull { it.id == record.preset }?.let { stringResource(it.label) }
} ?: record.preset

@ThemePreviews
@Composable
private fun CompressionHistoryPreview() = TidyTheme {
    val records = listOf(
        CompressionRecord(1, "v:1", "v:9", CompressionMediaType.Video, 412_000_000, 96_000_000, "720p", CompressionOutcome.Completed, true, true, 1_733_000_000_000),
        CompressionRecord(2, "v:2", "v:8", CompressionMediaType.Photo, 6_400_000, 1_900_000, "balanced", CompressionOutcome.Kept, true, false, 1_732_000_000_000),
        CompressionRecord(3, "v:3", null, CompressionMediaType.Photo, 2_100_000, 0, "max-1000000", CompressionOutcome.Skipped, false, true, 1_731_000_000_000),
        CompressionRecord(4, "v:4", null, CompressionMediaType.Video, 88_000_000, 0, "1080p", CompressionOutcome.Failed, true, true, 1_730_000_000_000),
    )
    CompressionHistoryScreen(records, ItemSort.Newest, {}, {})
}

@ThemePreviews
@Composable
private fun CompressionHistoryEmptyPreview() = TidyTheme { CompressionHistoryScreen(emptyList(), ItemSort.Newest, {}, {}) }
