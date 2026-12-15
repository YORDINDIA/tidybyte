package com.sakshammittal.tidybyte.app.localization

import android.os.SystemClock
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.LocaleManagerCompat
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.app.moveNotice
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Read the recreated activity's resources on both sides of a per-app language change (AND-47). */
@RunWith(AndroidJUnit4::class)
class LocaleSwitchDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val systemLanguage get() = checkNotNull(LocaleManagerCompat.getSystemLocales(instrumentation.targetContext)[0]).language
    private val dropped = MutationResult(emptySet(), emptySet(), declined = false, dropped = setOf("a", "b"))

    private data class Labels(val haptics: String, val notice: String?)

    // On API 33+ the system dispatches the change asynchronously. The next onActivity may still see the old locale.
    private fun ActivityScenario<MainActivity>.select(locales: LocaleListCompat): Labels {
        val expected = if (locales.isEmpty) systemLanguage else checkNotNull(locales[0]).language
        onActivity { AppCompatDelegate.setApplicationLocales(locales) }
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var seen = ""
        var labels: Labels? = null
        do {
            instrumentation.waitForIdleSync()
            onActivity { activity ->
                val res = activity.resources
                seen = res.configuration.locales[0].language
                if (seen == expected) {
                    labels = Labels(res.getString(R.string.haptics), moveNotice(res, dropped))
                    assertEquals(res.getQuantityString(R.plurals.swipe_n_changed_not_moved, 2, 2), labels.notice)
                }
            }
            labels?.let { return it }
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Expected $expected after locale change, still saw $seen")
    }

    private fun withActivity(block: ActivityScenario<MainActivity>.() -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var previous = LocaleListCompat.getEmptyLocaleList()
            scenario.onActivity { previous = AppCompatDelegate.getApplicationLocales() }
            try {
                scenario.block()
            } finally {
                // AppCompat needs a live delegate to restore the user's selection.
                scenario.select(previous)
            }
        }
    }

    @Test
    fun switchingToArabicChangesTheVisibleStringsAndMoveNotice() = withActivity {
        val english = select(LocaleListCompat.forLanguageTags("en"))
        val arabic = select(LocaleListCompat.forLanguageTags("ar"))
        assertNotEquals(english.haptics, arabic.haptics)
        assertNotEquals(english.notice, arabic.notice)
    }

    @Test
    fun switchingBackRestoresTheSystemLanguage() = withActivity {
        val system = select(LocaleListCompat.getEmptyLocaleList())
        val other = if (systemLanguage == "ja") "en" else "ja"
        assertNotEquals(system, select(LocaleListCompat.forLanguageTags(other)))
        assertEquals(system, select(LocaleListCompat.getEmptyLocaleList()))
    }
}
