package com.sakshammittal.tidybyte.core.work.compression

import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import java.io.OutputStream

/** What a compression tool (Wave 5) plugs into [CompressionRunner]: one encode per item. */
interface Encoder {
    /** The journal's media type for every item of the batch. */
    val mediaType: CompressionMediaType

    /** The preset id that the journal stores, for example `high`. */
    val preset: String

    /**
     * Writes the compressed bytes of [original] to [out]. Keep the stored pixel orientation: the writer copies the
     * EXIF orientation tag. Throw to fail the item; the original is never touched.
     */
    suspend fun encode(original: MediaItem, out: OutputStream): EncodeResult
}

/** [mimeType]: the type of the bytes written, for example `image/jpeg`. */
data class EncodeResult(val mimeType: String)
