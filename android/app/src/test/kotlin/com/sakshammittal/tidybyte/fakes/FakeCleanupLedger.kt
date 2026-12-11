package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/** An in-memory ledger with the contract's sign rule: `Restored` rows are stored negated. */
class FakeCleanupLedger(private val nowMs: () -> Long = { 0L }) : CleanupLedger {
    val events = MutableStateFlow<List<LedgerEvent>>(emptyList())
    private val notice = MutableStateFlow<DeletionNotice?>(null)

    override suspend fun record(kind: CleanupKind, itemCount: Int, freedBytes: Long, atMs: Long) {
        require(itemCount >= 0 && freedBytes >= 0) { "Pass non-negative amounts" }
        val sign = if (kind == CleanupKind.Restored) -1 else 1
        events.value += LedgerEvent(kind, sign * itemCount, sign * freedBytes, atMs)
    }

    override suspend fun recordDeletion(
        kind: CleanupKind,
        items: Collection<MediaItem>,
        atMs: Long,
        restoreItems: List<MediaItem>,
    ) {
        if (items.isEmpty()) return
        val deleted = DeletionNotice(kind, items.toList(), restoreItems.toList())
        record(kind, deleted.itemCount, deleted.knownBytes, atMs)
        notice.value = deleted
    }

    override val summary: Flow<LedgerSummary> = events.map { LedgerSummary.build(it, nowMs(), ZoneOffset.UTC) }
    override val lastDeletion: StateFlow<DeletionNotice?> = notice

    override fun dismissDeletion(notice: DeletionNotice?) {
        if (notice == null || this.notice.value === notice) this.notice.value = null
    }
}
