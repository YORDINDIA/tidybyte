package com.sakshammittal.tidybyte.core.analysis.image

import kotlin.math.sqrt

/**
 * aHash of an 8x8 luminance grid (64 values 0-255, row-major). Bit i is set when cell i is at or above the
 * integer mean. iOS `VisualPreFilter.hash64` parity: a uniform grid is all ones, so 0 is the "no hash" sentinel.
 */
fun averageHash(grid8x8: IntArray): Long {
    if (grid8x8.isEmpty()) return 0L
    val cells = grid8x8.take(64)
    val mean = grid8x8.sumOf { it.toLong() } / grid8x8.size
    var hash = 0L
    cells.forEachIndexed { i, cell -> if (cell >= mean) hash = hash or (1L shl i) }
    return hash
}

/** dHash of a 9x8 luminance grid (8 rows of 9, row-major). Bit `row * 8 + col` is set when a cell is brighter than its right neighbour. */
fun differenceHash(grid9x8: IntArray): Long {
    require(grid9x8.size == 72) { "dHash needs 72 cells, got ${grid9x8.size}" }
    var hash = 0L
    for (row in 0 until 8) {
        for (col in 0 until 8) {
            if (grid9x8[row * 9 + col] > grid9x8[row * 9 + col + 1]) hash = hash or (1L shl (row * 8 + col))
        }
    }
    return hash
}

/** SP8: two dHashes match when their Hamming distance is at or below this (burst rule 3, PRD §1.3). */
const val DHASH_MAX_DISTANCE = 10

fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

/**
 * Indexed aHash candidate lookup. Keeps only the index and one anchor's neighbours in memory,
 * not all O(n²) pairs. Each lookup returns later keys in the same order as [keys].
 */
internal class CandidatePairIndex(hashes: Map<String, Long>, private val maxDistance: Int = 12) {
    val keys = hashes.keys.sorted()
    private val values = LongArray(keys.size) { hashes.getValue(keys[it]) }
    // Pigeonhole: each matching pair shares a chunk within maxDistance / 8 bits.
    private val near = Array(256) { v ->
        (0 until 256).filter { Integer.bitCount(it xor v) <= maxDistance / 8 }.toIntArray()
    }
    private val buckets = Array(8) { Array(256) { ArrayList<Int>() } }
    private val sentinels = ArrayList<Int>()
    // Positions are visited once per lookup even when many chunks match. This index is scan-local.
    private val seen = IntArray(keys.size)
    private var lookup = 0

    init {
        values.forEachIndexed { i, hash ->
            if (hash == 0L) sentinels += i
            else for (c in 0 until 8) buckets[c][chunk(hash, c)] += i
        }
    }

    fun later(
        anchor: Int,
        checkCancelled: () -> Unit = {},
        excluded: (String) -> Boolean = { false },
    ): List<String> {
        val hash = values[anchor]
        val suffix = keys.size - anchor - 1
        if (suffix == 0) return emptyList()
        val matches = ArrayList<Int>()
        var steps = 0
        fun add(j: Int) {
            if (steps++ % 256 == 0) checkCancelled()
            val other = values[j]
            if (!excluded(keys[j]) && (hash == 0L || other == 0L || hammingDistance(hash, other) <= maxDistance)) {
                matches += j
            }
        }
        if (hash == 0L) {
            // An uninformative hash pairs with every other hash.
            for (j in anchor + 1 until keys.size) add(j)
        } else {
            // If buckets are dense, walk the suffix once instead of revisiting the same candidates.
            var postings = sentinels.size.toLong()
            for (c in 0 until 8) {
                for (v in near[chunk(hash, c)]) postings += buckets[c][v].size
            }
            if (postings >= suffix) {
                for (j in anchor + 1 until keys.size) add(j)
            } else {
                if (lookup == Int.MAX_VALUE) {
                    seen.fill(0)
                    lookup = 0
                }
                val stamp = ++lookup
                fun visit(indices: List<Int>) {
                    val start = indices.binarySearch(anchor + 1).let { if (it >= 0) it else -it - 1 }
                    for (offset in start until indices.size) {
                        if (steps++ % 256 == 0) checkCancelled()
                        val j = indices[offset]
                        if (seen[j] != stamp) {
                            seen[j] = stamp
                            add(j)
                        }
                    }
                }
                for (c in 0 until 8) {
                    for (v in near[chunk(hash, c)]) visit(buckets[c][v])
                }
                visit(sentinels)
                matches.sort()
            }
        }
        return matches.map { keys[it] }
    }
}

/**
 * Every pair of keys whose aHashes are within [maxDistance] bits, each pair ordered (smaller key first).
 * Materializes the full set for the cloud scanner; use [CandidatePairIndex] for anchor-by-anchor matching.
 * A 0 hash carries no information, so it pairs with every other key (iOS `candidatePairs`).
 */
fun candidatePairs(hashes: Map<String, Long>, maxDistance: Int = 12): Set<Pair<String, String>> {
    val keys = hashes.keys.sorted()
    val values = LongArray(keys.size) { hashes.getValue(keys[it]) }
    // Pigeonhole: hashes within maxDistance bits share at least one 8-bit chunk within maxDistance / 8 bits.
    val radius = maxDistance / 8
    val near = Array(256) { v -> (0 until 256).filter { Integer.bitCount(it xor v) <= radius }.toIntArray() }
    val buckets = Array(8) { HashMap<Int, MutableList<Int>>() }
    val sentinels = ArrayList<Int>()
    values.forEachIndexed { i, hash ->
        if (hash == 0L) sentinels += i
        for (c in 0 until 8) buckets[c].getOrPut(chunk(hash, c)) { ArrayList() } += i
    }
    val pairs = HashSet<Pair<String, String>>()
    for (i in keys.indices) {
        val hash = values[i]
        if (hash == 0L) {
            for (j in i + 1 until keys.size) pairs += keys[i] to keys[j]
            continue
        }
        for (c in 0 until 8) {
            for (v in near[chunk(hash, c)]) {
                for (j in buckets[c][v].orEmpty()) {
                    if (j > i && hammingDistance(hash, values[j]) <= maxDistance) pairs += keys[i] to keys[j]
                }
            }
        }
        for (j in sentinels) if (j > i) pairs += keys[i] to keys[j]
    }
    return pairs
}

/** Cosine similarity in [-1, 1]. For L2-normalised embeddings this is the dot product. A zero vector gives 0. */
fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
    require(a.size == b.size) { "Vector sizes differ: ${a.size} and ${b.size}" }
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
        dot += a[i] * b[i]
        normA += a[i] * a[i]
        normB += b[i] * b[i]
    }
    if (normA == 0.0 || normB == 0.0) return 0f
    return (dot / (sqrt(normA) * sqrt(normB))).toFloat()
}

private fun chunk(hash: Long, index: Int): Int = ((hash ushr (8 * index)) and 0xFF).toInt()
