package com.sakshammittal.tidybyte.feature.cleanup.motionphotos

import android.content.Context
import com.sakshammittal.tidybyte.core.analysis.motion.ByteSource
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoParser
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPhotoStrip
import com.sakshammittal.tidybyte.core.analysis.motion.withMotionBytes
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Makes the still copy of a Motion Photo: the JPEG without the video. [openBytes] runs its block on the original bytes and
 * throws when they cannot be opened. [forContext] is the production wiring.
 */
class MotionPhotoEncoder(
    private val openBytes: (MediaItem, (ByteSource) -> EncodeResult?) -> EncodeResult?,
) : Encoder {
    override val mediaType = CompressionMediaType.MotionPhoto

    override fun preset(item: MediaItem): String = PRESET_STILL

    override suspend fun encode(original: MediaItem, out: File): EncodeResult? = withContext(Dispatchers.IO) {
        val scope = this
        openBytes(original) { bytes ->
            // A cancelled run stops at the next read, so a large copy does not run to the end.
            val checked = object : ByteSource by bytes {
                override fun read(offset: Long, count: Int): ByteArray {
                    scope.ensureActive()
                    return bytes.read(offset, count)
                }
            }
            writeStill(checked, out)
        }
    }

    /** Null when the bytes are no longer a Motion Photo: nothing to save, so the outcome is Skipped. */
    private fun writeStill(bytes: ByteSource, out: File): EncodeResult? {
        val info = MotionPhotoParser.parse(bytes) ?: return null
        out.outputStream().use { MotionPhotoStrip.write(bytes, info, it) }
        return EncodeResult("image/jpeg")
    }

    companion object {
        /** The iOS preset id for the still copy. */
        const val PRESET_STILL = "still"

        fun forContext(context: Context) = MotionPhotoEncoder { item, block -> context.withMotionBytes(item, block) }
    }
}
