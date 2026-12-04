package com.sakshammittal.tidybyte.core.designsystem.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader

/**
 * A thumbnail from [loader] at the measured size. Shows a neutral surface while it loads or when the load
 * fails: never a spinner per cell. Leaving composition or a new [item] cancels the load.
 */
@Composable
fun MediaThumbnail(
    item: MediaItem,
    loader: ThumbnailLoader,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var sizePx by remember { mutableIntStateOf(0) }
    val image by produceState<ImageBitmap?>(null, item.key, item.generationModified, sizePx, loader) {
        if (sizePx > 0) value = loader.load(item, sizePx)
    }
    Box(
        modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .onSizeChanged { sizePx = maxOf(it.width, it.height) },
    ) {
        image?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = contentScale) }
    }
}
