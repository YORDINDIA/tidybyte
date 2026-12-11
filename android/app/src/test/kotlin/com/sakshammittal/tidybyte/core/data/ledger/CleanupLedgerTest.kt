package com.sakshammittal.tidybyte.core.data.ledger

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import androidx.datastore.preferences.core.Preferences as StorePreferences

@RunWith(AndroidJUnit4::class)
class CleanupLedgerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val nowMs = LocalDate.of(2024, 3, 20).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private lateinit var db: TidyDatabase
    private lateinit var prefs: Preferences
    private lateinit var ledger: RoomCleanupLedger

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java).build()
        prefs = testPreferences(tmp.root, scope)
        ledger = RoomCleanupLedger(db.ledger(), db.compression(), prefs, { nowMs }, { ZoneOffset.UTC })
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    private suspend fun cache() = prefs.get(PrefKeys.lifetimeFreedBytes) to prefs.get(PrefKeys.lifetimeItemCount)

    private fun compression(outcome: CompressionOutcome, type: CompressionMediaType, original: Long, compressed: Long) =
        CompressionRecord(
            originalKey = "external_primary:$original", replacementKey = null, mediaType = type,
            originalSizeBytes = original, compressedSizeBytes = compressed, preset = "1080p", outcome = outcome,
            saveAttempted = true, deletesOriginal = true, compressedAt = nowMs,
        )

    @Test
    fun recordWritesARowAndTheSummary() = runTest {
        ledger.record(CleanupKind.Screenshots, itemCount = 3, freedBytes = 3_000, atMs = nowMs)
        val summary = ledger.summary.first()
        assertEquals(listOf(LedgerEvent(CleanupKind.Screenshots, 3, 3_000, nowMs)), summary.recent)
        assertEquals(3_000L, summary.lifetimeFreedBytes)
        assertEquals(3_000L, summary.daily.last().bytes)
    }

    /** SAFE-07: only the credited items reach the ledger; an unknown size (0) is an item with no bytes. */
    @Test
    fun recordDeletionCountsUnknownSizesAsItems() = runTest {
        val items = listOf(mediaItem(1, sizeBytes = 400), mediaItem(2, sizeBytes = 0), mediaItem(3, sizeBytes = 600))
        ledger.recordDeletion(CleanupKind.LargeFiles, items, atMs = nowMs)

        val notice = ledger.lastDeletion.value!!
        assertEquals(items, notice.items)
        assertEquals(1, notice.unknownSizeCount)
        assertEquals(LedgerEvent(CleanupKind.LargeFiles, 3, 1_000, nowMs), ledger.summary.first().recent.single())
        assertEquals(1_000L to 3, cache())
    }

    @Test
    fun recordDeletionOfNothingWritesNothing() = runTest {
        ledger.recordDeletion(CleanupKind.LargeFiles, emptyList(), atMs = nowMs)
        assertNull(ledger.lastDeletion.value)
        assertEquals(emptyList<LedgerEvent>(), ledger.summary.first().recent)
    }

    /** SAFE-20: a restore writes one row with negative amounts, and the totals and the cache drop by it. */
    @Test
    fun restoreWritesNegativeRow() = runTest {
        ledger.record(CleanupKind.Duplicates, itemCount = 3, freedBytes = 3_000, atMs = nowMs)
        ledger.record(CleanupKind.Restored, itemCount = 1, freedBytes = 1_000, atMs = nowMs)

        assertEquals(listOf(-1_000L), db.ledger().all().first().filter { it.kind == CleanupKind.Restored }.map { it.freedBytes })
        val summary = ledger.summary.first()
        assertEquals(LedgerSummary.KindTotal(CleanupKind.Restored, -1, -1_000), summary.byKind.last())
        assertEquals(2_000L, summary.lifetimeFreedBytes)
        assertEquals(2, summary.lifetimeItemCount)
        assertEquals(2_000L to 2, cache())
    }

    /** A restore of trash this app never credited (another app's) keeps its row but leaves no total below zero. */
    @Test
    fun restoringUncreditedTrashNeverDrivesTotalsBelowZero() = runTest {
        ledger.record(CleanupKind.Restored, itemCount = 2, freedBytes = 1_000, atMs = nowMs)

        val summary = ledger.summary.first()
        assertEquals(LedgerSummary.KindTotal(CleanupKind.Restored, -2, -1_000), summary.byKind.single())
        assertEquals(0L, summary.lifetimeFreedBytes)
        assertEquals(0, summary.lifetimeItemCount)
        assertEquals(0L, summary.monthFreedBytes)
        assertEquals(0L to 0, cache())
    }

    /** COMP-01 and SAFE-10: only a completed compression counts; a skipped (not smaller) or pending row adds nothing. */
    @Test
    fun summaryIncludesCompletedCompressionRowsOnly() = runTest {
        db.compression().insert(compression(CompressionOutcome.Completed, CompressionMediaType.Video, 10_000, 4_000))
        db.compression().insert(compression(CompressionOutcome.Completed, CompressionMediaType.Still, 5_000, 3_000))
        db.compression().insert(compression(CompressionOutcome.Skipped, CompressionMediaType.Photo, 8_000, 9_000))
        db.compression().insert(compression(CompressionOutcome.Pending, CompressionMediaType.Photo, 7_000, 1_000))
        db.compression().insert(compression(CompressionOutcome.Failed, CompressionMediaType.Photo, 6_000, 1_000))
        db.compression().insert(compression(CompressionOutcome.Kept, CompressionMediaType.Photo, 9_000, 1_000))

        val summary = ledger.summary.first()

        assertEquals(8_000L, summary.lifetimeFreedBytes)
        assertEquals(2, summary.lifetimeItemCount)
        assertEquals(
            listOf(
                LedgerSummary.KindTotal(CleanupKind.VideoCompression, 1, 6_000),
                LedgerSummary.KindTotal(CleanupKind.MotionPhotos, 1, 2_000),
            ),
            summary.byKind,
        )
        // iOS refreshCache: the summary re-saves the cache, so the widget sees compression savings too.
        assertEquals(8_000L to 2, cache())
    }

    @Test
    fun totalsCacheUpdatedAfterEachWrite() = runTest {
        assertEquals(null to null, cache())
        ledger.record(CleanupKind.Swipe, itemCount = 2, freedBytes = 500, atMs = nowMs)
        assertEquals(500L to 2, cache())
        ledger.record(CleanupKind.Blurry, itemCount = 1, freedBytes = 250, atMs = nowMs)
        assertEquals(750L to 3, cache())
    }

    @Test
    fun recordsWhileTheSummaryIsCollectedNeverDoubleCount() = runTest {
        val collector = scope.launch { ledger.summary.collect {} }
        repeat(20) { ledger.record(CleanupKind.Swipe, itemCount = 1, freedBytes = 100, atMs = nowMs) }
        ledger.summary.first { it.lifetimeFreedBytes == 2_000L }
        collector.cancel()
        collector.join()
        assertEquals(2_000L to 20, cache())
    }

    @Test
    fun dismissDeletionWithAStaleNoticeIsANoOp() = runTest {
        ledger.recordDeletion(CleanupKind.Screenshots, listOf(mediaItem(1)), atMs = nowMs)
        val first = ledger.lastDeletion.value!!
        ledger.recordDeletion(CleanupKind.Screenshots, listOf(mediaItem(1)), atMs = nowMs)
        val second = ledger.lastDeletion.value!!

        // Equal content, but an older notice: the snackbar of the first batch must not hide the second.
        ledger.dismissDeletion(first)
        assertSame(second, ledger.lastDeletion.value)
        ledger.dismissDeletion(DeletionNotice(CleanupKind.Screenshots, emptyList()))
        assertSame(second, ledger.lastDeletion.value)
        ledger.dismissDeletion(second)
        assertNull(ledger.lastDeletion.value)
        ledger.recordDeletion(CleanupKind.Screenshots, listOf(mediaItem(2)), atMs = nowMs)
        ledger.dismissDeletion()
        assertNull(ledger.lastDeletion.value)
    }

    /** A full disk fails the DataStore write after the row is in: the delete that called record must not crash. */
    @Test
    fun aFailedCacheWriteKeepsTheRowAndDoesNotThrow() = runTest {
        val readOnly = Preferences(
            object : DataStore<StorePreferences> {
                override val data = flowOf(emptyPreferences())
                override suspend fun updateData(transform: suspend (t: StorePreferences) -> StorePreferences) =
                    throw IOException("disk full")
            },
        )
        val ledger = RoomCleanupLedger(db.ledger(), db.compression(), readOnly, { nowMs }, { ZoneOffset.UTC })
        ledger.recordDeletion(CleanupKind.Screenshots, listOf(mediaItem(1, sizeBytes = 400)), atMs = nowMs)
        ledger.record(CleanupKind.Restored, itemCount = 1, freedBytes = 400, atMs = nowMs)
        assertEquals(listOf(1, -1), ledger.summary.first().recent.map { it.itemCount }.sorted().reversed())
    }
}
