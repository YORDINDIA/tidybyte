package com.sakshammittal.tidybyte.feature.cleanup.bursts

import com.sakshammittal.tidybyte.core.analysis.image.DHASH_MAX_DISTANCE
import com.sakshammittal.tidybyte.core.analysis.image.differenceHash
import com.sakshammittal.tidybyte.core.analysis.image.hammingDistance
import com.sakshammittal.tidybyte.core.analysis.image.luminanceGrid
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.burst.BurstGrouping
import com.sakshammittal.tidybyte.feature.cleanup.common.KeeperLadder
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedGroup
import kotlinx.serialization.Serializable

/** A finished burst scan. [covers] are the frames a camera marked as its pick (`_COVER`). */
@Serializable
data class BurstResult(val groups: List<SavedGroup>, val covers: List<String>)

/** The image edge for the dHash: the 9 x 8 grid needs little detail. */
internal const val DHASH_EDGE = 256

/** Rule 3's check (PRD §1.3): every two frames of a run are within the SP8 dHash bound. A frame with no hash fails it. */
internal fun dHashConfirms(hashes: List<Long?>): Boolean {
    val values = hashes.map { it ?: return false }
    return values.indices.all { i -> (i + 1 until values.size).all { j -> hammingDistance(values[i], values[j]) <= DHASH_MAX_DISTANCE } }
}

/** The keeper ladder with the camera's pick first (PRD §3.0). */
internal fun burstPick(covers: Set<String>): (MediaItem) -> Int = { if (it.key in covers) 1 else 0 }

/**
 * The burst scan (PRD §1.3, §3.1): OEM name groups, then the time runs that [dHash] confirms. Only the frames of time
 * runs are decoded, so a library with no runs reads no image. Groups come sorted by frame count, most first.
 */
class BurstScanner(private val dHash: suspend (MediaItem) -> Long?) {
    suspend fun scan(run: ScanRun<Unit>, items: List<MediaItem>): BurstResult {
        // `groups` takes a plain confirm, so hash the run frames first: the photos outside an OEM group, as `groups` does.
        val named = BurstGrouping.groups(items) { false }.flatMapTo(HashSet()) { burst -> burst.frames.map { it.key } }
        val frames = BurstGrouping.timeRuns(items.filter { !it.isVideo && it.key !in named }).flatten()
        val hashes = HashMap<String, Long?>()
        frames.forEachIndexed { i, frame ->
            hashes[frame.key] = dHash(frame)
            run.progress((i + 1f) / frames.size)
        }
        val bursts = BurstGrouping.groups(items) { frames -> dHashConfirms(frames.map { hashes[it.key] }) }
        val covers = bursts.mapNotNullTo(HashSet()) { it.cover?.key }
        val groups = bursts
            .map { MediaGroup(it.id, it.frames, KeeperLadder.best(it.frames, burstPick(covers))!!.key) }
            .sortedWith(compareByDescending<MediaGroup> { it.items.size }.thenBy { it.id })
        run.progress(1f)
        return BurstResult(groups.map(SavedGroup::of), covers.sorted())
    }

    companion object {
        fun of(thumbnails: ThumbnailLoader) = BurstScanner { item ->
            thumbnails.decodeForAnalysis(item, DHASH_EDGE)?.let { bitmap ->
                try {
                    differenceHash(luminanceGrid(bitmap, 9, 8))
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}
