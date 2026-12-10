package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.sakshammittal.tidybyte.BuildConfig
import com.sakshammittal.tidybyte.feature.googlephotos.net.GooglePhotosBackendImpl

/**
 * The Google Photos backend, or null when the build has no OAuth client ID or Play services is not usable. A null
 * backend hides the source (PRD §8 Gate).
 */
fun createGooglePhotosBackend(context: Context): GooglePhotosBackend? {
    if (BuildConfig.GOOGLE_OAUTH_CLIENT_ID.isBlank()) return null
    if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) return null
    return GooglePhotosBackendImpl(context.applicationContext)
}
