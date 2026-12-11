package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.LibraryChange
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.delete.DeleteOutcome
import com.sakshammittal.tidybyte.core.platform.SavedKeys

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

    /** Not in the library on the last check of each key (full access only, SAFE-17). A restore returns a key. */
    private var gone by mutableStateOf(emptySet<String>())

    /** Trashed or dropped by this tool's delete, until a Restore. */
    private var deleted by mutableStateOf(emptySet<String>())

    /** The favorite flag of each key the last check found. A saved result holds the scan's flag, which can be stale (SAFE-05). */
    private var favorites by mutableStateOf(emptyMap<String, Boolean>())

    /** The items of the adopted result. */
    private var items: List<SavedItem> = emptyList()

    /** The library epoch the reads are current to; null = read everything on the next change. */
    private var readEpoch: Int? = null

    /** [groups] with today's favorite flags, the user's keepers and without the removed keys. */
    fun live(groups: List<MediaGroup>, burstPick: (MediaItem) -> Int = { 0 }) =
        groups.withFavorites(favorites).live(picks, gone + deleted, burstPick)

    fun select(value: Selection) {
        selection = value
        // Packed: an adopted result can auto-select 25,000 extras, which as strings pass the Binder limit.
        handle[SELECTION] = SavedKeys.packSet(value.keys)
    }

    /** "Keep as Best": [item] keeps [group]; it and the old keeper leave the selection (SAFE-06). */
    fun pick(group: MediaGroup, item: MediaItem) {
        picks = picks.withKeeper(group, item)
        handle[PICKS] = SavedKeys.packSet(picks)
        select(selection.keeperChanged(item.key, group.keeperKey))
    }

    /**
     * Takes the result saved at [savedAt], whose items are [items]. A new result clears the removed keys and marks
     * [initial] of the old marks; the result the marks belong to (after a process death) keeps them. The library is read
     * first, so the suggestion sees today's favorites (SAFE-05). True for a new result.
     */
    suspend fun adopt(
        savedAt: Long,
        items: List<SavedItem>,
        media: MediaRepository,
        access: AccessRepository,
        initial: (old: Selection) -> Selection,
    ): Boolean {
        val fresh = handle.get<Long>(RESULT_AT) != savedAt
        this.items = items
        if (fresh) {
            gone = emptySet()
            deleted = emptySet()
            favorites = emptyMap()
        }
        prune(media, access)
        if (!fresh) return false
        handle[RESULT_AT] = savedAt
        select(initial(selection))
        return true
    }

    /** Reads every item of the adopted result again: on adopt, and when full access is granted. */
    suspend fun prune(media: MediaRepository, access: AccessRepository) {
        val epoch = media.epoch.value
        val read = items.ifEmpty { return }
        val found = media.itemsForReconciliation(read.map { it.key }) ?: return
        readEpoch = epoch
        apply(read, found, access)
    }

    /**
     * A library [change]: reads back only the result's keys it names (AGENTS.md "Patch lists from LibraryChange IDs").
     * A version or visibility change, or a missed change, can hide others, so those read everything.
     */
    suspend fun changed(change: LibraryChange, media: MediaRepository, access: AccessRepository) {
        val last = readEpoch
        if (last != null && change.epoch <= last) return
        if (last == null || change.versionChanged || change.visibilityChanged || change.epoch != last + 1) return prune(media, access)
        readEpoch = change.epoch
        val named = change.changedKeys + change.removedKeys
        val read = items.filter { it.key in named }
        if (read.isEmpty()) return
        val found = media.itemsForReconciliation(read.map { it.key })
        if (found == null) {
            readEpoch = null
            return
        }
        apply(read, found, access)
    }

    /**
     * What a read of [read] [found]. Under full access the ones not found left the library; under partial access a
     * missing key is not gone (SAFE-17). An item that became a favorite since the last check leaves the marks (SAFE-05).
     */
    private fun apply(read: List<SavedItem>, found: Map<String, MediaItem>, access: AccessRepository) {
        val keys = read.mapTo(HashSet()) { it.key }
        val known = favorites
        val newFavorites = read.filter { item ->
            found[item.key]?.isFavorite == true && !(known[item.key] ?: item.isFavorite)
        }.map { it.key }
        favorites = known - keys + found.mapValues { it.value.isFavorite }
        if (newFavorites.isNotEmpty()) select(selection.without(newFavorites))
        if (access.state.value.media != MediaAccess.Full) return
        gone = gone - keys + (keys - found.keys)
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

        fun SavedStateHandle.strings(key: String): Set<String> = SavedKeys.unpack(get<Any>(key)).toSet()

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
