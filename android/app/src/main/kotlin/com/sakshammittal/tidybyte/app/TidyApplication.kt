package com.sakshammittal.tidybyte.app

import android.app.Application
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader

class TidyApplication : Application() {
    /** Workers reach it through `applicationContext as TidyApplication`. */
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        (container.thumbnails as? LruThumbnailLoader)?.onTrimMemory(level)
    }
}
