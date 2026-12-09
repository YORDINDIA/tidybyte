package com.sakshammittal.tidybyte.core.analysis.motion

import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import java.io.ByteArrayOutputStream

/** Synthetic Motion Photo files for the JVM tests. Real device files are QA's job (SP11). */
object MotionPhotoFixtures {
    /** The EXIF Make value that the strip tests check after a rewrite. */
    const val MAKE = "Tid"

    fun parse(bytes: ByteArray): MotionPhotoInfo? = MotionPhotoParser.parse(ArraySource(bytes))

    /** A JPEG with an optional EXIF APP1 (Make = [MAKE]), an optional XMP APP1, a SOS header, a short scan and EOI. */
    fun jpeg(xmp: String?, exif: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        fun app1(payload: ByteArray) {
            val size = payload.size + 2
            out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()))
            out.write(payload)
        }
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (exif) app1(exifPayload())
        if (xmp != null) app1(XMP_PREFIX + xmp.toByteArray(Charsets.UTF_8))
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00))
        out.write(ByteArray(24) { 3 })
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    /** The APP1 payload of an EXIF segment: one IFD0 entry, Make = [MAKE], little endian. */
    fun exifPayload(): ByteArray {
        val tiff = byteArrayOf(
            0x49, 0x49, 0x2A, 0, 8, 0, 0, 0, // "II", 42, IFD0 at offset 8
            1, 0, // one entry
            0x0F, 0x01, 2, 0, 4, 0, 0, 0, 0x54, 0x69, 0x64, 0, // Make, ASCII, 4 bytes inline "Tid"
            0, 0, 0, 0, // no next IFD
        )
        return "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff
    }

    /** An MP4-like buffer: a box size, then `ftyp` at offset 4. */
    fun video(size: Int): ByteArray {
        val header = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".toByteArray(Charsets.US_ASCII)
        return header + ByteArray(size - header.size) { (it + 1).toByte() }
    }

    /** A Pixel-form file: MicroVideo flags and MicroVideoOffset = the video length. */
    fun pixelFile(video: ByteArray, exif: Boolean = true): ByteArray {
        val xmp = xmp(attrs = """GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${video.size}" GCamera:MicroVideoPresentationTimestampUs="0"""")
        return jpeg(xmp, exif = exif) + video
    }

    /** Builds a primary JPEG whose own size is written into its XMP Primary Length. Converges in a few passes. */
    fun primaryWithLength(build: (Long) -> ByteArray): ByteArray {
        var length = 0L
        repeat(4) { length = build(length).size.toLong() }
        val result = build(length)
        check(result.size.toLong() == length) { "primary length did not converge" }
        return result
    }

    fun xmp(attrs: String = "", elements: String = ""): String =
        """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="TidyByte test"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" $attrs>$elements</rdf:Description></rdf:RDF></x:xmpmeta>"""

    fun directory(vararg items: String): String =
        "<Container:Directory><rdf:Seq>" + items.joinToString("") { "<rdf:li rdf:parseType=\"Resource\">$it</rdf:li>" } + "</rdf:Seq></Container:Directory>"

    fun item(semantic: String, mime: String, length: Long, padding: Long = 0): String =
        """<Container:Item Item:Mime="$mime" Item:Semantic="$semantic" Item:Length="$length" Item:Padding="$padding"/>"""

    /** The Google-form XMP that scripts/fixtures/seed.py writes (`motion_xmp`), with primary Length 0. */
    fun seedXmp(videoLength: Long): String = xmp(
        attrs = """GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="0"""",
        elements = directory(item("Primary", "image/jpeg", 0), item("MotionPhoto", "video/mp4", videoLength)),
    )

    private val XMP_PREFIX = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)

    class ArraySource(private val bytes: ByteArray) : ByteSource {
        override val length: Long = bytes.size.toLong()

        override fun read(offset: Long, count: Int): ByteArray {
            val from = offset.toInt().coerceIn(0, bytes.size)
            return bytes.copyOfRange(from, (from + count).coerceAtMost(bytes.size))
        }
    }
}
