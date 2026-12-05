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
 * What a group tool (duplicates, bursts, similar) or a saved item list (text photos) keeps over its saved result (iOS
 * `normalizeGroups`, `pruneDeleted`): the marks and keeper picks in [handle], so a rotation or a process death keeps them
 * (SAFE-13), and the keys that left the library since the scan. The tool's ViewModel owns it; call it on the main thread.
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

    /** Keys gone from the library or deleted by this tool: for a tool that lists single items (Text Photos). */
    val removed: Set<String> get() = gone + deleted

    /** [groups] with the user's keepers and without the removed keys. */
    fun live(groups: List<MediaGroup>, burstPick: (MediaItem) -> Int = { 0 }) = groups.live(picks, gone + deleted, burstPick)

    fun select(value: Selection) {
        selection = value
        handle[SELECTION] = ArrayList(value.keys)
    }

    /** "Keep as Best": [item] keeps [group] and leaves the selection (SAFE-06). */
    fun pick(group: MediaGroup, item: MediaItem) {
        picks = picks.withKeeper(group, item)
        handle[PICKS] = ArrayList(picks)
        select(selection.keeperChanged(item.key))
    }

    /**
     * Takes the result saved at [savedAt]. A new result clears the removed keys and marks [initial] of the old marks; the
     * result the marks belong to (after a process death) keeps them. True for a new result.
     */
    fun adopt(savedAt: Long, initial: (old: Selection) -> Selection): Boolean {
        if (handle.get<Long>(RESULT_AT) == savedAt) return false
        handle[RESULT_AT] = savedAt
        gone = emptySet()
        deleted = emptySet()
        select(initial(selection))
        return true
    }

    /** Reads [keys] again under full access; the ones not found left the library. Under partial access a missing key is not gone. */
    suspend fun prune(keys: Collection<String>, media: MediaRepository, access: AccessRepository) {
        if (access.state.value.media != MediaAccess.Full) return
        gone = keys.toSet() - media.items(keys).keys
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
    }
}
