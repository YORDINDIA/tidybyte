package com.sakshammittal.tidybyte.feature.googlephotos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.embed.NEAR_DUPLICATE_COSINE
import com.sakshammittal.tidybyte.core.analysis.embed.SIMILAR_COSINE
import com.sakshammittal.tidybyte.core.analysis.image.areaResize
import com.sakshammittal.tidybyte.core.analysis.image.averageHash
import com.sakshammittal.tidybyte.core.analysis.image.CandidatePairIndex
import com.sakshammittal.tidybyte.core.analysis.image.cosineSimilarity
import com.sakshammittal.tidybyte.core.analysis.image.grayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.hammingDistance
import com.sakshammittal.tidybyte.core.analysis.image.quality
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** A group of similar photos. [itemIds] are best first: larger file, then newer. */
data class CloudGroup(val itemIds: List<String>)

/**
 * The findings of one scan. [sizes] holds null for an unknown size. [recoverableBytes] is the size of every flagged
 * item plus every group member except its best one, each item counted once.
 */
data class CloudScanResult(
    val items: Map<String, CloudItem>,
    val sizes: Map<String, Long?>,
    val duplicateGroups: List<CloudGroup>,
    val similarGroups: List<CloudGroup>,
    val blurry: List<String>,
    val screenshots: List<String>,
    val largeVideos: List<String>,
) {
    fun recoverableBytes(hidden: Set<String> = emptySet()): Long {
        val ids = LinkedHashSet<String>()
        ids += blurry.filterNot { it in hidden }
        ids += screenshots.filterNot { it in hidden }
        ids += largeVideos.filterNot { it in hidden }
        ids += extraIds(duplicateGroups + similarGroups, hidden)
        return ids.sumOf { sizes[it] ?: 0L }
    }
}

/** The copies a user can drop from each group: every member that is not hidden, except the best one that is shown. */
fun extraIds(groups: List<CloudGroup>, hidden: Set<String>): List<String> =
    groups.flatMap { group -> group.itemIds.filterNot { it in hidden }.drop(1) }

/**
 * The scan of PRD §8 step 7. Each photo's preview is downloaded once and gives its aHash, blur score and embedding, as
 * on iOS. The aHash prefilter (core `CandidatePairIndex`) picks the pairs, and the SP8 cosines group them. Blurry uses the
 * user's sensitivity. A download that fails is skipped, as on iOS. An auth or network error stops the scan, so the
 * screen can show it and offer a retry. The decode and the image math run on [cpu], not on the caller's thread.
 */
class GooglePhotosScanner(
    private val backend: GooglePhotosBackend,
    private val analysis: AnalysisEngine,
    private val cpu: CoroutineDispatcher = Dispatchers.Default,
) {
    /** [progress] gets a fraction from 0 to 1. [largeFileBytes] applies to videos only. */
    suspend fun scan(
        items: List<CloudItem>,
        blur: BlurSensitivity,
        largeFileBytes: Long,
        progress: (Float) -> Unit,
    ): CloudScanResult = coroutineScope {
        val photos = items.filter { !it.isVideo }
        // One step per size request and one per photo preview. Progress is reported at most once per percent.
        val total = maxOf(1, items.size + photos.size)
        val done = AtomicInteger(0)
        fun step() {
            val d = done.incrementAndGet()
            if (d * 100 / total != (d - 1) * 100 / total) progress(d.toFloat() / total)
        }

        val sizeGate = Semaphore(SIZE_REQUESTS)
        val sizes = items.map { item ->
            async { sizeGate.withPermit { tolerant { backend.fileSize(item) } }.also { step() } }
        }.awaitAll()
        val sizeById: Map<String, Long?> = items.zip(sizes).associate { (item, size) -> item.id to size }

        val previewGate = Semaphore(PREVIEW_REQUESTS)
        val analyzed = photos.map { item ->
            async {
                previewGate.withPermit {
                    tolerant { backend.preview(item) }?.let { bytes ->
                        withContext(cpu) {
                            decode(bytes)?.let { bitmap ->
                                val gray = grayBuffer(bitmap)
                                val hash = averageHash(areaResize(gray.luma, gray.width, gray.height, 8, 8))
                                val blurry = quality(gray.luma, gray.width, gray.height, blur).isBlurry
                                val vector = analysis.embedding(bitmap)
                                bitmap.recycle()
                                Analyzed(item.id, hash, blurry, vector)
                            }
                        }
                    }
                }.also { step() }
            }
        }.awaitAll().filterNotNull()

        val byId = items.associateBy { it.id }
        // Up to one cosine per candidate pair: the grouping runs on [cpu] too, not on the caller's (main) thread.
        val (duplicates, similar) = withContext(cpu) { group(analyzed, byId, sizeById) }

        CloudScanResult(
            items = byId,
            sizes = sizeById,
            duplicateGroups = duplicates,
            similarGroups = similar,
            blurry = analyzed.filter { it.blurry }.map { it.id },
            screenshots = items.filter { isScreenshot(it) }.map { it.id },
            largeVideos = items.filter { it.isVideo && (sizeById[it.id] ?: 0L) >= largeFileBytes }.map { it.id },
        )
    }

    private class Analyzed(val id: String, val hash: Long, val blurry: Boolean, val vector: FloatArray?)

    /** Duplicate and similar groups of the analyzed photos, best first in each group. */
    private suspend fun group(
        analyzed: List<Analyzed>,
        byId: Map<String, CloudItem>,
        sizeById: Map<String, Long?>,
    ): Pair<List<CloudGroup>, List<CloudGroup>> {
        // Anchor by anchor through the aHash index, so only one anchor's neighbours are held at a time, never every pair.
        val hashes = analyzed.associate { it.id to it.hash }
        val vectors = analyzed.mapNotNull { a -> a.vector?.let { a.id to it } }.toMap()
        val candidates = CandidatePairIndex(hashes, AHASH_MAX_DISTANCE)
        val parent = LinkedHashMap<String, String>()
        fun find(x: String): String {
            var root = x
            while (parent.getOrDefault(root, root) != root) root = parent.getValue(root)
            var node = x
            while (node != root) node = parent.put(node, root)!!
            return root
        }
        val context = currentCoroutineContext()
        for ((i, a) in candidates.keys.withIndex()) {
            context.ensureActive()
            val va = vectors[a] ?: continue
            for (b in candidates.later(i, context::ensureActive) { it !in vectors }) {
                if (cosineSimilarity(va, vectors.getValue(b)) >= SIMILAR_COSINE) {
                    parent.putIfAbsent(a, a)
                    parent.putIfAbsent(b, b)
                    val ra = find(a)
                    val rb = find(b)
                    if (ra != rb) parent[ra] = rb
                }
            }
        }
        // Only keys in an edge have an entry, so every component has two or more members.
        val components = parent.keys.toList().groupBy { find(it) }.values

        val duplicates = mutableListOf<CloudGroup>()
        val similar = mutableListOf<CloudGroup>()
        for (members in components) {
            context.ensureActive()
            val group = members.sortedWith(
                compareByDescending<String> { sizeById[it] ?: 0L }.thenByDescending { byId.getValue(it).createTimeMs ?: 0L },
            )
            val first = byId.getValue(group.first())
            val sameSize = group.all { byId.getValue(it).width == first.width && byId.getValue(it).height == first.height }
            // Every pair must be an aHash candidate and a near duplicate, as when each pair was kept as an edge.
            fun near(a: String, b: String) = hammingDistance(hashes.getValue(a), hashes.getValue(b)) <= AHASH_MAX_DISTANCE &&
                cosineSimilarity(vectors.getValue(a), vectors.getValue(b)) >= NEAR_DUPLICATE_COSINE
            val exact = sameSize && group.indices.all { i -> (i + 1 until group.size).all { j -> near(group[i], group[j]) } }
            (if (exact) duplicates else similar) += CloudGroup(group)
        }
        return duplicates to similar
    }

    /** Returns null on any error except an auth or network error, which stops the scan. */
    private suspend fun <T> tolerant(block: suspend () -> T?): T? = try {
        block()
    } catch (e: GooglePhotosError.Unauthorized) {
        throw e
    } catch (e: GooglePhotosError.NoNetwork) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun decode(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    companion object {
        private const val SIZE_REQUESTS = 6
        private const val PREVIEW_REQUESTS = 4
        /** The aHash prefilter bound, as for local duplicates (iOS `DuplicateDetectionService.swift:83`). */
        private const val AHASH_MAX_DISTANCE = 12
        private val SCREEN_NAMES = listOf("screenshot", "screen shot", "screen_recording", "screenrecord", "screen recording")

        /** Screenshots and screen recordings: a name rule, or a PNG with an aspect ratio of 1.7 to 2.4 (iOS rule). */
        fun isScreenshot(item: CloudItem): Boolean {
            val name = item.filename.lowercase()
            if (SCREEN_NAMES.any { name.contains(it) }) return true
            // iPhone screen recordings (iOS `isScreenRecordingFilename`).
            if (name.startsWith("rpreplay_final") && name.endsWith(".mp4")) return true
            return item.mimeType == "image/png" && item.width > 0 && item.height > 0 &&
                maxOf(item.width, item.height).toDouble() / minOf(item.width, item.height) in 1.7..2.4
        }
    }
}
