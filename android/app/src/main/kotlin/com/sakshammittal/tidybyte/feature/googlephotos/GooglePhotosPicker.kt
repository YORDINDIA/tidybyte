package com.sakshammittal.tidybyte.feature.googlephotos

import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.PickerSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Waits for the user to pick items in the Custom Tab. It polls the session every [PickerSession.pollIntervalMs] until
 * Google sets `mediaItemsSet`. A timeout, a failed poll or a cancel deletes the session, so nothing stays open on
 * Google's side (PRD §8 step 4). Virtual time in tests: `delay` and `withTimeout` follow the test scheduler.
 */
class GooglePhotosPicker(private val backend: GooglePhotosBackend) {
    /** Returns when items are picked. Throws `PickerTimeout` after [PickerSession.timeoutMs]. */
    suspend fun awaitPick(session: PickerSession) {
        try {
            withTimeout(session.timeoutMs) {
                do {
                    delay(session.pollIntervalMs)
                } while (!backend.session(session.id).mediaItemsSet)
            }
        } catch (e: TimeoutCancellationException) {
            closeSession(session.id)
            throw GooglePhotosError.PickerTimeout
        } catch (e: CancellationException) {
            closeSession(session.id)
            throw e
        } catch (e: Exception) {
            closeSession(session.id)
            throw e
        }
    }

    /** Ends the session. A failed delete is ignored: the session expires on Google's side. */
    suspend fun closeSession(id: String) {
        withContext(NonCancellable) { runCatching { backend.deleteSession(id) } }
    }
}
