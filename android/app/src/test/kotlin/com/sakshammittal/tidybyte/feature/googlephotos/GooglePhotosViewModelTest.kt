package com.sakshammittal.tidybyte.feature.googlephotos

import androidx.lifecycle.SavedStateHandle
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.fakes.FakeAnalysisEngine
import com.sakshammittal.tidybyte.fakes.FakeGooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.StorageQuota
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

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
        GooglePhotosViewModel(SavedStateHandle(), backend, FakeAnalysisEngine(), flowOf(AppSettings()))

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
        val groups = listOf(CloudGroup("g", listOf("a", "b", "c"), isExactDuplicate = true))
        assertEquals(listOf("b", "c"), extraIds(groups, hidden = emptySet()))
        assertEquals(listOf("c"), extraIds(groups, hidden = setOf("a")))
    }

    @Test
    fun aSelectionSurvivesInTheSavedState() = runTest(dispatcher) {
        val saved = SavedStateHandle()
        val vm = GooglePhotosViewModel(saved, FakeGooglePhotosBackend(), FakeAnalysisEngine(), flowOf(AppSettings()))
        vm.toggle("a")
        assertEquals(setOf("a"), vm.state.value.selected)
        val restored = GooglePhotosViewModel(saved, FakeGooglePhotosBackend(), FakeAnalysisEngine(), flowOf(AppSettings()))
        assertEquals(setOf("a"), restored.state.value.selected)
    }
}
