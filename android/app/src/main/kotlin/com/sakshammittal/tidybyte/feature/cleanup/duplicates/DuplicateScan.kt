package com.sakshammittal.tidybyte.feature.cleanup.duplicates

import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.embed.NEAR_DUPLICATE_COSINE
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.image.CandidatePairIndex
import com.sakshammittal.tidybyte.core.analysis.image.averageHash
import com.sakshammittal.tidybyte.core.analysis.image.cosineSimilarity
import com.sakshammittal.tidybyte.core.analysis.image.luminanceGrid
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.feature.cleanup.common.KeeperLadder
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.libraryDigest
import com.sakshammittal.tidybyte.feature.cleanup.common.live
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

/** iOS `DuplicateScanType`. */
@Serializable
enum class DuplicateScanType(@param:StringRes val label: Int, @param:StringRes val description: Int) {
    Exact(R.string.exact, R.string.identical_local_files_matched_byte_for_byte),
    Visual(R.string.visual, R.string.similar_looking_shots_matched_by_appearance),
    All(R.string.all, R.string.runs_both_exact_and_visual_matching),
}

/** A finished duplicate scan. [skipped]: items that could not be read, decoded or (for Visual) embedded. */
@Serializable
data class DuplicateResult(
    val type: DuplicateScanType,
    val exact: List<SavedGroup>,
    val visual: List<SavedGroup>,
    val skipped: Int,
)

/**
 * Where an interrupted scan stops. [library] is [libraryDigest] of the items at the start: a resume needs the same
 * library, so any add, delete or edit since then expires the checkpoint (iOS compares the asset IDs).
 */
@Serializable
data class DuplicateCheckpoint(
    val type: DuplicateScanType,
    val library: String,
    val exact: ExactProgress? = null,
    val visual: VisualProgress? = null,
)

/** [next] candidates are hashed; [hashes] maps a SHA-256 to its keys; [skipped] could not be read. */
@Serializable
data class ExactProgress(val next: Int, val hashes: Map<String, List<String>>, val skipped: List<String>)

/**
 * [hashed] photos have an aHash (a failed decode has none); anchors before [anchor] are done; [groups] holds keys.
 * [unembedded] photos needed an embedding and got none (no embedder, or a failed run): they count as skipped.
 */
@Serializable
data class VisualProgress(
    val hashed: Int,
    val hashes: Map<String, Long>,
    val anchor: Int,
    val groups: List<List<String>>,
    val unembedded: List<String> = emptyList(),
)

/** aHash prefilter bound (iOS `DuplicateDetectionService.swift:83`). */
internal const val AHASH_MAX_DISTANCE = 12

/** The image edge for the aHash (iOS hashes a 300 px image). */
internal const val HASH_EDGE = 300

private const val EXACT_CHECKPOINT_EVERY = 10

/** Photos decoded for the aHash at once, as Smart Categories does. */
private const val AHASH_PARALLEL = 4
private const val EMBEDDING_CACHE = 256

/** SP8: the embedder confirms a visual duplicate at this cosine or above. */
internal fun isNearDuplicate(cosine: Float) = cosine >= NEAR_DUPLICATE_COSINE

/**
 * The exact-match candidates in hash order (iOS `exactHashCandidates`, PRD §3.1): items that share width, height, MIME
 * type and `SIZE` with another item. A bucket with an unknown size (0) stays whole, so it is hashed, not dropped.
 */
internal fun exactCandidates(items: List<MediaItem>): List<MediaItem> =
    items.groupBy { Triple(it.width, it.height, it.mimeType) }.values
        .flatMap { bucket -> if (bucket.any { it.sizeBytes <= 0 }) listOf(bucket) else bucket.groupBy { it.sizeBytes }.values }
        .filter { it.size > 1 }
        .map { bucket -> bucket.sortedBy { it.key } }
        .sortedBy { it.first().key }
        .flatten()

/**
 * The duplicate scan (iOS `DuplicateDetectionService`). [sha256], [aHash] and [embedding] return null when the item
 * cannot be read; such an item joins no group. Exact covers photos and videos; Visual covers photos only. All runs
 * both, each with half of the progress, and drops visual groups that repeat an exact group (DUP-07).
 */
class DuplicateScanner(
    private val sha256: suspend (MediaItem) -> String?,
    private val aHash: suspend (MediaItem) -> Long?,
    private val embedding: suspend (MediaItem) -> FloatArray?,
) {
    suspend fun scan(run: ScanRun<DuplicateCheckpoint>, type: DuplicateScanType, items: List<MediaItem>): DuplicateResult {
        val library = libraryDigest(items)
        val resume = run.resumeFrom?.takeIf { it.type == type && it.library == library }
        val byKey = items.associateBy { it.key }
        var exactProgress: ExactProgress? = null
        var exact = emptyList<MediaGroup>()
        if (type != DuplicateScanType.Visual) {
            val scale = if (type == DuplicateScanType.All) 0.5f else 1f
            exactProgress = exact(run, items, resume?.exact, scale) { DuplicateCheckpoint(type, library, exact = it) }
            exact = exactProgress.hashes.mapNotNull { (hash, keys) -> group("exact:$hash", keys.mapNotNull(byKey::get)) }
        }
        var visual = emptyList<MediaGroup>()
        var failed = emptyList<String>()
        if (type != DuplicateScanType.Exact) {
            val start = if (type == DuplicateScanType.All) 0.5f else 0f
            val scale = 1f - start
            val done = exactProgress
            val photos = items.filter { !it.isVideo }.sortedBy { it.key }
            val progress = visual(run, photos, resume?.visual, start, scale) { DuplicateCheckpoint(type, library, done, it) }
            visual = progress.groups.mapNotNull { keys -> group("visual:${keys.first()}", keys.mapNotNull(byKey::get)) }
            failed = photos.filter { it.key !in progress.hashes }.map { it.key } + progress.unembedded
            // DUP-07: exact groups win; a visual group keeps only the photos no exact group claimed.
            visual = visual.live(emptySet(), exact.flatMapTo(HashSet()) { it.keys })
        }
        run.progress(1f)
        val skipped = (exactProgress?.skipped.orEmpty() + failed).toSet().size
        return DuplicateResult(type, exact.map(SavedGroup::of), visual.map(SavedGroup::of), skipped)
    }

    private suspend fun exact(
        run: ScanRun<DuplicateCheckpoint>,
        items: List<MediaItem>,
        resume: ExactProgress?,
        scale: Float,
        checkpoint: (ExactProgress) -> DuplicateCheckpoint,
    ): ExactProgress {
        val candidates = exactCandidates(items)
        val hashes = LinkedHashMap<String, MutableList<String>>()
        resume?.hashes?.forEach { (hash, keys) -> hashes[hash] = keys.toMutableList() }
        val skipped = resume?.skipped.orEmpty().toMutableList()
        fun snapshot(next: Int) = ExactProgress(next, hashes.mapValues { it.value.toList() }, skipped.toList())
        run.progress(0.1f * scale)
        for (i in (resume?.next ?: 0) until candidates.size) {
            val item = candidates[i]
            val hash = sha256(item)
            if (hash == null) skipped += item.key else hashes.getOrPut(hash) { ArrayList() } += item.key
            run.progress(scale * (0.1f + 0.9f * (i + 1) / candidates.size))
            if ((i + 1) % EXACT_CHECKPOINT_EVERY == 0) run.checkpoint(checkpoint(snapshot(i + 1)))
        }
        return snapshot(candidates.size).also { run.checkpoint(checkpoint(it)) }
    }

    private suspend fun visual(
        run: ScanRun<DuplicateCheckpoint>,
        photos: List<MediaItem>,
        resume: VisualProgress?,
        start: Float,
        scale: Float,
        checkpoint: (VisualProgress) -> DuplicateCheckpoint,
    ): VisualProgress {
        // iOS: a checkpoint every max(total / 100, 100) items; each one copies the hash map.
        val every = maxOf(photos.size / 100, 100)
        val hashes = LinkedHashMap(resume?.hashes.orEmpty())
        val hashed = resume?.hashed ?: 0
        val gate = Semaphore(AHASH_PARALLEL)
        for (chunk in hashed until photos.size step every) {
            val end = minOf(chunk + every, photos.size)
            // Up to AHASH_PARALLEL photos decode at once. The results are applied in photo order below, so the progress
            // and the checkpoints are the same as one photo at a time.
            val chunkHashes = coroutineScope { (chunk until end).map { i -> async { gate.withPermit { aHash(photos[i]) } } }.awaitAll() }
            for (i in chunk until end) {
                chunkHashes[i - chunk]?.let { hashes[photos[i].key] = it }
                run.progress(start + scale * 0.9f * (i + 1) / photos.size)
                if ((i + 1) % every == 0) run.checkpoint(checkpoint(VisualProgress(i + 1, HashMap(hashes), 0, emptyList())))
            }
        }
        // Greedy groups around an anchor: each later neighbour that the embedder confirms joins the anchor's group.
        val candidates = CandidatePairIndex(hashes, AHASH_MAX_DISTANCE)
        // Keep persisted anchor offsets tied to photo order, not the candidate index's order.
        val anchors = photos.map { it.key }.filter { it in hashes }
        val context = currentCoroutineContext()
        val byKey = photos.associateBy { it.key }
        val groups = resume?.groups.orEmpty().toMutableList()
        val visited = groups.flatten().toHashSet()
        // Photos with a candidate but no embedding: no visual group can include them, so the result says so.
        val unembedded = LinkedHashSet(resume?.unembedded.orEmpty())
        val cache = object : LinkedHashMap<String, FloatArray?>(EMBEDDING_CACHE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray?>) = size > EMBEDDING_CACHE
        }
        suspend fun vector(key: String): FloatArray? =
            if (cache.containsKey(key)) cache[key] else embedding(byKey.getValue(key)).also {
                cache[key] = it
                if (it == null) unembedded += key else unembedded -= key
            }
        for (a in (resume?.anchor ?: 0) until anchors.size) {
            context.ensureActive()
            val anchor = anchors[a]
            if (anchor !in visited) {
                val neighbours = candidates.later(candidates.keys.binarySearch(anchor), context::ensureActive) {
                    it in visited || it !in byKey
                }
                if (neighbours.isNotEmpty()) vector(anchor)?.let { base ->
                    val members = mutableListOf(anchor)
                    for (key in neighbours) {
                        context.ensureActive()
                        val other = vector(key) ?: continue
                        if (isNearDuplicate(cosineSimilarity(base, other))) members += key
                    }
                    if (members.size >= 2) {
                        visited += members
                        groups += members.toList()
                    }
                }
            }
            run.progress(start + scale * (0.9f + 0.1f * (a + 1) / anchors.size))
            if ((a + 1) % every == 0) {
                run.checkpoint(checkpoint(VisualProgress(photos.size, HashMap(hashes), a + 1, groups.toList(), unembedded.toList())))
            }
        }
        return VisualProgress(photos.size, hashes, anchors.size, groups, unembedded.toList())
    }

    private fun group(id: String, items: List<MediaItem>): MediaGroup? =
        if (items.size < 2) null else MediaGroup(id, items.sortedBy { it.key }, KeeperLadder.best(items)!!.key)

    companion object {
        /** The scanner on the app's engine and loader. Bitmaps are decoded per call and recycled after use. */
        fun of(engine: AnalysisEngine, thumbnails: ThumbnailLoader) = DuplicateScanner(
            sha256 = engine::sha256,
            aHash = { item ->
                thumbnails.decodeForAnalysis(item, HASH_EDGE)?.let { bitmap ->
                    try {
                        averageHash(luminanceGrid(bitmap, 8))
                    } finally {
                        bitmap.recycle()
                    }
                }
            },
            embedding = { item ->
                thumbnails.decodeForAnalysis(item, ANALYSIS_EDGE)?.let { bitmap ->
                    try {
                        engine.embedding(bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                }
            },
        )
    }
}
