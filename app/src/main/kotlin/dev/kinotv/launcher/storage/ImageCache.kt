package dev.kinotv.launcher.storage

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import dev.kinotv.core.model.Item
import dev.kinotv.launcher.R
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared 2-thread bounded daemon pool for off-UI-thread wallpaper decoding, GlassPlate blur,
 * and PackageManager app banner/icon decoding (SPEC §2.1, REVIEW-M31).
 * Queue is strictly bounded (64) with discard-oldest backpressure and duplicate-key coalescing.
 */
object MediaWorkPool {
    const val MAX_QUEUE_SIZE = 64

    private val threadCounter = AtomicInteger(1)
    private val pendingTasks = AtomicInteger(0)
    private val inFlightKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private class TrackedTask(
        val key: String?,
        private val body: () -> Unit
    ) : Runnable {
        override fun run() {
            try {
                body()
            } finally {
                if (key != null) {
                    inFlightKeys.remove(key)
                }
                pendingTasks.decrementAndGet()
            }
        }

        fun onDiscarded() {
            if (key != null) {
                inFlightKeys.remove(key)
            }
            pendingTasks.decrementAndGet()
        }
    }

    private val queue = ArrayBlockingQueue<Runnable>(MAX_QUEUE_SIZE)

    private val executor: ThreadPoolExecutor = ThreadPoolExecutor(
        2,
        2,
        0L,
        TimeUnit.MILLISECONDS,
        queue,
        { r ->
            Thread(r, "kino-media-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        },
        { rejected, exec ->
            if (!exec.isShutdown) {
                val dropped = exec.queue.poll()
                if (dropped is TrackedTask) {
                    dropped.onDiscarded()
                }
                if (!exec.queue.offer(rejected) && rejected is TrackedTask) {
                    rejected.onDiscarded()
                }
            } else if (rejected is TrackedTask) {
                rejected.onDiscarded()
            }
        }
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Optional synchronous execution mode strictly for deterministic non-UI unit tests.
     * Production and Robolectric Activity flows execute asynchronously on the 2-thread pool.
     */
    @Volatile
    var runSynchronously: Boolean = false

    fun submit(task: () -> Unit) {
        submitInternal(key = null, task = task)
    }

    /**
     * Submits a deduplicated task: if an identical [key] is already queued or running, ignores the duplicate.
     */
    fun submitKeyed(key: String, task: () -> Unit): Boolean {
        if (runSynchronously) {
            task()
            return true
        }
        if (!inFlightKeys.add(key)) return false
        submitInternal(key = key, task = task)
        return true
    }

    private fun submitInternal(key: String?, task: () -> Unit) {
        if (runSynchronously) {
            if (key != null) inFlightKeys.remove(key)
            task()
            return
        }
        pendingTasks.incrementAndGet()
        executor.execute(TrackedTask(key, task))
    }

    fun queuedTaskCount(): Int = queue.size

    fun postMain(action: () -> Unit) {
        if (runSynchronously || Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    /**
     * Waits for queued background tasks to finish (used by test harnesses before capturing screenshots).
     */
    fun awaitIdle(timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (pendingTasks.get() > 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(5L)
            } catch (_: InterruptedException) {
                return false
            }
        }
        if (pendingTasks.get() > 0) return false
        val latch = CountDownLatch(1)
        executor.execute { latch.countDown() }
        return try {
            latch.await((deadline - System.currentTimeMillis()).coerceAtLeast(100L), TimeUnit.MILLISECONDS) &&
                ImageCache.awaitBuiltInTiles((deadline - System.currentTimeMillis()).coerceAtLeast(100L))
        } catch (_: InterruptedException) {
            false
        }
    }
}

data class LoadedTileIcon(
    val bitmap: Bitmap,
    val isBanner: Boolean,
    val edgeColor: Int?
) {
    val byteCount: Int get() = bitmap.allocationByteCount
}

/**
 * Bounded bitmap cache respecting explicit onTrimMemory thresholds (SPEC §2.1, fixes B2).
 * Distinguishes UI_HIDDEN (20) from RUNNING_CRITICAL (15) so normal hide never disables blur.
 * Never calls recycle() on bitmaps that might still be displayed on Canvas.
 */
class ImageCache(
    maxBytes: Int = DEFAULT_MAX_BYTES,
    iconMaxBytes: Int = DEFAULT_ICON_MAX_BYTES,
    builtInTileMaxBytes: Int = DEFAULT_BUILTIN_TILE_MAX_BYTES
) {
    data class CachedBitmap(val bitmap: Bitmap, val tones: FloatArray? = null)

    private val cache = object : LruCache<String, CachedBitmap>(maxBytes) {
        override fun sizeOf(key: String, value: CachedBitmap): Int =
            value.bitmap.allocationByteCount + (value.tones?.size ?: 0) * Float.SIZE_BYTES
    }

    private val iconCache = object : LruCache<String, LoadedTileIcon>(iconMaxBytes) {
        override fun sizeOf(key: String, value: LoadedTileIcon): Int = value.byteCount
    }

    private val builtInTileCache = object : LruCache<Int, Bitmap>(builtInTileMaxBytes) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
    }
    private val builtInLock = Any()
    private val builtInPending = HashMap<Int, MutableList<(Bitmap?) -> Unit>>()
    private var builtInGeneration = 0L

    private val dynamicCoverLock = Any()
    private val dynamicCoverCache = LinkedHashMap<String, Bitmap>(4, 0.75f, true)

    @Volatile
    var blurDisabledDueToMemory: Boolean = false
        private set

    fun get(key: String): Bitmap? = cache.get(key)?.bitmap

    fun getDynamicCover(key: String): Bitmap? = synchronized(dynamicCoverLock) {
        val bmp = dynamicCoverCache[key]
        if (bmp != null && bmp.isRecycled) {
            dynamicCoverCache.remove(key)
            null
        } else {
            bmp
        }
    }

    fun putDynamicCover(key: String, bitmap: Bitmap, keepKeys: Set<String> = emptySet()) {
        synchronized(dynamicCoverLock) {
            dynamicCoverCache[key] = bitmap
            while (dynamicCoverCache.size > MAX_DYNAMIC_COVER_SLOTS) {
                val victim = dynamicCoverCache.keys.firstOrNull { it != key && it !in keepKeys }
                    ?: dynamicCoverCache.keys.firstOrNull { it != key }
                    ?: break
                dynamicCoverCache.remove(victim)
            }
        }
    }

    fun retainDynamicCovers(keepKeys: Set<String>) {
        synchronized(dynamicCoverLock) {
            val iter = dynamicCoverCache.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key !in keepKeys || entry.value.isRecycled) {
                    iter.remove()
                }
            }
            trimDynamicCoversToLocked(MAX_DYNAMIC_COVER_SLOTS)
        }
    }

    fun evictAllDynamicCovers() {
        synchronized(dynamicCoverLock) {
            dynamicCoverCache.clear()
        }
    }

    private fun trimDynamicCoversTo(maxSlots: Int) {
        synchronized(dynamicCoverLock) {
            trimDynamicCoversToLocked(maxSlots)
        }
    }

    private fun trimDynamicCoversToLocked(maxSlots: Int) {
        val iter = dynamicCoverCache.entries.iterator()
        while (dynamicCoverCache.size > maxSlots && iter.hasNext()) {
            iter.next()
            iter.remove()
        }
    }

    internal fun dynamicCoverBitmapsForTest(): Set<Bitmap> = synchronized(dynamicCoverLock) {
        val out = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Bitmap, Boolean>())
        for (bmp in dynamicCoverCache.values) {
            if (!bmp.isRecycled) out.add(bmp)
        }
        out
    }

    fun put(key: String, bitmap: Bitmap) {
        if (bitmap.allocationByteCount > cache.maxSize() / 2) return
        cache.put(key, CachedBitmap(bitmap))
    }

    fun getBlurTones(key: String): FloatArray? = cache.get(key)?.tones

    fun getBlur(key: String): CachedBitmap? = cache.get(key)?.takeIf { it.tones?.size == BLUR_TONES_SIZE }

    fun putBlur(key: String, bitmap: Bitmap, tones: FloatArray) {
        if (tones.size != BLUR_TONES_SIZE) return
        if (bitmap.allocationByteCount + tones.size * Float.SIZE_BYTES > cache.maxSize() / 2) return
        cache.put(key, CachedBitmap(bitmap, tones))
    }

    fun getBuiltInTile(resId: Int): Bitmap? = builtInTileCache.get(resId)

    fun putBuiltInTile(resId: Int, bitmap: Bitmap) {
        if (bitmap.allocationByteCount > builtInTileCache.maxSize() / 4) return
        builtInTileCache.put(resId, bitmap)
    }

    fun builtInTileByteSize(): Int = builtInTileCache.size()

    internal fun requestBuiltInTile(resId: Int, decode: () -> Bitmap?, complete: (Bitmap?) -> Unit): Bitmap? {
        synchronized(builtInLock) {
            builtInTileCache.get(resId)?.takeUnless { it.isRecycled }?.let { return it }
            val existing = builtInPending[resId]
            if (existing != null) {
                existing.add(complete)
                return null
            }
            builtInPending[resId] = mutableListOf(complete)
            val generation = builtInGeneration
            if (MediaWorkPool.runSynchronously) {
                val bitmap = try { decode() } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }
                if (bitmap != null && generation == builtInGeneration) putBuiltInTile(resId, bitmap)
                builtInPending.remove(resId)
                return bitmap
            }
            val work = {
                val bitmap = try { decode() } catch (_: OutOfMemoryError) { null } catch (_: Exception) { null }
                val listeners = synchronized(builtInLock) {
                    if (bitmap != null && generation == builtInGeneration) putBuiltInTile(resId, bitmap)
                    builtInPending.remove(resId).orEmpty()
                }
                MediaWorkPool.postMain { listeners.forEach { it(bitmap) } }
            }
            builtInExecutor.execute(work)
            return null
        }
    }

    fun getIcon(key: String): LoadedTileIcon? = iconCache.get(key)

    fun putIcon(key: String, icon: LoadedTileIcon) {
        if (icon.byteCount > iconCache.maxSize() / 4) return
        iconCache.put(key, icon)
    }

    fun iconCount(): Int = iconCache.size()

    fun cacheByteSize(): Int = cache.size()

    /**
     * Evicts all cached icons/banners for a specific package (e.g. on PACKAGE_REPLACED / PACKAGE_REMOVED).
     */
    fun evictPackageIcons(packageName: String) {
        val prefix = "$packageName:"
        val keys = iconCache.snapshot().keys
        for (k in keys) {
            if (k.startsWith(prefix)) {
                iconCache.remove(k)
            }
        }
    }

    /**
     * Restores blur rendering when returning cleanly to foreground after prior memory pressure.
     */
    fun onReturnToForeground() {
        blurDisabledDueToMemory = false
    }

    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            synchronized(builtInLock) { builtInGeneration++ }
        }
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> {
                cache.trimToSize((cache.maxSize() * 3) / 4)
                trimDynamicCoversTo(MAX_DYNAMIC_COVER_SLOTS)
            }
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                cache.trimToSize(cache.maxSize() / 2)
                iconCache.trimToSize(iconCache.maxSize() / 2)
                builtInTileCache.trimToSize(builtInTileCache.maxSize() / 2)
                trimDynamicCoversTo(1)
                dev.kinotv.launcher.ui.widgets.HeroView.trimBlurScratch()
                dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer.trimScratch()
            }
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                blurDisabledDueToMemory = true
                cache.evictAll()
                iconCache.evictAll()
                builtInTileCache.evictAll()
                evictAllDynamicCovers()
                dev.kinotv.launcher.ui.widgets.HeroView.trimBlurScratch()
                dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer.trimScratch()
            }
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                // Normal backgrounding (level 20) is NOT critical memory pressure (fixes B2)
                cache.trimToSize(cache.maxSize() / 4)
                iconCache.trimToSize(iconCache.maxSize() / 2)
                builtInTileCache.trimToSize(builtInTileCache.maxSize() / 2)
                trimDynamicCoversTo(1)
                dev.kinotv.launcher.ui.widgets.HeroView.trimBlurScratch()
                dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer.trimScratch()
            }
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                cache.trimToSize(cache.maxSize() / 4)
                iconCache.trimToSize(iconCache.maxSize() / 2)
                builtInTileCache.trimToSize(builtInTileCache.maxSize() / 2)
                trimDynamicCoversTo(1)
                dev.kinotv.launcher.ui.widgets.HeroView.trimBlurScratch()
                dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer.trimScratch()
            }
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                cache.trimToSize(cache.maxSize() / 8)
                iconCache.trimToSize(iconCache.maxSize() / 4)
                builtInTileCache.trimToSize(builtInTileCache.maxSize() / 4)
                trimDynamicCoversTo(1)
                dev.kinotv.launcher.ui.widgets.HeroView.trimBlurScratch()
                dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer.trimScratch()
            }
            else -> {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
                    blurDisabledDueToMemory = true
                    cache.evictAll()
                    iconCache.evictAll()
                    builtInTileCache.evictAll()
                    evictAllDynamicCovers()
                    dev.kinotv.launcher.ui.widgets.HeroView.trimBlurScratch()
                    dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer.trimScratch()
                }
            }
        }
    }

    companion object {
        private const val BLUR_TONES_SIZE = 24 * 14
        const val MAX_DYNAMIC_COVER_SLOTS = 2
        private val builtInExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "kino-built-in-icons").apply { isDaemon = true }
        }
        internal fun awaitBuiltInTiles(timeoutMs: Long): Boolean {
            val latch = CountDownLatch(1)
            builtInExecutor.execute { latch.countDown() }
            return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        }
        const val MAX_HERO_WIDTH = 1920
        const val MAX_HERO_HEIGHT = 1080
        const val DEFAULT_MAX_BYTES = 16 * 1024 * 1024 // 16 MiB cap for wallpapers & blur
        const val DEFAULT_ICON_MAX_BYTES = 6 * 1024 * 1024 // 6 MiB cap for app banners/icons
        const val DEFAULT_BUILTIN_TILE_MAX_BYTES = 4 * 1024 * 1024 // 4 MiB cap for built-in RGB_565 tiles
    }
}

/**
 * Bounded async app banner & icon loader + built-in vector icon mapper (SPEC §2.1 & §4).
 * Never calls PackageManager synchronously on the main thread during UI binding.
 * Uses strictly versioned cache keys (no unversioned "latest" key overriding updated packages).
 */
class AppIconLoader(
    context: Context,
    private val imageCache: ImageCache,
    private val queryPackageManager: Boolean = true
) {
    private val appContext = context.applicationContext ?: context
    private val pm: PackageManager? = if (queryPackageManager) appContext.packageManager else null
    private val packageVersions = ConcurrentHashMap<String, Long>()

    fun invalidatePackage(packageName: String) {
        packageVersions.remove(packageName)
        imageCache.evictPackageIcons(packageName)
    }

    fun builtInIconRes(iconKey: String): Int? = when (iconKey) {
        "local:settings" -> R.drawable.ic_tile_settings
        "local:receiver", "app.airshow.tv" -> R.drawable.ic_tile_airplay
        "local:search" -> R.drawable.ic_tile_search
        "local:recovery" -> R.drawable.ic_tile_recovery
        "local:all_apps", "projectivy" -> R.drawable.ic_tile_launcher
        "folder" -> R.drawable.ic_tile_folder
        "silk", "local:browser", "com.amazon.cloud9" -> R.drawable.ic_tile_internet
        "store", "local:store", "com.amazon.venezia" -> R.drawable.ic_tile_store
        "netflix", "com.netflix.ninja" -> R.drawable.ic_tile_video
        "youtube", "com.amazon.firetv.youtube" -> R.drawable.ic_tile_stream
        "primevideo", "com.amazon.avod", "com.amazon.firebat", "com.amazon.avod.thirdpartyclient" -> R.drawable.ic_tile_primevideo
        "spotify", "com.spotify.tv.android" -> R.drawable.ic_tile_spotify
        "vlc", "org.videolan.vlc" -> R.drawable.ic_tile_vlc
        "photos" -> R.drawable.ic_tile_photos
        "lang" -> R.drawable.ic_tile_language
        "files" -> R.drawable.ic_tile_files
        "music", "local:yt_music", "com.google.android.apps.youtube.music", "com.amazon.firetv.youtube.music" -> R.drawable.ic_tile_music
        "net" -> R.drawable.ic_tile_network
        "games" -> R.drawable.ic_tile_games
        "dl" -> R.drawable.ic_tile_downloads
        "add" -> R.drawable.ic_tile_add
        "unavailable" -> R.drawable.ic_tile_unavailable
        "updating" -> R.drawable.ic_tile_updating
        else -> null
    }

    /** The launch target is authoritative, even when a catalog alias is stale. */
    fun artworkKey(item: Item): String? {
        val pkg = item.packageName ?: item.id.packageNameOrNull
        if (pkg != null && builtInIconRes(pkg) != null) return pkg
        if (item.id.isLocal) return item.id.raw
        if (item.id.isFolder) return "folder"
        val alias = item.iconKey
        if (pkg != null && alias in brandedAliases) return null
        return alias.takeIf { builtInIconRes(it) != null }
    }

    private val brandedAliases = setOf(
        "netflix", "youtube", "silk", "store", "primevideo", "spotify", "vlc",
        "com.netflix.ninja", "com.amazon.firetv.youtube", "com.amazon.cloud9", "com.amazon.venezia",
        "com.amazon.avod", "com.amazon.firebat", "com.amazon.avod.thirdpartyclient",
        "com.spotify.tv.android", "org.videolan.vlc",
        "com.google.android.apps.youtube.music", "com.amazon.firetv.youtube.music",
        "app.airshow.tv", "local:store", "local:browser", "local:receiver", "local:yt_music"
    )

    fun loadBuiltInDrawable(iconKey: String): Drawable? {
        val resId = builtInIconRes(iconKey) ?: return null
        if (resId in OPAQUE_RASTER_TILE_RES) {
            return imageCache.getBuiltInTile(resId)?.takeUnless { it.isRecycled }?.let { BitmapDrawable(appContext.resources, it) }
        }
        return try {
            appContext.getDrawable(resId)?.mutate()
        } catch (_: Exception) {
            null
        }
    }

    fun getOrLoadBuiltInAsync(iconKey: String, isStillValid: () -> Boolean, onLoaded: (Drawable?) -> Unit): Drawable? {
        val resId = builtInIconRes(iconKey) ?: return null
        if (resId !in OPAQUE_RASTER_TILE_RES) return loadBuiltInDrawable(iconKey)
        val bitmap = imageCache.requestBuiltInTile(resId, {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeResource(appContext.resources, resId, opts)?.apply { density = Bitmap.DENSITY_NONE }
        }) { decoded ->
            if (isStillValid()) onLoaded(decoded?.takeUnless { it.isRecycled }?.let { BitmapDrawable(appContext.resources, it) })
        }
        return bitmap?.let { BitmapDrawable(appContext.resources, it) }
    }

    internal fun isOpaqueRasterTileResForTest(resId: Int): Boolean = resId in OPAQUE_RASTER_TILE_RES

    /**
     * Looks up cached versioned app banner/icon synchronously (memory-only, zero PM calls).
     * Never checks an unversioned "latest" key; package updates invalidate via [invalidatePackage].
     */
    fun getOrLoadAsync(
        item: Item,
        targetW: Int,
        targetH: Int,
        isStillValid: () -> Boolean,
        onLoaded: (LoadedTileIcon?) -> Unit
    ): LoadedTileIcon? {
        if (artworkKey(item) != null) return null
        val pkg = item.packageName ?: return null
        if (!queryPackageManager || pm == null) return null

        val clampedW = targetW.coerceIn(64, MAX_BANNER_W)
        val clampedH = targetH.coerceIn(64, MAX_BANNER_H)
        val knownVersion = packageVersions[pkg]
        if (knownVersion != null) {
            val versionedKey = "$pkg:$knownVersion:${clampedW}x$clampedH"
            imageCache.getIcon(versionedKey)?.let { return it }
        }

        val workKey = "icon:$pkg:${clampedW}x$clampedH"
        MediaWorkPool.submitKeyed(workKey) {
            if (!isStillValid()) return@submitKeyed
            val loaded = decodeFromPackageManager(pkg, clampedW, clampedH)
            MediaWorkPool.postMain {
                if (isStillValid()) {
                    onLoaded(loaded)
                }
            }
        }
        return null
    }

    /**
     * Off-UI-thread helper for [dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer].
     * Checks memory cache first and falls back to synchronous PackageManager decoding only when allowed.
     */
    internal fun cachedOrLoadIconForHero(item: Item): LoadedTileIcon? {
        if (artworkKey(item) != null) return null
        val pkg = item.packageName ?: item.id.packageNameOrNull ?: return null
        val knownVersion = packageVersions[pkg]
        if (knownVersion != null) {
            val key = "$pkg:$knownVersion:${MAX_BANNER_W}x${MAX_BANNER_H}"
            imageCache.getIcon(key)?.let { return it }
        }
        if (!queryPackageManager || pm == null) return null
        return decodeFromPackageManager(pkg, MAX_BANNER_W, MAX_BANNER_H)
    }

    private fun decodeFromPackageManager(pkg: String, maxW: Int, maxH: Int): LoadedTileIcon? {
        val manager = pm ?: return null
        return try {
            val version = readVersionCode(manager, pkg)
            val prevVersion = packageVersions.put(pkg, version)
            if (prevVersion != null && prevVersion != version) {
                imageCache.evictPackageIcons(pkg)
            }
            val versionedKey = "$pkg:$version:${maxW}x$maxH"
            imageCache.getIcon(versionedKey)?.let { return it }

            var banner = try {
                manager.getApplicationBanner(pkg)
            } catch (_: Exception) {
                null
            }
            if (banner == null) {
                banner = try {
                    val lbIntent = manager.getLeanbackLaunchIntentForPackage(pkg)
                    lbIntent?.let { manager.resolveActivity(it, 0)?.activityInfo?.loadBanner(manager) }
                } catch (_: Exception) {
                    null
                }
            }
            val (drawable, isBanner) = if (banner != null) {
                banner to true
            } else {
                val icon = try {
                    manager.getApplicationIcon(pkg)
                } catch (_: Exception) {
                    null
                }
                icon to false
            }
            if (drawable == null) return null

            val bmp = rasterizeDrawable(
                drawable = drawable,
                maxW = if (isBanner) maxW else MAX_SQUARE_ICON,
                maxH = if (isBanner) maxH else MAX_SQUARE_ICON
            ) ?: return null

            val edgeColor = sampleEdgeColor(bmp)
            val result = LoadedTileIcon(bmp, isBanner, edgeColor)
            imageCache.putIcon(versionedKey, result)
            result
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun readVersionCode(manager: PackageManager, pkg: String): Long {
        return try {
            val info = manager.getPackageInfo(pkg, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
        } catch (_: Exception) {
            0L
        }
    }

    private fun rasterizeDrawable(drawable: Drawable, maxW: Int, maxH: Int): Bitmap? {
        if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            val src = drawable.bitmap
            if (src.width <= maxW && src.height <= maxH) {
                return src
            }
            val scale = minOf(maxW.toFloat() / src.width, maxH.toFloat() / src.height)
            val w = (src.width * scale).toInt().coerceAtLeast(1)
            val h = (src.height * scale).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(src, w, h, true)
        }
        val iw = drawable.intrinsicWidth.takeIf { it > 0 } ?: maxW
        val ih = drawable.intrinsicHeight.takeIf { it > 0 } ?: maxH
        val scale = minOf(1f, maxW.toFloat() / iw, maxH.toFloat() / ih)
        val w = (iw * scale).toInt().coerceIn(1, maxW)
        val h = (ih * scale).toInt().coerceIn(1, maxH)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        return bmp
    }

    private fun sampleEdgeColor(bmp: Bitmap): Int? {
        val w = bmp.width
        val h = bmp.height
        if (w < 4 || h < 4) return null
        val ix = (w * 0.15f).toInt().coerceIn(1, w - 2)
        val iy = (h * 0.15f).toInt().coerceIn(1, h - 2)
        val mx = w / 2
        val my = h / 2
        val samples = intArrayOf(
            bmp.getPixel(ix, iy),
            bmp.getPixel(w - 1 - ix, iy),
            bmp.getPixel(ix, h - 1 - iy),
            bmp.getPixel(w - 1 - ix, h - 1 - iy),
            bmp.getPixel(mx, iy / 2 + 1),
            bmp.getPixel(mx, h - 2 - iy / 2),
            bmp.getPixel(ix / 2 + 1, my),
            bmp.getPixel(w - 2 - ix / 2, my)
        )
        var r = 0
        var g = 0
        var b = 0
        var count = 0
        for (p in samples) {
            if (Color.alpha(p) >= 200) {
                r += Color.red(p)
                g += Color.green(p)
                b += Color.blue(p)
                count++
            }
        }
        return if (count >= 4) Color.rgb(r / count, g / count, b / count) else null
    }

    companion object {
        private const val MAX_BANNER_W = 320
        private const val MAX_BANNER_H = 192
        private const val MAX_SQUARE_ICON = 144

        internal val OPAQUE_RASTER_TILE_RES: Set<Int> = setOf(
            R.drawable.ic_tile_airplay,
            R.drawable.ic_tile_games,
            R.drawable.ic_tile_internet,
            R.drawable.ic_tile_music,
            R.drawable.ic_tile_photos,
            R.drawable.ic_tile_primevideo,
            R.drawable.ic_tile_search,
            R.drawable.ic_tile_settings,
            R.drawable.ic_tile_spotify,
            R.drawable.ic_tile_store,
            R.drawable.ic_tile_stream,
            R.drawable.ic_tile_video,
            R.drawable.ic_tile_vlc
        )
    }
}
