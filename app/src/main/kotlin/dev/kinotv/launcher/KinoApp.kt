package dev.kinotv.launcher

import android.app.Application
import dev.kinotv.launcher.storage.ImageCache

class KinoApp : Application() {
    val imageCache: ImageCache = ImageCache()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        imageCache.onTrimMemory(level)
    }
}
