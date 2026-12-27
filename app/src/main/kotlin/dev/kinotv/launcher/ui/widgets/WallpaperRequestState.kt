package dev.kinotv.launcher.ui.widgets

import java.util.concurrent.atomic.AtomicLong

/** Main-thread request state plus a worker-safe epoch used to discard stale wallpaper decodes. */
internal class WallpaperRequestState {
    private val generation = AtomicLong(0L)
    private var pendingKey: String = ""

    /** Returns a generation for work to start, or null when the displayed/pending key is current. */
    fun request(key: String, currentKey: String, hasCurrentBitmap: Boolean, forceImmediate: Boolean): Long? {
        if (key == currentKey && hasCurrentBitmap) {
            // A → B → A: selecting the visible A invalidates B even though A itself needs no load.
            if (pendingKey.isNotEmpty() && pendingKey != key) cancelPending()
            return null
        }
        if (key == pendingKey && !forceImmediate) return null
        val next = generation.incrementAndGet()
        pendingKey = key
        return next
    }

    fun cancelPending() {
        generation.incrementAndGet()
        pendingKey = ""
    }

    fun isCurrent(requestGeneration: Long): Boolean = generation.get() == requestGeneration

    fun complete(requestGeneration: Long) {
        if (isCurrent(requestGeneration)) pendingKey = ""
    }

    internal fun pendingKeyForTest(): String = pendingKey
}
