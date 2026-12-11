package com.sakshammittal.tidybyte.core.analysis.quality

import android.content.Context
import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.analysis.image.grayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.quality
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.platform.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Why a swipe card is worth a look, in rule order (exposure before blur, QA Wave 2 item 7). Copy from `LocalPhotoIntelligence.swift:59-70`. */
enum class ReviewReason(@StringRes val text: Int) {
    Dark(R.string.this_photo_has_very_low_brightness),
    Bright(R.string.this_photo_has_very_high_brightness),
    Blurry(R.string.this_photo_may_be_out_of_focus),

    LowQuality(R.string.this_photo_received_a_low_visual_quality_score),
    Screenshot(R.string.review_whether_you_still_need_this_screenshot),
    ScreenRecording(R.string.review_whether_you_still_need_this_screen_recording),
    Large(R.string.this_item_uses_x_review_whether_you_need_it),
    ;

    /** The caption for [item]. [Large] names the item's size. */
    fun text(context: Context, item: MediaItem): String =
        if (this == Large) context.getString(text, Formatters.fileSize(context, item.sizeBytes)) else context.getString(text)
}

/**
 * Checks 1 to 4 of PRD §2.10, with exposure before blur: a very dark or bright photo has a low Laplacian variance
 * too, and "low brightness" is the true reason (QA Wave 2 item 7). [minEyeOpenProbability] runs only when checks
 * 1 to 3 do not match and Q with closed eyes (F = 0, its lower bound) is below [LOW_QUALITY_SCORE].
 */
inline fun imageReason(quality: ImageQuality, minEyeOpenProbability: () -> Float?): ReviewReason? = when {
    quality.isTooDark -> ReviewReason.Dark
    quality.isOverexposed -> ReviewReason.Bright
    quality.isBlurry -> ReviewReason.Blurry
    qualityScore(quality.laplacianVariance, quality.exposure, 0f) >= LOW_QUALITY_SCORE -> null
    qualityScore(quality.laplacianVariance, quality.exposure, minEyeOpenProbability()) < LOW_QUALITY_SCORE -> ReviewReason.LowQuality
    else -> null
}

/**
 * The first match of PRD §2.10. Never a reason for a favorite (SAFE-05). [imageChecks] (checks 1 to 4) runs only on a
 * photo that is not a screenshot. An unknown size (0) is never large.
 */
inline fun reviewReason(item: MediaItem, largeFileThresholdBytes: Long, imageChecks: () -> ReviewReason?): ReviewReason? {
    if (item.isFavorite) return null
    val isScreenshot = MediaQueries.isScreenshot(item)
    if (!item.isVideo && !isScreenshot) imageChecks()?.let { return it }
    return when {
        isScreenshot -> ReviewReason.Screenshot
        MediaQueries.isScreenRecording(item) -> ReviewReason.ScreenRecording
        item.sizeBytes > 0 && item.sizeBytes >= largeFileThresholdBytes -> ReviewReason.Large
        else -> null
    }
}

/**
 * Finds the [ReviewReason] of a swipe card on a 512 px image (PRD §2.10). The deck calls [reason] 300 ms after the top
 * card shows and cancels the call when the card leaves; every step stops on cancel.
 */
class ReviewReasonAnalyzer(
    private val thumbnails: ThumbnailLoader,
    private val engine: AnalysisEngine,
    private val settings: Flow<AppSettings>,
) {
    suspend fun reason(item: MediaItem): ReviewReason? {
        if (item.isFavorite) return null // SAFE-05, before any read.
        val current = settings.first()
        return reviewReason(item, current.largeFileThresholdBytes) {
            // A photo that does not decode skips checks 1 to 4 and goes on to rules 5 to 7.
            val bitmap = thumbnails.decodeForAnalysis(item, ANALYSIS_EDGE) ?: return@reviewReason null
            val measured = withContext(Dispatchers.Default) {
                val gray = grayBuffer(bitmap)
                quality(gray.luma, gray.width, gray.height, current.blurSensitivity)
            }
            imageReason(measured) { engine.faces(bitmap).minEyeOpenProbability }
        }
    }
}
