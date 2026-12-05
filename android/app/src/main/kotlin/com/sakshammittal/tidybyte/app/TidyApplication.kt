package com.sakshammittal.tidybyte.app

import android.annotation.SuppressLint
import android.app.Application
import androidx.work.Configuration
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader

// The manifest keeps the androidx.startup initializer, so a device starts WorkManager with the same default
// Configuration and never reads this provider. Only Robolectric, where startup does not run, uses it.
@SuppressLint("RemoveWorkManagerInitializer")
class TidyApplication : Application(), Configuration.Provider {
    /** Workers reach it through `applicationContext as TidyApplication`. */
    val container: AppContainer by lazy { AppContainer(this) }

    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        (container.thumbnails as? LruThumbnailLoader)?.onTrimMemory(level)
    }
}
