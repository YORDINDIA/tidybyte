package com.sakshammittal.tidybyte.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/** WCAG 2 contrast of the fixed semantic colors on the fallback scheme. Prints every ratio; fails with the pair names. */
class ContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun check(mode: String, tidy: TidyColors, scheme: ColorScheme): List<String> {
        val surfaces = mapOf("surface" to scheme.surface, "surfaceContainer" to scheme.surfaceContainer)
        val text = mapOf(
            "keepText" to tidy.keepText,
            "deleteText" to tidy.deleteText,
            "actionText" to tidy.actionText,
            "warningText" to tidy.warningText,
            "footnoteText" to tidy.footnoteText,
        )
        val fills = mapOf(
            "keepFill" to tidy.keepFill,
            "deleteFill" to tidy.deleteFill,
            "actionFill" to tidy.actionFill,
            "neutralFill" to tidy.neutralFill,
        )
        // (pair name, ratio, minimum). Text needs 4.5:1; the screenshot tint is icon-only, so 3:1 (WCAG 1.4.11).
        val pairs = text.flatMap { (t, c) -> surfaces.map { (s, bg) -> Triple("$mode $t on $s", ratio(c, bg), 4.5) } } +
            fills.map { (f, c) -> Triple("$mode onFill on $f", ratio(tidy.onFill, c), 4.5) } +
            surfaces.map { (s, bg) -> Triple("$mode screenshotTint (icon) on $s", ratio(tidy.screenshotTint, bg), 3.0) } +
            // DestructiveConfirmDialog sets its confirm label on the dialog container.
            Triple("$mode deleteText on surfaceContainerHigh (dialog)", ratio(tidy.deleteText, scheme.surfaceContainerHigh), 4.5)
        pairs.sortedBy { it.second }.forEach { (name, r, minimum) -> println("%-48s %.2f (min %.1f)".format(name, r, minimum)) }
        // Not a rule, a warning for feature code: semantic text on the higher containers (dialogs, filled cards).
        val higher = mapOf("surfaceContainerHigh" to scheme.surfaceContainerHigh, "surfaceContainerHighest" to scheme.surfaceContainerHighest)
        text.forEach { (t, c) ->
            higher.forEach { (s, bg) -> ratio(c, bg).takeIf { it < 4.5 }?.let { println("WARNING $mode $t on $s %.2f".format(it)) } }
        }
        return pairs.filter { it.second < it.third }.map { "${it.first}: %.2f < %.1f".format(it.second, it.third) }
    }

    @Test
    fun semanticColorsClearTheirSurfaces() {
        val failures = check("light", LightTidyColors, TidyLightColorScheme) + check("dark", DarkTidyColors, TidyDarkColorScheme)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
