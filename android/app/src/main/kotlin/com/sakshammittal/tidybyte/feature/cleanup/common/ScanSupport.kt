package com.sakshammittal.tidybyte.feature.cleanup.common

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.security.MessageDigest

/**
 * A digest of the keys and their `GENERATION_MODIFIED`, so an edit in place also changes it. A scan checkpoint keeps
 * it: a resume needs the same library, so any add, delete or edit since then expires the checkpoint (iOS compares the
 * asset IDs).
 */
fun libraryDigest(items: List<MediaItem>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    items.map { "${it.key}@${it.generationModified}" }.sorted().forEach {
        digest.update(it.toByteArray())
        digest.update(0)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Greedy groups around an anchor, in [items] order: each item not yet grouped is an anchor, and every later ungrouped
 * item that [matches] the anchor joins its group. Groups of one are dropped (iOS `visuallyCoherentSubgroups`).
 */
fun <T> greedyGroups(items: List<T>, matches: (anchor: T, other: T) -> Boolean): List<List<T>> {
    val grouped = BooleanArray(items.size)
    val groups = ArrayList<List<T>>()
    for (i in items.indices) {
        if (grouped[i]) continue
        val members = arrayListOf(items[i])
        for (j in i + 1 until items.size) {
            if (!grouped[j] && matches(items[i], items[j])) {
                grouped[j] = true
                members += items[j]
            }
        }
        if (members.size >= 2) groups += members
    }
    return groups
}
