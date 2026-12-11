package com.sakshammittal.tidybyte.feature.cleanup.common

import androidx.compose.runtime.Immutable
import com.sakshammittal.tidybyte.core.media.api.MediaItem

/** One result group of a group tool (duplicates, similar, bursts). [keeperKey] is the item the group keeps. */
@Immutable
data class MediaGroup(val id: String, val items: List<MediaItem>, val keeperKey: String) {
    val keys: List<String> get() = items.map { it.key }
    val keeper: MediaItem? get() = items.firstOrNull { it.key == keeperKey }
}

/**
 * The keys a Cleanup tool marks for delete (iOS `SelectionState`, `SharedSelection.swift`). A value: each change returns
 * a new one, so it can sit in Compose state. A group's keeper never stays marked (SAFE-06), and no suggestion marks a
 * favorite (SAFE-05).
 */
@Immutable
data class Selection(val keys: Set<String> = emptySet()) {
    val size: Int get() = keys.size

    operator fun contains(key: String) = key in keys

    /** An item tool's tap. */
    fun toggle(key: String) = Selection(if (key in keys) keys - key else keys + key)

    /** A tap on a group member. The keeper cannot be marked (SAFE-06). */
    fun toggle(key: String, group: MediaGroup) = if (key == group.keeperKey) this else toggle(key)

    /**
     * The new keeper leaves the selection, and so does the old keeper: it was shown as kept, and a keeper the ladder
     * picked after a prune can still hold a mark from the suggestion. A group can keep several items.
     */
    fun keeperChanged(newKeeper: String, oldKeeper: String) = Selection(keys - newKeeper - oldKeeper)

    /** Every member but the keeper is marked. */
    fun isGroupMarked(group: MediaGroup): Boolean {
        val extras = group.keys - group.keeperKey
        return extras.isNotEmpty() && extras.all { it in keys }
    }

    /** The group header's Select: marks every member but the keeper, favorites too (an explicit tap), or clears them. */
    fun toggleGroup(group: MediaGroup): Selection {
        val extras = group.keys.toSet() - group.keeperKey
        return Selection((if (isGroupMarked(group)) keys - extras else keys + extras) - group.keeperKey)
    }

    fun selectAll(keys: Collection<String>) = Selection(this.keys + keys)

    fun deselectAll(keys: Collection<String>) = Selection(this.keys - keys.toSet())

    /** After a delete: the credited keys leave; the rest stay marked for a retry (SAFE-09). */
    fun without(keys: Collection<String>) = deselectAll(keys)

    companion object {
        /** The suggested selection: every member that is not its group's keeper and not a favorite (SAFE-05, SAFE-06). */
        fun suggested(groups: Collection<MediaGroup>) = Selection(
            groups.flatMapTo(HashSet()) { group ->
                group.items.filter { it.key != group.keeperKey && !it.isFavorite }.map { it.key }
            },
        )
    }
}
