package com.sakshammittal.tidybyte.app

import android.app.Application
import androidx.work.Configuration
import com.sakshammittal.tidybyte.core.media.consent.ConsentLauncher
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader

// The manifest removes WorkManager's startup initializer: WorkManager starts on demand from this provider.
class TidyApplication : Application(), Configuration.Provider {
    // Android requires registration during onCreate, before the database is ready.
    internal val consent = ConsentLauncher()
    private val dependencies = lazy { AppContainer(this, consent) }
    val container: AppContainer by dependencies

    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (dependencies.isInitialized()) (container.thumbnails as? LruThumbnailLoader)?.onTrimMemory(level)
    }
}
