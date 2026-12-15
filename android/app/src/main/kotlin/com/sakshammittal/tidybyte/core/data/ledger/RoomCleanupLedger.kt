package com.sakshammittal.tidybyte.core.data.ledger

import android.database.sqlite.SQLiteException
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import com.sakshammittal.tidybyte.core.data.db.CleanupActivityRecord
import com.sakshammittal.tidybyte.core.data.db.CompressionDao
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.LedgerDao
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The ledger on `cleanup_activity`, with completed `compression_record` rows folded in (COMP-01), and the
 * lifetime totals cached in DataStore for the widget (iOS `CleanupLedger.swift`).
 */
class RoomCleanupLedger(
    private val ledgerDao: LedgerDao,
    private val compressionDao: CompressionDao,
    private val prefs: Preferences,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val readOnly: Boolean = false,
) : CleanupLedger {
    // One cache writer at a time: the read-add-write of record and the reconcile of summary must not interleave.
    private val cacheLock = Mutex()
    private val notice = MutableStateFlow<DeletionNotice?>(null)

    override val lastDeletion: StateFlow<DeletionNotice?> = notice.asStateFlow()

    override suspend fun record(kind: CleanupKind, itemCount: Int, freedBytes: Long, atMs: Long) {
        if (readOnly) return
        require(itemCount >= 0 && freedBytes >= 0) { "Pass non-negative amounts" }
        val sign = if (kind == CleanupKind.Restored) -1 else 1
        val row = CleanupActivityRecord(kind = kind, itemCount = sign * itemCount, freedBytes = sign * freedBytes, recordedAt = atMs)
        cacheLock.withLock {
            try {
                ledgerDao.insert(row)
            } catch (_: SQLiteException) {
                // iOS: a lost row only under-reports, so the cache is not bumped either.
                return
            }
            // iOS order (`CleanupLedger.swift:64-73`, `AppPreferences.addLifetimeFreed`): row first, then bytes, then items.
            try {
                prefs.set(PrefKeys.lifetimeFreedBytes, (prefs.get(PrefKeys.lifetimeFreedBytes) ?: 0L) + row.freedBytes)
                prefs.set(PrefKeys.lifetimeItemCount, (prefs.get(PrefKeys.lifetimeItemCount) ?: 0) + row.itemCount)
            } catch (_: IOException) {
                // A full disk must not fail the delete or restore that called this: the row is in, and the summary
                // saves the totals again from the rows.
            }
        }
    }

    /** iOS publishes the notice before it writes the row (`CleanupLedger.swift:85-88`). */
    override suspend fun recordDeletion(
        kind: CleanupKind,
        items: Collection<MediaItem>,
        atMs: Long,
        restoreItems: List<MediaItem>,
    ) {
        if (readOnly || items.isEmpty()) return
        val deleted = DeletionNotice(kind, items.toList(), restoreItems.toList())
        // A StateFlow keeps the old instance when the new one is equal; clear first so dismiss(old) cannot hide this one.
        notice.value = null
        notice.value = deleted
        record(kind, deleted.itemCount, deleted.knownBytes, atMs)
    }

    /**
     * Each emission also re-saves the cached totals from the rows, as iOS `refreshCache` does, so the widget
     * picks up compression savings. When a read fails, the cache is kept and the summary carries it.
     */
    override val summary: Flow<LedgerSummary> = if (readOnly) {
        // An empty fallback database says nothing about the totals on disk.
        flow { emit(cachedSummary()) }
    } else {
        combine(ledgerDao.all(), compressionDao.completed()) { rows, compressions ->
            val events = rows.map { LedgerEvent(it.kind, it.itemCount, it.freedBytes, it.recordedAt) } +
                compressions.map { LedgerEvent(kindOf(it.mediaType), 1, it.savedBytes, it.compressedAt) }
            LedgerSummary.build(events, nowMs(), zone()).floored()
        }
            .onEach { saveTotals(it) }
            .catch { error ->
                if (error !is SQLiteException) throw error
                emit(cachedSummary())
            }
    }

    private suspend fun cachedSummary() = LedgerSummary(
        lifetimeFreedBytes = prefs.get(PrefKeys.lifetimeFreedBytes) ?: 0L,
        lifetimeItemCount = prefs.get(PrefKeys.lifetimeItemCount) ?: 0,
    ).floored()

    override fun dismissDeletion(notice: DeletionNotice?) {
        this.notice.update { if (notice == null || it === notice) null else it }
    }

    private suspend fun saveTotals(summary: LedgerSummary) = cacheLock.withLock {
        try {
            if (prefs.get(PrefKeys.lifetimeFreedBytes) != summary.lifetimeFreedBytes) {
                prefs.set(PrefKeys.lifetimeFreedBytes, summary.lifetimeFreedBytes)
            }
            if (prefs.get(PrefKeys.lifetimeItemCount) != summary.lifetimeItemCount) {
                prefs.set(PrefKeys.lifetimeItemCount, summary.lifetimeItemCount)
            }
        } catch (_: IOException) {
            // The old cache stays; the next emission tries again.
        }
    }

    private companion object {
        /**
         * Recently Deleted lists every trashed item, other apps' included, and each restore there writes a
         * `Restored` row (PRD §4.2), so restoring bytes this app never credited would drive the totals below zero.
         * The rows stay as they are; the totals shown stop at zero.
         */
        // shortcut: floors the totals instead of debiting only credited keys, which needs a per-key credit table;
        // revisit when PRD §4.2 gets a product decision.
        fun LedgerSummary.floored() = copy(
            lifetimeFreedBytes = maxOf(0L, lifetimeFreedBytes),
            lifetimeItemCount = maxOf(0, lifetimeItemCount),
            monthFreedBytes = maxOf(0L, monthFreedBytes),
        )

        /** iOS `CleanupActivityKind.from(compressionMediaType:)` (`Models/CleanupActivityRecord.swift:70-76`). */
        fun kindOf(type: CompressionMediaType) = when (type) {
            CompressionMediaType.Video -> CleanupKind.VideoCompression
            CompressionMediaType.Photo -> CleanupKind.PhotoCompression
            CompressionMediaType.MotionPhoto, CompressionMediaType.Still -> CleanupKind.MotionPhotos
        }
    }
}
