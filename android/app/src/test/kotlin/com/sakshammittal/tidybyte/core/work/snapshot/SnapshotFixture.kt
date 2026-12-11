package com.sakshammittal.tidybyte.core.work.snapshot

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.mediaItem
import com.sakshammittal.tidybyte.fakes.testPreferences
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel

/**
 * A [SnapshotWriter] on an in-memory database and the fakes, with a clock, a zone and a device size the test sets.
 * Each write sends one [writes] signal from the hook. Robolectric only; call [close] after the test.
 */
class SnapshotFixture(dir: File) {
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    var zone: ZoneId = ZoneOffset.UTC
    var now: LocalDateTime = LocalDateTime.of(2024, 3, 20, 12, 0)
    var device = DeviceStorage(totalBytes = 128_000_000_000, freeBytes = 28_000_000_000)
    /** Set to make the device read fail, like `StorageStatsManager` on an unmounted volume. */
    var deviceError: IOException? = null
    /** One signal per device read, sent before [deviceError] is thrown. */
    val deviceReads = Channel<Unit>(Channel.UNLIMITED)
    val media = FakeMediaRepository(listOf(mediaItem(1, sizeBytes = 20_000_000)))
    val access = FakeAccessRepository()
    val ledger = FakeCleanupLedger()
    val db: TidyDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TidyDatabase::class.java).build()
    val prefs = testPreferences(dir, scope)
    val widget = WidgetSnapshotStore(SavedScanStore(File(dir, "widget")))
    val writes = Channel<Unit>(Channel.UNLIMITED)
    val writer = SnapshotWriter(
        media, access, prefs, db.storage(), ledger, {
            deviceReads.send(Unit)
            deviceError?.let { throw it } ?: device
        }, widget,
        onWidgetSnapshot = { writes.send(Unit) },
        nowMs = { now.atZone(zone).toInstant().toEpochMilli() },
        zone = { zone },
    )

    /** The epoch day the writer files [now] under. */
    val today: Long get() = now.toLocalDate().toEpochDay()

    fun close() {
        db.close()
        scope.cancel()
    }
}
