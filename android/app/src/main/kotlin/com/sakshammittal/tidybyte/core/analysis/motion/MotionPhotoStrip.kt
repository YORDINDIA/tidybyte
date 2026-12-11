package com.sakshammittal.tidybyte.core.analysis.motion

import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import java.io.IOException
import java.io.OutputStream

/**
 * Writes a Motion Photo without its video: the bytes before the video start, with the XMP rewritten. [info] must come
 * from [MotionPhotoParser.parse] on the same [source].
 */
object MotionPhotoStrip {
    private const val CHUNK = 64 * 1024
    private val FLAG_ELEMENT = Regex("""(<\w+:(?:MotionPhoto|MicroVideo)\s*>\s*)1(\s*</\w+:(?:MotionPhoto|MicroVideo)\s*>)""")
    private val FLAG_ATTRIBUTE = Regex("""((?<![\w:.])\w+:(?:MotionPhoto|MicroVideo)\s*=\s*")1(")""")
    private val OFFSET_ATTRIBUTE = Regex("""\s+\w+:(?:MicroVideoOffset|MicroVideoPresentationTimestampUs|MotionPhotoPresentationTimestampUs)\s*=\s*"[^"]*"""")
    private val OFFSET_ELEMENT = Regex("""\s*<\w+:(?:MicroVideoOffset|MicroVideoPresentationTimestampUs|MotionPhotoPresentationTimestampUs)\s*>[^<]*</\w+:(?:MicroVideoOffset|MicroVideoPresentationTimestampUs|MotionPhotoPresentationTimestampUs)\s*>""")
    private val WRAP_OPEN = Regex("""<rdf:li\b[^>]*>\s*$""")
    private val WRAP_CLOSE = Regex("""^\s*</rdf:li>""")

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

    /**
     * Copies only the embedded video, for playback. [info] can come from an earlier parse, and the file can change in place
     * since then, so [source] is parsed again: a different result throws [IOException].
     */
    fun writeVideo(source: ByteSource, info: MotionPhotoInfo, out: OutputStream) {
        if (MotionPhotoParser.parse(source) != info) throw IOException("the file changed since it was parsed")
        val start = source.length - info.videoOffsetFromEnd
        copy(source, start, start + info.videoLength, out)
    }

    /**
     * The XMP without the video: the motion flags set to 0, the offsets and video timestamps blanked, and the video
     * `Container:Item` blanked with its `rdf:li` wrapper. Every other property is kept. The length does not change.
     */
    internal fun rewriteXmp(xmp: String): String {
        var out = FLAG_ELEMENT.replace(xmp) { it.groupValues[1] + "0" + it.groupValues[2] }
        out = FLAG_ATTRIBUTE.replace(out) { it.groupValues[1] + "0" + it.groupValues[2] }
        out = OFFSET_ATTRIBUTE.replace(out) { blank(it.value) }
        out = OFFSET_ELEMENT.replace(out) { blank(it.value) }
        return removeVideoItem(out)
    }

    private fun removeVideoItem(xmp: String): String {
        val item = MotionPhotoParser.containerItems(xmp).firstOrNull { MotionPhotoParser.value(it, "Semantic") == "MotionPhoto" }
            ?: return xmp
        val start = xmp.indexOf(item)
        val end = start + item.length
        val wrapOpen = WRAP_OPEN.find(xmp.substring(0, start))
        val wrapClose = WRAP_CLOSE.find(xmp.substring(end))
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
        if (from < 0 || from > to || to > source.length) throw IOException("range $from..$to is outside the file")
        var at = from
        while (at < to) {
            val bytes = source.read(at, minOf(CHUNK.toLong(), to - at).toInt())
            if (bytes.isEmpty()) throw IOException("short read at $at")
            out.write(bytes)
            at += bytes.size
        }
    }
}
