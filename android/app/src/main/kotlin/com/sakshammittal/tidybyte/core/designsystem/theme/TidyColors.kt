package com.sakshammittal.tidybyte.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Fixed semantic colors from iOS `Color+Theme.swift`. Dynamic color never replaces them: keep, delete
 * and action must look the same on every phone. Fills carry [onFill] text at 4.5:1 or more; the text
 * colors clear 4.5:1 on `surface` and `surfaceContainer` of the fallback scheme (ContrastTest).
 * Use them for keep, delete and action only.
 */
@Immutable
data class TidyColors(
    val keepFill: Color,
    val deleteFill: Color,
    val actionFill: Color,
    val neutralFill: Color,
    val onFill: Color,
    val keepText: Color,
    val deleteText: Color,
    val actionText: Color,
    val warningText: Color,
    val footnoteText: Color,
    /** Icons and badges of the Screenshots tool. Not for text: it is 3.5:1 on light surfaces. */
    val screenshotTint: Color,
)

private val Fills = TidyColors(
    keepFill = Color(0xFF1E7B34),
    deleteFill = Color(0xFFC4302B),
    actionFill = Color(0xFF0060C8),
    neutralFill = Color(0xFF6E6E73),
    onFill = Color.White,
    keepText = Color(0xFF1E7B34),
    deleteText = Color(0xFFB3261E),
    actionText = Color(0xFF0060C8),
    warningText = Color(0xFF8F5600),
    footnoteText = Color(0xFF5A5A61),
    screenshotTint = Color(0xFFB57900),
)

val LightTidyColors = Fills

val DarkTidyColors = Fills.copy(
    keepText = Color(0xFF30D158),
    deleteText = Color(0xFFFF6961),
    // iOS uses #0A84FF; that is 4.48:1 on the dark surfaceContainer, so this takes Apple's
    // increased-contrast dark blue.
    actionText = Color(0xFF409CFF),
    warningText = Color(0xFFFFB340),
    footnoteText = Color(0xFFAEAEB2),
    // iOS systemYellow, dark.
    screenshotTint = Color(0xFFFFD60A),
)

val LocalTidyColors = staticCompositionLocalOf { LightTidyColors }
