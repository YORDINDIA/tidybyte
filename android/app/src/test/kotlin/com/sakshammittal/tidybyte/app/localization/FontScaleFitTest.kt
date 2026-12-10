package com.sakshammittal.tidybyte.app.localization

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.feature.settings.PresetChoice
import com.sakshammittal.tidybyte.feature.settings.SETTINGS_LIST_TAG
import com.sakshammittal.tidybyte.feature.settings.SettingsActions
import com.sakshammittal.tidybyte.feature.settings.SettingsContent
import androidx.datastore.preferences.core.Preferences
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Settings at font scale 1.3 and 2 in German, Russian, Arabic and Japanese. Longer words in these languages must not
 * clip a row: the first and last rows are reached by scrolling and are on screen (AND-47 font-scale check).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w412dp-h915dp")
class FontScaleFitTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun render(fontScale: Float) {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(context.resources.displayMetrics.density, fontScale)) {
                TidyTheme(Appearance.Light) {
                    SettingsContent(
                        actions = NoOpActions,
                        settings = AppSettings(),
                        access = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = true),
                        language = "",
                        snackbar = remember { SnackbarHostState() },
                        onLanguage = {},
                        onManagePermissions = {},
                        onManageMedia = {},
                        onReminderToggle = {},
                        onOpenSwipeGuide = {},
                        onOpenRecentlyDeleted = {},
                        onOpenGooglePhotos = null,
                        videoPresets = listOf(PresetChoice("1080p", R.string.cleanup_preset_1080p)),
                        photoPresetIds = listOf("high", "balanced", "space"),
                        notificationsBlocked = false,
                        rateAvailable = true,
                        feedbackAvailable = true,
                        onDismissNotificationsBlocked = {},
                        onOpenNotificationSettings = {},
                        onOpenLicenses = {},
                        onRate = {},
                        onShare = {},
                        onFeedback = {},
                        onSupport = {},
                        googleFlavor = false,
                    )
                }
            }
        }
    }

    private fun assertFits() {
        composeRule.onNodeWithTag(SETTINGS_LIST_TAG).performScrollToNode(hasText(context.getString(R.string.haptics)))
        composeRule.onNodeWithText(context.getString(R.string.haptics)).assertIsDisplayed()
        composeRule.onNodeWithTag(SETTINGS_LIST_TAG).performScrollToNode(hasText(context.getString(R.string.clear_saved_scans)))
        composeRule.onNodeWithText(context.getString(R.string.clear_saved_scans)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "de")
    fun germanAt13() { render(1.3f); assertFits() }

    @Test
    @Config(qualifiers = "de")
    fun germanAt2() { render(2f); assertFits() }

    @Test
    @Config(qualifiers = "ru")
    fun russianAt13() { render(1.3f); assertFits() }

    @Test
    @Config(qualifiers = "ru")
    fun russianAt2() { render(2f); assertFits() }

    @Test
    @Config(qualifiers = "ar")
    fun arabicAt13() { render(1.3f); assertFits() }

    @Test
    @Config(qualifiers = "ar")
    fun arabicAt2() { render(2f); assertFits() }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseAt13() { render(1.3f); assertFits() }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseAt2() { render(2f); assertFits() }

    private object NoOpActions : SettingsActions {
        override fun <T> write(key: Preferences.Key<T>, value: T) = Unit
        override fun setLargeFileThreshold(megabytes: Double) = Unit
        override fun setReminders(enabled: Boolean) = Unit
        override fun setReminderDay(day: Int) = Unit
        override fun reminderPermissionAnswered(granted: Boolean) = Unit
        override fun dismissNotificationsBlocked() = Unit
        override fun resetSwipeSessions() = Unit
        override fun clearSavedScans() = Unit
    }
}
