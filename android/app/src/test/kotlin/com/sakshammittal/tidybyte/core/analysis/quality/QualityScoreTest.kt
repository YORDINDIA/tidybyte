package com.sakshammittal.tidybyte.core.analysis.quality

import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityScoreTest {
    private fun luma(value: Float) = Exposure(value, 0f, 0f)

    private val noText = TextAmount(characterCount = 0, lineCount = 0, coverage = 0f)

    @Test
    fun aSharpMidGreyPhotoWithNoFaceScoresOne() {
        assertEquals(1f, qualityScore(300f, luma(0.5f), null), 1e-6f)
    }

    @Test
    fun sharpnessIsVarianceOver300CappedAtOne() {
        // Only S changes: Q = 0.5 S + 0.3 + 0.2.
        assertEquals(0.5f * 0.5f + 0.5f, qualityScore(150f, luma(0.5f), null), 1e-6f)
        assertEquals(1f, qualityScore(900f, luma(0.5f), null), 1e-6f)
        assertEquals(0.5f, qualityScore(0f, luma(0.5f), null), 1e-6f)
    }

    @Test
    fun exposureTermFallsOffFromMidGrey() {
        // E(0.25) = 1 - 2 * 0.25 = 0.5.
        assertEquals(0.5f + 0.3f * 0.5f + 0.2f, qualityScore(300f, luma(0.25f), null), 1e-6f)
        assertEquals(0.5f + 0.3f * 0.5f + 0.2f, qualityScore(300f, luma(0.75f), null), 1e-6f)
    }

    @Test
    fun darkAndOverexposedGetThePenalty() {
        // E(0.1) = 0.2, times 0.4. E(0.9) the same.
        assertEquals(0.5f + 0.3f * 0.2f * 0.4f + 0.2f, qualityScore(300f, luma(0.1f), null), 1e-6f)
        assertEquals(0.5f + 0.3f * 0.2f * 0.4f + 0.2f, qualityScore(300f, luma(0.9f), null), 1e-6f)
        // 0.12 is not dark (strictly below), so no penalty.
        assertEquals(0.5f + 0.3f * 0.24f + 0.2f, qualityScore(300f, luma(0.12f), null), 1e-5f)
    }

    @Test
    fun faceTermIsTheLowestEyeValueAndOneWithout() {
        assertEquals(0.8f, qualityScore(300f, luma(0.5f), 0f), 1e-6f)
        assertEquals(0.8f + 0.2f * 0.5f, qualityScore(300f, luma(0.5f), 0.5f), 1e-6f)
        assertEquals(1f, qualityScore(300f, luma(0.5f), null), 1e-6f)
    }

    @Test
    fun worstIsBelowThresholdAndNotUtility() {
        assertTrue(isWorst(0.349f, emptyList(), noText))
        assertFalse(isWorst(LOW_QUALITY_SCORE, emptyList(), noText))
        assertFalse(isWorst(0.1f, listOf("Receipt"), noText))
        assertFalse(isWorst(0.1f, emptyList(), TextAmount(characterCount = 80, lineCount = 1, coverage = 0.3f)))
        // A failed recognition is not text-heavy, so it does not make a utility photo.
        assertTrue(isWorst(0.1f, listOf("Dog"), TextAmount(characterCount = 200, lineCount = 9, coverage = 0.5f, succeeded = false)))
    }

    @Test
    fun sortIsScoreThenOldestThenKey() {
        val older = WorstShot(mediaItem(1, dateTakenMs = 1_000), 0.2f)
        val newer = WorstShot(mediaItem(2, dateTakenMs = 2_000), 0.2f)
        val sameDateA = WorstShot(mediaItem(3, dateTakenMs = 2_000, volume = "a"), 0.2f)
        val lowest = WorstShot(mediaItem(4, dateTakenMs = 9_000), 0.1f)
        val sorted = listOf(newer, sameDateA, older, lowest).sortedWith(WorstShot.order)
        assertEquals(listOf(lowest, older, sameDateA, newer), sorted)
    }
}
