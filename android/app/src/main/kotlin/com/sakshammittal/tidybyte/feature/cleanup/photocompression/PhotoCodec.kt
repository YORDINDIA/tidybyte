package com.sakshammittal.tidybyte.feature.cleanup.photocompression

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.heifwriter.HeifWriter
import com.sakshammittal.tidybyte.core.analysis.motion.ByteSource
import com.sakshammittal.tidybyte.core.analysis.motion.withMotionBytes
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.write.MediaWriter
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * The photo encoder on the device (D6, iOS `PhotoCompressionService.encode`). ImageDecoder decodes the photo upright
 * and scaled in one bitmap; then HeifWriter writes HEIF, or the bitmap writes JPEG. A HEIF copy gets the EXIF dates
 * and GPS here, because ExifInterface cannot write HEIF afterwards; a JPEG copy gets them from the writer.
 *
 * Before any decode, the original is read with [openBytes]: a file whose XMP marks a Motion Photo, or that holds a video,
 * fails here whatever its name, because a still copy would lose its video. [openBytes] throws when the bytes cannot be
 * opened.
 */
class PhotoCodec(
    private val context: Context,
    private val format: PhotoFormat,
    private val openBytes: (MediaItem, (ByteSource) -> Boolean) -> Boolean = { item, block -> context.withMotionBytes(item, block) },
) : PhotoCompressor {
    private val writer = MediaWriter(context)

    override suspend fun compress(original: MediaItem, preset: PhotoPreset, out: File): String? = withContext(Dispatchers.Default) {
        if (PhotoCompressionPolicy.knownAnimationFormat(original)) throw IOException("Animation cannot be compressed as a still image")
        // The name rule (MediaQueries.isMotionPhoto) misses a renamed or Samsung Motion Photo: check the bytes themselves.
        if (withContext(Dispatchers.IO) { openBytes(original, PhotoCompressionPolicy::embedsMotion) }) {
            throw IOException("A Motion Photo cannot be compressed as a still image")
        }
        try {
            val exif = if (format == PhotoFormat.Heic || preset.targetBytes != null) exifOf(original) else null
            val target = preset.targetBytes
            if (target == null) {
                val bitmap = decode(original, preset.maxEdge ?: PhotoPreset.FULL_EDGE)
                try {
                    write(bitmap, preset.quality, exif, out)
                } finally {
                    bitmap.recycle()
                }
                return@withContext format.mimeType
            }
            // The writer adds the EXIF block to a JPEG after the search: keep room for it and the XMP dates.
            val budget = if (format == PhotoFormat.Jpeg) target - (exif?.size ?: 0) - XMP_ROOM else target
            var decoded: Pair<Int, Bitmap>? = null
            try {
                val fit = fitToSize(budget, max(original.width, original.height), { it.size.toLong() }) { edge, quality ->
                    ensureActive()
                    val bitmap = decoded?.takeIf { it.first == edge }?.second
                        ?: decode(original, edge).also { decoded?.second?.recycle(); decoded = edge to it }
                    bytes(bitmap, quality, exif)
                } ?: return@withContext null
                out.writeBytes(fit)
            } finally {
                decoded?.second?.recycle()
            }
            format.mimeType
        } catch (e: OutOfMemoryError) {
            // appScope has no handler for an Error: this item fails, not the app.
            throw IOException("Not enough memory to compress ${original.key}", e)
        }
    }

    /** Upright (ImageDecoder applies the EXIF orientation) and no longer than [edge]. */
    private fun decode(item: MediaItem, edge: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, item.uri)) { decoder, info, _ ->
            // WebP (and other containers) may share a MIME type between still and animated files.
            if (info.isAnimated) throw IOException("Animation cannot be compressed as a still image")
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val long = max(info.size.width, info.size.height)
            if (long > edge) {
                val scale = edge.toDouble() / long
                decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()))
            }
        }

    private fun write(bitmap: Bitmap, quality: Float, exif: ByteArray?, out: File) = when (format) {
        PhotoFormat.Heic -> heif(bitmap, quality, exif, out)
        PhotoFormat.Jpeg -> out.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, percent(quality), it)) { "JPEG encode failed" } }
    }

    private fun bytes(bitmap: Bitmap, quality: Float, exif: ByteArray?): ByteArray = when (format) {
        PhotoFormat.Jpeg -> ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, percent(quality), it) }.toByteArray()
        PhotoFormat.Heic -> {
            val file = File.createTempFile("heif", null, context.cacheDir)
            try {
                heif(bitmap, quality, exif, file)
                file.readBytes()
            } finally {
                file.delete()
            }
        }
    }

    // shortcut: no JPEG fallback when HeifWriter fails on a device that lists an HEVC encoder (SP9 decides D6), add one if QA sees it.
    private fun heif(bitmap: Bitmap, quality: Float, exif: ByteArray?, out: File) {
        HeifWriter.Builder(out.path, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP)
            .setQuality(percent(quality))
            .setMaxImages(1)
            .build()
            .use { heif ->
                heif.start()
                heif.addBitmap(bitmap)
                if (exif != null) heif.addExifData(0, exif, 0, exif.size)
                heif.stop(HEIF_TIMEOUT_MS)
            }
    }

    /** The EXIF dates and GPS of [original] as one `Exif\0\0` block: the writer's tags, read back from a 1 px JPEG. */
    private suspend fun exifOf(original: MediaItem): ByteArray? {
        val file = File.createTempFile("exif", ".jpg", context.cacheDir)
        try {
            val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            file.outputStream().use { pixel.compress(Bitmap.CompressFormat.JPEG, 50, it) }
            pixel.recycle()
            writer.copyMetadata(original, file, "image/jpeg")
            return exifSegment(file.readBytes())
        } finally {
            file.delete()
        }
    }

    private fun percent(quality: Float) = (quality * 100).roundToInt().coerceIn(0, 100)

    private companion object {
        const val XMP_ROOM = 1_024
        const val HEIF_TIMEOUT_MS = 60_000L
    }
}

/** One photo batch for `CompressionRunner`: each row with its preset. [onCannotFit]: a size limit the row cannot reach. */
class PhotoBatchEncoder(
    private val presets: Map<String, PhotoPreset>,
    private val compressor: PhotoCompressor,
    private val onCannotFit: (String) -> Unit,
) : Encoder {
    override val mediaType = CompressionMediaType.Photo

    override fun preset(item: MediaItem) = presets.getValue(item.key).id

    override suspend fun encode(original: MediaItem, out: File): EncodeResult? =
        compressor.compress(original, presets.getValue(original.key), out)?.let(::EncodeResult) ?: run {
            onCannotFit(original.key)
            null
        }
}
