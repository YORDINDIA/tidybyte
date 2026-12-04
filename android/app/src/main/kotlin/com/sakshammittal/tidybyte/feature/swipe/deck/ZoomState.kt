package com.sakshammittal.tidybyte.feature.swipe.deck

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import kotlin.math.max
import androidx.compose.ui.util.lerp as lerpFloat

/**
 * Pinch and double-tap inspection of the top card (iOS `ZoomState.swift`). [offset] is in px. Pure, so the
 * clamp and toggle rules are unit tested. While [isZoomed], a one-finger drag pans instead of swiping.
 */
@Immutable
data class ZoomState(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    val isZoomed: Boolean get() = scale > 1.001f

    /** Clamps the scale to 1..[MAX_SCALE] and the pan to the new scale. [content] is the aspect-fit photo size. */
    fun scaledTo(newScale: Float, frame: Size, content: Size = frame): ZoomState {
        val s = newScale.coerceIn(1f, MAX_SCALE)
        return ZoomState(s, clampPan(offset, s, frame, content))
    }

    fun pannedBy(delta: Offset, frame: Size, content: Size = frame) = copy(offset = clampPan(offset + delta, scale, frame, content))

    /** Double-tap: 1x to [DOUBLE_TAP_SCALE], or back to 1x. */
    fun toggled(frame: Size, content: Size = frame) = if (isZoomed) ZoomState() else scaledTo(DOUBLE_TAP_SCALE, frame, content)

    /** A pinch that ends below [LATCH] snaps back to 1x, so a barely moved pinch does not switch swiping off (`ZoomState.swift:19`). */
    fun pinchEnded() = if (scale < LATCH) ZoomState() else this

    companion object {
        const val MAX_SCALE = 5f
        const val DOUBLE_TAP_SCALE = 2.5f
        const val LATCH = 1.05f

        /** No edge of the scaled photo can be pulled inside the frame: half the overflow per axis (`ZoomState.swift:74`). */
        fun clampPan(offset: Offset, scale: Float, frame: Size, content: Size = frame): Offset {
            if (scale <= 1f) return Offset.Zero
            val limitX = max((content.width * scale - frame.width) / 2f, 0f)
            val limitY = max((content.height * scale - frame.height) / 2f, 0f)
            return Offset(offset.x.coerceIn(-limitX, limitX), offset.y.coerceIn(-limitY, limitY))
        }

        /** The aspect-fit size of a [width] x [height] photo in [frame]; the frame when either is unknown. */
        fun fitted(width: Int, height: Int, frame: Size): Size {
            if (width <= 0 || height <= 0 || frame.height <= 0f) return frame
            val aspect = width.toFloat() / height
            return if (aspect > frame.width / frame.height) Size(frame.width, frame.width / aspect) else Size(frame.height * aspect, frame.height)
        }

        fun lerp(from: ZoomState, to: ZoomState, t: Float) = ZoomState(lerpFloat(from.scale, to.scale, t), lerp(from.offset, to.offset, t))
    }
}
