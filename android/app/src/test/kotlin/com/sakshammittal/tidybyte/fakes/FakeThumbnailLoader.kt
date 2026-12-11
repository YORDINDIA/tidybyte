package com.sakshammittal.tidybyte.fakes

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader

/** Returns what [thumbnail] and [analysisBitmap] give (null = failed load) and records every call. */
class FakeThumbnailLoader(
    var thumbnail: (MediaItem) -> ImageBitmap? = { null },
    var analysisBitmap: (MediaItem) -> Bitmap? = { null },
) : ThumbnailLoader {
    val loaded = mutableListOf<String>()
    val evicted = mutableListOf<String>()
    var clearCalls = 0
        private set

    override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap? {
        loaded += item.key
        return thumbnail(item)
    }

    override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap? = analysisBitmap(item)

    override fun evict(keys: Collection<String>) {
        evicted += keys
    }

    override fun clear() {
        clearCalls++
    }
}
