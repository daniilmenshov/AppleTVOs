package dev.kinotv.launcher

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.CoverPoolSlot
import dev.kinotv.core.model.CoverPoolSnapshot
import dev.kinotv.core.model.CoverProviderKind
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.ports.AppOpener
import dev.kinotv.core.ports.Catalog
import dev.kinotv.core.ports.Clock
import dev.kinotv.core.ports.ReceiverPort
import dev.kinotv.core.ports.StateStore
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.network.CoverHttpTransport
import dev.kinotv.launcher.network.DynamicCoverRepository
import dev.kinotv.launcher.network.HttpResult
import dev.kinotv.launcher.storage.CachedCoverEntry
import dev.kinotv.launcher.storage.CachedFeed
import dev.kinotv.launcher.storage.CoverAspect
import dev.kinotv.launcher.storage.CoverConfig
import dev.kinotv.launcher.storage.CoverConfigStorage
import dev.kinotv.launcher.storage.CoverDiskCache
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.system.LaunchResolver
import dev.kinotv.launcher.system.SettingsGateway
import dev.kinotv.launcher.ui.HeroRequestKey
import dev.kinotv.launcher.ui.HeroVisualKind
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.ResolvedDiskCover
import dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer
import dev.kinotv.launcher.ui.widgets.HeroView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611gCoverRotationLifecycleTest {

    private val netflixId = ItemId.app("com.netflix.ninja")
    private val youtubeId = ItemId.app("com.amazon.firetv.youtube")
    private val settingsId = ItemId.LOCAL_SETTINGS

    private fun testItems(): List<Item> = listOf(
        Item(netflixId, "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "red"),
        Item(youtubeId, "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "red"),
        Item(settingsId, "Settings", null, true, "local:settings", ItemCategory.LOCAL, "slate")
    )

    private fun homeState(
        heroKey: String = netflixId.raw,
        reduceMotion: Boolean = false,
        systemAnimatorScale: Float = 1f
    ): UiState {
        val base = Layout.safeDefault("ru", onboarded = true)
        val p = base.currentProfile().copy(pins = listOf(netflixId, youtubeId, settingsId, null, null, null))
        val layout = base.copy(
            profiles = listOf(p),
            activeProfile = p.id,
            appearance = base.appearance.copy(reduceMotion = reduceMotion)
        )
        return UiState.initial(
            layout,
            Capabilities(isDebugBuild = true, systemAnimatorScale = systemAnimatorScale)
        ).copy(
            items = testItems(),
            stateLoaded = true,
            catalogLoaded = true,
            isResumed = true,
            isVisible = true,
            heroKey = heroKey,
            heroRevision = 1L,
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", netflixId)))
        )
    }

    private fun writeImageFile(file: File, w: Int, h: Int, color: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            bmp.compress(format, 90, out)
        }
        bmp.recycle()
        return file
    }

    private fun encodeJpegBytes(w: Int, h: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    private fun drawHero(hero: HeroView) {
        hero.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY)
        )
        hero.layout(0, 0, 1280, 720)
        val canvasBmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        hero.draw(Canvas(canvasBmp))
        canvasBmp.recycle()
    }

    private fun withSyncMediaPool(block: () -> Unit) {
        val prev = MediaWorkPool.runSynchronously
        MediaWorkPool.runSynchronously = true
        try {
            block()
        } finally {
            MediaWorkPool.runSynchronously = prev
        }
    }

    private fun createEffectRunner(
        dispatched: MutableList<Action>,
        clock: Clock
    ): EffectRunner {
        val ctx = RuntimeEnvironment.getApplication()
        val store = object : StateStore {
            override fun read(): Layout = Layout.safeDefault(onboarded = true)
            override fun commit(next: Layout): Result<Unit> = Result.success(Unit)
        }
        val catalog = object : Catalog {
            override fun list(locale: String): List<Item> = emptyList()
        }
        val opener = object : AppOpener {
            override fun open(id: ItemId): Result<Unit> = Result.success(Unit)
        }
        val receiverPort = object : ReceiverPort {
            override fun snapshot() = ReceiverSnapshot()
            override fun probeLocalStatus() = ReceiverSnapshot()
            override fun setMode(mode: ReceiverMode, requestId: Long) = Result.success(Unit)
            override fun reject(sessionId: String, requestId: Long, reason: String) = Result.success(Unit)
            override fun stop(sessionId: String, requestId: Long) = Result.success(Unit)
            override fun openSettings() = Result.success(Unit)
            override fun openSessionUi() = Result.success(Unit)
            override fun setLocale(locale: String) {}
            override fun startObserving(onSnapshot: (ReceiverSnapshot) -> Unit, onDisconnected: (String) -> Unit) {}
            override fun stopObserving() {}
        }
        return EffectRunner(
            stateStore = store,
            catalog = catalog,
            appOpener = opener,
            launchResolver = LaunchResolver(ctx),
            settingsGateway = SettingsGateway(ctx),
            receiverPort = receiverPort,
            onApplyLocale = {},
            onFinishActivity = {},
            dispatch = { dispatched.add(it) },
            mainHandler = Handler(Looper.getMainLooper()),
            clock = clock
        )
    }

    @Test
    fun visibleFrameStarts9sTimerAndEffectRunnerEnforcesSingleCancellableTimer() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-timer").toFile()
        val nowMs = AtomicLong(1_000L)
        val clock = Clock { nowMs.get() }
        val dispatched = mutableListOf<Action>()
        val runner = createEffectRunner(dispatched, clock)
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val file1 = writeImageFile(File(root, "c1.jpg"), 320, 180, Color.RED)
            val hero = HeroView(ctx, ImageCache(), clock = clock)
            val visibleEvents = mutableListOf<Triple<Long, String, Long>>()
            hero.onCoverFrameVisible = { gen, entryId, _, ts ->
                visibleEvents.add(Triple(gen, entryId, ts))
            }

            hero.setHeroSpec(
                HeroView.HeroSpec(
                    cacheKey = "cover:app:com.netflix.ninja:e1:v1",
                    wallpaperId = "builtin:dusk",
                    visualKind = HeroVisualKind.DYNAMIC_COVER,
                    localCoverFile = file1,
                    localCoverAspect = CoverAspect.WIDESCREEN_16_9,
                    coverEntryId = "e1",
                    coverContentVersion = "v1",
                    rotationGeneration = 7L
                ),
                reduceMotion = true,
                systemAnimatorScale = 0f
            )
            // Timer MUST NOT start on load before first visible onDraw.
            assertTrue(visibleEvents.isEmpty())

            nowMs.set(2_500L)
            drawHero(hero)
            assertEquals(listOf(Triple(7L, "e1", 2_500L)), visibleEvents)

            // Redraw with same generation/key must NOT duplicate callback.
            nowMs.set(3_000L)
            drawHero(hero)
            assertEquals(1, visibleEvents.size)

            // EffectRunner enforces at most one active cancellable timer.
            val looper = Shadows.shadowOf(Looper.getMainLooper())
            runner.execute(listOf(Effect.ScheduleCoverRotation(generation = 1L, delayMs = 9_000L)))
            runner.execute(listOf(Effect.ScheduleCoverRotation(generation = 2L, delayMs = 9_000L)))
            nowMs.set(12_000L)
            looper.idleFor(9_000L, TimeUnit.MILLISECONDS)
            val ticks = dispatched.filterIsInstance<Action.CoverRotationTick>()
            assertEquals(1, ticks.size)
            assertEquals(2L, ticks[0].generation)
            assertEquals(12_000L, ticks[0].nowMs)

            // CancelCoverRotation & CancelWork & shutdown stop pending ticks.
            dispatched.clear()
            runner.execute(listOf(Effect.ScheduleCoverRotation(generation = 3L, delayMs = 9_000L)))
            runner.execute(listOf(Effect.CancelCoverRotation))
            looper.idleFor(10_000L, TimeUnit.MILLISECONDS)
            assertTrue(dispatched.isEmpty())

            runner.execute(listOf(Effect.ScheduleCoverRotation(generation = 4L, delayMs = 9_000L)))
            runner.execute(listOf(Effect.CancelWork))
            looper.idleFor(10_000L, TimeUnit.MILLISECONDS)
            assertTrue(dispatched.isEmpty())

            runner.execute(listOf(Effect.ScheduleCoverRotation(generation = 5L, delayMs = 9_000L)))
            runner.shutdown()
            looper.idleFor(10_000L, TimeUnit.MILLISECONDS)
            assertTrue(dispatched.isEmpty())
        } finally {
            runner.shutdown()
            root.deleteRecursively()
        }
    }

    @Test
    fun delayedSecondFrameArmsRemainingOrTransitionsImmediately() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-delayed").toFile()
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val reducer = KinoReducer()
            val f1 = writeImageFile(File(root, "e1.jpg"), 320, 180, Color.BLUE)
            val nowMs = AtomicLong(1_000L)
            val hero = HeroView(ctx, ImageCache(), clock = Clock { nowMs.get() })
            var st = reducer.reduce(homeState(), Action.HeroReady(1L, netflixId.raw)).next
            st = reducer.reduce(
                st,
                Action.CoverPoolUpdated(
                    CoverPoolSnapshot(
                        profileId = st.activeLayout.activeProfile,
                        provider = CoverProviderKind.NETFLIX_TMDB,
                        locale = "ru",
                        region = "DE",
                        cacheEpoch = 0L,
                        entries = listOf(
                            CoverPoolSlot("e1", ready = true, contentVersion = "v1"),
                            CoverPoolSlot("e2", ready = false, contentVersion = "")
                        )
                    ),
                    nowMs = nowMs.get()
                )
            ).next

            hero.onCoverFrameVisible = { gen, entryId, ver, ts ->
                val tr = reducer.reduce(st, Action.CoverFrameVisible(gen, entryId, ver, ts))
                st = tr.next
                assertTrue(tr.effects.none { it is Effect.ScheduleCoverRotation })
            }
            hero.setHeroSpec(
                HeroView.HeroSpec(
                    cacheKey = "cover:app:com.netflix.ninja:e1:v1",
                    wallpaperId = "builtin:dusk",
                    visualKind = HeroVisualKind.DYNAMIC_COVER,
                    localCoverFile = f1,
                    localCoverAspect = CoverAspect.WIDESCREEN_16_9,
                    coverEntryId = "e1",
                    coverContentVersion = "v1",
                    rotationGeneration = st.coverRotation.generation
                ),
                reduceMotion = true,
                systemAnimatorScale = 0f
            )
            drawHero(hero)
            assertEquals(1_000L, st.coverRotation.shownAtMs)

            val readyPool = CoverPoolSnapshot(
                profileId = st.activeLayout.activeProfile,
                provider = CoverProviderKind.NETFLIX_TMDB,
                locale = "ru",
                region = "DE",
                cacheEpoch = 0L,
                entries = listOf(
                    CoverPoolSlot("e1", ready = true, contentVersion = "v1"),
                    CoverPoolSlot("e2", ready = true, contentVersion = "v2")
                )
            )
            val earlyTr = reducer.reduce(st, Action.CoverPoolUpdated(readyPool, nowMs = 5_000L))
            assertEquals(listOf(Effect.ScheduleCoverRotation(st.coverRotation.generation, 5_000L)), earlyTr.effects)

            val lateTr = reducer.reduce(st, Action.CoverPoolUpdated(readyPool, nowMs = 12_000L))
            assertEquals("e2", lateTr.next.coverRotation.cursorFor(st.activeLayout.activeProfile, CoverProviderKind.NETFLIX_TMDB)?.selectedId)
            assertTrue(lateTr.effects.none { it is Effect.ScheduleCoverRotation })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun twelveToOneWrapAndSingleItemFeedWorkWithRenderModelAndHeroView() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-wrap").toFile()
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val reducer = KinoReducer()
            val cache = ImageCache()
            val hero = HeroView(ctx, cache, clock = Clock { 500L })
            val files = (1..12).associate { idx ->
                "e$idx" to writeImageFile(File(root, "e$idx.jpg"), 320, 180, Color.rgb(idx * 18, 40, 120))
            }
            val lookup: (String, String, String, String, String?) -> ResolvedDiskCover? = { _, _, _, _, entryId ->
                val id = entryId ?: "e1"
                files[id]?.let { ResolvedDiskCover(it, CoverAspect.WIDESCREEN_16_9, "TMDB", id, "ver-$id") }
            }

            var st = reducer.reduce(homeState(reduceMotion = true, systemAnimatorScale = 0f), Action.HeroReady(1L, netflixId.raw)).next
            val pool12 = CoverPoolSnapshot(
                profileId = st.activeLayout.activeProfile,
                provider = CoverProviderKind.NETFLIX_TMDB,
                locale = "ru",
                region = "DE",
                cacheEpoch = 0L,
                entries = (1..12).map { CoverPoolSlot("e$it", true, "ver-e$it") }
            )
            st = reducer.reduce(st, Action.CoverPoolUpdated(pool12, nowMs = 300L)).next

            val seenIds = mutableListOf<String>()
            for (step in 1..13) {
                val model = RenderModelMapper.map(st, reducer, "21:41", "Среда", coverEntryLookup = lookup)
                val sc = model.heroShowcase
                seenIds.add(sc.coverEntryId!!)
                hero.setHeroSpec(
                    HeroView.HeroSpec(
                        cacheKey = sc.showcaseKey,
                        wallpaperId = sc.wallpaperId,
                        visualKind = sc.visualKind,
                        localCoverFile = sc.localCoverFile,
                        localCoverAspect = sc.localCoverAspect,
                        coverEntryId = sc.coverEntryId,
                        coverContentVersion = sc.coverContentVersion,
                        rotationGeneration = sc.rotationGeneration
                    ),
                    reduceMotion = true,
                    systemAnimatorScale = 0f
                )
                assertTrue("Bitmap count exceeded 2 at step $step", hero.liveDynamicCoverBitmapsForTest().size <= 2)
                drawHero(hero)
                val gen = st.coverRotation.generation
                st = reducer.reduce(st, Action.CoverFrameVisible(gen, sc.coverEntryId!!, sc.coverContentVersion, nowMs = step * 10_000L)).next
                st = reducer.reduce(st, Action.CoverRotationTick(gen, nowMs = step * 10_000L + 9_000L)).next
            }
            assertEquals((1..12).map { "e$it" } + "e1", seenIds)

            // Single-item feed keeps item with no timer.
            val onePool = pool12.copy(entries = listOf(CoverPoolSlot("e1", true, "ver-e1")))
            var single = reducer.reduce(homeState(), Action.HeroReady(1L, netflixId.raw)).next
            single = reducer.reduce(single, Action.CoverPoolUpdated(onePool, nowMs = 300L)).next
            val visTr = reducer.reduce(single, Action.CoverFrameVisible(single.coverRotation.generation, "e1", "ver-e1", nowMs = 400L))
            assertTrue(visTr.effects.none { it is Effect.ScheduleCoverRotation })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun midFadePauseResumesSmoothlyAndReportsVisibleOnlyAfterFadeEnd() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-midfade").toFile()
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val f1 = writeImageFile(File(root, "f1.jpg"), 320, 180, Color.RED)
            val f2 = writeImageFile(File(root, "f2.jpg"), 320, 180, Color.GREEN)
            val nowMs = AtomicLong(1_000L)
            val hero = HeroView(ctx, ImageCache(), clock = Clock { nowMs.get() })
            val events = mutableListOf<Triple<Long, String, Long>>()
            hero.onCoverFrameVisible = { gen, entryId, _, ts -> events.add(Triple(gen, entryId, ts)) }

            val spec1 = HeroView.HeroSpec(
                cacheKey = "cover:app:com.netflix.ninja:e1:v1",
                wallpaperId = "builtin:dusk",
                visualKind = HeroVisualKind.DYNAMIC_COVER,
                localCoverFile = f1,
                localCoverAspect = CoverAspect.WIDESCREEN_16_9,
                coverEntryId = "e1",
                coverContentVersion = "v1",
                rotationGeneration = 1L
            )
            val spec2 = HeroView.HeroSpec(
                cacheKey = "cover:app:com.netflix.ninja:e2:v2",
                wallpaperId = "builtin:dusk",
                visualKind = HeroVisualKind.DYNAMIC_COVER,
                localCoverFile = f2,
                localCoverAspect = CoverAspect.WIDESCREEN_16_9,
                coverEntryId = "e2",
                coverContentVersion = "v2",
                rotationGeneration = 2L
            )

            hero.setHeroSpec(spec1, reduceMotion = false, systemAnimatorScale = 1f)
            drawHero(hero)
            assertEquals(1, events.size)

            // Start animated crossfade to e2, then freeze mid-fade (fadeAlpha < 1f).
            hero.setHeroSpec(spec2, reduceMotion = false, systemAnimatorScale = 1f)
            assertTrue(hero.currentFadeAlphaForTest() < 1f)
            hero.setBackdropFrozen(true, reduceMotion = false, systemAnimatorScale = 1f)
            val frozenAlpha = hero.currentFadeAlphaForTest()
            assertTrue(frozenAlpha < 1f)
            assertEquals(1, events.size)

            // Unfreeze with Reduce Motion snaps remaining fade cleanly, then emits fresh visible frame.
            nowMs.set(20_000L)
            hero.setBackdropFrozen(false, reduceMotion = true, systemAnimatorScale = 1f)
            assertEquals(1f, hero.currentFadeAlphaForTest(), 0.001f)
            drawHero(hero)
            assertEquals(2, events.size)
            assertEquals(Triple(2L, "e2", 20_000L), events.last())

            // Same-key steady-state resume with bumped generation re-reports visible frame.
            hero.setBackdropFrozen(true, reduceMotion = true, systemAnimatorScale = 0f)
            nowMs.set(35_000L)
            hero.setBackdropFrozen(false, reduceMotion = true, systemAnimatorScale = 0f)
            hero.setHeroSpec(spec2.copy(rotationGeneration = 3L), reduceMotion = true, systemAnimatorScale = 0f)
            drawHero(hero)
            assertEquals(3, events.size)
            assertEquals(Triple(3L, "e2", 35_000L), events.last())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun reduceMotionAndZeroAnimatorScaleSnapImmediately() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-snap").toFile()
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val f1 = writeImageFile(File(root, "s1.jpg"), 320, 180, Color.CYAN)
            val f2 = writeImageFile(File(root, "s2.jpg"), 320, 180, Color.MAGENTA)
            val hero = HeroView(ctx, ImageCache())
            hero.setHeroSpec(
                HeroView.HeroSpec("cover:app:com.netflix.ninja:e1:v1", "builtin:dusk", HeroVisualKind.DYNAMIC_COVER, localCoverFile = f1, localCoverAspect = CoverAspect.WIDESCREEN_16_9),
                reduceMotion = true, systemAnimatorScale = 1f
            )
            hero.setHeroSpec(
                HeroView.HeroSpec("cover:app:com.netflix.ninja:e2:v2", "builtin:dusk", HeroVisualKind.DYNAMIC_COVER, localCoverFile = f2, localCoverAspect = CoverAspect.WIDESCREEN_16_9),
                reduceMotion = false, systemAnimatorScale = 0f
            )
            assertEquals(1f, hero.currentFadeAlphaForTest(), 0.001f)
            assertEquals("cover:app:com.netflix.ninja:e2:v2", hero.currentKeyForTest())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun replacedBytesChangeShowcaseKeyAndTransitionWhileIdenticalBytesDoNot() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-ver").toFile()
        try {
            val bytesA = encodeJpegBytes(400, 400, Color.RED)
            val bytesB = encodeJpegBytes(400, 400, Color.YELLOW)
            var currentBytes = bytesA
            val transport = object : CoverHttpTransport {
                override fun getText(url: String, headers: Map<String, String>): HttpResult<String> =
                    HttpResult.Ok("""{"results":[{"collectionId":7,"artworkUrl100":"https://example.test/cover/100x100bb.jpg"}]}""")
                override fun downloadToFile(url: String, headers: Map<String, String>, destTmp: File, maxBytes: Long): HttpResult<Long> {
                    destTmp.writeBytes(currentBytes)
                    return HttpResult.Ok(currentBytes.size.toLong())
                }
            }
            val storage = CoverConfigStorage(File(root, "config"))
            assertTrue(storage.save(CoverConfig(musicQueries = listOf("rock"))))
            val repo = DynamicCoverRepository(
                storage, CoverDiskCache(File(root, "cache")), transport,
                mainHandler = null, networkAllowed = { true }
            )
            try {
                assertTrue(repo.awaitIdleForTest())
                val req = HeroRequestKey("home", "local:yt_music", "ru", "DE", 1L)
                repo.requestForFocus(req, selectedEntryId = "music:7")
                assertTrue(repo.awaitIdleForTest())
                val c1 = repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "DE", "music:7")
                assertNotNull(c1)
                val key1 = "cover:local:yt_music:${c1!!.entryId}:${c1.contentVersion}"

                // Refresh with identical bytes -> same version -> same key.
                repo.requestForFocus(req.copy(revision = 2L), forceRefresh = true, selectedEntryId = "music:7")
                assertTrue(repo.awaitIdleForTest())
                val cSame = repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "DE", "music:7")
                assertEquals(c1.contentVersion, cSame!!.contentVersion)
                assertEquals(key1, "cover:local:yt_music:${cSame.entryId}:${cSame.contentVersion}")

                // Refresh with replaced bytes under same ID & URL -> new version -> new key.
                currentBytes = bytesB
                repo.requestForFocus(req.copy(revision = 3L), forceRefresh = true, selectedEntryId = "music:7")
                assertTrue(repo.awaitIdleForTest())
                val cNew = repo.peekResolvedCoverForEntry("home", "local:yt_music", "ru", "DE", "music:7")
                assertNotEquals(c1.contentVersion, cNew!!.contentVersion)
                assertNotEquals(key1, "cover:local:yt_music:${cNew.entryId}:${cNew.contentVersion}")
            } finally {
                repo.shutdown()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun twoBitmapCapHoldsAcrossPreloadCrossfadeSquareAlbumAndTrimMemory() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-memcap").toFile()
        try {
            val ctx = RuntimeEnvironment.getApplication()
            val cache = ImageCache()
            val hero = HeroView(ctx, cache, clock = Clock { 1_000L })

            val f1 = writeImageFile(File(root, "m1.jpg"), 1280, 720, Color.RED)
            val f2 = writeImageFile(File(root, "m2.jpg"), 1280, 720, Color.GREEN)
            val f3 = writeImageFile(File(root, "m3.jpg"), 1280, 720, Color.BLUE)
            val album = writeImageFile(File(root, "album.jpg"), 600, 600, Color.MAGENTA)

            val s1 = HeroView.HeroSpec("cover:netflix:e1:v1", "builtin:dusk", HeroVisualKind.DYNAMIC_COVER, localCoverFile = f1, localCoverAspect = CoverAspect.WIDESCREEN_16_9, coverEntryId = "e1", coverContentVersion = "v1", rotationGeneration = 1L)
            val s2 = HeroView.HeroSpec("cover:netflix:e2:v2", "builtin:dusk", HeroVisualKind.DYNAMIC_COVER, localCoverFile = f2, localCoverAspect = CoverAspect.WIDESCREEN_16_9, coverEntryId = "e2", coverContentVersion = "v2", rotationGeneration = 2L)
            val s3 = HeroView.HeroSpec("cover:netflix:e3:v3", "builtin:dusk", HeroVisualKind.DYNAMIC_COVER, localCoverFile = f3, localCoverAspect = CoverAspect.WIDESCREEN_16_9, coverEntryId = "e3", coverContentVersion = "v3", rotationGeneration = 3L)
            val sAlbum = HeroView.HeroSpec("cover:music:a1:va", "builtin:dusk", HeroVisualKind.DYNAMIC_COVER, localCoverFile = album, localCoverAspect = CoverAspect.SQUARE_ALBUM, coverEntryId = "a1", coverContentVersion = "va", rotationGeneration = 4L)

            // Steady state e1 + preloaded e2 -> <= 2 live bitmaps.
            hero.setHeroSpec(s1, reduceMotion = false, systemAnimatorScale = 1f)
            hero.setPreloadCoverSpec(s2)
            assertEquals(2, hero.liveDynamicCoverBitmapsForTest().size)

            // Crossfade e1 -> e2 with e3 requested as preload -> still <= 2 live bitmaps!
            hero.setPreloadCoverSpec(s3)
            hero.setHeroSpec(s2, reduceMotion = false, systemAnimatorScale = 1f)
            assertTrue(hero.liveDynamicCoverBitmapsForTest().size <= 2)

            // Square album art decode + trimScratch check.
            hero.setHeroSpec(sAlbum, reduceMotion = true, systemAnimatorScale = 0f)
            assertTrue(hero.liveDynamicCoverBitmapsForTest().size <= 2)
            assertTrue(HeroBackdropRenderer.hasScratchForTest())

            // Direct return optimization: exact 1280x720 RGB_565 decoded cleanly without throwing.
            val directRendered = HeroBackdropRenderer.render(ctx, s1, null)
            assertNotNull(directRendered)
            assertEquals(1280, directRendered!!.width)
            assertEquals(720, directRendered.height)
            assertEquals(Bitmap.Config.RGB_565, directRendered.config)
            directRendered.recycle()

            // Trim memory LOW -> cache <= 1 and scratch cleared.
            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertTrue(cache.dynamicCoverBitmapsForTest().size <= 1)
            assertFalse(HeroBackdropRenderer.hasScratchForTest())

            // Trim memory CRITICAL -> cache == 0 and scratch cleared.
            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertEquals(0, cache.dynamicCoverBitmapsForTest().size)
            assertFalse(HeroBackdropRenderer.hasScratchForTest())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun offlineModeBlocksNetworkWhileRotatingCachedLocalFiles() = withSyncMediaPool {
        val root = Files.createTempDirectory("m611g-offline").toFile()
        try {
            val disk = CoverDiskCache(File(root, "cache"))
            val b1 = encodeJpegBytes(320, 180, Color.RED)
            val b2 = encodeJpegBytes(320, 180, Color.BLUE)
            val t1 = disk.newTempFile("e1").apply { writeBytes(b1) }
            val t2 = disk.newTempFile("e2").apply { writeBytes(b2) }
            val u1 = "https://example.test/e1.jpg"
            val u2 = "https://example.test/e2.jpg"
            val r1 = disk.commitDownloadedImageDetailed(t1, disk.imageFileName(u1))!!
            val r2 = disk.commitDownloadedImageDetailed(t2, disk.imageFileName(u2))!!
            val feedName = disk.feedFileName("tmdb", "home", "ru", "DE")
            disk.writeFeed(
                feedName,
                CachedFeed(
                    fetchedAtMs = 1L,
                    items = listOf(
                        CachedCoverEntry("e1", u1, r1.file.name, CoverAspect.WIDESCREEN_16_9, "TMDB", contentVersion = r1.contentVersion),
                        CachedCoverEntry("e2", u2, r2.file.name, CoverAspect.WIDESCREEN_16_9, "TMDB", contentVersion = r2.contentVersion)
                    )
                )
            )

            val storage = CoverConfigStorage(File(root, "config"))
            assertTrue(storage.save(CoverConfig(tmdbApiKey = "key", tmdbEnabled = true)))
            val netCalls = AtomicInteger(0)
            val transport = object : CoverHttpTransport {
                override fun getText(url: String, headers: Map<String, String>): HttpResult<String> {
                    netCalls.incrementAndGet()
                    return HttpResult.NetworkError("offline")
                }
                override fun downloadToFile(url: String, headers: Map<String, String>, destTmp: File, maxBytes: Long): HttpResult<Long> {
                    netCalls.incrementAndGet()
                    return HttpResult.NetworkError("offline")
                }
            }
            val snapshots = mutableListOf<CoverPoolSnapshot>()
            val repo = DynamicCoverRepository(
                storage, disk, transport, mainHandler = null,
                networkAllowed = { false },
                nowMsProvider = { 999_999_999_999L },
                onPoolUpdated = { snapshots.add(it) }
            )
            try {
                assertTrue(repo.awaitIdleForTest())
                repo.requestForFocus(HeroRequestKey("home", "app:com.netflix.ninja", "ru", "DE", 1L))
                assertTrue(repo.awaitIdleForTest())
                assertEquals(0, netCalls.get())
                assertTrue(snapshots.isNotEmpty())
                val snap = snapshots.last()
                assertEquals(2, snap.entries.count { it.ready })
                val c1 = repo.peekResolvedCoverForEntry("home", "app:com.netflix.ninja", "ru", "DE", "e1")
                val c2 = repo.peekResolvedCoverForEntry("home", "app:com.netflix.ninja", "ru", "DE", "e2")
                assertNotNull(c1)
                assertNotNull(c2)
                assertNotEquals(c1!!.file.name, c2!!.file.name)
            } finally {
                repo.shutdown()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun activityDestroyClearsVisibleCallbackAndCancelsTimersSafely() {
        val controller = Robolectric.buildActivity(HomeActivity::class.java).setup()
        val activity = controller.get()
        controller.pause().stop().destroy()
        assertTrue(activity.isDestroyed)
        // Advance looper to verify zero late timer callbacks crash after destroy.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(15_000L, TimeUnit.MILLISECONDS)
    }
}
