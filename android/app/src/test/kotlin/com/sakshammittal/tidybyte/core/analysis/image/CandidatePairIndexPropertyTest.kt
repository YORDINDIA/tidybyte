package com.sakshammittal.tidybyte.core.analysis.image

import com.sakshammittal.tidybyte.fakes.forAll
import org.junit.Assert.assertEquals
import org.junit.Test

/** Property form of 7e41e6e: the indexed lookup must equal the brute-force pair scan for every input. */
class CandidatePairIndexPropertyTest {
    @Test
    fun laterEqualsBruteForceForAnyHashesDistanceAndExclusion() = forAll(cases = 300) { random, _ ->
        // Few distinct bit patterns, so near hashes and 0 are common.
        val base = List(4) { random.nextLong() }
        val hashes = (0 until random.nextInt(0, 60)).associate { i ->
            val hash = when (random.nextInt(6)) {
                0 -> 0L
                1 -> random.nextLong()
                else -> (0 until random.nextInt(0, 16)).fold(base.random(random)) { h, _ -> h xor (1L shl random.nextInt(64)) }
            }
            "k%03d".format(i) to hash
        }
        val maxDistance = random.nextInt(0, 20)
        val excludedKeys = hashes.keys.filter { random.nextInt(8) == 0 }.toSet()
        val index = CandidatePairIndex(hashes, maxDistance)
        val keys = hashes.keys.sorted()
        keys.indices.forEach { i ->
            val expected = (i + 1 until keys.size).map { keys[it] }.filter { other ->
                other !in excludedKeys && hammingDistance(hashes.getValue(keys[i]), hashes.getValue(other)) <= maxDistance
            }
            assertEquals("anchor ${keys[i]} at distance $maxDistance", expected, index.later(i, excluded = { it in excludedKeys }))
        }
        // The full pair set agrees with the per-anchor lookups (no exclusion).
        val pairs = keys.indices.flatMap { i -> index.later(i).map { keys[i] to it } }.toSet()
        assertEquals(candidatePairs(hashes, maxDistance), pairs)
    }

    /**
     * Proof sketch for the dropped 0-hash sentinel: the brightest cell is at or above the integer mean (max >= sum/64 >=
     * floor(sum/64)), so its bit is set and no 64-cell grid hashes to 0. Checked on random, uniform and one-hot grids.
     */
    @Test
    fun averageHashIsNeverZero() = forAll(cases = 2_000) { random, case ->
        val grid = when (case % 3) {
            0 -> IntArray(64) { random.nextInt(0, 256) }
            1 -> IntArray(64) { random.nextInt(0, 256) }.let { g -> IntArray(64) { g[0] } }
            else -> IntArray(64).also { it[random.nextInt(64)] = random.nextInt(1, 256) }
        }
        val hash = averageHash(grid)
        assertEquals("grid ${grid.toList()}", true, hash != 0L)
        assertEquals("the brightest cell's bit", 1L, (hash ushr grid.indices.maxBy { grid[it] }) and 1L)
    }
}
