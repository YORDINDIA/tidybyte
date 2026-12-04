package com.sakshammittal.tidybyte.core.analysis.image

import android.graphics.Bitmap
import kotlin.math.roundToInt

/** Longest edge of the analysis image (iOS `VisionAnalysisService.blurWorkingEdge`, `VisionAnalysisService.swift:177`). */
const val ANALYSIS_EDGE = 512

/** An 8-bit luma image, row-major, values 0-255. */
class GrayBuffer(val luma: IntArray, val width: Int, val height: Int) {
    init {
        require(luma.size == width * height) { "Expected ${width * height} pixels, got ${luma.size}" }
    }
}

/** ARGB pixels, row-major. */
internal class Pixels(val argb: IntArray, val width: Int, val height: Int)

/**
 * Luma 0-255 of one ARGB pixel: 0.299R + 0.587G + 0.114B, rounded (PRD §3.1). iOS draws into a device-gray
 * context, whose conversion Core Graphics owns; values can differ by a few levels.
 */
fun luma(argb: Int): Int =
    (299 * ((argb shr 16) and 0xFF) + 587 * ((argb shr 8) and 0xFF) + 114 * (argb and 0xFF) + 500) / 1000

/**
 * The luma of [bitmap], downscaled (never upscaled) so its longest edge is at most [maxEdge]
 * (iOS `grayscaleBuffer`, `VisionAnalysisService.swift:251-279`). Software bitmaps only.
 */
fun grayBuffer(bitmap: Bitmap, maxEdge: Int = ANALYSIS_EDGE): GrayBuffer {
    val pixels = argbPixels(bitmap, maxEdge)
    return GrayBuffer(IntArray(pixels.argb.size) { luma(pixels.argb[it]) }, pixels.width, pixels.height)
}

/**
 * Mean luma per cell of a [width] x [height] grid (8 x 8 for aHash, 9 x 8 for dHash). iOS draws the image into an
 * 8 x 8 device-gray context with high-quality interpolation (`DuplicateDetectionService.swift:170-187`); an area
 * average is the exact per-cell mean, and avoids the single bilinear step that SP8 found too coarse.
 */
fun luminanceGrid(bitmap: Bitmap, width: Int, height: Int = width): IntArray {
    val gray = grayBuffer(bitmap)
    return areaResize(gray.luma, gray.width, gray.height, width, height)
}

/**
 * Resizes one channel by averaging the source block under each output cell (rounded). Upscaling repeats the
 * nearest source value. Pure, so the JVM tests cover the grid and the embedder input.
 */
fun areaResize(values: IntArray, width: Int, height: Int, outWidth: Int, outHeight: Int): IntArray {
    require(width > 0 && height > 0 && outWidth > 0 && outHeight > 0 && values.size == width * height)
    val out = IntArray(outWidth * outHeight)
    for (oy in 0 until outHeight) {
        val y0 = oy * height / outHeight
        val y1 = maxOf(y0 + 1, (oy + 1) * height / outHeight)
        for (ox in 0 until outWidth) {
            val x0 = ox * width / outWidth
            val x1 = maxOf(x0 + 1, (ox + 1) * width / outWidth)
            var sum = 0L
            for (y in y0 until y1) {
                val row = y * width
                for (x in x0 until x1) sum += values[row + x]
            }
            val count = (y1 - y0) * (x1 - x0)
            out[oy * outWidth + ox] = ((sum + count / 2) / count).toInt()
        }
    }
    return out
}

/** The ARGB pixels of [bitmap] with the longest edge capped at [maxEdge]. Software bitmaps only. */
internal fun argbPixels(bitmap: Bitmap, maxEdge: Int): Pixels {
    require(bitmap.config != Bitmap.Config.HARDWARE) { "Analysis needs a software bitmap" }
    val scale = minOf(1.0, maxEdge.toDouble() / maxOf(bitmap.width, bitmap.height))
    val width = maxOf(1, (bitmap.width * scale).roundToInt())
    val height = maxOf(1, (bitmap.height * scale).roundToInt())
    var scaled = bitmap
    // SP8: one bilinear step from a large image samples too few pixels, so halve first.
    while (scaled.width >= 2 * width && scaled.height >= 2 * height) {
        scaled = Bitmap.createScaledBitmap(scaled, scaled.width / 2, scaled.height / 2, true)
    }
    if (scaled.width != width || scaled.height != height) scaled = Bitmap.createScaledBitmap(scaled, width, height, true)
    val argb = IntArray(width * height)
    scaled.getPixels(argb, 0, width, 0, 0, width, height)
    return Pixels(argb, width, height)
}
