package com.sakshammittal.tidybyte.core.analysis.motion

import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.directory
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.item
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.jpeg
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.parse
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.primaryWithLength
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.seedXmp
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.video
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoFixtures.xmp
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MotionPhotoParseTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun pixelOffsetAttributeForm() {
        val video = video(40)
        val file = jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="40" GCamera:MicroVideoPresentationTimestampUs="1234567""""))
        val info = parse(file + video)!!
        assertEquals(40L, info.videoLength)
        assertEquals(40L, info.videoOffsetFromEnd)
        assertEquals(1234567L, info.presentationTimestampUs)
    }

    @Test
    fun pixelOffsetElementForm() {
        val video = video(40)
        val elements = "<GCamera:MicroVideo>1</GCamera:MicroVideo><GCamera:MicroVideoOffset>40</GCamera:MicroVideoOffset>"
        val info = parse(jpeg(xmp(elements = elements)) + video)!!
        assertEquals(40L, info.videoLength)
        assertEquals(40L, info.videoOffsetFromEnd)
    }

    @Test
    fun seedContainerFormWithPrimaryLengthZero() {
        // The same XMP shape as scripts/fixtures/seed.py motion_xmp: primary Length 0, video Length, Padding 0.
        val video = video(40)
        val file = jpeg(seedXmp(videoLength = 40)) + video
        val info = parse(file)!!
        assertEquals(40L, info.videoLength)
        assertEquals(40L, info.videoOffsetFromEnd)
        assertEquals(0L, info.presentationTimestampUs)
    }

    @Test
    fun samsungFormWithoutGoogleFlagIsAccepted() {
        val video = video(40)
        val file = jpeg(xmp(elements = directory(item("Primary", "image/jpeg", 0), item("MotionPhoto", "video/mp4", 40)))) + video
        val info = parse(file)!!
        assertEquals(40L, info.videoLength)
        assertEquals(40L, info.videoOffsetFromEnd)
        assertNull(info.presentationTimestampUs)
    }

    @Test
    fun paddingAfterVideoMovesStartFromEnd() {
        val video = video(40)
        val file = jpeg(xmp(elements = directory(item("Primary", "image/jpeg", 0), item("MotionPhoto", "video/mp4", 40, padding = 8)))) +
            video + ByteArray(8)
        val info = parse(file)!!
        assertEquals(40L, info.videoLength)
        assertEquals(48L, info.videoOffsetFromEnd)
    }

    @Test
    fun trailerAfterVideoIsFoundFromFrontWhenPrimaryLengthIsKnown() {
        // 16 bytes after the video (a Samsung-style trailer). The end-based start misses the ftyp box, so the front start wins.
        val video = video(40)
        val file = primaryWithLength { primaryLength ->
            jpeg(xmp(elements = directory(item("Primary", "image/jpeg", primaryLength), item("MotionPhoto", "video/mp4", 40))))
        }.let { it + video + ByteArray(16) { 9 } }
        val info = parse(file)!!
        assertEquals(40L, info.videoLength)
        assertEquals(56L, info.videoOffsetFromEnd)
    }

    @Test
    fun ultraHdrThreeItemsWithPrimaryLengthZero() {
        val gain = ByteArray(50) { 7 }
        val video = video(40)
        val file = jpeg(xmp(elements = directory(item("Primary", "image/jpeg", 0), item("GainMap", "image/jpeg", 50), item("MotionPhoto", "video/mp4", 40)))) +
            gain + video
        val info = parse(file)!!
        assertEquals(40L, info.videoLength)
        assertEquals(40L, info.videoOffsetFromEnd)
    }

    @Test
    fun ultraHdrThreeItemsWithPrimaryLengthKnown() {
        // The front start must add the gain map, not stop at the primary.
        val gain = ByteArray(50) { 7 }
        val video = video(40)
        val file = primaryWithLength { primaryLength ->
            jpeg(xmp(elements = directory(item("Primary", "image/jpeg", primaryLength), item("GainMap", "image/jpeg", 50), item("MotionPhoto", "video/mp4", 40))))
        }.let { it + gain + video }
        val info = parse(file)!!
        assertEquals(40L, info.videoLength)
        assertEquals(40L, info.videoOffsetFromEnd)
    }

    @Test
    fun offsetOutsideFileIsRejected() {
        val video = video(40)
        val beyond = jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${video.size + 1000}"""")) + video
        assertNull(parse(beyond))
        val huge = jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="99999999999999999999"""")) + video
        assertNull(parse(huge))
    }

    @Test
    fun offsetPointingAtNonVideoIsRejected() {
        val notVideo = ByteArray(40) { 1 }
        assertNull(parse(jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="40"""")) + notVideo))
    }

    @Test
    fun containerItemWithoutMotionPhotoSemanticIsRejected() {
        val video = video(40)
        val file = jpeg(xmp(elements = directory(item("Primary", "image/jpeg", 0)))) + video
        assertNull(parse(file))
    }

    @Test
    fun xmpWithoutMotionFlagIsRejected() {
        val video = video(40)
        assertNull(parse(jpeg(xmp(attrs = """GCamera:MicroVideoOffset="40"""")) + video))
    }

    @Test
    fun jpegWithoutXmpIsRejected() {
        assertNull(parse(jpeg(null) + video(40)))
    }

    @Test
    fun nonJpegIsRejected() {
        assertNull(parse(ByteArray(64) { 0x89.toByte() }))
    }

    @Test
    fun zeroLengthSegmentStopsTheWalk() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0, 0) + ByteArray(40)
        assertNull(parse(bytes))
    }

    @Test
    fun negativeTimestampMeansNoTimestamp() {
        val info = parse(jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="40" GCamera:MicroVideoPresentationTimestampUs="-1"""")) + video(40))!!
        assertNull(info.presentationTimestampUs)
    }

    @Test
    fun exifSegmentBeforeXmpIsSkipped() {
        val info = parse(jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="40"""", ), exif = true) + video(40))!!
        assertEquals(40L, info.videoLength)
    }

    /** The EXIF APP1 often holds a thumbnail of tens of KB. Only its first bytes are read to see that it is not XMP. */
    @Test
    fun aLargeExifSegmentIsNotReadInFull() {
        val payload = MotionPhotoFixtures.exifPayload() + ByteArray(30_000)
        val size = payload.size + 2
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()) + payload
        val withXmp = jpeg(xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="40""""))
        val file = withXmp.copyOfRange(0, 2) + exif + withXmp.copyOfRange(2, withXmp.size) + video(40)
        val reads = mutableListOf<Int>()
        val source = object : ByteSource by MotionPhotoFixtures.ArraySource(file) {
            override fun read(offset: Long, count: Int): ByteArray {
                reads += count
                return MotionPhotoFixtures.ArraySource(file).read(offset, count)
            }
        }
        assertEquals(40L, MotionPhotoParser.parse(source)!!.videoLength)
        assertTrue(reads.toString(), reads.all { it < payload.size })
    }

    @Test
    fun fileChannelSourceGivesTheSameResult() {
        val file = File(tmp.newFolder(), "PXL_TEST.MP.jpg")
        file.writeBytes(jpeg(seedXmp(videoLength = 40)) + video(40))
        RandomAccessFile(file, "r").use { raf ->
            val info = MotionPhotoParser.parse(FileChannelSource(raf.channel))!!
            assertEquals(40L, info.videoLength)
            assertEquals(40L, info.videoOffsetFromEnd)
        }
    }
}
