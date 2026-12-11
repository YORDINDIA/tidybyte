package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import kotlinx.serialization.Serializable

/**
 * A [MediaItem] as a scan saw it, for a saved result. The delete compares each item with the library before it trashes
 * anything (`CleanupDeleteFlow`), so a saved result must keep the scan-time fields, not keys that are read again later.
 */
@Serializable
data class SavedItem(
    val id: Long,
    val volume: String,
    val displayName: String,
    val relativePath: String,
    val bucketId: Long,
    val bucketName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateTakenMs: Long?,
    val dateModifiedMs: Long,
    val width: Int,
    val height: Int,
    val orientation: Int,
    val durationMs: Long,
    val isFavorite: Boolean,
    val generationModified: Long,
) {
    /** [MediaItem.key]. */
    val key: String get() = "$volume:$id"

    fun item() = MediaItem(
        id, volume, displayName, relativePath, bucketId, bucketName, mimeType, sizeBytes, dateTakenMs, dateModifiedMs,
        width, height, orientation, durationMs, isFavorite, generationModified,
    )

    companion object {
        fun of(item: MediaItem) = with(item) {
            SavedItem(
                id, volume, displayName, relativePath, bucketId, bucketName, mimeType, sizeBytes, dateTakenMs, dateModifiedMs,
                width, height, orientation, durationMs, isFavorite, generationModified,
            )
        }
    }
}

/** A [MediaGroup] in a saved scan result. */
@Serializable
data class SavedGroup(val id: String, val items: List<SavedItem>, val keeperKey: String) {
    fun group() = MediaGroup(id, items.map { it.item() }, keeperKey)

    companion object {
        fun of(group: MediaGroup) = SavedGroup(group.id, group.items.map(SavedItem::of), group.keeperKey)
    }
}

/**
 * The groups after the user's keeper picks and without [removed] keys (iOS `normalizeGroups`). [picks] are item keys
 * the user made keepers. A group left with fewer than 2 items goes, and a removed keeper is picked again by the ladder.
 */
fun List<MediaGroup>.live(picks: Set<String>, removed: Set<String>, burstPick: (MediaItem) -> Int = { 0 }): List<MediaGroup> =
    mapNotNull { group ->
        val rest = if (removed.isEmpty()) group.items else group.items.filter { it.key !in removed }
        if (rest.size < 2) return@mapNotNull null
        val keeper = rest.firstOrNull { it.key in picks }?.key
            ?: group.keeperKey.takeIf { key -> rest.any { it.key == key } }
            ?: KeeperLadder.best(rest, burstPick)!!.key
        if (rest.size == group.items.size && keeper == group.keeperKey) group else MediaGroup(group.id, rest, keeper)
    }

/** The keeper picks after the user made [item] the keeper of [group]: the group's other picks go. */
fun Set<String>.withKeeper(group: MediaGroup, item: MediaItem): Set<String> = this - group.keys.toSet() + item.key

/** The marked members of [groups], never a keeper (SAFE-06): what a group tool may send to the delete. */
fun Selection.deletable(groups: List<MediaGroup>): List<MediaItem> {
    val seen = HashSet<String>()
    return groups.flatMap { group -> group.items.filter { it.key in keys && it.key != group.keeperKey && seen.add(it.key) } }
}

/** Every member of [group] but its keeper: the group's "delete all but the keeper" (SAFE-06). */
fun MediaGroup.extras(): List<MediaItem> = items.filter { it.key != keeperKey }

/** The items the groups would delete by default: every member but the keeper (iOS `totalDuplicateCount`). */
fun List<MediaGroup>.extraCount(): Int = sumOf { it.items.size - 1 }

/** [extraCount] of saved groups. */
@JvmName("savedExtraCount")
fun List<SavedGroup>.extraCount(): Int = sumOf { it.items.size - 1 }
