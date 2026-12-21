package com.sakshammittal.tidybyte.core.platform

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import com.sakshammittal.tidybyte.core.data.prefs.PrefKeys
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import kotlinx.coroutines.launch

/** Why the app has no library access (PRD §1.4). Read it only while access is `None`. */
enum class PermissionAsk {
    NotAsked,
    /** Asked and refused; the system dialog can still show. */
    Denied,
    /** The system dialog no longer shows: only Settings helps. */
    DeniedForever;

    companion object {
        /** [hasAsked]: a request got an answer before. [rationale]: `shouldShowRequestPermissionRationale` for a read permission. */
        fun of(hasAsked: Boolean, rationale: Boolean) = when {
            !hasAsked -> NotAsked
            rationale -> Denied
            else -> DeniedForever
        }
    }
}

/**
 * The media permission flows (PRD §1.4): the system dialog and the app's Settings page. Each result refreshes
 * [AccessRepository]. Make one with [rememberMediaAccessRequest].
 */
@Stable
class MediaAccessRequest internal constructor() {
    var ask by mutableStateOf(PermissionAsk.NotAsked)
        internal set

    /** True while the system dialog is open; a second request waits for it. Saved across rotation. */
    var requesting by mutableStateOf(false)
        internal set

    internal var launchPermissions: () -> Unit = {}
    internal var launchSettings: () -> Unit = {}
    internal var askNow: suspend () -> PermissionAsk = { ask }

    /** Shows the system dialog. Under partial access (API 34+) it lets the user select more photos. */
    fun request() {
        if (requesting) return
        requesting = true
        launchPermissions()
    }

    fun openSettings() = launchSettings()

    /** Reads [ask] again, for example on resume after the user came back from Settings. */
    suspend fun refreshAsk() {
        ask = askNow()
    }
}

/** A [MediaAccessRequest] for this screen. [MediaAccessRequest.ask] is read on start, after each result and by `refreshAsk`. */
@Composable
fun rememberMediaAccessRequest(access: AccessRepository, preferences: Preferences): MediaAccessRequest {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    // Saved across rotation: the system dialog stays open over the recreated activity, and its result still arrives.
    val request = rememberSaveable(
        saver = Saver<MediaAccessRequest, Boolean>({ it.requesting }, { MediaAccessRequest().apply { requesting = it } }),
    ) { MediaAccessRequest() }
    // ACCESS_MEDIA_LOCATION is not a read permission: its rationale says nothing about the library.
    val rationale = {
        activity != null && access.mediaPermissions
            .filter { it != Manifest.permission.ACCESS_MEDIA_LOCATION }
            .any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    }
    var rationaleBefore by rememberSaveable { mutableStateOf(false) }
    // Refusals with no rationale before or after. One is Back or Cancel; a second one means the dialog no longer
    // shows, so the page must offer Open Settings, never a dead Allow Access.
    var silentRefusals by rememberSaveable { mutableIntStateOf(0) }
    // A launcher failure is distinct from a refusal. Keep the Settings route
    // across recreation and resumes until access changes or a request succeeds.
    var launchBlocked by rememberSaveable { mutableStateOf(false) }
    request.askNow = {
        val asked = preferences.get(PrefKeys.hasRequestedMediaAccess) == true
        if (access.state.value.media != MediaAccess.None) launchBlocked = false
        if (launchBlocked) PermissionAsk.DeniedForever else PermissionAsk.of(asked, rationale())
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        request.requesting = false
        access.refresh()
        // An empty map is an interrupted request (rotation, process death): no answer, so "asked" stays as it was.
        // Back or Cancel in the first dialog returns all false with no rationale before or after: not a refusal, so
        // the page keeps "Allow Access". A first deny sets the rationale; a second deny clears it again (QA W2 item 2).
        val silent = result.isNotEmpty() && result.values.none { it } && !rationaleBefore && !rationale()
        if (silent) silentRefusals++
        if (result.isNotEmpty() && (!silent || silentRefusals >= 2)) {
            scope.launch {
                preferences.set(PrefKeys.hasRequestedMediaAccess, true)
                request.refreshAsk()
            }
        }
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { access.refresh() }
    val packageUri = Uri.fromParts("package", context.packageName, null)
    request.launchPermissions = {
        try {
            rationaleBefore = rationale()
            permissions.launch(access.mediaPermissions.toTypedArray())
            launchBlocked = false
        } catch (_: SecurityException) {
            // A blocked launch never delivers a result. Release the waiting UI
            // and offer Settings without recording a refusal from the user.
            launchBlocked = true
            request.requesting = false
            request.ask = PermissionAsk.DeniedForever
            access.refresh()
        }
    }
    request.launchSettings = { settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)) }
    LaunchedEffect(request) { request.refreshAsk() }
    return request
}
