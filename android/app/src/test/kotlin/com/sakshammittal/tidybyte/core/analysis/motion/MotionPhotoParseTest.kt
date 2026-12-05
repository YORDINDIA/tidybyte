package com.sakshammittal.tidybyte.core.analysis.motion

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun parse(bytes: ByteArray) = MotionPhotoParser.parse(ArraySource(bytes))

    /** A JPEG with an optional EXIF APP1, an optional XMP APP1, a SOS header, a short scan and EOI. */
    private fun jpeg(xmp: String?, exif: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        fun app1(payload: ByteArray) {
            out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()))
            out.write(payload)
        }
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (exif) app1("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(8))
        if (xmp != null) app1(XMP_PREFIX + xmp.toByteArray(Charsets.UTF_8))
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00))
        out.write(ByteArray(24) { 3 })
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    /** An MP4-like buffer: a box size, then `ftyp` at offset 4. */
    private fun video(size: Int): ByteArray {
        val header = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".toByteArray(Charsets.US_ASCII)
        return header + ByteArray(size - header.size) { (it + 1).toByte() }
    }

    /** Builds a primary JPEG whose own size is written into its XMP Primary Length. Converges in a few passes. */
    private fun primaryWithLength(build: (Long) -> ByteArray): ByteArray {
        var length = 0L
        repeat(4) { length = build(length).size.toLong() }
        val result = build(length)
        check(result.size.toLong() == length) { "primary length did not converge" }
        return result
    }

    private fun xmp(attrs: String = "", elements: String = ""): String =
        """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="TidyByte test"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" $attrs>$elements</rdf:Description></rdf:RDF></x:xmpmeta>"""

    private fun directory(vararg items: String): String =
        "<Container:Directory><rdf:Seq>" + items.joinToString("") { "<rdf:li rdf:parseType=\"Resource\">$it</rdf:li>" } + "</rdf:Seq></Container:Directory>"

    private fun item(semantic: String, mime: String, length: Long, padding: Long = 0): String =
        """<Container:Item Item:Mime="$mime" Item:Semantic="$semantic" Item:Length="$length" Item:Padding="$padding"/>"""

    /** The Google-form XMP that scripts/fixtures/seed.py writes (`motion_xmp`), with primary Length 0. */
    private fun seedXmp(videoLength: Long): String = xmp(
        attrs = """GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="0"""",
        elements = directory(item("Primary", "image/jpeg", 0), item("MotionPhoto", "video/mp4", videoLength)),
    )

    private class ArraySource(private val bytes: ByteArray) : ByteSource {
        override val length: Long = bytes.size.toLong()

        override fun read(offset: Long, count: Int): ByteArray {
            val from = offset.toInt().coerceIn(0, bytes.size)
            return bytes.copyOfRange(from, (from + count).coerceAtMost(bytes.size))
        }
    }

    private companion object {
        val XMP_PREFIX = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
    }
}
