package com.sakshammittal.tidybyte.feature.settings

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The Settings language list is hardcoded. It must match `res/xml/locales_config.xml`, or the picker offers a language the app cannot use. */
@RunWith(AndroidJUnit4::class)
class LanguageTagsTest {
    @Test
    fun theHardcodedLanguagesMatchTheLocalesConfig() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parser: XmlResourceParser = context.resources.getXml(R.xml.locales_config)
        val configured = mutableListOf<String>()
        while (parser.next() != XmlResourceParser.END_DOCUMENT) {
            if (parser.eventType == XmlResourceParser.START_TAG && parser.name == "locale") {
                configured += parser.getAttributeValue(ANDROID_NS, "name")
            }
        }
        assertEquals(21, LANGUAGE_TAGS.size)
        assertEquals(configured.sorted(), LANGUAGE_TAGS.sorted())
    }

    /** The platform reads Hebrew back as "he"; the list's "iw" row is the selected one. */
    @Test
    fun theStoredTagMapsToItsListEntry() {
        assertEquals("iw", languageOption("he"))
        assertEquals("iw", languageOption("iw"))
        assertEquals("pt-BR", languageOption("pt-BR"))
        assertEquals("zh-Hans", languageOption("zh-Hans"))
        assertEquals("", languageOption(""))
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
