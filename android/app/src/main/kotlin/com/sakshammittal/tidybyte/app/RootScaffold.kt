package com.sakshammittal.tidybyte.app

import android.content.res.Resources
import android.provider.MediaStore
import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.sakshammittal.tidybyte.R
import com.sakshammittal.tidybyte.app.navigation.DeepLink
import com.sakshammittal.tidybyte.app.navigation.Navigator
import com.sakshammittal.tidybyte.app.navigation.Route
import com.sakshammittal.tidybyte.app.navigation.Tab
import com.sakshammittal.tidybyte.app.navigation.toEntries
import com.sakshammittal.tidybyte.core.analysis.motion.MotionPreviews
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.scan.DefaultScanRepository
import com.sakshammittal.tidybyte.core.designsystem.component.LimitedAccessBanner
import com.sakshammittal.tidybyte.core.designsystem.component.LocalMediaChangesEnabled
import com.sakshammittal.tidybyte.core.designsystem.component.MovesWaitingBanner
import com.sakshammittal.tidybyte.core.designsystem.theme.Spacing
import com.sakshammittal.tidybyte.core.media.api.CleanupTool
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MutationResult
import com.sakshammittal.tidybyte.core.media.api.SwipeFilter
import com.sakshammittal.tidybyte.core.media.api.deckKey
import com.sakshammittal.tidybyte.core.work.snapshot.StatsManagerStorage
import com.sakshammittal.tidybyte.feature.access.AccessGateState
import com.sakshammittal.tidybyte.feature.access.AccessGated
import com.sakshammittal.tidybyte.feature.activity.ActivityScreen
import com.sakshammittal.tidybyte.feature.cleanup.blurry.BlurryScreen
import com.sakshammittal.tidybyte.feature.cleanup.bursts.BurstsScreen
import com.sakshammittal.tidybyte.feature.cleanup.chatmedia.ChatMediaScreen
import com.sakshammittal.tidybyte.feature.cleanup.duplicates.DuplicatesScreen
import com.sakshammittal.tidybyte.feature.cleanup.home.CleanupHomeScreen
import com.sakshammittal.tidybyte.feature.cleanup.largefiles.LargeFilesScreen
import com.sakshammittal.tidybyte.feature.cleanup.motionphotos.MotionPhotoScreen
import com.sakshammittal.tidybyte.feature.cleanup.motionphotos.MotionPhotoViewModel
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoCompressionScreen
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.PhotoPreset
import com.sakshammittal.tidybyte.feature.cleanup.photocompression.labelRes
import com.sakshammittal.tidybyte.feature.cleanup.screenrecordings.ScreenRecordingsScreen
import com.sakshammittal.tidybyte.feature.cleanup.screenshots.ScreenshotsScreen
import com.sakshammittal.tidybyte.feature.cleanup.similar.SimilarScreen
import com.sakshammittal.tidybyte.feature.cleanup.smartcategories.SmartCategoriesScreen
import com.sakshammittal.tidybyte.feature.cleanup.textphotos.TextPhotosScreen
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.CompressionHistoryScreen
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.VideoCompressionScreen
import com.sakshammittal.tidybyte.feature.cleanup.videocompression.VideoPreset
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosBodyScreen
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosScreen
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosViewModel
import com.sakshammittal.tidybyte.feature.googlephotos.MediaSourceGate
import com.sakshammittal.tidybyte.feature.googlephotos.mediaSourceOf
import com.sakshammittal.tidybyte.feature.onboarding.OnboardingScreen
import com.sakshammittal.tidybyte.feature.settings.LicensesScreen
import com.sakshammittal.tidybyte.feature.settings.PresetChoice
import com.sakshammittal.tidybyte.feature.settings.SettingsScreen
import com.sakshammittal.tidybyte.feature.settings.review.ReviewMilestoneOnResume
import com.sakshammittal.tidybyte.feature.storage.RecentlyDeletedScreen
import com.sakshammittal.tidybyte.feature.storage.StorageDashboard
import com.sakshammittal.tidybyte.feature.swipe.deck.SwipeGesturePreview
import com.sakshammittal.tidybyte.feature.swipe.deck.reduceSwipeMotion
import com.sakshammittal.tidybyte.feature.swipe.decks.WorstShotsScanner
import com.sakshammittal.tidybyte.feature.swipe.home.SwipeHomeScreen
import com.sakshammittal.tidybyte.feature.swipe.motion.MotionReviewScreen
import com.sakshammittal.tidybyte.feature.swipe.motion.MotionReviewViewModel
import com.sakshammittal.tidybyte.feature.swipe.session.SwipeDeckPreparation
import com.sakshammittal.tidybyte.feature.swipe.session.SwipeSessionScreen
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

@get:DrawableRes
private val Tab.icon: Int
    get() = when (this) {
        Tab.Swipe -> R.drawable.ic_tab_swipe
        Tab.Cleanup -> R.drawable.ic_auto_awesome
        Tab.Storage -> R.drawable.ic_pie_chart
        Tab.Settings -> R.drawable.ic_settings
    }

@get:StringRes
private val Tab.label: Int
    get() = when (this) {
        Tab.Swipe -> R.string.swipe
        Tab.Cleanup -> R.string.cleanup
        Tab.Storage -> R.string.storage
        Tab.Settings -> R.string.settings
    }

/**
 * The four tabs: a bar on phones, a rail on wide windows. Each tab shows its own back stack. [access] null = no
 * access gate (previews and the shell tests); the app passes its one root gate. [googlePhotos] is the one Google Photos
 * view model that Cleanup, Storage and the Google Photos route share, null without a backend.
 */
@Composable
fun RootScaffold(
    navigator: Navigator,
    modifier: Modifier = Modifier,
    access: AccessGateState? = null,
    googlePhotos: GooglePhotosViewModel? = rememberGooglePhotosViewModel(),
) {
    val container = LocalAppContainer.current
    val state = navigator.state
    val preparation = rememberSwipePreparation(container, access, state.currentStack.last() as Route)
    ReviewMilestoneOnResume(container.preferences)
    val adaptive = currentWindowAdaptiveInfoV2()
    val window = LocalWindowInfo.current.containerSize
    // A bottom bar and the five decision buttons compete for the photo in landscape.
    // Keep Material's choice for tabletop folds and windows too short for all four tabs.
    val landscapeRail = with(LocalDensity.current) {
        !adaptive.windowPosture.isTabletop && window.width.toDp() >= 600.dp &&
            window.height.toDp() >= 360.dp && window.height.toDp() < 480.dp && fontScale <= 1.3f
    }
    Column(modifier.fillMaxSize()) {
        val readOnly = !LocalMediaChangesEnabled.current
        if (readOnly) DatabaseMemoryBanner()
        // The banner already clears the status bar. The tabs and each page still need their side and bottom insets.
        val content = if (readOnly) {
            Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
        } else Modifier
        NavigationSuiteScaffold(
            navigationSuiteType = if (landscapeRail) NavigationSuiteType.WideNavigationRailCollapsed
                else NavigationSuiteScaffoldDefaults.navigationSuiteType(adaptive),
            navigationItems = {
                Tab.entries.forEach { tab ->
                    NavigationSuiteItem(
                        selected = state.selected == tab,
                        onClick = { navigator.select(tab) },
                        icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                        label = {
                            Text(
                                stringResource(tab.label),
                                fontWeight = if (state.selected == tab) FontWeight.Bold else FontWeight.Medium,
                            )
                        },
                    )
                }
            },
            modifier = content.weight(1f),
        ) {
            NavDisplay(
                entries = state.toEntries { key -> NavEntry(key) { Destination(key as Route, navigator, access, googlePhotos, preparation) } },
                onBack = navigator::pop,
            )
        }
    }
}

// Avoid a speculative full-library read for small collections and partial photo access.
private const val LARGE_SWIPE_LIBRARY = 10_000

@Composable
private fun rememberSwipePreparation(
    container: AppContainer,
    access: AccessGateState?,
    route: Route,
): SwipeDeckPreparation? {
    if (access == null || access.access.media != MediaAccess.Full) return null
    if (route != Route.Swipe && (route !is Route.SwipeSession ||
            route.filter != SwipeFilter.NotSwipedYet && route.filter != SwipeFilter.AllMedia)) return null
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val preparation = remember(container) {
        SwipeDeckPreparation(container.media, container.access) {
            MediaStore.getExternalVolumeNames(app).associateWith { volume ->
                checkNotNull(MediaStore.getVersion(app, volume)) to MediaStore.getGeneration(app, volume)
            }
        }
    }
    val epoch by container.media.epoch.collectAsStateWithLifecycle()
    val visible by container.visible.collectAsStateWithLifecycle()
    val large = (access.visible ?: 0) >= LARGE_SWIPE_LIBRARY
    LaunchedEffect(route, visible, large, epoch) {
        if (route == Route.Swipe && visible && large) preparation.start(scope)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { preparation.clear() }
    DisposableEffect(preparation) { onDispose { preparation.clear() } }
    return preparation
}

/**
 * The Google Photos view model at activity scope, outside the nav entries: the backend holds one account for the app,
 * so every screen that shows it must share one state (iOS `GooglePhotosViewModel.shared`). Null without a backend.
 */
@Composable
private fun rememberGooglePhotosViewModel(): GooglePhotosViewModel? {
    val c = LocalAppContainer.current
    val backend = c.googlePhotos ?: return null
    return viewModel { GooglePhotosViewModel(backend, c.analysis, c.preferences.settings) }
}

/** One screen per route. */
@Composable
private fun Destination(
    route: Route,
    navigator: Navigator,
    access: AccessGateState?,
    googlePhotos: GooglePhotosViewModel?,
    preparation: SwipeDeckPreparation?,
) {
    val back = navigator::pop
    when (route) {
        Route.Swipe -> Gated(access, emptyLibraryPages = true) {
            val c = LocalAppContainer.current
            val snackbar = remember { SnackbarHostState() }
            SwipeHomeScreen(
                c.media,
                c.db.deck(),
                c.preferences.settings,
                c.thumbnails,
                onStart = { navigator.push(Route.SwipeSession(it, it.deckKey)) },
                banners = { SwipeHomeBanners(c, access, snackbar) },
                onOpenGuide = { navigator.push(Route.Onboarding) },
                snackbar = snackbar,
            )
        }
        // No empty-library pages: trashing the last visible item must end on the session's own completion screen.
        is Route.SwipeSession -> Gated(access) {
            val c = LocalAppContainer.current
            val app = LocalContext.current.applicationContext
            if (route.deckKey == MotionReviewViewModel.DECK) {
                val settings by c.preferences.settings.collectAsStateWithLifecycle(null)
                val token = (route.filter as? SwipeFilter.Custom)?.handoffKey
                val reviewPreviews = remember(app) { MotionPreviews(app, app.cacheDir, temporary = true) }
                MotionReviewScreen(
                    viewModel {
                        MotionReviewViewModel(
                            createSavedStateHandle(),
                            null, c.media, c.db.deck(), c.analysis,
                            excluded = c.compression::excludedKeys,
                            start = { items, replace -> c.compression.start(items, c.motionEncoder, replace) },
                            appScope = c.appScope,
                            recover = { token?.let { c.motionReviewQueue.resume(it) } },
                            access = c.access.state,
                            preview = reviewPreviews::extract,
                            removePreview = reviewPreviews::removeTemp,
                        )
                    },
                    c.thumbnails,
                    onExit = back,
                    gate = c.gate,
                    reduceMotion = reduceSwipeMotion(settings?.reduceSwipeMotion, app),
                    hapticsEnabled = settings?.hapticsEnabled ?: true,
                )
            } else {
                SwipeSessionScreen(
                    route.filter, route.deckKey, c.media, c.db.deck(), c.db.moves(), c.mutations, c.cleanupDelete, c.access,
                    c.preferences, c.appScope, c.thumbnails, onExit = back, customKeys = c.handoff::take,
                    reviewReason = { c.reviewReasons.reason(it)?.text(app, it) },
                    worstShots = WorstShotsScanner.of(c.savedScans, c.analysis, c.thumbnails),
                    preparation = preparation,
                    gate = c.gate,
                    onReplayParked = navigator::replayParked,
                    onOpenCleanup = { navigator.handle(DeepLink.CleanupHome) },
                )
            }
        }
        Route.Cleanup -> SourceGate(LocalAppContainer.current, googlePhotos) {
            Gated(access) {
                val c = LocalAppContainer.current
                CleanupHomeScreen(
                    c.media,
                    c.scans,
                    c.preferences.settings,
                    onOpen = navigator::push,
                    partialAccess = access.isPartial,
                    onSelectMore = { access?.request?.request() },
                )
            }
        }
        is Route.Tool -> Gated(access) { ToolDestination(route.tool, navigator, access) }
        Route.Licenses -> LicensesScreen(back)
        Route.CompressionHistory -> {
            val c = LocalAppContainer.current
            CompressionHistoryScreen(c.db.compression().history(), back)
        }
        Route.Storage -> SourceGate(LocalAppContainer.current, googlePhotos) {
            Gated(access) {
                val c = LocalAppContainer.current
                val app = LocalContext.current.applicationContext
                StorageDashboard(
                    media = c.media, access = c.access, preferences = c.preferences, storage = c.db.storage(),
                    device = remember(app) { StatsManagerStorage(app) }, ledger = c.ledger,
                    writeSnapshot = { c.snapshotWriter.write() }, appScope = c.appScope,
                    onOpenTool = { navigator.push(Route.Tool(it)) },
                    onOpenActivity = { navigator.push(Route.Activity) },
                    onOpenRecentlyDeleted = { navigator.push(Route.RecentlyDeleted) },
                    onOpenSwipe = { keys -> navigator.push(Route.SwipeSession(SwipeFilter.Custom(c.handoff.put(keys)), null)) },
                    onSelectMore = { access?.request?.request() },
                )
            }
        }
        Route.Activity -> ActivityScreen(ledger = LocalAppContainer.current.ledger, onBack = back)
        Route.RecentlyDeleted -> Gated(access) {
            val c = LocalAppContainer.current
            RecentlyDeletedScreen(
                media = c.media, flow = c.cleanupDelete, thumbnails = c.thumbnails,
                appScope = c.appScope, onBack = back,
            )
        }
        Route.Settings -> {
            val c = LocalAppContainer.current
            SettingsScreen(
                preferences = c.preferences, access = c.access,
                resetSwipeHistory = { c.db.deck().clearHistory() }, removeSavedScans = {
                    // The repository also forgets the in-memory results and stops running scans.
                    (c.scans as? DefaultScanRepository)?.clear() ?: c.savedScans.clear()
                },
                writeSnapshot = { c.snapshotWriter.write() }, applyReminders = c.reminders::apply, appScope = c.appScope,
                onOpenSwipeGuide = { navigator.push(Route.Onboarding) },
                onOpenRecentlyDeleted = { navigator.push(Route.RecentlyDeleted) },
                onOpenGooglePhotos = { navigator.push(Route.GooglePhotos) }.takeIf { googlePhotos != null },
                onOpenLicenses = { navigator.push(Route.Licenses) },
                videoPresets = VideoPreset.entries.map { PresetChoice(it.id, it.label) },
                photoPresets = PhotoPreset.qualities.map { PresetChoice(it.id, it.labelRes()!!) },
                movesQueued = c.moves.queuedCount,
            )
        }
        Route.Onboarding -> {
            val c = LocalAppContainer.current
            val settings by c.preferences.settings.collectAsStateWithLifecycle(null)
            OnboardingScreen(
                c.access, access?.request, c.preferences, c.appScope, onDone = back,
                gesturePreview = { SwipeGesturePreview(reduced = reduceSwipeMotion(settings?.reduceSwipeMotion, LocalContext.current)) },
            )
        }
        Route.GooglePhotos -> googlePhotos?.let { GooglePhotosScreen(it, back) }
    }
}

/**
 * The "This phone" / "Google Photos" switch around Cleanup and Storage. Without a backend (the standard build, or a
 * build with no client ID) there is no [photos] view model, so it shows [content] alone and no switch.
 */
@Composable
private fun SourceGate(c: AppContainer, photos: GooglePhotosViewModel?, content: @Composable () -> Unit) {
    photos ?: return content()
    val settings by c.preferences.settings.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    MediaSourceGate(
        source = mediaSourceOf(settings?.mediaSource),
        onSourceChange = { scope.launch { c.preferences.set(PrefKeys.mediaSource, it.name) } },
        device = content,
        googlePhotos = { GooglePhotosBodyScreen(photos) },
    )
}

/** The screens that read the library wait behind the access gate (PRD §1.4). */
@Composable
private fun Gated(access: AccessGateState?, emptyLibraryPages: Boolean = false, content: @Composable () -> Unit) {
    if (access == null) content() else AccessGated(access, emptyLibraryPages, content)
}

/**
 * Swipe home banners: partial access (PRD §1.4), then the waiting album moves (PRD §2.6). Work runs in appScope; its
 * notice shows in [snackbar] while the screen is still there.
 */
@Composable
private fun ColumnScope.SwipeHomeBanners(c: AppContainer, access: AccessGateState?, snackbar: SnackbarHostState) {
    val gutter = Modifier.padding(start = Spacing.lg, top = Spacing.sm, end = Spacing.lg)
    if (access != null && access.access.media == MediaAccess.Partial) {
        val seen = c.preferences.settings.collectAsStateWithLifecycle(null).value?.hasSeenLimitedLibraryNotice
        if (seen != null) {
            LimitedAccessBanner(onSelectMore = access.request::request, modifier = gutter, firstTime = !seen)
            // iOS marks the longer text read when the banner leaves the screen, so the user can read it first.
            if (!seen) OnLeave { c.appScope.launch { c.preferences.set(PrefKeys.hasSeenLimitedLibraryNotice, true) } }
        }
    }
    val queued by c.moves.queuedCount.collectAsStateWithLifecycle(0)
    val failed by c.moves.failedCount.collectAsStateWithLifecycle(0)
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    val move = { action: suspend () -> MutationResult ->
        scope.launch { moveNotice(res, c.appScope.async { action() }.await())?.let { snackbar.showSnackbar(it) } }
        Unit
    }
    MovesWaitingBanner(
        queued = queued,
        failed = failed,
        onMoveNow = { move(c.moves::applyAll) },
        onDiscard = { c.appScope.launch { c.moves.discardAll() } },
        onRetry = { move(c.moves::retryFailed) },
        modifier = gutter,
    )
}

/** The one notice for a "Move now" or "Retry" batch (PRD §2.6); null = nothing to say. A decline says nothing. */
internal fun moveNotice(res: Resources, result: MutationResult): String? = when {
    result.error != null -> res.getString(R.string.couldn_t_modify_the_album_please_try_again)
    result.dropped.isNotEmpty() -> res.getQuantityString(R.plurals.swipe_n_changed_not_moved, result.dropped.size, result.dropped.size)
    else -> null
}

/**
 * Runs [onLeave] when this leaves the composition, but not when the activity is recreated for a configuration change
 * (rotation, locale, dark mode): the screen never left then (iOS `onDisappear`).
 */
@Composable
internal fun OnLeave(onLeave: () -> Unit) {
    val activity = LocalActivity.current
    DisposableEffect(Unit) {
        onDispose { if (activity?.isChangingConfigurations != true) onLeave() }
    }
}

private val AccessGateState?.isPartial: Boolean get() = this?.access?.media == MediaAccess.Partial

/** One Cleanup tool. */
@Composable
private fun ToolDestination(tool: CleanupTool, navigator: Navigator, access: AccessGateState?) {
    val c = LocalAppContainer.current
    val back = navigator::pop
    val selectMore = { access?.request?.request(); Unit }
    when (tool) {
        CleanupTool.Screenshots -> ScreenshotsScreen(
            c.media, c.cleanupDelete, c.thumbnails, c.appScope, back,
            onReviewInSwipe = navigator::push, partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.ScreenRecordings -> ScreenRecordingsScreen(
            c.media, c.cleanupDelete, c.thumbnails, c.appScope, back, partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.LargeFiles -> LargeFilesScreen(
            c.media, c.cleanupDelete, c.thumbnails, c.preferences, c.appScope, back,
            partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.Duplicates -> DuplicatesScreen(
            c.scans, c.media, c.access, c.analysis, c.thumbnails, c.cleanupDelete, c.appScope, back,
            partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.Bursts -> BurstsScreen(
            c.scans, c.media, c.access, c.thumbnails, c.cleanupDelete, c.appScope, back,
            partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.Similar -> SimilarScreen(
            c.scans, c.media, c.access, c.analysis, c.thumbnails, c.cleanupDelete, c.appScope, c.preferences, back,
            partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.Blurry -> BlurryScreen(
            c.scans, c.media, c.access, c.thumbnails, c.cleanupDelete, c.appScope, c.preferences, c.handoff, back,
            onReviewInSwipe = navigator::push, partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.TextPhotos -> TextPhotosScreen(
            c.scans, c.media, c.access, c.analysis, c.thumbnails, c.cleanupDelete, c.handoff, c.appScope, back,
            onReviewInSwipe = navigator::push, partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.SmartCategories -> SmartCategoriesScreen(
            c.scans, c.media, c.access, c.thumbnails, c.analysis, c.cleanupDelete, c.appScope, c.preferences, c.handoff, back,
            onReviewInSwipe = navigator::push, partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.ChatMedia -> ChatMediaScreen(
            c.media, c.cleanupDelete, c.thumbnails, c.preferences, c.appScope, back,
            partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.PhotoCompression -> PhotoCompressionScreen(
            c.media, c.cleanupDelete, c.thumbnails, c.preferences, c.compression, c.appScope, back,
            onOpenHistory = { navigator.push(Route.CompressionHistory) },
            partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.VideoCompression -> VideoCompressionScreen(
            c.media, c.cleanupDelete, c.thumbnails, c.preferences, c.compression, c.appScope, back,
            onOpenHistory = { navigator.push(Route.CompressionHistory) },
            partialAccess = access.isPartial, onSelectMore = selectMore,
        )
        CleanupTool.MotionPhotos -> {
            val app = LocalContext.current.applicationContext
            val previews = remember(app) { MotionPreviews(app, app.cacheDir) }
            MotionPhotoScreen(
                viewModel {
                    MotionPhotoViewModel(
                        createSavedStateHandle(), c.media, c.cleanupDelete, c.appScope, c.compression,
                        c.motionEncoder, c.analysis, previews::extract,
                        removeConvertedMarks = { keys -> c.db.deck().remove(keys, MotionReviewViewModel.DECK) },
                    )
                },
                c.thumbnails, back, onOpenHistory = { navigator.push(Route.CompressionHistory) },
                partialAccess = access.isPartial, onSelectMore = selectMore,
                onReviewInSwipe = { keys ->
                    val token = c.motionReviewQueue.start(keys)
                    if (token != null) navigator.push(Route.SwipeSession(SwipeFilter.Custom(token), MotionReviewViewModel.DECK))
                    token != null
                },
            )
        }
    }
}
