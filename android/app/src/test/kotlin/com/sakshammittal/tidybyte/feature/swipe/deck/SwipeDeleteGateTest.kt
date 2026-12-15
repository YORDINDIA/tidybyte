package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** SAFE-02: no delete until the top card's photo reached the screen. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class SwipeDeleteGateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val items = (1L..4L).map { mediaItem(it) }
    private val harness = DeckHarness(items)
    private val gateText = "Delete is off until the photo loads."

    private fun dragLeft() {
        composeRule.topCard().performTouchInput { swipe(center, center + Offset(-width * 0.6f, 0f), durationMillis = 1500) }
        composeRule.waitForIdle()
    }

    @Test
    fun deleteRefusedBeforeImageShown() {
        harness.hanging += items[0].key
        composeRule.setContent { TidyTheme { harness.Deck() } }
        composeRule.waitForIdle()

        dragLeft()
        composeRule.runAction("Delete")
        composeRule.onNodeWithTag(DECK).performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()

        assertTrue(harness.decisions.isEmpty())
        composeRule.onNodeWithContentDescription("Delete").assertIsNotEnabled()
        composeRule.onNodeWithText(gateText).assertIsDisplayed()
        // Keep and Skip stay open.
        composeRule.onNodeWithContentDescription("Keep").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(1L to DeckAction.Keep), harness.decisions)
    }

    @Test
    fun readOnlyModeBlocksDeleteAndAlbumForTouchKeysAndTalkBack() {
        composeRule.setContent {
            CompositionLocalProvider(LocalMediaChangesEnabled provides false) {
                TidyTheme { harness.Deck() }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Delete").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Add to Album").assertIsNotEnabled()
        assertTrue("Delete" !in composeRule.actionLabels())
        assertTrue("Add to Album" !in composeRule.actionLabels())
        dragLeft()
        composeRule.topCard().performTouchInput { swipe(center, center + Offset(0f, -height * 0.6f), durationMillis = 1500) }
        composeRule.onNodeWithTag(DECK).performKeyInput {
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionLeft)
        }
        composeRule.waitForIdle()
        assertTrue(harness.decisions.isEmpty())
        composeRule.onNodeWithContentDescription("Skip").assertIsEnabled().performClick()
        assertEquals(listOf(1L to DeckAction.Skip), harness.decisions)
    }

    @Test
    fun deleteOpensOnceThePhotoShows() {
        composeRule.setContent { TidyTheme { harness.Deck() } }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Delete").assertIsEnabled()
        dragLeft()
        assertEquals(listOf(1L to DeckAction.Delete), harness.decisions)
    }

    @Test
    fun aFailedLoadKeepsDeleteOffAndRetries() {
        harness.fake.thumbnail = { if (it.id == 1L) null else solidBitmap() }
        composeRule.setContent { TidyTheme { harness.Deck() } }
        composeRule.waitForIdle()

        assertTrue("Try Loading Again" in composeRule.actionLabels())
        dragLeft()
        assertTrue(harness.decisions.isEmpty())
        composeRule.onNodeWithContentDescription("Delete").assertIsNotEnabled()

        harness.fake.thumbnail = { solidBitmap() }
        composeRule.runAction("Try Loading Again")
        composeRule.onNodeWithContentDescription("Delete").assertIsEnabled()
        assertTrue("Try Loading Again" !in composeRule.actionLabels())
    }

    @Test
    fun undoThenDeleteBeforeReloadIsRefused() {
        composeRule.setContent { TidyTheme { harness.Deck() } }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Keep").performClick()
        composeRule.waitForIdle()

        // Card 1 left the screen. It comes back by Undo, but its photo has not drawn again.
        harness.hanging += items[0].key
        composeRule.onNodeWithContentDescription("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(1L, harness.queue.first().id)

        dragLeft()
        assertEquals(listOf(1L to DeckAction.Keep), harness.decisions)
        composeRule.onNodeWithContentDescription("Delete").assertIsNotEnabled()
    }
}
