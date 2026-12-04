package com.sakshammittal.tidybyte.core.media.api

/** Result of one mutation batch. [affected] holds only the keys a re-query confirmed; credit nothing else (SAFE-07). */
data class MutationResult(val requested: Set<String>, val affected: Set<String>, val declined: Boolean) {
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

    suspend fun setFavorite(items: Collection<MediaItem>, favorite: Boolean): MutationResult

    /** A write grant for in-place rewrites (motion photo to still). */
    suspend fun requestWrite(items: Collection<MediaItem>): MutationResult
}
