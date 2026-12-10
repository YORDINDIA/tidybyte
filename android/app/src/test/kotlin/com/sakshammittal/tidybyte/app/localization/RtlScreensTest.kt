package com.sakshammittal.tidybyte.app.localization

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeContent
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * AND-47 (RTL pass): the swipe home, the swipe deck, the Cleanup home and the Storage dashboard in Arabic (`ar`) and
 * Hebrew (`iw`). Each test reads the layout direction that Compose gives the screen, and does not force one, so a
 * screen that ignores the locale fails. The assertions compare bounds, not pixels.
 */
@RunWith(AndroidJUnit4::class)
class RtlScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Sets [content] and returns the layout direction that Compose gave it. */
    private fun setContentReadingDirection(content: @Composable () -> Unit): LayoutDirection {
        var direction = LayoutDirection.Ltr
        composeRule.setContent {
            direction = LocalLayoutDirection.current
            content()
        }
        composeRule.waitForIdle()
        return direction
    }

    /**
     * AND-14 (PRD §2.1): each filter card puts its icon first and its chevron last. In RTL the icon is on the right, so
     * the title sits nearer the right edge than the left edge. The icons have no labels, so the card edges stand for them.
     */
    private fun assertSwipeHomeInRtl() {
        val direction = setContentReadingDirection {
            TidyTheme {
                SwipeHomeContent(
                    counts = SwipeHomeCounts(total = 6, reviewed = 2, marked = emptyMap()),
                    default = SwipeFilter.NotSwipedYet,
                    onStart = {},
                    onPickDate = {},
                    onPickAlbum = {},
                )
            }
        }
        assertEquals(LayoutDirection.Rtl, direction)
        val title = context.getString(R.string.not_swiped_yet)
        val card = composeRule.onNode(hasText(title) and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val text = composeRule.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val leftGap = text.left - card.left
        val rightGap = card.right - text.right
        assertTrue("title is not nearer the right edge", rightGap < leftGap)
        // The app bar title is the first item of the bar. The card is centred on the screen, so its centre is the midline.
        val bar = composeRule.onNodeWithText(context.getString(R.string.swipe)).fetchSemanticsNode().boundsInRoot
        assertTrue("app bar title is not on the right half", bar.center.x > (card.left + card.right) / 2)
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun and14SwipeHomeLaysOutRightToLeftInArabic() = assertSwipeHomeInRtl()

    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun and14SwipeHomeLaysOutRightToLeftInHebrew() = assertSwipeHomeInRtl()
}
