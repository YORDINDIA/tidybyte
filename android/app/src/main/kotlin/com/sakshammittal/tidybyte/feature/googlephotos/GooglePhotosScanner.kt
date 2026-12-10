package com.sakshammittal.tidybyte.feature.googlephotos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.embed.NEAR_DUPLICATE_COSINE
import com.sakshammittal.tidybyte.core.analysis.embed.SIMILAR_COSINE
import com.sakshammittal.tidybyte.core.analysis.image.areaResize
import com.sakshammittal.tidybyte.core.analysis.image.averageHash
import com.sakshammittal.tidybyte.core.analysis.image.candidatePairs
import com.sakshammittal.tidybyte.core.analysis.image.cosineSimilarity
import com.sakshammittal.tidybyte.core.analysis.image.grayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.quality
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A group of similar photos. [itemIds] are best first: larger file, then newer. */
data class CloudGroup(val id: String, val itemIds: List<String>, val isExactDuplicate: Boolean)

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
 * The scan of PRD §8 step 7. Photos: an aHash prefilter (core `candidatePairs`), then the embedder on the candidate
 * photos only, with the SP8 cosines. Blurry uses the user's sensitivity. A download that fails is skipped, as on iOS.
 * An auth or network error stops the scan, so the screen can show it and offer a retry.
 */
class GooglePhotosScanner(private val backend: GooglePhotosBackend, private val analysis: AnalysisEngine) {
    /** [progress] gets a fraction from 0 to 1. [largeFileBytes] applies to videos only. */
    suspend fun scan(
        items: List<CloudItem>,
        blur: BlurSensitivity,
        largeFileBytes: Long,
        progress: (Float) -> Unit,
    ): CloudScanResult = coroutineScope {
        val total = maxOf(1, items.size * 2)
        val done = AtomicInteger(0)
        fun step() = progress(done.incrementAndGet().toFloat() / total)

        val sizeGate = Semaphore(SIZE_REQUESTS)
        val sizes = items.map { item ->
            async { sizeGate.withPermit { tolerant { backend.fileSize(item) } }.also { step() } }
        }.awaitAll()
        val sizeById: Map<String, Long?> = items.zip(sizes).associate { (item, size) -> item.id to size }

        val previewGate = Semaphore(PREVIEW_REQUESTS)
        val photos = items.filter { !it.isVideo }
        val analyzed = photos.map { item ->
            async {
                previewGate.withPermit {
                    tolerant { backend.preview(item) }?.let(::decode)?.let { bitmap ->
                        val gray = grayBuffer(bitmap)
                        val hash = averageHash(areaResize(gray.luma, gray.width, gray.height, 8, 8))
                        val blurry = quality(gray.luma, gray.width, gray.height, blur).isBlurry
                        bitmap.recycle()
                        Analyzed(item.id, hash, blurry)
                    }
                }.also { step() }
            }
        }.awaitAll().filterNotNull()

        val pairs = candidatePairs(analyzed.associate { it.id to it.hash })
        val candidates = pairs.flatMapTo(HashSet()) { listOf(it.first, it.second) }
        val vectors = photos.filter { it.id in candidates }.map { item ->
            async {
                previewGate.withPermit {
                    tolerant { backend.preview(item) }?.let(::decode)?.let { bitmap ->
                        analysis.embedding(bitmap).also { bitmap.recycle() }
                    }
                }?.let { item.id to it }
            }
        }.awaitAll().filterNotNull().toMap()

        val edges = pairs.mapNotNull { (a, b) ->
            val va = vectors[a] ?: return@mapNotNull null
            val vb = vectors[b] ?: return@mapNotNull null
            val cos = cosineSimilarity(va, vb)
            if (cos >= SIMILAR_COSINE) pairKey(a, b) to cos else null
        }.toMap()

        val byId = items.associateBy { it.id }
        val duplicates = mutableListOf<CloudGroup>()
        val similar = mutableListOf<CloudGroup>()
        for (members in components(edges)) {
            val group = members.sortedWith(
                compareByDescending<String> { sizeById[it] ?: 0L }.thenByDescending { byId.getValue(it).createTimeMs ?: 0L },
            )
            val first = byId.getValue(group.first())
            val sameSize = group.all { byId.getValue(it).width == first.width && byId.getValue(it).height == first.height }
            val exact = sameSize && group.indices.all { i ->
                (i + 1 until group.size).all { j -> (edges[pairKey(group[i], group[j])] ?: 0f) >= NEAR_DUPLICATE_COSINE }
            }
            val id = "g${duplicates.size + similar.size + 1}"
            (if (exact) duplicates else similar) += CloudGroup(id, group, exact)
        }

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

    private data class Analyzed(val id: String, val hash: Long, val blurry: Boolean)

    /** Connected components of the edges. Every node is in an edge, so every component has two or more members. */
    private fun components(edges: Map<String, Float>): List<List<String>> {
        val parent = HashMap<String, String>()
        fun find(x: String): String {
            var root = x
            while (parent.getOrDefault(root, root) != root) root = parent.getValue(root)
            return root
        }
        for (key in edges.keys) {
            val (a, b) = key.split(SEP)
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }
        return edges.keys.flatMap { it.split(SEP) }.toSet().groupBy { find(it) }.values.toList()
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
        private const val SEP = "\u0000"
        private val SCREEN_NAMES = listOf("screenshot", "screen shot", "screen_recording", "screenrecord", "screen recording")

        private fun pairKey(a: String, b: String): String = if (a < b) "$a$SEP$b" else "$b$SEP$a"

        /** Screenshots and screen recordings: a name rule, or a PNG with an aspect ratio of 1.7 to 2.4 (iOS rule). */
        fun isScreenshot(item: CloudItem): Boolean {
            val name = item.filename.lowercase()
            if (SCREEN_NAMES.any { name.contains(it) }) return true
            return item.mimeType == "image/png" && item.width > 0 && item.height > 0 &&
                maxOf(item.width, item.height).toDouble() / minOf(item.width, item.height) in 1.7..2.4
        }
    }
}
