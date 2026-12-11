package com.sakshammittal.tidybyte.core.work.snapshot

import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries

/** The "You Could Free" wins in priority order (PRD §4.1). A halved kind is freed by compression or conversion. */
enum class ReclaimKind(internal val divisor: Long) {
    Screenshots(1),
    MotionPhotos(2),
    LargeVideos(2),
    SavedFromApps(1),
    LargeFiles(1),
}

/** One win: [bytes] is the reclaimable estimate for [keys]. */
data class ReclaimBucket(val kind: ReclaimKind, val count: Int, val bytes: Long, val keys: List<String>)

/**
 * iOS `ReclaimBucketer` (`Models/MediaLibraryStats.swift:89-151`). Each item counts in the first bucket it matches,
 * so the buckets never overlap and the total never counts an item twice.
 */
object ReclaimBucketer {
    /** Videos strictly above this are compression candidates (100 decimal MB). */
    const val LARGE_VIDEO_BYTES = 100_000_000L

    /** The non-empty buckets, in [ReclaimKind] order. A halved bucket halves its sum, as iOS does. */
    fun buckets(items: List<MediaItem>, largeFileThresholdBytes: Long): List<ReclaimBucket> {
        val byKind = items.groupBy { kindOf(it, largeFileThresholdBytes) }
        return ReclaimKind.entries.mapNotNull { kind ->
            byKind[kind]?.let { picks ->
                ReclaimBucket(kind, picks.size, picks.sumOf { it.sizeBytes } / kind.divisor, picks.map { it.key })
            }
        }
    }

    /** The bucket [item] counts in, or null when it is in none. */
    internal fun kindOf(item: MediaItem, largeFileThresholdBytes: Long): ReclaimKind? = when {
        MediaQueries.isScreenshot(item) -> ReclaimKind.Screenshots
        MediaQueries.isMotionPhoto(item) -> ReclaimKind.MotionPhotos
        item.isVideo && item.sizeBytes > LARGE_VIDEO_BYTES -> ReclaimKind.LargeVideos
        MediaQueries.isSavedFromApp(item) -> ReclaimKind.SavedFromApps
        item.sizeBytes >= largeFileThresholdBytes -> ReclaimKind.LargeFiles
        else -> null
    }
}
