package com.sakshammittal.tidybyte.fakes

import android.content.Intent
import com.sakshammittal.tidybyte.feature.googlephotos.AuthStep
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.PickerSession
import com.sakshammittal.tidybyte.feature.googlephotos.api.StorageQuota

/**
 * A scripted Google Photos backend. Each hook is a var so a test sets the behaviour it needs. [pickedAfterPolls] is the
 * poll number that first reports `mediaItemsSet`. Calls are recorded in [deleted], [opened] and [authorizeCalls].
 */
class FakeGooglePhotosBackend : GooglePhotosBackend {
    var authStep: AuthStep = AuthStep.SignedIn
    var authorizeCalls = 0
    var completeFails: GooglePhotosError? = null
    var signOutFails: Throwable? = null
    var signedOut = false

    var session = PickerSession("s-1", "https://photos.google.com/picker/s-1", 3_000L, 1_800_000L, false)
    var pickedAfterPolls = 1
    var polls = 0
    var createFails: Throwable? = null
    val deleted = mutableListOf<String>()
    val opened = mutableListOf<String>()

    var items: List<CloudItem> = emptyList()
    var listFails: Throwable? = null
    var preview: (CloudItem) -> ByteArray = { ByteArray(0) }
    var thumbnailBytes: ByteArray = ByteArray(0)
    var size: (CloudItem) -> Long? = { null }
    var quotaResult: () -> StorageQuota = { StorageQuota(15_000_000_000L, 9_000_000_000L, 3_000_000_000L, 500_000_000L) }
    var quotaFails: Throwable? = null

    override suspend fun authorize(): AuthStep {
        authorizeCalls++
        return authStep
    }

    override suspend fun completeAuthorize(result: Intent?) {
        completeFails?.let { throw it }
        if (result == null) throw GooglePhotosError.ConsentCancelled
        authStep = AuthStep.SignedIn
    }

    override suspend fun signOut() {
        signOutFails?.let { throw it }
        signedOut = true
    }

    override suspend fun createSession(): PickerSession {
        createFails?.let { throw it }
        polls = 0
        return session
    }

    override suspend fun session(id: String): PickerSession {
        polls++
        return session.copy(id = id, mediaItemsSet = polls >= pickedAfterPolls)
    }

    override suspend fun deleteSession(id: String) {
        deleted += id
    }

    override fun openPicker(url: String) {
        opened += url
    }

    override suspend fun listItems(sessionId: String): List<CloudItem> {
        listFails?.let { throw it }
        return items
    }

    override suspend fun preview(item: CloudItem): ByteArray = preview.invoke(item)

    override suspend fun thumbnail(item: CloudItem): ByteArray = thumbnailBytes

    override suspend fun fileSize(item: CloudItem): Long? = size(item)

    override suspend fun quota(): StorageQuota {
        quotaFails?.let { throw it }
        return quotaResult()
    }
}
