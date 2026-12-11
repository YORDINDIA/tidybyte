package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.fakes.mediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** SAFE-01: in Arabic a drag toward the end edge (right) deletes; the stamp, keys and buttons agree. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ar-w412dp-h915dp-xhdpi")
class SwipeDirectionRtlTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val harness = DeckHarness((1L..4L).map { mediaItem(it) })

    private fun drag(dxFraction: Float) {
        composeRule.topCard().performTouchInput {
            swipe(center, center + Offset(width * dxFraction, 0f), durationMillis = 1500)
        }
        composeRule.waitForIdle()
    }

    @Test
    fun rtlDragRightDeletesAndDragLeftKeeps() {
        composeRule.setContent { TidyTheme { harness.Deck() } }
        drag(0.45f)
        drag(-0.45f)
        assertEquals(listOf(1L to DeckAction.Delete, 2L to DeckAction.Keep), harness.decisions)
    }

    @Test
    fun rtlArrowKeysMirror() {
        composeRule.setContent { TidyTheme { harness.Deck() } }
        val deck = composeRule.onNodeWithTag(DECK)
        deck.performKeyInput { pressKey(Key.DirectionRight) }
        deck.performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        assertEquals(listOf(1L to DeckAction.Delete, 2L to DeckAction.Keep), harness.decisions)
    }

    @Test
    fun rtlButtonRowPutsDeleteOnTheRight() {
        composeRule.setContent { TidyTheme { harness.Deck() } }
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val delete = composeRule.onNodeWithContentDescription(context.getString(R.string.delete_2)).fetchSemanticsNode().boundsInRoot
        val keep = composeRule.onNodeWithContentDescription(context.getString(R.string.keep_2)).fetchSemanticsNode().boundsInRoot
        assertTrue("delete ${delete.left} should be right of keep ${keep.left}", delete.left > keep.left)
    }
}
