package com.sakshammittal.tidybyte.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val container get() = (composeRule.activity.application as TidyApplication).container

    /** TidyTheme sets light bar icons for a light theme; the robolectric system is light. */
    private fun lightBars(): Boolean {
        var light = false
        composeRule.runOnUiThread {
            val window = composeRule.activity.window
            light = WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars
        }
        return light
    }

    /** Off the main thread, as the app writes: the activity reads the same store on it. */
    private fun write(onboarded: Boolean, appearance: String) {
        val preferences = container.preferences
        container.appScope.launch {
            preferences.set(PrefKeys.hasCompletedOnboarding, onboarded)
            preferences.set(PrefKeys.appAppearancePreference, appearance)
        }
    }

    @Test
    fun mapsThePreference() {
        assertEquals(Appearance.System, appearanceOf("system"))
        assertEquals(Appearance.Light, appearanceOf("light"))
        assertEquals(Appearance.Dark, appearanceOf("dark"))
    }

    @Test
    fun darkAppliesUnderALightSystemInOnboardingAndTheApp() {
        composeRule.waitUntil(5_000) { lightBars() }

        write(onboarded = false, appearance = "dark")
        composeRule.waitUntil(5_000) { !lightBars() }

        write(onboarded = true, appearance = "dark")
        val skip = composeRule.activity.getString(R.string.skip)
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(skip).fetchSemanticsNodes().isEmpty() }
        composeRule.waitForIdle()
        assertFalse(lightBars())

        write(onboarded = true, appearance = "light")
        composeRule.waitUntil(5_000) { lightBars() }
    }
}
