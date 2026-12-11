package com.sakshammittal.tidybyte.app

import android.app.Application
import androidx.work.Configuration
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader

// The manifest removes WorkManager's startup initializer: WorkManager starts on demand from this provider.
class TidyApplication : Application(), Configuration.Provider {
    /** Workers reach it through `applicationContext as TidyApplication`. */
    val container: AppContainer by lazy { AppContainer(this) }

    override val workManagerConfiguration: Configuration get() = Configuration.Builder().build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        (container.thumbnails as? LruThumbnailLoader)?.onTrimMemory(level)
    }
}
