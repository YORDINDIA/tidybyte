package com.sakshammittal.tidybyte.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class ThemeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun schemeFor(appearance: Appearance): Pair<ColorScheme, TidyColors> {
        lateinit var result: Pair<ColorScheme, TidyColors>
        composeRule.setContent {
            TidyTheme(appearance) { result = MaterialTheme.colorScheme to LocalTidyColors.current }
        }
        composeRule.waitForIdle()
        return result
    }

    @Test
    @Config(sdk = [30])
    fun api30UsesTheFallbackScheme() {
        val (scheme, tidy) = schemeFor(Appearance.Light)
        assertEquals(TidyLightColorScheme.primary, scheme.primary)
        assertEquals(TidyLightColorScheme.surfaceContainer, scheme.surfaceContainer)
        assertEquals(LightTidyColors, tidy)
    }

    @Test
    @Config(sdk = [30])
    fun api30DarkUsesTheFallbackDarkScheme() {
        val (scheme, tidy) = schemeFor(Appearance.Dark)
        assertEquals(TidyDarkColorScheme.primary, scheme.primary)
        assertEquals(DarkTidyColors, tidy)
    }

    @Test
    @Config(sdk = [34])
    fun api34UsesDynamicColorButKeepsTheSemanticColors() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val (light, lightTidy) = schemeFor(Appearance.Light)
        assertEquals(dynamicLightColorScheme(context).primary, light.primary)
        assertNotEquals(TidyLightColorScheme.primary, light.primary)
        assertEquals(LightTidyColors, lightTidy)
    }

    @Test
    @Config(sdk = [34])
    fun api34DarkUsesDynamicDark() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val (dark, darkTidy) = schemeFor(Appearance.Dark)
        assertEquals(dynamicDarkColorScheme(context).primary, dark.primary)
        assertEquals(DarkTidyColors, darkTidy)
    }
}
