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

    /** One rounded form on every tab and the widget, so a total never reads 1.78 GB in one place and 1.8 GB in another. */
    @Test
    fun fileSizeRoundsToTheShortForm() {
        assertEquals("1.2 GB", Formatters.fileSize(context, 1_234_000_000))
        assertEquals("10 MB", Formatters.fileSize(context, 10_000_000))
    }
}
