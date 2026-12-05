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
import kotlinx.coroutines.launch

/**
 * The root's access rules (iOS `RootView.permissionGatedView` and `offerLimitedLibraryPickerIfNeeded`; PRD §1.4,
 * §2.12). Plain logic, so it is unit-tested; [rememberAccessGate] drives it.
 */
class AccessGate(private val visibleCount: suspend () -> Int, offered: Boolean = false) {
    /** True once the picker was offered in this launch. Saved across rotation. */
    var offered = offered
        private set

    fun showsPermissionPage(media: MediaAccess) = media == MediaAccess.None

    /** Partial access that shows nothing (iOS `limitedNoSelection`, PRD §2.12). [visible] null = not counted yet. */
    fun showsSelectPhotos(media: MediaAccess, visible: Int?) = media == MediaAccess.Partial && visible == 0

    /**
     * Offers the system picker once per launch, when partial access shows nothing (SWIPE-09): never before onboarding
     * is done, and never while a request is open. A partial library with photos hands the offer back, as iOS does.
     */
    suspend fun shouldOfferPicker(media: MediaAccess, onboarded: Boolean, requesting: Boolean): Boolean {
        if (offered || media != MediaAccess.Partial || !onboarded || requesting) return false
        // Claimed before the read, so a second trigger during it cannot offer twice.
        offered = true
        if (visibleCount() > 0) offered = false
        return offered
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

    /** Items visible under partial access; null under other access or before the first count. */
    internal var visible by mutableStateOf<Int?>(null)

    internal var recounts by mutableIntStateOf(0)

    /** Counts the visible items again (Try Again on the Select Photos page). */
    fun retry() {
        recounts++
    }
}

/**
 * Runs the root's access effects: a refresh on every resume, and the one picker offer per launch under partial
 * access with nothing selected. [onboarded] = `AppSettings.hasCompletedOnboarding`.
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
        access.refresh()
        resumes++
        scope.launch { request.refreshAsk() }
    }
    val current by state
    val epoch by media.epoch.collectAsStateWithLifecycle()
    LaunchedEffect(current.media, onboarded, request.requesting) {
        if (gate.shouldOfferPicker(current.media, onboarded, request.requesting)) request.request()
    }
    // A picker result keeps the state Partial, so the end of each request (requesting = false) also recounts.
    LaunchedEffect(current.media, epoch, request.requesting, resumes, gateState.recounts) {
        if (current.media != MediaAccess.Partial) {
            gateState.visible = null
        } else if (!request.requesting) {
            gateState.visible = media.count()
        }
    }
    return gateState
}

/** Shows [content], the permission page while the app has no library access, or Select Photos while partial access shows nothing. */
@Composable
fun AccessGated(gate: AccessGateState, content: @Composable () -> Unit) {
    val media = gate.access.media
    when {
        gate.gate.showsPermissionPage(media) -> PermissionPage(
            ask = gate.request.ask,
            requesting = gate.request.requesting,
            onAllow = gate.request::request,
            onOpenSettings = gate.request::openSettings,
        )
        gate.gate.showsSelectPhotos(media, gate.visible) -> SelectPhotosPage(
            onSelect = gate.request::request,
            onOpenSettings = gate.request::openSettings,
            onRetry = gate::retry,
        )
        else -> content()
    }
}
