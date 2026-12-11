package com.sakshammittal.tidybyte.core.data.api

import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupLedgerContractTest {
    private val today = LocalDate.of(2024, 3, 20)
    private val nowMs = today.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val ledger = FakeCleanupLedger { nowMs }

    @Test
    fun aRestoreIsStoredNegativeAndTheTotalsDrop() = runTest {
        ledger.record(CleanupKind.Duplicates, itemCount = 3, freedBytes = 3_000, atMs = nowMs)
        val before = ledger.summary.first()
        ledger.record(CleanupKind.Restored, itemCount = 1, freedBytes = 1_000, atMs = nowMs)
        val after = ledger.summary.first()

        assertEquals(LedgerEvent(CleanupKind.Restored, -1, -1_000, nowMs), ledger.events.value.last())
        assertEquals(3_000L, before.lifetimeFreedBytes)
        assertEquals(2_000L, after.lifetimeFreedBytes)
        assertEquals(2, after.lifetimeItemCount)
        assertEquals(2_000L, after.monthFreedBytes)
        assertEquals(2_000L, after.last30DaysFreedBytes)
        assertEquals(2_000L, after.daily.last().bytes)
        assertEquals(today.toEpochDay(), after.daily.last().epochDay)
        assertEquals(LedgerSummary.KindTotal(CleanupKind.Restored, -1, -1_000), after.byKind.last())
    }

    @Test
    fun negativeAmountsAreRejected() = runTest {
        val error = runCatching { ledger.record(CleanupKind.Restored, itemCount = -1, freedBytes = -1, atMs = nowMs) }
        assertTrue(error.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun summaryKeepsThirtyZeroFilledDaysAndTheCalendarMonth() = runTest {
        val dayMs = 24L * 60 * 60 * 1000
        ledger.record(CleanupKind.Screenshots, 1, 500, atMs = nowMs - 29 * dayMs)
        ledger.record(CleanupKind.Screenshots, 1, 700, atMs = nowMs - 30 * dayMs)
        val summary = ledger.summary.first()
        assertEquals(LedgerSummary.CHART_DAYS, summary.daily.size)
        assertEquals(500L, summary.daily.first().bytes)
        assertEquals(500L, summary.last30DaysFreedBytes)
        // 29 days before 20 March is 20 February: outside this month.
        assertEquals(0L, summary.monthFreedBytes)
        assertEquals(1_200L, summary.lifetimeFreedBytes)
    }

    @Test
    fun recordDeletionPublishesTheBatchAndCountsUnknownSizesAsItems() = runTest {
        val items = listOf(mediaItem(1, sizeBytes = 400), mediaItem(2, sizeBytes = 0))
        ledger.recordDeletion(CleanupKind.LargeFiles, items, atMs = nowMs)
        val notice = ledger.lastDeletion.value!!
        assertEquals(2, notice.itemCount)
        assertEquals(400L, notice.knownBytes)
        assertEquals(1, notice.unknownSizeCount)
        assertEquals(LedgerEvent(CleanupKind.LargeFiles, 2, 400, nowMs), ledger.events.value.single())

        ledger.dismissDeletion(DeletionNotice(CleanupKind.LargeFiles, emptyList()))
        assertEquals(notice, ledger.lastDeletion.value)
        ledger.dismissDeletion(notice)
        assertNull(ledger.lastDeletion.value)
    }
}
