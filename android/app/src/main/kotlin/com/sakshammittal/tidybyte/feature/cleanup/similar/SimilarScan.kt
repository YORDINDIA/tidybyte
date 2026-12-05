package com.sakshammittal.tidybyte.feature.cleanup.similar

import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.embed.SIMILAR_COSINE
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.analysis.image.cosineSimilarity
import com.sakshammittal.tidybyte.core.analysis.image.exposure
import com.sakshammittal.tidybyte.core.analysis.image.grayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.laplacianVariance
import com.sakshammittal.tidybyte.core.analysis.quality.EXPOSURE_PENALTY
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.feature.cleanup.common.KeeperLadder
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.greedyGroups
import com.sakshammittal.tidybyte.feature.cleanup.common.libraryDigest
import kotlin.math.abs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

/** Why a photo keeps its group (iOS `BestReason`). */
enum class BestReason(@param:StringRes val label: Int) {
    Sharpest(R.string.sharpest),
    BestExposed(R.string.best_exposed),
    HighestResolution(R.string.highest_res),
    MostRecent(R.string.most_recent),
    Favorite(R.string.favorite),
    BestOverall(R.string.best_overall),
    YourChoice(R.string.your_choice),
}

/** The Laplacian variance and mean luma (0-1) of one photo, as the scan measured them. */
@Serializable
data class PhotoQuality(val variance: Float, val luminance: Float) {
    /** For the pager's bars. They read the blur score and the luma only, so the sensitivity has no effect. */
    fun imageQuality() = ImageQuality(variance, Exposure(luminance, 0f, 0f), BlurSensitivity.Medium)

    /** iOS `sharpness`: 1 - blurScore. */
    val sharpness: Float get() = 1 - imageQuality().blurScore

    /** iOS `exposureScore` (`SimilarPhotosViewModel.swift:873-877`): 1 at mid-grey, times 0.4 when dark or bright. */
    val exposureScore: Float get() {
        val exposure = imageQuality().exposure
        val penalty = if (exposure.isTooDark || exposure.isOverexposed) EXPOSURE_PENALTY else 1f
        return maxOf(0f, 1 - 2 * abs(luminance - 0.5f)) * penalty
    }
}

/** A group of similar photos, the reason its keeper won, and the quality of each member by key. */
@Serializable
data class SimilarGroup(val group: SavedGroup, val reason: BestReason, val quality: Map<String, PhotoQuality>)

/** A finished scan with the time window it used. [skipped]: photos that could not be decoded or embedded. */
@Serializable
data class SimilarResult(val windowSeconds: Double, val groups: List<SimilarGroup>, val skipped: Int)

/**
 * Where an interrupted scan stops: the next time cluster. A resume needs the same window and the same library
 * ([libraryDigest]); iOS compares the asset IDs.
 */
@Serializable
data class SimilarCheckpoint(
    val windowSeconds: Double,
    val library: String,
    val cluster: Int,
    val groups: List<SimilarGroup>,
    val skipped: Int,
)

/** The embedding and quality of one decoded photo. */
class SimilarAnalysis(val embedding: FloatArray, val quality: PhotoQuality)

/** PRD §3.1: largest time cluster before the visual split (iOS `maxClusterSize`, DUP-11). */
internal const val MAX_CLUSTER = 60

/** Photos analyzed at the same time (iOS `maxConcurrentAnalyses`); each one holds a 512 px bitmap. */
internal const val MAX_PARALLEL_ANALYSES = 6

/** iOS: photos within this of the top score are a tie, which the keeper ladder breaks. */
internal const val BEST_TIE = 0.02f

internal fun isSimilar(cosine: Float) = cosine >= SIMILAR_COSINE

/**
 * Consecutive photos by date taken (then key) that are at most [windowMs] apart, in clusters of 2 or more, each cut
 * into chunks of [MAX_CLUSTER] (iOS `SimilarPhotosViewModel.swift:187-207`, `cappedClusters`).
 */
internal fun timeClusters(photos: List<MediaItem>, windowMs: Long): List<List<MediaItem>> {
    val clusters = ArrayList<List<MediaItem>>()
    var current = ArrayList<MediaItem>()
    fun close() {
        if (current.size >= 2) clusters += current.chunked(MAX_CLUSTER)
        current = ArrayList()
    }
    for (photo in photos.sortedWith(compareBy({ it.dateMs }, { it.key }))) {
        if (current.isNotEmpty() && photo.dateMs - current.last().dateMs > windowMs) close()
        current += photo
    }
    close()
    return clusters
}

/**
 * The keeper of [items] and why (iOS `selectBest`, PRD §3.1): 0.35 sharpness + 0.25 exposure + 0.20 resolution +
 * 0.10 favorite + 0.10 recency, each relative to the group. Photos within [BEST_TIE] of the top score go to the keeper
 * ladder. A photo with no [quality] scores 0.5 on sharpness and exposure.
 */
internal fun selectBest(items: List<MediaItem>, quality: Map<String, PhotoQuality>): Pair<MediaItem, BestReason> {
    if (items.size < 2) return items.first() to BestReason.BestOverall
    val maxPixels = maxOf(1L, items.maxOf { it.width.toLong() * it.height })
    val rank = items.sortedWith(compareBy({ it.dateMs }, { it.key })).withIndex().associate { (index, item) -> item.key to index }
    val sharpness = { item: MediaItem -> quality[item.key]?.sharpness ?: 0.5f }
    val exposure = { item: MediaItem -> quality[item.key]?.exposureScore ?: 0.5f }
    val resolution = { item: MediaItem -> (item.width.toLong() * item.height).toFloat() / maxPixels }
    val recency = { item: MediaItem -> rank.getValue(item.key).toFloat() / (items.size - 1) }
    val score = items.associate {
        it.key to 0.35f * sharpness(it) + 0.25f * exposure(it) + 0.20f * resolution(it) +
            0.10f * (if (it.isFavorite) 1f else 0f) + 0.10f * recency(it)
    }
    val top = score.values.max()
    val winner = KeeperLadder.best(items.filter { top - score.getValue(it.key) <= BEST_TIE })!!
    val others = items.filter { it.key != winner.key }
    if (winner.isFavorite && others.none { it.isFavorite }) return winner to BestReason.Favorite
    // The signal where the winner beat the rest by the most weighted margin, as iOS.
    fun margin(value: (MediaItem) -> Float) = value(winner) - others.maxOf(value)
    val (reason, lead) = listOf(
        BestReason.Sharpest to 0.35f * margin(sharpness),
        BestReason.BestExposed to 0.25f * margin(exposure),
        BestReason.HighestResolution to 0.20f * margin(resolution),
        BestReason.MostRecent to 0.10f * margin(recency),
    ).maxBy { it.second }
    return winner to if (lead > 0.01f) reason else BestReason.BestOverall
}

/**
 * The Similar Photos scan (PRD §3.1, iOS `SimilarPhotosViewModel.scan`): time clusters, then greedy visual groups
 * around an anchor inside each cluster at [SIMILAR_COSINE]. A checkpoint follows each cluster. [analyze] decodes one
 * photo; null = skipped.
 */
class SimilarScanner(private val analyze: suspend (MediaItem) -> SimilarAnalysis?) {
    suspend fun scan(run: ScanRun<SimilarCheckpoint>, windowSeconds: Double, photos: List<MediaItem>): SimilarResult {
        val library = libraryDigest(photos)
        val resume = run.resumeFrom?.takeIf { it.windowSeconds == windowSeconds && it.library == library }
        val clusters = timeClusters(photos, (windowSeconds * 1000).toLong())
        val total = clusters.sumOf { it.size }
        val groups = resume?.groups.orEmpty().toMutableList()
        var skipped = resume?.skipped ?: 0
        val first = resume?.cluster ?: 0
        var done = clusters.take(first).sumOf { it.size }
        for (index in first until clusters.size) {
            val cluster = clusters[index]
            val analyzed = analyzeAll(cluster)
            skipped += analyzed.count { it == null }
            val members = cluster.zip(analyzed).mapNotNull { (item, analysis) -> analysis?.let { item to it } }
            for (group in greedyGroups(members) { anchor, other -> isSimilar(cosineSimilarity(anchor.second.embedding, other.second.embedding)) }) {
                val items = group.map { it.first }
                val quality = group.associate { it.first.key to it.second.quality }
                val (best, reason) = selectBest(items, quality)
                groups += SimilarGroup(SavedGroup.of(MediaGroup("similar:${items.first().key}", items, best.key)), reason, quality)
            }
            done += cluster.size
            run.progress(done.toFloat() / total)
            run.checkpoint(SimilarCheckpoint(windowSeconds, library, index + 1, groups.toList(), skipped))
        }
        run.progress(1f)
        return SimilarResult(windowSeconds, groups, skipped)
    }

    /** Up to [MAX_PARALLEL_ANALYSES] at a time; the results keep the cluster order. */
    private suspend fun analyzeAll(cluster: List<MediaItem>): List<SimilarAnalysis?> = coroutineScope {
        val permits = Semaphore(MAX_PARALLEL_ANALYSES)
        cluster.map { item -> async { permits.withPermit { analyze(item) } } }.awaitAll()
    }

    companion object {
        /** The scanner on the app's engine and loader. Each bitmap is decoded once and recycled after use. */
        fun of(engine: AnalysisEngine, thumbnails: ThumbnailLoader) = SimilarScanner { item ->
            thumbnails.decodeForAnalysis(item, ANALYSIS_EDGE)?.let { bitmap ->
                try {
                    engine.embedding(bitmap)?.let { vector ->
                        val gray = grayBuffer(bitmap)
                        SimilarAnalysis(vector, PhotoQuality(laplacianVariance(gray.luma, gray.width, gray.height), exposure(gray.luma).meanLuminance))
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}
