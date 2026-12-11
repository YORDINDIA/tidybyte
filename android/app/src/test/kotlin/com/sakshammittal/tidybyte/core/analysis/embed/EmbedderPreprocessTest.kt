package com.sakshammittal.tidybyte.core.analysis.embed

import com.sakshammittal.tidybyte.core.analysis.image.areaResize
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The JVM half of the embedder: LiteRT itself runs only on a device (`EmbedderCalibrationTest`). */
class EmbedderPreprocessTest {
    @Test
    fun inputIsInterleavedRgbOver255() {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val grey = 0xFF333333.toInt()
        val expected = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0.2f, 0.2f, 0.2f)
        assertArrayEquals(expected, modelInput(intArrayOf(red, green, blue, grey), 2, 2, 2), 1e-6f)
    }

    @Test
    fun inputIsTheWholeFrameWithNoCrop() {
        // A 4 x 2 frame, black left half, white right half: both halves survive the resize to a square.
        val frame = IntArray(8) { if (it % 4 < 2) 0xFF000000.toInt() else -1 }
        val expected = floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f, 0f, 0f, 0f, 1f, 1f, 1f)
        assertArrayEquals(expected, modelInput(frame, 4, 2, 2), 1e-6f)
    }

    /** The input must stay the per-channel [areaResize] that `EmbedderCalibrationTest` measured, rounding included. */
    @Test
    fun inputEqualsThePerChannelAreaResize() {
        val random = Random(11)
        for ((width, height, side) in listOf(Triple(512, 384, 224), Triple(97, 131, 224), Triple(300, 200, 7))) {
            val argb = IntArray(width * height) { random.nextInt() }
            val channels = intArrayOf(16, 8, 0).map { shift ->
                areaResize(IntArray(argb.size) { (argb[it] shr shift) and 0xFF }, width, height, side, side)
            }
            val expected = FloatArray(side * side * 3) { channels[it % 3][it / 3] / 255f }
            assertArrayEquals("$width x $height to $side", expected, modelInput(argb, width, height, side), 0f)
        }
    }

    @Test
    fun l2NormalisedHasUnitLength() {
        assertArrayEquals(floatArrayOf(0.6f, 0.8f), l2Normalized(floatArrayOf(3f, 4f)), 1e-6f)
        assertNull(l2Normalized(floatArrayOf(0f, 0f)))
        assertNull(l2Normalized(floatArrayOf(Float.NaN, 1f)))
    }
}
