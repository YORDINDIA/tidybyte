package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MutationResult

/**
 * Records every call. [declined] answers like a cancelled consent dialog (nothing affected);
 * [affected] picks which requested keys the re-query "confirms" (default: all).
 */
class FakeMediaMutations : MediaMutations {
    sealed interface Call {
        data class Trash(val keys: Set<String>) : Call
        data class Restore(val keys: Set<String>) : Call
        data class ApplyMoves(val sessionId: String?) : Call
        data class ReverseMoves(val keys: Set<String>) : Call
        data class Favorite(val keys: Set<String>, val favorite: Boolean) : Call
        data class Write(val keys: Set<String>) : Call
    }

    val calls = mutableListOf<Call>()
    var declined = false
    var affected: (Set<String>) -> Set<String> = { it }

    /** What [applyPendingMoves] returns; the fake has no move queue. */
    var moveResult = MutationResult(emptySet(), emptySet(), declined = false)

    override suspend fun trash(items: Collection<MediaItem>): MutationResult {
        val result = answer(items) { calls += Call.Trash(it) }
        return result.copy(restoreItems = items.filter { it.key in result.affected })
    }

    override suspend fun restore(items: Collection<MediaItem>) = answer(items) { calls += Call.Restore(it) }

    override suspend fun applyPendingMoves(sessionId: String?): MutationResult {
        calls += Call.ApplyMoves(sessionId)
        return moveResult
    }

    override suspend fun reverseMoves(keys: Collection<String>): MutationResult {
        calls += Call.ReverseMoves(keys.toSet())
        return moveResult
    }

    override suspend fun setFavorite(items: Collection<MediaItem>, favorite: Boolean) =
        answer(items) { calls += Call.Favorite(it, favorite) }

    override suspend fun requestWrite(items: Collection<MediaItem>) = answer(items) { calls += Call.Write(it) }

    private fun answer(items: Collection<MediaItem>, record: (Set<String>) -> Unit): MutationResult {
        val requested = items.map { it.key }.toSet()
        record(requested)
        return if (declined) {
            MutationResult(requested, emptySet(), declined = true)
        } else {
            MutationResult(requested, affected(requested) intersect requested, declined = false)
        }
    }
}
