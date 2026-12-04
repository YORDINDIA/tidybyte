package com.sakshammittal.tidybyte.core.analysis.image

import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaplacianTest {
    private val midGrey = Exposure(0.5f, 0f, 0f)

    @Test
    fun flatIsZero() {
        assertEquals(0f, laplacianVariance(IntArray(64 * 64) { 128 }, 64, 64), 0f)
    }

    @Test
    fun checkerboardIsHigh() {
        // Every interior response is +-1020 (4 x 255), so the variance is 1020^2.
        val board = IntArray(64 * 64) { if ((it % 64 + it / 64) % 2 == 0) 0 else 255 }
        assertEquals(1020f * 1020f, laplacianVariance(board, 64, 64), 1f)
    }

    @Test
    fun decreasesAsTheBlurRadiusGrows() {
        val random = Random(3)
        val sharp = IntArray(96 * 96) { random.nextInt(256) }
        val variances = (0..4).map { laplacianVariance(boxBlur(sharp, 96, 96, it), 96, 96) }
        variances.zipWithNext().forEach { (a, b) -> assertTrue("$variances", a > b) }
    }

    @Test
    fun tooSmallToMeasureReadsAsSharp() {
        // VisionAnalysisService.swift:207-210: a failure never flags a photo.
        assertEquals(REFERENCE_SHARP_VARIANCE, laplacianVariance(IntArray(2 * 10), 2, 10))
        assertFalse(quality(IntArray(4), 2, 2, BlurSensitivity.High).isBlurry)
    }

    @Test
    fun blurryIsStrictlyBelowTheSensitivityThreshold() {
        // VisionAnalysisService.swift:50-56 and :188.
        assertTrue(ImageQuality(39.9f, midGrey, BlurSensitivity.Low).isBlurry)
        assertFalse(ImageQuality(40f, midGrey, BlurSensitivity.Low).isBlurry)
        assertTrue(ImageQuality(69.9f, midGrey, BlurSensitivity.Medium).isBlurry)
        assertFalse(ImageQuality(70f, midGrey, BlurSensitivity.Medium).isBlurry)
        assertTrue(ImageQuality(119.9f, midGrey, BlurSensitivity.High).isBlurry)
        assertFalse(ImageQuality(120f, midGrey, BlurSensitivity.High).isBlurry)
    }

    @Test
    fun blurScoreIsOneMinusVarianceOver300() {
        assertEquals(1f, ImageQuality(0f, midGrey, BlurSensitivity.Medium).blurScore, 0f)
        assertEquals(0.5f, ImageQuality(150f, midGrey, BlurSensitivity.Medium).blurScore, 1e-6f)
        assertEquals(0f, ImageQuality(900f, midGrey, BlurSensitivity.Medium).blurScore, 0f)
    }

    @Test
    fun qualityFlagsAFlatImageAndPassesASharpOne() {
        val flat = quality(IntArray(32 * 32) { 128 }, 32, 32, BlurSensitivity.Low)
        assertTrue(flat.isBlurry)
        assertFalse(flat.isTooDark || flat.isOverexposed)
        val board = IntArray(32 * 32) { if ((it % 32 + it / 32) % 2 == 0) 40 else 200 }
        assertFalse(quality(board, 32, 32, BlurSensitivity.High).isBlurry)
    }

    /** Separable box blur with clamped edges. */
    private fun boxBlur(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        if (radius == 0) return src
        fun pass(a: IntArray, horizontal: Boolean) = IntArray(a.size) { i ->
            val x = i % w
            val y = i / w
            var sum = 0
            for (d in -radius..radius) {
                sum += if (horizontal) a[y * w + (x + d).coerceIn(0, w - 1)] else a[(y + d).coerceIn(0, h - 1) * w + x]
            }
            sum / (2 * radius + 1)
        }
        return pass(pass(src, true), false)
    }
}
