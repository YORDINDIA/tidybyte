package com.sakshammittal.tidybyte.feature.googlephotos

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeGooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.api.CloudItem
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.StorageQuota
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [30])
@OptIn(ExperimentalCoroutinesApi::class)
class GooglePhotosViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(backend: GooglePhotosBackend) =
        GooglePhotosViewModel(backend, FakeAnalysisEngine(), flowOf(AppSettings()), cpu = dispatcher)

    private fun consentStep(): AuthStep.NeedsConsent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return AuthStep.NeedsConsent(PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE).intentSender)
    }

    private val photo = CloudItem("a", false, null, "IMG.jpg", "image/jpeg", 64, 64, "https://lh3/a")

    @Test
    fun aQuotaCallThatStill401sAfterOneReauthorizeEndsTheSession() = runTest(dispatcher) {
        val fake = FakeGooglePhotosBackend().apply { quotaFails = GooglePhotosError.Unauthorized }
        val vm = viewModel(fake)
        vm.signIn()
        advanceUntilIdle()
        assertEquals("One sign-in, then one re-authorize", 2, fake.authorizeCalls)
        assertFalse(vm.state.value.signedIn)
        assertEquals(GooglePhotosNotice.SessionEnded, vm.state.value.notice)
    }

    @Test
    fun aQuotaCallThat401sOnceIsRetriedWithAFreshToken() = runTest(dispatcher) {
        val fake = FakeGooglePhotosBackend()
        val backend = object : GooglePhotosBackend by fake {
            var calls = 0

            override suspend fun quota(): StorageQuota {
                if (calls++ == 0) throw GooglePhotosError.Unauthorized
                return fake.quota()
            }
        }
        val vm = viewModel(backend)
        vm.signIn()
        advanceUntilIdle()
        assertEquals(2, fake.authorizeCalls)
        assertTrue(vm.state.value.signedIn)
        assertEquals(15_000_000_000L, vm.state.value.quota?.limit)
    }

    /** Select Extras keeps the best copy that is still shown. iOS dropped the first copy even when it was hidden. */
    @Test
    fun extrasKeepTheBestShownCopy() {
        val groups = listOf(CloudGroup(listOf("a", "b", "c")))
        assertEquals(listOf("b", "c"), extraIds(groups, hidden = emptySet()))
        assertEquals(listOf("c"), extraIds(groups, hidden = setOf("a")))
    }

    /** A screen recreated after a rotation must not launch the consent sheet a second time. */
    @Test
    fun aLaunchedConsentSheetIsNotLaunchedAgain() = runTest(dispatcher) {
        val fake = FakeGooglePhotosBackend().apply { authStep = consentStep() }
        val vm = viewModel(fake)
        vm.signIn()
        advanceUntilIdle()
        assertNotNull(vm.state.value.consent)
        vm.consentLaunched()
        assertNull(vm.state.value.consent)
    }

    /** Sign-out drops a quota load in flight. When the revoke then fails, the quota offers Try again, not a stuck label. */
    @Test
    fun aFailedSignOutDuringAQuotaLoadLeavesNoEndlessLoading() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        val fake = FakeGooglePhotosBackend().apply { signOutFails = GooglePhotosError.NoNetwork }
        val backend = object : GooglePhotosBackend by fake {
            override suspend fun quota(): StorageQuota {
                release.await()
                return fake.quota()
            }
        }
        val vm = viewModel(backend)
        vm.signIn()
        advanceUntilIdle()
        assertTrue(vm.state.value.quotaLoading)

        vm.signOut()
        release.complete(Unit)
        advanceUntilIdle()

        assertTrue(vm.state.value.signedIn)
        assertEquals(GooglePhotosNotice.SignOutFailed, vm.state.value.notice)
        assertFalse(vm.state.value.quotaLoading)
        assertTrue(vm.state.value.quotaFailed)
    }

    /** A lost session (a quota 401 that needs consent) retires the running pick, so its result never lands. */
    @Test
    fun aLostSessionRetiresTheRunningPick() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        val fake = FakeGooglePhotosBackend().apply { items = listOf(photo) }
        val backend = object : GooglePhotosBackend by fake {
            override suspend fun preview(item: CloudItem): ByteArray {
                release.await()
                return ByteArray(0)
            }
        }
        val vm = viewModel(backend)
        vm.signIn()
        advanceUntilIdle()
        vm.pickAndScan()
        advanceUntilIdle()
        assertTrue(vm.state.value.phase is GooglePhotosPhase.Scanning)

        fake.authStep = consentStep()
        fake.quotaFails = GooglePhotosError.Unauthorized
        vm.loadQuota()
        advanceUntilIdle()
        assertFalse(vm.state.value.signedIn)

        release.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.value.result)
        assertEquals(GooglePhotosPhase.Idle, vm.state.value.phase)
        assertEquals(GooglePhotosNotice.SessionEnded, vm.state.value.notice)
    }

    @Test
    fun aPickThatTimesOutDeletesTheSessionOnce() = runTest(dispatcher) {
        val fake = FakeGooglePhotosBackend().apply {
            session = session.copy(timeoutMs = 10_000L)
            pickedAfterPolls = Int.MAX_VALUE
        }
        val vm = viewModel(fake)
        vm.signIn()
        advanceUntilIdle()
        vm.pickAndScan()
        advanceUntilIdle()
        assertEquals(GooglePhotosNotice.PickerTimeout, vm.state.value.notice)
        assertEquals(listOf("s-1"), fake.deleted)
    }

    @Test
    fun aFinishedPickDeletesTheSessionOnce() = runTest(dispatcher) {
        val fake = FakeGooglePhotosBackend()
        val vm = viewModel(fake)
        vm.signIn()
        advanceUntilIdle()
        vm.pickAndScan()
        advanceUntilIdle()
        assertNotNull(vm.state.value.result)
        assertEquals(listOf("s-1"), fake.deleted)
    }
}
