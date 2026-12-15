package com.sakshammittal.tidybyte.feature.googlephotos

import com.sakshammittal.tidybyte.fakes.FakeGooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.PickerSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Virtual time: the poll interval, the timeout, and the session delete on every way out (PRD §8 steps 3-4). */
@OptIn(ExperimentalCoroutinesApi::class)
class GooglePhotosPollTest {
    private val backend = FakeGooglePhotosBackend()

    private fun session(timeoutMs: Long = 1_800_000L) = PickerSession("s-1", "https://picker", 3_000L, timeoutMs, false)

    @Test
    fun pollsEveryIntervalUntilItemsAreSetAndKeepsTheSession() = runTest {
        backend.pickedAfterPolls = 3
        GooglePhotosPicker(backend).awaitPick(session())
        assertEquals(9_000L, testScheduler.currentTime)
        assertEquals(3, backend.polls)
        assertTrue("A pick keeps the session until the items are listed", backend.deleted.isEmpty())
    }

    @Test
    fun aTimeoutDeletesTheSessionAndThrowsPickerTimeout() = runTest {
        backend.pickedAfterPolls = Int.MAX_VALUE
        val error = runCatching { GooglePhotosPicker(backend).awaitPick(session(timeoutMs = 10_000L)) }.exceptionOrNull()
        assertEquals(GooglePhotosError.PickerTimeout, error)
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals(listOf("s-1"), backend.deleted)
    }

    @Test
    fun aCancelDeletesTheSession() = runTest {
        backend.pickedAfterPolls = Int.MAX_VALUE
        val job = launch { GooglePhotosPicker(backend).awaitPick(session()) }
        advanceTimeBy(7_000L)
        job.cancel()
        advanceUntilIdle()
        assertEquals(listOf("s-1"), backend.deleted)
    }

    @Test
    fun aFailedPollDeletesTheSessionAndRethrows() = runTest {
        val failing = object : GooglePhotosBackend by backend {
            override suspend fun session(id: String): PickerSession = throw GooglePhotosError.NoNetwork
        }
        val error = runCatching { GooglePhotosPicker(failing).awaitPick(session()) }.exceptionOrNull()
        assertEquals(GooglePhotosError.NoNetwork, error)
        assertEquals(listOf("s-1"), backend.deleted)
    }
}
