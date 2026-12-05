package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.ui.input.key.Key
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** SAFE-01: the arrow keys follow the gestures, so they mirror in RTL. */
@RunWith(AndroidJUnit4::class)
class SwipeKeysTest {
    @Test
    fun rtlMirrorsArrowKeys() {
        assertEquals(DeckAction.Delete, arrowAction(Key.DirectionLeft, isRtl = false))
        assertEquals(DeckAction.Keep, arrowAction(Key.DirectionRight, isRtl = false))
        assertEquals(DeckAction.Keep, arrowAction(Key.DirectionLeft, isRtl = true))
        assertEquals(DeckAction.Delete, arrowAction(Key.DirectionRight, isRtl = true))
    }

    @Test
    fun upIsAlbumAndDownIsSkip() {
        for (rtl in listOf(false, true)) {
            assertEquals(DeckAction.Album, arrowAction(Key.DirectionUp, rtl))
            assertEquals(DeckAction.Skip, arrowAction(Key.DirectionDown, rtl))
        }
        assertNull(arrowAction(Key.A, isRtl = false))
    }
}
