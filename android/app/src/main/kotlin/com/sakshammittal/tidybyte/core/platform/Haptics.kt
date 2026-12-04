package com.sakshammittal.tidybyte.core.platform

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView

/** Swipe-deck haptics through the view, so the system haptics setting applies. Every call is a no-op when [enabled] is false. */
@Stable
class Haptics(private val view: View, private val enabled: () -> Boolean) {
    fun dragStart() = perform(HapticFeedbackConstants.GESTURE_START)

    fun commit() = perform(HapticFeedbackConstants.CONFIRM)

    fun skip() = perform(HapticFeedbackConstants.VIRTUAL_KEY)

    fun blocked() = perform(HapticFeedbackConstants.REJECT)

    fun tick() = perform(HapticFeedbackConstants.CLOCK_TICK)

    private fun perform(type: Int) {
        if (enabled()) view.performHapticFeedback(type)
    }
}

/** [enabled] is `AppSettings.hapticsEnabled`. */
@Composable
fun rememberHaptics(enabled: Boolean): Haptics {
    val view = LocalView.current
    val current = rememberUpdatedState(enabled)
    return remember(view) { Haptics(view) { current.value } }
}
