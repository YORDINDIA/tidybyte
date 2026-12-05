package com.sakshammittal.tidybyte.core.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.sakshammittal.tidybyte.core.media.api.BlurSensitivity
import com.sakshammittal.tidybyte.core.media.api.CategorySensitivity
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import java.io.IOException
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.datastore.preferences.core.Preferences as StorePreferences

/** DataStore keys: the iOS names of `AppPreferences.swift:35-65` plus the Android-only keys at the end. */
object PrefKeys {
    /** A [SwipeFilter.deckKey]: `notSwipedYet`, `allMedia` or `notInAnyAlbum` (the iOS raw values). */
    val defaultSwipeFilter = stringPreferencesKey("defaultSwipeFilter")
    val similarPhotoTimeWindow = doublePreferencesKey("similarPhotoTimeWindow")
    /** A [BlurSensitivity] name. */
    val blurSensitivity = stringPreferencesKey("blurSensitivity")
    /** A [CategorySensitivity] name. */
    val smartCategorySensitivity = stringPreferencesKey("smartCategorySensitivity")
    /** Decimal MB. */
    val largeFileThresholdMB = doublePreferencesKey("largeFileThresholdMB")
    val hasSeenZoomHint = booleanPreferencesKey("hasSeenZoomHint")
    val defaultCompressionPreset = stringPreferencesKey("defaultCompressionPreset")
    val defaultPhotoCompressionPreset = stringPreferencesKey("defaultPhotoCompressionPreset")
    val deletePhotoOriginalsAfterCompression = booleanPreferencesKey("deletePhotoOriginalsAfterCompression")
    /** `recentlyAdded`, `dateTaken` or `largestFirst`. */
    val photoCompressionSortOrder = stringPreferencesKey("photoCompressionSortOrder")
    val cleanupRemindersEnabled = booleanPreferencesKey("cleanupRemindersEnabled")
    /** ISO day of week, 1-7, Monday = 1. iOS stores Sunday = 1; data never moves between the platforms. */
    val reminderWeekday = intPreferencesKey("reminderWeekday")
    /** Up to 5 `RELATIVE_PATH` values, newest first, joined with '\n' (a set would lose the order). */
    val recentAlbumIds = stringPreferencesKey("recentAlbumIds")
    /** Epoch ms. */
    val lastStorageScanAt = longPreferencesKey("lastStorageScanAt")
    val successfulActionCount = intPreferencesKey("successfulActionCount")
    /** Epoch ms. */
    val lastReviewPromptAt = longPreferencesKey("lastReviewPromptAt")
    val pendingReviewMilestone = booleanPreferencesKey("pendingReviewMilestone")
    /** `RELATIVE_PATH` values such as `Pictures/WhatsApp/`. Unset = the default chat-folder match (PRD §3.2). */
    val chatAlbumIDs = stringSetPreferencesKey("chatAlbumIDs")
    val hasRatedApp = booleanPreferencesKey("hasRatedApp")
    val lifetimeFreedBytes = longPreferencesKey("lifetimeFreedBytes")
    val lifetimeItemCount = intPreferencesKey("lifetimeItemCount")
    val hasCompletedOnboarding = booleanPreferencesKey("hasCompletedOnboarding")
    val hasSeenLimitedLibraryNotice = booleanPreferencesKey("hasSeenLimitedLibraryNotice")
    val hapticsEnabled = booleanPreferencesKey("hapticsEnabled")
    /** Unset follows the system animator duration scale; a set value wins. */
    val reduceSwipeMotion = booleanPreferencesKey("reduceSwipeMotion")
    val swipeUndoHintCount = intPreferencesKey("swipeUndoHintCount")
    /** `light` or `dark`. Unset = follow the system (iOS removes the key for "system"). */
    val appAppearancePreference = stringPreferencesKey("appAppearancePreference")
    /** Unset = this phone; `googlePhotos` = the Google Photos source (`google` flavor only). */
    val mediaSource = stringPreferencesKey("mediaSource")

    /** Android only: the last seen `MediaStore.getVersion()`. */
    val mediaStoreVersion = stringPreferencesKey("mediaStoreVersion")

    /** Android only: the last seen `MediaStore.getGeneration(volume)`. */
    fun mediaGeneration(volume: String) = longPreferencesKey("mediaGeneration.$volume")

    /** Android only: a media permission request got an answer once, so no rationale now means "denied forever". */
    val hasRequestedMediaAccess = booleanPreferencesKey("hasRequestedMediaAccess")
}

/** Typed settings. A missing or invalid value reads as the iOS default (`AppPreferences.swift:26-31`, :68-165). */
data class AppSettings(
    val defaultSwipeFilter: SwipeFilter = SwipeFilter.NotSwipedYet,
    val similarPhotoTimeWindow: Double = 5.0,
    val blurSensitivity: BlurSensitivity = BlurSensitivity.Medium,
    val smartCategorySensitivity: CategorySensitivity = CategorySensitivity.Balanced,
    val largeFileThresholdMB: Double = 10.0,
    val hasSeenZoomHint: Boolean = false,
    val defaultCompressionPreset: String = "1080p",
    val defaultPhotoCompressionPreset: String = "high",
    val deletePhotoOriginalsAfterCompression: Boolean = true,
    val photoCompressionSortOrder: String = "recentlyAdded",
    val cleanupRemindersEnabled: Boolean = false,
    /** Unset = the device's first weekday, as iOS (`AppPreferences.swift:149-152`). */
    val reminderWeekday: Int = deviceFirstWeekday(),
    val recentAlbumIds: List<String> = emptyList(),
    val lastStorageScanAt: Long? = null,
    val successfulActionCount: Int = 0,
    val lastReviewPromptAt: Long? = null,
    val pendingReviewMilestone: Boolean = false,
    val chatAlbumIDs: Set<String>? = null,
    val hasRatedApp: Boolean = false,
    val lifetimeFreedBytes: Long = 0,
    val lifetimeItemCount: Int = 0,
    val hasCompletedOnboarding: Boolean = false,
    val hasSeenLimitedLibraryNotice: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val reduceSwipeMotion: Boolean? = null,
    val swipeUndoHintCount: Int = 0,
    val appAppearancePreference: String = "system",
    val mediaSource: String? = null,
) {
    /** Decimal MB to bytes, as iOS `largeFileThresholdBytes`. */
    val largeFileThresholdBytes: Long get() = (largeFileThresholdMB * 1_000_000).toLong()
}

/** The app's preferences DataStore. Keys and defaults match iOS; see [PrefKeys] and [AppSettings]. */
class Preferences(private val store: DataStore<StorePreferences>) {
    private val data: Flow<StorePreferences> = store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    val settings: Flow<AppSettings> = data.map(::toSettings)

    suspend fun <T> get(key: StorePreferences.Key<T>): T? = data.first()[key]

    /** Null removes the key. */
    suspend fun <T> set(key: StorePreferences.Key<T>, value: T?) {
        store.edit { if (value == null) it.remove(key) else it[key] = value }
    }

    /**
     * Counts one fully successful action (nothing failed or cancelled, at least one item affected) and returns
     * true when the caller should show the review prompt. iOS `recordSuccessfulAction` (`AppPreferences.swift:311-322`).
     */
    suspend fun recordSuccessfulAction(nowMs: Long): Boolean {
        var show = false
        store.edit {
            val count = (it[PrefKeys.successfulActionCount] ?: 0) + 1
            it[PrefKeys.successfulActionCount] = count
            show = shouldRequestReview(
                successCount = count,
                lastPromptAtMs = it[PrefKeys.lastReviewPromptAt]?.takeIf { at -> at != 0L },
                hasRated = it[PrefKeys.hasRatedApp] == true,
                nowMs = nowMs,
            )
        }
        return show
    }

    companion object {
        private val reviewMilestones = setOf(1, 3, 10, 25)
        private const val REVIEW_COOLDOWN_MS = 60L * 24 * 60 * 60 * 1000

        /** iOS `shouldRequestReview` (`AppPreferences.swift:270-304`): milestones 1, 3, 10, 25, then every 50th; 60-day cooldown; never after rating. */
        fun shouldRequestReview(successCount: Int, lastPromptAtMs: Long?, hasRated: Boolean, nowMs: Long): Boolean {
            if (hasRated) return false
            val isMilestone = successCount in reviewMilestones || (successCount > 0 && successCount % 50 == 0)
            if (!isMilestone) return false
            return lastPromptAtMs == null || nowMs - lastPromptAtMs >= REVIEW_COOLDOWN_MS
        }

        private fun toSettings(p: StorePreferences) = AppSettings(
            defaultSwipeFilter = listOf(SwipeFilter.NotSwipedYet, SwipeFilter.AllMedia, SwipeFilter.NotInAnyAlbum)
                .firstOrNull { it.deckKey == p[PrefKeys.defaultSwipeFilter] } ?: SwipeFilter.NotSwipedYet,
            similarPhotoTimeWindow = p[PrefKeys.similarPhotoTimeWindow]?.takeIf { it != 0.0 } ?: 5.0,
            blurSensitivity = BlurSensitivity.entries.firstOrNull { it.name == p[PrefKeys.blurSensitivity] }
                ?: BlurSensitivity.Medium,
            smartCategorySensitivity = CategorySensitivity.entries
                .firstOrNull { it.name == p[PrefKeys.smartCategorySensitivity] } ?: CategorySensitivity.Balanced,
            largeFileThresholdMB = p[PrefKeys.largeFileThresholdMB]?.takeIf { it != 0.0 } ?: 10.0,
            hasSeenZoomHint = p[PrefKeys.hasSeenZoomHint] ?: false,
            defaultCompressionPreset = p[PrefKeys.defaultCompressionPreset] ?: "1080p",
            defaultPhotoCompressionPreset = p[PrefKeys.defaultPhotoCompressionPreset] ?: "high",
            deletePhotoOriginalsAfterCompression = p[PrefKeys.deletePhotoOriginalsAfterCompression] ?: true,
            photoCompressionSortOrder = p[PrefKeys.photoCompressionSortOrder]
                ?.takeIf { it in setOf("recentlyAdded", "dateTaken", "largestFirst") } ?: "recentlyAdded",
            cleanupRemindersEnabled = p[PrefKeys.cleanupRemindersEnabled] ?: false,
            reminderWeekday = p[PrefKeys.reminderWeekday]?.takeIf { it in 1..7 } ?: deviceFirstWeekday(),
            recentAlbumIds = p[PrefKeys.recentAlbumIds]?.split('\n')?.filter { it.isNotEmpty() }.orEmpty(),
            lastStorageScanAt = p[PrefKeys.lastStorageScanAt]?.takeIf { it != 0L },
            successfulActionCount = p[PrefKeys.successfulActionCount] ?: 0,
            lastReviewPromptAt = p[PrefKeys.lastReviewPromptAt]?.takeIf { it != 0L },
            pendingReviewMilestone = p[PrefKeys.pendingReviewMilestone] ?: false,
            chatAlbumIDs = p[PrefKeys.chatAlbumIDs],
            hasRatedApp = p[PrefKeys.hasRatedApp] ?: false,
            lifetimeFreedBytes = p[PrefKeys.lifetimeFreedBytes] ?: 0,
            lifetimeItemCount = p[PrefKeys.lifetimeItemCount] ?: 0,
            hasCompletedOnboarding = p[PrefKeys.hasCompletedOnboarding] ?: false,
            hasSeenLimitedLibraryNotice = p[PrefKeys.hasSeenLimitedLibraryNotice] ?: false,
            hapticsEnabled = p[PrefKeys.hapticsEnabled] ?: true,
            reduceSwipeMotion = p[PrefKeys.reduceSwipeMotion],
            swipeUndoHintCount = p[PrefKeys.swipeUndoHintCount] ?: 0,
            appAppearancePreference = p[PrefKeys.appAppearancePreference]?.takeIf { it == "light" || it == "dark" } ?: "system",
            mediaSource = p[PrefKeys.mediaSource],
        )
    }
}

/** ISO day 1-7 (Monday = 1) on which the default locale's week starts. */
private fun deviceFirstWeekday(): Int = WeekFields.of(Locale.getDefault()).firstDayOfWeek.value
