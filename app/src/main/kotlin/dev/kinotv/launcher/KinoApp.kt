package dev.kinotv.launcher

import android.app.Application
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.ui.Theme

class KinoApp : Application() {
    val imageCache: ImageCache = ImageCache()

    override fun onCreate() {
        super.onCreate()
        Theme.init(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        imageCache.onTrimMemory(level)
    }
}
