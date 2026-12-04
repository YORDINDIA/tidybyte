package com.sakshammittal.tidybyte.core.media.api

/**
 * Guards stored asset keys against a reused `_ID`. Every key a store holds has an `asset_fingerprint` row
 * (size, date taken, name, MIME type). PENDING SP4: whether [onVersionChanged] must re-map, or only guard.
 */
interface AssetKeyGuard {
    /**
     * Compares each item, as just re-read from MediaStore, with its stored fingerprint and returns the keys that
     * match. A key with no stored row does not match. Callers drop the rest: not sent, not credited (PRD §1.1).
     */
    suspend fun verify(items: Collection<MediaItem>): Set<String>

    /** After `MediaStore.getVersion()` changed: re-maps every stored key by fingerprint and drops rows with no match. */
    suspend fun onVersionChanged(): RemapResult
}

/**
 * Counts of one re-map: keys moved to a new `_ID`, and keys dropped because no item matched. [skipped] is true
 * when no re-map ran (no full access, or an empty library). The change source must not save the new
 * `mediaStoreVersion` when [skipped] is true, so that the next check runs the re-map again.
 */
data class RemapResult(val remapped: Int, val dropped: Int, val skipped: Boolean = false)
