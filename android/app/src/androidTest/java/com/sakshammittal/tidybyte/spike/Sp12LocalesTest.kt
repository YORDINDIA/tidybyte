package com.sakshammittal.tidybyte.spike

import android.content.res.Resources
import android.os.SystemClock
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.MainActivity
import com.sakshammittal.tidybyte.spike.Spike.instr
import com.sakshammittal.tidybyte.spike.Spike.log
import com.sakshammittal.tidybyte.testing.markOnboarded
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SP12: per-app languages through AppCompat on API 30 and 36, and the system-locale fallback to values-b+zh+Hans. */
@RunWith(AndroidJUnit4::class)
class Sp12LocalesTest {
    private data class Seen(val text: String, val locales: String, val configRtl: Boolean, val viewRtl: Boolean)

    private fun ActivityScenario<MainActivity>.seen(): Seen {
        var s: Seen? = null
        onActivity { a ->
            s = Seen(
                a.getString(R.string.cancel),
                a.resources.configuration.locales.toLanguageTags(),
                a.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL,
                a.window.decorView.layoutDirection == View.LAYOUT_DIRECTION_RTL,
            )
        }
        return s!!
    }

    private fun appLocales(): String {
        var tags = ""
        instr.runOnMainSync { tags = AppCompatDelegate.getApplicationLocales().toLanguageTags() }
        return tags
    }

    @Test
    fun perAppLocales() {
        val expected = linkedMapOf("ar" to ("إلغاء" to true), "iw" to ("ביטול" to true), "zh-Hans" to ("取消" to false), "pt-BR" to ("Cancelar" to false))
        val pre = appLocales()
        log("SP12 system=${Resources.getSystem().configuration.locales.toLanguageTags()} appLocalesAtStart='$pre'")
        assertTrue("per-app locales must start empty", pre.isEmpty())
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            val en = sc.seen()
            log("SP12 baseline $en")
            val results = linkedMapOf<String, Seen>()
            try {
                for (tag in expected.keys) {
                    instr.runOnMainSync { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag)) }
                    val end = SystemClock.elapsedRealtime() + 15_000
                    var s = sc.seen()
                    while (s.text != expected.getValue(tag).first && SystemClock.elapsedRealtime() < end) {
                        SystemClock.sleep(300)
                        instr.waitForIdleSync()
                        s = sc.seen()
                    }
                    // The recreated decor view resolves its layout direction on the first layout pass.
                    instr.waitForIdleSync()
                    SystemClock.sleep(500)
                    s = sc.seen()
                    results[tag] = s
                    log("SP12 set '$tag' -> appLocales='${appLocales()}' $s")
                }
            } finally {
                instr.runOnMainSync { AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList()) }
                SystemClock.sleep(1_500)
                log("SP12 reset -> appLocales='${appLocales()}' ${sc.seen()}")
            }
            for ((tag, s) in results) {
                val (text, rtl) = expected.getValue(tag)
                assertNotEquals(en.text, s.text)
                assertEquals(tag, text, s.text)
                assertEquals("$tag config RTL", rtl, s.configRtl)
                assertEquals("$tag view RTL", rtl, s.viewRtl)
            }
        }
    }

    /** Host sets the system locale to zh-CN first; the app locale list must be empty. */
    @Test
    fun systemZhCnPicksHans() {
        val sys = Resources.getSystem().configuration.locales.toLanguageTags()
        val app = appLocales()
        assumeTrue("set the system locale to zh-CN on the host first", sys.startsWith("zh"))
        markOnboarded()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            val s = sc.seen()
            log("SP12 system=$sys appLocales='$app' -> $s")
            assertEquals("取消", s.text)
        }
    }
}
