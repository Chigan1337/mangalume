package com.mangalume.reader

import android.app.Application
import coil3.SingletonImageLoader

class MangaLumeApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Register the shared image loader as the Coil singleton as early as possible.
        SingletonImageLoader.setSafe { container.imageLoader }
    }
}
