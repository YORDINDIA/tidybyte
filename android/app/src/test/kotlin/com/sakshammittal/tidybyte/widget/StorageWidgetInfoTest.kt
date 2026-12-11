package com.sakshammittal.tidybyte.widget

import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageWidgetInfoTest {
    /** The age line is computed when the widget draws; with no periodic update it froze once snapshots stopped. */
    @Test
    fun theWidgetRedrawsAtLeastDailySoTheAgeLineCanAppear() {
        val parser = ApplicationProvider.getApplicationContext<android.content.Context>().resources.getXml(R.xml.storage_widget_info)
        var period = -1
        while (parser.next() != XmlResourceParser.END_DOCUMENT) {
            if (parser.eventType == XmlResourceParser.START_TAG && parser.name == "appwidget-provider") {
                period = parser.getAttributeIntValue("http://schemas.android.com/apk/res/android", "updatePeriodMillis", 0)
            }
        }
        assertTrue("updatePeriodMillis = $period", period in TimeUnit.MINUTES.toMillis(30)..TimeUnit.DAYS.toMillis(1))
    }
}
