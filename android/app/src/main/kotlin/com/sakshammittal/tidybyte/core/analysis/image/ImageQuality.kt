package com.sakshammittal.tidybyte.core.analysis.image

import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity

/**
 * Laplacian variance that a sharp photo clears. Maps variance to the display score, and is the value of an image too
 * small to measure, so a failure never flags a photo (iOS `referenceSharpVariance`, `VisionAnalysisService.swift:182`, :210).
 */
const val REFERENCE_SHARP_VARIANCE = 300f

/** Mean luminance below this = too dark (`VisionAnalysisService.swift:289`). */
const val DARK_LUMINANCE = 0.12f

/** Mean luminance above this = overexposed (`VisionAnalysisService.swift:290`). */
const val OVEREXPOSED_LUMINANCE = 0.88f

/** Luma at or below this counts as a clipped shadow. No iOS source: display only, no decision uses it. */
const val SHADOW_CLIP_LUMA = 5

/** Luma at or above this counts as a clipped highlight. No iOS source: display only, no decision uses it. */
const val HIGHLIGHT_CLIP_LUMA = 250

/**
 * Variance of the 4-neighbour discrete Laplacian over the interior pixels of an 8-bit luma image
 * (`VisionAnalysisService.swift:206-241`). An image under 3 px on a side reads as [REFERENCE_SHARP_VARIANCE].
 */
fun laplacianVariance(gray: IntArray, width: Int, height: Int): Float {
    require(gray.size == width * height) { "Expected ${width * height} pixels, got ${gray.size}" }
    if (width < 3 || height < 3) return REFERENCE_SHARP_VARIANCE
    var sum = 0.0
    var sumSquares = 0.0
    for (y in 1 until height - 1) {
        val row = y * width
        for (x in 1 until width - 1) {
            val lap = (gray[row - width + x] + gray[row + width + x] + gray[row + x - 1] + gray[row + x + 1] - 4 * gray[row + x]).toDouble()
            sum += lap
            sumSquares += lap * lap
        }
    }
    val count = (width - 2).toDouble() * (height - 2)
    val mean = sum / count
    return maxOf(0.0, sumSquares / count - mean * mean).toFloat()
}

/**
 * Exposure of one image. iOS decides on the mean only (`VisionAnalysisService.swift:283-292`); the clipped fractions
 * are extra signals for display.
 *
 * Difference from iOS: iOS averages RGB with Core Image `CIAreaAverage` and then applies the luma weights. Core Image
 * averages in its own working colour space, so its mean can read higher on high-contrast photos than this mean of
 * gamma-encoded luma. Calibrate the 0.12 and 0.88 limits on real libraries.
 */
data class Exposure(val meanLuminance: Float, val shadowClipFraction: Float, val highlightClipFraction: Float) {
    val isTooDark: Boolean get() = meanLuminance < DARK_LUMINANCE
    val isOverexposed: Boolean get() = meanLuminance > OVEREXPOSED_LUMINANCE
}

/** Mean luma (0-1) and clipped fractions of an 8-bit luma image. An empty image reads as mid-grey, as iOS (:296). */
fun exposure(gray: IntArray): Exposure {
    if (gray.isEmpty()) return Exposure(0.5f, 0f, 0f)
    var sum = 0L
    var shadows = 0
    var highlights = 0
    for (value in gray) {
        sum += value
        if (value <= SHADOW_CLIP_LUMA) shadows++
        if (value >= HIGHLIGHT_CLIP_LUMA) highlights++
    }
    return Exposure(
        meanLuminance = (sum.toDouble() / gray.size / 255).toFloat(),
        shadowClipFraction = shadows.toFloat() / gray.size,
        highlightClipFraction = highlights.toFloat() / gray.size,
    )
}

/** Blur and exposure of one photo. Results keep the [sensitivity] of their scan (PRD §3.1). */
data class ImageQuality(val laplacianVariance: Float, val exposure: Exposure, val sensitivity: BlurSensitivity) {
    /** Strictly below the threshold, as iOS (`VisionAnalysisService.swift:188`). */
    val isBlurry: Boolean get() = laplacianVariance < sensitivity.varianceThreshold
    val isTooDark: Boolean get() = exposure.isTooDark
    val isOverexposed: Boolean get() = exposure.isOverexposed

    /** 0 = sharp, 1 = blurry, for display only (iOS `blurScore`, `VisionAnalysisService.swift:187`). */
    val blurScore: Float get() = (1 - laplacianVariance / REFERENCE_SHARP_VARIANCE).coerceIn(0f, 1f)
}

/** Blur and exposure of a luma image from [grayBuffer] (512 px, PRD §3.1). */
fun quality(gray: IntArray, width: Int, height: Int, sensitivity: BlurSensitivity): ImageQuality =
    ImageQuality(laplacianVariance(gray, width, height), exposure(gray), sensitivity)
