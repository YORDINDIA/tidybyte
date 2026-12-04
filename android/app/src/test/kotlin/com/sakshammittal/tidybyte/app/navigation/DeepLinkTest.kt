package com.sakshammittal.tidybyte.app.navigation

import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkTest {
    @Test
    fun parsesTheFiveForms() {
        assertEquals(DeepLink.Storage, DeepLink.parse("tidybyte://storage"))
        assertEquals(DeepLink.Activity, DeepLink.parse("tidybyte://activity"))
        assertEquals(DeepLink.Swipe, DeepLink.parse("tidybyte://swipe"))
        assertEquals(DeepLink.CleanupHome, DeepLink.parse("tidybyte://cleanup"))
        assertEquals(DeepLink.Tool(CleanupTool.LargeFiles), DeepLink.parse("tidybyte://cleanup/largeFiles"))
    }

    @Test
    fun parsesEveryToolKey() {
        assertEquals(13, CleanupTool.entries.size)
        CleanupTool.entries.forEach {
            assertEquals(it.name, DeepLink.Tool(it), DeepLink.parse("tidybyte://cleanup/${it.key}"))
        }
    }

    @Test
    fun allowsATrailingSlash() {
        assertEquals(DeepLink.Storage, DeepLink.parse("tidybyte://storage/"))
        assertEquals(DeepLink.Tool(CleanupTool.Screenshots), DeepLink.parse("tidybyte://cleanup/screenshots/"))
    }

    @Test
    fun rejectsInvalidInput() {
        listOf(
            null,
            "https://storage",
            "tidybyte://settings",
            "tidybyte://cleanup/livePhotos",
            "tidybyte://cleanup/duplicates/extra",
            "tidybyte://storage/extra",
            "tidybyte://cleanup/%zz",
            "",
        ).forEach { assertNull(it, DeepLink.parse(it)) }
    }
}
