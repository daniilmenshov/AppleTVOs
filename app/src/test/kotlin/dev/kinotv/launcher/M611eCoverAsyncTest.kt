package dev.kinotv.launcher

import android.os.StrictMode
import android.graphics.Bitmap
import dev.kinotv.launcher.network.*
import dev.kinotv.launcher.storage.*
import dev.kinotv.launcher.ui.HeroRequestKey
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611eCoverAsyncTest {
    @Test fun unsupportedFocusCancelsPreviousCoverWithoutPublishing() {
        val root = Files.createTempDirectory("m611e-unsupported").toFile()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val callbacks = java.util.concurrent.atomic.AtomicInteger()
        val downloads = java.util.concurrent.atomic.AtomicInteger()
        val transport = object : CoverHttpTransport {
            override fun getText(url: String, headers: Map<String, String>): HttpResult<String> {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                return HttpResult.Ok("""{"results":[{"collectionId":1,"artworkUrl100":"https://example.test/a/100x100bb.jpg"}]}""")
            }
            override fun downloadToFile(url: String, headers: Map<String, String>, destTmp: File, maxBytes: Long): HttpResult<Long> {
                downloads.incrementAndGet()
                return HttpResult.NetworkError("unexpected")
            }
        }
        val storage = CoverConfigStorage(File(root, "config"))
        assertTrue(storage.save(CoverConfig(musicQueries = listOf("one"))))
        val repo = DynamicCoverRepository(storage, CoverDiskCache(File(root, "cache")), transport, mainHandler = null,
            onCoverUpdated = { callbacks.incrementAndGet() })
        try {
            assertTrue(repo.awaitIdleForTest())
            repo.requestForFocus(HeroRequestKey("home", "local:yt_music", "ru", "DE", 1))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            repo.requestForFocus(HeroRequestKey("home", "app:com.example.other", "ru", "DE", 2))
            release.countDown()
            assertTrue(repo.awaitIdleForTest())
            assertEquals(0, downloads.get())
            assertEquals(0, callbacks.get())
            assertNull(repo.peekResolvedCover("home", "local:yt_music", "ru", "DE"))
        } finally { release.countDown(); repo.shutdown(); root.deleteRecursively() }
    }

    @Test fun returningToFocusWhileEarlierRequestRunsSchedulesLatestRequest() {
        val root = Files.createTempDirectory("m611e-focus").toFile()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val downloaded = java.util.concurrent.CopyOnWriteArrayList<String>()
        val callbacks = java.util.concurrent.CopyOnWriteArrayList<HeroRequestKey>()
        val transport = object : CoverHttpTransport {
            override fun getText(url: String, headers: Map<String, String>): HttpResult<String> {
                val call = calls.incrementAndGet()
                if (call == 1) { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
                return HttpResult.Ok("""{"results":[{"collectionId":$call,"artworkUrl100":"https://example.test/$call/100x100bb.jpg"}]}""")
            }
            override fun downloadToFile(url: String, headers: Map<String, String>, destTmp: File, maxBytes: Long): HttpResult<Long> {
                downloaded.add(url)
                val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
                destTmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                return HttpResult.Ok(destTmp.length())
            }
        }
        val storage = CoverConfigStorage(File(root, "config"))
        assertTrue(storage.save(CoverConfig(musicQueries = listOf("one"))))
        val repo = DynamicCoverRepository(storage, CoverDiskCache(File(root, "cache")), transport, mainHandler = null,
            onCoverUpdated = { callbacks.add(it) })
        try {
            assertTrue(repo.awaitIdleForTest())
            val music = HeroRequestKey("home", "local:yt_music", "ru", "DE", 1)
            val youtube = HeroRequestKey("home", "app:com.amazon.firetv.youtube", "ru", "DE", 2)
            repo.requestForFocus(music)
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            repo.requestForFocus(youtube)
            repo.requestForFocus(music)
            release.countDown()
            assertTrue(repo.awaitIdleForTest())
            assertEquals(2, calls.get())
            assertEquals(1, downloaded.size)
            assertTrue(downloaded.single().contains("/2/"))
            assertEquals(listOf(music), callbacks)
            assertEquals("music:2", repo.peekResolvedCover("home", music.appKey, "ru", "DE")?.entryId)
            assertNull(repo.peekResolvedCover("home", youtube.appKey, "ru", "DE"))
        } finally { release.countDown(); repo.shutdown(); root.deleteRecursively() }
    }

    @Test fun cachedCoverWarmsOfflineWithoutUiDiskOrCacheLock() {
        val root = Files.createTempDirectory("m611e-cover").toFile()
        val cache = CoverDiskCache(File(root, "cache"))
        val key = HeroRequestKey("home", "local:yt_music", "ru", "DE", 1)
        val image = File(cache.rootDir, "img_test.img")
        cache.rootDir.mkdirs()
        image.writeBytes(byteArrayOf(1, 2, 3))
        cache.writeFeed(cache.feedFileName("music", "home", "ru", "GLOBAL"), CachedFeed(System.currentTimeMillis(), listOf(
            CachedCoverEntry("song", "https://example.test/a", image.name, CoverAspect.SQUARE_ALBUM, "test")
        )))
        val callbacks = mutableListOf<HeroRequestKey>()
        val repo = DynamicCoverRepository(CoverConfigStorage(File(root, "config")), cache, mainHandler = null,
            networkAllowed = { false }, onCoverUpdated = { synchronized(callbacks) { callbacks.add(it) } })
        assertTrue(repo.awaitIdleForTest())
        assertEquals(3L, repo.summary().cacheBytes)
        val lockField = CoverDiskCache::class.java.getDeclaredField("lock").apply { isAccessible = true }
        val lock = lockField.get(cache)!!
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val client = Executors.newSingleThreadExecutor()
        try {
            worker.execute { synchronized(lock) { acquired.countDown(); release.await(5, TimeUnit.SECONDS) } }
            assertTrue(acquired.await(2, TimeUnit.SECONDS))
            val result = client.submit<Boolean> {
                val previous = StrictMode.getThreadPolicy()
                try {
                    StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyDeath().build())
                    repo.peekResolvedCover("home", key.appKey, "ru", "DE")
                    repo.requestForFocus(key)
                    repo.summary()
                    true
                } finally { StrictMode.setThreadPolicy(previous) }
            }
            assertTrue("UI lookup must not wait for the disk cache lock", result.get(2, TimeUnit.SECONDS))
            release.countDown()
            assertTrue(repo.awaitIdleForTest())
            assertEquals(image, repo.peekResolvedCover("home", key.appKey, "ru", "DE")?.file)
            assertEquals(1, synchronized(callbacks) { callbacks.size })
            repo.requestForFocus(key)
            assertTrue(repo.awaitIdleForTest())
            assertEquals(1, synchronized(callbacks) { callbacks.size })
            repo.invalidateMemoryForFile(image.name)
            assertTrue(repo.awaitIdleForTest())
            assertNull(repo.peekResolvedCover("home", key.appKey, "ru", "DE"))
            assertEquals(0L, repo.summary().cacheBytes)
        } finally {
            release.countDown()
            repo.shutdown()
            worker.shutdownNow()
            client.shutdownNow()
            root.deleteRecursively()
        }
    }

    @Test fun clearDuringFetchDropsLateResultAndPreservesEmptyCache() {
        val root = Files.createTempDirectory("m611e-clear").toFile()
        val cache = CoverDiskCache(File(root, "cache"))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val callbackCount = java.util.concurrent.atomic.AtomicInteger()
        val transport = object : CoverHttpTransport {
            override fun getText(url: String, headers: Map<String, String>): HttpResult<String> {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                return HttpResult.Ok("""{"results":[{"collectionId":99,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/x/100x100bb.jpg"}]}""")
            }
            override fun downloadToFile(url: String, headers: Map<String, String>, destTmp: File, maxBytes: Long): HttpResult<Long> =
                HttpResult.NetworkError("unexpected")
        }
        val repo = DynamicCoverRepository(CoverConfigStorage(File(root, "config")), cache, transport, mainHandler = null,
            onCoverUpdated = { callbackCount.incrementAndGet() })
        try {
            assertTrue(repo.awaitIdleForTest())
            repo.requestForFocus(HeroRequestKey("home", "local:yt_music", "ru", "DE", 1))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val cleared = CountDownLatch(1)
            repo.clearCache { assertTrue(it); cleared.countDown() }
            release.countDown()
            assertTrue(cleared.await(5, TimeUnit.SECONDS))
            assertTrue(repo.awaitIdleForTest())
            assertNull(repo.peekResolvedCover("home", "local:yt_music", "ru", "DE"))
            assertEquals(0L, repo.summary().cacheBytes)
            assertEquals(0, callbackCount.get())
            assertTrue(cache.rootDir.listFiles().orEmpty().none { it.name.startsWith("img_") || it.name.startsWith("feed_") })
        } finally {
            release.countDown()
            repo.shutdown()
            root.deleteRecursively()
        }
    }

    @Test fun rateLimit429SkipsFallbackDownloadsDuringCooldown() {
        val root = Files.createTempDirectory("m611g-429").toFile()
        val cache = CoverDiskCache(File(root, "cache"))
        val textCalls = java.util.concurrent.atomic.AtomicInteger()
        val downloads = java.util.concurrent.atomic.AtomicInteger()
        var nowMs = 5_000L
        val transport = object : CoverHttpTransport {
            override fun getText(url: String, headers: Map<String, String>): HttpResult<String> {
                textCalls.incrementAndGet()
                return HttpResult.RateLimited(60L)
            }
            override fun downloadToFile(url: String, headers: Map<String, String>, destTmp: File, maxBytes: Long): HttpResult<Long> {
                downloads.incrementAndGet()
                return HttpResult.NetworkError("unexpected")
            }
        }
        val repo = DynamicCoverRepository(
            CoverConfigStorage(File(root, "config")), cache, transport,
            mainHandler = null, nowMsProvider = { nowMs }
        )
        try {
            assertTrue(repo.awaitIdleForTest())
            val key = HeroRequestKey("home", "local:yt_music", "ru", "DE", 1)
            repo.requestForFocus(key)
            assertTrue(repo.awaitIdleForTest())
            assertTrue(repo.isProviderCoolingDown(CoverProviderKind.YOUTUBE_MUSIC))
            assertEquals(1, textCalls.get())
            assertEquals(0, downloads.get())

            // Within cooldown window (advance 10s < 60s), zero fallback requests may fire.
            nowMs += 10_000L
            repo.requestForFocus(key.copy(revision = 2), selectedEntryId = "music:2")
            assertTrue(repo.awaitIdleForTest())
            assertEquals("Must not call provider during 429 cooldown", 1, textCalls.get())
            assertEquals(0, downloads.get())
        } finally {
            repo.shutdown()
            root.deleteRecursively()
        }
    }
}
