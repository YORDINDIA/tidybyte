package com.sakshammittal.tidybyte.feature.swipe.deck

import android.provider.Settings
import androidx.compose.animation.core.SpringSpec
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** PRD §2.3: the deck motion numbers. */
@RunWith(AndroidJUnit4::class)
class SwipeMotionSpecTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun constantsMatchThePrd() {
        assertEquals(0.4f, SwipeMotion.COMMIT_FRACTION)
        assertEquals(500f, SwipeMotion.FLICK_DP)
        assertEquals(0.5f, SwipeMotion.FLICK_PREDICT_SECONDS)
        assertEquals(10f, SwipeMotion.FLING_RELATIVE_VELOCITY_MAX)
        assertEquals(20f, SwipeMotion.ROTATION_DIVISOR_DP)
        assertEquals(150f, SwipeMotion.STAMP_FULL_DP)
        assertEquals(15f, SwipeMotion.STAMP_ANGLE_DEGREES)
        assertEquals(0.15f, SwipeMotion.STAMP_TINT_MAX)
        assertEquals(0.05f, SwipeMotion.STACK_SCALE_STEP)
        assertEquals(0.25f, SwipeMotion.REDUCED_TRAVEL)
    }

    @Test
    fun springsMapResponseToStiffness() {
        fun SpringSpec<Float>.pair() = dampingRatio to stiffness
        assertEquals(1f to 322f, SwipeMotion.fling<Float>().pair())
        assertEquals(0.7f to 247f, SwipeMotion.snapBack<Float>().pair())
        assertEquals(0.8f to 322f, SwipeMotion.undoReturn<Float>().pair())
        assertEquals(1f to 439f, SwipeMotion.stackReflow<Float>().pair())
        assertEquals(0.8f to 632f, SwipeMotion.zoom<Float>().pair())
        assertEquals(200, SwipeMotion.reducedFade<Float>().durationMillis)
    }

    @Test
    fun flingKeepsTheCrossAxisAndMirrorsInRtl() {
        val start = Offset(120f, 40f)
        assertEquals(Offset(3000f, 40f), flingTarget(DeckAction.Keep, start, 3000f, isRtl = false))
        assertEquals(Offset(-3000f, 40f), flingTarget(DeckAction.Delete, start, 3000f, isRtl = false))
        assertEquals(Offset(-3000f, 40f), flingTarget(DeckAction.Keep, start, 3000f, isRtl = true))
        assertEquals(Offset(120f, -3000f), flingTarget(DeckAction.Album, start, 3000f, isRtl = true))
        assertEquals(Offset(120f, 3000f), flingTarget(DeckAction.Skip, start, 3000f, isRtl = false))
    }

    @Test
    fun flingVelocityIsClampedToTenTravelsPerSecond() {
        val start = Offset.Zero
        val target = Offset(1000f, 0f)
        assertEquals(Offset(2000f, 0f), flingVelocity(Offset(2000f, 0f), start, target))
        assertEquals(Offset(10_000f, 0f), flingVelocity(Offset(90_000f, 0f), start, target))
        // A release that pushed the other way starts the fling from rest.
        assertEquals(Offset.Zero, flingVelocity(Offset(-500f, 0f), start, target))
    }

    @Test
    fun stampsReachFullOpacityAtOneHundredFiftyDp() {
        val full = 300f
        assertEquals(0f to 0.5f, stampOpacities(150f, isRtl = false, full))
        assertEquals(1f to 0f, stampOpacities(-600f, isRtl = false, full))
        assertEquals(0.5f to 0f, stampOpacities(150f, isRtl = true, full))
        assertEquals(1f, albumStampOpacity(-300f, full))
        assertEquals(0f, albumStampOpacity(300f, full))
    }

    @Test
    fun reducedMotionDrawsAQuarterWithNoTilt() {
        assertEquals(Offset(25f, -10f), drawnOffset(Offset(100f, -40f), reduced = true))
        assertEquals(Offset(100f, -40f), drawnOffset(Offset(100f, -40f), reduced = false))
        assertEquals(5f, tiltDegrees(100f, reduced = false))
        assertEquals(0f, tiltDegrees(100f, reduced = true))
    }

    @Test
    fun reducedMotionKeepsTheStackStill() {
        // PRD §2.3: "No tilt, no stack scale or offset." The card behind sits level with the top one.
        assertEquals(20f, stackOffset(2f, stepPx = 10f, reduced = false))
        assertEquals(0f, stackOffset(2f, stepPx = 10f, reduced = true))
        assertEquals(1f - 2 * SwipeMotion.STACK_SCALE_STEP, stackScale(2f, reduced = false), 1e-6f)
        assertEquals(1f, stackScale(2f, reduced = true))
    }

    @Test
    fun reduceSwipeMotionFollowsTheAnimatorScaleWhenUnset() {
        val resolver = context.contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertTrue(reduceSwipeMotion(null, context))
        assertFalse(reduceSwipeMotion(false, context))
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assertFalse(reduceSwipeMotion(null, context))
        assertTrue(reduceSwipeMotion(true, context))
    }
}
