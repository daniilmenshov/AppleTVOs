package dev.kinotv.launcher.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import dev.kinotv.launcher.storage.CachedCoverEntry
import dev.kinotv.launcher.storage.CachedFeed
import dev.kinotv.launcher.storage.CoverAspect
import dev.kinotv.launcher.storage.CoverConfig
import dev.kinotv.launcher.storage.CoverConfigStorage
import dev.kinotv.launcher.storage.CoverDiskCache
import dev.kinotv.launcher.ui.HeroRequestKey
import dev.kinotv.launcher.ui.ResolvedDiskCover
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

enum class CoverProviderKind(val key: String) {
    NETFLIX_TMDB("tmdb"),
    YOUTUBE("youtube"),
    YOUTUBE_MUSIC("music");

    companion object {
        fun forAppKey(appKey: String): CoverProviderKind? = when (appKey) {
            "app:com.netflix.ninja" -> NETFLIX_TMDB
            "app:com.amazon.firetv.youtube" -> YOUTUBE
            "local:yt_music",
            "app:com.google.android.apps.youtube.music",
            "app:com.amazon.firetv.youtube.music" -> YOUTUBE_MUSIC
            else -> null
        }
    }
}

data class CoverSettingsSummary(
    val tmdbEnabled: Boolean = true,
    val youtubeEnabled: Boolean = true,
    val musicEnabled: Boolean = true,
    val hasTmdbKey: Boolean = false,
    val hasYoutubeKey: Boolean = false,
    val youtubeChannelCount: Int = 0,
    val cacheBytes: Long = 0L
) {
    val activeSourceCount: Int
        get() = listOf(
            tmdbEnabled && hasTmdbKey,
            youtubeEnabled && hasYoutubeKey,
            musicEnabled
        ).count { it }
}

/**
 * Single-flight HTTPS cover repository (M6.11b).
 * - Never executes blocking network I/O on MediaWorkPool; uses its own single-thread daemon executor.
 * - Coalesces rapid focus changes to a single latest-wins pending request (no stale queue buildup).
 * - Applies per-provider HTTP 429 cooldown backoff and drops late results after profile switches.
 * - Hydrates instant local reads from CoverDiskCache so UI rendering never blocks on network.
 */
class DynamicCoverRepository(
    private val configStorage: CoverConfigStorage,
    private val diskCache: CoverDiskCache,
    private val transport: CoverHttpTransport = HttpsCoverTransport(),
    private val mainHandler: Handler? = Handler(Looper.getMainLooper()),
    private val networkAllowed: () -> Boolean = { true },
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val todayIsoProvider: () -> String = ::currentUtcDateIso,
    private val onCoverUpdated: (HeroRequestKey) -> Unit = {},
    private val onRepositoryUpdated: () -> Unit = {}
) {
    private val tmdbProvider = TmdbNetflixProvider(transport, todayIsoProvider)
    private val youtubeProvider = YouTubeCoversProvider(transport)
    private val musicProvider = GlobalMusicCoversProvider(transport)

    private val netExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-cover-net").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }

    private data class CoverFetchRequest(
        val requestKey: HeroRequestKey,
        val provider: CoverProviderKind,
        val forceRefresh: Boolean,
        val epoch: Long,
        val cacheEpoch: Long
    )

    private val pendingLock = Any()
    private var pendingRequest: CoverFetchRequest? = null
    private var workerScheduled = false
    @Volatile private var closed = false
    private val requestEpoch = AtomicLong(0L)
    private val cacheEpoch = AtomicLong(0L)
    private var runningRequest: CoverFetchRequest? = null
    private var lastFocus: HeroRequestKey? = null
    private data class Freshness(val until: Long, val epoch: Long)
    private data class IndexedCover(val cover: ResolvedDiskCover, val epoch: Long)
    private val freshUntil = ConcurrentHashMap<String, Freshness>()

    @Volatile
    private var activeProfileId: String = "home"

    @Volatile
    private var config: CoverConfig = CoverConfig()

    init {
        netExecutor.execute {
            configStorage.ensureSampleTemplate()
            config = configStorage.load()
            diskCache.refreshImageBytes()
            notifyRepositoryUpdated()
        }
    }

    private fun notifyRepositoryUpdated() {
        if (mainHandler != null) mainHandler.post { if (!closed) onRepositoryUpdated() }
        else if (!closed) onRepositoryUpdated()
    }

    private val providerCooldownUntilMs = ConcurrentHashMap<CoverProviderKind, Long>()
    private val memoryIndex = ConcurrentHashMap<String, IndexedCover>()

    fun currentConfig(): CoverConfig = config

    fun summary(): CoverSettingsSummary {
        val cfg = config
        return CoverSettingsSummary(
            tmdbEnabled = cfg.tmdbEnabled,
            youtubeEnabled = cfg.youtubeEnabled,
            musicEnabled = cfg.musicEnabled,
            hasTmdbKey = cfg.tmdbApiKey.isNotBlank(),
            hasYoutubeKey = cfg.youtubeApiKey.isNotBlank(),
            youtubeChannelCount = cfg.youtubeChannels.size,
            cacheBytes = diskCache.totalImageBytes()
        )
    }

    fun cacheSizeBytes(): Long = diskCache.totalImageBytes()

    fun setActiveProfile(profileId: String) {
        if (activeProfileId != profileId) {
            activeProfileId = profileId
            requestEpoch.incrementAndGet()
            synchronized(pendingLock) {
                pendingRequest = null
                lastFocus = null
            }
        }
    }

    fun peekResolvedCover(
        profileId: String,
        appKey: String,
        locale: String,
        region: String
    ): ResolvedDiskCover? {
        val provider = CoverProviderKind.forAppKey(appKey) ?: return null
        val cfg = config
        if (!isProviderEnabled(cfg, provider)) return null

        val effectiveRegion = if (provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region.ifBlank { region }
        val feedKey = diskCache.feedFileName(provider.key, profileId, locale, effectiveRegion)
        return memoryIndex[feedKey]?.takeIf { it.epoch == cacheEpoch.get() }?.cover
    }

    fun invalidateMemoryForFile(fileNameOrPath: String) {
        val name = fileNameOrPath.substringAfterLast('/')
        val version = cacheEpoch.get()
        if (memoryIndex.values.none { it.epoch == version && it.cover.file.name == name }) return
        cacheEpoch.incrementAndGet()
        memoryIndex.entries.removeAll { it.value.cover.file.name == name }
        freshUntil.clear()
        try {
            netExecutor.execute {
                diskCache.deleteCorruptFile(name)
                notifyRepositoryUpdated()
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { }
    }

    fun requestForFocus(requestKey: HeroRequestKey, forceRefresh: Boolean = false) {
        val provider = CoverProviderKind.forAppKey(requestKey.appKey) ?: run {
            clearFocus()
            return
        }
        val cfg = config
        val region = if (provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region.ifBlank { requestKey.region }
        val feedKey = diskCache.feedFileName(provider.key, requestKey.profileId, requestKey.locale, region)
        synchronized(pendingLock) {
            if (closed) return
            if (lastFocus != requestKey) {
                lastFocus = requestKey
                requestEpoch.incrementAndGet()
            }
            val fresh = freshUntil[feedKey]
            if (!forceRefresh && fresh != null && fresh.epoch == cacheEpoch.get() && fresh.until > nowMsProvider()) return
            fun matchesCurrent(req: CoverFetchRequest?): Boolean = req != null && req.requestKey == requestKey &&
                req.epoch == requestEpoch.get() && req.cacheEpoch == cacheEpoch.get()
            if (!forceRefresh && (matchesCurrent(runningRequest) || matchesCurrent(pendingRequest))) return
            val req = CoverFetchRequest(requestKey, provider, forceRefresh, requestEpoch.get(), cacheEpoch.get())
            enqueueLatest(req)
        }
    }

    fun clearFocus() {
        synchronized(pendingLock) {
            if (lastFocus != null) {
                lastFocus = null
                requestEpoch.incrementAndGet()
                pendingRequest = null
            }
        }
    }

    fun forceRefreshAll(profileId: String, locale: String, complete: (Int) -> Unit = {}) {
        val version = cacheEpoch.get()
        try {
            netExecutor.execute {
                val cfg = config
                val targets = listOf(
                    "app:com.netflix.ninja" to CoverProviderKind.NETFLIX_TMDB,
                    "app:com.amazon.firetv.youtube" to CoverProviderKind.YOUTUBE,
                    "local:yt_music" to CoverProviderKind.YOUTUBE_MUSIC
                )
                val enabled = targets.filter { (_, provider) ->
                    isProviderEnabled(cfg, provider) && hasRequiredCredentials(cfg, provider)
                }
                val canRun = version == cacheEpoch.get() && networkAllowed()
                val count = if (canRun) enabled.size else 0
                val notify = { complete(count) }
                if (mainHandler != null) mainHandler.post { if (!closed) notify() } else if (!closed) notify()
                if (canRun) for ((appKey, provider) in enabled) {
                    providerCooldownUntilMs.remove(provider)
                    val key = HeroRequestKey(profileId, appKey, locale, cfg.region, 0L)
                    processRequest(CoverFetchRequest(key, provider, true, requestEpoch.get(), version))
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { complete(0) }
    }

    fun toggleSource(source: String) {
        cacheEpoch.incrementAndGet()
        memoryIndex.clear()
        freshUntil.clear()
        netExecutor.execute {
            val cur = config
            val updated = when (source) {
                "tmdb" -> cur.copy(tmdbEnabled = !cur.tmdbEnabled)
                "youtube" -> cur.copy(youtubeEnabled = !cur.youtubeEnabled)
                "music" -> cur.copy(musicEnabled = !cur.musicEnabled)
                else -> cur
            }
            config = updated
            configStorage.save(updated)
            notifyRepositoryUpdated()
        }
    }

    fun importDropInConfig(complete: (CoverConfigStorage.ImportResult?) -> Unit) {
        cacheEpoch.incrementAndGet()
        memoryIndex.clear()
        freshUntil.clear()
        netExecutor.execute {
            val res = runCatching { configStorage.importFromDropIn() }.getOrNull()
            if (res?.imported == true) {
                config = configStorage.load()
                providerCooldownUntilMs.clear()
            }
            val notify = { complete(res) }
            if (mainHandler != null) mainHandler.post { if (!closed) notify() } else if (!closed) notify()
            notifyRepositoryUpdated()
        }
    }

    fun clearCache(complete: (Boolean) -> Unit) {
        cacheEpoch.incrementAndGet()
        memoryIndex.clear()
        freshUntil.clear()
        netExecutor.execute {
            providerCooldownUntilMs.clear()
            val cleared = runCatching { diskCache.clearAll() }.getOrDefault(false)
            val notify = { complete(cleared) }
            if (mainHandler != null) mainHandler.post { if (!closed) notify() } else if (!closed) notify()
            notifyRepositoryUpdated()
        }
    }

    fun isProviderCoolingDown(provider: CoverProviderKind): Boolean =
        nowMsProvider() < (providerCooldownUntilMs[provider] ?: 0L)

    fun awaitIdleForTest(timeoutMs: Long = 5_000L): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        return try {
            netExecutor.execute { latch.countDown() }
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            false
        }
    }

    fun shutdown() {
        synchronized(pendingLock) {
            closed = true
            pendingRequest = null
        }
        netExecutor.shutdownNow()
    }

    private fun enqueueLatest(req: CoverFetchRequest) {
        val shouldSchedule: Boolean
        synchronized(pendingLock) {
            if (closed) return
            pendingRequest = req
            if (!workerScheduled) {
                workerScheduled = true
                shouldSchedule = true
            } else {
                shouldSchedule = false
            }
        }
        if (shouldSchedule) {
            try {
                netExecutor.execute(::drainPendingLoop)
            } catch (_: Throwable) {
                synchronized(pendingLock) { workerScheduled = false }
            }
        }
    }

    private fun drainPendingLoop() {
        while (true) {
            val req = synchronized(pendingLock) {
                val next = pendingRequest
                pendingRequest = null
                if (next == null || closed) {
                    workerScheduled = false
                    return
                }
                runningRequest = next
                next
            }
            try {
                processRequest(req)
            } finally {
                synchronized(pendingLock) { runningRequest = null }
            }
        }
    }

    private fun isCurrent(req: CoverFetchRequest): Boolean =
        !closed && req.cacheEpoch == cacheEpoch.get() && req.requestKey.profileId == activeProfileId &&
            (req.forceRefresh || req.epoch == requestEpoch.get())

    private fun processRequest(req: CoverFetchRequest) {
        if (!isCurrent(req)) return
        val cfg = config
        if (!isProviderEnabled(cfg, req.provider)) return
        val effectiveRegion = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region.ifBlank { req.requestKey.region }
        val feedKey = diskCache.feedFileName(req.provider.key, req.requestKey.profileId, req.requestKey.locale, effectiveRegion)
        val now = nowMsProvider()
        val ttlMs = cfg.refreshHours.coerceIn(CoverConfig.MIN_REFRESH_HOURS, CoverConfig.MAX_REFRESH_HOURS) * 3_600_000L
        var feed = diskCache.readFeed(feedKey)

        fun publish(cover: ResolvedDiskCover) {
            if (!isCurrent(req)) return
            val indexed = IndexedCover(cover, req.cacheEpoch)
            val changed = memoryIndex.put(feedKey, indexed) != indexed
            if (!changed) return
            val deliver = {
                if (isCurrent(req) && memoryIndex[feedKey] == indexed) onCoverUpdated(req.requestKey)
            }
            if (mainHandler != null) mainHandler.post { deliver() } else deliver()
        }

        // Warm the memory index before considering network access, including offline use.
        val cached = feed?.items?.firstNotNullOfOrNull { entry ->
            diskCache.getValidImageFile(entry.fileName)?.let { ResolvedDiskCover(it, entry.aspect, entry.attribution, entry.id) }
        }
        if (cached != null) publish(cached)
        if (!isCurrent(req)) return
        val fresh = feed != null && (now - feed.fetchedAtMs) in 0L until ttlMs
        if (!req.forceRefresh && fresh && cached != null) {
            freshUntil[feedKey] = Freshness(feed!!.fetchedAtMs + ttlMs, req.cacheEpoch)
            return
        }
        if (!hasRequiredCredentials(cfg, req.provider) || !networkAllowed() ||
            (!req.forceRefresh && now < (providerCooldownUntilMs[req.provider] ?: 0L))) {
            freshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
            return
        }
        if (req.forceRefresh || !fresh) {
            val fetched = when (req.provider) {
                CoverProviderKind.NETFLIX_TMDB -> tmdbProvider.fetch(cfg, req.requestKey.locale)
                CoverProviderKind.YOUTUBE -> youtubeProvider.fetch(cfg)
                CoverProviderKind.YOUTUBE_MUSIC -> musicProvider.fetch(cfg)
            }
            if (!isCurrent(req)) return
            when (fetched) {
                is ProviderFetchResult.RateLimited -> {
                    providerCooldownUntilMs[req.provider] = now + fetched.retryAfterSec * 1_000L
                    freshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
                    return
                }
                is ProviderFetchResult.Unavailable -> {
                    freshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
                    return
                }
                is ProviderFetchResult.Ok -> {
                    val entries = fetched.candidates.map { c ->
                        CachedCoverEntry(c.id, c.imageUrl, diskCache.imageFileName(c.imageUrl), c.aspect, c.attribution, c.width, c.height)
                    }
                    feed = CachedFeed(now, entries)
                    diskCache.writeFeed(feedKey, feed)
                }
            }
        }
        val currentFeed = feed ?: return
        val minW = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) 300 else 480
        val minH = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) 300 else 270
        for (entry in currentFeed.items) {
            if (!isCurrent(req)) return
            val existing = diskCache.getValidImageFile(entry.fileName)
            if (existing != null) {
                publish(ResolvedDiskCover(existing, entry.aspect, entry.attribution, entry.id))
                freshUntil[feedKey] = Freshness(currentFeed.fetchedAtMs + ttlMs, req.cacheEpoch)
                return
            }
            val tmp = diskCache.newTempFile(entry.id)
            val dl = transport.downloadToFile(entry.imageUrl, emptyMap(), tmp, CoverDiskCache.MAX_IMAGE_BYTES)
            if (!isCurrent(req)) { tmp.delete(); return }
            when (dl) {
                is HttpResult.RateLimited -> {
                    providerCooldownUntilMs[req.provider] = nowMsProvider() + dl.retryAfterSec * 1_000L
                    tmp.delete()
                    return
                }
                is HttpResult.Ok -> {
                    val committed = diskCache.commitDownloadedImage(tmp, entry.fileName, minW, minH)
                    // Eviction may have removed files still represented by other memory entries.
                    for ((key, indexed) in memoryIndex.entries) {
                        if (!indexed.cover.file.isFile && memoryIndex.remove(key, indexed)) freshUntil.remove(key)
                    }
                    if (isCurrent(req)) notifyRepositoryUpdated()
                    if (committed != null && isCurrent(req)) {
                        publish(ResolvedDiskCover(committed, entry.aspect, entry.attribution, entry.id))
                        freshUntil[feedKey] = Freshness(currentFeed.fetchedAtMs + ttlMs, req.cacheEpoch)
                        return
                    }
                }
                else -> tmp.delete()
            }
        }
        freshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
    }

    private fun isProviderEnabled(cfg: CoverConfig, provider: CoverProviderKind): Boolean = when (provider) {
        CoverProviderKind.NETFLIX_TMDB -> cfg.tmdbEnabled
        CoverProviderKind.YOUTUBE -> cfg.youtubeEnabled
        CoverProviderKind.YOUTUBE_MUSIC -> cfg.musicEnabled
    }

    private fun hasRequiredCredentials(cfg: CoverConfig, provider: CoverProviderKind): Boolean = when (provider) {
        CoverProviderKind.NETFLIX_TMDB -> cfg.tmdbApiKey.isNotBlank()
        CoverProviderKind.YOUTUBE -> cfg.youtubeApiKey.isNotBlank()
        CoverProviderKind.YOUTUBE_MUSIC -> true // Global iTunes Search needs zero API key
    }

    companion object {
        private const val RETRY_DELAY_MS = 5_000L

        fun hasInternetPermission(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED
    }
}
