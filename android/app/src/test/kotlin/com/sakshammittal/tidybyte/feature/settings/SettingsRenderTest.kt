package com.sakshammittal.tidybyte.feature.settings

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.feature.settings.tips.TipProduct
import com.sakshammittal.tidybyte.feature.settings.tips.TipState
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * AND-40 renders: the Settings list in light, dark, RTL and font scale 2, the links, and the controls' targets. The
 * stateless [SettingsContent] is rendered with a recording [SettingsActions], so no ViewModel is needed.
 */
@RunWith(AndroidJUnit4::class)
class SettingsRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val actions = RecordingActions()
    private val toggled = mutableListOf<Boolean>()
    private val opened = mutableListOf<String>()
    private var dismissed = 0
    private val languages = mutableListOf<String>()

    private fun show(
        settings: AppSettings = AppSettings(),
        appearance: Appearance = Appearance.System,
        rtl: Boolean = false,
        fontScale: Float = 1f,
        googlePhotos: Boolean = false,
        canNotify: Boolean = true,
        notificationsBlocked: Boolean = false,
        rateAvailable: Boolean = true,
        feedbackAvailable: Boolean = true,
        language: String = "",
        queuedMoves: Int = 0,
        tipState: TipState = TipState.Unavailable,
        tipProducts: List<TipProduct> = emptyList(),
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                TidyTheme(appearance) {
                    SettingsContent(
                        actions = actions,
                        settings = settings,
                        access = AccessState(MediaAccess.Partial, canManageMedia = false, canNotify = canNotify),
                        language = language,
                        snackbar = remember { SnackbarHostState() },
                        onLanguage = { languages += it },
                        onManagePermissions = {},
                        onManageMedia = {},
                        onReminderToggle = { toggled += it },
                        onOpenSwipeGuide = { opened += "guide" },
                        onOpenRecentlyDeleted = { opened += "trash" },
                        onOpenGooglePhotos = if (googlePhotos) ({ opened += "google" }) else null,
                        videoPresets = listOf(PresetChoice("1080p", R.string.cleanup_preset_1080p), PresetChoice("720p", R.string.cleanup_preset_720p)),
                        photoPresets = listOf(
                            PresetChoice("high", R.string.high_quality),
                            PresetChoice("balanced", R.string.balanced),
                            PresetChoice("space", R.string.space_saver),
                        ),
                        notificationsBlocked = notificationsBlocked,
                        rateAvailable = rateAvailable,
                        feedbackAvailable = feedbackAvailable,
                        onDismissNotificationsBlocked = { dismissed++ },
                        onOpenNotificationSettings = { opened += "notifications" },
                        onOpenLicenses = { opened += "licenses" },
                        onRate = { opened += "rate" },
                        onShare = { opened += "share" },
                        onFeedback = { opened += "feedback" },
                        tipState = tipState,
                        tipProducts = tipProducts,
                        onTip = { opened += it },
                        googleFlavor = false,
                        queuedMoves = queuedMoves,
                    )
                }
            }
        }
    }

    /** Scrolls the list until the row with [text] is composed, then asserts it is on screen. */
    private fun assertRowShows(text: Int) {
        composeRule.onNodeWithTag(SETTINGS_LIST_TAG).performScrollToNode(hasText(context.getString(text)))
        composeRule.onNodeWithText(context.getString(text)).assertIsDisplayed()
    }

    private fun assertSectionsShow() {
        assertRowShows(R.string.haptics)
        assertRowShows(R.string.delete_originals_after_compressing)
        assertRowShows(R.string.clear_saved_scans)
    }

    @Test
    fun rendersInLight() {
        show(appearance = Appearance.Light)
        assertSectionsShow()
    }

    @Test
    fun rendersInDark() {
        show(appearance = Appearance.Dark)
        assertSectionsShow()
    }

    @Test
    fun rendersRightToLeft() {
        show(rtl = true)
        assertSectionsShow()
    }

    @Config(qualifiers = "ar")
    @Test
    fun rendersInArabic() {
        show()
        assertSectionsShow()
    }

    @Test
    fun rendersAtFontScale2() {
        show(fontScale = 2f)
        assertSectionsShow()
    }

    @Test
    fun linksOpenTheirScreensAndGooglePhotosShowsOnlyWhenSet() {
        show(googlePhotos = true)
        composeRule.onNodeWithText(context.getString(R.string.swipe_guide)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.platform_recently_deleted)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.google_photos)).performClick()
        assertEquals(listOf("guide", "trash", "google"), opened)
    }

    @Test
    fun feedbackRowsOpenTheirIntents() {
        show()
        assertRowShows(R.string.settings_send_feedback)
        composeRule.onNodeWithText(context.getString(R.string.settings_send_feedback)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_rate)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.share_tidybyte)).performClick()
        assertEquals(listOf("feedback", "rate", "share"), opened)
    }

    @Test
    fun tipRowsShowPricesAndBuyTheTappedTip() {
        show(
            tipState = TipState.Ready,
            tipProducts = listOf(TipProduct("tip.small", "$0.99", 990_000), TipProduct("tip.medium", "$2.99", 2_990_000)),
        )
        assertRowShows(R.string.small_coffee)
        composeRule.onNodeWithText("$0.99", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.medium_coffee)).performClick()
        assertEquals(listOf("tip.medium"), opened)
    }

    @Test
    fun tipsShowUnavailableWhenTheStoreHasNone() {
        show()
        assertRowShows(R.string.tips_are_not_available_right_now)
    }

    @Test
    fun tipsShowThanksAfterAPurchase() {
        show(tipState = TipState.Thanked, tipProducts = listOf(TipProduct("tip.small", "$0.99", 990_000)))
        assertRowShows(R.string.thank_you_for_the_coffee)
    }

    @Test
    fun googlePhotosRowIsHiddenWithoutAClientId() {
        show(googlePhotos = false)
        assertTrue(composeRule.onAllNodesWithText(context.getString(R.string.google_photos)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aSwitchRowWritesItsKeyAndTheOppositeValue() {
        show(settings = AppSettings(hapticsEnabled = true))
        assertRowShows(R.string.haptics)
        composeRule.onNodeWithText(context.getString(R.string.haptics)).assertIsOn().performClick()
        assertEquals(listOf("hapticsEnabled" to false), actions.writes)
    }

    @Test
    fun reminderToggleAsksTheScaffoldAndTheDayOnlyShowsWhenOn() {
        show(settings = AppSettings(cleanupRemindersEnabled = false))
        assertRowShows(R.string.cleanup_reminders)
        composeRule.onNodeWithText(context.getString(R.string.cleanup_reminders)).assertIsOff().performClick()
        assertEquals(listOf(true), toggled)
        assertTrue(composeRule.onAllNodesWithText(context.getString(R.string.reminder_day)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun appearanceDialogWritesTheChosenValue() {
        show()
        assertRowShows(R.string.appearance)
        composeRule.onNodeWithText(context.getString(R.string.appearance)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.dark)).performClick()
        assertEquals(listOf("appAppearancePreference" to "dark"), actions.writes)
    }

    @Test
    fun resetSwipeSessionsNeedsAConfirm() {
        show()
        assertRowShows(R.string.reset_swipe_sessions)
        composeRule.onNodeWithText(context.getString(R.string.reset_swipe_sessions)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_reset_swipe_text)).assertIsDisplayed()
        assertEquals(0, actions.resets)
        composeRule.onNodeWithText(context.getString(R.string.reset)).performClick()
        assertEquals(1, actions.resets)
    }

    /** PRD §2.8, §6.1: a reset would bring an item with a queued move back into Not Swiped Yet. */
    @Test
    fun resetSwipeSessionsIsDisabledWhileMovesAreQueued() {
        show(queuedMoves = 2)
        assertRowShows(R.string.reset_swipe_sessions)
        composeRule.onNodeWithText(context.getString(R.string.reset_swipe_sessions), substring = true).assertIsNotEnabled().performClick()
        assertTrue(composeRule.onAllNodesWithText(context.getString(R.string.settings_reset_swipe_text)).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.access_n_moves_waiting, 2, 2)).assertIsDisplayed()
    }

    @Test
    fun theLanguageRowSaysAutomaticWhenNoLanguageIsSet() {
        show(language = "")
        assertRowShows(R.string.automatic)
    }

    /** The language list is taller than a phone dialog: the last language must scroll into reach. */
    @Test
    fun theLanguageDialogScrollsToTheLastLanguage() {
        show()
        assertRowShows(R.string.language)
        composeRule.onNodeWithText(context.getString(R.string.language)).performClick()
        val last = Locale.forLanguageTag("zh-Hans").let { it.getDisplayName(it) }
        composeRule.onNodeWithText(last).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("zh-Hans"), languages)
    }

    @Test
    fun clearSavedScansNeedsAConfirm() {
        show()
        assertRowShows(R.string.clear_saved_scans)
        composeRule.onNodeWithText(context.getString(R.string.clear_saved_scans)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_clear_scans_text)).assertIsDisplayed()
        assertEquals(0, actions.clears)
        composeRule.onNodeWithText(context.getString(R.string.clear)).performClick()
        assertEquals(1, actions.clears)
    }

    private class RecordingActions : SettingsActions {
        val writes = mutableListOf<Pair<String, Any?>>()
        var resets = 0
        var clears = 0

        override fun <T> write(key: Preferences.Key<T>, value: T) {
            writes += key.name to value
        }

        override fun setLargeFileThreshold(megabytes: Double) = Unit
        override fun setReminders(enabled: Boolean) = Unit
        override fun setReminderDay(day: Int) = Unit
        override fun reminderPermissionAnswered(granted: Boolean) = Unit
        override fun dismissNotificationsBlocked() = Unit
        override fun resetSwipeSessions() {
            resets++
        }

        override fun clearSavedScans() {
            clears++
        }
    }

    @Test
    fun blockedNotificationsShowTheDialogAndItsOpenSettingsAction() {
        show(notificationsBlocked = true)
        composeRule.onNodeWithText(context.getString(R.string.settings_notifications_disabled_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_notifications_disabled_text)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_open_notification_settings)).performClick()
        assertEquals(listOf("notifications"), opened)
        assertEquals(1, dismissed)
    }

    @Test
    fun cancelOnTheBlockedDialogOnlyDismissesIt() {
        show(notificationsBlocked = true)
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()
        assertEquals(1, dismissed)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun aBlockedReminderRowOffersOpenSettings() {
        show(settings = AppSettings(cleanupRemindersEnabled = true), canNotify = false)
        assertRowShows(R.string.settings_reminders_blocked)
        composeRule.onNodeWithText(context.getString(R.string.settings_open_notification_settings)).performClick()
        assertEquals(listOf("notifications"), opened)
    }

    @Test
    fun rateAndFeedbackRowsAreHiddenWhenNoAppTakesTheIntent() {
        show(rateAvailable = false, feedbackAvailable = false)
        assertRowShows(R.string.share_tidybyte)
        assertTrue(composeRule.onAllNodesWithText(context.getString(R.string.settings_rate)).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText(context.getString(R.string.settings_send_feedback)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theLicensesRowOpensTheLicensesScreen() {
        show()
        assertRowShows(R.string.settings_open_source_licenses)
        composeRule.onNodeWithText(context.getString(R.string.settings_open_source_licenses)).performClick()
        assertEquals(listOf("licenses"), opened)
    }
}
