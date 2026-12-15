package com.sakshammittal.tidybyte.core.media.burst

import com.sakshammittal.tidybyte.core.media.api.MediaItem

/** One burst, frames in capture order (PRD §1.3). [cover] is the OEM pick when a file name marks one. */
data class Burst(val id: String, val frames: List<MediaItem>, val cover: MediaItem?) {
    /** The frame that stands for the burst in a swipe deck (PRD §2.8): the OEM cover, else the first frame. */
    val keeper: MediaItem get() = cover ?: frames.first()
}

/**
 * Burst detection (PRD §1.3, iOS `PhotoLibraryService.swift:408-433`). Photos only; never groups by trailing
 * digits alone. shortcut: name patterns from public Pixel, Xiaomi and Samsung samples, calibrate on real phones.
 */
object BurstGrouping {
    private val pixel = Regex("BURST(\\d{8,})", RegexOption.IGNORE_CASE)
    private val samsung = Regex("^(\\d{8}_\\d{6})_\\d{3}\\.", RegexOption.IGNORE_CASE)
    private const val RUN_GAP_MS = 1_000L
    private const val RUN_MIN = 3
    private val captureOrder = compareBy<MediaItem>({ it.dateMs }, { it.key })

    /** The OEM group of [item] from its file name (rules 1 and 2), or null. */
    fun oemId(item: MediaItem): String? {
        if (item.isVideo) return null
        val name = item.displayName
        if (name.length >= 13 && name.contains("BURST", ignoreCase = true)) {
            pixel.find(name)?.let { return "burst:${item.relativePath}${it.groupValues[1]}" }
        }
        if (name.getOrNull(8) == '_' && name.getOrNull(15) == '_') {
            samsung.find(name)?.let { return "samsung:${item.relativePath}${it.groupValues[1]}" }
        }
        return null
    }

    /** Swipe needs only filename groups. Sort the matching frames, not every photo in the library. */
    fun namedGroups(items: Collection<MediaItem>): List<Burst> {
        val groups = mutableMapOf<String, MutableList<MediaItem>>()
        for (item in items) {
            val id = oemId(item) ?: continue
            groups.getOrPut(id) { mutableListOf() } += item
        }
        return groups.mapNotNull { (id, frames) ->
            if (frames.size < 2) return@mapNotNull null
            frames.sortWith(captureOrder)
            Burst(id, frames, frames.firstOrNull { it.displayName.contains("_COVER", ignoreCase = true) })
        }.sortedWith(compareBy(captureOrder) { it.frames.first() })
    }

    /** Return the named bursts followed by confirmed time runs that use the remaining photos. */
    fun groups(items: Collection<MediaItem>, confirm: (List<MediaItem>) -> Boolean): List<Burst> {
        val named = namedGroups(items)
        val grouped = named.flatMapTo(HashSet()) { burst -> burst.frames.map { it.key } }
        val photos = items.filter { !it.isVideo && it.key !in grouped }.sortedWith(captureOrder)
        val runs = timeRuns(photos).filter(confirm).map { Burst("run:${it.first().key}", it, null) }
        return named + runs
    }

    /** Rule 3 candidates before the dHash check: 3 or more photos in a row in one bucket, same size, each 1 s or less apart. */
    fun timeRuns(photos: List<MediaItem>): List<List<MediaItem>> =
        photos.filter { !it.isVideo }.groupBy { it.bucketId }.values.flatMap { bucket ->
            val runs = mutableListOf<MutableList<MediaItem>>()
            for (photo in bucket.sortedWith(captureOrder)) {
                val run = runs.lastOrNull()
                val previous = run?.last()
                val joins = previous != null && photo.width == previous.width && photo.height == previous.height &&
                    photo.dateMs - previous.dateMs in 0..RUN_GAP_MS
                if (joins) run += photo else runs += mutableListOf(photo)
            }
            runs.filter { it.size >= RUN_MIN }
        }
}
