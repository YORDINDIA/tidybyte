package com.sakshammittal.tidybyte.feature.cleanup.photocompression

import android.media.MediaFormat
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.analysis.motion.ByteSource
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoParser
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.platform.Formatters
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * A photo preset (iOS `PhotoCompressionPreset`, PRD §3.3). [maxEdge] null: full size, up to [FULL_EDGE].
 * [targetBytes]: max-size mode, which searches the size and the quality (iOS `maxSize(megabytes:)`).
 */
data class PhotoPreset(val id: String, val maxEdge: Int?, val quality: Float, val targetBytes: Long? = null) {
    companion object {
        /**
         * The longest edge of full size (iOS `fullResolutionMaxPixelSize`, COMP-06): a 48 MP photo decodes to ~195 MB,
         * 6144 x 4608 to ~113 MB.
         */
        const val FULL_EDGE = 6144

        val High = PhotoPreset("high", null, 0.8f)
        val Balanced = PhotoPreset("balanced", 3024, 0.6f)
        val SpaceSaver = PhotoPreset("space", 2048, 0.5f)
        val qualities = listOf(High, Balanced, SpaceSaver)

        /** The "Max File Size" choices in MB. */
        val maxSizesMb = listOf(1.0, 2.0, 3.0, 4.5, 5.0, 10.0)

        fun maxSize(megabytes: Double): PhotoPreset = (megabytes * 1_000_000).toLong().let { PhotoPreset("max-$it", null, 0.9f, it) }

        /** The preset of a stored id (`defaultPhotoCompressionPreset`), or null. */
        fun of(id: String?): PhotoPreset? = qualities.firstOrNull { it.id == id }
            ?: id?.removePrefix("max-")?.takeIf { it != id }?.toLongOrNull()?.let { maxSize(it / 1_000_000.0) }
    }
}

@StringRes
internal fun PhotoPreset.labelRes(): Int? = when (this) {
    PhotoPreset.High -> R.string.high_quality
    PhotoPreset.Balanced -> R.string.balanced
    PhotoPreset.SpaceSaver -> R.string.space_saver
    else -> null
}

@StringRes
internal fun PhotoPreset.descriptionRes(): Int = when (this) {
    PhotoPreset.High -> R.string.platform_re_encode_to_heic_full_resolution
    PhotoPreset.Balanced -> R.string.resize_to_3k_good_savings
    PhotoPreset.SpaceSaver -> R.string.resize_to_2k_maximum_savings
    else -> R.string.smallest_change_that_fits_the_size_limit
}

/** "Balanced", or "Max 2 MB". */
@Composable
internal fun PhotoPreset.label(): String =
    labelRes()?.let { stringResource(it) } ?: stringResource(R.string.max_x, Formatters.fileSize(LocalContext.current, targetBytes ?: 0))

/** The photo list rules (iOS `PhotoCompressionPolicy`, PRD §3.3). */
object PhotoCompressionPolicy {
    const val MIN_MB = 2
    private const val MIN_BYTES = MIN_MB * 1_000_000L

    /** Already efficient: a guess of savings would promise what rarely happens. */
    private val EFFICIENT = setOf("image/heic", "image/heif", "image/avif", "image/webp")

    /**
     * Every photo that can be compressed: not a motion photo (a re-encode loses the video). Known animation formats
     * never enter the still-image picker. The app's own copies and the originals of COMP-16 are left out before this.
     */
    fun listed(photos: List<MediaItem>): List<MediaItem> =
        photos.filter { !it.isVideo && !MediaQueries.isMotionPhoto(it) && !knownAnimationFormat(it) }

    private val animationTypes = setOf(
        "image/gif", "image/apng", "image/avif-sequence", "image/heif-sequence", "image/heic-sequence",
    )
    private val animationExtensions = setOf("gif", "apng", "avifs", "heifs", "heics")

    internal fun knownAnimationFormat(item: MediaItem): Boolean =
        item.mimeType.lowercase() in animationTypes ||
            item.displayName.substringAfterLast('.', "").lowercase() in animationExtensions

    /**
     * True when [source] carries a video a still copy would lose: its XMP marks it as a Motion Photo (Pixel `MicroVideo`,
     * `MotionPhoto` or a `MotionPhoto` container item), even when the video cannot be located, or [embedsVideo] finds a
     * video inside it. Wider than [MotionPhotoParser.parse] on purpose: a doubt keeps the original.
     */
    fun embedsMotion(source: ByteSource): Boolean {
        val xmp = MotionPhotoParser.xmpSegment(source)?.xmp
        val flagged = xmp != null && (
            MotionPhotoParser.value(xmp, "MotionPhoto") == "1" || MotionPhotoParser.value(xmp, "MicroVideo") == "1" ||
                MotionPhotoParser.containerItems(xmp).any { MotionPhotoParser.value(it, "Semantic") == "MotionPhoto" }
            )
        return flagged || embedsVideo(source)
    }

    /**
     * True when an MP4 or QuickTime `ftyp` box (a small big-endian box size, then `ftyp`) sits anywhere in [source] but at
     * offset 4, where a HEIF or AVIF file keeps its own. This finds the video of a Motion Photo the XMP does not mark: a
     * Samsung trailer (`MotionPhoto_Data`), a HEIC Motion Photo (an `mpvd` box or an appended MP4), or any appended clip.
     * The whole file is read once, in chunks.
     */
    internal fun embedsVideo(source: ByteSource): Boolean {
        var offset = 0L
        var carry = ByteArray(0)
        while (offset < source.length) {
            val chunk = source.read(offset, SCAN_CHUNK)
            if (chunk.isEmpty()) break
            val window = carry + chunk
            val base = offset - carry.size
            // i is the index of the `f` of `ftyp`; the 4 bytes before it are the box size.
            for (i in 4..window.size - 4) {
                if (window[i] != F || window[i + 1] != T || window[i + 2] != Y || window[i + 3] != P) continue
                if (base + i == 4L) continue
                val size = window.boxSize(i - 4)
                if (size in 8..MAX_FTYP_BYTES) return true
            }
            // The last 7 bytes can start a size and `ftyp` that ends in the next chunk.
            carry = window.copyOfRange(maxOf(0, window.size - 7), window.size)
            offset += chunk.size
        }
        return false
    }

    private fun ByteArray.boxSize(at: Int): Long =
        ((this[at].toLong() and 0xFF) shl 24) or ((this[at + 1].toLong() and 0xFF) shl 16) or
            ((this[at + 2].toLong() and 0xFF) shl 8) or (this[at + 3].toLong() and 0xFF)

    private const val SCAN_CHUNK = 256 * 1024
    private const val MAX_FTYP_BYTES = 4_096L
    private const val F = 'f'.code.toByte()
    private const val T = 't'.code.toByte()
    private const val Y = 'y'.code.toByte()
    private const val P = 'p'.code.toByte()

    /** The list without Show All: 2 MB or more and not HEIF, AVIF or WebP. An unknown size (0) shows only with Show All. */
    fun shrinks(item: MediaItem): Boolean = item.sizeBytes >= MIN_BYTES && !isEfficient(item)

    fun isEfficient(item: MediaItem): Boolean = item.mimeType.lowercase() in EFFICIENT

    /** Max-size mode leaves a photo already at or under its limit as it is: no copy, no journal row. */
    fun alreadyUnder(item: MediaItem, preset: PhotoPreset): Boolean = preset.targetBytes?.let { item.sizeBytes in 1..it } == true

    /**
     * A quick guess for the row (iOS `estimateSize`): the size scaled by the quality and, when it shrinks, by the area.
     * A limit is its own guess.
     */
    fun estimate(item: MediaItem, preset: PhotoPreset): Long {
        preset.targetBytes?.let { return min(it, item.sizeBytes) }
        var factor = preset.quality.toDouble()
        val long = max(item.width, item.height)
        preset.maxEdge?.let { edge -> if (long > edge) factor *= (edge.toDouble() / long).let { it * it } }
        return (item.sizeBytes * min(factor, 1.0)).toLong()
    }

    /** The guess is shown only when it promises savings, and not for HEIF without a limit. */
    fun showsEstimate(item: MediaItem, preset: PhotoPreset): Boolean =
        estimate(item, preset) < item.sizeBytes && (!isEfficient(item) || preset.targetBytes != null)
}

/** The photo order (iOS `PhotoCompressionSortOrder`), saved in `photoCompressionSortOrder`. */
enum class PhotoSort(val raw: String, @param:StringRes val label: Int) {
    RecentlyAdded("recentlyAdded", R.string.recently_added),
    DateTaken("dateTaken", R.string.date_taken),
    LargestFirst("largestFirst", R.string.largest_first);

    fun sort(items: List<MediaItem>): List<MediaItem> = when (this) {
        // MediaItem has no DATE_ADDED: _ID grows with each insert, so it is the order of adding.
        RecentlyAdded -> items.sortedByDescending { it.id }
        DateTaken -> items.sortedWith(compareByDescending<MediaItem> { it.dateMs }.thenByDescending { it.id })
        LargestFirst -> items.sortedWith(compareByDescending<MediaItem> { it.sizeBytes }.thenByDescending { it.id })
    }

    companion object {
        fun of(raw: String?): PhotoSort = entries.firstOrNull { it.raw == raw } ?: RecentlyAdded
    }
}

/** The output format (D6). The copy's extension follows [mimeType]: MediaStore adds it. */
enum class PhotoFormat(val mimeType: String) {
    Heic("image/heic"),
    Jpeg("image/jpeg");

    companion object {
        /** D6: HEIF when the device has an HEIC or HEVC encoder ([encoderTypes] lower case), else JPEG. */
        fun choose(encoderTypes: Set<String>): PhotoFormat =
            if (MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC in encoderTypes || MediaFormat.MIMETYPE_VIDEO_HEVC in encoderTypes) Heic else Jpeg
    }
}

/** Encodes one photo with one preset. The real one is [PhotoCodec]; tests use a fake. */
fun interface PhotoCompressor {
    /** Writes the copy of [original] at [preset] to [out] and returns its MIME type, or null when the limit is not reachable. */
    suspend fun compress(original: MediaItem, preset: PhotoPreset, out: File): String?
}

/** The longest edges the max-size search tries (iOS `targetDimensionSteps`), none over the photo's own [longEdge]. */
internal fun searchEdges(longEdge: Int): List<Int> =
    listOf(PhotoPreset.FULL_EDGE, 4032, 3024, 2048, 1536, 1024).map { if (longEdge > 0) min(it, longEdge) else it }.distinct()

/**
 * Max-size mode (iOS `encode(_:toMaxBytes:at:)`): the highest quality at the largest edge whose output is at or under
 * [maxBytes]. For each edge of [searchEdges]: quality 0.9 first, then 0.3, then 4 halvings between them. Null when even
 * the smallest edge at 0.3 is over the limit.
 */
internal suspend fun <T> fitToSize(maxBytes: Long, longEdge: Int, sizeOf: (T) -> Long, encode: suspend (edge: Int, quality: Float) -> T): T? {
    for (edge in searchEdges(longEdge)) {
        val best = encode(edge, 0.9f)
        if (sizeOf(best) <= maxBytes) return best
        var fit = encode(edge, 0.3f)
        if (sizeOf(fit) > maxBytes) continue
        var low = 0.3f
        var high = 0.9f
        repeat(4) {
            val mid = (low + high) / 2
            val result = encode(edge, mid)
            if (sizeOf(result) <= maxBytes) {
                low = mid
                fit = result
            } else {
                high = mid
            }
        }
        return fit
    }
    return null
}

/**
 * The `Exif\0\0` block of the first APP1 segment of [jpeg], as `HeifWriter.addExifData` takes it, or null. Stops at
 * the image data (SOS).
 */
internal fun exifSegment(jpeg: ByteArray): ByteArray? {
    if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return null
    var at = 2
    while (at + 4 <= jpeg.size && jpeg[at] == 0xFF.toByte()) {
        val marker = jpeg[at + 1].toInt() and 0xFF
        if (marker == 0xDA) return null
        val length = ((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF)
        val start = at + 4
        val end = at + 2 + length
        if (length < 2 || end > jpeg.size) return null
        if (marker == 0xE1 && end - start >= EXIF.size && EXIF.indices.all { jpeg[start + it] == EXIF[it] }) return jpeg.copyOfRange(start, end)
        at = end
    }
    return null
}

private val EXIF = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
