package com.sakshammittal.tidybyte.core.data.api

import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Kind of a ledger row. Room stores it by name: never rename a constant. A `Restored` row is negative (PRD §4.2). */
enum class CleanupKind {
    Swipe, Duplicates, Similar, Screenshots, TextPhotos, ScreenRecordings, ChatMedia, Blurry, SmartCategories,
    LargeFiles, Bursts, VideoCompression, PhotoCompression, MotionPhotos, Restored;

    /** The tool "Review again" opens; null for `Swipe` and `Restored`. */
    val tool: CleanupTool? get() = CleanupTool.entries.firstOrNull { it.name == name }
}

/**
 * Append-only ledger of confirmed cleanups. Rows are the source of truth; DataStore caches the lifetime totals
 * for the widget. Credit only keys a re-query confirmed (SAFE-07).
 */
interface CleanupLedger {
    /**
     * Records one confirmed result. Pass non-negative amounts, also for [CleanupKind.Restored]: the ledger stores
     * a restore negated, so the totals drop by it.
     */
    suspend fun record(kind: CleanupKind, itemCount: Int, freedBytes: Long, atMs: Long = System.currentTimeMillis())

    /**
     * Records a credited delete batch under [kind] (unknown sizes count as items, add no bytes) and publishes it
     * as [lastDeletion] for the Restore snackbar.
     */
    suspend fun recordDeletion(
        kind: CleanupKind,
        items: Collection<MediaItem>,
        atMs: Long = System.currentTimeMillis(),
        restoreItems: List<MediaItem> = emptyList(),
    )

    /** Includes completed `compression_record` rows. */
    val summary: Flow<LedgerSummary>

    val lastDeletion: StateFlow<DeletionNotice?>

    /** Clears [lastDeletion]; with [notice], only when it is still the current one. */
    fun dismissDeletion(notice: DeletionNotice? = null)
}

/** The last credited delete batch. The snackbar restores only the confirmed trash snapshots (SAFE-20). */
data class DeletionNotice(
    val kind: CleanupKind,
    val items: List<MediaItem>,
    val restoreItems: List<MediaItem> = emptyList(),
) {
    val itemCount: Int get() = items.size
    val knownBytes: Long get() = items.sumOf { maxOf(0L, it.sizeBytes) }
    val unknownSizeCount: Int get() = items.count { it.sizeBytes <= 0 }
}

/** One ledger figure: a cleanup, or a restore with negative amounts. */
data class LedgerEvent(val kind: CleanupKind, val itemCount: Int, val freedBytes: Long, val atMs: Long)

/** Roll-up of the ledger (iOS `CleanupActivitySummary`). Restores are summed in, so every total drops after one. */
data class LedgerSummary(
    val lifetimeFreedBytes: Long = 0,
    val lifetimeItemCount: Int = 0,
    val monthFreedBytes: Long = 0,
    val last30DaysFreedBytes: Long = 0,
    /** Oldest first, exactly [CHART_DAYS] entries, zero-filled. */
    val daily: List<DayTotal> = emptyList(),
    /** Kinds with an event, most bytes first, then by name. */
    val byKind: List<KindTotal> = emptyList(),
    /** Newest first. */
    val recent: List<LedgerEvent> = emptyList(),
) {
    /** One chart day: [epochDay] is a local `LocalDate.toEpochDay()`; restores on that day are summed in. */
    data class DayTotal(val epochDay: Long, val bytes: Long, val itemCount: Int)

    /** The net total of one kind; a `Restored` total is negative. */
    data class KindTotal(val kind: CleanupKind, val itemCount: Int, val bytes: Long)

    companion object {
        const val CHART_DAYS = 30

        fun build(events: List<LedgerEvent>, nowMs: Long, zone: ZoneId): LedgerSummary {
            fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            val today = day(nowMs)
            val firstDay = today.minusDays(CHART_DAYS - 1L)
            val byDay = events.filter { day(it.atMs) in firstDay..today }.groupBy { day(it.atMs) }
            val daily = (0 until CHART_DAYS).map { offset ->
                val date: LocalDate = firstDay.plusDays(offset.toLong())
                val dayEvents = byDay[date].orEmpty()
                DayTotal(date.toEpochDay(), dayEvents.sumOf { it.freedBytes }, dayEvents.sumOf { it.itemCount })
            }
            val byKind = events.groupBy { it.kind }
                .map { (kind, list) -> KindTotal(kind, list.sumOf { it.itemCount }, list.sumOf { it.freedBytes }) }
                .sortedWith(compareByDescending<KindTotal> { it.bytes }.thenBy { it.kind.name })
            return LedgerSummary(
                lifetimeFreedBytes = events.sumOf { it.freedBytes },
                lifetimeItemCount = events.sumOf { it.itemCount },
                monthFreedBytes = events.filter {
                    val d = day(it.atMs)
                    d.year == today.year && d.month == today.month
                }.sumOf { it.freedBytes },
                last30DaysFreedBytes = daily.sumOf { it.bytes },
                daily = daily,
                byKind = byKind,
                recent = events.sortedByDescending { it.atMs },
            )
        }
    }
}
