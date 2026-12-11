package com.sakshammittal.tidybyte.core.platform

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormattersTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Dashboards and the widget share one rounded form; the long form keeps two decimals. */
    @Test
    fun shortFileSizeRoundsAndFileSizeDoesNot() {
        assertEquals("1.2 GB", Formatters.shortFileSize(context, 1_234_000_000))
        assertEquals("1.23 GB", Formatters.fileSize(context, 1_234_000_000))
    }
}
