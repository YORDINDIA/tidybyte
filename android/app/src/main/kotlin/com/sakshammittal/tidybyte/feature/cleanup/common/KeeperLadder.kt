package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.core.media.api.MediaItem

/**
 * Which item of a group to keep, from metadata only (iOS `BestAssetSelector`, PRD §3.0): the burst frame the camera
 * picked, then a favorite, then more pixels, then the newer date, then the smaller key. The last step makes the result
 * independent of input order.
 */
object KeeperLadder {
    /** Best first. [burstPick] ranks the camera's pick of a burst higher; 0 for every item outside a burst. */
    fun comparator(burstPick: (MediaItem) -> Int = { 0 }): Comparator<MediaItem> =
        compareByDescending<MediaItem> { burstPick(it) }
            .thenByDescending { it.isFavorite }
            .thenByDescending { it.width.toLong() * it.height }
            .thenByDescending { it.dateMs }
            .thenBy { it.volume }
            .thenBy { it.id }

    /** The keeper, or null for an empty group. */
    fun best(items: Collection<MediaItem>, burstPick: (MediaItem) -> Int = { 0 }): MediaItem? =
        items.minWithOrNull(comparator(burstPick))
}
