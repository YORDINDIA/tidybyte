package com.sakshammittal.tidybyte.app.localization

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import android.content.res.Configuration
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.core.data.api.CleanupKind
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.data.api.LedgerSummary
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.core.designsystem.component.DeleteActionBar
import com.sakshammittal.tidybyte.core.designsystem.component.DestructiveConfirmDialog
import com.sakshammittal.tidybyte.core.designsystem.component.MovesWaitingBanner
import com.sakshammittal.tidybyte.core.designsystem.theme.Appearance
import com.sakshammittal.tidybyte.core.designsystem.theme.TidyTheme
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.api.TrashedItem
import com.sakshammittal.tidybyte.core.work.snapshot.DeviceStorage
import com.sakshammittal.tidybyte.core.work.snapshot.LibraryStats
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimBucket
import com.sakshammittal.tidybyte.core.work.snapshot.ReclaimKind
import com.sakshammittal.tidybyte.feature.activity.ActivityContent
import com.sakshammittal.tidybyte.feature.activity.ActivityState
import com.sakshammittal.tidybyte.feature.access.ManageMediaSheet
import com.sakshammittal.tidybyte.feature.access.SelectPhotosPage
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessage
import com.sakshammittal.tidybyte.feature.cleanup.common.CompressionMessageDialog
import com.sakshammittal.tidybyte.feature.cleanup.common.OriginalsKeptDialog
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosActions
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosBody
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosState
import com.sakshammittal.tidybyte.feature.googlephotos.sampleGooglePhotosState
import com.sakshammittal.tidybyte.feature.settings.PresetChoice
import com.sakshammittal.tidybyte.feature.settings.SETTINGS_LIST_TAG
import com.sakshammittal.tidybyte.feature.settings.SettingsActions
import com.sakshammittal.tidybyte.feature.settings.SettingsContent
import com.sakshammittal.tidybyte.feature.storage.DASHBOARD_LIST_TAG
import com.sakshammittal.tidybyte.feature.storage.LibraryFigures
import com.sakshammittal.tidybyte.feature.storage.RecentlyDeletedContent
import com.sakshammittal.tidybyte.feature.storage.RecentlyDeletedState
import com.sakshammittal.tidybyte.feature.storage.StorageBucketer
import com.sakshammittal.tidybyte.feature.storage.StorageDashboardContent
import com.sakshammittal.tidybyte.feature.storage.StorageDashboardState
import com.sakshammittal.tidybyte.feature.storage.TrashRow
import com.sakshammittal.tidybyte.feature.storage.snapshot
import com.sakshammittal.tidybyte.feature.storage.storageDevice
import com.sakshammittal.tidybyte.feature.storage.storageLibrary
import com.sakshammittal.tidybyte.feature.swipe.completion.SessionCompletion
import com.sakshammittal.tidybyte.feature.swipe.session.SessionEnd
import com.sakshammittal.tidybyte.feature.swipe.session.SessionEndPanel
import com.sakshammittal.tidybyte.feature.swipe.session.SessionStats
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val FONT = 1.3f

/**
 * Settings at font scale 1.3 and 2 in German, Russian, Arabic and Japanese. Longer words in these languages must not
 * clip a row: the first and last rows are reached by scrolling and are on screen (AND-47 font-scale check).
 *
 * AND-47 length pass: every screen that shows a string from the length list is rendered at font scale 1.3 in Arabic,
 * Russian, German, Tamil and Malayalam, and every composed text is checked for clipping (see TextClipCheck.kt). The
 * tests use NATIVE graphics so the text is measured with real fonts. Each screen also proves that its strings were on
 * screen, so an empty clip list cannot pass by rendering nothing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w412dp-h915dp")
class FontScaleFitTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun render(fontScale: Float, canManageMedia: Boolean = false) {
        applyFontScale(fontScale)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(context.resources.displayMetrics.density, fontScale)) {
                TidyTheme(Appearance.Light) {
                    SettingsContent(
                        actions = NoOpActions,
                        settings = AppSettings(),
                        access = AccessState(MediaAccess.Partial, canManageMedia = canManageMedia, canNotify = true),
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

    // ---- AND-47 length pass: clip checks at font scale 1.3 -------------------------------------------------------

    /** The whole settings list, row by row. */
    private fun settingsClips() {
        render(FONT, canManageMedia = true)
        composeRule.scanEveryRow(SETTINGS_LIST_TAG, FONT).assertFits(
            mapOf(
                "settings_appearance_system" to s(R.string.settings_appearance_system),
                "settings_section_cleanup" to s(R.string.settings_section_cleanup),
                "settings_media_allowed" to s(R.string.settings_media_allowed),
                "settings_rate" to s(R.string.settings_rate),
            ),
        )
    }

    @Test @Config(sdk = [31], qualifiers = "ar-w412dp-h915dp") fun arabicSettingsClip() = settingsClips()
    @Test @Config(sdk = [31], qualifiers = "ru-w412dp-h915dp") fun russianSettingsClip() = settingsClips()
    @Test @Config(sdk = [31], qualifiers = "de-w412dp-h915dp") fun germanSettingsClip() = settingsClips()
    @Test @Config(sdk = [31], qualifiers = "ta-w412dp-h915dp") fun tamilSettingsClip() = settingsClips()
    @Test @Config(sdk = [31], qualifiers = "ml-w412dp-h915dp") fun malayalamSettingsClip() = settingsClips()

    /** The Storage dashboard with every win, a nearly full device, a trend and one trashed item. */
    private fun storageClips(known: Set<String>) {
        val wins = ReclaimKind.entries.map { ReclaimBucket(it, 2, 3_000_000_000L, listOf("k1", "k2")) }
        // A non-camera image gives the dashboard a "saved from apps" source group.
        val library = storageLibrary + mediaItem(9, "sticker.png", "Pictures/Stickers/", "image/png", 3_000_000)
        val figures = LibraryFigures(
            stats = LibraryStats.build(library, 10_000_000, storageDevice).copy(buckets = wins),
            byYear = StorageBucketer.byYear(library),
            bySource = StorageBucketer.bySource(library),
            sizeUnknown = false,
        )
        val today = LocalDate.now().toEpochDay()
        val state = StorageDashboardState(
            figures = figures,
            device = DeviceStorage(totalBytes = 128_000_000_000, freeBytes = 5_000_000_000),
            history = listOf(snapshot(today - 1, 1_000_000_000), snapshot(today, 1_200_000_000)),
            trashed = listOf(TrashedItem(mediaItem(7, "IMG_7.jpg", sizeBytes = 5_000_000), 1_900_000_000L)),
            lifetimeFreedBytes = 500_000_000,
            lifetimeItemCount = 2,
        )
        setAt13 {
            StorageDashboardContent(
                state = state,
                onRefresh = {},
                onSetMode = {},
                onOpenTool = {},
                onOpenActivity = {},
                onOpenRecentlyDeleted = {},
                onOpenSwipe = {},
                onOpenStorageSettings = {},
                onSelectMore = {},
            )
        }
        composeRule.scanEveryRow(DASHBOARD_LIST_TAG, FONT).assertFits(
            mapOf(
                "storage_win_saved_from_apps" to p(R.plurals.storage_win_saved_from_apps),
                "storage_win_large_videos" to p(R.plurals.storage_win_large_videos),
                "storage_win_large_files" to p(R.plurals.storage_win_large_files),
                "storage_win_motion_photos" to p(R.plurals.storage_win_motion_photos),
                "storage_win_screenshots" to p(R.plurals.storage_win_screenshots),
                "storage_savings_detail" to p(R.plurals.storage_savings_detail),
                "storage_items" to p(R.plurals.storage_items),
                "storage_trash_detail" to p(R.plurals.storage_trash_detail),
                "storage_used" to s(R.string.storage_used),
                "storage_almost_full" to s(R.string.storage_almost_full),
                "storage_review_now" to s(R.string.storage_review_now),
                "storage_legend_photos" to s(R.string.storage_legend_photos),
                "storage_legend_other" to s(R.string.storage_legend_other),
                "storage_by_year" to s(R.string.storage_by_year),
                "storage_by_source" to s(R.string.storage_by_source),
                "storage_what_else" to s(R.string.storage_what_else),
                "storage_source_saved_from_apps" to s(R.string.storage_source_saved_from_apps),
            ),
            known,
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicStorageClip() = storageClips(setOf("الصور المتحركة"))
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianStorageClip() = storageClips(setOf("Движущиеся фото", "Сохранено из приложений"))
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanStorageClip() = storageClips(setOf("Bewegungsfotos"))
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilStorageClip() = storageClips(setOf("வீடியோக்கள்", "ஸ்கிரீன்ஷாட்கள்", "மோஷன் புகைப்படங்கள்", "ஆப்களிலிருந்து சேமித்தவை"))
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamStorageClip() = storageClips(setOf("വീഡിയോകൾ", "സ്ക്രീൻഷോട്ടുകൾ", "മോഷൻ ഫോട്ടോകൾ"))

    /** Recently Deleted, with nothing selected and with one row selected (the restore bar). */
    private fun recentlyDeletedClips() {
        val one = mediaItem(1, "IMG_1.jpg", sizeBytes = 4_000_000)
        val two = mediaItem(2, "VID_2.mp4", "Movies/", "video/mp4", 80_000_000)
        val rows = listOf(TrashRow(one, 1_900_000_000L, 3), TrashRow(two, null, null))
        val loaded = RecentlyDeletedState(rows = rows, loaded = true, restored = 2)
        val thumbnails = object : ThumbnailLoader {
            override suspend fun load(item: MediaItem, sizePx: Int) = null
            override suspend fun decodeForAnalysis(item: MediaItem, maxEdgePx: Int) = null
            override fun evict(keys: Collection<String>) {}
            override fun clear() {}
        }
        val states = listOf(loaded, loaded.copy(selected = setOf(one.key)), loaded.copy(selected = setOf(one.key, two.key)))
        val scan = scanStates(states) { state ->
            RecentlyDeletedContent(
                state = state,
                thumbnails = thumbnails,
                onToggle = {},
                onSelectAll = {},
                onClearSelection = {},
                onRestore = {},
                onBack = {},
            )
        }
        scan.assertFits(
            mapOf(
                "storage_trash_detail" to p(R.plurals.storage_trash_detail),
                "storage_trash_expires_in" to p(R.plurals.storage_trash_expires_in),
                "storage_trash_restored" to p(R.plurals.storage_trash_restored),
                "storage_trash_select_all" to s(R.string.storage_trash_select_all),
                "storage_trash_selected" to p(R.plurals.storage_trash_selected),
                "cleanup_restore" to s(R.string.cleanup_restore),
                "cleanup_deselect" to s(R.string.cleanup_deselect),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicRecentlyDeletedClip() = recentlyDeletedClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianRecentlyDeletedClip() = recentlyDeletedClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanRecentlyDeletedClip() = recentlyDeletedClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilRecentlyDeletedClip() = recentlyDeletedClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamRecentlyDeletedClip() = recentlyDeletedClips()

    /** The Activity screen: the empty state, and a ledger with every kind of event and a chart. */
    private fun activityClips(known: Set<String>) {
        val now = 1_750_000_000_000L
        val events = CleanupKind.entries.mapIndexed { i, kind ->
            if (kind == CleanupKind.Restored) LedgerEvent(kind, -1, -100, now) else LedgerEvent(kind, 2, 500L * (i + 1), now)
        }
        val states = listOf(
            ActivityState(summary = LedgerSummary.build(emptyList(), now, ZoneOffset.UTC)),
            ActivityState(summary = LedgerSummary.build(events, now, ZoneOffset.UTC)),
        )
        val scan = scanStates(states) { state -> ActivityContent(state = state, onBack = {}) }
        scan.assertFits(
            mapOf(
                "activity_empty_detail" to s(R.string.activity_empty_detail),
                "activity_items_all_time" to p(R.plurals.activity_items_all_time),
                "activity_active_days" to p(R.plurals.activity_active_days),
                "activity_items" to p(R.plurals.activity_items),
                "activity_hero_freed" to s(R.string.activity_hero_freed),
                "activity_chart_start" to s(R.string.activity_chart_start),
                "activity_kind_restored" to s(R.string.activity_kind_restored),
                "activity_kind_swipe" to s(R.string.activity_kind_swipe),
            ),
            known,
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicActivityClip() = activityClips(setOf())
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianActivityClip() = activityClips(setOf())
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanActivityClip() = activityClips(setOf())
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilActivityClip() = activityClips(setOf("மோஷன் புகைப்படங்கள்", "புகைப்பட சுருக்கம்", "பர்ஸ்ட் புகைப்படங்கள்", "மங்கலான புகைப்படங்கள்", "உரைப் புகைப்படங்கள்", "ஒத்த புகைப்படங்கள்"))
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamActivityClip() = activityClips(setOf("സ്ക്രീൻ റെക്കോർഡിംഗുകൾ"))

    /** Delete confirmation, the delete bar, and the originals-kept dialog, over the counts that select each plural. */
    private fun deleteDialogsClips() {
        // Each state is (which composable, count). One composition, because a test can set content only once.
        val states = listOf(1, 2, 3, 5, 11, 21, 100).flatMap { count -> (0..2).map { it to count } }
        val scan = scanStates(states) { (which, count) ->
            when (which) {
                0 -> DestructiveConfirmDialog(count = count, onConfirm = {}, onDismiss = {})
                1 -> DeleteActionBar(count = count, bytes = 40_000_000L, onDelete = {})
                else -> OriginalsKeptDialog(count = count, onTryAgain = {}, onRemoveCopies = {}, onKeepBoth = {})
            }
        }
        scan.assertFits(
            mapOf(
                "platform_delete_n_items_from_photos" to p(R.plurals.platform_delete_n_items_from_photos),
                "designsystem_delete_n_size" to p(R.plurals.designsystem_delete_n_size),
                "cleanup_n_originals_kept" to p(R.plurals.cleanup_n_originals_kept),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicDeleteDialogsClip() = deleteDialogsClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianDeleteDialogsClip() = deleteDialogsClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanDeleteDialogsClip() = deleteDialogsClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilDeleteDialogsClip() = deleteDialogsClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamDeleteDialogsClip() = deleteDialogsClips()

    /** The Swipe home "moves waiting" banner: queued moves, and failed moves that can be retried. */
    private fun movesBannerClips() {
        val states = listOf(1 to 0, 2 to 0, 3 to 0, 5 to 0, 11 to 0, 21 to 0, 100 to 0, 0 to 1, 0 to 2, 0 to 11, 0 to 100)
        val scan = scanStates(states) { (queued, failed) ->
            MovesWaitingBanner(queued, failed, onMoveNow = {}, onDiscard = {}, onRetry = {})
        }
        scan.assertFits(
            mapOf(
                "access_n_moves_waiting" to p(R.plurals.access_n_moves_waiting),
                "access_couldn_t_move_n_items" to p(R.plurals.access_couldn_t_move_n_items),
                "access_move_now" to s(R.string.access_move_now),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicMovesBannerClip() = movesBannerClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianMovesBannerClip() = movesBannerClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanMovesBannerClip() = movesBannerClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilMovesBannerClip() = movesBannerClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamMovesBannerClip() = movesBannerClips()

    /** Access sheets and pages: the manage-media sheet, the select-photos page, and the compression not-visible dialog. */
    private fun accessClips() {
        val scan = scanStates(listOf(0, 1, 2)) { which ->
            when (which) {
                0 -> ManageMediaSheet(onAllow = {}, onDismiss = {})
                1 -> SelectPhotosPage(onSelect = {}, onOpenSettings = {}, onRetry = {})
                else -> CompressionMessageDialog(CompressionMessage.NotVisible, R.string.not_enough_space, onDismiss = {})
            }
        }
        scan.assertFits(
            mapOf(
                "access_manage_media_allow" to s(R.string.access_manage_media_allow),
                "access_select_photos" to s(R.string.access_select_photos),
                "cleanup_compression_not_visible" to s(R.string.cleanup_compression_not_visible),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicAccessClip() = accessClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianAccessClip() = accessClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanAccessClip() = accessClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilAccessClip() = accessClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamAccessClip() = accessClips()

    /** The swipe session completion: the moves block, and the stats card after a delete. */
    private fun completionClips() {
        val library = (1L..3L).map { mediaItem(it, sizeBytes = it * 2_000_000) }
        val loader: ThumbnailLoader = FakeThumbnailLoader()
        val states = listOf(
            SessionStats(kept = 4, filed = 2, skipped = 1),
            SessionStats(kept = 4, filed = 2, skipped = 1, deleted = 3, deletedBytes = 12_000_000),
        )
        val scan = scanStates(states) { stats ->
            SessionCompletion(
                3, library, loader, listOf("Pictures/Trips/"), stats,
                cardsRemain = true, busy = false, {}, {}, {}, {}, {}, {},
            )
        }
        scan.assertFits(
            mapOf(
                "swipe_n_items_to_move" to p(R.plurals.swipe_n_items_to_move),
                "platform_moved_to_recently_deleted" to s(R.string.platform_moved_to_recently_deleted),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicCompletionClip() = completionClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianCompletionClip() = completionClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanCompletionClip() = completionClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilCompletionClip() = completionClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamCompletionClip() = completionClips()

    /** The end-of-session panel: the lost session, and the caught-up session with and without a blocked restart. */
    private fun sessionEndClips() {
        val states = listOf(
            Triple(SessionEnd.Lost, false, false),
            Triple(SessionEnd.CaughtUp, false, false),
            Triple(SessionEnd.CaughtUp, false, true),
        )
        val scan = scanStates(states) { (end, canUndo, blocked) ->
            SessionEndPanel(
                end = end,
                canUndo = canUndo,
                startOverBlocked = blocked,
                onStartOver = {},
                onTryAgain = {},
                onLeave = {},
                onUndo = {},
            )
        }
        scan.assertFits(
            mapOf(
                "swipe_go_back" to s(R.string.swipe_go_back),
                "swipe_start_over_after_moves" to s(R.string.swipe_start_over_after_moves),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicSessionEndClip() = sessionEndClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianSessionEndClip() = sessionEndClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanSessionEndClip() = sessionEndClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilSessionEndClip() = sessionEndClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamSessionEndClip() = sessionEndClips()

    /** Google Photos: the sign-in start, and the results with a selection (the review sheet opens over them). */
    private fun googlePhotosClips() {
        val states: List<GooglePhotosState> = listOf(
            GooglePhotosState(signedIn = true),
            sampleGooglePhotosState(),
        )
        val scan = scanStates(states) { state -> GooglePhotosBody(state = state, actions = GooglePhotosActions()) }
        // googlephotos_copy_filename is the icon button content description, not drawn text: it cannot clip.
        // The review sheet opens from the Review button of the results, in the same composition.
        composeRule.onNodeWithText(context.getString(R.string.review)).performClick()
        settle()
        scan.record(composeRule)
        scan.assertFits(
            mapOf(
                "googlephotos_pick_photos" to s(R.string.googlephotos_pick_photos),
                "googlephotos_pick_again" to s(R.string.googlephotos_pick_again),
                "googlephotos_select_all" to s(R.string.googlephotos_select_all),
                "googlephotos_keep" to s(R.string.googlephotos_keep),
                "googlephotos_recoverable" to s(R.string.googlephotos_recoverable),
                "googlephotos_review_title" to s(R.string.googlephotos_review_title),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicGooglePhotosClip() = googlePhotosClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianGooglePhotosClip() = googlePhotosClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanGooglePhotosClip() = googlePhotosClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilGooglePhotosClip() = googlePhotosClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamGooglePhotosClip() = googlePhotosClips()

    /** Sets [content] at font scale 1.3 with the light theme. */
    /** The activity configuration carries the scale too: dialogs and sheets take their density from it, not from LocalDensity. */
    private fun applyFontScale(scale: Float) {
        val resources = composeRule.activity.resources
        resources.updateConfiguration(Configuration(resources.configuration).apply { fontScale = scale }, resources.displayMetrics)
    }

    private fun setAt13(content: @Composable () -> Unit) {
        applyFontScale(FONT)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(context.resources.displayMetrics.density, FONT)) {
                TidyTheme(Appearance.Light) { content() }
            }
        }
    }

    /** `waitForIdle` gives up after 60 s, which a machine under heavy load can exceed. A second wait is cheap. */
    private fun settle() {
        repeat(3) { attempt ->
            try {
                composeRule.waitForIdle()
                return
            } catch (e: RuntimeException) {
                // Espresso's AppNotIdleException is not on the compile classpath, so it is matched by name.
                if (attempt == 2 || e.javaClass.simpleName != "AppNotIdleException") throw e
            }
        }
    }

    /** Renders [content] once per state, in one composition, and scans each state. */
    private fun <T> scanStates(states: List<T>, content: @Composable (T) -> Unit): ClipScan {
        val scan = ClipScan(FONT)
        var current by mutableStateOf(states.first())
        setAt13 { content(current) }
        for (state in states) {
            composeRule.runOnIdle { current = state }
            settle()
            scan.record(composeRule)
        }
        return scan
    }

    /** A string resource as a template: its placeholders are left in place. */
    private fun s(id: Int): Set<String> = setOf(context.resources.getString(id))

    /** A plural resource: one template per CLDR category, checked over every quantity from 0 to 200. */
    private fun p(id: Int): Set<String> = (0..200).map { context.resources.getQuantityString(id, it) }.toSet()

    private object NoOpActions : SettingsActions {
        override fun <T> write(key: androidx.datastore.preferences.core.Preferences.Key<T>, value: T) = Unit
        override fun setLargeFileThreshold(megabytes: Double) = Unit
        override fun setReminders(enabled: Boolean) = Unit
        override fun setReminderDay(day: Int) = Unit
        override fun reminderPermissionAnswered(granted: Boolean) = Unit
        override fun dismissNotificationsBlocked() = Unit
        override fun resetSwipeSessions() = Unit
        override fun clearSavedScans() = Unit
    }
}
