package com.sakshammittal.tidybyte.core.media.delete

import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.DeletionNotice
import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import kotlinx.coroutines.CancellationException

/** The ledger kind of a tool's deletes: the kinds carry the tool names. */
val CleanupTool.kind: CleanupKind get() = CleanupKind.valueOf(name)

/**
 * What one confirmed delete did (iOS `CleanupDeletion.Outcome`, PRD §3.0).
 * - [credited]: in the trash now; the tool removes them from its results and from the selection.
 * - [dropped]: changed since the scan, or gone under full access; never sent. The tool removes them too.
 * - [failed]: not confirmed (a decline, an error, a re-read that still shows them), or not visible now under
 *   partial access (SAFE-17). They stay marked, so a retry sends only these (SAFE-09).
 */
data class DeleteOutcome(
    val credited: List<MediaItem>,
    val dropped: Set<String>,
    val failed: Set<String>,
    val declined: Boolean,
    val error: Throwable?,
    /** The Restore snackbar's batch (SAFE-20); null when nothing was credited. */
    val notice: DeletionNotice?,
) {
    /** What to tell the user before the "Moved N items to trash" snackbar; null = nothing. */
    val message: Message?
        get() = when {
            credited.isEmpty() && declined && error == null -> Message.NothingDeleted
            failed.isNotEmpty() || error != null -> Message.SomeFailed
            dropped.isNotEmpty() -> Message.Dropped
            else -> null
        }

    enum class Message { NothingDeleted, SomeFailed, Dropped }
}

/**
 * The shared delete of the Cleanup tools (iOS `CleanupDeletion.delete`): a fingerprint check, the trash engine, then
 * the ledger under the tool's kind with credited keys only (SAFE-07). The in-app confirm comes first; see
 * [CleanupDeleteState].
 */
class CleanupDeleteFlow(
    private val media: MediaRepository,
    private val access: AccessRepository,
    private val mutations: MediaMutations,
    private val ledger: CleanupLedger,
) {
    /**
     * Trashes [items] as the tool saw them. Each item is re-read first and sent only when its fingerprint (size, date
     * taken, name, type) still matches, so a reused `_ID` never reaches the trash (PRD §1.1). Scans keep no
     * fingerprint rows, so the tool's own snapshot is the reference, not `AssetKeyGuard`.
     */
    suspend fun delete(kind: CleanupKind, items: Collection<MediaItem>): DeleteOutcome {
        // A failed read must not look like every item is gone: keep them all marked for a retry (SAFE-09).
        val now = media.itemsForReconciliation(items.map { it.key }) ?: return DeleteOutcome(
            emptyList(), emptySet(), items.mapTo(HashSet()) { it.key }, declined = false,
            error = IllegalStateException("MediaStore returned no cursor"), notice = null,
        )
        val full = access.state.value.media == MediaAccess.Full
        val same = items.filter { now[it.key]?.let(AssetFingerprint::of) == AssetFingerprint.of(it) }
        val unseen = items.filter { it.key !in now && !full }.mapTo(HashSet()) { it.key }
        val dropped = items.mapTo(HashSet()) { it.key } - same.mapTo(HashSet()) { it.key } - unseen
        val result = if (same.isEmpty()) {
            MutationResult(emptySet(), emptySet(), declined = false)
        } else {
            mutations.trash(same.map { now.getValue(it.key) })
        }
        // Sizes come from the snapshot taken before the request; unknown sizes count as items with no bytes (SAFE-19).
        val credited = same.filter { it.key in result.affected }
        // The items are in the trash now: a ledger failure must not hide that, or the Restore of this batch.
        recordSafely { ledger.recordDeletion(kind, credited, restoreItems = result.restoreItems) }
        val notice = ledger.lastDeletion.value?.takeIf {
            credited.isNotEmpty() && it.kind == kind && it.items == credited && it.restoreItems == result.restoreItems
        }
        return DeleteOutcome(credited, dropped, result.failed + unseen, result.declined, result.error, notice)
    }

    /** The snackbar went away without Restore: [notice] is no longer offered anywhere (SAFE-20). */
    fun dismiss(notice: DeletionNotice) = ledger.dismissDeletion(notice)

    /**
     * The snackbar's Restore: un-trashes exactly the batch of [notice] (SAFE-20) and records the restored part as a
     * negative ledger row.
     */
    suspend fun restore(notice: DeletionNotice): MutationResult {
        ledger.dismissDeletion(notice)
        val result = mutations.restore(notice.restoreItems)
        val restored = notice.items.filter { it.key in result.affected }
        if (restored.isNotEmpty()) {
            recordSafely { ledger.record(CleanupKind.Restored, restored.size, restored.sumOf { maxOf(0L, it.sizeBytes) }) }
        }
        return result
    }

    /** A ledger write that fails only under-reports the totals, as a lost row does in the ledger itself. */
    private suspend fun recordSafely(write: suspend () -> Unit) {
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}
