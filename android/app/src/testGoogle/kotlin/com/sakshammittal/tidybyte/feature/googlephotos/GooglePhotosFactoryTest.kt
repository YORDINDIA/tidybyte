package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The google build hides the source when Play services is not usable. Robolectric has no Play services, so the
 * factory returns null here. The positive path (a client ID and Play services) needs a device: see the manual QA script.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [30])
class GooglePhotosFactoryTest {
    @Test
    fun theGoogleBuildWithoutPlayServicesHasNoBackend() {
        assertNull(createGooglePhotosBackend(ApplicationProvider.getApplicationContext<Context>()))
    }
}
