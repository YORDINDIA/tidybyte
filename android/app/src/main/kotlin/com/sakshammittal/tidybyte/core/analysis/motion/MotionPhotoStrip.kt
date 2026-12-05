package com.sakshammittal.tidybyte.core.analysis.motion

import androidx.exifinterface.media.ExifInterface
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Writes a Motion Photo without its video: the bytes before the video start, with the XMP rewritten. [info] must come
 * from [MotionPhotoParser.parse] on the same [source].
 */
object MotionPhotoStrip {
    private const val CHUNK = 64 * 1024

    /**
     * Default. Copies the bytes before the video and replaces the XMP APP1 segment by hand. Every other segment, EXIF
     * included, is copied unchanged. Throws [IOException] when a read fails or the XMP is missing.
     */
    fun write(source: ByteSource, info: MotionPhotoInfo, out: OutputStream) {
        val videoStart = source.length - info.videoOffsetFromEnd
        val segment = MotionPhotoParser.xmpSegment(source) ?: throw IOException("no XMP segment")
        val payload = MotionPhotoParser.XMP_PREFIX + rewriteXmp(segment.xmp).toByteArray(Charsets.UTF_8)
        val size = payload.size + 2 // Rewriting only shortens or keeps the XMP, so this stays within the 64 KB limit.
        copy(source, 0, segment.offset, out)
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()))
        out.write(payload)
        copy(source, segment.offset + segment.length, videoStart, out)
    }

    /** Copies only the embedded video, for playback. [info] must come from [MotionPhotoParser.parse] on the same [source]. */
    fun writeVideo(source: ByteSource, info: MotionPhotoInfo, out: OutputStream) {
        val start = source.length - info.videoOffsetFromEnd
        copy(source, start, start + info.videoLength, out)
    }

    /**
     * SP13 variant, not the default (AGENTS.md: a platform behaviour waits for its spike). Writes the bytes before the video
     * to [file], then `ExifInterface.TAG_XMP` replaces the XMP. ExifInterface 1.4.x writes into the existing XMP segment.
     */
    fun writeWithExifInterface(source: ByteSource, info: MotionPhotoInfo, file: File) {
        val videoStart = source.length - info.videoOffsetFromEnd
        val segment = MotionPhotoParser.xmpSegment(source) ?: throw IOException("no XMP segment")
        FileOutputStream(file).use { copy(source, 0, videoStart, it) }
        val exif = ExifInterface(file)
        exif.setAttribute(ExifInterface.TAG_XMP, rewriteXmp(segment.xmp))
        exif.saveAttributes()
    }

    /**
     * The XMP without the video: the motion flags set to 0, the offsets and video timestamps blanked, and the video
     * `Container:Item` blanked with its `rdf:li` wrapper. Every other property is kept. The length does not change.
     */
    internal fun rewriteXmp(xmp: String): String {
        var out = Regex("""(<\w+:(?:MotionPhoto|MicroVideo)\s*>\s*)1(\s*</\w+:(?:MotionPhoto|MicroVideo)\s*>)""")
            .replace(xmp) { it.groupValues[1] + "0" + it.groupValues[2] }
        out = Regex("""((?<![\w:.])\w+:(?:MotionPhoto|MicroVideo)\s*=\s*")1(")""")
            .replace(out) { it.groupValues[1] + "0" + it.groupValues[2] }
        out = Regex("""\s+\w+:(?:MicroVideoOffset|MicroVideoPresentationTimestampUs|MotionPhotoPresentationTimestampUs)\s*=\s*"[^"]*"""")
            .replace(out) { blank(it.value) }
        out = Regex("""\s*<\w+:(?:MicroVideoOffset|MicroVideoPresentationTimestampUs|MotionPhotoPresentationTimestampUs)\s*>[^<]*</\w+:(?:MicroVideoOffset|MicroVideoPresentationTimestampUs|MotionPhotoPresentationTimestampUs)\s*>""")
            .replace(out) { blank(it.value) }
        return removeVideoItem(out)
    }

    private fun removeVideoItem(xmp: String): String {
        val item = MotionPhotoParser.containerItems(xmp).firstOrNull { MotionPhotoParser.value(it, "Semantic") == "MotionPhoto" }
            ?: return xmp
        val start = xmp.indexOf(item)
        val end = start + item.length
        val wrapOpen = Regex("""<rdf:li\b[^>]*>\s*$""").find(xmp.substring(0, start))
        val wrapClose = Regex("""^\s*</rdf:li>""").find(xmp.substring(end))
        return if (wrapOpen != null && wrapClose != null) {
            blankRange(xmp, wrapOpen.range.first, end + wrapClose.value.length)
        } else {
            blankRange(xmp, start, end)
        }
    }

    /** Spaces keep the XMP the same length, so the APP1 segment and the file offsets stay valid. XML ignores the spaces. */
    private fun blank(text: String): String = " ".repeat(text.length)

    private fun blankRange(text: String, from: Int, to: Int): String =
        text.substring(0, from) + blank(text.substring(from, to)) + text.substring(to)

    private fun copy(source: ByteSource, from: Long, to: Long, out: OutputStream) {
        var at = from
        while (at < to) {
            val bytes = source.read(at, minOf(CHUNK.toLong(), to - at).toInt())
            if (bytes.isEmpty()) throw IOException("short read at $at")
            out.write(bytes)
            at += bytes.size
        }
    }
}
