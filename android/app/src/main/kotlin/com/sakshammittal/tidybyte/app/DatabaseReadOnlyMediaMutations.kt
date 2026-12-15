package com.sakshammittal.tidybyte.app

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MutationResult

/** Returned before any system consent when durable app state is unavailable. */
class DatabaseReadOnlyException : IllegalStateException(
    "Cleanup changes are unavailable until the on-device database is restored",
)

internal object DatabaseReadOnlyMediaMutations : MediaMutations {
    private fun blocked(items: Collection<MediaItem>) = MutationResult(
        requested = items.mapTo(LinkedHashSet(), MediaItem::key),
        affected = emptySet(),
        declined = false,
        error = DatabaseReadOnlyException(),
    )

    override suspend fun trash(items: Collection<MediaItem>) = blocked(items)

    override suspend fun restore(items: Collection<MediaItem>) = blocked(items)

    override suspend fun applyPendingMoves(sessionId: String?) =
        MutationResult(emptySet(), emptySet(), declined = false, error = DatabaseReadOnlyException())

    override suspend fun reverseMoves(keys: Collection<String>) =
        MutationResult(keys.toSet(), emptySet(), declined = false, error = DatabaseReadOnlyException())

    override suspend fun setFavorite(items: Collection<MediaItem>, favorite: Boolean) = blocked(items)

    override suspend fun requestWrite(items: Collection<MediaItem>) = blocked(items)
}
