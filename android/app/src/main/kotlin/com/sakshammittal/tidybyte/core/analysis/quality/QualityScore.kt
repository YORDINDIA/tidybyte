package com.sakshammittal.tidybyte.core.analysis.quality

import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.analysis.image.Exposure
import com.sakshammittal.tidybyte.core.analysis.image.REFERENCE_SHARP_VARIANCE
import com.sakshammittal.tidybyte.core.analysis.ml.LabelTaxonomy
import com.sakshammittal.tidybyte.core.analysis.ml.PhotoCategory
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import kotlin.math.abs

/** Q below this is a low-quality photo (PRD §2.11, §2.10 rule 4). Initial value; calibrate. */
const val LOW_QUALITY_SCORE = 0.35f

/** E of a dark or overexposed photo is multiplied by this (`SimilarPhotosViewModel.swift:873-874`). */
const val EXPOSURE_PENALTY = 0.4f

/**
 * PRD §2.11 Q = 0.5·S + 0.3·E + 0.2·F, from 0 (worst) to 1. S = min(1, variance / 300). E is the Similar exposure term
 * (`SimilarPhotosViewModel.swift:871-876`). F is the lowest eye-open probability, 1 with no face or no value.
 */
fun qualityScore(laplacianVariance: Float, exposure: Exposure, minEyeOpenProbability: Float?): Float {
    val sharpness = minOf(1f, laplacianVariance / REFERENCE_SHARP_VARIANCE)
    val penalty = if (exposure.isTooDark || exposure.isOverexposed) EXPOSURE_PENALTY else 1f
    val exposureTerm = maxOf(0f, 1 - 2 * abs(exposure.meanLuminance - 0.5f)) * penalty
    return 0.5f * sharpness + 0.3f * exposureTerm + 0.2f * (minEyeOpenProbability ?: 1f)
}

/** A utility photo has a label in the documents bucket, or is text-heavy. Worst Shots never shows one. */
fun isUtility(labels: Collection<String>, text: TextAmount): Boolean =
    text.isTextHeavy || labels.any { LabelTaxonomy.category(it) == PhotoCategory.Documents }

fun isWorst(score: Float, labels: Collection<String>, text: TextAmount): Boolean =
    score < LOW_QUALITY_SCORE && !isUtility(labels, text)

/** A scored Worst Shots photo. */
data class WorstShot(val item: MediaItem, val score: Float) {
    companion object {
        /** Q ascending, then oldest first, then key (`SwipeSessionViewModel.swift:439-448`). */
        val order: Comparator<WorstShot> = compareBy<WorstShot> { it.score }.thenBy { it.item.dateMs }.thenBy { it.item.key }
    }
}
