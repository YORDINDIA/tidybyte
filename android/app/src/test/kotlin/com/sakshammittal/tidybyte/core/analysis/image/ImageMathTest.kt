package com.sakshammittal.tidybyte.core.analysis.image

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageMathTest {
    @Test
    fun averageHashKnownVectors() {
        // Mean of 0..63 is 31 (integer division); cells 31..63 are at or above it.
        assertEquals(-1L shl 31, averageHash(IntArray(64) { it }))
        // A uniform grid is all ones (iOS hash64).
        assertEquals(-1L, averageHash(IntArray(64) { 128 }))
        assertThrows(IllegalArgumentException::class.java) { averageHash(IntArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { averageHash(IntArray(65)) }
        // One bright cell: only bit 5 is at or above the mean.
        assertEquals(1L shl 5, averageHash(IntArray(64) { if (it == 5) 255 else 0 }))
    }

    @Test
    fun differenceHashKnownVectors() {
        assertEquals(-1L, differenceHash(IntArray(72) { 100 - it % 9 }))
        assertEquals(0L, differenceHash(IntArray(72) { it % 9 }))
        // Row 2, column 3 is brighter than its right neighbour: bit 2 * 8 + 3.
        assertEquals(1L shl 19, differenceHash(IntArray(72) { if (it == 2 * 9 + 3) 1 else 0 }))
        assertThrows(IllegalArgumentException::class.java) { differenceHash(IntArray(64)) }
    }

    @Test
    fun hammingKnownVectors() {
        assertEquals(0, hammingDistance(42L, 42L))
        assertEquals(64, hammingDistance(0L, -1L))
        assertEquals(2, hammingDistance(0b1011L, 0b0001L))
        assertEquals(1, hammingDistance(Long.MIN_VALUE, 0L))
    }

    @Test
    fun cosineKnownVectors() {
        assertEquals(0f, cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
        assertEquals(1f, cosineSimilarity(floatArrayOf(1f, 2f, 3f), floatArrayOf(2f, 4f, 6f)), 1e-6f)
        assertEquals(-1f, cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(-1f, 0f)), 1e-6f)
        assertEquals(0.6f, cosineSimilarity(floatArrayOf(0.6f, 0.8f), floatArrayOf(1f, 0f)), 1e-6f)
        assertEquals(0f, cosineSimilarity(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)), 0f)
        assertThrows(IllegalArgumentException::class.java) { cosineSimilarity(floatArrayOf(1f), floatArrayOf(1f, 2f)) }
    }

    /** Every pair within [maxDistance] bits, each ordered (smaller key first), from the per-anchor lookups. */
    private fun indexPairs(hashes: Map<String, Long>, maxDistance: Int = 12): Set<Pair<String, String>> {
        val index = CandidatePairIndex(hashes, maxDistance)
        return index.keys.indices.flatMapTo(HashSet()) { i -> index.later(i).map { index.keys[i] to it } }
    }

    @Test
    fun candidatePairsEqualBruteForce() {
        val random = Random(7)
        val seeds = List(6) { random.nextLong() }
        // Clusters around a few seeds, so many pairs fall near the 12-bit bound.
        val hashes = (0 until 300).associate { i ->
            var hash = seeds[i % seeds.size]
            repeat(random.nextInt(0, 10)) { hash = hash xor (1L shl random.nextInt(64)) }
            "k%03d".format(i) to hash
        }
        val expected = hashes.keys.sorted().let { keys ->
            keys.indices.flatMap { i ->
                (i + 1 until keys.size).filter { j ->
                    hammingDistance(hashes.getValue(keys[i]), hashes.getValue(keys[j])) <= 12
                }.map { j -> keys[i] to keys[j] }
            }.toSet()
        }
        assertTrue(expected.size > 1000)
        assertEquals(expected, indexPairs(hashes))
    }

    /** The brightest of 64 cells is always at or above the integer mean, so no grid hashes to 0. */
    @Test
    fun averageHashIsNeverZero() {
        val random = Random(3)
        repeat(2_000) {
            val grid = IntArray(64) { random.nextInt(0, 256) }
            if (random.nextBoolean()) grid.fill(random.nextInt(0, 256), 0, random.nextInt(0, 64))
            assertTrue(averageHash(grid) != 0L)
        }
        assertTrue(averageHash(IntArray(64)) != 0L)
    }

    @Test
    fun aZeroHashIsAnOrdinaryHash() {
        val hashes = mapOf("b" to 0L, "a" to -1L, "c" to 0x0F0FL)
        assertEquals(setOf("b" to "c"), indexPairs(hashes))
        assertEquals(emptySet<Pair<String, String>>(), indexPairs(mapOf("a" to 0L)))
    }

    @Test
    fun perAnchorLookupsAreOrderedUniqueAndMatchBruteForce() {
        val random = java.util.Random(17)
        val hashes = (0..1999).associate { i ->
            "photo-$i" to when {
                i % 11 == 0 -> 0L
                i % 5 == 0 -> 0x1234567890ABCDEFL xor (1L shl (i % 64))
                else -> random.nextLong() or 1L
            }
        }
        val excluded: (String) -> Boolean = { it.endsWith("1") }
        val index = CandidatePairIndex(hashes)
        for ((i, key) in index.keys.withIndex()) {
            val hash = hashes.getValue(key)
            val expected = index.keys.drop(i + 1).filter { other ->
                val otherHash = hashes.getValue(other)
                !excluded(other) && hammingDistance(hash, otherHash) <= 12
            }
            assertEquals(expected, index.later(i, excluded = excluded))
        }
    }
    @Test
    fun denseCandidateLookupChecksForCancellationWithinAnAnchor() {
        val index = CandidatePairIndex((1..5_000).associate { "photo-$it" to -1L })
        val stopped = kotlin.coroutines.cancellation.CancellationException()
        var checks = 0
        val result = runCatching {
            index.later(0, checkCancelled = { if (++checks == 2) throw stopped })
        }
        assertEquals(stopped, result.exceptionOrNull())
    }
}
