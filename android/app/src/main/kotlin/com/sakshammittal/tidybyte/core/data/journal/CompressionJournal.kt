package com.sakshammittal.tidybyte.core.data.journal

import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.CompressionDao
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.data.db.FingerprintDao
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository

/**
 * The crash-safe journal of the save-copy-then-trash-original swap (iOS `CompressionJournal.swift`). Per item:
 * 1. [beginPending] before the encode. When it throws, abort the item: without the row a crash is not recoverable.
 * 2. [markSaveAttempted] just before the MediaStore insert of the copy.
 * 3. [recordReplacementKey] as soon as the copy is saved, then [recordReplacement] once it reads back.
 * 4. [finalize] with the real outcome.
 *
 * [reconcile] settles the rows that a crash left `Pending`. Unlike iOS it never trashes or deletes anything:
 * a trash needs the user's consent, so when both versions exist, both stay (`Kept`).
 *
 * Both keys of a row get an `asset_fingerprint` row, so the re-map after a MediaStore rebuild re-keys them, or
 * turns them into `dropped:<key>` (PRD §1.1).
 */
class CompressionJournal(
    private val dao: CompressionDao,
    private val fingerprints: FingerprintDao,
    private val media: MediaRepository,
    private val access: AccessRepository,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Returns the row id for the later steps. */
    suspend fun beginPending(
        original: MediaItem,
        mediaType: CompressionMediaType,
        preset: String,
        deletesOriginal: Boolean,
    ): Long {
        fingerprints.upsert(listOf(AssetFingerprint.of(original)))
        return dao.insert(
            CompressionRecord(
                originalKey = original.key,
                replacementKey = null,
                mediaType = mediaType,
                originalSizeBytes = original.sizeBytes,
                compressedSizeBytes = 0,
                preset = preset,
                outcome = CompressionOutcome.Pending,
                saveAttempted = false,
                deletesOriginal = deletesOriginal,
                compressedAt = nowMs(),
            ),
        )
    }

    /** From here on a copy may exist that the journal cannot name yet. */
    suspend fun markSaveAttempted(id: Long) = edit(id) { it.copy(saveAttempted = true) }

    /**
     * The key of the copy just saved, before it is read back: the copy is already in the library, so the app must
     * know it as its own. [reconcile] does not trust it yet: that needs the fingerprint of [recordReplacement].
     */
    suspend fun recordReplacementKey(id: Long, key: String, compressedSizeBytes: Long) =
        edit(id) { it.copy(replacementKey = key, compressedSizeBytes = compressedSizeBytes) }

    /**
     * The saved copy, as re-read from MediaStore, and its real size: what [reconcile] trusts when the bookkeeping
     * after it is lost.
     */
    suspend fun recordReplacement(id: Long, replacement: MediaItem, compressedSizeBytes: Long) {
        fingerprints.upsert(listOf(AssetFingerprint.of(replacement)))
        edit(id) { it.copy(replacementKey = replacement.key, compressedSizeBytes = compressedSizeBytes) }
    }

    /** The original changed since [beginPending], so it is never trashed: from now on the row is a copy-only row. */
    suspend fun keepOriginal(id: Long) = edit(id) { it.copy(deletesOriginal = false) }

    suspend fun finalize(id: Long, outcome: CompressionOutcome) {
        require(outcome != CompressionOutcome.Pending) { "finalize needs a final outcome" }
        edit(id) { it.copy(outcome = outcome) }
    }

    /**
     * Settles every `Pending` row against MediaStore ([resolve]). With partial or no access a missing item may
     * only be hidden, so the rows stay `Pending` until a run with full access (SAFE-11, SAFE-17).
     *
     * Do not call it while a compression batch is active: it would settle the batch's live rows as crashed ones.
     * AND-33 owns that coordination.
     */
    suspend fun reconcile() {
        if (access.state.value.media != MediaAccess.Full) return
        val pending = dao.pending()
        if (pending.isEmpty()) return
        // A `dropped:` key lost its file in a MediaStore rebuild: absent, and no valid key to ask about.
        val keys = pending.flatMap { listOfNotNull(it.originalKey, it.replacementKey) }.filterNot { it.startsWith("dropped:") }
        val present = media.items(keys)
        val verified = verifiedKeys(present.values)
        if (access.state.value.media != MediaAccess.Full) return
        for (row in pending) {
            val outcome = resolve(
                originalPresent = row.originalKey in present,
                replacementPresent = verifiedReplacement(row, present, verified) != null,
            )
            dao.update(row.copy(outcome = outcome))
        }
    }

    /** Uses the stored fingerprints, not just the existence of these MediaStore IDs. */
    private suspend fun verifiedKeys(items: Collection<MediaItem>): Set<String> {
        val stored = fingerprints.get(items.map { it.key }).associateBy { it.assetKey }
        return items.filter { stored[it.key] == AssetFingerprint.of(it) }.mapTo(HashSet()) { it.key }
    }

    private suspend fun edit(id: Long, change: (CompressionRecord) -> CompressionRecord) {
        dao.update(change(checkNotNull(dao.get(id)) { "No compression row $id" }))
    }

    companion object {
        internal fun verifiedReplacement(
            row: CompressionRecord,
            present: Map<String, MediaItem>,
            verified: Set<String>,
        ): MediaItem? {
            val key = row.replacementKey ?: return null
            return present[key]?.takeIf {
                key != row.originalKey && key in verified &&
                    it.sizeBytes == row.compressedSizeBytes && it.sizeBytes in 1 until row.originalSizeBytes
            }
        }

        /**
         * "Present" = in MediaStore, not pending and not trashed. A copy and no original: the swap finished. Both:
         * the crash came before the trash consent, so both stay. No copy: the original is the only version left.
         * A live step 2 ends the same "copy, no original" state `Kept` (the original was not its trash), but after a
         * crash the app cannot tell whether its own trash consent went through, so this credits it `Completed`.
         */
        fun resolve(originalPresent: Boolean, replacementPresent: Boolean): CompressionOutcome = when {
            !replacementPresent -> CompressionOutcome.Failed
            originalPresent -> CompressionOutcome.Kept
            else -> CompressionOutcome.Completed
        }
    }
}
