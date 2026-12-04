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
    fun ignoresExtraPathLikeIos() {
        assertEquals(DeepLink.Storage, DeepLink.parse("tidybyte://storage/"))
        assertEquals(DeepLink.Storage, DeepLink.parse("tidybyte://storage/extra"))
        assertEquals(DeepLink.Tool(CleanupTool.Screenshots), DeepLink.parse("tidybyte://cleanup/screenshots/"))
        assertEquals(DeepLink.Tool(CleanupTool.Duplicates), DeepLink.parse("tidybyte://cleanup/duplicates/extra"))
    }

    @Test
    fun unknownToolOpensCleanupHome() {
        assertEquals(DeepLink.CleanupHome, DeepLink.parse("tidybyte://cleanup/livePhotos"))
        assertEquals(DeepLink.CleanupHome, DeepLink.parse("tidybyte://cleanup/"))
    }

    @Test
    fun rejectsInvalidInput() {
        listOf(
            null,
            "",
            "https://storage",
            "tidybyte:storage",
            "tidybyte://settings",
            "tidybyte://Storage",
            "tidybyte://cleanup/%zz",
        ).forEach { assertNull(it, DeepLink.parse(it)) }
    }
}
