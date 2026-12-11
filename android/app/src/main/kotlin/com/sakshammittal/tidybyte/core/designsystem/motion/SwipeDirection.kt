package com.sakshammittal.tidybyte.core.designsystem.motion

import kotlin.math.abs
import kotlin.math.min

/** What a released drag commits. Skip has no gesture (button and key only), so it is not here. */
enum class SwipeDirection {
    Keep,
    Delete,
    Album;

    companion object {
        /**
         * The commit policy for a released drag (iOS `SwipeDirection.resolve`); null snaps the card back.
         * Horizontal first, so an ambiguous diagonal is keep or delete; album needs the vertical travel to
         * dominate. The album threshold is capped at [SwipeMotion.COMMIT_FRACTION] of the card height; a
         * height of 0 or less (no layout yet) keeps the width-derived value.
         *
         * [isRtl] mirrors keep and delete (SAFE-01): forward is leftward in Arabic and Hebrew. Without it a
         * keep swipe there deletes the photo. Up stays album in both directions.
         *
         * A flick passes the predicted end offset (offset + velocity x [SwipeMotion.FLICK_PREDICT_SECONDS])
         * and [flickPx] ([SwipeMotion.FLICK_DP] in px). Without [flickPx] there is no flick commit.
         */
        fun resolve(
            dxPx: Float,
            dyPx: Float,
            widthPx: Float,
            heightPx: Float,
            isRtl: Boolean,
            predictedDxPx: Float = dxPx,
            predictedDyPx: Float = dyPx,
            flickPx: Float = Float.POSITIVE_INFINITY,
        ): SwipeDirection? {
            val threshold = widthPx * SwipeMotion.COMMIT_FRACTION
            val verticalThreshold = if (heightPx > 0f) min(threshold, heightPx * SwipeMotion.COMMIT_FRACTION) else threshold
            val forward = if (isRtl) -1f else 1f
            val horizontal = dxPx * forward
            val predictedHorizontal = predictedDxPx * forward
            if (horizontal > threshold || predictedHorizontal > flickPx) return Keep
            if (horizontal < -threshold || predictedHorizontal < -flickPx) return Delete
            if (dyPx < -verticalThreshold && abs(dyPx) > abs(horizontal)) return Album
            if (predictedDyPx < -flickPx) return Album
            return null
        }
    }
}
