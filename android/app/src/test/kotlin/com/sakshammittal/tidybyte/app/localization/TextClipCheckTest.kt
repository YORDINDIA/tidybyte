package com.sakshammittal.tidybyte.app.localization

import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Text
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import org.junit.Assert.assertEquals

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Proves the clip check flags real overflow before FontScaleFitTest relies on it. A long single-line label in a
 * 40 dp box must clip in English, Arabic and Tamil; a short label must not; a font scale mismatch must be reported.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp")
class TextClipCheckTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val long = "This label is far too long to fit in a forty dp box at all"
    private val longArabic = "هذا النص طويل جدا ولن يتسع في مربع صغير على الإطلاق"
    private val longTamil = "இந்த உரை நாற்பது டிபி பெட்டியில் பொருந்தாத அளவுக்கு மிக நீளமானது"

    private fun label(text: String, boxWidthDp: Int = 40, fontScale: Float = 1.3f) {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(context.resources.displayMetrics.density, fontScale)) {
                TidyTheme(Appearance.Light) {
                    Box(Modifier.width(boxWidthDp.dp)) {
                        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    @Test
    fun flagsTextTallerThanItsBox() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(context.resources.displayMetrics.density, 1.3f)) {
                TidyTheme(Appearance.Light) {
                    Box(Modifier.width(200.dp).height(12.dp)) { Text("two lines of wrapping text that cannot fit") }
                }
            }
        }
        val clips = composeRule.scanComposed(1.3f).clips.toList()
        assertTrue("expected a height clip, got $clips", clips.any { it.contains("taller") })
    }

    @Test
    fun flagsLongLabelInEnglish() {
        label(long)
        val clips = composeRule.scanComposed(1.3f).clips.toList()
        assertTrue("expected a clip, got $clips", clips.isNotEmpty())
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun flagsLongLabelInArabic() {
        label(longArabic)
        val clips = composeRule.scanComposed(1.3f).clips.toList()
        assertTrue("expected a clip, got $clips", clips.isNotEmpty())
    }

    @Test
    @Config(qualifiers = "ta-w412dp-h915dp")
    fun flagsLongLabelInTamil() {
        label(longTamil)
        val clips = composeRule.scanComposed(1.3f).clips.toList()
        assertTrue("expected a clip, got $clips", clips.isNotEmpty())
    }

    @Test
    fun passesShortLabel() {
        label("OK", boxWidthDp = 300)
        assertEquals(emptyList<String>(), composeRule.scanComposed(1.3f).clips.toList())
    }

    @Test
    fun flagsFontScaleMismatch() {
        // The layout runs at 1.0, but the check expects 1.3: the check must report it.
        label("OK", boxWidthDp = 300, fontScale = 1f)
        val clips = composeRule.scanComposed(1.3f).clips.toList()
        assertTrue("expected a scale mismatch, got $clips", clips.any { it.contains("font scale") })
    }

    @Test
    @Config(qualifiers = "ta-w412dp-h915dp")
    fun tamilGlyphsArePresent() {
        // Without the glyphs the width check measures boxes, not text, so it must not pass as verified.
        assertTrue("no Tamil glyph in the test font", Paint().hasGlyph("த"))
    }

    @Test
    @Config(qualifiers = "ml-w412dp-h915dp")
    fun malayalamGlyphsArePresent() {
        assertTrue("no Malayalam glyph in the test font", Paint().hasGlyph("മ"))
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun arabicGlyphsArePresent() {
        assertTrue("no Arabic glyph in the test font", Paint().hasGlyph("ع"))
    }
}
