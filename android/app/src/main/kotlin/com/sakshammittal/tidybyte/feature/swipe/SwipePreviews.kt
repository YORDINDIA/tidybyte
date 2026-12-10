package com.sakshammittal.tidybyte.feature.swipe

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.graphics.createBitmap
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeCardDeck
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeGesturePreview
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeContent
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeCounts
import com.sakshammittal.tidybyte.feature.swipe.album.AlbumPickerContent
import com.sakshammittal.tidybyte.feature.swipe.completion.MarkedItemsReviewContent
import com.sakshammittal.tidybyte.feature.swipe.completion.SessionCompletion
import com.sakshammittal.tidybyte.feature.swipe.session.ExitDialog
import com.sakshammittal.tidybyte.feature.swipe.session.WorstShotsRetryNotice
import com.sakshammittal.tidybyte.feature.swipe.session.LoadingRing
import com.sakshammittal.tidybyte.feature.swipe.session.SessionEnd
import com.sakshammittal.tidybyte.feature.swipe.session.SessionEndPanel
import com.sakshammittal.tidybyte.feature.swipe.session.SessionScaffold
import com.sakshammittal.tidybyte.feature.swipe.session.SessionStats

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
private fun SwipeSessionPreview() {
    TidyTheme {
        val snackbar = remember { SnackbarHostState() }
        SessionScaffold(12, 240, marked = 3, onReview = {}, onExit = {}, error = null, onRetry = {}, onDismissError = {}, snackbar = snackbar) {
            SwipeCardDeck(
                cards = sampleItems.map { DeckCard(it) },
                canUndo = true,
                onDecide = { _, _ -> },
                onUndo = {},
                loader = sampleLoader,
                snackbar = snackbar,
                reduceMotion = false,
                hapticsEnabled = false,
                showZoomHint = false,
                onZoomHintShown = {},
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** A Worst Shots or Largest First deck: the same frame as the session, with the review reason when there is one. */
@Composable
private fun SwipeDeckFramePreview(reviewReason: String?) {
    TidyTheme {
        val snackbar = remember { SnackbarHostState() }
        SessionScaffold(1, sampleItems.size, marked = 0, onReview = {}, onExit = {}, error = null, onRetry = {}, onDismissError = {}, snackbar = snackbar) {
            SwipeCardDeck(
                cards = sampleItems.map { DeckCard(it) },
                canUndo = false,
                onDecide = { _, _ -> },
                onUndo = {},
                loader = sampleLoader,
                snackbar = snackbar,
                reduceMotion = false,
                hapticsEnabled = false,
                showZoomHint = false,
                onZoomHintShown = {},
                modifier = Modifier.fillMaxSize(),
                reviewReason = reviewReason,
            )
        }
    }
}

@SwipePreviews
@Composable
private fun WorstShotsScanningPreview() {
    TidyTheme {
        SessionScaffold(0, 0, marked = 0, onReview = null, onExit = {}, error = null, onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() }) {
            LoadingRing(0.4f, Modifier.align(Alignment.Center))
        }
    }
}

@SwipePreviews
@Composable
private fun WorstShotsLibraryChangedPreview() {
    TidyTheme {
        SessionScaffold(0, 0, marked = 0, onReview = null, onExit = {}, error = null, onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() }) {
            WorstShotsRetryNotice(R.string.your_library_changed_during_analysis_try_worst_shots_again, onTryAgain = {}, modifier = Modifier.align(Alignment.Center))
        }
    }
}

@SwipePreviews
@Composable
private fun WorstShotsDeckPreview() = SwipeDeckFramePreview(reviewReason = "Blurry")

@SwipePreviews
@Composable
private fun LargestFirstLoadingPreview() {
    TidyTheme {
        SessionScaffold(0, 0, marked = 0, onReview = null, onExit = {}, error = null, onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() }) {
            LoadingRing(null, Modifier.align(Alignment.Center))
        }
    }
}

@SwipePreviews
@Composable
private fun LargestFirstDeckPreview() = SwipeDeckFramePreview(reviewReason = null)

@SwipePreviews
@Composable
private fun SwipeCompletionReviewPreview() {
    TidyTheme {
        SessionScaffold(0, 0, marked = 3, onReview = null, onExit = null, error = "Disk full", onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() }) {
            SessionCompletion(
                markedCount = 3, marked = sampleItems, loader = sampleLoader, moveFolders = listOf("Pictures/Trips/", "Pictures/Trips/"),
                stats = SessionStats(kept = 14, filed = 2, skipped = 3), cardsRemain = true, busy = false,
                onReview = {}, onDelete = {}, onKeepAll = {}, onResume = {}, onStartAnother = {}, onCleanup = {},
            )
        }
    }
}

@SwipePreviews
@Composable
private fun SwipeCompletionDonePreview() {
    TidyTheme {
        SessionScaffold(0, 0, marked = 0, onReview = null, onExit = null, error = null, onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() }) {
            SessionCompletion(
                markedCount = 0, marked = emptyList(), loader = sampleLoader, moveFolders = emptyList(),
                stats = SessionStats(kept = 14, filed = 2, skipped = 3, deleted = 6, deletedBytes = 48_000_000), cardsRemain = false, busy = false,
                onReview = {}, onDelete = {}, onKeepAll = {}, onResume = {}, onStartAnother = {}, onCleanup = {},
            )
        }
    }
}

@SwipePreviews
@Composable
private fun SwipeMarkedReviewPreview() {
    TidyTheme { MarkedItemsReviewContent(sampleItems, sampleLoader, busy = false, onCancel = {}, onApply = {}, onDelete = {}) }
}

@SwipePreviews
@Composable
private fun SwipeAlbumPickerPreview() {
    TidyTheme {
        Surface {
            AlbumPickerContent(
                item = sampleItems[0].copy(relativePath = "Pictures/WhatsApp/", bucketName = "WhatsApp"),
                folders = listOf("Pictures/Family/", "Pictures/Receipts/", "Pictures/Trips/"),
                recents = listOf("Pictures/Trips/"),
                chatFolders = null,
                partialAccess = true,
                onPick = {},
                onKeepWithoutAlbum = {},
            )
        }
    }
}

@SwipePreviews
@Composable
private fun SwipeSessionLostPreview() {
    TidyTheme {
        SessionScaffold(0, 0, marked = 0, onReview = {}, onExit = {}, error = null, onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() }) {
            SessionEndPanel(SessionEnd.Lost, canUndo = false, startOverBlocked = false, onStartOver = {}, onTryAgain = {}, onLeave = {}, onUndo = {})
        }
    }
}

@SwipePreviews
@Composable
private fun SwipeSessionCaughtUpPreview() {
    TidyTheme {
        SessionScaffold(0, 0, marked = 0, onReview = {}, onExit = {}, error = null, onRetry = {}, onDismissError = {}, snackbar = remember { SnackbarHostState() }) {
            SessionEndPanel(SessionEnd.CaughtUp, canUndo = true, startOverBlocked = true, onStartOver = {}, onTryAgain = {}, onLeave = {}, onUndo = {})
        }
    }
}

@SwipePreviews
@Composable
private fun SwipeExitDialogPreview() {
    TidyTheme { ExitDialog(4, saved = true, onDelete = {}, onKeepForLater = {}, onKeepAll = {}, onCancel = {}) }
}

@SwipePreviews
@Composable
private fun SwipeGesturePreviewPreview() {
    TidyTheme { Surface { SwipeGesturePreview(reduced = true) } }
}
