package com.sakshammittal.tidybyte.core.work.snapshot

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.db.StorageSnapshot
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnapshotWriterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val f by lazy { SnapshotFixture(tmp.root) }

    @After
    fun tearDown() = f.close()

    private suspend fun rows(): List<StorageSnapshot> = f.db.storage().since(Long.MIN_VALUE).first()

    @Test
    fun writesTodaysRowAndTheWidgetSnapshot() = runTest {
        f.media.library = listOf(
            mediaItem(1, sizeBytes = 20_000_000),
            mediaItem(2, displayName = "Screenshot_2.png", relativePath = "Pictures/Screenshots/", sizeBytes = 3_000_000),
        )
        f.ledger.record(CleanupKind.Screenshots, 4, 9_000)

        f.writer.write()

        val capturedAt = f.now.toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(
            listOf(StorageSnapshot(f.today, capturedAt, 100_000_000_000, 128_000_000_000, 20_000_000, 0, 3_000_000, 0, 0, 23_000_000)),
            rows(),
        )
        assertEquals(
            WidgetSnapshot(capturedAt, 100_000_000_000, 128_000_000_000, 1, 3_000_000, 1, 20_000_000, 23_000_000, 9_000, 4),
            f.widget.load(),
        )
        assertTrue(f.writer.hasToday())
        assertEquals(capturedAt, f.prefs.get(PrefKeys.lastStorageScanAt))
    }

    /** The hook fires once per write, and a second write the same day replaces the day's row. */
    @Test
    fun oneRowPerDayAndOneHookPerWrite() = runTest {
        f.writer.write()
        f.now = f.now.withHour(18)
        f.media.library = emptyList()
        f.writer.write()

        assertEquals(listOf(0L), rows().map { it.photoBytes })
        assertEquals(f.now.toInstant(ZoneOffset.UTC).toEpochMilli(), rows().single().capturedAt)
        f.writes.receive()
        f.writes.receive()
        assertTrue(f.writes.isEmpty)
    }

    @Test
    fun rowsOlderThanSixtyDaysArePruned() = runTest {
        for (age in listOf(61L, 60L)) f.db.storage().upsert(StorageSnapshot(f.today - age, 0, 0, 0, 0, 0, 0, 0, 0, 0))

        f.writer.write()

        assertEquals(listOf(f.today - 60, f.today), rows().map { it.day })
    }

    /** SAFE-17: the figures of a selection are not the library's, so nothing is written and the hook stays quiet. */
    @Test
    fun partialAccessWritesNothing() = runTest {
        for (state in listOf(MediaAccess.Partial, MediaAccess.None)) {
            f.access.current.value = f.access.current.value.copy(media = state)
            f.writer.write()
        }

        assertEquals(emptyList<StorageSnapshot>(), rows())
        assertNull(f.widget.load())
        assertTrue(f.writes.isEmpty)
        assertFalse(f.writer.hasToday())
        assertNull(f.prefs.get(PrefKeys.lastStorageScanAt))
    }

    /** 21:00 in Los Angeles is already the next day in UTC; the row belongs to the local day. */
    @Test
    fun theDayIsTheDeviceZonesDay() = runTest {
        f.zone = ZoneId.of("America/Los_Angeles")
        f.now = LocalDateTime.of(2024, 1, 1, 21, 0)
        f.writer.write()
        f.now = LocalDateTime.of(2024, 1, 2, 0, 30)
        f.writer.write()

        assertEquals(
            listOf(LocalDateTime.of(2024, 1, 1, 0, 0).toLocalDate().toEpochDay(), f.today),
            rows().map { it.day },
        )
    }
}
