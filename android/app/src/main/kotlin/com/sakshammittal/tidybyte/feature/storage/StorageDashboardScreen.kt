package com.sakshammittal.tidybyte.feature.storage

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.db.StorageDao
import com.sakshammittal.tidybyte.core.data.db.StorageSnapshot
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.designsystem.component.LimitedAccessBanner
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorage
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorageSource
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryKind
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimBucket
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind
import kotlinx.coroutines.CoroutineScope

/**
 * The Storage tab (AND-37). The ViewModel is made here, so the caller passes its dependencies. [writeSnapshot] is
 * `SnapshotWriter::write` of the app container; it runs in [appScope].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageDashboard(
    media: MediaRepository,
    access: AccessRepository,
    preferences: Preferences,
    storage: StorageDao,
    device: DeviceStorageSource,
    ledger: CleanupLedger,
    writeSnapshot: suspend () -> Unit,
    appScope: CoroutineScope,
    onOpenTool: (CleanupTool) -> Unit,
    onOpenActivity: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenSwipe: (List<String>) -> Unit,
    onSelectMore: () -> Unit,
) {
    val viewModel = viewModel {
        StorageDashboardViewModel(createSavedStateHandle(), media, access, preferences, storage, device, ledger, writeSnapshot, appScope)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.storage)) }) }) { padding ->
        StorageDashboardContent(
            state = state,
            onRefresh = viewModel::refresh,
            onSetMode = viewModel::setMode,
            onOpenTool = onOpenTool,
            onOpenActivity = onOpenActivity,
            onOpenRecentlyDeleted = onOpenRecentlyDeleted,
            onOpenSwipe = onOpenSwipe,
            onOpenStorageSettings = { openStorageSettings(context) },
            onSelectMore = onSelectMore,
            modifier = Modifier.padding(padding),
        )
    }
}

/** The test tag of the dashboard list: tests scroll it to a section by index. */
internal const val DASHBOARD_LIST_TAG = "storage.dashboard.list"

/** The dashboard without its ViewModel: the sections, drawn from [state]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageDashboardContent(
    state: StorageDashboardState,
    onRefresh: () -> Unit,
    onSetMode: (BreakdownMode) -> Unit,
    onOpenTool: (CleanupTool) -> Unit,
    onOpenActivity: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenSwipe: (List<String>) -> Unit,
    onOpenStorageSettings: () -> Unit,
    onSelectMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.testTag(DASHBOARD_LIST_TAG),
            contentPadding = PaddingValues(vertical = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.xxl),
        ) {
            if (state.partial) {
                item { LimitedAccessBanner(onSelectMore, Modifier.padding(horizontal = Spacing.lg)) }
            }
            item { DeviceSection(state, onOpenStorageSettings) }
            state.figures?.let { figures ->
                item { LibrarySection(figures, onOpenTool) }
                item { WinsSection(figures.stats.buckets, figures.unknownWins, onOpenTool, onOpenSwipe) }
            }
            item { SavingsRow(state, onOpenActivity) }
            item { TrashRow(state, onOpenRecentlyDeleted) }
            state.figures?.let { figures ->
                item { WhereSection(figures, state.mode, onSetMode, onOpenSwipe) }
            }
            item { TrendSection(state.history) }
            item {
                Text(
                    stringResource(R.string.storage_library_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.lg),
                )
            }
        }
    }
}

@Composable
private fun DeviceSection(state: StorageDashboardState, onOpenStorageSettings: () -> Unit) {
    val device = state.device ?: return
    // The device figures cover the primary volume only. Under partial access the library is only the selected items,
    // so "Apps and other" would take in the rest: show used and free only.
    val split = state.figures?.takeIf { !state.partial }
    val media = split?.primaryMediaBytes ?: 0L
    val other = (device.usedBytes - media).coerceAtLeast(0L)
    Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.storage_used, Formatters.fileSize(LocalContext.current, device.usedBytes)), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.storage_available, Formatters.fileSize(LocalContext.current, device.freeBytes)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (device.totalBytes > 0 && device.usedBytes > device.totalBytes * 0.9) {
            Text(
                stringResource(R.string.storage_almost_full),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.error,
            )
        }
        val mediaColor = MaterialTheme.colorScheme.primary
        val otherColor = MaterialTheme.colorScheme.tertiary
        val trackColor = MaterialTheme.colorScheme.surfaceVariant
        StorageBar(
            segments = if (split != null) {
                listOf(media to mediaColor, other to otherColor, device.freeBytes to trackColor)
            } else {
                listOf(device.usedBytes to mediaColor, device.freeBytes to trackColor)
            },
            modifier = Modifier.fillMaxWidth().height(12.dp),
        )
        if (split != null) {
            // "Apps and other" is used minus media, so an unknown media size makes it unknown too (SAFE-19).
            val unknown = split.primaryMediaUnknown
            LegendLine(stringResource(R.string.storage_legend_photos_and_videos), sizeText(media, unknown), mediaColor)
            LegendLine(stringResource(R.string.storage_apps_and_other), sizeText(other, unknown), otherColor)
        }
        TextButton(onClick = onOpenStorageSettings) { Text(stringResource(R.string.storage_what_else)) }
    }
}

/** Segments from the start edge, in a rounded track. Flat ends. RTL fills from the right. */
@Composable
private fun StorageBar(segments: List<Pair<Long, Color>>, modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(6.dp))) {
        val total = segments.sumOf { it.first }.toFloat()
        if (total <= 0f) return@Canvas
        val mirrored = layoutDirection == LayoutDirection.Rtl
        var x = 0f
        segments.filter { it.first > 0 }.forEach { (value, color) ->
            val width = size.width * value / total
            val left = if (mirrored) size.width - x - width else x
            drawRect(color, topLeft = Offset(left, 0f), size = Size(width, size.height))
            x += width
        }
    }
}

@Composable
private fun LegendLine(label: String, value: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Spacer(Modifier.width(Spacing.sm))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A donut of the library by kind. Each legend row opens its tool; Other has none. */
@Composable
private fun LibrarySection(figures: LibraryFigures, onOpenTool: (CleanupTool) -> Unit) {
    val stats = figures.stats
    val scheme = MaterialTheme.colorScheme
    val unknown = figures.unknownKinds
    val parts = listOf(
        LibraryPart(R.string.storage_legend_photos, stats.photoBytes, LibraryKind.Photo in unknown, scheme.primary, CleanupTool.PhotoCompression),
        LibraryPart(R.string.storage_legend_videos, stats.videoBytes, LibraryKind.Video in unknown, scheme.tertiary, CleanupTool.VideoCompression),
        LibraryPart(R.string.storage_legend_screenshots, stats.screenshotBytes, LibraryKind.Screenshot in unknown, scheme.secondary, CleanupTool.Screenshots),
        LibraryPart(R.string.storage_legend_motion, stats.motionPhotoBytes, LibraryKind.MotionPhoto in unknown, scheme.primaryContainer, CleanupTool.MotionPhotos),
        LibraryPart(R.string.storage_legend_other, stats.otherBytes, LibraryKind.Other in unknown, scheme.outline, null),
    )
    Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Text(stringResource(R.string.storage_library_breakdown), style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            DonutChart(
                segments = parts.map { it.bytes to it.color },
                modifier = Modifier.size(144.dp),
            ) {
                Text(
                    sizeText(stats.mediaBytes, figures.sizeUnknown),
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier.padding(Spacing.md),
                )
            }
            Spacer(Modifier.width(Spacing.lg))
            Column(Modifier.weight(1f)) {
                parts.forEach { part -> LibraryLegendRow(part, onOpenTool) }
            }
        }
    }
}

private class LibraryPart(val label: Int, val bytes: Long, val sizeUnknown: Boolean, val color: Color, val tool: CleanupTool?)

@Composable
private fun LibraryLegendRow(part: LibraryPart, onOpenTool: (CleanupTool) -> Unit) {
    val tool = part.tool
    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .let { if (tool != null) it.clickable { onOpenTool(tool) } else it }
    Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(part.color))
        Spacer(Modifier.width(Spacing.sm))
        Text(stringResource(part.label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(sizeText(part.bytes, part.sizeUnknown), style = MaterialTheme.typography.bodyMedium)
        if (tool != null) {
            Spacer(Modifier.width(Spacing.xs))
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null)
        }
    }
}

/**
 * The "You Could Free" wins, largest first (iOS `makeWins`). Saved from Apps opens its items as a Swipe deck; the other
 * wins open their tool.
 */
@Composable
private fun WinsSection(
    buckets: List<ReclaimBucket>,
    unknownWins: Set<ReclaimKind>,
    onOpenTool: (CleanupTool) -> Unit,
    onOpenSwipe: (List<String>) -> Unit,
) {
    if (buckets.isEmpty()) return
    Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.storage_you_could_free), style = MaterialTheme.typography.titleMedium)
        Text(
            if (buckets.any { it.kind in unknownWins }) {
                stringResource(R.string.storage_size_unknown)
            } else {
                stringResource(R.string.storage_up_to, Formatters.fileSize(LocalContext.current, buckets.sumOf { it.bytes }))
            },
            style = MaterialTheme.typography.headlineSmall,
        )
        buckets.sortedByDescending { it.bytes }.forEach { bucket ->
            val win = winCopy(bucket, bucket.kind in unknownWins)
            ListItem(
                headlineContent = { Text(win.title) },
                supportingContent = { Text(win.detail) },
                trailingContent = {
                    if (bucket.kind == ReclaimKind.SavedFromApps) {
                        TextButton(onClick = { onOpenSwipe(bucket.keys) }) { Text(stringResource(R.string.storage_review_now)) }
                    } else {
                        win.tool?.let { tool ->
                            TextButton(onClick = { onOpenTool(tool) }) { Text(stringResource(R.string.storage_review_now)) }
                        }
                    }
                },
            )
        }
    }
}

private class WinCopy(val title: String, val detail: String, val tool: CleanupTool?)

@Composable
private fun winCopy(bucket: ReclaimBucket, sizeUnknown: Boolean): WinCopy {
    val count = bucket.count
    val size = sizeText(bucket.bytes, sizeUnknown)
    return when (bucket.kind) {
        ReclaimKind.Screenshots -> WinCopy(
            pluralStringResource(R.plurals.storage_win_screenshots, count, count),
            stringResource(R.string.storage_win_free_up, size),
            CleanupTool.Screenshots,
        )
        ReclaimKind.MotionPhotos -> WinCopy(
            pluralStringResource(R.plurals.storage_win_motion_photos, count, count),
            stringResource(R.string.storage_win_compress, size),
            CleanupTool.MotionPhotos,
        )
        ReclaimKind.LargeVideos -> WinCopy(
            pluralStringResource(R.plurals.storage_win_large_videos, count, count),
            stringResource(R.string.storage_win_compress, size),
            CleanupTool.VideoCompression,
        )
        ReclaimKind.SavedFromApps -> WinCopy(
            pluralStringResource(R.plurals.storage_win_saved_from_apps, count, count),
            stringResource(R.string.storage_win_total, size),
            null,
        )
        ReclaimKind.LargeFiles -> WinCopy(
            pluralStringResource(R.plurals.storage_win_large_files, count, count),
            stringResource(R.string.storage_win_total, size),
            CleanupTool.LargeFiles,
        )
    }
}

@Composable
private fun SavingsRow(state: StorageDashboardState, onOpenActivity: () -> Unit) {
    val supporting = if (state.lifetimeItemCount > 0) {
        pluralStringResource(
            R.plurals.storage_savings_detail,
            state.lifetimeItemCount,
            // A restore of trash the app never credited can debit the ledger below zero.
            Formatters.fileSize(LocalContext.current, state.lifetimeFreedBytes.coerceAtLeast(0)),
            state.lifetimeItemCount,
        )
    } else {
        stringResource(R.string.storage_savings_empty)
    }
    ListItem(
        modifier = Modifier.clickable(onClick = onOpenActivity),
        headlineContent = { Text(stringResource(R.string.storage_your_savings)) },
        supportingContent = { Text(supporting) },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
    )
}

@Composable
private fun TrashRow(state: StorageDashboardState, onOpenRecentlyDeleted: () -> Unit) {
    val count = state.trashed.size
    val supporting = if (count > 0) {
        pluralStringResource(R.plurals.storage_trash_detail, count, count, totalText(knownTotal(state.trashed.map { it.item })))
    } else {
        stringResource(R.string.storage_trash_empty)
    }
    ListItem(
        modifier = Modifier.clickable(onClick = onOpenRecentlyDeleted),
        headlineContent = { Text(stringResource(R.string.platform_recently_deleted)) },
        supportingContent = { Text(supporting) },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
    )
}

/** Where your storage goes, by year or by source. Each row opens its items as a Swipe deck. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhereSection(
    figures: LibraryFigures,
    mode: BreakdownMode,
    onSetMode: (BreakdownMode) -> Unit,
    onOpenSwipe: (List<String>) -> Unit,
) {
    val groups = if (mode == BreakdownMode.Year) figures.byYear else figures.bySource
    Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.storage_where_goes), style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            BreakdownMode.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = mode == option,
                    onClick = { onSetMode(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, BreakdownMode.entries.size),
                ) {
                    Text(stringResource(if (option == BreakdownMode.Year) R.string.storage_by_year else R.string.storage_by_source))
                }
            }
        }
        groups.forEach { group ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onOpenSwipe(group.keys) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(groupLabel(group.key), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(
                    pluralStringResource(R.plurals.storage_items, group.count, group.count),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(Spacing.md))
                Text(sizeText(group.bytes, group.sizeUnknown), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun groupLabel(key: String): String = when (key) {
    StorageBucketer.UNKNOWN -> stringResource(R.string.storage_unknown)
    StorageBucketer.CAMERA -> stringResource(R.string.storage_source_camera)
    StorageBucketer.SAVED_FROM_APPS -> stringResource(R.string.storage_source_saved_from_apps)
    StorageBucketer.SCREENSHOTS -> stringResource(R.string.storage_legend_screenshots)
    else -> key
}

/** The 30-day library size. Under two snapshots the chart is not drawn; the text says why. */
@Composable
private fun TrendSection(history: List<StorageSnapshot>) {
    Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.storage_trend), style = MaterialTheme.typography.titleMedium)
        if (history.size < 2) {
            Text(
                stringResource(R.string.storage_trend_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            TrendChart(
                values = history.map { it.photoBytes + it.videoBytes + it.screenshotBytes + it.motionPhotoBytes + it.otherBytes },
                modifier = Modifier.fillMaxWidth().height(120.dp),
            )
            Row(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.storage_trend_start),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.storage_trend_today),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** [bytes] as a file size, or "Size unknown" when a size in the total is unknown (SAFE-19). */
@Composable
private fun sizeText(bytes: Long, sizeUnknown: Boolean): String =
    if (sizeUnknown) stringResource(R.string.storage_size_unknown) else Formatters.fileSize(LocalContext.current, bytes)

/** A [knownTotal] as text: null is "Size unknown" (SAFE-19). */
@Composable
internal fun totalText(bytes: Long?): String = sizeText(bytes ?: 0L, bytes == null)

private fun openStorageSettings(context: android.content.Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
    } catch (e: ActivityNotFoundException) {
        Log.w("StorageDashboard", "No storage settings screen", e)
    }
}

/** Light, dark and Arabic (RTL). Private to this package: the cleanup previews are not importable here. */
@Preview(name = "Light")
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(name = "Arabic", locale = "ar")
private annotation class ThemePreviews

@ThemePreviews
@Composable
private fun StorageDashboardPreview() {
    val device = DeviceStorage(totalBytes = 128_000_000_000, freeBytes = 9_000_000_000)
    val stats = LibraryStats.build(emptyList(), 100_000_000, device)
    StorageDashboardContent(
        state = StorageDashboardState(
            figures = LibraryFigures(stats, emptyList(), emptyList()),
            device = device,
        ),
        onRefresh = {},
        onSetMode = {},
        onOpenTool = {},
        onOpenActivity = {},
        onOpenRecentlyDeleted = {},
        onOpenSwipe = {},
        onOpenStorageSettings = {},
        onSelectMore = {},
    )
}
