package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomStateTest {
    private val frame = Size(400f, 600f)

    @Test
    fun scaleClampsBetweenOneAndFive() {
        assertEquals(5f, ZoomState().scaledTo(9f, frame).scale)
        assertEquals(1f, ZoomState().scaledTo(0.3f, frame).scale)
    }

    @Test
    fun doubleTapGoesToTwoAndAHalfAndBack() {
        val zoomed = ZoomState().toggled(frame)
        assertEquals(2.5f, zoomed.scale)
        assertTrue(zoomed.isZoomed)
        assertEquals(ZoomState(), zoomed.pannedBy(Offset(30f, 30f), frame).toggled(frame))
    }

    @Test
    fun pinchBelowTheLatchSnapsBack() {
        assertFalse(ZoomState().scaledTo(1.04f, frame).pinchEnded().isZoomed)
        assertEquals(1.06f, ZoomState().scaledTo(1.06f, frame).pinchEnded().scale)
    }

    @Test
    fun panIsClampedToHalfTheOverflow() {
        // 2x on a 400 x 600 frame overflows by 400 x 600: the pan can reach 200 x 300.
        val panned = ZoomState().scaledTo(2f, frame).pannedBy(Offset(1000f, -1000f), frame)
        assertEquals(Offset(200f, -300f), panned.offset)
    }

    @Test
    fun aLetterboxedPhotoDoesNotPanAcrossTheBars() {
        // A 4:3 photo in a 400 x 600 frame fits as 400 x 300. At 2x it is 800 x 600: no vertical room.
        val content = ZoomState.fitted(4000, 3000, frame)
        assertEquals(Size(400f, 300f), content)
        val panned = ZoomState().scaledTo(2f, frame, content).pannedBy(Offset(0f, 500f), frame, content)
        assertEquals(0f, panned.offset.y)
    }

    @Test
    fun zoomingOutReclampsThePan() {
        val far = ZoomState().scaledTo(4f, frame).pannedBy(Offset(1000f, 0f), frame)
        assertEquals(ZoomState(1f, Offset.Zero), far.scaledTo(1f, frame))
    }
}
