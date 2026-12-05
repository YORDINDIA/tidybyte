package com.sakshammittal.tidybyte.core.designsystem.motion

import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.dp

/**
 * iOS swipe-deck motion (`SwipeCardDeck.swift`, `View+Animations.swift`), PRD §2.3. 1 pt = 1 dp. A SwiftUI
 * spring (response r, dampingFraction d) becomes `spring(dampingRatio = d, stiffness = (2π / r)²)`.
 */
object SwipeMotion {
    /** A drag commits past this fraction of the card width (and of the height, for album). */
    const val COMMIT_FRACTION = 0.4f

    /** A flick commits when offset + velocity x [FLICK_PREDICT_SECONDS] passes this. Initial value; calibrate on a device. */
    const val FLICK_DP = 500f
    const val FLICK_PREDICT_SECONDS = 0.5f

    /** Fling start velocity, in fractions of the remaining travel per second, is clamped to 0..this. */
    const val FLING_RELATIVE_VELOCITY_MAX = 10f

    /** Rotation in degrees = horizontal offset in dp / this. */
    const val ROTATION_DIVISOR_DP = 20f

    /** A stamp reaches full opacity at this drag distance. */
    const val STAMP_FULL_DP = 150f
    const val STAMP_ANGLE_DEGREES = 15f

    /** Stamp inset from the card top, and its border width (`CardView.swift:781-787`). The side inset is `Spacing.xxl`. */
    val STAMP_TOP_PADDING = 40.dp
    val STAMP_STROKE = 3.dp

    /** The card tints toward the stamp color up to this alpha. */
    const val STAMP_TINT_MAX = 0.15f

    /** Card behind the top one at depth n: scale 1 - n x this, moved down n x [STACK_OFFSET]. */
    const val STACK_SCALE_STEP = 0.05f
    val STACK_OFFSET = 10.dp

    /** Reduce Swipe Motion: the card moves this fraction of the drag, without tilt or stack scale. Thresholds use the full drag. */
    const val REDUCED_TRAVEL = 0.25f

    /** List rows slide in with a delay of index x this, capped at [STAGGER_MAX_DELAY_MS]. */
    const val STAGGER_DELAY_MS = 30
    const val STAGGER_MAX_DELAY_MS = 300

    /** Card fling: interpolatingSpring(duration 0.35, bounce 0). */
    fun <T> fling(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 322f)

    /** Snap back: spring(0.4, 0.7). */
    fun <T> snapBack(): SpringSpec<T> = spring(dampingRatio = 0.7f, stiffness = 247f)

    /** Card returning after Undo: spring(0.35, 0.8). */
    fun <T> undoReturn(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 322f)

    /** Stack moving up: smooth(0.3). */
    fun <T> stackReflow(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 439f)

    /** Zoom toggle: spring(0.25, 0.8). */
    fun <T> zoom(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 632f)

    /** Button press scale 0.97: spring(0.2, 0.7). */
    fun <T> press(): SpringSpec<T> = spring(dampingRatio = 0.7f, stiffness = 987f)

    /** Completion checkmark scale 0.8 to 1: spring(0.5, 0.7). */
    fun <T> completionCheck(): SpringSpec<T> = spring(dampingRatio = 0.7f, stiffness = 158f)

    /** List rows sliding in (y 12 dp to 0): spring(0.45, 0.85). */
    fun <T> staggerAppear(): SpringSpec<T> = spring(dampingRatio = 0.85f, stiffness = 195f)

    /** Screen state change and toast: spring(0.35, 0.85). */
    fun <T> stateChange(): SpringSpec<T> = spring(dampingRatio = 0.85f, stiffness = 322f)

    /** Reduce Swipe Motion: a decided card fades out instead of flying off. */
    fun <T> reducedFade(): TweenSpec<T> = tween(durationMillis = 200, easing = EaseOut)
}
