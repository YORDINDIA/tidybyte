package com.sakshammittal.tidybyte.core.analysis.image

import com.sakshammittal.tidybyte.core.analysis.embed.DHASH_MAX_DISTANCE
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** aHash and dHash through the same grid step as the app ([areaResize]), on synthetic luma images. */
class HashTest {
    @Test
    fun areaResizeAveragesEachBlock() {
        val src = intArrayOf(
            0, 2, 10, 10,
            4, 6, 10, 10,
            1, 1, 255, 0,
            1, 1, 0, 255,
        )
        assertArrayEquals(intArrayOf(3, 10, 1, 128), areaResize(src, 4, 4, 2, 2))
        assertArrayEquals(IntArray(9) { 7 }, areaResize(intArrayOf(7), 1, 1, 3, 3))
        assertArrayEquals(src, areaResize(src, 4, 4, 4, 4))
    }

    @Test
    fun dHashOfGradients() {
        // Brighter to the right: no cell is brighter than its right neighbour.
        assertEquals(0L, differenceHash(grid(ramp(72, 64), 72, 64, 9, 8)))
        assertEquals(-1L, differenceHash(grid(ramp(72, 64).reversedArray(), 72, 64, 9, 8)))
    }

    @Test
    fun aHashOfAGradientSetsTheBrightHalf() {
        // Columns 4-7 of every row are at or above the mean: 0xF0 in every byte.
        assertEquals(0xF0F0F0F0F0F0F0F0uL.toLong(), averageHash(grid(ramp(64, 64), 64, 64, 8, 8)))
    }

    @Test
    fun hashesSurviveResizeAndBrightness() {
        val small = waves(128, 96, brightness = 0)
        val large = waves(512, 384, brightness = 0)
        val brighter = waves(128, 96, brightness = 20)
        val reference = differenceHash(grid(small, 128, 96, 9, 8))
        assertTrue(hammingDistance(reference, differenceHash(grid(large, 512, 384, 9, 8))) <= DHASH_MAX_DISTANCE)
        assertTrue(hammingDistance(reference, differenceHash(grid(brighter, 128, 96, 9, 8))) <= DHASH_MAX_DISTANCE)
        assertTrue(hammingDistance(averageHash(grid(small, 128, 96, 8, 8)), averageHash(grid(brighter, 128, 96, 8, 8))) <= 12)
    }

    @Test
    fun differentImagesAreFarApart() {
        val a = differenceHash(grid(waves(128, 96, brightness = 0), 128, 96, 9, 8))
        val b = differenceHash(grid(waves(128, 96, brightness = 0, phase = 2.0), 128, 96, 9, 8))
        assertTrue(hammingDistance(a, b) > DHASH_MAX_DISTANCE)
    }

    private fun grid(luma: IntArray, w: Int, h: Int, gw: Int, gh: Int) = areaResize(luma, w, h, gw, gh)

    private fun ramp(w: Int, h: Int) = IntArray(w * h) { (it % w) * 255 / (w - 1) }

    /** A smooth 2D pattern defined on the unit square, so two sizes show the same picture. */
    private fun waves(w: Int, h: Int, brightness: Int, phase: Double = 0.0) = IntArray(w * h) {
        val x = (it % w + 0.5) / w
        val y = (it / w + 0.5) / h
        (110 + brightness + 90 * sin(9 * x + phase) * cos(7 * y - phase)).toInt().coerceIn(0, 255)
    }
}
