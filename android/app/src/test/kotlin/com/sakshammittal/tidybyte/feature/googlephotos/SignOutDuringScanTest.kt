package com.sakshammittal.tidybyte.feature.googlephotos

import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeGooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Sign-out during a scan: the scan's late result must not land on the screen (the iOS `sessionGeneration` guard).
 * The preview hook holds the scan open until the test releases it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [30])
@OptIn(ExperimentalCoroutinesApi::class)
class SignOutDuringScanTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun aLateScanResultAfterSignOutNeverLands() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        val fake = FakeGooglePhotosBackend().apply {
            items = listOf(CloudItem("a", false, null, "IMG.jpg", "image/jpeg", 64, 64, "https://lh3/a"))
        }
        val backend = object : GooglePhotosBackend by fake {
            override suspend fun preview(item: CloudItem): ByteArray {
                release.await()
                return ByteArray(0)
            }
        }
        val vm = GooglePhotosViewModel(backend, FakeAnalysisEngine(), flowOf(AppSettings()), cpu = dispatcher)
        vm.signIn()
        advanceUntilIdle()
        vm.pickAndScan()
        advanceUntilIdle()
        assertTrue("The scan is in progress", vm.state.value.phase is GooglePhotosPhase.Scanning)

        vm.signOut()
        release.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.state.value.result)
        assertFalse(vm.state.value.signedIn)
        assertEquals(GooglePhotosPhase.Idle, vm.state.value.phase)
        assertTrue(fake.signedOut)
    }
}
