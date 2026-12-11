package com.sakshammittal.tidybyte.feature.swipe.deck

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeDirection
import com.sakshammittal.tidybyte.core.designsystem.motion.SwipeMotion
import kotlin.math.hypot

/** A decision on the top card. Skip has no gesture; it comes from its button or the ↓ key. */
enum class DeckAction { Keep, Delete, Skip, Album }

/**
 * The decision for a released drag (SAFE-01), or null to snap back. A flick predicts the end offset as
 * offset + velocity x [SwipeMotion.FLICK_PREDICT_SECONDS] and commits past [SwipeMotion.FLICK_DP].
 * [velocity] is in px/s, [density] in px per dp.
 */
fun resolveRelease(offset: Offset, velocity: Offset, card: Size, density: Float, isRtl: Boolean): DeckAction? {
    val predicted = offset + velocity * SwipeMotion.FLICK_PREDICT_SECONDS
    return when (
        SwipeDirection.resolve(
            offset.x, offset.y, card.width, card.height, isRtl,
            predicted.x, predicted.y, SwipeMotion.FLICK_DP * density,
        )
    ) {
        SwipeDirection.Keep -> DeckAction.Keep
        SwipeDirection.Delete -> DeckAction.Delete
        SwipeDirection.Album -> DeckAction.Album
        null -> null
    }
}

/** Where a decided card flies (`SwipeCardDeck.swift:113-123`): the way the finger pushed it, keeping the cross axis. Skip leaves downward. */
fun flingTarget(action: DeckAction, start: Offset, distance: Float, isRtl: Boolean): Offset {
    val forward = if (isRtl) -distance else distance
    return when (action) {
        DeckAction.Keep -> Offset(forward, start.y)
        DeckAction.Delete -> Offset(-forward, start.y)
        DeckAction.Album -> Offset(start.x, -distance)
        DeckAction.Skip -> Offset(start.x, distance)
    }
}

/**
 * The fling's start velocity: the release velocity along the travel, as fractions of the travel per second
 * clamped to 0..[SwipeMotion.FLING_RELATIVE_VELOCITY_MAX] (`SwipeCardDeck.swift:128-135`), back in px/s.
 */
fun flingVelocity(velocity: Offset, start: Offset, target: Offset): Offset {
    val travel = target - start
    val distance = hypot(travel.x, travel.y)
    if (distance <= 1f) return Offset.Zero
    val along = (velocity.x * travel.x + velocity.y * travel.y) / distance
    val relative = (along / distance).coerceIn(0f, SwipeMotion.FLING_RELATIVE_VELOCITY_MAX)
    return travel * relative
}

/** Delete and keep stamp opacities for a drag of [dx] px, mirrored like [resolveRelease] so a stamp names the action that commits. */
fun stampOpacities(dx: Float, isRtl: Boolean, fullPx: Float): Pair<Float, Float> {
    val forward = if (isRtl) -dx else dx
    return (-forward / fullPx).coerceIn(0f, 1f) to (forward / fullPx).coerceIn(0f, 1f)
}

/** The album stamp: up is up in both directions (`CardView.swift:817`). */
fun albumStampOpacity(dy: Float, fullPx: Float) = (-dy / fullPx).coerceIn(0f, 1f)

/** How far the card is drawn for a drag; Reduce Swipe Motion draws a quarter. Thresholds and stamps read the full drag. */
fun drawnOffset(drag: Offset, reduced: Boolean) = if (reduced) drag * SwipeMotion.REDUCED_TRAVEL else drag

/** Tilt in degrees for a horizontal drag of [dxDp]; none under Reduce Swipe Motion. */
fun tiltDegrees(dxDp: Float, reduced: Boolean) = if (reduced) 0f else dxDp / SwipeMotion.ROTATION_DIVISOR_DP

/** How far a card [depth] slots down the stack sits below the top one; none under Reduce Swipe Motion (PRD §2.3). */
fun stackOffset(depth: Float, stepPx: Float, reduced: Boolean) = if (reduced) 0f else depth * stepPx

/** How much a card [depth] slots down the stack shrinks; none under Reduce Swipe Motion (PRD §2.3). */
fun stackScale(depth: Float, reduced: Boolean) = if (reduced) 1f else 1f - depth * SwipeMotion.STACK_SCALE_STEP

/** The arrow keys follow the gesture, so they mirror in RTL (PRD §2.4; iOS does not mirror). ↑ is album, ↓ is skip. */
fun arrowAction(key: Key, isRtl: Boolean): DeckAction? = when (key) {
    Key.DirectionLeft -> if (isRtl) DeckAction.Keep else DeckAction.Delete
    Key.DirectionRight -> if (isRtl) DeckAction.Delete else DeckAction.Keep
    Key.DirectionUp -> DeckAction.Album
    Key.DirectionDown -> DeckAction.Skip
    else -> null
}

/** Settings > Reduce Swipe Motion; unset follows the system: on when the animator duration scale is 0 (PRD §2.3). */
fun reduceSwipeMotion(setting: Boolean?, context: Context): Boolean =
    setting ?: (Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f)
