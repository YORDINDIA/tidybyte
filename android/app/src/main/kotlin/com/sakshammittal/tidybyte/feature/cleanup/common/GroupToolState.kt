package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome

/**
 * What a group tool (duplicates, bursts, similar) keeps over its saved groups (iOS `normalizeGroups`,
 * `pruneDeleted`): the marks and keeper picks in [handle], so a rotation or a process death keeps them (SAFE-13), and the
 * keys that left the library since the scan. The tool's ViewModel owns it; call it on the main thread.
 */
@Stable
class GroupToolState(private val handle: SavedStateHandle) {
    var selection by mutableStateOf(Selection(handle.strings(SELECTION)))
        private set

    /** Item keys the user made keepers with "Keep as Best". */
    var picks by mutableStateOf(handle.strings(PICKS))
        private set

    /** Not in the library on the last check (full access only, SAFE-17). Replaced on each check, so a restore returns. */
    private var gone by mutableStateOf(emptySet<String>())

    /** Trashed or dropped by this tool's delete, until a Restore. */
    private var deleted by mutableStateOf(emptySet<String>())

    /** The favorite flag of each key the last check found. A saved result holds the scan's flag, which can be stale (SAFE-05). */
    private var favorites by mutableStateOf(emptyMap<String, Boolean>())

    /** [groups] with today's favorite flags, the user's keepers and without the removed keys. */
    fun live(groups: List<MediaGroup>, burstPick: (MediaItem) -> Int = { 0 }) =
        groups.withFavorites(favorites).live(picks, gone + deleted, burstPick)

    fun select(value: Selection) {
        selection = value
        handle[SELECTION] = ArrayList(value.keys)
    }

    /** "Keep as Best": [item] keeps [group]; it and the old keeper leave the selection (SAFE-06). */
    fun pick(group: MediaGroup, item: MediaItem) {
        picks = picks.withKeeper(group, item)
        handle[PICKS] = ArrayList(picks)
        select(selection.keeperChanged(item.key, group.keeperKey))
    }

    /**
     * Takes the result saved at [savedAt], whose items are [items]. A new result clears the removed keys and marks
     * [initial] of the old marks; the result the marks belong to (after a process death) keeps them. The library is read
     * first, so the suggestion sees today's favorites (SAFE-05). True for a new result.
     */
    suspend fun adopt(
        savedAt: Long,
        items: Collection<SavedItem>,
        media: MediaRepository,
        access: AccessRepository,
        initial: (old: Selection) -> Selection,
    ): Boolean {
        val fresh = handle.get<Long>(RESULT_AT) != savedAt
        if (fresh) {
            gone = emptySet()
            deleted = emptySet()
            favorites = emptyMap()
        }
        prune(items, media, access)
        if (!fresh) return false
        handle[RESULT_AT] = savedAt
        select(initial(selection))
        return true
    }

    /**
     * Reads [items] again. Under full access the ones not found left the library; under partial access a missing key is
     * not gone (SAFE-17). An item that became a favorite since the last check leaves the marks (SAFE-05). A read the
     * provider could not answer changes nothing.
     */
    suspend fun prune(items: Collection<SavedItem>, media: MediaRepository, access: AccessRepository) {
        val found = media.itemsForReconciliation(items.map { it.key }) ?: return
        val known = favorites
        val newFavorites = items.filter { item ->
            found[item.key]?.isFavorite == true && !(known[item.key] ?: item.isFavorite)
        }.map { it.key }
        favorites = found.mapValues { it.value.isFavorite }
        if (newFavorites.isNotEmpty()) select(selection.without(newFavorites))
        if (access.state.value.media != MediaAccess.Full) return
        gone = items.mapTo(HashSet()) { it.key } - found.keys
    }

    /** A delete's outcome: credited and dropped keys leave the groups and the marks; failed ones stay marked (SAFE-09). */
    fun deleted(outcome: DeleteOutcome) {
        val removed = outcome.credited.map { it.key } + outcome.dropped
        deleted = deleted + removed
        select(selection.without(removed))
    }

    /** The snackbar's Restore put [result]'s items back. */
    fun restored(result: MutationResult) {
        deleted = deleted - result.affected
    }

    private companion object {
        const val SELECTION = "group.selection"
        const val PICKS = "group.picks"
        const val RESULT_AT = "group.resultAt"

        fun SavedStateHandle.strings(key: String): Set<String> = get<ArrayList<String>>(key).orEmpty().toSet()

        /** [MediaGroup]s whose items carry the flag in [favorites] where it has one; the scan's flag otherwise. */
        fun List<MediaGroup>.withFavorites(favorites: Map<String, Boolean>): List<MediaGroup> =
            if (favorites.isEmpty()) {
                this
            } else {
                map { group ->
                    if (group.items.none { item -> favorites[item.key]?.let { it != item.isFavorite } == true }) {
                        group
                    } else {
                        group.copy(items = group.items.map { item -> favorites[item.key]?.let { item.copy(isFavorite = it) } ?: item })
                    }
                }
            }
    }
}
