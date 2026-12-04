package com.sakshammittal.tidybyte.core.analysis.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureTest {
    @Test
    fun lumaUsesThe601Weights() {
        // VisionAnalysisService.swift:312: 0.299R + 0.587G + 0.114B.
        assertEquals(76, luma(0xFFFF0000.toInt()))
        assertEquals(150, luma(0xFF00FF00.toInt()))
        assertEquals(29, luma(0xFF0000FF.toInt()))
        assertEquals(255, luma(-1))
        assertEquals(0, luma(0xFF000000.toInt()))
        // Alpha is ignored.
        assertEquals(luma(0xFF102030.toInt()), luma(0x00102030))
    }

    @Test
    fun tooDarkBelow012() {
        // 30 / 255 = 0.118, 31 / 255 = 0.122 (VisionAnalysisService.swift:289).
        assertTrue(exposure(IntArray(100) { 30 }).isTooDark)
        assertFalse(exposure(IntArray(100) { 31 }).isTooDark)
        assertTrue(exposure(IntArray(100)).isTooDark)
    }

    @Test
    fun overexposedAbove088() {
        // 225 / 255 = 0.882, 224 / 255 = 0.878 (VisionAnalysisService.swift:290).
        assertTrue(exposure(IntArray(100) { 225 }).isOverexposed)
        assertFalse(exposure(IntArray(100) { 224 }).isOverexposed)
        assertTrue(exposure(IntArray(100) { 255 }).isOverexposed)
    }

    @Test
    fun meanDecidesNotClipping() {
        // Half black, half white: both ends clip, but the mean is mid-grey, so iOS flags neither.
        val split = exposure(IntArray(100) { if (it < 50) 0 else 255 })
        assertEquals(0.5f, split.meanLuminance, 1e-6f)
        assertEquals(0.5f, split.shadowClipFraction, 0f)
        assertEquals(0.5f, split.highlightClipFraction, 0f)
        assertFalse(split.isTooDark || split.isOverexposed)
    }

    @Test
    fun clipThresholdsAreInclusive() {
        val edges = exposure(intArrayOf(SHADOW_CLIP_LUMA, SHADOW_CLIP_LUMA + 1, HIGHLIGHT_CLIP_LUMA - 1, HIGHLIGHT_CLIP_LUMA))
        assertEquals(0.25f, edges.shadowClipFraction, 0f)
        assertEquals(0.25f, edges.highlightClipFraction, 0f)
    }

    @Test
    fun emptyReadsAsMidGrey() {
        assertEquals(Exposure(0.5f, 0f, 0f), exposure(IntArray(0)))
    }
}
