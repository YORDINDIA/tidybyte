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

fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

/**
 * Every pair of keys whose aHashes are within [maxDistance] bits, each pair ordered (smaller key first).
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
