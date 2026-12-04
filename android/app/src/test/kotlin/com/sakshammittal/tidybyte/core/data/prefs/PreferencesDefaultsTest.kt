package com.sakshammittal.tidybyte.core.data.prefs

import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.fakes.testPreferences
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreferencesDefaultsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + Job())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun anEmptyStoreReadsAsTheIosDefaults() = runTest {
        val settings = testPreferences(tmp.root, scope).settings.first()
        assertEquals(AppSettings(), settings)
        assertEquals(SwipeFilter.NotSwipedYet, settings.defaultSwipeFilter)
        assertEquals(5.0, settings.similarPhotoTimeWindow, 0.0)
        assertEquals(BlurSensitivity.Medium, settings.blurSensitivity)
        assertEquals(CategorySensitivity.Balanced, settings.smartCategorySensitivity)
        assertEquals(10_000_000L, settings.largeFileThresholdBytes)
        assertEquals("1080p", settings.defaultCompressionPreset)
        assertEquals("high", settings.defaultPhotoCompressionPreset)
        assertEquals(true, settings.deletePhotoOriginalsAfterCompression)
        assertEquals("recentlyAdded", settings.photoCompressionSortOrder)
        assertEquals(true, settings.hapticsEnabled)
        assertEquals("system", settings.appAppearancePreference)
        assertNull(settings.chatAlbumIDs)
        assertNull(settings.reduceSwipeMotion)
        assertNull(settings.mediaSource)
    }

    @Test
    fun invalidValuesReadAsDefaults() = runTest {
        val prefs = testPreferences(tmp.root, scope)
        prefs.set(PrefKeys.defaultSwipeFilter, "screenshots")
        prefs.set(PrefKeys.similarPhotoTimeWindow, 0.0)
        prefs.set(PrefKeys.blurSensitivity, "medium")
        prefs.set(PrefKeys.smartCategorySensitivity, "loose")
        prefs.set(PrefKeys.largeFileThresholdMB, 0.0)
        prefs.set(PrefKeys.photoCompressionSortOrder, "random")
        prefs.set(PrefKeys.reminderWeekday, 8)
        prefs.set(PrefKeys.appAppearancePreference, "system")
        prefs.set(PrefKeys.lastStorageScanAt, 0L)
        assertEquals(AppSettings(), prefs.settings.first())
    }

    @Test
    fun storedValuesReadBack() = runTest {
        val prefs = testPreferences(tmp.root, scope)
        prefs.set(PrefKeys.defaultSwipeFilter, "notInAnyAlbum")
        prefs.set(PrefKeys.blurSensitivity, "High")
        prefs.set(PrefKeys.smartCategorySensitivity, "Strict")
        prefs.set(PrefKeys.largeFileThresholdMB, 25.0)
        prefs.set(PrefKeys.reminderWeekday, 1)
        prefs.set(PrefKeys.recentAlbumIds, "Pictures/Trips/\nDCIM/Camera/")
        prefs.set(PrefKeys.chatAlbumIDs, emptySet())
        prefs.set(PrefKeys.reduceSwipeMotion, false)
        prefs.set(PrefKeys.appAppearancePreference, "dark")
        val settings = prefs.settings.first()
        assertEquals(SwipeFilter.NotInAnyAlbum, settings.defaultSwipeFilter)
        assertEquals(BlurSensitivity.High, settings.blurSensitivity)
        assertEquals(CategorySensitivity.Strict, settings.smartCategorySensitivity)
        assertEquals(25_000_000L, settings.largeFileThresholdBytes)
        assertEquals(1, settings.reminderWeekday)
        assertEquals(listOf("Pictures/Trips/", "DCIM/Camera/"), settings.recentAlbumIds)
        assertEquals(emptySet<String>(), settings.chatAlbumIDs)
        assertEquals(false, settings.reduceSwipeMotion)
        assertEquals("dark", settings.appAppearancePreference)
    }

    @Test
    fun unsetWeekdayIsTheDeviceFirstWeekday() = runTest {
        val prefs = testPreferences(tmp.root, scope)
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals(7, prefs.settings.first().reminderWeekday)
            Locale.setDefault(Locale.GERMANY)
            assertEquals(1, prefs.settings.first().reminderWeekday)
            prefs.set(PrefKeys.reminderWeekday, 5)
            assertEquals(5, prefs.settings.first().reminderWeekday)
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun settingNullRemovesTheKey() = runTest {
        val prefs = testPreferences(tmp.root, scope)
        prefs.set(PrefKeys.mediaSource, "googlePhotos")
        assertEquals("googlePhotos", prefs.get(PrefKeys.mediaSource))
        prefs.set(PrefKeys.mediaSource, null)
        assertNull(prefs.get(PrefKeys.mediaSource))
        assertEquals("mediaGeneration.external_primary", PrefKeys.mediaGeneration("external_primary").name)
    }
}
