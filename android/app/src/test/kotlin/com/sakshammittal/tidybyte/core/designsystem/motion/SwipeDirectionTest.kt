package com.sakshammittal.tidybyte.core.designsystem.motion

import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeDirection.Album
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeDirection.Delete
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeDirection.Keep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SAFE-01 at the logic level: a mirrored delete is the one swipe bug that loses data. */
class SwipeDirectionTest {
    private val width = 1000f
    private val height = 1500f
    private val flick = 1250f // 500 dp at density 2.5

    private fun resolve(dx: Float, dy: Float = 0f, rtl: Boolean = false, h: Float = height) =
        SwipeDirection.resolve(dx, dy, width, h, rtl)

    @Test
    fun ltrRightKeepsAndLeftDeletes() {
        assertEquals(Keep, resolve(410f))
        assertEquals(Delete, resolve(-410f))
    }

    @Test
    fun rtlMirrorsKeepAndDelete() {
        assertEquals(Keep, resolve(-410f, rtl = true))
        assertEquals(Delete, resolve(410f, rtl = true))
        // Flick: predicted -501 dp keeps in RTL and deletes in LTR.
        val predicted = -501f * 2.5f
        assertEquals(Keep, SwipeDirection.resolve(-10f, 0f, width, height, true, predicted, 0f, flick))
        assertEquals(Delete, SwipeDirection.resolve(-10f, 0f, width, height, false, predicted, 0f, flick))
    }

    @Test
    fun commitsOnlyPastFortyPercentOfTheWidth() {
        assertNull(resolve(400f))
        assertNull(resolve(-400f))
        assertNull(resolve(399f, rtl = true))
        assertEquals(Keep, resolve(401f))
        assertEquals(Delete, resolve(-401f))
    }

    @Test
    fun upIsAlbumInBothDirections() {
        assertEquals(Album, resolve(0f, -401f))
        assertEquals(Album, resolve(0f, -401f, rtl = true))
        assertNull(resolve(0f, 401f))
    }

    @Test
    fun albumNeedsVerticalTravelToDominate() {
        // A squat card caps the vertical threshold at 0.4 x 500 = 200.
        assertEquals(Album, resolve(150f, -250f, h = 500f))
        assertNull(resolve(300f, -250f, h = 500f))
        // Horizontal wins first on a diagonal past both thresholds (iOS SwipeCardDeck), in both directions.
        assertEquals(Keep, resolve(450f, -900f))
        assertEquals(Delete, resolve(-450f, -900f))
        assertEquals(Keep, resolve(-450f, -900f, rtl = true))
        assertEquals(Delete, resolve(450f, -900f, rtl = true))
    }

    @Test
    fun noLayoutHeightKeepsTheWidthThreshold() {
        assertNull(resolve(0f, -399f, h = 0f))
        assertEquals(Album, resolve(0f, -401f, h = 0f))
    }

    @Test
    fun flickNeedsAThreshold() {
        assertNull(SwipeDirection.resolve(10f, 0f, width, height, false, predictedDxPx = 5000f))
        assertEquals(Keep, SwipeDirection.resolve(10f, 0f, width, height, false, 1300f, 0f, flick))
        assertEquals(Album, SwipeDirection.resolve(0f, -10f, width, height, false, 0f, -1300f, flick))
    }
}
