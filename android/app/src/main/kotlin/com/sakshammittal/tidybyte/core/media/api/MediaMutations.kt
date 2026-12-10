package com.sakshammittal.tidybyte.core.media.api

/**
 * Result of one mutation batch. [affected] holds only the keys a re-query confirmed; credit nothing else (SAFE-07).
 * [error] is set when a chunk threw: the batch stopped there, and earlier chunks stay credited (SAFE-09).
 * [dropped]: keys that lost their queued row and were never sent, because they changed or are gone (move apply only).
 */
data class MutationResult(
    val requested: Set<String>,
    val affected: Set<String>,
    val declined: Boolean,
    val error: Throwable? = null,
    val dropped: Set<String> = emptySet(),
    /** Confirmed trashed rows only, carrying the generation read after consent (no snapshot for a missing row). */
    val restoreItems: List<MediaItem> = emptyList(),
) {
    val failed: Set<String> get() = requested - affected
}

/**
 * Changes the library through consent requests, in chunks of 2000. Run calls in `AppContainer.appScope`, so a
 * closed screen cannot cancel the bookkeeping after the system acted. Nothing here deletes permanently (SAFE-04).
 */
interface MediaMutations {
    /** `createTrashRequest(true)`, then a `MATCH_INCLUDE` re-query. Callers verify fingerprints first (`AssetKeyGuard`). */
    suspend fun trash(items: Collection<MediaItem>): MutationResult

    /** `createTrashRequest(false)`, then a re-query. [affected][MutationResult.affected] = confirmed restored. */
    suspend fun restore(items: Collection<MediaItem>): MutationResult

    /**
     * Applies queued `pending_move` rows: one `createWriteRequest` per chunk, then `RELATIVE_PATH` updates and a
     * re-query; rows end `Applied` or `Failed`. [sessionId] null = every queued row. PENDING SP3 (copy-then-trash).
     */
    suspend fun applyPendingMoves(sessionId: String? = null): MutationResult

    /**
     * Undo after apply (PRD §2.7): moves the `Applied` rows of [keys] back to their `fromRelativePath` with one new
     * `createWriteRequest` per chunk, then re-queries. Confirmed keys lose their `pending_move` row; on a decline
     * nothing changes and the rows stay `Applied`.
     */
    suspend fun reverseMoves(keys: Collection<String>): MutationResult

    suspend fun setFavorite(items: Collection<MediaItem>, favorite: Boolean): MutationResult

    /** A write grant for in-place rewrites (motion photo to still). */
    suspend fun requestWrite(items: Collection<MediaItem>): MutationResult
}
