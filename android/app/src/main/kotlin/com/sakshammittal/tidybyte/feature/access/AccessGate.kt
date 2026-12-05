package com.sakshammittal.tidybyte.feature.access

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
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
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access.refresh()
        scope.launch { request.refreshAsk() }
    }
    val current by state
    LaunchedEffect(current.media, onboarded, request.requesting) {
        if (gate.shouldOfferPicker(current.media, onboarded, request.requesting)) request.request()
    }
    return remember(request, gate, state) { AccessGateState(request, gate, state) }
}

/** Shows [content], or the permission page while the app has no library access. */
@Composable
fun AccessGated(gate: AccessGateState, content: @Composable () -> Unit) {
    if (gate.gate.showsPermissionPage(gate.access.media)) {
        PermissionPage(
            ask = gate.request.ask,
            requesting = gate.request.requesting,
            onAllow = gate.request::request,
            onOpenSettings = gate.request::openSettings,
        )
    } else {
        content()
    }
}
