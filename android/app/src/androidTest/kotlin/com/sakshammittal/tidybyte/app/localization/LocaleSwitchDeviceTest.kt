package com.sakshammittal.tidybyte.app.localization

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Per-app language switch on a device: the activity recreates in the chosen locale and a catalog string changes.
 * Compile-only in this change; QA runs it on API 30 and API 36 (AND-47).
 */
@RunWith(AndroidJUnit4::class)
class LocaleSwitchDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun restoreSystemLocale() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Test
    fun switchingToArabicChangesTheVisibleStrings() {
        val english = context.getString(R.string.haptics)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar")) }
            scenario.onActivity { activity ->
                assertNotEquals(english, activity.getString(R.string.haptics))
            }
        }
    }

    @Test
    fun switchingBackToTheSystemLocaleRestoresEnglish() {
        val english = context.getString(R.string.haptics)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ja")) }
            scenario.onActivity { AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList()) }
            scenario.onActivity { activity ->
                assertEquals(english, activity.getString(R.string.haptics))
            }
        }
    }
}
