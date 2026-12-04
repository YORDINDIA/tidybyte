package com.sakshammittal.tidybyte.app

import android.app.Application

class TidyApplication : Application() {
    /** Workers reach it through `applicationContext as TidyApplication`. */
    val container: AppContainer by lazy { AppContainer(this) }
}
