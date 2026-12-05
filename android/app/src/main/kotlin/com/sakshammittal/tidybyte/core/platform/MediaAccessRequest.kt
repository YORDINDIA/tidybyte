package com.sakshammittal.tidybyte.core.platform

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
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

// shortcut: a local key until PrefKeys has it (CR in the W2-A report); move it to PrefKeys then.
internal val HasAskedMediaKey = booleanPreferencesKey("hasRequestedMediaAccess")

/**
 * The media permission flows (PRD §1.4): the system dialog, the app's Settings page and, on API 31+, the "Media
 * management" page. Each result refreshes [AccessRepository]. Make one with [rememberMediaAccessRequest].
 */
@Stable
class MediaAccessRequest internal constructor() {
    var ask by mutableStateOf(PermissionAsk.NotAsked)
        internal set

    /** True while the system dialog is open; a second request waits for it. */
    var requesting by mutableStateOf(false)
        internal set

    internal var launchPermissions: () -> Unit = {}
    internal var launchSettings: () -> Unit = {}
    internal var launchManageMedia: (() -> Unit)? = null
    internal var askNow: suspend () -> PermissionAsk = { ask }

    /** Shows the system dialog. Under partial access (API 34+) it lets the user select more photos. */
    fun request() {
        if (requesting) return
        requesting = true
        launchPermissions()
    }

    fun openSettings() = launchSettings()

    /** False below API 31, where "Media management" does not exist. */
    val canRequestManageMedia: Boolean get() = launchManageMedia != null

    fun requestManageMedia() {
        launchManageMedia?.invoke()
    }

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
    val request = remember { MediaAccessRequest() }
    request.askNow = {
        // ACCESS_MEDIA_LOCATION is not a read permission: its rationale says nothing about the library.
        val rationale = activity != null && access.mediaPermissions
            .filter { it != Manifest.permission.ACCESS_MEDIA_LOCATION }
            .any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        PermissionAsk.of(preferences.get(HasAskedMediaKey) == true, rationale)
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        request.requesting = false
        access.refresh()
        // An empty map is an interrupted request (rotation, process death): no answer, so "asked" stays as it was.
        if (result.isNotEmpty()) {
            scope.launch {
                preferences.set(HasAskedMediaKey, true)
                request.refreshAsk()
            }
        }
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { access.refresh() }
    val packageUri = Uri.fromParts("package", context.packageName, null)
    request.launchPermissions = { permissions.launch(access.mediaPermissions.toTypedArray()) }
    request.launchSettings = { settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)) }
    request.launchManageMedia = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        { settings.launch(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, packageUri)) }
    } else {
        null
    }
    LaunchedEffect(request) { request.refreshAsk() }
    return request
}
