package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.network.CoverHttpTransport
import dev.kinotv.launcher.network.CoverProviderKind
import dev.kinotv.launcher.network.DynamicCoverRepository
import dev.kinotv.launcher.network.GlobalMusicCoversProvider
import dev.kinotv.launcher.network.HttpResult
import dev.kinotv.launcher.network.HttpsCoverTransport
import dev.kinotv.launcher.network.ProviderFetchResult
import dev.kinotv.launcher.network.TmdbNetflixProvider
import dev.kinotv.launcher.network.YouTubeCoversProvider
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.CoverAspect
import dev.kinotv.launcher.storage.CoverConfig
import dev.kinotv.launcher.storage.CoverConfigStorage
import dev.kinotv.launcher.storage.CoverDiskCache
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.HeroRequestKey
import dev.kinotv.launcher.ui.HeroVisualKind
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer
import dev.kinotv.launcher.ui.widgets.HeroView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611bDynamicCoversTest {

    private class FakeTransport(
        private val textHandler: (String, Map<String, String>) -> HttpResult<String>,
        private val downloadHandler: (String, File) -> HttpResult<Long> = { _, dest ->
            writeSampleJpeg(dest, 1280, 720, 0xFF1A2240.toInt(), 0xFFD94A5A.toInt())
            HttpResult.Ok(dest.length())
        }
    ) : CoverHttpTransport {
        val requestedUrls = CopyOnWriteArrayList<String>()

        override fun getText(url: String, headers: Map<String, String>): HttpResult<String> {
            requestedUrls.add(url)
            return textHandler(url, headers)
        }

        override fun downloadToFile(
            url: String,
            headers: Map<String, String>,
            destTmp: File,
            maxBytes: Long
        ): HttpResult<Long> {
            requestedUrls.add(url)
            return downloadHandler(url, destTmp)
        }
    }

    private fun localizedCtx(tag: String = "ru"): Context {
        val base = RuntimeEnvironment.getApplication()
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(if (tag == "de") Locale.GERMAN else Locale("ru"))
        return base.createConfigurationContext(cfg)
    }

    private fun strFor(ctx: Context): (String) -> String = { key ->
        val id = ctx.resources.getIdentifier(key, "string", ctx.packageName)
        if (id != 0) ctx.getString(id) else key
    }

    private fun strFmtFor(ctx: Context): (String, Array<Any>) -> String = { key, args ->
        val id = ctx.resources.getIdentifier(key, "string", ctx.packageName)
        if (id != 0) ctx.getString(id, *args) else key
    }

    private fun demoItems(): List<Item> = listOf(
        Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "red"),
        Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "red"),
        Item(ItemId.LOCAL_YT_MUSIC, "YouTube Music", null, true, "music", ItemCategory.LOCAL, "red"),
        Item(ItemId.LOCAL_RECEIVER, "AirPlay", null, true, "local:receiver", ItemCategory.LOCAL, "amber"),
        Item(ItemId.app("com.amazon.cloud9"), "Silk", "com.amazon.cloud9", true, "silk", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, "Настройки", null, true, "local:settings", ItemCategory.LOCAL, "slate")
    )

    private fun baseState(heroKey: String? = null, pins: List<ItemId?> = demoItems().map { it.id }): UiState {
        val base = Layout.safeDefault("ru", onboarded = true)
        val profile = Profile(id = "home", title = "Даниил Меньшов", pins = pins, avatar = "memoji:0")
        return UiState.initial(base.copy(profiles = listOf(profile), activeProfile = "home"), Capabilities(isDebugBuild = true)).copy(
            items = demoItems(),
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            heroKey = heroKey,
            heroRevision = 3L
        )
    }

    @Test
    fun tmdbNetflixFiltersFutureReleasesDeduplicatesAndKeepsAttribution() {
        val movieJson = """
            {"results":[
              {"id":101,"backdrop_path":"/dup.jpg","release_date":"2026-10-12"},
              {"id":102,"backdrop_path":"/future.jpg","release_date":"2027-03-01"},
              {"id":103,"backdrop_path":null,"release_date":"2026-08-01"}
            ]}
        """.trimIndent()
        val tvJson = """
            {"results":[
              {"id":201,"backdrop_path":"/show1.jpg","first_air_date":"2026-11-20"},
              {"id":202,"backdrop_path":"/dup.jpg","first_air_date":"2026-09-15"},
              {"id":203,"backdrop_path":"/future_tv.jpg","first_air_date":"2027-01-01"}
            ]}
        """.trimIndent()
        val transport = FakeTransport({ url, _ ->
            when {
                "/discover/movie" in url -> HttpResult.Ok(movieJson)
                "/discover/tv" in url -> HttpResult.Ok(tvJson)
                else -> HttpResult.HttpError(404)
            }
        })
        val provider = TmdbNetflixProvider(transport, todayIsoProvider = { "2026-12-30" })
        val cfg = CoverConfig(tmdbApiKey = "test-v3-key", region = "DE")
        val result = provider.fetch(cfg, "ru") as ProviderFetchResult.Ok

        assertEquals(2, result.candidates.size)
        assertEquals("https://image.tmdb.org/t/p/w1280/dup.jpg", result.candidates[0].imageUrl)
        assertEquals("https://image.tmdb.org/t/p/w1280/show1.jpg", result.candidates[1].imageUrl)
        assertEquals("TMDB · JustWatch", result.candidates[0].attribution)
        assertEquals(CoverAspect.WIDESCREEN_16_9, result.candidates[0].aspect)
        assertTrue(transport.requestedUrls.all { "with_watch_providers=8" in it && "watch_region=DE" in it && "language=ru-RU" in it })
    }

    @Test
    fun youtubeProviderUsesUulfLongFormFiltersShortsAndSupportsKeylessRss() {
        assertEquals(7, CoverConfig.DEFAULT_YOUTUBE_CHANNELS.size)
        assertTrue(CoverConfig.DEFAULT_YOUTUBE_CHANNELS.all { CoverConfig.isUcChannelId(it) })

        val channelJson = """
            {"items":[{"contentDetails":{"relatedPlaylists":{"uploads":"UUhandleUploads00000000"}}}]}
        """.trimIndent()
        val uulfPlaylistJson = """
            {"items":[
              {"snippet":{"title":"Full review 4K","resourceId":{"videoId":"vidMax"},"thumbnails":{
                "default":{"url":"https://i.ytimg.com/vi/vidMax/default.jpg","width":120,"height":90},
                "maxres":{"url":"https://i.ytimg.com/vi/vidMax/maxresdefault.jpg","width":1280,"height":720}
              }}},
              {"snippet":{"title":"Clip #shorts","resourceId":{"videoId":"vidTaggedShort"},"thumbnails":{
                "maxres":{"url":"https://i.ytimg.com/vi/vidTaggedShort/maxresdefault.jpg","width":1280,"height":720}
              }}},
              {"snippet":{"title":"Old 4:3 video","resourceId":{"videoId":"vid43Only"},"thumbnails":{
                "standard":{"url":"https://i.ytimg.com/vi/vid43Only/sddefault.jpg","width":640,"height":480},
                "high":{"url":"https://i.ytimg.com/vi/vid43Only/hqdefault.jpg","width":480,"height":360}
              }}}
            ]}
        """.trimIndent()
        val fallbackUuJson = """
            {"items":[
              {"snippet":{"title":"Short clip","resourceId":{"videoId":"fbShort"}}},
              {"snippet":{"title":"Long doc","resourceId":{"videoId":"fbLong"}}}
            ]}
        """.trimIndent()
        val fallbackVideosJson = """
            {"items":[
              {"id":"fbShort","snippet":{"title":"Short clip","thumbnails":{"maxres":{"url":"https://i.ytimg.com/vi/fbShort/maxresdefault.jpg","width":1280,"height":720}}},"contentDetails":{"duration":"PT2M59S"}},
              {"id":"fbLong","snippet":{"title":"Long doc","thumbnails":{"maxres":{"url":"https://i.ytimg.com/vi/fbLong/maxresdefault.jpg","width":1280,"height":720}}},"contentDetails":{"duration":"PT18M12S"}}
            ]}
        """.trimIndent()
        val popularJson = """
            {"items":[
              {"id":"popShort","snippet":{"title":"Quick #short","thumbnails":{"maxres":{"url":"https://i.ytimg.com/vi/popShort/maxresdefault.jpg","width":1280,"height":720}}},"contentDetails":{"duration":"PT55S"}},
              {"id":"pop3Min","snippet":{"title":"Exactly 3 min","thumbnails":{"maxres":{"url":"https://i.ytimg.com/vi/pop3Min/maxresdefault.jpg","width":1280,"height":720}}},"contentDetails":{"duration":"PT3M"}},
              {"id":"pop43","snippet":{"title":"Long but 4:3","thumbnails":{"standard":{"url":"https://i.ytimg.com/vi/pop43/sddefault.jpg","width":640,"height":480}}},"contentDetails":{"duration":"PT10M"}},
              {"id":"popOk","snippet":{"title":"Long 16:9 video","thumbnails":{"maxres":{"url":"https://i.ytimg.com/vi/popOk/maxresdefault.jpg","width":1280,"height":720}}},"contentDetails":{"duration":"PT14M20S"}}
            ]}
        """.trimIndent()
        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/">
              <entry>
                <yt:videoId>rssShort1</yt:videoId>
                <title>Vertical clip #Shorts</title>
                <link rel="alternate" href="https://www.youtube.com/shorts/rssShort1"/>
              </entry>
              <entry>
                <yt:videoId>rssLong01</yt:videoId>
                <title>Deep dive documentary</title>
                <link rel="alternate" href="https://www.youtube.com/watch?v=rssLong01"/>
                <media:description>Full length episode</media:description>
              </entry>
            </feed>
        """.trimIndent()

        val transport = FakeTransport({ url, _ ->
            when {
                "/youtube/v3/channels" in url -> HttpResult.Ok(channelJson)
                "playlistId=UULFfallbackChan00000000" in url -> HttpResult.HttpError(404)
                "playlistId=UUfallbackChan00000000" in url -> HttpResult.Ok(fallbackUuJson)
                "/youtube/v3/playlistItems" in url -> HttpResult.Ok(uulfPlaylistJson)
                "/youtube/v3/videos" in url && "id=" in url -> HttpResult.Ok(fallbackVideosJson)
                "/youtube/v3/videos" in url && "chart=mostPopular" in url -> HttpResult.Ok(popularJson)
                "www.youtube.com/feeds/videos.xml" in url -> HttpResult.Ok(atomXml)
                else -> HttpResult.HttpError(404)
            }
        })
        val provider = YouTubeCoversProvider(transport)

        val byHandle = provider.fetch(CoverConfig(youtubeApiKey = "yt-key", youtubeChannels = listOf("@mkbhd"))) as ProviderFetchResult.Ok
        assertEquals(1, byHandle.candidates.size)
        assertEquals("https://i.ytimg.com/vi/vidMax/maxresdefault.jpg", byHandle.candidates[0].imageUrl)
        assertTrue(transport.requestedUrls.any { "playlistId=UULFhandleUploads00000000" in it })

        val byId = provider.fetch(CoverConfig(youtubeApiKey = "yt-key", youtubeChannels = listOf("UCBJycsmduvYEL83R_U4JriQ"))) as ProviderFetchResult.Ok
        assertEquals(1, byId.candidates.size)
        assertTrue(transport.requestedUrls.any { "playlistId=UULFBJycsmduvYEL83R_U4JriQ" in it })

        val uuFallback = provider.fetch(CoverConfig(youtubeApiKey = "yt-key", youtubeChannels = listOf("UCfallbackChan00000000"))) as ProviderFetchResult.Ok
        assertEquals(listOf("yt:fbLong"), uuFallback.candidates.map { it.id })

        val popularFallback = provider.fetch(CoverConfig(youtubeApiKey = "yt-key", youtubeChannels = emptyList())) as ProviderFetchResult.Ok
        assertEquals(listOf("yt:popOk"), popularFallback.candidates.map { it.id })
        assertTrue(transport.requestedUrls.any { "part=snippet,contentDetails" in it && "chart=mostPopular" in it })

        val keylessRss = provider.fetch(CoverConfig(youtubeApiKey = "", youtubeChannels = listOf("UCBJycsmduvYEL83R_U4JriQ"))) as ProviderFetchResult.Ok
        assertEquals(listOf("yt:rssLong01"), keylessRss.candidates.map { it.id })
        assertEquals("https://i.ytimg.com/vi/rssLong01/maxresdefault.jpg", keylessRss.candidates[0].imageUrl)
        assertTrue(transport.requestedUrls.any { it.contains("www.youtube.com/feeds/videos.xml?playlist_id=UULFBJycsmduvYEL83R_U4JriQ") })
    }

    @Test
    fun globalMusicProviderFetchesGlobalAlbumsWithoutCountryRestriction() {
        val itunesJson = """
            {"results":[
              {"collectionId":1,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/Music/a/100x100bb.jpg"},
              {"collectionId":2,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/Music/b/100x100bb.jpg"}
            ]}
        """.trimIndent()
        val transport = FakeTransport({ url, _ ->
            if ("itunes.apple.com/search" in url) HttpResult.Ok(itunesJson) else HttpResult.HttpError(404)
        })
        val provider = GlobalMusicCoversProvider(transport)
        val result = provider.fetch(CoverConfig(musicQueries = listOf("Daft Punk"))) as ProviderFetchResult.Ok

        assertEquals(2, result.candidates.size)
        assertEquals(CoverAspect.SQUARE_ALBUM, result.candidates[0].aspect)
        assertTrue(result.candidates[0].imageUrl.endsWith("800x800bb.jpg"))
        assertTrue("Global music must not restrict country=DE", transport.requestedUrls.none { "country=" in it })
    }

    @Test
    fun httpsClientRejectsCleartextHttp() {
        val client = HttpsCoverTransport()
        val res = client.getText("http://example.com/test.json")
        assertTrue(res is HttpResult.NetworkError && res.reason == "cleartext_blocked")
        val dlTmp = File.createTempFile("kinotv-http-test", ".tmp")
        try {
            val dl = client.downloadToFile("http://example.com/pic.jpg", emptyMap(), dlTmp, 1024L)
            assertTrue(dl is HttpResult.NetworkError && dl.reason == "cleartext_blocked")
        } finally {
            dlTmp.delete()
        }
    }

    @Test
    fun diskCacheEnforcesLruBudgetAtomicCommitAndRejectsCorruptFiles() {
        val dir = Files.createTempDirectory("kinotv-cover-lru").toFile()
        try {
            val cache = CoverDiskCache(dir, maxBytes = 60_000L)

            // Reject corrupt bytes
            val corruptTmp = cache.newTempFile("bad")
            corruptTmp.writeBytes("not-an-image".toByteArray())
            assertNull(cache.commitDownloadedImage(corruptTmp, "img_bad.img"))
            assertFalse("Temp file must be deleted on rejection", corruptTmp.exists())

            // Commit valid images until LRU evicts the oldest
            val t1 = cache.newTempFile("a")
            writeSampleJpeg(t1, 800, 450, 0xFF203040.toInt(), 0xFF804020.toInt(), quality = 90)
            val f1 = cache.commitDownloadedImage(t1, "img_one.img")
            assertNotNull(f1)
            f1!!.setLastModified(1_000L)

            val t2 = cache.newTempFile("b")
            writeSampleJpeg(t2, 800, 450, 0xFF104030.toInt(), 0xFF20A080.toInt(), quality = 90)
            val f2 = cache.commitDownloadedImage(t2, "img_two.img")
            assertNotNull(f2)
            f2!!.setLastModified(2_000L)

            // Make image #2 oversized trigger by capping budget tightly
            val tightCache = CoverDiskCache(dir, maxBytes = f2.length() + 100L)
            val t3 = tightCache.newTempFile("c")
            writeSampleJpeg(t3, 640, 360, 0xFF401030.toInt(), 0xFFE05080.toInt(), quality = 85)
            tightCache.commitDownloadedImage(t3, "img_three.img")
            assertTrue("Cache must stay within budget", tightCache.totalImageBytes() <= tightCache.maxBytes)
            assertFalse("Oldest image must be evicted first", f1.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun repositoryHandles429BackoffCorruptFileAndProfileSwitchMidDownload() {
        val cfgDir = Files.createTempDirectory("kinotv-cfg-test").toFile()
        val cacheDir = Files.createTempDirectory("kinotv-repo-test").toFile()
        try {
            val storage = CoverConfigStorage(cfgDir)
            storage.save(CoverConfig(tmdbApiKey = "secret-tmdb-key", youtubeApiKey = "secret-yt-key"))
            val cache = CoverDiskCache(cacheDir)

            // 1. 429 cooldown
            val rateLimitedRepo = DynamicCoverRepository(
                configStorage = storage,
                diskCache = cache,
                transport = FakeTransport({ _, _ -> HttpResult.RateLimited(900L) }),
                mainHandler = null,
                nowMsProvider = { 10_000L }
            )
            rateLimitedRepo.requestForFocus(HeroRequestKey("home", "app:com.netflix.ninja", "ru", "DE", 1L))
            assertTrue(rateLimitedRepo.awaitIdleForTest())
            assertTrue(rateLimitedRepo.isProviderCoolingDown(CoverProviderKind.NETFLIX_TMDB))
            rateLimitedRepo.shutdown()

            // 2. Profile switch mid-download drops stale callback
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val callbacks = CopyOnWriteArrayList<HeroRequestKey>()
            val slowRepo = DynamicCoverRepository(
                configStorage = storage,
                diskCache = cache,
                transport = FakeTransport(
                    textHandler = { _, _ ->
                        entered.countDown()
                        release.await(2, TimeUnit.SECONDS)
                        HttpResult.Ok("""{"results":[{"collectionId":99,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/x/100x100bb.jpg"}]}""")
                    },
                    downloadHandler = { _, dest ->
                        writeSampleJpeg(dest, 600, 600, 0xFF102050.toInt(), 0xFF50A0FF.toInt())
                        HttpResult.Ok(dest.length())
                    }
                ),
                mainHandler = null,
                onCoverUpdated = { callbacks.add(it) }
            )
            slowRepo.setActiveProfile("p1")
            slowRepo.requestForFocus(HeroRequestKey("p1", "local:yt_music", "ru", "DE", 1L))
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            slowRepo.setActiveProfile("p2")
            release.countDown()
            assertTrue(slowRepo.awaitIdleForTest())
            assertTrue("Stale profile callback must be dropped", callbacks.isEmpty())
            slowRepo.shutdown()

            // 3. Corrupted cached file triggers cleanup & fallback in HeroBackdropRenderer
            val badFile = File(cacheDir, "img_corrupt.img").apply { writeText("corrupt") }
            var deleted: File? = null
            val bmp = HeroBackdropRenderer.render(
                localizedCtx("ru"),
                HeroView.HeroSpec(
                    cacheKey = "cover:app:com.netflix.ninja:bad",
                    wallpaperId = "builtin:dusk",
                    visualKind = HeroVisualKind.DYNAMIC_COVER,
                    localCoverFile = badFile,
                    localCoverAspect = CoverAspect.WIDESCREEN_16_9
                ),
                iconLoader = null,
                onCorruptCover = { f -> deleted = f; f.delete() }
            )
            assertNotNull("Fallback bitmap must be returned", bmp)
            assertEquals(badFile, deleted)
            assertFalse("Corrupted file must be deleted", badFile.exists())
        } finally {
            cfgDir.deleteRecursively()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun coverConfigStorageRoundTripAndDropInImportNeverLeakSecrets() {
        val privDir = Files.createTempDirectory("kinotv-priv").toFile()
        val dropDir = Files.createTempDirectory("kinotv-drop").toFile()
        try {
            val storage = CoverConfigStorage(privDir, dropDir)
            val absent = storage.importFromDropIn()
            assertFalse(absent.imported)
            assertFalse(absent.invalidOrUnreadable)
            File(dropDir, CoverConfigStorage.DROPIN_FILENAME).writeText("not json")
            val invalid = storage.importFromDropIn()
            assertFalse(invalid.imported)
            assertTrue(invalid.invalidOrUnreadable)
            File(dropDir, CoverConfigStorage.DROPIN_FILENAME).writeText(
                """{"tmdbApiKey":"SUPER_SECRET_TMDB","youtubeApiKey":"SUPER_SECRET_YT","youtubeChannels":["@mkbhd","@veritasium"],"region":"de","refreshHours":10}"""
            )
            val result = storage.importFromDropIn()
            assertTrue(result.imported)
            assertTrue(result.hasTmdbKey)
            assertTrue(result.hasYoutubeKey)
            assertEquals(2, result.channelCount)
            assertFalse(result.toString().contains("SUPER_SECRET"))

            val loaded = storage.load()
            assertEquals("SUPER_SECRET_TMDB", loaded.tmdbApiKey)
            assertEquals("DE", loaded.region)
            assertEquals(10, loaded.refreshHours)
            assertEquals(listOf("@mkbhd", "@veritasium"), loaded.youtubeChannels)
        } finally {
            privDir.deleteRecursively()
            dropDir.deleteRecursively()
        }
    }

    @Test
    fun renderM611bVisualScreenshots() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val dir = File("/tmp/kinotv_m611b_shots").apply { mkdirs() }
        val cfgDir = Files.createTempDirectory("kinotv-shot-cfg").toFile()
        val cacheDir = Files.createTempDirectory("kinotv-shot-cache").toFile()

        try {
            val storage = CoverConfigStorage(cfgDir)
            storage.save(
                CoverConfig(
                    tmdbEnabled = true,
                    youtubeEnabled = true,
                    musicEnabled = true,
                    tmdbApiKey = "demo-tmdb",
                    youtubeApiKey = "demo-yt",
                    youtubeChannels = listOf("@mkbhd", "@Veritasium")
                )
            )
            val cache = CoverDiskCache(cacheDir)

            val netflixFile = File(cacheDir, "img_netflix_demo.img").also {
                writeCinematicPoster(it, 1280, 720, 0xFF0A1628.toInt(), 0xFF8C1D2F.toInt(), 0xFFE58C45.toInt())
            }
            val ytFile = File(cacheDir, "img_yt_demo.img").also {
                writeCinematicPoster(it, 1280, 720, 0xFF0C2233.toInt(), 0xFF196E88.toInt(), 0xFF56D4C2.toInt())
            }
            val albumFile = File(cacheDir, "img_album_demo.img").also {
                writeAlbumArtSample(it, 800)
            }

            cache.writeFeed(
                cache.feedFileName("tmdb", "home", "ru", "DE"),
                dev.kinotv.launcher.storage.CachedFeed(
                    System.currentTimeMillis(),
                    listOf(dev.kinotv.launcher.storage.CachedCoverEntry("tmdb:tv:1", "https://example.com/n.jpg", netflixFile.name, CoverAspect.WIDESCREEN_16_9, "TMDB · JustWatch", 1280, 720))
                )
            )
            cache.writeFeed(
                cache.feedFileName("youtube", "home", "ru", "DE"),
                dev.kinotv.launcher.storage.CachedFeed(
                    System.currentTimeMillis(),
                    listOf(dev.kinotv.launcher.storage.CachedCoverEntry("yt:1", "https://example.com/y.jpg", ytFile.name, CoverAspect.WIDESCREEN_16_9, "YouTube", 1280, 720))
                )
            )
            cache.writeFeed(
                cache.feedFileName("music", "home", "ru", "GLOBAL"),
                dev.kinotv.launcher.storage.CachedFeed(
                    System.currentTimeMillis(),
                    listOf(dev.kinotv.launcher.storage.CachedCoverEntry("music:1", "https://example.com/m.jpg", albumFile.name, CoverAspect.SQUARE_ALBUM, "iTunes Search", 800, 800))
                )
            )

            val repo = DynamicCoverRepository(
                configStorage = storage,
                diskCache = cache,
                transport = FakeTransport({ _, _ -> HttpResult.NetworkError("offline") }),
                mainHandler = null,
                networkAllowed = { false }
            )
            var scheduled = -1
            repo.forceRefreshAll("home", "ru") { scheduled = it }
            assertTrue(repo.awaitIdleForTest())
            assertEquals(0, scheduled)
            Theme.init(ctx)
            val stage = StageLayout(ctx)
            val imgCache = ImageCache()
            val loader = AppIconLoader(ctx, imgCache, queryPackageManager = false)
            val scene = SceneHost(ctx, stage, strFor(ctx), strFmtFor(ctx), { null to false }, imgCache, loader, repo)

            fun renderShot(state: UiState, name: String) {
                state.heroKey?.let { key ->
                    repo.requestForFocus(HeroRequestKey(state.activeLayout.activeProfile, key, state.activeLayout.locale, "DE", state.heroRevision))
                    assertTrue(repo.awaitIdleForTest())
                }
                val model = RenderModelMapper.map(state, red, "21:41", "Среда, 30 декабря", coverLookup = repo::peekResolvedCover)
                scene.render(model, routeChanged = true, snapAnimations = true)
                val main = Shadows.shadowOf(Looper.getMainLooper())
                repeat(4) {
                    MediaWorkPool.awaitIdle()
                    main.idle()
                }
                val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
                stage.measure(spec(1920), spec(1080))
                stage.layout(0, 0, 1920, 1080)
                val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
                stage.draw(Canvas(bmp))
                val out = File(dir, "$name.png")
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                assertTrue("Missing screenshot: $out", out.exists() && out.length() > 1024L)
            }

            renderShot(
                baseState("app:com.netflix.ninja").copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", ItemId.app("com.netflix.ninja"))))),
                "M611b_S02_netflix_tmdb_16x9"
            )
            renderShot(
                baseState("app:com.amazon.firetv.youtube").copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin1", ItemId.app("com.amazon.firetv.youtube")), preferredCol = 1))),
                "M611b_S02_youtube_channel_16x9"
            )
            renderShot(
                baseState(ItemId.LOCAL_YT_MUSIC.raw).copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin2", ItemId.LOCAL_YT_MUSIC), preferredCol = 2))),
                "M611b_S02_ytmusic_global_album_cover"
            )
            renderShot(
                baseState().copy(
                    settingsDetailRow = 13,
                    stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value0")))
                ),
                "M611b_S11_covers_settings_subpage"
            )

            repo.shutdown()
        } finally {
            cfgDir.deleteRecursively()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun m611g_providersCapAt12WithoutExtraRequests() {
        val tmdbMovies = (1..10).joinToString(",") {
            """{"id":$it,"backdrop_path":"/m$it.jpg","release_date":"2026-09-01"}"""
        }
        val tmdbTv = (1..10).joinToString(",") {
            """{"id":${100 + it},"backdrop_path":"/t$it.jpg","first_air_date":"2026-09-01"}"""
        }
        val tmdbTransport = FakeTransport({ url, _ ->
            when {
                "/discover/movie" in url -> HttpResult.Ok("""{"results":[$tmdbMovies]}""")
                "/discover/tv" in url -> HttpResult.Ok("""{"results":[$tmdbTv]}""")
                else -> HttpResult.HttpError(404)
            }
        })
        val tmdbRes = TmdbNetflixProvider(tmdbTransport, todayIsoProvider = { "2026-12-30" })
            .fetch(CoverConfig(tmdbApiKey = "k"), "ru") as ProviderFetchResult.Ok
        assertEquals(12, tmdbRes.candidates.size)
        assertEquals("TMDB must stay at 2 requests (movie + tv page 1)", 2, tmdbTransport.requestedUrls.size)

        val ytPopular = (1..15).joinToString(",") {
            """{"id":"v$it","snippet":{"title":"Video $it","thumbnails":{"maxres":{"url":"https://i.ytimg.com/vi/v$it/maxresdefault.jpg","width":1280,"height":720}}},"contentDetails":{"duration":"PT10M"}}"""
        }
        val ytTransport = FakeTransport({ _, _ -> HttpResult.Ok("""{"items":[$ytPopular]}""") })
        val ytRes = YouTubeCoversProvider(ytTransport)
            .fetch(CoverConfig(youtubeApiKey = "k", youtubeChannels = emptyList())) as ProviderFetchResult.Ok
        assertEquals(12, ytRes.candidates.size)
        assertEquals("YouTube popular must stay at 1 request", 1, ytTransport.requestedUrls.size)
        assertTrue(ytTransport.requestedUrls.single().contains("part=snippet,contentDetails"))

        var musicQueryCount = 0
        val musicTransport = FakeTransport({ _, _ ->
            val qIdx = ++musicQueryCount
            val items = (1..3).joinToString(",") {
                val id = qIdx * 10 + it
                """{"collectionId":$id,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/$id/100x100bb.jpg"}"""
            }
            HttpResult.Ok("""{"results":[$items]}""")
        })
        val musicRes = GlobalMusicCoversProvider(musicTransport)
            .fetch(CoverConfig(musicQueries = (1..8).map { "artist$it" })) as ProviderFetchResult.Ok
        assertEquals(12, musicRes.candidates.size)
        assertTrue("Music must stay at <= 6 queries, got ${musicTransport.requestedUrls.size}", musicTransport.requestedUrls.size <= 6)
        assertEquals("4 queries x 3 results should stop early at 12 items", 4, musicTransport.requestedUrls.size)
    }

    @Test
    fun widescreen16x9ValidationRejectsShortsPillarboxLetterboxAndSkipsToNext() {
        val dir = Files.createTempDirectory("yt-16x9-check").toFile()
        val cfgDir = Files.createTempDirectory("yt-16x9-cfg").toFile()
        try {
            val cache = CoverDiskCache(dir)

            // 1. Vertical 9:16 rejected
            val vert = cache.newTempFile("vert").also {
                writeSampleJpeg(it, 720, 1280, 0xFF204080.toInt(), 0xFFD06040.toInt())
            }
            assertNull(cache.commitDownloadedImageDetailed(vert, "img_vert.img", 640, 360, requireWidescreen16x9 = true))

            // 2. 4:3 rejected
            val fourThree = cache.newTempFile("43").also {
                writeSampleJpeg(it, 640, 480, 0xFF204080.toInt(), 0xFFD06040.toInt())
            }
            assertNull(cache.commitDownloadedImageDetailed(fourThree, "img_43.img", 640, 360, requireWidescreen16x9 = true))

            // 3. 16:9 with black vertical pillarboxes (Short embedded in 1280x720) rejected
            val pillar = cache.newTempFile("pillar").also { f ->
                val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(Color.BLACK)
                val p = Paint().apply { color = 0xFFE07040.toInt() }
                c.drawRect(440f, 0f, 840f, 720f, p)
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bmp.recycle()
            }
            assertNull(cache.commitDownloadedImageDetailed(pillar, "img_pillar.img", 640, 360, requireWidescreen16x9 = true))

            // 4. 16:9 with black top/bottom letterbox bars rejected
            val letter = cache.newTempFile("letter").also { f ->
                val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(Color.BLACK)
                val p = Paint().apply { color = 0xFF40A0E0.toInt() }
                c.drawRect(0f, 100f, 1280f, 620f, p)
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                bmp.recycle()
            }
            assertNull(cache.commitDownloadedImageDetailed(letter, "img_letter.img", 640, 360, requireWidescreen16x9 = true))

            // 5. Clean 16:9 accepted
            val clean = cache.newTempFile("clean").also {
                writeSampleJpeg(it, 1280, 720, 0xFF1A2240.toInt(), 0xFFD94A5A.toInt())
            }
            assertNotNull(cache.commitDownloadedImageDetailed(clean, "img_clean.img", 640, 360, requireWidescreen16x9 = true))

            // 6. Keyless repository automatically skips pillarboxed 1st entry to clean 2nd entry
            val atomXml = """
                <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015">
                  <entry><yt:videoId>badPillar1</yt:videoId><title>First</title><link rel="alternate" href="https://www.youtube.com/watch?v=badPillar1"/></entry>
                  <entry><yt:videoId>goodClean2</yt:videoId><title>Second</title><link rel="alternate" href="https://www.youtube.com/watch?v=goodClean2"/></entry>
                </feed>
            """.trimIndent()
            val transport = FakeTransport(
                textHandler = { _, _ -> HttpResult.Ok(atomXml) },
                downloadHandler = { url, dest ->
                    if ("badPillar1" in url) {
                        val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
                        val c = Canvas(bmp)
                        c.drawColor(Color.BLACK)
                        c.drawRect(440f, 0f, 840f, 720f, Paint().apply { color = 0xFF33BB77.toInt() })
                        dest.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                        bmp.recycle()
                    } else {
                        writeSampleJpeg(dest, 1280, 720, 0xFF1A3050.toInt(), 0xFFE08040.toInt())
                    }
                    HttpResult.Ok(dest.length())
                }
            )
            val storage = CoverConfigStorage(cfgDir)
            storage.save(CoverConfig(youtubeApiKey = "", youtubeChannels = listOf("UCBJycsmduvYEL83R_U4JriQ")))
            val repoCache = CoverDiskCache(File(dir, "repo"))
            val repo = DynamicCoverRepository(storage, repoCache, transport, mainHandler = null)
            try {
                assertTrue(repo.awaitIdleForTest())
                assertTrue(repo.summary().hasKeylessYoutube)
                repo.requestForFocus(HeroRequestKey("home", "app:com.amazon.firetv.youtube", "ru", "DE", 1))
                assertTrue(repo.awaitIdleForTest())
                val resolved = repo.peekResolvedCover("home", "app:com.amazon.firetv.youtube", "ru", "DE")
                assertNotNull(resolved)
                assertEquals("yt:goodClean2", resolved?.entryId)
            } finally {
                repo.shutdown()
            }
        } finally {
            dir.deleteRecursively()
            cfgDir.deleteRecursively()
        }
    }

    @Test
    fun m611g_diskCacheProtectsDisplayedAndTransitioningFilesAndVersionsBytes() {
        val dir = Files.createTempDirectory("m611g-disk").toFile()
        try {
            val t1File = File(dir, "tmp_src1.tmp").also {
                writeSampleJpeg(it, 640, 360, 0xFF102030.toInt(), 0xFF405060.toInt(), quality = 90)
            }
            val size1 = t1File.length()
            val cache = CoverDiskCache(dir, maxBytes = size1 * 2 + 500L)

            val v1 = cache.commitDownloadedImageDetailed(t1File, "img_a.img")
            assertNotNull(v1)
            val v1Hash = v1!!.contentVersion
            assertTrue(v1Hash.length == 24)

            val t2File = cache.newTempFile("b").also {
                writeSampleJpeg(it, 640, 360, 0xFF502010.toInt(), 0xFF804020.toInt(), quality = 90)
            }
            val v2 = cache.commitDownloadedImageDetailed(t2File, "img_b.img", protectedFileNames = setOf("img_a.img"))
            assertNotNull(v2)
            assertTrue(File(dir, "img_a.img").exists())
            assertTrue(File(dir, "img_b.img").exists())

            val t3File = cache.newTempFile("c").also {
                writeSampleJpeg(it, 640, 360, 0xFF106020.toInt(), 0xFF209040.toInt(), quality = 90)
            }
            val rejected = cache.commitDownloadedImageDetailed(t3File, "img_c.img", protectedFileNames = setOf("img_a.img", "img_b.img"))
            assertNull("Protected files must prevent committing oversized 3rd image", rejected)
            assertFalse("Rejected temp file must be deleted", t3File.exists())
            assertTrue(File(dir, "img_a.img").exists())
            assertTrue(File(dir, "img_b.img").exists())

            val t3Retry = cache.newTempFile("c2").also {
                writeSampleJpeg(it, 640, 360, 0xFF106020.toInt(), 0xFF209040.toInt(), quality = 90)
            }
            val v3 = cache.commitDownloadedImageDetailed(t3Retry, "img_c.img", protectedFileNames = setOf("img_b.img"))
            assertNotNull(v3)
            assertFalse("Unprotected oldest img_a should be evicted", File(dir, "img_a.img").exists())
            assertTrue("Protected img_b must stay", File(dir, "img_b.img").exists())

            val sameBytes = cache.newTempFile("b_same").also {
                writeSampleJpeg(it, 640, 360, 0xFF502010.toInt(), 0xFF804020.toInt(), quality = 90)
            }
            val v2Same = cache.commitDownloadedImageDetailed(sameBytes, "img_b.img")
            assertEquals(v2!!.contentVersion, v2Same!!.contentVersion)

            val newBytes = cache.newTempFile("b_new").also {
                writeSampleJpeg(it, 640, 360, 0xFF991122.toInt(), 0xFF11AAFF.toInt(), quality = 90)
            }
            val v2Changed = cache.commitDownloadedImageDetailed(newBytes, "img_b.img")
            assertTrue(v2Changed!!.contentVersion != v2.contentVersion)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun m611g_repositoryPreloadsAtMostOneNextHydratesExpiredOfflineAndIsolatesCorruptEntry() {
        val cfgDir = Files.createTempDirectory("m611g-cfg").toFile()
        val cacheDir = Files.createTempDirectory("m611g-repo").toFile()
        try {
            val storage = CoverConfigStorage(cfgDir)
            storage.save(CoverConfig(musicQueries = listOf("one")))
            val cache = CoverDiskCache(cacheDir)
            val downloaded = CopyOnWriteArrayList<String>()
            var nowMs = 1_000_000L

            val json12 = (1..12).joinToString(",") {
                """{"collectionId":$it,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/item$it/100x100bb.jpg"}"""
            }
            val transport = FakeTransport(
                textHandler = { _, _ -> HttpResult.Ok("""{"results":[$json12]}""") },
                downloadHandler = { url, dest ->
                    downloaded.add(url)
                    writeSampleJpeg(dest, 400, 400, 0xFF102030.toInt(), (0xFF000000.toInt() or (url.hashCode() and 0xFFFFFF)), quality = 85)
                    HttpResult.Ok(dest.length())
                }
            )
            val repo = DynamicCoverRepository(
                configStorage = storage,
                diskCache = cache,
                transport = transport,
                mainHandler = null,
                nowMsProvider = { nowMs }
            )
            assertTrue(repo.awaitIdleForTest())

            val req1 = HeroRequestKey("home", "local:yt_music", "ru", "DE", 1L)
            repo.requestForFocus(req1)
            assertTrue(repo.awaitIdleForTest())
            assertEquals("Expected strictly 2 downloads (current + 1 next), got $downloaded", 2, downloaded.size)
            val snap = repo.peekPool("home", CoverProviderKind.YOUTUBE_MUSIC, "ru", "GLOBAL")!!
            assertEquals(12, snap.entries.size)
            assertEquals(2, snap.entries.count { it.ready })
            assertTrue(snap.entries[0].ready && snap.entries[1].ready)
            assertFalse(snap.entries[2].ready)

            val file1 = repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "GLOBAL", "music:1")!!.file
            repo.invalidateMemoryForFile(file1.name)
            assertTrue(repo.awaitIdleForTest())
            assertNull(repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "GLOBAL", "music:1"))
            assertNotNull(repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "GLOBAL", "music:2"))
            repo.shutdown()

            nowMs += 48 * 3_600_000L
            val offlineTransport = FakeTransport(
                textHandler = { _, _ -> throw AssertionError("No network allowed offline") },
                downloadHandler = { _, _ -> throw AssertionError("No download allowed offline") }
            )
            val offlineRepo = DynamicCoverRepository(
                configStorage = storage,
                diskCache = cache,
                transport = offlineTransport,
                mainHandler = null,
                networkAllowed = { false },
                nowMsProvider = { nowMs }
            )
            assertTrue(offlineRepo.awaitIdleForTest())
            offlineRepo.requestForFocus(HeroRequestKey("home", "local:yt_music", "ru", "DE", 2L))
            assertTrue(offlineRepo.awaitIdleForTest())
            assertEquals("music:2", offlineRepo.peekResolvedCover("home", "local:yt_music", "ru", "GLOBAL")?.entryId)
            offlineRepo.shutdown()
        } finally {
            cfgDir.deleteRecursively()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun m611g_forceRefreshDetectsReplacedBytesAndLeavesUnchangedVersion() {
        val cfgDir = Files.createTempDirectory("m611g-ver-cfg").toFile()
        val cacheDir = Files.createTempDirectory("m611g-ver-cache").toFile()
        try {
            val storage = CoverConfigStorage(cfgDir)
            storage.save(CoverConfig(musicQueries = listOf("one")))
            val cache = CoverDiskCache(cacheDir)
            var colorToggle = false
            val transport = FakeTransport(
                textHandler = { _, _ ->
                    HttpResult.Ok("""{"results":[{"collectionId":7,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/same/100x100bb.jpg"}]}""")
                },
                downloadHandler = { _, dest ->
                    val c = if (colorToggle) 0xFFEE2233.toInt() else 0xFF1155CC.toInt()
                    writeSampleJpeg(dest, 400, 400, c, 0xFF000000.toInt(), quality = 90)
                    HttpResult.Ok(dest.length())
                }
            )
            val repo = DynamicCoverRepository(storage, cache, transport, mainHandler = null)
            assertTrue(repo.awaitIdleForTest())
            val req = HeroRequestKey("home", "local:yt_music", "ru", "DE", 1L)
            repo.requestForFocus(req, selectedEntryId = "music:7")
            assertTrue(repo.awaitIdleForTest())
            val v1 = repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "GLOBAL", "music:7")!!.contentVersion
            assertTrue(v1.isNotEmpty())

            repo.requestForFocus(req, forceRefresh = true, selectedEntryId = "music:7")
            assertTrue(repo.awaitIdleForTest())
            val vSame = repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "GLOBAL", "music:7")!!.contentVersion
            assertEquals(v1, vSame)

            colorToggle = true
            repo.requestForFocus(req, forceRefresh = true, selectedEntryId = "music:7")
            assertTrue(repo.awaitIdleForTest())
            val vChanged = repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "GLOBAL", "music:7")!!.contentVersion
            assertTrue("Expected contentVersion change on byte replacement", vChanged != v1)
            repo.shutdown()
        } finally {
            cfgDir.deleteRecursively()
            cacheDir.deleteRecursively()
        }
    }

    companion object {
        private fun writeSampleJpeg(file: File, w: Int, h: Int, c0: Int, c1: Int, quality: Int = 85) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val p = Paint().apply {
                shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), c0, c1, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            bmp.recycle()
        }

        private fun writeCinematicPoster(file: File, w: Int, h: Int, dark: Int, mid: Int, glow: Int) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bg = Paint().apply {
                shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(dark, mid, dark), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
            val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(w * 0.62f, h * 0.34f, w * 0.42f, glow, 0x00000000, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), sun)
            val ridge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55040812 }
            val path = android.graphics.Path().apply {
                moveTo(0f, h * 0.72f)
                lineTo(w * 0.25f, h * 0.50f)
                lineTo(w * 0.48f, h * 0.66f)
                lineTo(w * 0.76f, h * 0.44f)
                lineTo(w.toFloat(), h * 0.68f)
                lineTo(w.toFloat(), h.toFloat())
                lineTo(0f, h.toFloat())
                close()
            }
            canvas.drawPath(path, ridge)
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bmp.recycle()
        }

        private fun writeAlbumArtSample(file: File, size: Int) {
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bg = Paint().apply {
                shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), intArrayOf(0xFF1F1642.toInt(), 0xFF7B2CBF.toInt(), 0xFFFF5D8F.toInt()), null, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bg)
            val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(size * 0.5f, size * 0.46f, size * 0.34f, intArrayOf(0xFFFFD166.toInt(), 0xFFEF476F.toInt(), 0xFF240046.toInt()), null, Shader.TileMode.CLAMP)
            }
            canvas.drawCircle(size * 0.5f, size * 0.46f, size * 0.32f, disc)
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 10f
                color = 0xAAFFFFFF.toInt()
            }
            canvas.drawCircle(size * 0.5f, size * 0.46f, size * 0.14f, ring)
            val horizon = Paint().apply { color = 0x8810002B.toInt() }
            canvas.drawRect(0f, size * 0.72f, size.toFloat(), size.toFloat(), horizon)
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bmp.recycle()
        }
    }
}
