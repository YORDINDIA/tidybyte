package com.sakshammittal.tidybyte.feature.cleanup.blurry

import androidx.annotation.StringRes
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.image.ANALYSIS_EDGE
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.ImageQuality
import com.sakshammittal.tidybyte.core.analysis.image.grayBuffer
import com.sakshammittal.tidybyte.core.analysis.image.quality
import com.sakshammittal.tidybyte.core.data.api.ScanRun
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.feature.cleanup.common.SavedItem
import com.sakshammittal.tidybyte.feature.cleanup.common.libraryDigest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

/** A tab of the Blurry tool (iOS `BlurryTab`; Lens Smudge is dropped). [score] is the bar label, [count] the tab label. */
enum class BlurryTab(@param:StringRes val count: Int, @param:StringRes val score: Int) {
    Blurry(R.string.blurry_n, R.string.blur),
    TooDark(R.string.dark_n, R.string.darkness),
    Overexposed(R.string.bright_n, R.string.brightness),
}

/** A flagged photo as the scan saw it: its Laplacian variance and mean luma (0-1). */
@Serializable
data class BlurryPhoto(val item: SavedItem, val variance: Float, val luminance: Float) {
    fun quality(sensitivity: BlurSensitivity) = ImageQuality(variance, Exposure(luminance, 0f, 0f), sensitivity)

    /** The tabs that show this photo at [sensitivity]. A photo can be blurry and dark. */
    fun tabs(sensitivity: BlurSensitivity): Set<BlurryTab> {
        val quality = quality(sensitivity)
        return buildSet {
            if (quality.isBlurry) add(BlurryTab.Blurry)
            if (quality.isTooDark) add(BlurryTab.TooDark)
            if (quality.isOverexposed) add(BlurryTab.Overexposed)
        }
    }

    /** The tile's bar, 0-1 (iOS `scoreValue`): the blur score (1 - variance/300), darkness or brightness. Display only. */
    fun score(tab: BlurryTab): Float = when (tab) {
        BlurryTab.Blurry -> quality(BlurSensitivity.Medium).blurScore
        BlurryTab.TooDark -> (1 - luminance).coerceIn(0f, 1f)
        BlurryTab.Overexposed -> luminance.coerceIn(0f, 1f)
    }
}

/**
 * A finished scan and the sensitivity it used (PRD §3.1: results remember it). [photos] are the flagged ones only.
 * [screenshots] were skipped for the Screenshots tool; [unreadable] could not be decoded and count as sharp.
 */
@Serializable
data class BlurryResult(val sensitivity: BlurSensitivity, val photos: List<BlurryPhoto>, val screenshots: Int, val unreadable: Int)

/** Where an interrupted scan stops: the next index in key order. A resume needs the same sensitivity and library. */
@Serializable
data class BlurryCheckpoint(
    val sensitivity: BlurSensitivity,
    val library: String,
    val next: Int,
    val photos: List<BlurryPhoto>,
    val screenshots: Int,
    val unreadable: Int,
)

/** iOS `checkpointBatchSize` and `progressUpdateInterval`. */
internal const val BLURRY_CHECKPOINT_EVERY = 100
internal const val BLURRY_PROGRESS_EVERY = 10

/** Photos decoded and measured at once, as Smart Categories does. */
internal const val BLURRY_PARALLEL = 4

/**
 * The Blurry scan (PRD §3.1, iOS `BlurryPhotosViewModel.scan`): every photo in key order but screenshots, measured at
 * 512 px. Blurry below the sensitivity's variance, dark below 0.12 mean luma, overexposed above 0.88. [measure] returns
 * null when the photo cannot be decoded.
 */
class BlurryScanner(private val measure: suspend (MediaItem, BlurSensitivity) -> ImageQuality?) {
    suspend fun scan(run: ScanRun<BlurryCheckpoint>, sensitivity: BlurSensitivity, items: List<MediaItem>): BlurryResult {
        // shortcut: iOS also skips portrait (depth) photos, but MediaStore has no reliable depth flag, so none are
        // skipped. Skip them when a reliable signal exists (for example an XMP depth map read at scan time).
        val photos = items.filter { !it.isVideo }.sortedBy { it.key }
        val library = libraryDigest(photos)
        val resume = run.resumeFrom?.takeIf { it.sensitivity == sensitivity && it.library == library }
        val found = resume?.photos.orEmpty().toMutableList()
        var screenshots = resume?.screenshots ?: 0
        var unreadable = resume?.unreadable ?: 0
        val gate = Semaphore(BLURRY_PARALLEL)
        for (chunk in (resume?.next ?: 0) until photos.size step BLURRY_CHECKPOINT_EVERY) {
            val end = minOf(chunk + BLURRY_CHECKPOINT_EVERY, photos.size)
            // Up to BLURRY_PARALLEL photos decode at once. The results are applied in key order below, so the progress
            // and the checkpoints are the same as one photo at a time.
            val qualities = coroutineScope {
                (chunk until end).map { index ->
                    async { photos[index].takeUnless(MediaQueries::isScreenshot)?.let { gate.withPermit { measure(it, sensitivity) } } }
                }.awaitAll()
            }
            for (index in chunk until end) {
                val photo = photos[index]
                if (MediaQueries.isScreenshot(photo)) {
                    screenshots++
                } else {
                    val quality = qualities[index - chunk]
                    // A decode failure counts as sharp: it is not flagged, only counted.
                    if (quality == null) {
                        unreadable++
                    } else if (quality.isBlurry || quality.isTooDark || quality.isOverexposed) {
                        found += BlurryPhoto(SavedItem.of(photo), quality.laplacianVariance, quality.exposure.meanLuminance)
                    }
                }
                val done = index + 1
                if (done % BLURRY_PROGRESS_EVERY == 0) run.progress(done.toFloat() / photos.size)
                if (done % BLURRY_CHECKPOINT_EVERY == 0) {
                    run.checkpoint(BlurryCheckpoint(sensitivity, library, done, found.toList(), screenshots, unreadable))
                }
            }
        }
        run.progress(1f)
        return BlurryResult(sensitivity, found, screenshots, unreadable)
    }

    companion object {
        /** The scanner on the app's loader. Each bitmap is decoded at 512 px and recycled after use. */
        fun of(thumbnails: ThumbnailLoader) = BlurryScanner { item, sensitivity ->
            thumbnails.decodeForAnalysis(item, ANALYSIS_EDGE)?.let { bitmap ->
                try {
                    val gray = grayBuffer(bitmap)
                    quality(gray.luma, gray.width, gray.height, sensitivity)
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}
