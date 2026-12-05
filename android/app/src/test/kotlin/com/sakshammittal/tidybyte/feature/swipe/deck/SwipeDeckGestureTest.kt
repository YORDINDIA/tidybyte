package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.withKeyDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class SwipeDeckGestureTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val harness = DeckHarness((1L..5L).map { mediaItem(it) })

    private fun show(reduceMotion: Boolean = false) {
        composeRule.setContent { TidyTheme { harness.Deck(reduceMotion = reduceMotion) } }
        composeRule.waitForIdle()
    }

    /** A slow drag of [fraction] card sizes from the center, so the release velocity cannot flick. */
    private fun drag(fraction: Offset) {
        composeRule.topCard().performTouchInput {
            swipe(center, center + Offset(width * fraction.x, height * fraction.y), durationMillis = 1500)
        }
        composeRule.waitForIdle()
    }

    @Test
    fun dragPastFortyPercentKeepsAndDeletes() {
        show()
        drag(Offset(0.45f, 0f))
        drag(Offset(-0.45f, 0f))
        assertEquals(listOf(1L to DeckAction.Keep, 2L to DeckAction.Delete), harness.decisions)
        assertEquals(3L, harness.queue.first().id)
    }

    @Test
    fun aShortDragSnapsBack() {
        show()
        drag(Offset(0.25f, 0f))
        drag(Offset(0f, 0.6f))
        assertTrue(harness.decisions.isEmpty())
    }

    @Test
    fun albumParksTheCardUntilThePickerResolves() {
        harness.albumPickerOpen = true
        show()
        drag(Offset(0f, -0.5f))
        assertEquals(listOf(1L to DeckAction.Album), harness.decisions)
        // The picker is open: the card waits on top.
        assertTrue(composeRule.topCard().fetchSemanticsNode().boundsInRoot.width > 0f)
        assertEquals(1L, harness.queue.first().id)
        composeRule.runOnIdle { harness.queue.removeAt(0) }
        composeRule.waitForIdle()
        assertEquals(2L, harness.queue.first().id)
    }

    @Test
    fun buttonsDecideInOrder() {
        show()
        composeRule.onNodeWithContentDescription("Keep").performClick()
        composeRule.onNodeWithContentDescription("Skip").performClick()
        composeRule.onNodeWithContentDescription("Add to Album").performClick()
        composeRule.onNodeWithContentDescription("Delete").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(1L to DeckAction.Keep, 2L to DeckAction.Skip, 3L to DeckAction.Album, 4L to DeckAction.Delete),
            harness.decisions,
        )
    }

    @Test
    fun undoButtonIsEnabledOnlyWithHistory() {
        show()
        composeRule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Keep").performClick()
        composeRule.onNodeWithContentDescription("Undo").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(1, harness.undoCalls)
        assertEquals(1L, harness.queue.first().id)
    }

    @Test
    fun arrowKeysAndCtrlZ() {
        show()
        val deck = composeRule.onNodeWithTag(DECK)
        deck.performKeyInput { pressKey(Key.DirectionRight) }
        deck.performKeyInput { pressKey(Key.DirectionDown) }
        deck.performKeyInput { pressKey(Key.DirectionLeft) }
        deck.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        composeRule.waitForIdle()
        assertEquals(listOf(1L to DeckAction.Keep, 2L to DeckAction.Skip, 3L to DeckAction.Delete), harness.decisions)
        assertEquals(1, harness.undoCalls)
        assertEquals(3L, harness.queue.first().id)
    }

    @Test
    fun aZoomedPhotoPansInsteadOfSwiping() {
        show()
        composeRule.topCard().performTouchInput { doubleClick() }
        composeRule.waitForIdle()
        assertTrue("Zoom Out" in composeRule.actionLabels())
        drag(Offset(0.6f, 0f))
        assertTrue(harness.decisions.isEmpty())
        composeRule.runAction("Zoom Out")
        drag(Offset(0.45f, 0f))
        assertEquals(listOf(1L to DeckAction.Keep), harness.decisions)
    }

    @Test
    fun reducedMotionStillCommitsOnTheFullDrag() {
        show(reduceMotion = true)
        drag(Offset(0.45f, 0f))
        assertEquals(listOf(1L to DeckAction.Keep), harness.decisions)
    }

    @Test
    fun aDecidedCardIsEvictedWhenItLeaves() {
        show()
        composeRule.onNodeWithContentDescription("Keep").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("external_primary:1"), harness.fake.evicted)
    }

    @Test
    fun theReviewReasonShowsOnTheTopCard() {
        composeRule.setContent { TidyTheme { harness.Deck(reviewReason = "Blurry") } }
        val label = composeRule.topCard().fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertTrue(label, label.startsWith("Blurry"))
    }
}
