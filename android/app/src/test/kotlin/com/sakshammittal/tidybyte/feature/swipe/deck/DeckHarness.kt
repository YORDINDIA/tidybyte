package com.sakshammittal.tidybyte.feature.swipe.deck

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.sakshammittal.tidybyte.core.designsystem.component.TidySnackbarHost
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import kotlinx.coroutines.awaitCancellation

internal const val DECK = "deck"

internal fun solidBitmap(color: Int = android.graphics.Color.RED): ImageBitmap =
    Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.asImageBitmap()

/** A session stand-in: decisions pop the queue, Undo pushes back. Keys in [hanging] never finish loading. */
internal class DeckHarness(items: List<MediaItem>) {
    val fake = FakeThumbnailLoader(thumbnail = { solidBitmap() })
    val hanging = mutableSetOf<String>()
    val sizes = mutableListOf<Pair<String, Int>>()
    val loader: ThumbnailLoader = object : ThumbnailLoader by fake {
        override suspend fun load(item: MediaItem, sizePx: Int): ImageBitmap? {
            sizes += item.key to sizePx
            if (item.key in hanging) awaitCancellation()
            return fake.load(item, sizePx)
        }
    }
    val queue = mutableStateListOf<MediaItem>().apply { addAll(items) }
    val history = mutableStateListOf<MediaItem>()
    val decisions = mutableListOf<Pair<Long, DeckAction>>()
    val snackbar = SnackbarHostState()
    var undoCalls = 0

    /** True: an album decision leaves the card on top, like an open album picker. */
    var albumPickerOpen = false

    fun decide(item: MediaItem, action: DeckAction) {
        decisions += item.id to action
        if (action == DeckAction.Album && albumPickerOpen) return
        queue.remove(item)
        history += item
    }

    fun undo() {
        undoCalls++
        history.removeLastOrNull()?.let { queue.add(0, it) }
    }

    @Composable
    fun Deck(
        reduceMotion: Boolean = false,
        showZoomHint: Boolean = false,
        onZoomHintShown: () -> Unit = {},
        onPlayMotion: ((MediaItem) -> Unit)? = null,
        playerFactory: (Context) -> Player = { error("no player in this test") },
        reviewReason: String? = null,
        cardFor: (MediaItem) -> DeckCard = { DeckCard(it) },
    ) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            SwipeCardDeck(
                cards = queue.map(cardFor),
                canUndo = history.isNotEmpty(),
                onDecide = ::decide,
                onUndo = ::undo,
                loader = loader,
                snackbar = snackbar,
                reduceMotion = reduceMotion,
                hapticsEnabled = true,
                showZoomHint = showZoomHint,
                onZoomHintShown = onZoomHintShown,
                modifier = Modifier.fillMaxSize().testTag(DECK),
                reviewReason = reviewReason,
                onPlayMotion = onPlayMotion,
                playerFactory = playerFactory,
            )
            // Top, like the session screen: at the bottom the toast would cover the action row.
            TidySnackbarHost(snackbar, Modifier.align(Alignment.TopCenter))
        }
    }
}

/** The top card: the only card node with TalkBack actions. */
internal fun ComposeContentTestRule.topCard(): SemanticsNodeInteraction =
    onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))

internal fun ComposeContentTestRule.actionLabels(): List<String> =
    topCard().fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }

internal fun ComposeContentTestRule.runAction(label: String) {
    val action = topCard().fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }
    runOnIdle { action.action() }
    waitForIdle()
}

/** A player that plays nothing and counts [release] calls (SWIPE-07). */
@OptIn(UnstableApi::class)
internal class CountingPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    var releases = 0

    override fun getState(): State = State.Builder().setAvailableCommands(Player.Commands.Builder().add(Player.COMMAND_RELEASE).build()).build()

    override fun handleRelease(): ListenableFuture<*> {
        releases++
        return Futures.immediateVoidFuture()
    }
}
