package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Context

/** The `standard` build has no network code, so it has no Google Photos source (SAFE-12). */
fun createGooglePhotosBackend(context: Context): GooglePhotosBackend? = null
