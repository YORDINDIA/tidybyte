package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** SWIPE-07: one player, for the top card only, released when the card leaves, on a drag and on dispose. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class SwipeVideoPlayerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val players = mutableListOf<CountingPlayer>()
    private val harness = DeckHarness((1L..3L).map { mediaItem(it, mimeType = "video/mp4") })
    private var visible by mutableStateOf(true)

    private fun show() {
        composeRule.setContent {
            TidyTheme { if (visible) harness.Deck(playerFactory = { CountingPlayer().also { p -> players += p } }) }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun thePlayerIsReleasedWhenTheCardLeaves() {
        show()
        composeRule.runAction("Play Video")
        composeRule.runAction("Play Video")
        assertEquals(1, players.size)
        composeRule.onNodeWithContentDescription("Keep").performClick()
        composeRule.waitForIdle()
        assertEquals(1, players.single().releases)
    }

    @Test
    fun aDragStopsPlayback() {
        show()
        composeRule.runAction("Play Video")
        composeRule.topCard().performTouchInput { swipe(center, center + Offset(width * 0.2f, 0f), durationMillis = 1500) }
        composeRule.waitForIdle()
        assertEquals(1, players.single().releases)
        assertEquals(emptyList<Pair<Long, DeckAction>>(), harness.decisions)
    }

    @Test
    fun thePlayerIsReleasedOnDispose() {
        show()
        composeRule.runAction("Play Video")
        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        assertEquals(1, players.single().releases)
    }

    @Test
    fun aTapOnThePlayGlyphStartsOnePlayer() {
        show()
        // A real pointer, through the deck's drag and double-tap handlers: the glyph sits at the card center.
        composeRule.topCard().performTouchInput { click(center) }
        composeRule.waitForIdle()
        assertEquals(1, players.size)
        assertTrue(harness.decisions.isEmpty())
    }
}
