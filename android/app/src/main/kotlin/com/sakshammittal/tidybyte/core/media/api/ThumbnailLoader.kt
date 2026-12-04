package com.sakshammittal.tidybyte.core.media.api

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap

/** Loads thumbnails into an LRU cache keyed by (key, `generationModified`, size bucket). Null = the load failed. */
interface ThumbnailLoader {
    suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap?

    /** A software ARGB_8888 bitmap for analysis; not cached. */
    suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap?

    fun evict(keys: Collection<String>)

    /** Called from `onTrimMemory`. */
    fun clear()
}
