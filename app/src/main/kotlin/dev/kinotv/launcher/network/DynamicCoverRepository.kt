package dev.kinotv.launcher.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import dev.kinotv.core.model.CoverPoolSlot
import dev.kinotv.core.model.CoverPoolSnapshot
import dev.kinotv.launcher.storage.CachedCoverEntry
import dev.kinotv.launcher.storage.CachedFeed
import dev.kinotv.launcher.storage.CoverAspect
import dev.kinotv.launcher.storage.CoverConfig
import dev.kinotv.launcher.storage.CoverConfigStorage
import dev.kinotv.launcher.storage.CoverDiskCache
import dev.kinotv.launcher.ui.HeroRequestKey
import dev.kinotv.launcher.ui.ResolvedDiskCover
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

typealias CoverProviderKind = dev.kinotv.core.model.CoverProviderKind

data class CoverSettingsSummary(
    val tmdbEnabled: Boolean = true,
    val youtubeEnabled: Boolean = true,
    val musicEnabled: Boolean = true,
    val hasTmdbKey: Boolean = false,
    val hasYoutubeKey: Boolean = false,
    val hasKeylessYoutube: Boolean = false,
    val youtubeChannelCount: Int = 0,
    val cacheBytes: Long = 0L
) {
    val activeSourceCount: Int
        get() = listOf(
            tmdbEnabled && hasTmdbKey,
            youtubeEnabled && (hasYoutubeKey || hasKeylessYoutube),
            musicEnabled
        ).count { it }
}

/**
 * Single-flight HTTPS cover repository (M6.11b / M6.11e / M6.11g).
 * - Never executes blocking network/disk I/O on UI thread or MediaWorkPool.
 * - Maintains up to 12 metadata entries per (profile, provider, locale, region) without storing a rotation cursor.
 * - Downloads strictly current + at most one next cyclic image per request under a protected 40 MiB LRU budget.
 * - Tracks SHA-256 content versions atomically alongside image and feed metadata.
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
    private val onRepositoryUpdated: () -> Unit = {},
    private val onPoolUpdated: (CoverPoolSnapshot) -> Unit = {},
    private val protectedFileNamesProvider: () -> Set<String> = { emptySet() }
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
        val selectedEntryId: String?,
        val preloadEntryId: String?,
        val protectedFileNames: Set<String>,
        val epoch: Long,
        val cacheEpoch: Long
    )

    private data class ResolvedPoolEntry(
        val id: String,
        val fileName: String,
        val file: File?,
        val aspect: CoverAspect,
        val attribution: String,
        val contentVersion: String
    ) {
        val isReady: Boolean get() = file != null
        fun toResolvedDiskCover(): ResolvedDiskCover? =
            file?.let { ResolvedDiskCover(it, aspect, attribution, id, contentVersion) }
    }

    private data class IndexedPool(
        val profileId: String,
        val provider: CoverProviderKind,
        val locale: String,
        val region: String,
        val epoch: Long,
        val entries: List<ResolvedPoolEntry>
    ) {
        fun toSnapshot(): CoverPoolSnapshot = CoverPoolSnapshot(
            profileId = profileId,
            provider = provider,
            locale = locale,
            region = region,
            cacheEpoch = epoch,
            entries = entries.map { CoverPoolSlot(it.id, it.isReady, it.contentVersion) }
        )

        fun hasReadyEntry(entryId: String?): Boolean =
            if (entryId != null) entries.any { it.id == entryId && it.isReady }
            else entries.any { it.isReady }
    }

    private data class Freshness(val until: Long, val epoch: Long)

    private val pendingLock = Any()
    private var pendingRequest: CoverFetchRequest? = null
    private var workerScheduled = false
    @Volatile private var closed = false
    private val requestEpoch = AtomicLong(0L)
    private val cacheEpoch = AtomicLong(0L)
    private var runningRequest: CoverFetchRequest? = null
    private var lastFocus: HeroRequestKey? = null
    private val feedFreshUntil = ConcurrentHashMap<String, Freshness>()
    private val hydratedFeeds = ConcurrentHashMap<String, Long>()
    private val providerCooldownUntilMs = ConcurrentHashMap<CoverProviderKind, Long>()
    private val poolIndex = ConcurrentHashMap<String, IndexedPool>()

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

    private fun deliverPoolSnapshot(snapshot: CoverPoolSnapshot, epoch: Long) {
        val deliver = {
            if (!closed && cacheEpoch.get() == epoch && snapshot.profileId == activeProfileId) {
                onPoolUpdated(snapshot)
            }
        }
        if (mainHandler != null) mainHandler.post { deliver() } else deliver()
    }

    fun currentConfig(): CoverConfig = config

    fun currentCacheEpoch(): Long = cacheEpoch.get()

    fun summary(): CoverSettingsSummary {
        val cfg = config
        return CoverSettingsSummary(
            tmdbEnabled = cfg.tmdbEnabled,
            youtubeEnabled = cfg.youtubeEnabled,
            musicEnabled = cfg.musicEnabled,
            hasTmdbKey = cfg.tmdbApiKey.isNotBlank(),
            hasYoutubeKey = cfg.youtubeApiKey.isNotBlank(),
            hasKeylessYoutube = cfg.hasKeylessYouTubeChannels(),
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
    ): ResolvedDiskCover? = peekResolvedCoverForEntry(profileId, appKey, locale, region, null)

    fun peekResolvedCoverForEntry(
        profileId: String,
        appKey: String,
        locale: String,
        region: String,
        preferredEntryId: String?
    ): ResolvedDiskCover? {
        val provider = CoverProviderKind.forAppKey(appKey) ?: return null
        val cfg = config
        if (!isProviderEnabled(cfg, provider)) return null

        val effectiveRegion = if (provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region.ifBlank { region }
        val feedKey = diskCache.feedFileName(provider.key, profileId, locale, effectiveRegion)
        val pool = poolIndex[feedKey]?.takeIf { it.epoch == cacheEpoch.get() } ?: return null
        val chosen = if (preferredEntryId != null) {
            pool.entries.firstOrNull { it.id == preferredEntryId && it.isReady }
        } else {
            pool.entries.firstOrNull { it.isReady }
        }
        return chosen?.toResolvedDiskCover()
    }

    fun peekPool(
        profileId: String,
        provider: CoverProviderKind,
        locale: String,
        region: String
    ): CoverPoolSnapshot? {
        val cfg = config
        if (!isProviderEnabled(cfg, provider)) return null
        val effectiveRegion = if (provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region.ifBlank { region }
        val feedKey = diskCache.feedFileName(provider.key, profileId, locale, effectiveRegion)
        return poolIndex[feedKey]?.takeIf { it.epoch == cacheEpoch.get() }?.toSnapshot()
    }

    fun invalidateMemoryForFile(fileNameOrPath: String) {
        val name = fileNameOrPath.substringAfterLast('/')
        val currentEpoch = cacheEpoch.get()
        val updatedSnapshots = ArrayList<CoverPoolSnapshot>()
        var matchedAny = false

        for ((feedKey, pool) in poolIndex.entries) {
            if (pool.epoch != currentEpoch) continue
            if (pool.entries.none { it.fileName == name && it.isReady }) continue
            matchedAny = true
            val nextEntries = pool.entries.map { entry ->
                if (entry.fileName == name) entry.copy(file = null, contentVersion = "") else entry
            }
            val nextPool = pool.copy(entries = nextEntries)
            if (poolIndex.replace(feedKey, pool, nextPool)) {
                updatedSnapshots.add(nextPool.toSnapshot())
            }
        }
        if (!matchedAny) return

        updatedSnapshots.forEach { deliverPoolSnapshot(it, currentEpoch) }
        try {
            netExecutor.execute {
                diskCache.deleteCorruptFile(name)
                notifyRepositoryUpdated()
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { }
    }

    fun requestForFocus(
        requestKey: HeroRequestKey,
        forceRefresh: Boolean = false,
        selectedEntryId: String? = null,
        preloadEntryId: String? = null,
        protectedFileNames: Set<String> = emptySet()
    ) {
        val provider = CoverProviderKind.forAppKey(requestKey.appKey) ?: run {
            clearFocus()
            return
        }
        val cfg = config
        val region = if (provider == CoverProviderKind.YOUTUBE_MUSIC) "GLOBAL" else cfg.region.ifBlank { requestKey.region }
        val feedKey = diskCache.feedFileName(provider.key, requestKey.profileId, requestKey.locale, region)
        val now = nowMsProvider()
        val epochSnapshot = cacheEpoch.get()

        synchronized(pendingLock) {
            if (closed) return
            val focusChanged = lastFocus != requestKey
            if (focusChanged) {
                lastFocus = requestKey
                requestEpoch.incrementAndGet()
            }

            if (!forceRefresh) {
                val pool = poolIndex[feedKey]?.takeIf { it.epoch == epochSnapshot }
                val fresh = feedFreshUntil[feedKey]?.takeIf { it.epoch == epochSnapshot && it.until > now }
                val isHydrated = hydratedFeeds[feedKey] == epochSnapshot
                val canSkipNetwork = !hasRequiredCredentials(cfg, provider) || !networkAllowed() || isProviderCoolingDown(provider)

                if (pool != null && fresh != null) {
                    val curReady = pool.hasReadyEntry(selectedEntryId)
                    val preloadTarget = preloadEntryId ?: nextCyclicEntryId(pool.entries, selectedEntryId)
                    val preloadReady = pool.entries.size < 2 || preloadTarget == null || pool.hasReadyEntry(preloadTarget)
                    if (curReady && (preloadReady || canSkipNetwork)) {
                        if (focusChanged) deliverPoolSnapshot(pool.toSnapshot(), epochSnapshot)
                        return
                    }
                } else if (canSkipNetwork && isHydrated && fresh != null) {
                    return
                }
            }

            fun matchesCurrent(req: CoverFetchRequest?): Boolean = req != null &&
                req.requestKey == requestKey &&
                req.selectedEntryId == selectedEntryId &&
                req.preloadEntryId == preloadEntryId &&
                req.forceRefresh == forceRefresh &&
                req.epoch == requestEpoch.get() &&
                req.cacheEpoch == epochSnapshot

            if (!forceRefresh && (matchesCurrent(runningRequest) || matchesCurrent(pendingRequest))) return
            val req = CoverFetchRequest(
                requestKey = requestKey,
                provider = provider,
                forceRefresh = forceRefresh,
                selectedEntryId = selectedEntryId,
                preloadEntryId = preloadEntryId,
                protectedFileNames = protectedFileNames,
                epoch = requestEpoch.get(),
                cacheEpoch = epochSnapshot
            )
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
                    processRequest(
                        CoverFetchRequest(
                            requestKey = key,
                            provider = provider,
                            forceRefresh = true,
                            selectedEntryId = null,
                            preloadEntryId = null,
                            protectedFileNames = protectedFileNamesProvider(),
                            epoch = requestEpoch.get(),
                            cacheEpoch = version
                        )
                    )
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { complete(0) }
    }

    fun toggleSource(source: String) {
        cacheEpoch.incrementAndGet()
        poolIndex.clear()
        feedFreshUntil.clear()
        hydratedFeeds.clear()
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
        poolIndex.clear()
        feedFreshUntil.clear()
        hydratedFeeds.clear()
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
        poolIndex.clear()
        feedFreshUntil.clear()
        hydratedFeeds.clear()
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

        fun buildAndPublishPool(
            feed: CachedFeed,
            verifyAllVersions: Boolean = false,
            touchEntryId: String? = null,
            emitCoverUpdated: Boolean = true
        ): IndexedPool? {
            if (!isCurrent(req)) return null
            var feedDirty = false
            val updatedItems = ArrayList<CachedCoverEntry>(feed.items.size)
            val resolvedEntries = ArrayList<ResolvedPoolEntry>(feed.items.size)
            for (entry in feed.items) {
                val shouldTouch = touchEntryId != null && entry.id == touchEntryId
                val valid = diskCache.getValidImageWithVersion(entry.fileName, touchLru = shouldTouch, verifyBytes = verifyAllVersions)
                val version = if (valid != null) valid.contentVersion else entry.contentVersion
                if (valid != null && entry.contentVersion != valid.contentVersion) {
                    feedDirty = true
                }
                updatedItems.add(if (valid != null && entry.contentVersion != valid.contentVersion) entry.copy(contentVersion = valid.contentVersion) else entry)
                resolvedEntries.add(ResolvedPoolEntry(entry.id, entry.fileName, valid?.file, entry.aspect, entry.attribution, version))
            }
            if (feedDirty && isCurrent(req)) {
                diskCache.writeFeed(feedKey, feed.copy(items = updatedItems))
            }
            val nextPool = IndexedPool(
                profileId = req.requestKey.profileId,
                provider = req.provider,
                locale = req.requestKey.locale,
                region = effectiveRegion,
                epoch = req.cacheEpoch,
                entries = resolvedEntries
            )
            val prevPool = poolIndex.put(feedKey, nextPool)
            hydratedFeeds[feedKey] = req.cacheEpoch
            if (prevPool != nextPool) {
                deliverPoolSnapshot(nextPool.toSnapshot(), req.cacheEpoch)
                if (emitCoverUpdated) {
                    val deliver = {
                        if (isCurrent(req) && poolIndex[feedKey] == nextPool) onCoverUpdated(req.requestKey)
                    }
                    if (mainHandler != null) mainHandler.post { deliver() } else deliver()
                }
            }
            return nextPool
        }

        fun resyncEvictedOtherPools() {
            val currentEpoch = req.cacheEpoch
            for ((key, pool) in poolIndex.entries) {
                if (key == feedKey || pool.epoch != currentEpoch) continue
                var changed = false
                val nextEntries = pool.entries.map { entry ->
                    if (entry.isReady && entry.file?.isFile != true) {
                        changed = true
                        entry.copy(file = null, contentVersion = "")
                    } else entry
                }
                if (changed) {
                    val nextPool = pool.copy(entries = nextEntries)
                    if (poolIndex.replace(key, pool, nextPool)) {
                        feedFreshUntil.remove(key)
                        deliverPoolSnapshot(nextPool.toSnapshot(), currentEpoch)
                    }
                }
            }
        }

        // 1. Hydrate local feed before touching network (supports offline use even with expired TTL).
        var feed = diskCache.readFeed(feedKey)
        var pool = feed?.let { buildAndPublishPool(it, touchEntryId = req.selectedEntryId, emitCoverUpdated = true) }
        if (!isCurrent(req)) return

        val fresh = feed != null && (now - feed.fetchedAtMs) in 0L until ttlMs
        val coolingDown = !req.forceRefresh && now < (providerCooldownUntilMs[req.provider] ?: 0L)
        val networkReady = hasRequiredCredentials(cfg, req.provider) && networkAllowed() && !coolingDown

        if (!networkReady) {
            hydratedFeeds[feedKey] = req.cacheEpoch
            feedFreshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
            return
        }

        // 2. Refresh JSON metadata feed when force-refreshing or TTL expired.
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
                    feedFreshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
                    return
                }
                is ProviderFetchResult.Unavailable -> {
                    feedFreshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
                    return
                }
                is ProviderFetchResult.Ok -> {
                    val prevById = feed?.items?.associateBy { it.id }.orEmpty()
                    val entries = fetched.candidates.map { c ->
                        val fileName = diskCache.imageFileName(c.imageUrl)
                        val prevEntry = prevById[c.id]
                        val version = if (prevEntry != null && prevEntry.fileName == fileName) prevEntry.contentVersion else ""
                        CachedCoverEntry(c.id, c.imageUrl, fileName, c.aspect, c.attribution, c.width, c.height, version)
                    }
                    feed = CachedFeed(now, entries)
                    diskCache.writeFeed(feedKey, feed)
                    pool = buildAndPublishPool(feed, touchEntryId = req.selectedEntryId, emitCoverUpdated = false)
                }
            }
        }

        val currentFeed = feed ?: return
        if (currentFeed.items.isEmpty()) {
            feedFreshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
            return
        }

        val minW = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) 300 else 640
        val minH = if (req.provider == CoverProviderKind.YOUTUBE_MUSIC) 300 else 360
        var workingItems = currentFeed.items.toMutableList()

        fun saveFeedAndPublish(touchId: String?): IndexedPool? {
            val updated = CachedFeed(currentFeed.fetchedAtMs, workingItems.toList())
            diskCache.writeFeed(feedKey, updated)
            feed = updated
            return buildAndPublishPool(updated, touchEntryId = touchId, emitCoverUpdated = true)
        }

        fun tryDownload(index: Int, protectedNames: Set<String>): Pair<Boolean, Boolean> {
            // Returns Pair(succeeded, rateLimited)
            if (!isCurrent(req)) return false to false
            val entry = workingItems[index]
            val tmp = diskCache.newTempFile(entry.id)
            val dl = transport.downloadToFile(entry.imageUrl, emptyMap(), tmp, CoverDiskCache.MAX_IMAGE_BYTES)
            if (!isCurrent(req)) {
                tmp.delete()
                return false to false
            }
            return when (dl) {
                is HttpResult.RateLimited -> {
                    providerCooldownUntilMs[req.provider] = nowMsProvider() + dl.retryAfterSec * 1_000L
                    tmp.delete()
                    false to true
                }
                is HttpResult.Ok -> {
                    val committed = diskCache.commitDownloadedImageDetailed(
                        tmpFile = tmp,
                        targetFileName = entry.fileName,
                        minWidth = minW,
                        minHeight = minH,
                        protectedFileNames = protectedNames,
                        requireWidescreen16x9 = (entry.aspect == CoverAspect.WIDESCREEN_16_9)
                    )
                    resyncEvictedOtherPools()
                    if (isCurrent(req)) notifyRepositoryUpdated()
                    if (committed != null && isCurrent(req)) {
                        val changed = entry.contentVersion != committed.contentVersion
                        if (changed) {
                            workingItems[index] = entry.copy(contentVersion = committed.contentVersion)
                        }
                        true to false
                    } else {
                        false to false
                    }
                }
                else -> {
                    tmp.delete()
                    false to false
                }
            }
        }

        val startIdx = if (req.selectedEntryId != null) {
            workingItems.indexOfFirst { it.id == req.selectedEntryId }.takeIf { it >= 0 } ?: 0
        } else 0

        // 3. Ensure current slot (1) is valid on disk. On forceRefresh, re-download current to detect byte changes.
        var currentIdx: Int? = null
        val selectedEntry = workingItems[startIdx]
        val existingSelected = diskCache.getValidImageWithVersion(selectedEntry.fileName, touchLru = true)
        if (!req.forceRefresh && existingSelected != null) {
            if (selectedEntry.contentVersion != existingSelected.contentVersion) {
                workingItems[startIdx] = selectedEntry.copy(contentVersion = existingSelected.contentVersion)
                pool = saveFeedAndPublish(selectedEntry.id)
            }
            currentIdx = startIdx
        } else {
            val baseProtected = req.protectedFileNames + protectedFileNamesProvider()
            for (offset in workingItems.indices) {
                val idx = (startIdx + offset) % workingItems.size
                if (!req.forceRefresh && offset > 0) {
                    val existing = diskCache.getValidImageWithVersion(workingItems[idx].fileName, touchLru = true)
                    if (existing != null) {
                        if (workingItems[idx].contentVersion != existing.contentVersion) {
                            workingItems[idx] = workingItems[idx].copy(contentVersion = existing.contentVersion)
                        }
                        currentIdx = idx
                        pool = saveFeedAndPublish(workingItems[idx].id)
                        break
                    }
                }
                val (ok, limited) = tryDownload(idx, baseProtected)
                if (limited) {
                    feedFreshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
                    return
                }
                if (ok) {
                    currentIdx = idx
                    pool = saveFeedAndPublish(workingItems[idx].id)
                    break
                }
                // On forceRefresh, if re-download of the existing valid file failed (network error), keep the existing file.
                if (req.forceRefresh && offset == 0 && existingSelected != null) {
                    currentIdx = idx
                    break
                }
                if (!isCurrent(req)) return
            }
        }

        if (currentIdx == null || !isCurrent(req)) {
            feedFreshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
            return
        }

        // 4. Preload strictly at most 1 next cyclic entry (slot 2) without violating protected disk budget.
        if (workingItems.size >= 2) {
            val currentFileName = workingItems[currentIdx].fileName
            val preferredNextIdx = req.preloadEntryId
                ?.let { target -> workingItems.indexOfFirst { it.id == target && it.id != workingItems[currentIdx].id } }
                ?.takeIf { it >= 0 }
                ?: ((currentIdx + 1) % workingItems.size)

            val preferredValid = diskCache.getValidImageWithVersion(workingItems[preferredNextIdx].fileName, touchLru = false)
            if (preferredValid != null) {
                if (workingItems[preferredNextIdx].contentVersion != preferredValid.contentVersion) {
                    workingItems[preferredNextIdx] = workingItems[preferredNextIdx].copy(contentVersion = preferredValid.contentVersion)
                    pool = saveFeedAndPublish(workingItems[currentIdx].id)
                }
            } else {
                val protectedForNext = req.protectedFileNames + protectedFileNamesProvider() + currentFileName
                if (diskCache.canFitAnotherImage(protectedForNext)) {
                    for (offset in 0 until (workingItems.size - 1)) {
                        val idx = (preferredNextIdx + offset) % workingItems.size
                        if (idx == currentIdx) continue
                        val existingNext = diskCache.getValidImageWithVersion(workingItems[idx].fileName, touchLru = false)
                        if (existingNext != null) {
                            if (workingItems[idx].contentVersion != existingNext.contentVersion) {
                                workingItems[idx] = workingItems[idx].copy(contentVersion = existingNext.contentVersion)
                                pool = saveFeedAndPublish(workingItems[currentIdx].id)
                            }
                            break
                        }
                        val (ok, limited) = tryDownload(idx, protectedForNext)
                        if (limited) {
                            feedFreshUntil[feedKey] = Freshness(now + RETRY_DELAY_MS, req.cacheEpoch)
                            return
                        }
                        if (ok) {
                            pool = saveFeedAndPublish(workingItems[currentIdx].id)
                            break
                        }
                        if (!isCurrent(req)) return
                    }
                }
            }
        }

        feedFreshUntil[feedKey] = Freshness(currentFeed.fetchedAtMs + ttlMs, req.cacheEpoch)
    }

    private fun nextCyclicEntryId(entries: List<ResolvedPoolEntry>, selectedEntryId: String?): String? {
        if (entries.size < 2) return null
        val curIdx = if (selectedEntryId != null) entries.indexOfFirst { it.id == selectedEntryId } else entries.indexOfFirst { it.isReady }
        if (curIdx < 0) return entries.firstOrNull()?.id
        return entries[(curIdx + 1) % entries.size].id
    }

    private fun isProviderEnabled(cfg: CoverConfig, provider: CoverProviderKind): Boolean = when (provider) {
        CoverProviderKind.NETFLIX_TMDB -> cfg.tmdbEnabled
        CoverProviderKind.YOUTUBE -> cfg.youtubeEnabled
        CoverProviderKind.YOUTUBE_MUSIC -> cfg.musicEnabled
    }

    private fun hasRequiredCredentials(cfg: CoverConfig, provider: CoverProviderKind): Boolean = when (provider) {
        CoverProviderKind.NETFLIX_TMDB -> cfg.tmdbApiKey.isNotBlank()
        CoverProviderKind.YOUTUBE -> cfg.youtubeApiKey.isNotBlank() || cfg.hasKeylessYouTubeChannels()
        CoverProviderKind.YOUTUBE_MUSIC -> true // Global iTunes Search needs zero API key
    }

    companion object {
        private const val RETRY_DELAY_MS = 5_000L

        fun hasInternetPermission(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED
    }
}
