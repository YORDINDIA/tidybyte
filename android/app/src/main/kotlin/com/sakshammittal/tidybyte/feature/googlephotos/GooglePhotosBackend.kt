package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Intent
import android.content.IntentSender
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.PickerSession
import com.sakshammittal.tidybyte.feature.googlephotos.api.StorageQuota

/**
 * The network side of Google Photos. Only the `google` flavor implements it (`src/google`). `standard` returns null
 * from [createGooglePhotosBackend], so no screen offers the source. Throws [com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError].
 */
interface GooglePhotosBackend {
    /**
     * Authorizes the picker and Drive scopes. Returns [AuthStep.SignedIn] when the grant exists. Otherwise returns
     * [AuthStep.NeedsConsent]: the caller launches the sheet and passes its result to [completeAuthorize].
     */
    suspend fun authorize(): AuthStep

    /** Reads the token from the consent sheet's result. Throws `ConsentCancelled` when the user declined. */
    suspend fun completeAuthorize(result: Intent?)

    /** Revokes the grant and forgets the token. Throws when Google refuses, and the account stays signed in. */
    suspend fun signOut()

    suspend fun createSession(): PickerSession

    suspend fun session(id: String): PickerSession

    /** Ends the picker session. Errors are ignored by the caller. */
    suspend fun deleteSession(id: String)

    /** Opens the picker link in a Custom Tab. */
    fun openPicker(url: String)

    suspend fun listItems(sessionId: String): List<CloudItem>

    /** The bytes of the 512 px preview. */
    suspend fun preview(item: CloudItem): ByteArray

    /** The bytes of the 160 px thumbnail. */
    suspend fun thumbnail(item: CloudItem): ByteArray

    /** The size of the original from a HEAD request. Null when Google sends no length. */
    suspend fun fileSize(item: CloudItem): Long?

    suspend fun quota(): StorageQuota
}

sealed interface AuthStep {
    data object SignedIn : AuthStep

    /** Launch [sender] with `startIntentSenderForResult`, then call `completeAuthorize` with the result intent. */
    class NeedsConsent(val sender: IntentSender) : AuthStep
}
