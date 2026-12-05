package com.sakshammittal.tidybyte.core.work.compression

import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.File

/** What a compression tool plugs into [CompressionRunner]: one encode per item. */
interface Encoder {
    /** The journal's media type for every item of the batch. */
    val mediaType: CompressionMediaType

    /** The preset id that the journal stores for [item], for example `high` or `720p` (the iOS ids). Each row has its own. */
    fun preset(item: MediaItem): String

    /**
     * Writes the compressed copy of [original] to [out], an empty file (HeifWriter and Transformer write to a path).
     * A re-encoded photo has upright pixels: the writer copies the EXIF dates and GPS, never the orientation tag.
     * Return null when there is nothing to save, for example a size limit that cannot be reached: the outcome is
     * `Skipped`. Throw to fail the item. The original is never touched. [CompressionRunner.stop] cancels the call.
     */
    suspend fun encode(original: MediaItem, out: File): EncodeResult?
}

/** [mimeType]: the type of the bytes written, for example `image/jpeg`. */
data class EncodeResult(val mimeType: String)
