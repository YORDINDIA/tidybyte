package com.sakshammittal.tidybyte.core.analysis.quality

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.api.FaceSummary
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewReasonTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val large = 10_000_000L
    private val photo = mediaItem(1, sizeBytes = 1_000)
    private val bigPhoto = mediaItem(2, sizeBytes = 20_000_000)
    private val screenshot = mediaItem(3, displayName = "Screenshot_1.png", relativePath = "Pictures/Screenshots/", sizeBytes = 20_000_000)
    private val recording = mediaItem(4, displayName = "screen-20240101.mp4", relativePath = "Movies/Screen recordings/", mimeType = "video/mp4", sizeBytes = 20_000_000)
    private val bigVideo = mediaItem(5, displayName = "VID_1.mp4", mimeType = "video/mp4", sizeBytes = 20_000_000)

    private fun quality(variance: Float, luma: Float) = ImageQuality(variance, Exposure(luma, 0f, 0f), BlurSensitivity.Medium)

    private val good = quality(300f, 0.5f)

    @Test
    fun imageChecksInRuleOrder() {
        // Exposure comes before blur: a dark photo is also flat (QA Wave 2 item 7).
        assertEquals(ReviewReason.Dark, imageReason(quality(10f, 0.05f)) { 0f })
        assertEquals(ReviewReason.Bright, imageReason(quality(10f, 0.95f)) { 0f })
        assertEquals(ReviewReason.Blurry, imageReason(quality(10f, 0.5f)) { 0f })
        assertEquals(ReviewReason.Dark, imageReason(quality(300f, 0.05f)) { 0f })
        assertEquals(ReviewReason.Bright, imageReason(quality(300f, 0.95f)) { 0f })
        // Not blurry (75 >= 70), not dark (0.15): Q = 0.5 * 0.25 + 0.3 * 0.3 + 0 = 0.215.
        assertEquals(ReviewReason.LowQuality, imageReason(quality(75f, 0.15f)) { 0f })
        assertNull(imageReason(quality(75f, 0.15f)) { 1f })
        assertNull(imageReason(good) { null })
    }

    @Test
    fun eyesAreCheckedOnlyWhenChecks1To3DoNotMatch() {
        var faceRuns = 0
        imageReason(quality(10f, 0.5f)) { faceRuns++; 0f }
        imageReason(quality(300f, 0.05f)) { faceRuns++; 0f }
        assertEquals(0, faceRuns)
    }

    @Test
    fun imageReasonsComeBeforeTheOthers() {
        assertEquals(ReviewReason.Blurry, reviewReason(bigPhoto, large) { ReviewReason.Blurry })
        assertEquals(ReviewReason.Large, reviewReason(bigPhoto, large) { null })
        assertNull(reviewReason(photo, large) { null })
    }

    @Test
    fun screenshotsAndVideosSkipChecks1To4() {
        val never = { error("image checks ran") }
        assertEquals(ReviewReason.Screenshot, reviewReason(screenshot, large, never))
        assertEquals(ReviewReason.ScreenRecording, reviewReason(recording, large, never))
        assertEquals(ReviewReason.Large, reviewReason(bigVideo, large, never))
    }

    @Test
    fun unknownSizeIsNeverLarge() {
        assertNull(reviewReason(mediaItem(6, sizeBytes = 0), 0) { null })
    }

    @Test
    fun favoriteNeverGetsAReason_SAFE05() {
        val never = { error("image checks ran for a favorite") }
        for (item in listOf(bigPhoto, screenshot, recording, bigVideo)) {
            assertNull(reviewReason(item.copy(isFavorite = true), large, never))
        }
    }

    @Test
    fun analyzerNeverReadsAFavorite_SAFE05() = runTest {
        val loader = FakeThumbnailLoader(analysisBitmap = { error("decoded a favorite") })
        val analyzer = ReviewReasonAnalyzer(loader, FakeAnalysisEngine(), flowOf(AppSettings()))
        assertNull(analyzer.reason(bigPhoto.copy(isFavorite = true)))
    }

    @Test
    fun analyzerFindsAFlatPhotoBlurry() = runTest {
        val flat = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        val analyzer = ReviewReasonAnalyzer(FakeThumbnailLoader(analysisBitmap = { flat }), FakeAnalysisEngine(), flowOf(AppSettings()))
        assertEquals(ReviewReason.Blurry, analyzer.reason(bigPhoto))
    }

    @Test
    fun eyesAreSkippedWhenQCannotBeLow() {
        var faceRuns = 0
        // Q with closed eyes is 0.5 + 0.3 + 0 = 0.8, so F cannot change the result.
        assertNull(imageReason(good) { faceRuns++; 0f })
        assertEquals(0, faceRuns)
        // Q with closed eyes is 0.215, so F decides: eyes closed is low quality, eyes open is not.
        assertEquals(ReviewReason.LowQuality, imageReason(quality(75f, 0.15f)) { faceRuns++; 0f })
        assertNull(imageReason(quality(75f, 0.15f)) { faceRuns++; 1f })
        assertEquals(2, faceRuns)
    }

    @Test
    fun analyzerSkipsFacesWhenQCannotBeLow() = runTest {
        val checks = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until 64) for (x in 0 until 64) checks.setPixel(x, y, if ((x + y) % 2 == 0) Color.BLACK else Color.WHITE)
        var faceRuns = 0
        val engine = FakeAnalysisEngine().apply { faceSummary = { faceRuns++; FaceSummary(1, 0.2f, 0f) } }
        val analyzer = ReviewReasonAnalyzer(FakeThumbnailLoader(analysisBitmap = { checks }), engine, flowOf(AppSettings()))
        // Sharp and mid-grey: Q = 0.5 + 0.3 + 0 = 0.8 even with closed eyes, so no image reason and no face run.
        assertEquals(ReviewReason.Large, analyzer.reason(bigPhoto))
        assertEquals(0, faceRuns)
    }

    @Test
    fun analyzerGoesOnToTheSizeRuleWhenTheDecodeFails() = runTest {
        val analyzer = ReviewReasonAnalyzer(FakeThumbnailLoader(analysisBitmap = { null }), FakeAnalysisEngine(), flowOf(AppSettings()))
        assertEquals(ReviewReason.Large, analyzer.reason(bigPhoto))
        assertNull(analyzer.reason(photo))
    }

    @Test
    fun analyzerUsesTheLargeFileSetting() = runTest {
        val analyzer = ReviewReasonAnalyzer(FakeThumbnailLoader(), FakeAnalysisEngine(), flowOf(AppSettings(largeFileThresholdMB = 30.0)))
        assertNull(analyzer.reason(bigVideo))
    }

    @Test
    fun analyzerStopsOnCancel() = runTest {
        val hanging = object : ThumbnailLoader by FakeThumbnailLoader() {
            override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap? = awaitCancellation()
        }
        val call = async(start = CoroutineStart.UNDISPATCHED) { ReviewReasonAnalyzer(hanging, FakeAnalysisEngine(), flowOf(AppSettings())).reason(bigPhoto) }
        call.cancel()
        assertTrue(call.isCancelled)
    }

    @Test
    fun largeTextNamesTheSize() {
        val text = ReviewReason.Large.text(app, bigPhoto)
        assertTrue(text, text.startsWith("This item uses ") && "20" in text)
        assertEquals("This photo may be out of focus.", ReviewReason.Blurry.text(app, bigPhoto))
    }
}
