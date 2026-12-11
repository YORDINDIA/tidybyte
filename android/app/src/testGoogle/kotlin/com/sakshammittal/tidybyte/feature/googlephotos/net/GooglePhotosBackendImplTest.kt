package com.sakshammittal.tidybyte.feature.googlephotos.net

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [30])
class GooglePhotosBackendImplTest {
    /** Another screen signed out first, or Google sent no account: sign-out must not fail for good. */
    @Test
    fun signOutWithNoAccountSucceeds() {
        val backend = GooglePhotosBackendImpl(ApplicationProvider.getApplicationContext<Context>())
        runBlocking {
            backend.signOut()
            backend.signOut()
        }
    }

    /** Closing the consent sheet is a silent cancel, not the generic failure banner. */
    @Test
    fun aCancelledSheetIsAConsentCancel() {
        assertEquals(GooglePhotosError.ConsentCancelled, ApiException(Status(CommonStatusCodes.CANCELED)).toGooglePhotosError())
        assertEquals(GooglePhotosError.NoNetwork, ApiException(Status(CommonStatusCodes.NETWORK_ERROR)).toGooglePhotosError())
        assertTrue(ApiException(Status(CommonStatusCodes.INTERNAL_ERROR)).toGooglePhotosError() is GooglePhotosError.Failed)
    }
}
