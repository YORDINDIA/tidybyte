package com.sakshammittal.tidybyte.feature.cleanup.videocompression

import com.sakshammittal.tidybyte.fakes.forAll
import com.sakshammittal.tidybyte.fakes.nextMediaItem
import com.sakshammittal.tidybyte.fakes.mediaItem
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 7996386 and COMP-10 as properties: never upscale, even sizes, and never more bits than the source or the preset. */
class VideoCompressionPolicyPropertyTest {
    @Test
    fun theTargetNeverUpscalesAndNeverRaisesTheBitrate() = forAll(cases = 2_000) { random, _ ->
        val item = random.nextMediaItem(1).copy(mimeType = "video/mp4", durationMs = random.nextLong(0, 7_200_000))
        val selected = VideoPreset.entries.random(random)
        val target = VideoCompressionPolicy.target(item, selected)
        val long = max(item.width, item.height)
        val short = min(item.width, item.height)
        assertTrue(target.preset.ordinal >= selected.ordinal)
        assertTrue(target.bitrate <= target.preset.bitrate)
        VideoCompressionPolicy.sourceBitrate(item)?.let { assertTrue("bitrate ${target.bitrate} > source $it", target.bitrate <= it) }
        val side = target.shortSide
        if (side == null) {
            assertTrue("no scale but $long > ${target.preset.longEdge}", long <= target.preset.longEdge || short == 0)
        } else {
            assertEquals(0, side % 2)
            assertTrue("upscaled $short to $side", side <= max(2, short))
            assertTrue(long > target.preset.longEdge)
        }
    }

    @Test
    fun anEstimateIsShownOnlyWhenItSaves() = forAll(cases = 2_000) { random, _ ->
        val item = random.nextMediaItem(1).copy(mimeType = "video/mp4", durationMs = random.nextLong(0, 7_200_000))
        val selected = VideoPreset.entries.random(random)
        if (VideoCompressionPolicy.showsEstimate(item, selected)) {
            assertTrue(VideoCompressionPolicy.estimate(item, selected) < item.sizeBytes)
        }
    }
}
