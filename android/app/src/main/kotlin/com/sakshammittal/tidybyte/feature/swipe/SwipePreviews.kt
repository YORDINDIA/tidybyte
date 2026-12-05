package com.sakshammittal.tidybyte.feature.swipe

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.graphics.createBitmap
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeCardDeck
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeContent
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeCounts
import com.sakshammittal.tidybyte.feature.swipe.session.DeckPreviewContent

// Studio previews in light, dark and Arabic. SwipeRenderTest renders the same screens in Robolectric.

@Preview(name = "Light", showBackground = true)
@Preview(name = "Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Preview(name = "Arabic", locale = "ar", showBackground = true)
internal annotation class SwipePreviews

private val sampleColors = listOf(0xFF6B8E5A, 0xFF3E6B8A, 0xFFB07A4F).map { it.toInt() }

private val sampleItems = (1L..3L).map { id ->
    val isVideo = id == 2L
    MediaItem(
        id = id,
        volume = "external_primary",
        displayName = "IMG_$id.jpg",
        relativePath = "DCIM/Camera/",
        bucketId = 1L,
        bucketName = "Camera",
        mimeType = if (isVideo) "video/mp4" else "image/jpeg",
        sizeBytes = id * 2_400_000,
        dateTakenMs = 1_700_000_000_000 + id * 86_400_000,
        dateModifiedMs = 1_700_000_000_000,
        width = 4000,
        height = 3000,
        orientation = 0,
        durationMs = if (isVideo) 12_000 else 0,
        isFavorite = id == 1L,
        generationModified = id,
    )
}

private val sampleLoader = object : ThumbnailLoader {
    override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap =
        createBitmap(4, 3)
            .apply { eraseColor(sampleColors[(item.id % sampleColors.size).toInt()]) }
            .asImageBitmap()

    override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int): Bitmap? = null

    override fun evict(keys: Collection<String>) = Unit

    override fun clear() = Unit
}

@SwipePreviews
@Composable
private fun SwipeHomePreview() {
    TidyTheme {
        SwipeHomeContent(
            counts = SwipeHomeCounts(
                total = 1284,
                reviewed = 312,
                marked = buildMap { SwipeFilter.NotSwipedYet.deckKey?.let { put(it, 14) } },
            ),
            default = SwipeFilter.NotSwipedYet,
            onStart = {},
            onPickDate = {},
            onPickAlbum = {},
        )
    }
}

@SwipePreviews
@Composable
private fun SwipeCardDeckPreview() {
    TidyTheme {
        Surface {
            SwipeCardDeck(
                cards = sampleItems.map { DeckCard(it) },
                canUndo = true,
                onDecide = { _, _ -> },
                onUndo = {},
                loader = sampleLoader,
                snackbar = remember { SnackbarHostState() },
                reduceMotion = false,
                hapticsEnabled = false,
                showZoomHint = false,
                onZoomHintShown = {},
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@SwipePreviews
@Composable
private fun DeckPreviewSessionPreview() {
    TidyTheme {
        DeckPreviewContent(SwipeFilter.AllMedia, sampleItems, AppSettings(), sampleLoader, onExit = {})
    }
}
