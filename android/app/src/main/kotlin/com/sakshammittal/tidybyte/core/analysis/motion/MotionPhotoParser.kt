package com.sakshammittal.tidybyte.core.analysis.motion

import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Random-access read of one file. [read] returns fewer bytes than [count] only at the end of the file. */
interface ByteSource {
    val length: Long

    fun read(offset: Long, count: Int): ByteArray
}

/** [ByteSource] over a file channel, read by position. */
class FileChannelSource(private val channel: FileChannel) : ByteSource {
    override val length: Long = channel.size()

    override fun read(offset: Long, count: Int): ByteArray {
        val buffer = ByteBuffer.allocate(count)
        var at = offset
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n < 0) break
            at += n
        }
        return buffer.array().copyOf(buffer.position())
    }
}

/**
 * Finds the embedded video of a Motion Photo JPEG from its XMP. Two forms are read: the Pixel `GCamera:MicroVideoOffset`
 * (video starts at file end minus the offset) and the `Container:Directory` items (Pixel 8 and later, Google, Samsung).
 *
 * Only the header segments before SOS are read. A candidate video start counts only when an `ftyp` box sits at start + 4.
 * shortcut: HEIC is not parsed, extended XMP (APP1 "extension") is not read, and Samsung SEFD trailers are covered only
 * by the `ftyp` check. Upgrade when QA finds a file these miss.
 */
object MotionPhotoParser {
    internal val XMP_PREFIX = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
    private val FTYP = "ftyp".toByteArray(Charsets.US_ASCII)
    private const val APP1 = 0xE1
    private const val SOS = 0xDA

    /** Null when [source] is not a Motion Photo JPEG, or when no video start matches the file. */
    fun parse(source: ByteSource): MotionPhotoInfo? {
        val xmp = xmpSegment(source)?.xmp ?: return null
        val items = containerItems(xmp)
        val flagged = value(xmp, "MotionPhoto") == "1" || value(xmp, "MicroVideo") == "1" ||
            items.any { value(it, "Semantic") == "MotionPhoto" }
        if (!flagged) return null
        val timestamp = (value(xmp, "MotionPhotoPresentationTimestampUs") ?: value(xmp, "MicroVideoPresentationTimestampUs"))
            ?.toLongOrNull()?.takeIf { it >= 0 } // -1 means no timestamp.
        val span = candidates(xmp, items, source.length).firstOrNull { isVideoAt(source, it) } ?: return null
        return MotionPhotoInfo(videoOffsetFromEnd = source.length - span.start, videoLength = span.length, presentationTimestampUs = timestamp)
    }

    private data class Span(val start: Long, val length: Long)

    /** Candidate video starts in order. The first one that passes [isVideoAt] wins. */
    private fun candidates(xmp: String, items: List<String>, fileLength: Long): List<Span> {
        if (items.isEmpty()) {
            val offset = value(xmp, "MicroVideoOffset")?.toLongOrNull() ?: return emptyList()
            return listOf(Span(fileLength - offset, offset))
        }
        val video = items.indexOfFirst { value(it, "Semantic") == "MotionPhoto" }
        if (video < 1) return emptyList()
        val length = size(items[video], "Length") ?: return emptyList()
        // Padding follows an item's data. The video is the last item, so it ends at file end less its padding.
        val fromEnd = Span(fileLength - (size(items[video], "Padding") ?: 0L) - length, length)
        // A known primary length gives the start from the front. A primary of length 0 is resolved from file length.
        val primary = size(items[0], "Length") ?: 0L
        if (primary == 0L) return listOf(fromEnd)
        val fromFront = items.take(video).sumOf { size(it, "Length") ?: 0L } + items.take(video).sumOf { size(it, "Padding") ?: 0L }
        return listOf(fromEnd, Span(fromFront, length))
    }

    private fun isVideoAt(source: ByteSource, span: Span): Boolean {
        if (span.start <= 0 || span.length <= 0 || span.length > source.length - span.start) return false
        return source.read(span.start + 4, FTYP.size).contentEquals(FTYP)
    }

    /** The XMP APP1 segment: its file offset, its total length with the marker, and its XMP text. */
    internal class XmpSegment(val offset: Long, val length: Int, val xmp: String)

    /** The first APP1 segment with the XMP prefix, read from the header before SOS. Null when there is none. */
    internal fun xmpSegment(source: ByteSource): XmpSegment? {
        if (source.length < 4 || !source.read(0, 2).contentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))) return null
        var pos = 2L
        while (pos + 4 <= source.length) {
            val head = source.read(pos, 4)
            val marker = head[1].toInt() and 0xFF
            if (head[0] != 0xFF.toByte() || marker == SOS) return null
            val length = ((head[2].toInt() and 0xFF) shl 8) or (head[3].toInt() and 0xFF)
            if (length < 2) return null
            // The prefix comes first, so an EXIF APP1 (often tens of KB with its thumbnail) is never read in full.
            if (marker == APP1 && length - 2 >= XMP_PREFIX.size && source.read(pos + 4, XMP_PREFIX.size).contentEquals(XMP_PREFIX)) {
                val start = pos + 4 + XMP_PREFIX.size
                val xmp = String(source.read(start, length - 2 - XMP_PREFIX.size), Charsets.UTF_8)
                return XmpSegment(pos, 2 + length, xmp)
            }
            pos += 2 + length
        }
        return null
    }

    private val CONTAINER_ITEM =
        Regex("""<Container:Item\b[^>]*/>|<Container:Item\b[^>]*>.*?</Container:Item>""", RegexOption.DOT_MATCHES_ALL)

    /** Each `Container:Item` element, self-closing or with children. */
    internal fun containerItems(xmp: String): List<String> = CONTAINER_ITEM.findAll(xmp).map { it.value }.toList()

    private fun size(text: String, local: String): Long? = value(text, local)?.toLongOrNull()?.takeIf { it >= 0 }

    /** The attribute-form and element-form patterns of one local name. Any prefix matches. */
    private fun patterns(local: String): Pair<Regex, Regex> {
        val name = "\\w+:$local"
        return Regex("""(?<![\w:.])$name\s*=\s*"([^"]*)"""") to Regex("""<$name\s*>\s*([^<]*?)\s*</""")
    }

    /** The patterns of every name [parse] reads, compiled once. Read-only, so parses on several threads can share it. */
    private val KNOWN = listOf(
        "MotionPhoto", "MicroVideo", "Semantic", "Length", "Padding", "MicroVideoOffset",
        "MotionPhotoPresentationTimestampUs", "MicroVideoPresentationTimestampUs",
    ).associateWith { patterns(it) }

    /** The value of an XMP property by local name, in attribute form or element form. Any prefix matches. */
    internal fun value(text: String, local: String): String? {
        val (attribute, element) = KNOWN[local] ?: patterns(local)
        return attribute.find(text)?.groupValues?.get(1) ?: element.find(text)?.groupValues?.get(1)
    }
}
