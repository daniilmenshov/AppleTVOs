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
    private val onCoverUpdated: (HeroRequestKey) -> Unit = {}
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
        val epoch: Long
    )

    private val pendingLock = Any()
    private var pendingRequest: CoverFetchRequest? = null
    private var workerScheduled = false
    private var closed = false
    private val requestEpoch = AtomicLong(0L)

    @Volatile
    private var activeProfileId: String = "home"

    @Volatile
    private var config: CoverConfig = configStorage.load()

    private val providerCooldownUntilMs = ConcurrentHashMap<CoverProviderKind, Long>()
    private val memoryIndex = ConcurrentHashMap<String, ResolvedDiskCover>()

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
        memoryIndex[feedKey]?.let { cached ->
            if (cached.file.isFile && cached.file.length() > 0L) return cached
            memoryIndex.remove(feedKey)
        }

        val feed = diskCache.readFeed(feedKey) ?: return null
        for (entry in feed.items) {
            val file = diskCache.getValidImageFile(entry.fileName) ?: continue
            val resolved = ResolvedDiskCover(file, entry.aspect, entry.attribution, entry.id)
            memoryIndex[feedKey] = resolved
            return resolved
        }
        return null
    }

    fun invalidateMemoryForFile(fileNameOrPath: String) {
        val name = fileNameOrPath.substringAfterLast('/')
        val it = memoryIndex.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value.file.name == name) {
                it.remove()
            }
        }
    }

    fun requestForFocus(requestKey: HeroRequestKey, forceRefresh: Boolean = false) {
        val provider = CoverProviderKind.forAppKey(requestKey.appKey) ?: return
        val cfg = config
        if (!isProviderEnabled(cfg, provider) || !hasRequiredCredentials(cfg, provider)) return
        if (!networkAllowed()) return
        val cooldown = providerCooldownUntilMs[provider] ?: 0L
        if (!forceRefresh && nowMsProvider() < cooldown) return

        val effectiveRegion = if (provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region
        val feedKey = diskCache.feedFileName(provider.key, requestKey.profileId, requestKey.locale, effectiveRegion)
        if (!forceRefresh) {
            val existingFeed = diskCache.readFeed(feedKey)
            val ttlMs = cfg.refreshHours.coerceIn(CoverConfig.MIN_REFRESH_HOURS, CoverConfig.MAX_REFRESH_HOURS) * 3_600_000L
            val isFresh = existingFeed != null && (nowMsProvider() - existingFeed.fetchedAtMs) in 0L until ttlMs
            val hasValidFile = existingFeed?.items?.any { diskCache.getValidImageFile(it.fileName) != null } == true
            if (isFresh && hasValidFile) return
        }

        val epoch = requestEpoch.incrementAndGet()
        val req = CoverFetchRequest(requestKey, provider, forceRefresh, epoch)
        enqueueLatest(req)
    }

    fun forceRefreshAll(profileId: String, locale: String): Int {
        val cfg = config
        var scheduled = 0
        val targets = listOf(
            "app:com.netflix.ninja" to CoverProviderKind.NETFLIX_TMDB,
            "app:com.amazon.firetv.youtube" to CoverProviderKind.YOUTUBE,
            "local:yt_music" to CoverProviderKind.YOUTUBE_MUSIC
        )
        for ((appKey, provider) in targets) {
            if (!isProviderEnabled(cfg, provider) || !hasRequiredCredentials(cfg, provider)) continue
            providerCooldownUntilMs.remove(provider)
            val rk = HeroRequestKey(profileId, appKey, locale, cfg.region, 0L)
            if (!networkAllowed()) continue
            val req = CoverFetchRequest(rk, provider, forceRefresh = true, epoch = requestEpoch.get())
            try {
                netExecutor.execute { processRequest(req) }
                scheduled++
            } catch (_: Throwable) {
                // Ignore if already shutting down
            }
        }
        return scheduled
    }

    fun toggleSource(source: String): CoverConfig {
        val cur = config
        val updated = when (source) {
            "tmdb" -> cur.copy(tmdbEnabled = !cur.tmdbEnabled)
            "youtube" -> cur.copy(youtubeEnabled = !cur.youtubeEnabled)
            "music" -> cur.copy(musicEnabled = !cur.musicEnabled)
            else -> cur
        }
        config = updated
        configStorage.save(updated)
        memoryIndex.clear()
        return updated
    }

    fun importDropInConfig(): CoverConfigStorage.ImportResult {
        val res = configStorage.importFromDropIn()
        if (res.imported) {
            config = configStorage.load()
            memoryIndex.clear()
            providerCooldownUntilMs.clear()
        }
        return res
    }

    fun clearCache(): Boolean {
        memoryIndex.clear()
        providerCooldownUntilMs.clear()
        return diskCache.clearAll()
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
                next
            }
            processRequest(req)
        }
    }

    private fun processRequest(req: CoverFetchRequest) {
        val cfg = config
        if (!isProviderEnabled(cfg, req.provider) || !hasRequiredCredentials(cfg, req.provider)) return
        val effectiveRegion = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region
        val feedKey = diskCache.feedFileName(req.provider.key, req.requestKey.profileId, req.requestKey.locale, effectiveRegion)
        val now = nowMsProvider()
        val ttlMs = cfg.refreshHours.coerceIn(CoverConfig.MIN_REFRESH_HOURS, CoverConfig.MAX_REFRESH_HOURS) * 3_600_000L

        var feed = diskCache.readFeed(feedKey)
        val needsFeedRefresh = req.forceRefresh || feed == null || (now - feed.fetchedAtMs) !in 0L until ttlMs

        if (needsFeedRefresh) {
            val fetched = when (req.provider) {
                CoverProviderKind.NETFLIX_TMDB -> tmdbProvider.fetch(cfg, req.requestKey.locale)
                CoverProviderKind.YOUTUBE -> youtubeProvider.fetch(cfg)
                CoverProviderKind.YOUTUBE_MUSIC -> musicProvider.fetch(cfg)
            }
            when (fetched) {
                is ProviderFetchResult.RateLimited -> {
                    providerCooldownUntilMs[req.provider] = now + fetched.retryAfterSec * 1_000L
                    return
                }
                is ProviderFetchResult.Unavailable -> return
                is ProviderFetchResult.Ok -> {
                    val entries = fetched.candidates.map { c ->
                        CachedCoverEntry(
                            id = c.id,
                            imageUrl = c.imageUrl,
                            fileName = diskCache.imageFileName(c.imageUrl),
                            aspect = c.aspect,
                            attribution = c.attribution,
                            width = c.width,
                            height = c.height
                        )
                    }
                    feed = CachedFeed(now, entries)
                    diskCache.writeFeed(feedKey, feed)
                }
            }
        }

        val currentFeed = feed ?: return
        val minW = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) 300 else 480
        val minH = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) 300 else 270

        // Download the selected cover first (first valid item in the feed)
        var resolved: ResolvedDiskCover? = null
        for (entry in currentFeed.items) {
            if (!req.forceRefresh && req.requestKey.profileId != activeProfileId) return
            diskCache.getValidImageFile(entry.fileName)?.let { existing ->
                resolved = ResolvedDiskCover(existing, entry.aspect, entry.attribution, entry.id)
                return@let
            }
            if (resolved != null) break

            val tmp = diskCache.newTempFile(entry.id)
            val dl = transport.downloadToFile(entry.imageUrl, emptyMap(), tmp, CoverDiskCache.MAX_IMAGE_BYTES)
            when (dl) {
                is HttpResult.RateLimited -> {
                    providerCooldownUntilMs[req.provider] = nowMsProvider() + dl.retryAfterSec * 1_000L
                    return
                }
                is HttpResult.Ok -> {
                    val committed = diskCache.commitDownloadedImage(tmp, entry.fileName, minW, minH)
                    if (committed != null) {
                        resolved = ResolvedDiskCover(committed, entry.aspect, entry.attribution, entry.id)
                        break
                    }
                }
                else -> {
                    if (tmp.exists()) tmp.delete()
                }
            }
        }

        val finalCover = resolved ?: return
        memoryIndex[feedKey] = finalCover

        // Drop late callback if profile switched while downloading
        if (req.requestKey.profileId != activeProfileId) return
        val handler = mainHandler
        if (handler != null) {
            handler.post {
                if (req.requestKey.profileId == activeProfileId) {
                    onCoverUpdated(req.requestKey)
                }
            }
        } else {
            onCoverUpdated(req.requestKey)
        }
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
        fun hasInternetPermission(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED
    }
}
