package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SAFE-01: a release resolves to the action the stamp shows, mirrored in RTL. */
class SwipeResolverTest {
    private val card = Size(1000f, 1400f)
    private val density = 2f

    @Test
    fun rtlMirrorsKeepAndDelete() {
        val right = Offset(0.41f * card.width, 0f)
        val left = Offset(-0.41f * card.width, 0f)
        assertEquals(DeckAction.Keep, resolveRelease(right, Offset.Zero, card, density, isRtl = false))
        assertEquals(DeckAction.Delete, resolveRelease(left, Offset.Zero, card, density, isRtl = false))
        assertEquals(DeckAction.Delete, resolveRelease(right, Offset.Zero, card, density, isRtl = true))
        assertEquals(DeckAction.Keep, resolveRelease(left, Offset.Zero, card, density, isRtl = true))
    }

    @Test
    fun aShortDragSnapsBack() {
        assertNull(resolveRelease(Offset(0.39f * card.width, 0f), Offset.Zero, card, density, isRtl = false))
    }

    @Test
    fun aFlickPastFiveHundredDpCommits() {
        // 20 px moved at -1100 dp/s (-2200 px/s): predicted 20 - 1100 = -1080 px, past -500 dp (-1000 px).
        val flick = Offset(-1100f * density, 0f)
        assertEquals(DeckAction.Delete, resolveRelease(Offset(20f, 0f), flick, card, density, isRtl = false))
        assertEquals(DeckAction.Keep, resolveRelease(Offset(20f, 0f), flick, card, density, isRtl = true))
    }

    @Test
    fun aFlickJustShortOfTheThresholdSnapsBack() {
        // Predicted -499 dp = -998 px.
        val velocity = Offset(-998f / 0.5f, 0f)
        assertNull(resolveRelease(Offset.Zero, velocity, card, density, isRtl = false))
        // Predicted -501 dp commits.
        assertEquals(DeckAction.Delete, resolveRelease(Offset.Zero, Offset(-1002f / 0.5f, 0f), card, density, isRtl = false))
    }

    @Test
    fun upIsAlbumInBothDirections() {
        val up = Offset(0f, -0.41f * card.height)
        assertEquals(DeckAction.Album, resolveRelease(up, Offset.Zero, card, density, isRtl = false))
        assertEquals(DeckAction.Album, resolveRelease(up, Offset.Zero, card, density, isRtl = true))
    }

    @Test
    fun downNeverCommits() {
        assertNull(resolveRelease(Offset(0f, 0.9f * card.height), Offset(0f, 9000f), card, density, isRtl = false))
    }
}
