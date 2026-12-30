package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaPlayer
import android.os.Looper
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.ports.Clock
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.KeyInterpreter
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.input.RemoteAdapter
import dev.kinotv.launcher.storage.AerialCatalogSummary
import dev.kinotv.launcher.storage.AerialCategory
import dev.kinotv.launcher.storage.AerialClip
import dev.kinotv.launcher.storage.AerialVideoStorage
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.CoverDiskCache
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AerialPlayerController
import dev.kinotv.launcher.ui.widgets.MediaPlayerBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611cAerialScreensaverTest {

    /**
     * Strict fake MediaPlayer that throws IllegalStateException if stop() is ever called
     * outside PREPARED/STARTED or if methods are invoked after release().
     */
    private class StrictFakePlayer : MediaPlayerBackend {
        enum class FakeState { IDLE, INITIALIZED, PREPARING, PREPARED, STARTED, STOPPED, RELEASED }

        var state = FakeState.IDLE
        var stopCount = 0
        var startCount = 0
        var resetCount = 0
        var releaseCount = 0
        var lastDisplay: SurfaceHolder? = null
        var lastVolumeLeft = -1f
        var lastVolumeRight = -1f
        var lastLooping = false
        var failOnDataSource = false

        var preparedCb: (() -> Unit)? = null
        var infoCb: ((Int, Int) -> Boolean)? = null
        var completionCb: (() -> Unit)? = null
        var errorCb: ((Int, Int) -> Boolean)? = null

        private fun checkNotReleased() {
            if (state == FakeState.RELEASED) error("Called method on RELEASED player")
        }

        override fun setDisplay(holder: SurfaceHolder?) {
            checkNotReleased()
            lastDisplay = holder
        }

        override fun setDataSource(path: String) {
            checkNotReleased()
            if (failOnDataSource) throw java.io.IOException("Simulated corrupt file")
            state = FakeState.INITIALIZED
        }

        override fun setVolume(left: Float, right: Float) {
            checkNotReleased()
            lastVolumeLeft = left
            lastVolumeRight = right
        }

        override fun setLooping(looping: Boolean) {
            checkNotReleased()
            lastLooping = looping
        }

        override fun setVideoScalingMode(mode: Int) {
            checkNotReleased()
        }

        override fun setOnPreparedListener(listener: (() -> Unit)?) {
            preparedCb = listener
        }

        override fun setOnInfoListener(listener: ((Int, Int) -> Boolean)?) {
            infoCb = listener
        }

        override fun setOnCompletionListener(listener: (() -> Unit)?) {
            completionCb = listener
        }

        override fun setOnErrorListener(listener: ((Int, Int) -> Boolean)?) {
            errorCb = listener
        }

        override fun prepareAsync() {
            checkNotReleased()
            if (state != FakeState.INITIALIZED) throw IllegalStateException("prepareAsync in $state")
            state = FakeState.PREPARING
        }

        override fun start() {
            checkNotReleased()
            if (state != FakeState.PREPARED && state != FakeState.STARTED) {
                throw IllegalStateException("start in $state")
            }
            startCount++
            state = FakeState.STARTED
        }

        override fun stop() {
            checkNotReleased()
            if (state != FakeState.PREPARED && state != FakeState.STARTED && state != FakeState.STOPPED) {
                throw IllegalStateException("ILLEGAL stop() in state=$state")
            }
            stopCount++
            state = FakeState.STOPPED
        }

        override fun reset() {
            checkNotReleased()
            resetCount++
            state = FakeState.IDLE
        }

        override fun release() {
            if (state == FakeState.RELEASED) throw IllegalStateException("Double release()!")
            releaseCount++
            state = FakeState.RELEASED
        }

        fun triggerPrepared() {
            if (state == FakeState.PREPARING) {
                state = FakeState.PREPARED
            }
            preparedCb?.invoke()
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

    private fun writeValidMp4(file: File, size: Int = 64): File {
        file.parentFile?.mkdirs()
        val bytes = ByteArray(size)
        // Standard ISO BMFF ftyp box: [0,0,0,24,'f','t','y','p','i','s','o','m']
        bytes[3] = 24
        bytes[4] = 'f'.code.toByte()
        bytes[5] = 't'.code.toByte()
        bytes[6] = 'y'.code.toByte()
        bytes[7] = 'p'.code.toByte()
        bytes[8] = 'i'.code.toByte()
        bytes[9] = 's'.code.toByte()
        bytes[10] = 'o'.code.toByte()
        bytes[11] = 'm'.code.toByte()
        file.writeBytes(bytes)
        return file
    }

    private fun makeClip(name: String, category: AerialCategory, subtitle: String? = null, sizeBytes: Long = 18_400_000L): AerialClip {
        val f = File(RuntimeEnvironment.getApplication().cacheDir, "test_aerial/$name")
        return AerialClip(f, category, AerialVideoStorage.formatDisplayTitle(name), subtitle, sizeBytes)
    }

    private fun baseState(
        locale: String = "ru",
        fontScale: Float = 1.0f,
        highContrast: Boolean = false
    ): UiState {
        val base = Layout.safeDefault(locale, onboarded = true)
        val profile = Profile(id = "home", title = "Даниил", pins = Layout.defaultPins(), avatar = "memoji:0")
        return UiState.initial(
            base.copy(
                profiles = listOf(profile),
                activeProfile = "home",
                appearance = Appearance(fontScale = fontScale, highContrast = highContrast, idleSeconds = 180),
                features = base.features.copy(receiver = true)
            ),
            Capabilities(isDebugBuild = true, canOpenSystemSettings = true, receiverIpcAvailable = true)
        ).copy(
            items = listOf(
                Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "red"),
                Item(ItemId.LOCAL_RECEIVER, "AirPlay", null, true, "local:receiver", ItemCategory.LOCAL, "amber"),
                Item(ItemId.LOCAL_SETTINGS, "Настройки", null, true, "local:settings", ItemCategory.LOCAL, "slate")
            ),
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            networkConnected = true,
            networkTransport = "wifi",
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, registered = true, installed = true)
        )
    }

    private fun buildScene(
        ctx: Context,
        players: MutableList<StrictFakePlayer>,
        clips: List<AerialClip>,
        summary: AerialCatalogSummary = AerialCatalogSummary(),
        failOnCreate: Boolean = false
    ): Pair<StageLayout, SceneHost> {
        Theme.init(ctx)
        val stage = StageLayout(ctx)
        val cache = ImageCache()
        val loader = AppIconLoader(ctx, cache, queryPackageManager = false)
        val scene = SceneHost(
            context = ctx,
            stage = stage,
            str = strFor(ctx),
            strFmt = strFmtFor(ctx),
            resolveDrawable = { null to false },
            imageCache = cache,
            iconLoader = loader,
            aerialSummaryProvider = { summary },
            aerialClipsProvider = { clips },
            aerialPlayerFactory = {
                StrictFakePlayer().also {
                    it.failOnDataSource = failOnCreate
                    players.add(it)
                }
            }
        )
        return stage to scene
    }

    private fun bindState(scene: SceneHost, stage: StageLayout, red: KinoReducer, state: UiState) {
        val model = RenderModelMapper.map(state, red, "21:41", "Среда, 30 декабря", disableBlur = false)
        scene.render(model, routeChanged = true, snapAnimations = true)
        dev.kinotv.launcher.storage.MediaWorkPool.awaitIdle(2_000L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        scene.render(model, routeChanged = false, snapAnimations = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val wSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        stage.measure(wSpec, hSpec)
        stage.layout(0, 0, 1920, 1080)
    }

    private fun saveStagePng(stage: StageLayout, name: String) {
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        stage.draw(canvas)
        val dir = File("build/probes").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
    }

    @Test
    fun tenStartPlayWakeCyclesReleaseEveryPlayerWithoutIllegalStop() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val players = mutableListOf<StrictFakePlayer>()
        val clip = makeClip("ocean_california.mp4", AerialCategory.OCEAN, "Побережье Калифорнии")
        val (stage, scene) = buildScene(ctx, players, listOf(clip))

        val s02 = baseState()
        val s19 = s02.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake"))))

        for (cycle in 1..10) {
            scene.aerialController.setSurfaceReadyForTest(true)
            bindState(scene, stage, red, s19)
            assertEquals("Cycle $cycle should create 1 player", cycle, players.size)
            val p = players.last()
            assertEquals(StrictFakePlayer.FakeState.PREPARING, p.state)

            // Prepare & render first frame
            p.triggerPrepared()
            assertEquals(StrictFakePlayer.FakeState.STARTED, p.state)
            assertEquals(0f, p.lastVolumeLeft, 0.001f)
            assertEquals(0f, p.lastVolumeRight, 0.001f)
            p.infoCb?.invoke(MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START, 0)
            assertTrue(scene.aerialController.isFirstFrameRendered)
            assertEquals(View.VISIBLE, scene.aerialSurfaceView.visibility)

            // Wake back to S02
            val woke = red.reduce(s19, Action.Wake).next
            bindState(scene, stage, red, woke)
            assertEquals("Cycle $cycle player must be RELEASED", StrictFakePlayer.FakeState.RELEASED, p.state)
            assertEquals(1, p.releaseCount)
            assertEquals(1, p.stopCount)
            assertNull(p.lastDisplay)
            assertEquals(View.GONE, scene.aerialSurfaceView.visibility)
        }
        assertEquals(10, players.size)
        assertTrue(players.all { it.state == StrictFakePlayer.FakeState.RELEASED && it.releaseCount == 1 })
    }

    @Test
    fun surfaceDestroyedBeforeOnPreparedAndImmediateAirPlayPreemptsCleanly() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val players = mutableListOf<StrictFakePlayer>()
        val clip = makeClip("cities_tokyo.mp4", AerialCategory.CITIES, "Токио")
        val (stage, scene) = buildScene(ctx, players, listOf(clip))

        val s19 = baseState().copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake")))
        )
        scene.aerialController.setSurfaceReadyForTest(true)
        bindState(scene, stage, red, s19)
        assertEquals(1, players.size)
        val p = players.single()
        assertEquals(StrictFakePlayer.FakeState.PREPARING, p.state)

        // Capture late callback before destroying surface
        val capturedLatePrepared = p.preparedCb
        scene.aerialController.simulateSurfaceDestroyedForTest()

        // Must have released cleanly WITHOUT calling stop() in PREPARING state
        assertEquals(StrictFakePlayer.FakeState.RELEASED, p.state)
        assertEquals(0, p.stopCount)
        assertEquals(0, p.startCount)
        assertEquals(1, p.releaseCount)
        assertNull(p.lastDisplay)

        // Late onPrepared fires after destruction -> must be completely ignored
        capturedLatePrepared?.invoke()
        assertEquals(0, p.startCount)
        assertEquals(1, p.releaseCount)

        // Immediate AirPlay PAIRING -> CONNECTING -> STREAMING preempts S19 cleanly
        val pairing = red.reduce(
            s19,
            Action.ReceiverChanged(ReceiverSnapshot(state = ReceiverConnectionState.PAIRING, sessionId = "air-1", registered = true, installed = true, sequence = 1L))
        ).next
        bindState(scene, stage, red, pairing)
        assertFalse(pairing.stack.any { it.id == RouteId.S19 })
        assertEquals(View.GONE, scene.aerialSurfaceView.visibility)

        val streaming = red.reduce(
            pairing,
            Action.ReceiverChanged(ReceiverSnapshot(state = ReceiverConnectionState.STREAMING, sessionId = "air-1", registered = true, installed = true, sequence = 2L))
        ).next
        bindState(scene, stage, red, streaming)
        assertEquals(RouteId.S16, streaming.top.id)
        assertEquals(View.GONE, scene.aerialSurfaceView.visibility)
        assertFalse(scene.aerialController.hasActivePlayer)
    }

    @Test
    fun playbackErrorAndCorruptSourceFallbackToStaticWallpaperAndClock() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val players = mutableListOf<StrictFakePlayer>()
        val clip = makeClip("mountains_alps.mp4", AerialCategory.MOUNTAINS, "Альпы")
        val (stage, scene) = buildScene(ctx, players, listOf(clip))

        val s19 = baseState().copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake")))
        )
        scene.aerialController.setSurfaceReadyForTest(true)
        bindState(scene, stage, red, s19)
        val p = players.single()
        p.triggerPrepared()
        assertTrue(scene.aerialController.isVideoActive)

        // Simulate runtime playback error
        p.errorCb?.invoke(MediaPlayer.MEDIA_ERROR_UNKNOWN, -1)
        assertEquals(StrictFakePlayer.FakeState.RELEASED, p.state)
        assertEquals(View.GONE, scene.aerialSurfaceView.visibility)
        assertTrue(scene.aerialController.currentState.isStaticFallback)
        assertFalse(scene.aerialOverlayView.showLocationCaption)

        // Also test exception on setDataSource
        val errPlayers = mutableListOf<StrictFakePlayer>()
        val (errStage, errScene) = buildScene(ctx, errPlayers, listOf(clip), failOnCreate = true)
        errScene.aerialController.setSurfaceReadyForTest(true)
        bindState(errStage.let { errScene }, errStage, red, s19)
        assertEquals(StrictFakePlayer.FakeState.RELEASED, errPlayers.single().state)
        assertEquals(0, errPlayers.single().stopCount)
        assertTrue(errScene.aerialController.currentState.isStaticFallback)
        assertEquals(View.GONE, errScene.aerialSurfaceView.visibility)
    }

    @Test
    fun airPlayPreemptionDuringPlaybackAndIdempotentReleaseAll() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val players = mutableListOf<StrictFakePlayer>()
        val clip = makeClip("earth_orbit.mp4", AerialCategory.EARTH, "Орбита Земли")
        val (stage, scene) = buildScene(ctx, players, listOf(clip))

        val s19 = baseState().copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake")))
        )
        scene.aerialController.setSurfaceReadyForTest(true)
        bindState(scene, stage, red, s19)
        val p = players.single()
        p.triggerPrepared()
        assertEquals(StrictFakePlayer.FakeState.STARTED, p.state)

        // AirPlay CONNECTING while S19 playing releases player immediately
        val connectingState = s19.copy(
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.CONNECTING, sessionId = "air-2", registered = true, installed = true)
        )
        bindState(scene, stage, red, connectingState)
        assertEquals(StrictFakePlayer.FakeState.RELEASED, p.state)
        assertEquals(1, p.releaseCount)
        assertEquals(View.GONE, scene.aerialSurfaceView.visibility)

        // Repeated idempotent cleanup calls must never double-release or crash
        scene.aerialController.releaseAll("repeat_1")
        scene.aerialController.releaseAll("repeat_2")
        scene.cancelAnimations()
        assertEquals(1, p.releaseCount)
    }

    @Test
    fun firstKeyWakeAbsorptionReleasesPlayerWithoutLaunching() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val players = mutableListOf<StrictFakePlayer>()
        val clip = makeClip("ocean_reef.mp4", AerialCategory.OCEAN, "Коралловый риф")
        val (stage, scene) = buildScene(ctx, players, listOf(clip))

        var current = baseState().copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin1")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake")))
        )
        scene.aerialController.setSurfaceReadyForTest(true)
        bindState(scene, stage, red, current)
        val p = players.single()

        var timeMs = 1_000L
        val dispatched = mutableListOf<Action>()
        val adapter = RemoteAdapter(
            interpreter = KeyInterpreter(object : Clock { override fun elapsedMs() = timeMs }),
            stateProvider = { current },
            dispatch = { action ->
                dispatched.add(action)
                current = red.reduce(current, action).next
                bindState(scene, stage, red, current)
            }
        )

        // First key DOWN (OK) wakes screensaver and swallows UP
        adapter.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        timeMs += 80L
        adapter.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))

        assertEquals(listOf<Action>(Action.Wake), dispatched)
        assertEquals(RouteId.S02, current.top.id)
        assertEquals("pin1", current.top.focus.node)
        assertEquals(StrictFakePlayer.FakeState.RELEASED, p.state)
        assertEquals(View.GONE, scene.aerialSurfaceView.visibility)
    }

    @Test
    fun aerialVideoStorageValidatesMp4ClassifiesParsesCaptionsAndStaysSeparateFromCoverCache() {
        val ctx = RuntimeEnvironment.getApplication()
        val tmpRoot = File(ctx.cacheDir, "m611c_storage_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val internalDir = File(tmpRoot, "internal_aerial")
            val dropInDir = File(tmpRoot, "external_aerial")
            AerialVideoStorage.ensureStructureIn(dropInDir)
            assertTrue(File(dropInDir, "cities").isDirectory)
            assertTrue(File(dropInDir, "ocean").isDirectory)
            assertTrue(File(dropInDir, "mountains").isDirectory)
            assertTrue(File(dropInDir, "earth").isDirectory)
            assertTrue(File(dropInDir, "README.txt").isFile)

            // Valid clips across folders + root classification
            writeValidMp4(File(dropInDir, "ocean/california_coast.mp4"), size = 128)
            writeValidMp4(File(dropInDir, "cities/tokyo_night.m4v"), size = 96)
            writeValidMp4(File(dropInDir, "yosemite_peaks.mov"), size = 80)
            // Corrupt file should be skipped
            File(dropInDir, "earth/corrupt.mp4").writeText("NOT AN MP4 FILE")

            // Optional localized captions.json
            File(dropInDir, AerialVideoStorage.CAPTIONS_FILE).writeText(
                """
                {
                  "california_coast.mp4": {
                    "ru": "Побережье Калифорнии",
                    "de": "Kalifornische Küste",
                    "category": "ocean"
                  }
                }
                """.trimIndent(),
                Charsets.UTF_8
            )

            val first = AerialVideoStorage.catalogFromDirs(internalDir, dropInDir, AerialCategory.OCEAN, "ru")
            val same = AerialVideoStorage.catalogFromDirs(internalDir, dropInDir, AerialCategory.OCEAN, "ru")
            assertEquals(first, same)
            assertEquals(3, first.summary.totalClipCount)
            assertEquals(1, first.clips.size)
            val changedVideo = File(dropInDir, "cities/tokyo_night.m4v")
            assertTrue(changedVideo.setLastModified(changedVideo.lastModified() + 5000))
            val replaced = AerialVideoStorage.catalogFromDirs(internalDir, dropInDir, AerialCategory.OCEAN, "ru")
            assertEquals(first.summary, replaced.summary)
            assertNotEquals(first, replaced)
            assertNotEquals(first, AerialVideoStorage.catalogFromDirs(internalDir, dropInDir, AerialCategory.OCEAN, "de"))

            val allRu = AerialVideoStorage.scanClips(internalDir, dropInDir, AerialCategory.ALL, "ru")
            assertEquals(3, allRu.size)
            val cal = allRu.first { it.file.name == "california_coast.mp4" }
            assertEquals(AerialCategory.OCEAN, cal.category)
            assertEquals("Побережье Калифорнии", cal.locationSubtitle)
            assertEquals(AerialCategory.CITIES, allRu.first { it.file.name == "tokyo_night.m4v" }.category)
            assertEquals(AerialCategory.MOUNTAINS, allRu.first { it.file.name == "yosemite_peaks.mov" }.category)

            val allDe = AerialVideoStorage.scanClips(internalDir, dropInDir, AerialCategory.ALL, "de")
            assertEquals("Kalifornische Küste", allDe.first { it.file.name == "california_coast.mp4" }.locationSubtitle)

            val oceanOnly = AerialVideoStorage.scanClips(internalDir, dropInDir, AerialCategory.OCEAN, "ru")
            assertEquals(1, oceanOnly.size)
            assertTrue(AerialVideoStorage.scanClips(internalDir, dropInDir, AerialCategory.STATIC_ONLY, "ru").isEmpty())

            // Atomic import validates MP4 header and rejects bad payload
            val goodBytes = ByteArray(48).also {
                it[3] = 24
                it[4] = 'f'.code.toByte()
                it[5] = 't'.code.toByte()
                it[6] = 'y'.code.toByte()
                it[7] = 'p'.code.toByte()
            }
            val imported = AerialVideoStorage.importFromStream(internalDir, "aurora_borealis.mp4") {
                ByteArrayInputStream(goodBytes)
            }
            assertNotNull(imported)
            assertTrue(imported!!.isFile)
            assertEquals("earth", imported.parentFile?.name)

            val rejected = AerialVideoStorage.importFromStream(internalDir, "bad.mp4") {
                ByteArrayInputStream("junk".toByteArray())
            }
            assertNull(rejected)

            val summary = AerialVideoStorage.summaryFromDirs(internalDir, dropInDir, AerialCategory.OCEAN, "ru")
            assertEquals(4, summary.totalClipCount)
            assertEquals(1, summary.matchingClipCount)
            assertEquals(128L + 96L + 80L + 48L, summary.totalBytes)

            // Confirm strict separation from CoverDiskCache
            val aerialPath = AerialVideoStorage.internalDir(ctx).canonicalPath
            val coverPath = CoverDiskCache.fromContext(ctx).rootDir.canonicalPath
            assertNotEquals(aerialPath, coverPath)
            assertFalse(aerialPath.startsWith(coverPath))
            assertFalse(coverPath.startsWith(aerialPath))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun captureM611cScreenshots() {
        val red = KinoReducer()
        val ruCtx = localizedCtx("ru")
        val oceanClip = makeClip("california_coast.mp4", AerialCategory.OCEAN, "Побережье Калифорнии", sizeBytes = 42_000_000L)
        val summaryWithClips = AerialCatalogSummary(
            selectedCategory = AerialCategory.OCEAN,
            totalClipCount = 4,
            matchingClipCount = 1,
            totalBytes = 128L * 1024L * 1024L + 400_000L,
            countsByCategory = mapOf(
                AerialCategory.OCEAN to 1,
                AerialCategory.CITIES to 1,
                AerialCategory.MOUNTAINS to 1,
                AerialCategory.EARTH to 1
            )
        )

        // 1. S19 Aerial active playback (RU 100%)
        val players1 = mutableListOf<StrictFakePlayer>()
        val (stage1, scene1) = buildScene(ruCtx, players1, listOf(oceanClip), summaryWithClips)
        val s19 = baseState("ru").copy(
            activeWallpaperIndex = 1, // Ocean backdrop stands in for decoded frame in headless PNG capture
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake")))
        )
        bindState(scene1, stage1, red, s19)
        scene1.previewAerialPlayingForTest(oceanClip)
        saveStagePng(stage1, "M611c_S19_aerial_playing")

        // 2. S19 Static fallback (RU 100%, no videos -> no location caption)
        val players2 = mutableListOf<StrictFakePlayer>()
        val (stage2, scene2) = buildScene(ruCtx, players2, emptyList(), AerialCatalogSummary(selectedCategory = AerialCategory.ALL))
        val s19Static = baseState("ru").copy(
            activeWallpaperIndex = 0,
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake")))
        )
        bindState(scene2, stage2, red, s19Static)
        saveStagePng(stage2, "M611c_S19_static_fallback")

        // 3. S11 row1 Aerial subpage (RU 100%, scrolled to value5)
        val players3 = mutableListOf<StrictFakePlayer>()
        val (stage3, scene3) = buildScene(ruCtx, players3, listOf(oceanClip), summaryWithClips)
        val s11Ru = baseState("ru").copy(
            settingsDetailRow = 1,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value5")))
        )
        bindState(scene3, stage3, red, s11Ru)
        saveStagePng(stage3, "M611c_S11_row1_aerial_ru")

        // 4. S11 row1 Aerial subpage (DE 125% High Contrast, scrolled to value7)
        val deCtx = localizedCtx("de")
        val players4 = mutableListOf<StrictFakePlayer>()
        val (stage4, scene4) = buildScene(deCtx, players4, listOf(oceanClip), summaryWithClips)
        val s11De = baseState("de", fontScale = 1.25f, highContrast = true).copy(
            settingsDetailRow = 1,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value7")))
        )
        bindState(scene4, stage4, red, s11De)
        saveStagePng(stage4, "M611c_S11_row1_aerial_de_125")
    }
}
