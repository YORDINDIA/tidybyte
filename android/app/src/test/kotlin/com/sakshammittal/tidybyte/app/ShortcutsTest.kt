package com.sakshammittal.tidybyte.app

import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.DeepLink
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AND-45: every static shortcut opens a target that [DeepLink.parse] resolves, and each label is a real string. */
@RunWith(AndroidJUnit4::class)
class ShortcutsTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val android = "http://schemas.android.com/apk/res/android"

    private data class Shortcut(val id: String, val data: String, val target: String, val labelRes: Int)

    private fun shortcuts(): List<Shortcut> {
        val parser: XmlResourceParser = context.resources.getXml(R.xml.shortcuts)
        val found = mutableListOf<Shortcut>()
        var id: String? = null
        var label = 0
        while (parser.next() != XmlResourceParser.END_DOCUMENT) {
            if (parser.eventType != XmlResourceParser.START_TAG) continue
            when (parser.name) {
                "shortcut" -> {
                    id = parser.getAttributeValue(android, "shortcutId")
                    label = parser.getAttributeResourceValue(android, "shortcutShortLabel", 0)
                }
                "intent" -> found += Shortcut(
                    id = requireNotNull(id),
                    data = requireNotNull(parser.getAttributeValue(android, "data")),
                    target = requireNotNull(parser.getAttributeValue(android, "targetClass")),
                    labelRes = label,
                )
            }
        }
        return found
    }

    @Test
    fun everyShortcutResolvesThroughDeepLink() {
        val all = shortcuts()
        assertEquals(listOf("storage", "activity", "swipe", "screenshots"), all.map { it.id })
        all.forEach { shortcut ->
            assertNotNull("${shortcut.id} must parse", DeepLink.parse(shortcut.data))
        }
        assertEquals(DeepLink.Storage, DeepLink.parse(all[0].data))
        assertEquals(DeepLink.Activity, DeepLink.parse(all[1].data))
        assertEquals(DeepLink.Swipe, DeepLink.parse(all[2].data))
        // PRD §7 and iOS CleanScreenshotsIntent: the fourth shortcut opens the Screenshots tool, not Cleanup home.
        assertEquals(DeepLink.Tool(CleanupTool.Screenshots), DeepLink.parse(all[3].data))
    }

    @Test
    fun everyShortcutOpensTheMainActivity() {
        shortcuts().forEach { assertEquals("MainActivity", it.target.substringAfterLast('.')) }
    }

    @Test
    fun everyShortcutHasAResolvedLabel() {
        shortcuts().forEach { shortcut ->
            assertTrue("${shortcut.id} needs a string label", context.getString(shortcut.labelRes).isNotBlank())
        }
    }
}
