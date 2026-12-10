package com.sakshammittal.tidybyte.feature.swipe.decks

import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.analysis.image.GrayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.exposure
import com.sakshammittal.tidybyte.core.analysis.image.laplacianVariance
import com.sakshammittal.tidybyte.core.analysis.quality.LOW_QUALITY_SCORE
import com.sakshammittal.tidybyte.core.analysis.quality.WorstShot
import com.sakshammittal.tidybyte.core.analysis.quality.isUtility
import com.sakshammittal.tidybyte.core.analysis.quality.qualityScore
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Worst Shots skips the engine checks for a photo whose Q lower bound is at or above the edge. The result must not change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30]) // Scanner uses framework Trace; plain android.jar stubs throw.
class WorstShotsSkipTest {
    private val noText = TextAmount(characterCount = 0, lineCount = 0, coverage = 0f)
    private val textHeavy = TextAmount(characterCount = 200, lineCount = 6, coverage = 0.4f)

    /** A 32 x 32 luma image: flat at [mean] when [amplitude] is 0, else random within [amplitude] of it. */
    private fun gray(mean: Int, amplitude: Int, seed: Int): GrayBuffer {
        val rnd = Random(seed)
        val luma = IntArray(32 * 32) { (mean + if (amplitude == 0) 0 else rnd.nextInt(-amplitude, amplitude + 1)).coerceIn(0, 255) }
        return GrayBuffer(luma, 32, 32)
    }

    @Test
    fun aSharpPhotoSkipsTheEngine() = runTest {
        var calls = 0
        val score = scorePhoto(gray(128, 120, seed = 1)) {
            calls++
            PhotoChecks(emptyList(), noText, null)
        }
        assertEquals(0, calls)
        assertTrue(score.score >= LOW_QUALITY_SCORE)
        assertFalse(score.utility)
    }

    @Test
    fun aSoftDarkPhotoRunsTheEngineAndScoresExactly() = runTest {
        val dark = gray(20, 0, seed = 0)
        var calls = 0
        val score = scorePhoto(dark) {
            calls++
            PhotoChecks(emptyList(), noText, null)
        }
        assertEquals(1, calls)
        val lap = laplacianVariance(dark.luma, dark.width, dark.height)
        assertEquals(qualityScore(lap, exposure(dark.luma), null), score.score, 0f)
    }

    @Test
    fun theEyesDecideASoftPhotoWhenItRunsTheEngine() = runTest {
        // Flat mid-grey: S = 0 and E is about 1, so the bound is about 0.3 and the eyes raise Q by up to 0.2.
        val soft = gray(128, 0, seed = 0)
        assertEquals(0.3f, scorePhoto(soft) { PhotoChecks(emptyList(), noText, 0f) }.score, 0.01f)
        assertTrue(scorePhoto(soft) { PhotoChecks(emptyList(), noText, 1f) }.score >= LOW_QUALITY_SCORE)
    }

    @Test
    fun theEdgeIsNotWorst() {
        assertFalse(mayBeWorst(LOW_QUALITY_SCORE))
        assertFalse(mayBeWorst(LOW_QUALITY_SCORE + 1e-4f))
        assertTrue(mayBeWorst(LOW_QUALITY_SCORE - 1e-4f))
    }

    @Test
    fun aUtilityPhotoBelowTheEdgeIsNotWorst() = runTest {
        val soft = gray(128, 0, seed = 0)
        val docs = scorePhoto(soft) { PhotoChecks(listOf("paper"), noText, 0f) }
        val words = scorePhoto(soft) { PhotoChecks(emptyList(), textHeavy, 0f) }
        assertTrue(docs.utility)
        assertTrue(words.utility)
        assertFalse(scorePhoto(soft) { PhotoChecks(listOf("tree"), noText, 0f) }.utility)
    }

    @Test
    fun failedOcrDoesNotSuggestAPossibleDocument() = runTest {
        val scanner = WorstShotsScanner(null) { item ->
            scorePhoto(gray(20, 0, seed = 0)) {
                PhotoChecks(emptyList(), noText.copy(succeeded = item.id == 2L), null)
            }
        }
        val result = scanner.scan(listOf(mediaItem(1), mediaItem(2)), full = false) {}
        assertEquals(listOf(2L), result.map { it.item.id })
    }

    @Test
    fun theScanReturnsTheSameWorstPhotosAsScoringEveryPhotoExactly() = runTest {
        val photos = (0 until 40).map { mediaItem(it.toLong(), dateTakenMs = 1_000L + it) }
        val grays = photos.associate { item ->
            val i = item.id.toInt()
            item.key to gray(mean = (i * 37) % 256, amplitude = listOf(0, 2, 10, 40, 120)[i % 5], seed = i)
        }
        val checks = photos.associate { item ->
            val i = item.id.toInt()
            item.key to PhotoChecks(
                labels = if (i % 4 == 0) listOf("paper") else listOf("tree"),
                text = if (i % 7 == 0) textHeavy else noText,
                minEyeOpen = if (i % 3 == 0) null else (i % 10) / 10f,
            )
        }
        val engineCalls = HashMap<String, Int>()

        // The oracle: every photo gets its exact Q and utility, as before the skip.
        val expected = photos.mapNotNull { item ->
            val g = grays.getValue(item.key)
            val c = checks.getValue(item.key)
            val q = qualityScore(laplacianVariance(g.luma, g.width, g.height), exposure(g.luma), c.minEyeOpen)
            if (q < LOW_QUALITY_SCORE && !isUtility(c.labels, c.text)) WorstShot(item, q) else null
        }.sortedWith(WorstShot.order)

        val scanner = WorstShotsScanner(null) { item ->
            scorePhoto(grays.getValue(item.key)) {
                engineCalls.merge(item.key, 1, Int::plus)
                checks.getValue(item.key)
            }
        }
        val actual = scanner.scan(photos, full = true) {}

        assertEquals(expected.map { it.item.key to it.score }, actual.map { it.item.key to it.score })
        // Flat photos run the engine; strongly noisy photos never do.
        for (item in photos) {
            val amplitude = listOf(0, 2, 10, 40, 120)[(item.id % 5).toInt()]
            if (amplitude == 0) assertEquals(item.key, 1, engineCalls[item.key] ?: 0)
            if (amplitude >= 40) assertEquals(item.key, 0, engineCalls[item.key] ?: 0)
        }
        assertTrue(expected.isNotEmpty())
    }
}
