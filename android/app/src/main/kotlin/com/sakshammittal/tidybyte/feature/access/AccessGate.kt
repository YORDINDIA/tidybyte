package com.sakshammittal.tidybyte.feature.access

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.platform.MediaAccessRequest
import com.sakshammittal.tidybyte.core.platform.rememberMediaAccessRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * The root's access rules (iOS `RootView.permissionGatedView` and `offerLimitedLibraryPickerIfNeeded`; PRD §1.4,
 * §2.12). Plain logic, so it is unit-tested; [rememberAccessGate] drives it.
 */
class AccessGate(private val visibleCount: suspend () -> Int, offered: Boolean = false) {
    /** True once the picker was offered in this launch. Saved across rotation. */
    var offered = offered
        private set

    private var checking = false

    fun showsPermissionPage(media: MediaAccess) = media == MediaAccess.None

    /** Partial access that shows nothing (iOS `limitedNoSelection`, PRD §2.12). [visible] null = not counted yet. */
    fun showsSelectPhotos(media: MediaAccess, visible: Int?) = media == MediaAccess.Partial && visible == 0

    /** Full access and an empty library (iOS `accessReturnedNothing`, PRD §2.12). */
    fun showsNoPhotosFound(media: MediaAccess, visible: Int?) = media == MediaAccess.Full && visible == 0

    /**
     * Offers the system picker once per launch, when partial access shows nothing (SWIPE-09): never before onboarding
     * is done, and never while a request is open. A partial library with photos hands the offer back, as iOS does.
     */
    suspend fun shouldOfferPicker(media: MediaAccess, onboarded: Boolean, requesting: Boolean): Boolean {
        if (checking || offered || media != MediaAccess.Partial || !onboarded || requesting) return false
        // Rotation can save state during the count. Only persist an actual offer.
        checking = true
        try {
            offered = visibleCount() == 0
            return offered
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed count cannot prove that the user has no selection.
            return false
        } finally {
            checking = false
        }
    }
}

/** The access state of the root. Make it with [rememberAccessGate]; gate a screen with [AccessGated]. */
@Stable
class AccessGateState internal constructor(
    val request: MediaAccessRequest,
    internal val gate: AccessGate,
    private val state: State<AccessState>,
) {
    val access: AccessState get() = state.value

    /** Items the app can see; null without access or before the first count. */
    internal var visible by mutableStateOf<Int?>(null)

    internal var recounts by mutableIntStateOf(0)

    /** Counts the visible items again (Try Again on the empty-library pages). */
    fun retry() {
        recounts++
    }
}

/**
 * Runs the root's access effects: a recount and a fresh [MediaAccessRequest.ask] on every resume, and the one picker
 * offer per launch under partial access with nothing selected. `AppContainer.onResume` refreshes [access] itself.
 * [onboarded] = `AppSettings.hasCompletedOnboarding`.
 */
@Composable
fun rememberAccessGate(
    access: AccessRepository,
    media: MediaRepository,
    preferences: Preferences,
    onboarded: Boolean,
): AccessGateState {
    val request = rememberMediaAccessRequest(access, preferences)
    val gate = rememberSaveable(saver = Saver({ it.offered }, { AccessGate(media::count, it) })) {
        AccessGate(media::count)
    }
    val state = access.state.collectAsStateWithLifecycle()
    val gateState = remember(request, gate, state) { AccessGateState(request, gate, state) }
    val scope = rememberCoroutineScope()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumes++
        scope.launch { request.refreshAsk() }
    }
    val current by state
    val epoch by media.epoch.collectAsStateWithLifecycle()
    LaunchedEffect(current.media, onboarded, request.requesting) {
        try {
            if (gate.shouldOfferPicker(current.media, onboarded, request.requesting)) request.request()
        } catch (_: SecurityException) {
            // Permission can be revoked between the resume check and the MediaStore read.
            access.refresh()
        }
    }
    // A picker result keeps the state Partial, so the end of each request (requesting = false) also recounts.
    LaunchedEffect(current.media, epoch, request.requesting, resumes, gateState.recounts) {
        if (current.media == MediaAccess.None) {
            gateState.visible = null
        } else if (!request.requesting) {
            gateState.visible = try {
                media.count()
            } catch (_: SecurityException) {
                access.refresh()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the screen available. Swipe shows its own read error and retry action.
                null
            }
        }
    }
    return gateState
}

/**
 * Shows [content], or the page for the access problem: no access, partial access that shows nothing, or full access
 * that returns nothing. The last two are Swipe states (PRD §2.12, iOS parity): only Swipe passes [emptyLibraryPages];
 * the other tabs show their own empty states.
 */
@Composable
fun AccessGated(gate: AccessGateState, emptyLibraryPages: Boolean = false, content: @Composable () -> Unit) {
    val media = gate.access.media
    val visible = gate.visible.takeIf { emptyLibraryPages }
    when {
        gate.gate.showsPermissionPage(media) -> PermissionPage(
            ask = gate.request.ask,
            requesting = gate.request.requesting,
            onAllow = gate.request::request,
            onOpenSettings = gate.request::openSettings,
        )
        gate.gate.showsSelectPhotos(media, visible) -> SelectPhotosPage(
            onSelect = gate.request::request,
            onOpenSettings = gate.request::openSettings,
            onRetry = gate::retry,
        )
        gate.gate.showsNoPhotosFound(media, visible) -> NoPhotosFoundPage(onOpenSettings = gate.request::openSettings, onRetry = gate::retry)
        else -> content()
    }
}
