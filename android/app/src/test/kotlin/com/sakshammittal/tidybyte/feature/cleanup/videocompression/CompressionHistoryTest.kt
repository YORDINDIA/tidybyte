package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import org.junit.Assert.assertEquals
import org.junit.Test

/** The compression history (PRD §3.3): its order and its totals. COMP-01: only `Completed` rows count. */
class CompressionHistoryTest {
    private fun record(id: Long, outcome: CompressionOutcome, original: Long, compressed: Long, at: Long) = CompressionRecord(
        id, "external_primary:$id", null, CompressionMediaType.Video, original, compressed, "720p", outcome, true, true, at,
    )

    private val records = listOf(
        record(1, CompressionOutcome.Completed, 100_000_000, 30_000_000, at = 3_000),
        record(2, CompressionOutcome.Kept, 900_000_000, 10_000_000, at = 5_000),
        record(3, CompressionOutcome.Failed, 50_000_000, 0, at = 1_000),
        record(4, CompressionOutcome.Skipped, 20_000_000, 25_000_000, at = 2_000),
        record(5, CompressionOutcome.Pending, 70_000_000, 5_000_000, at = 6_000),
        record(6, CompressionOutcome.Completed, 8_000_000, 2_000_000, at = 4_000),
    )

    @Test
    fun totalsCountOnlyCompletedRows() {
        assertEquals(CompressionTotals(2, 70_000_000 + 6_000_000), CompressionTotals.of(records))
        assertEquals(CompressionTotals(0, 0), CompressionTotals.of(emptyList()))
        assertEquals("A larger copy saves nothing", 0L, record(7, CompressionOutcome.Completed, 1, 9, 0).savedBytes)
    }

    @Test
    fun everyRowInEachOrder() {
        assertEquals(listOf(ItemSort.Newest, ItemSort.Oldest, ItemSort.Largest), historySorts)
        assertEquals(listOf(5L, 2, 6, 1, 4, 3), historyOrder(records, ItemSort.Newest).map { it.id })
        assertEquals(listOf(3L, 4, 1, 6, 2, 5), historyOrder(records, ItemSort.Oldest).map { it.id })
        assertEquals(listOf(2L, 1, 5, 3, 4, 6), historyOrder(records, ItemSort.Largest).map { it.id })
    }
}
