package com.sakshammittal.tidybyte.core.analysis.motion

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.ArraySource
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.directory
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.exifPayload
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.item
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.jpeg
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.parse
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.pixelFile
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.seedXmp
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.video
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.xmp
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Plain byte work. */
@RunWith(AndroidJUnit4::class)
class MotionPhotoStripTest {
    /** SAFE-10: the still is the original minus the video, byte for byte; its length is smaller by the video length. */
    @Test
    fun pixelStripRemovesExactlyTheVideo() {
        val video = video(40)
        val file = pixelFile(video)
        val info = parse(file)!!
        val out = strip(file, info)
        assertEquals(file.size - video.size, out.size)
        assertNull(parse(out))
        assertEquals(0xD8.toByte(), out[1])
    }

    @Test
    fun pixelStripKeepsTheExifSegmentAndDropsTheMotionXmp() {
        val file = pixelFile(video(40))
        val out = strip(file, parse(file)!!)
        assertTrue(indexOf(out, exifSegment()) >= 0)
        val xmp = xmpText(out)
        assertTrue(xmp.contains("GCamera:MicroVideo=\"0\""))
        assertFalse(xmp.contains("MicroVideoOffset"))
        assertFalse(xmp.contains("MicroVideoPresentationTimestampUs"))
    }

    @Test
    fun containerStripRemovesTheVideoItemAndKeepsThePrimary() {
        val video = video(40)
        val file = jpeg(seedXmp(videoLength = 40)) + video
        val info = parse(file)!!
        val out = strip(file, info)
        assertEquals(file.size - video.size, out.size)
        assertNull(parse(out))
        val xmp = xmpText(out)
        assertTrue(xmp.contains("GCamera:MotionPhoto=\"0\""))
        assertFalse(xmp.contains("Item:Semantic=\"MotionPhoto\""))
        assertTrue(xmp.contains("Item:Semantic=\"Primary\""))
    }

    @Test
    fun containerStripWithPaddingRemovesVideoAndPadding() {
        val video = video(40)
        val file = jpeg(xmp(elements = directory(item("Primary", "image/jpeg", 0), item("MotionPhoto", "video/mp4", 40, padding = 8)))) +
            video + ByteArray(8)
        val out = strip(file, parse(file)!!)
        assertEquals(file.size - video.size - 8, out.size)
        assertNull(parse(out))
    }

    @Test
    fun offsetOutsideTheFileGivesNoInfoToStrip() {
        val video = video(40)
        val file = jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${video.size + 1000}"""")) + video
        assertNull(parse(file))
    }

    @Test
    fun rewriteKeepsTheXmpLengthAndOtherProperties() {
        val original = seedXmp(videoLength = 40)
        val rewritten = MotionPhotoStrip.rewriteXmp(original)
        assertEquals(original.length, rewritten.length)
        assertTrue(rewritten.contains("GCamera:MotionPhotoVersion=\"1\""))
        assertTrue(rewritten.contains("Item:Semantic=\"Primary\""))
        assertTrue(rewritten.contains("GCamera:MotionPhoto=\"0\""))
        assertFalse(rewritten.contains("Item:Semantic=\"MotionPhoto\""))
    }

    @Test
    fun writeVideoCopiesOnlyTheEmbeddedVideo() {
        val video = video(40)
        val file = pixelFile(video)
        val out = ByteArrayOutputStream()
        MotionPhotoStrip.writeVideo(ArraySource(file), parse(file)!!, out)
        assertEquals(video.toList(), out.toByteArray().toList())
    }

    /** The tool keeps an earlier parse. A file rewritten in place since then must fail with IOException, not crash. */
    @Test
    fun writeVideoRejectsAnInfoFromAnEarlierVersionOfTheFile() {
        val original = pixelFile(video(400))
        val info = parse(original)!!
        val shrunk = pixelFile(video(40))
        for (changed in listOf(shrunk, jpeg(null, exif = true))) {
            assertThrows(IOException::class.java) { MotionPhotoStrip.writeVideo(ArraySource(changed), info, ByteArrayOutputStream()) }
        }
    }

    @Test
    fun writeRejectsAVideoStartOutsideTheFile() {
        val file = pixelFile(video(40))
        val stale = MotionPhotoInfo(videoOffsetFromEnd = file.size + 10L, videoLength = 40, presentationTimestampUs = null)
        assertThrows(IOException::class.java) { MotionPhotoStrip.write(ArraySource(file), stale, ByteArrayOutputStream()) }
    }

    private fun strip(file: ByteArray, info: MotionPhotoInfo): ByteArray {
        val out = ByteArrayOutputStream()
        MotionPhotoStrip.write(ArraySource(file), info, out)
        return out.toByteArray()
    }

    private fun xmpText(bytes: ByteArray): String {
        val segment = MotionPhotoParser.xmpSegment(ArraySource(bytes))
        assertNotNull("XMP segment missing", segment)
        return segment!!.xmp
    }

    private fun exifSegment(): ByteArray {
        val payload = exifPayload()
        val size = payload.size + 2
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()) + payload
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
