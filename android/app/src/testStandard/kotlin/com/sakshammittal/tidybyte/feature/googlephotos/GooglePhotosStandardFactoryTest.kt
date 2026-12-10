package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** SAFE-12: the standard build has no Google Photos backend, so the switch and the screen never exist. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [30])
class GooglePhotosStandardFactoryTest {
    @Test
    fun theStandardBuildHasNoBackend() {
        assertNull(createGooglePhotosBackend(ApplicationProvider.getApplicationContext<Context>()))
    }
}
