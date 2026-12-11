package com.sakshammittal.tidybyte.core.analysis.image

import com.sakshammittal.tidybyte.fakes.forAll
import org.junit.Assert.assertEquals
import org.junit.Test

/** Property form of 7e41e6e: the indexed lookup must equal the brute-force pair scan for every input. */
class CandidatePairIndexPropertyTest {
    @Test
    fun laterEqualsBruteForceForAnyHashesDistanceAndExclusion() = forAll(cases = 300) { random, _ ->
        // Few distinct bit patterns, so near hashes and the 0 sentinel are common.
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
                other !in excludedKeys && (hashes.getValue(keys[i]) == 0L || hashes.getValue(other) == 0L ||
                    hammingDistance(hashes.getValue(keys[i]), hashes.getValue(other)) <= maxDistance)
            }
            assertEquals("anchor ${keys[i]} at distance $maxDistance", expected, index.later(i, excluded = { it in excludedKeys }))
        }
        // The full pair set agrees with the per-anchor lookups (no exclusion).
        val pairs = keys.indices.flatMap { i -> index.later(i).map { keys[i] to it } }.toSet()
        assertEquals(candidatePairs(hashes, maxDistance), pairs)
    }
}
