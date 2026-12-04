package com.sakshammittal.tidybyte.core.analysis

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.embed.DHASH_MAX_DISTANCE
import com.sakshammittal.tidybyte.core.analysis.embed.LiteRtEmbedder
import com.sakshammittal.tidybyte.core.analysis.embed.NEAR_DUPLICATE_COSINE
import com.sakshammittal.tidybyte.core.analysis.embed.SIMILAR_COSINE
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.image.cosineSimilarity
import com.sakshammittal.tidybyte.core.analysis.image.differenceHash
import com.sakshammittal.tidybyte.core.analysis.image.hammingDistance
import com.sakshammittal.tidybyte.core.analysis.image.luminanceGrid
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import com.sakshammittal.tidybyte.spike.Row
import com.sakshammittal.tidybyte.spike.Spike
import com.sakshammittal.tidybyte.spike.query
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AND-49: the SP8 separation, recomputed through the app's own path (`LruThumbnailLoader.decodeForAnalysis`,
 * `LiteRtEmbedder`, `luminanceGrid`) on the `seed.py` sets. Prints min / median / max per pair class to logcat tag
 * SPIKE. Skips on a device without the fixtures.
 */
@RunWith(AndroidJUnit4::class)
class EmbedderCalibrationTest {
    private class Img(val name: String, val group: String, val kind: String, val embedding: FloatArray, val dHash: Long)

    private class Scored(val cls: String, val names: String, val cosine: Float, val hamming: Int)

    @Test
    fun separation() = runBlocking {
        Spike.grantMediaRead()
        val loader = LruThumbnailLoader(Spike.ctx)
        val embedder = LiteRtEmbedder.open(Spike.ctx)
        try {
            suspend fun load(path: String, key: (String) -> Pair<String, String>): List<Img> {
                val rows = query(Spike.images, "relative_path=?", arrayOf(path))
                assumeTrue("seed.py set missing: $path", rows.isNotEmpty())
                return rows.map { row ->
                    val bitmap = checkNotNull(loader.decodeForAnalysis(item(row), ANALYSIS_EDGE)) { "decode failed: ${row.name}" }
                    val embedding = checkNotNull(embedder.embed(bitmap)) { "embed failed: ${row.name}" }
                    val (group, kind) = key(row.name)
                    Img(row.name, group, kind, embedding, differenceHash(luminanceGrid(bitmap, 9, 8)))
                }
            }
            val images = load("Pictures/TBSeed/NearDuplicates/") { n -> n.split('_')[1] to KIND[n.split('_')[1].toInt() % 4] } +
                load("Pictures/TBSeed/Distinct/") { n -> n to n.split('_')[1] } +
                load("Pictures/TBSeed/Duplicates/") { n -> "dup" + n.split('_')[1] to "dup" } +
                load("DCIM/TBSeed/BurstsPixel/") { n -> (if ("BURST" in n) "burstB" else "burstA") to "burst" } +
                load("DCIM/TBSeed/BurstsSamsung/") { "burstS" to "burst" }
            Spike.log("AND49 images=${images.size}")

            val pairs = ArrayList<Scored>()
            for (i in images.indices) for (j in i + 1 until images.size) {
                val a = images[i]
                val b = images[j]
                val cls = when {
                    a.kind == "dup" || b.kind == "dup" -> if (a.group == b.group) "exact" else continue
                    a.kind == "burst" || b.kind == "burst" -> if (a.group == b.group) "burst" else continue
                    a.group == b.group -> "near"
                    // Near-duplicate variants of one base count once, through their "orig".
                    !isBase(a) || !isBase(b) -> continue
                    a.kind == b.kind -> "hardNegative"
                    else -> "distinct"
                }
                pairs += Scored(cls, "${a.name}~${b.name}", cosineSimilarity(a.embedding, b.embedding), hammingDistance(a.dHash, b.dHash))
            }
            val byClass = pairs.groupBy { it.cls }
            for ((cls, list) in byClass) {
                Spike.log("AND49 cosine $cls n=${list.size} ${stats(list.map { it.cosine.toDouble() })}")
                Spike.log("AND49 dHash $cls n=${list.size} ${stats(list.map { it.hamming.toDouble() })}")
            }
            val negatives = byClass["hardNegative"].orEmpty() + byClass["distinct"].orEmpty()
            val near = byClass.getValue("near")
            val nearNoCrop = near.filter { "_crop." !in it.names }
            val bursts = byClass["burst"].orEmpty()
            Spike.log(
                "AND49 cos>=$NEAR_DUPLICATE_COSINE nearNoCrop=${nearNoCrop.count { it.cosine >= NEAR_DUPLICATE_COSINE }}/${nearNoCrop.size} " +
                    "near=${near.count { it.cosine >= NEAR_DUPLICATE_COSINE }}/${near.size} " +
                    "falsePos=${negatives.count { it.cosine >= NEAR_DUPLICATE_COSINE }}/${negatives.size}",
            )
            Spike.log(
                "AND49 cos>=$SIMILAR_COSINE burst=${bursts.count { it.cosine >= SIMILAR_COSINE }}/${bursts.size} " +
                    "near=${near.count { it.cosine >= SIMILAR_COSINE }}/${near.size} " +
                    "falsePos=${negatives.count { it.cosine >= SIMILAR_COSINE }}/${negatives.size}",
            )
            Spike.log(
                "AND49 dHash<=$DHASH_MAX_DISTANCE burst=${bursts.count { it.hamming <= DHASH_MAX_DISTANCE }}/${bursts.size} " +
                    "nearNoCrop=${nearNoCrop.count { it.hamming <= DHASH_MAX_DISTANCE }}/${nearNoCrop.size} " +
                    "falsePos=${negatives.count { it.hamming <= DHASH_MAX_DISTANCE }}/${negatives.size}",
            )
            near.sortedBy { it.cosine }.take(3).forEach { Spike.log("AND49 low near ${it.names} cos=${it.cosine}") }
            negatives.sortedByDescending { it.cosine }.take(3).forEach { Spike.log("AND49 high negative ${it.names} cos=${it.cosine}") }

            assertTrue("exact duplicates must score ~1.0", byClass.getValue("exact").minOf { it.cosine } > 0.999f)
            assertTrue("a negative pair reaches the near-duplicate threshold", negatives.maxOf { it.cosine } < NEAR_DUPLICATE_COSINE)
        } finally {
            embedder.close()
        }
    }

    private fun isBase(i: Img) = !i.name.startsWith("near_") || i.name.endsWith("_orig.jpg")

    /** Only `uri` matters to the decode: the spike rows come from the `external` images collection. */
    private fun item(row: Row) = MediaItem(
        id = row.id, volume = "external", displayName = row.name, relativePath = row.path, bucketId = 0, bucketName = "",
        mimeType = "image/jpeg", sizeBytes = 0, dateTakenMs = null, dateModifiedMs = 0, width = 0, height = 0,
        orientation = 0, durationMs = 0, isFavorite = false, generationModified = 0,
    )

    private fun stats(values: List<Double>): String {
        val sorted = values.sorted()
        return "min=${"%.4f".format(sorted.first())} median=${"%.4f".format(sorted[sorted.size / 2])} max=${"%.4f".format(sorted.last())}"
    }

    private companion object {
        val KIND = listOf("landscape", "stilllife", "city", "texture")
    }
}
