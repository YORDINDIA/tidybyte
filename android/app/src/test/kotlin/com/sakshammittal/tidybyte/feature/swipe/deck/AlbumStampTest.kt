package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Wave 2 QA item 3: the ALBUM stamp stays inside the deck while the card rises on an up drag. The stamp sits in the
 * same clipped layer as the card, so it is laid out here the way [SwipeCardDeck] lays it out.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi")
class AlbumStampTest {
    @get:Rule val composeRule = createComposeRule()

    private fun showCardDraggedBy(dragPx: Float, rtl: Boolean) {
        val drag = mutableStateOf(Offset(0f, dragPx))
        composeRule.setContent {
            val direction = if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                TidyTheme {
                    Box(Modifier.fillMaxSize().testTag(DECK)) {
                        Box(
                            Modifier
                                .align(Alignment.Center)
                                .fillMaxSize()
                                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp)
                                .graphicsLayer {
                                    translationY = drag.value.y
                                    clip = true
                                }
                                .background(MaterialTheme.colorScheme.surface),
                        ) {
                            Stamps(drag = { drag.value }, drawn = { drag.value })
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertStampInsideDeck() {
        val deck = composeRule.onNodeWithTag(DECK).getBoundsInRoot()
        val stamp = composeRule.onNodeWithTag(ALBUM_STAMP_TAG).getUnclippedBoundsInRoot()
        assertTrue("stamp $stamp leaves the deck $deck", stamp.top >= deck.top && stamp.bottom <= deck.bottom)
        assertTrue("stamp $stamp leaves the deck $deck", stamp.left >= deck.left && stamp.right <= deck.right)
    }

    // 210 dp is past the 150 dp full-opacity point of the stamp, so the stamp is at full opacity in the check.
    @Test
    fun albumStampStaysInsideTheDeckOnAnUpDrag() {
        showCardDraggedBy(-composeRule.density.run { 210.dp.toPx() }, rtl = false)
        assertStampInsideDeck()
    }

    @Test
    fun albumStampStaysInsideTheDeckOnAnUpDragInRtl() {
        showCardDraggedBy(-composeRule.density.run { 210.dp.toPx() }, rtl = true)
        assertStampInsideDeck()
    }
}
