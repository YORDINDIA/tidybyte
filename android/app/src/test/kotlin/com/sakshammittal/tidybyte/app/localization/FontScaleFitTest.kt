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
import androidx.compose.ui.test.onNodeWithContentDescription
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
import com.sakshammittal.tidybyte.feature.cleanup.common.CleanupToolScreen
import com.sakshammittal.tidybyte.feature.cleanup.common.GroupList
import com.sakshammittal.tidybyte.feature.cleanup.common.ItemSort
import com.sakshammittal.tidybyte.feature.cleanup.common.MediaGroup
import com.sakshammittal.tidybyte.feature.cleanup.common.Selection
import com.sakshammittal.tidybyte.feature.cleanup.common.ToolPhase
import com.sakshammittal.tidybyte.feature.cleanup.motionphotos.MotionPhotoScreen
import com.sakshammittal.tidybyte.feature.cleanup.motionphotos.MotionPhotoViewModel
import com.sakshammittal.tidybyte.feature.cleanup.textphotos.TextPhotoScanner
import com.sakshammittal.tidybyte.feature.cleanup.textphotos.TextPhotosScreen
import com.sakshammittal.tidybyte.feature.cleanup.textphotos.TextPhotosViewModel
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.CompressionHistoryScreen
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckCard
import com.sakshammittal.tidybyte.feature.swipe.deck.DeckHarness
import com.sakshammittal.tidybyte.feature.swipe.motion.MotionReviewContent
import com.sakshammittal.tidybyte.feature.swipe.motion.MotionReviewDeck
import com.sakshammittal.tidybyte.core.analysis.api.MotionPhotoInfo
import com.sakshammittal.tidybyte.core.analysis.api.TextAmount
import com.sakshammittal.tidybyte.core.data.db.CompressionMediaType
import com.sakshammittal.tidybyte.core.data.db.CompressionOutcome
import com.sakshammittal.tidybyte.core.data.db.CompressionRecord
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.core.platform.Formatters
import com.sakshammittal.tidybyte.core.work.compression.CompressionFixture
import com.sakshammittal.tidybyte.core.work.compression.EncodeResult
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import com.sakshammittal.tidybyte.fakes.FakeScanRepository
import com.sakshammittal.tidybyte.fakes.FakeThumbnailLoader
import com.sakshammittal.tidybyte.fakes.mediaItem
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import androidx.lifecycle.SavedStateHandle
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

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicStorageClip() = storageClips(setOf())
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianStorageClip() = storageClips(setOf())
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanStorageClip() = storageClips(setOf())
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilStorageClip() = storageClips(setOf())
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamStorageClip() = storageClips(setOf())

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
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilActivityClip() = activityClips(setOf())
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamActivityClip() = activityClips(setOf())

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

    // ---- AND-47 length pass round 3: screens that had no clip check, at font scale 1.3 -------------------------------

    /** The cleanup tool shell: idle, scanning, empty, failed, and results with the partial-access banner. */
    private fun cleanupToolClips() {
        val states = listOf(
            ToolPhase.Idle,
            ToolPhase.Scanning(0.37f),
            ToolPhase.Empty,
            ToolPhase.Failed(IllegalStateException("The library could not be read.")),
            ToolPhase.Results,
        )
        val scan = scanStates(states) { phase ->
            CleanupToolScreen(
                title = context.getString(R.string.screenshots),
                icon = R.drawable.ic_screenshot,
                explainer = context.getString(R.string.review_clean_up_screenshots),
                emptyBody = context.getString(R.string.you_don_t_have_any_screenshots_in_your_library),
                phase = phase,
                selected = emptyList(),
                onDelete = {},
                snackbar = remember { SnackbarHostState() },
                onScan = {},
                onCancel = {},
                onBack = {},
                partialAccess = phase == ToolPhase.Results,
                skipped = if (phase == ToolPhase.Results) 12 else 0,
                onReviewInSwipe = {},
                results = {},
            )
        }
        scan.assertFits(
            mapOf(
                "screenshots" to s(R.string.screenshots),
                "review_clean_up_screenshots" to s(R.string.review_clean_up_screenshots),
                "start_scan" to s(R.string.start_scan),
                "cancel" to s(R.string.cancel),
                "cleanup_nothing_found" to s(R.string.cleanup_nothing_found),
                "you_don_t_have_any_screenshots_in_your_library" to s(R.string.you_don_t_have_any_screenshots_in_your_library),
                "scan_again" to s(R.string.scan_again),
                "something_went_wrong" to s(R.string.something_went_wrong),
                "try_again" to s(R.string.try_again),
                "review_with_swipe" to s(R.string.review_with_swipe),
                "cleanup_n_skipped" to p(R.plurals.cleanup_n_skipped),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicCleanupToolClip() = cleanupToolClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianCleanupToolClip() = cleanupToolClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanCleanupToolClip() = cleanupToolClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilCleanupToolClip() = cleanupToolClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamCleanupToolClip() = cleanupToolClips()

    /** Motion Photos: the list with its estimate, then one mark, which shows the bar with Convert All and the switch. */
    private fun motionPhotoClips() {
        val fixture = CompressionFixture()
        val appScope = CoroutineScope(Dispatchers.Unconfined + Job())
        try {
            val analysis = FakeAnalysisEngine()
            // Nothing converts in these renders.
            val encoder = object : Encoder {
                override val mediaType = CompressionMediaType.MotionPhoto
                override fun preset(item: MediaItem) = "still"
                override suspend fun encode(original: MediaItem, out: File): EncodeResult? = null
            }
            fun motion(id: Long, name: String, bytes: Long) =
                mediaItem(id, name, mimeType = "image/jpeg", sizeBytes = bytes, dateTakenMs = 1_700_000_000_000 + id * 86_400_000)
                    .copy(width = 4032, height = 3024)
            val items = runBlocking {
                fixture.seed(motion(1, "PXL_20260102_181502123.MP.jpg", 9_400_000), motion(2, "PXL_20251224_093011456.MP.jpg", 6_100_000))
            }
            items.forEach { analysis.motionPhotos[it.key] = MotionPhotoInfo(3_200_000, 3_200_000, null) }
            val vm = MotionPhotoViewModel(
                SavedStateHandle(),
                fixture.repo,
                CleanupDeleteFlow(fixture.repo, fixture.access, fixture.mutations, FakeCleanupLedger()),
                appScope,
                fixture.runner(),
                encoder,
                analysis,
            ) { _, _ -> error("no preview in renders") }
            setAt13 { MotionPhotoScreen(vm, FakeThumbnailLoader(), onBack = {}, onOpenHistory = {}) }
            waitForText(context.getString(R.string.cleanup_motion_saves_x, Formatters.fileSize(context, 3_200_000)))
            val scan = ClipScan(FONT)
            scan.record(composeRule)
            composeRule.runOnIdle { vm.toggle(vm.visible.value!!.first()) }
            waitForText(context.getString(R.string.delete_originals))
            settle()
            scan.record(composeRule)
            scan.assertFits(
                mapOf(
                    "cleanup_motion_saves_x" to s(R.string.cleanup_motion_saves_x),
                    "cleanup_motion_convert" to s(R.string.cleanup_motion_convert),
                    "swipe_play_motion" to s(R.string.swipe_play_motion),
                    "platform_convert_all_live_photos" to s(R.string.platform_convert_all_live_photos),
                    "delete_originals" to s(R.string.delete_originals),
                ),
            )
        } finally {
            appScope.cancel()
            fixture.close()
        }
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicMotionPhotoClip() = motionPhotoClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianMotionPhotoClip() = motionPhotoClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanMotionPhotoClip() = motionPhotoClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilMotionPhotoClip() = motionPhotoClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamMotionPhotoClip() = motionPhotoClips()

    /** Compression history: the totals and a row of every outcome, then the empty history. */
    private fun compressionHistoryClips(known: Set<String> = emptySet()) {
        val records = listOf(
            CompressionRecord(1, "v:1", "v:9", CompressionMediaType.Video, 412_000_000, 96_000_000, "720p", CompressionOutcome.Completed, true, true, 1_733_000_000_000),
            CompressionRecord(2, "v:2", "v:8", CompressionMediaType.Photo, 6_400_000, 1_900_000, "balanced", CompressionOutcome.Kept, true, false, 1_732_000_000_000),
            CompressionRecord(3, "v:3", null, CompressionMediaType.Photo, 2_100_000, 0, "max-1000000", CompressionOutcome.Skipped, false, true, 1_731_000_000_000),
            CompressionRecord(4, "v:4", null, CompressionMediaType.Video, 88_000_000, 0, "1080p", CompressionOutcome.Failed, true, true, 1_730_000_000_000),
        )
        val scan = scanStates(listOf(records, emptyList<CompressionRecord>())) { list ->
            CompressionHistoryScreen(list, ItemSort.Newest, {}, {})
        }
        scan.assertFits(
            mapOf(
                "compression_history" to s(R.string.compression_history),
                "n_compressions" to p(R.plurals.n_compressions),
                "total_saved_x" to s(R.string.total_saved_x),
                "saved_x" to s(R.string.saved_x),
                "kept" to s(R.string.kept),
                "failed" to s(R.string.failed),
                "no_savings" to s(R.string.no_savings),
                "no_history" to s(R.string.no_history),
                "compressed_photos_and_videos_will_appear_here" to s(R.string.compressed_photos_and_videos_will_appear_here),
            ),
            known,
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicCompressionHistoryClip() = compressionHistoryClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianCompressionHistoryClip() = compressionHistoryClips()
    // Known: the ToolScaffold title (ToolScaffold.kt, maxLines 1, ellipsis) clips in de and ta. Not a length-pass fix.
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanCompressionHistoryClip() = compressionHistoryClips(setOf("Komprimierungsverlauf"))
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilCompressionHistoryClip() = compressionHistoryClips(setOf("சுருக்க வரலாறு"))
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamCompressionHistoryClip() = compressionHistoryClips()

    /** Text Photos: idle, scanning, the one-month results with both notes, and the age menu with nothing this old. */
    private fun textPhotosClips(known: Set<String> = emptySet()) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var tick = 0L
            val scans = FakeScanRepository(scope) { ++tick }
            val access = FakeAccessRepository()
            val media = FakeMediaRepository()
            val flow = CleanupDeleteFlow(media, access, FakeMediaMutations(), FakeCleanupLedger())
            val scannedAt = ZonedDateTime.of(2026, 3, 31, 10, 0, 0, 0, ZoneId.systemDefault())
            fun ago(days: Long) = scannedAt.minusDays(days).toInstant().toEpochMilli()
            // Text photos 3 weeks, 2 months and 5 months old; a plain photo; one with no image; one that fails to read.
            val weeks3 = mediaItem(1, dateTakenMs = ago(21), sizeBytes = 3_000_000)
            val months2 = mediaItem(2, dateTakenMs = ago(60), sizeBytes = 1_000_000)
            val months5 = mediaItem(3, dateTakenMs = ago(150), sizeBytes = 2_000_000)
            val plain = mediaItem(4, dateTakenMs = ago(60))
            val noImage = mediaItem(5, dateTakenMs = ago(60))
            val unreadable = mediaItem(6, dateTakenMs = ago(60))
            var hold: CompletableDeferred<Unit>? = null
            val scanner = TextPhotoScanner { item ->
                hold?.await()
                when (item) {
                    weeks3, months2, months5 -> TextAmount(120, 6, 0.3f)
                    plain -> TextAmount(5, 1, 0.01f)
                    noImage -> null
                    else -> TextAmount(0, 0, 0f, succeeded = false)
                }
            }
            media.library = listOf(weeks3, months2, months5, plain, noImage, unreadable)
            val vm = TextPhotosViewModel(SavedStateHandle(), scans, media, access, flow, scope, scanner) { scannedAt.toInstant().toEpochMilli() }
            setAt13 {
                TextPhotosScreen(vm, scans, access, FakeThumbnailLoader(), onBack = {}, onReviewInSwipe = { _, _ -> })
            }
            val scan = ClipScan(FONT)
            settle()
            scan.record(composeRule)
            hold = CompletableDeferred()
            composeRule.onNodeWithText(context.getString(R.string.start_scan)).performClick()
            waitForText(context.getString(R.string.cancel))
            settle()
            scan.record(composeRule)
            hold.complete(Unit)
            waitForText(context.resources.getQuantityString(R.plurals.n_text_photo, 2, 2))
            settle()
            scan.record(composeRule)
            composeRule.onNodeWithText(context.getString(R.string.older_than_1_month)).performClick()
            settle()
            scan.record(composeRule)
            composeRule.onNodeWithText(context.getString(R.string.older_than_1_year)).performClick()
            waitForText(context.getString(R.string.all_clear))
            settle()
            scan.record(composeRule)
            scan.assertFits(
                mapOf(
                    "notes_tickets_receipts_and_boards_you_photographed_are_often" to
                        s(R.string.notes_tickets_receipts_and_boards_you_photographed_are_often),
                    "screenshots_and_favorites_are_not_included" to s(R.string.screenshots_and_favorites_are_not_included),
                    "start_scan" to s(R.string.start_scan),
                    "cancel" to s(R.string.cancel),
                    "n_text_photo" to p(R.plurals.n_text_photo),
                    "platform_n_photo_had_no_local_analysis_image" to p(R.plurals.platform_n_photo_had_no_local_analysis_image),
                    "n_photo_could_not_be_analyzed" to p(R.plurals.n_photo_could_not_be_analyzed),
                    "older_than_1_month" to s(R.string.older_than_1_month),
                    "older_than_2_weeks" to s(R.string.older_than_2_weeks),
                    "older_than_3_months" to s(R.string.older_than_3_months),
                    "older_than_1_year" to s(R.string.older_than_1_year),
                    "new_scan" to s(R.string.new_scan),
                    "review_with_swipe" to s(R.string.review_with_swipe),
                    "sort" to s(R.string.sort),
                    "all_clear" to s(R.string.all_clear),
                    "no_photos_full_of_text_are_this_old" to s(R.string.no_photos_full_of_text_are_this_old),
                ),
                known,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicTextPhotosClip() = textPhotosClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianTextPhotosClip() = textPhotosClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanTextPhotosClip() = textPhotosClips()
    // Known: the ToolScaffold title (ToolScaffold.kt, maxLines 1, ellipsis) clips in ta and ml. Not a length-pass fix.
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilTextPhotosClip() = textPhotosClips(setOf("உரைப் புகைப்படங்கள்"))
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamTextPhotosClip() = textPhotosClips(setOf("ടെക്സ്റ്റ് ഫോട്ടോകൾ"))

    /** The group list: one group marked by the suggestion, one not, each with its Compare and Delete actions. */
    private fun groupListClips() {
        val first = (1L..3L).map { mediaItem(it, sizeBytes = 2_000_000) }
        val second = (4L..5L).map { mediaItem(it, sizeBytes = 2_000_000) }
        val groups = listOf(MediaGroup("a", first, first.first().key), MediaGroup("b", second, second.first().key))
        val scan = scanStates(listOf(Unit)) {
            GroupList(
                groups = groups,
                selection = Selection.suggested(groups.take(1)),
                thumbnails = FakeThumbnailLoader(),
                caption = { context.getString(R.string.exact) },
                onToggle = { _, _ -> },
                onToggleGroup = {},
                onOpen = {},
                onDeleteGroup = {},
            )
        }
        scan.assertFits(
            mapOf(
                "exact" to s(R.string.exact),
                "cleanup_deselect" to s(R.string.cleanup_deselect),
                "select" to s(R.string.select),
                "compare" to s(R.string.compare),
                "delete_n" to p(R.plurals.delete_n),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicGroupListClip() = groupListClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianGroupListClip() = groupListClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanGroupListClip() = groupListClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilGroupListClip() = groupListClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamGroupListClip() = groupListClips()

    /**
     * The swipe deck with four photos, a burst and a Live Photo on the top card. The action labels clear their own
     * semantics (the circle carries the name), so TextClipCheck cannot read them: the buttons are checked by their
     * description instead. Their text width is not measured, so a label that clips at 1.3 is not caught here.
     */
    private fun swipeDeckClips() {
        val harness = DeckHarness(listOf(mediaItem(1, isFavorite = true), mediaItem(2, mimeType = "video/mp4"), mediaItem(3), mediaItem(4)))
        val scan = scanStates(listOf(Unit)) {
            harness.Deck(cardFor = { DeckCard(it, isBurst = it.id == 1L, isMotionPhoto = it.id == 1L) }, onPlayMotion = {})
        }
        listOf(R.string.delete_2, R.string.skip, R.string.undo, R.string.add_to_album, R.string.keep_2).forEach { id ->
            composeRule.onNodeWithContentDescription(context.getString(id)).assertExists()
        }
        scan.assertFits(
            mapOf(
                "platform_live_photo" to s(R.string.platform_live_photo),
                "burst" to s(R.string.burst),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicSwipeDeckClip() = swipeDeckClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianSwipeDeckClip() = swipeDeckClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanSwipeDeckClip() = swipeDeckClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilSwipeDeckClip() = swipeDeckClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamSwipeDeckClip() = swipeDeckClips()

    /**
     * The Motion Photo review: the deck at its first photo, then the end grid after three decisions. The Keep, Undo and
     * Convert button labels clear their semantics (ReviewButton, MotionReviewScreen.kt), so they are not measured here.
     * A clip in one of them is not caught by this check.
     */
    private fun motionReviewClips() {
        val library = (1L..3L).map { mediaItem(it, "PXL_$it.MP.jpg", sizeBytes = 6_000_000) }
        val keys = library.map { it.key }
        val items = library.associateBy { it.key }
        val fresh = MotionReviewDeck(ids = keys)
        // undoFloor 2: this visit's last decision can still be undone, so the top bar offers Undo.
        val finished = MotionReviewDeck.of(keys, mapOf(keys[0] to true, keys[1] to false, keys[2] to true)).copy(index = 3, undoFloor = 2)
        val scan = scanStates(listOf(false, true)) { done ->
            MotionReviewContent(
                deck = if (done) finished else fresh,
                review = done,
                reviewKeys = if (done) listOf(keys[0], keys[2]) else emptyList(),
                items = items,
                shown = if (done) emptySet() else setOf(keys[0]),
                deleteOriginals = true,
                thumbnails = FakeThumbnailLoader(),
                reduceMotion = true,
                snackbar = remember { SnackbarHostState() },
                onExit = {},
                onDecide = { true },
                onUndo = {},
                onShown = { _, _ -> },
                onOpenReview = {},
                onResume = {},
                onToggle = {},
                onDeleteOriginals = {},
                onConvertNow = {},
                onDiscard = {},
                onStartOver = {},
            )
        }
        scan.assertFits(
            mapOf(
                "convert" to s(R.string.convert),
                "keep_2" to s(R.string.keep_2),
                "platform_live_photo" to s(R.string.platform_live_photo),
                "undo" to s(R.string.undo),
                "convert_now" to s(R.string.convert_now),
                "keep_for_later" to s(R.string.keep_for_later),
                "discard" to s(R.string.discard),
                "start_over" to s(R.string.start_over),
            ),
        )
    }

    @Test @Config(qualifiers = "ar-w412dp-h915dp") fun arabicMotionReviewClip() = motionReviewClips()
    @Test @Config(qualifiers = "ru-w412dp-h915dp") fun russianMotionReviewClip() = motionReviewClips()
    @Test @Config(qualifiers = "de-w412dp-h915dp") fun germanMotionReviewClip() = motionReviewClips()
    @Test @Config(qualifiers = "ta-w412dp-h915dp") fun tamilMotionReviewClip() = motionReviewClips()
    @Test @Config(qualifiers = "ml-w412dp-h915dp") fun malayalamMotionReviewClip() = motionReviewClips()

    /** Waits until a text is on screen. A machine under load can take longer than the render tests allow. */
    private fun waitForText(value: String) =
        composeRule.waitUntil(20_000) { composeRule.onAllNodes(hasText(value)).fetchSemanticsNodes().isNotEmpty() }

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
