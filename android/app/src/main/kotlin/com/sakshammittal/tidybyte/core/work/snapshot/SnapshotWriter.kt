package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.db.StorageDao
import com.sakshammittal.tidybyte.core.data.db.StorageSnapshot
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Writes the daily `storage_snapshot` row and the widget snapshot from one library query (iOS
 * `WidgetSnapshotCoordinator`). Writes run one at a time.
 */
class SnapshotWriter(
    private val media: MediaRepository,
    private val access: AccessRepository,
    private val preferences: Preferences,
    private val storage: StorageDao,
    private val ledger: CleanupLedger,
    private val device: DeviceStorageSource,
    private val widget: WidgetSnapshotStore,
    /** The Glance `updateAll`. Called once after each write. */
    private val onWidgetSnapshot: suspend () -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val mutex = Mutex()

    /**
     * Upserts today's row, prunes rows older than [KEEP_DAYS] days, saves the widget snapshot, then calls the
     * hook. Without full access it writes nothing: the figures of a selection are not the library's (SAFE-17).
     */
    suspend fun write() = mutex.withLock {
        // The worker can run in a process that no screen has resumed.
        access.refresh()
        if (access.state.value.media != MediaAccess.Full) return@withLock
        val threshold = preferences.settings.first().largeFileThresholdBytes
        val stats = LibraryStats.build(media.query(MediaQueries.all), threshold, device.read())
        val now = nowMs()
        val day = day(now)
        storage.upsert(
            StorageSnapshot(
                day = day,
                capturedAt = now,
                usedBytes = stats.device.usedBytes,
                totalBytes = stats.device.totalBytes,
                photoBytes = stats.photoBytes,
                videoBytes = stats.videoBytes,
                screenshotBytes = stats.screenshotBytes,
                motionPhotoBytes = stats.motionPhotoBytes,
                otherBytes = stats.otherBytes,
                reclaimableBytes = stats.reclaimableBytes,
            ),
        )
        storage.pruneBefore(day - KEEP_DAYS)
        val lifetime = ledger.summary.first()
        widget.save(
            WidgetSnapshot(
                capturedAt = now,
                usedBytes = stats.device.usedBytes,
                totalBytes = stats.device.totalBytes,
                screenshotCount = stats.screenshotCount,
                screenshotBytes = stats.screenshotBytes,
                largeFileCount = stats.largeFileCount,
                largeFileBytes = stats.largeFileBytes,
                reclaimableBytes = stats.reclaimableBytes,
                // shortcut: a restore of trash the app never credited debits the ledger below zero, so the widget
                // clamps at zero; debit only credited keys once the ledger can tell them apart (CR on core.data.api)
                lifetimeFreedBytes = lifetime.lifetimeFreedBytes.coerceAtLeast(0),
                lifetimeItemCount = lifetime.lifetimeItemCount.coerceAtLeast(0),
            ),
        )
        preferences.set(PrefKeys.lastStorageScanAt, now)
        onWidgetSnapshot()
    }

    /** True when today already has a row: the daily scan ran today. */
    suspend fun hasToday(): Boolean = storage.exists(day(nowMs()))

    private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()

    companion object {
        /** A row this many days old stays; an older one goes (iOS APP-15). */
        const val KEEP_DAYS = 60L
    }
}
