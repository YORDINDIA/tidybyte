package com.sakshammittal.tidybyte.app.localization

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.feature.settings.PresetChoice
import com.sakshammittal.tidybyte.feature.settings.SettingsActions
import com.sakshammittal.tidybyte.feature.settings.SettingsContent
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.arrowAction
import com.sakshammittal.tidybyte.feature.swipe.deck.resolveRelease
import com.sakshammittal.tidybyte.feature.swipe.deck.stampOpacities
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The swipe mirror and the Settings layout in Arabic (`ar`) and Hebrew (`iw`). In RTL the deck deletes to the right
 * and keeps to the left (PRD §2.4). Locale is set per test with a qualifier, so each test runs in one locale.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class RtlLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val fullPx = 100f
    private val card = Size(400f, 600f)

    @Test
    fun arrowLeftKeepsAndRightDeletesInRtl() {
        assertEquals(DeckAction.Keep, arrowAction(Key.DirectionLeft, isRtl = true))
        assertEquals(DeckAction.Delete, arrowAction(Key.DirectionRight, isRtl = true))
    }

    @Test
    fun arrowLeftDeletesAndRightKeepsInLtr() {
        assertEquals(DeckAction.Delete, arrowAction(Key.DirectionLeft, isRtl = false))
        assertEquals(DeckAction.Keep, arrowAction(Key.DirectionRight, isRtl = false))
    }

    @Test
    fun dragRightCommitsDeleteInRtlAndTheStampNamesIt() {
        // SAFE-01: a release past the commit distance decides; the stamp that fills names the same action.
        assertEquals(DeckAction.Delete, resolveRelease(Offset(300f, 0f), Offset.Zero, card, 1f, isRtl = true))
        assertEquals(DeckAction.Keep, resolveRelease(Offset(-300f, 0f), Offset.Zero, card, 1f, isRtl = true))
        val (delete, keep) = stampOpacities(dx = fullPx, isRtl = true, fullPx = fullPx)
        assertEquals(1f, delete, 0f)
        assertEquals(0f, keep, 0f)
    }

    @Test
    fun aSmallDragSnapsBackInRtl() {
        assertEquals(null, resolveRelease(Offset(4f, 0f), Offset.Zero, card, 1f, isRtl = true))
    }

    @Test
    @Config(qualifiers = "ar-w412dp-h915dp")
    fun settingsLaysOutRightToLeftInArabic() = renderSettingsRtl()

    @Test
    @Config(qualifiers = "iw-w412dp-h915dp")
    fun settingsLaysOutRightToLeftInHebrew() = renderSettingsRtl()

    private fun renderSettingsRtl() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(context.resources.displayMetrics.density, 1f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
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
                        photoPresets = listOf(
                            PresetChoice("high", R.string.high_quality),
                            PresetChoice("balanced", R.string.balanced),
                            PresetChoice("space", R.string.space_saver),
                        ),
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
        composeRule.onNodeWithText(context.getString(R.string.haptics)).assertIsDisplayed()
    }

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
