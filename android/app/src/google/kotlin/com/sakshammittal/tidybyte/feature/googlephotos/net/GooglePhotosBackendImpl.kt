package com.sakshammittal.tidybyte.feature.googlephotos.net

import android.accounts.Account
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.sakshammittal.tidybyte.feature.googlephotos.AuthStep
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.DRIVE_FILE_SCOPE
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.PICKER_SCOPE
import com.sakshammittal.tidybyte.feature.googlephotos.api.PickerSession
import com.sakshammittal.tidybyte.feature.googlephotos.api.QUOTA_URL
import com.sakshammittal.tidybyte.feature.googlephotos.api.StorageQuota
import com.sakshammittal.tidybyte.feature.googlephotos.api.listAllItems
import com.sakshammittal.tidybyte.feature.googlephotos.api.mediaItemsUrl
import com.sakshammittal.tidybyte.feature.googlephotos.api.originalUrl
import com.sakshammittal.tidybyte.feature.googlephotos.api.parseQuota
import com.sakshammittal.tidybyte.feature.googlephotos.api.parseSession
import com.sakshammittal.tidybyte.feature.googlephotos.api.previewUrl
import com.sakshammittal.tidybyte.feature.googlephotos.api.sessionUrl
import com.sakshammittal.tidybyte.feature.googlephotos.api.sessionsUrl
import com.sakshammittal.tidybyte.feature.googlephotos.api.thumbnailUrl
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * The `google` backend. The access token and the account live in memory only; no refresh token is stored (DROP-11).
 * Every request runs on the IO dispatcher. [HttpTransport] does the HTTP.
 */
internal class GooglePhotosBackendImpl(private val context: Context) : GooglePhotosBackend {
    private val scopes = listOf(Scope(PICKER_SCOPE), Scope(DRIVE_FILE_SCOPE))

    @Volatile private var token: String? = null
    @Volatile private var account: Account? = null

    override suspend fun authorize(): AuthStep {
        val request = AuthorizationRequest.builder().setRequestedScopes(scopes).build()
        val result = Identity.getAuthorizationClient(context).authorize(request).awaitTask()
        if (result.hasResolution()) {
            val pending = result.pendingIntent ?: throw GooglePhotosError.Failed("The consent sheet is missing.")
            return AuthStep.NeedsConsent(pending.intentSender)
        }
        accept(result)
        return AuthStep.SignedIn
    }

    override suspend fun completeAuthorize(result: Intent?) {
        if (result == null) throw GooglePhotosError.ConsentCancelled
        val authorized = try {
            Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result)
        } catch (e: ApiException) {
            throw e.toGooglePhotosError()
        }
        accept(authorized)
    }

    /** With no account (signed out already, or Google sent none) there is nothing to revoke: it only forgets the token. */
    override suspend fun signOut() {
        val who = account ?: run {
            token = null
            return
        }
        val request = RevokeAccessRequest.builder().setScopes(scopes).setAccount(who).build()
        try {
            Identity.getAuthorizationClient(context).revokeAccess(request).awaitTask()
        } catch (e: ApiException) {
            throw e.toGooglePhotosError()
        }
        token = null
        account = null
    }

    override suspend fun createSession(): PickerSession {
        val session = parseSession(send("POST", sessionsUrl(), body = "{}"))
        if (session.pickerUri.isEmpty()) throw GooglePhotosError.NoPickerLink
        return session
    }

    override suspend fun session(id: String): PickerSession = parseSession(send("GET", sessionUrl(id)))

    override suspend fun deleteSession(id: String) {
        send("DELETE", sessionUrl(id))
    }

    override fun openPicker(url: String) {
        CustomTabsIntent.Builder().build().apply { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            .launchUrl(context, Uri.parse(url))
    }

    override suspend fun listItems(sessionId: String): List<CloudItem> =
        listAllItems { token -> send("GET", mediaItemsUrl(sessionId, token)) }

    override suspend fun preview(item: CloudItem): ByteArray = bytes("GET", previewUrl(item))

    override suspend fun thumbnail(item: CloudItem): ByteArray = bytes("GET", thumbnailUrl(item))

    override suspend fun fileSize(item: CloudItem): Long? {
        val length = withContext(Dispatchers.IO) { HttpTransport.send("HEAD", originalUrl(item), requireToken()) }.contentLength
        return length.takeIf { it > 0 }
    }

    override suspend fun quota(): StorageQuota = parseQuota(send("GET", QUOTA_URL))

    private fun accept(result: AuthorizationResult) {
        token = result.accessToken ?: throw GooglePhotosError.Failed("Google sent no access token.")
        account = result.accountFromResult()
    }

    /** `toGoogleSignInAccount` is deprecated, and the only public way to get the account the grant belongs to. */
    @Suppress("DEPRECATION")
    private fun AuthorizationResult.accountFromResult(): Account? = toGoogleSignInAccount()?.account

    private fun requireToken(): String = token ?: throw GooglePhotosError.SignedOut

    private suspend fun send(method: String, url: String, body: String? = null): String =
        withContext(Dispatchers.IO) { HttpTransport.send(method, url, requireToken(), body).body.decodeToString() }

    private suspend fun bytes(method: String, url: String): ByteArray =
        withContext(Dispatchers.IO) { HttpTransport.send(method, url, requireToken()).body }
}

/** A user who closes the consent sheet gets `CANCELED`, which is a silent cancel, not a failure. */
internal fun ApiException.toGooglePhotosError(): GooglePhotosError = when (statusCode) {
    CommonStatusCodes.NETWORK_ERROR -> GooglePhotosError.NoNetwork
    CommonStatusCodes.CANCELED -> GooglePhotosError.ConsentCancelled
    else -> GooglePhotosError.Failed(message ?: "Google sign-in failed.")
}

/** Bridges a Play services [Task] to a coroutine: success resumes, failure throws its exception. */
private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { if (cont.isActive) cont.resume(it) }
    addOnFailureListener { error ->
        if (cont.isActive) {
            val mapped = (error as? ApiException)?.toGooglePhotosError() ?: GooglePhotosError.Failed(error.message ?: "Google sign-in failed.")
            cont.resumeWith(Result.failure(mapped))
        }
    }
    addOnCanceledListener { if (cont.isActive) cont.cancel() }
}
