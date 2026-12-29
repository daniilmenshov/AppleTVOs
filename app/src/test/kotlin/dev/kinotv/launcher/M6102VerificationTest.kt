package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Bundle
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.system.LaunchMetrics
import dev.kinotv.launcher.ui.Motion
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.WiggleClock
import dev.kinotv.launcher.ui.widgets.LaunchMorphOverlay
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
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M6102VerificationTest {

    private fun localizedCtx(localeTag: String): Context {
        val base = RuntimeEnvironment.getApplication()
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(if (localeTag == "de") Locale.GERMAN else Locale("ru"))
        return base.createConfigurationContext(cfg)
    }

    private fun strFor(ctx: Context): (String) -> String = { k ->
        val id = ctx.resources.getIdentifier(k, "string", ctx.packageName)
        if (id == 0) k else ctx.getString(id)
    }

    private fun demoItems(str: (String) -> String): List<Item> = listOf(
        Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "night"),
        Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "white"),
        Item(ItemId.app("com.amazon.cloud9"), str("tile_internet"), "com.amazon.cloud9", true, "silk", ItemCategory.APP, "ocean"),
        Item(ItemId.LOCAL_RECEIVER, str("tile_airplay"), null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
        Item(ItemId.app("com.amazon.venezia"), str("tile_store"), "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, str("tile_settings"), null, true, "local:settings", ItemCategory.LOCAL, "gray"),
        Item(ItemId.LOCAL_YT_MUSIC, str("tile_yt_music"), null, true, "local:yt_music", ItemCategory.LOCAL, "white"),
        Item(ItemId.LOCAL_SEARCH, str("tile_search"), null, true, "local:search", ItemCategory.LOCAL, "night"),
        Item(ItemId.app("com.example.photos"), "Фото", "com.example.photos", true, "photos", ItemCategory.APP, "white"),
        Item(ItemId.app("com.example.files"), "Файлы", "com.example.files", true, "files", ItemCategory.APP, "blue"),
        Item(ItemId.app("com.example.downloads"), "Загрузки", "com.example.downloads", true, "dl", ItemCategory.APP, "night"),
        Item(ItemId.app("com.example.games"), "Игры", "com.example.games", true, "games", ItemCategory.APP, "ocean"),
        Item(ItemId.app("com.example.video"), "Видео", "com.example.video", true, "video", ItemCategory.APP, "purple"),
        Item(ItemId.app("com.spocky.projengmenu"), "Projectivy", "com.spocky.projengmenu", true, "projectivy", ItemCategory.APP, "purple")
    )

    private fun homeState(localeTag: String = "ru", reduceMotion: Boolean = false): UiState {
        val str = strFor(localizedCtx(localeTag))
        return UiState.initial(
            layout = Layout.safeDefault(locale = localeTag, onboarded = true).copy(
                appearance = Appearance(reduceMotion = reduceMotion)
            ),
            capabilities = Capabilities(isDebugBuild = true, systemAnimatorScale = if (reduceMotion) 0f else 1f)
        ).copy(
            items = demoItems(str),
            catalogLoaded = true,
            isResumed = true,
            isVisible = true,
            networkConnected = true,
            networkTransport = "wifi"
        )
    }

    private fun createScene(localeTag: String = "ru"): Pair<SceneHost, StageLayout> {
        val ctx = localizedCtx(localeTag)
        val str = strFor(ctx)
        val stage = StageLayout(ctx)
        val imageCache = ImageCache()
        val iconLoader = AppIconLoader(ctx, imageCache, queryPackageManager = false)
        val scene = SceneHost(
            context = ctx,
            stage = stage,
            str = str,
            strFmt = { k, args ->
                val id = ctx.resources.getIdentifier(k, "string", ctx.packageName)
                if (id == 0) k else ctx.getString(id, *args)
            },
            resolveDrawable = { null to false },
            imageCache = imageCache,
            iconLoader = iconLoader
        )
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        return scene to stage
    }

    private fun renderInto(scene: SceneHost, stage: StageLayout, state: UiState, routeChanged: Boolean = true, snap: Boolean = true) {
        val red = KinoReducer()
        val model = RenderModelMapper.map(state, red, "21:41", "Воскресенье, 27 декабря")
        scene.render(model, routeChanged = routeChanged, snapAnimations = snap)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(2) {
            MediaWorkPool.awaitIdle()
            main.idle()
        }
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
    }

    private fun savePng(stage: StageLayout, file: File) {
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun stepFrames(frameCount: Int, stepMs: Long = 16L) {
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(frameCount) {
            main.idleFor(Duration.ofMillis(stepMs))
        }
    }

    private fun findNodeView(stage: StageLayout, nodeId: String): View? {
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            val lp = child.layoutParams as? StageLayout.LayoutParams
            if (lp?.nodeId == nodeId && child.visibility == View.VISIBLE) return child
        }
        return null
    }

    @Test
    fun launchMetricsRecordsMonotonicTimingsPerRequestId() {
        LaunchMetrics.clear()
        LaunchMetrics.recordKeyUp(nowNs = 1_000_000_000L)
        LaunchMetrics.recordUiBind(durationNs = 2_500_000L)
        LaunchMetrics.beginLaunch(requestId = 42L, nowNs = 1_004_000_000L)
        LaunchMetrics.markResolveDone(requestId = 42L, nowNs = 1_009_000_000L)
        LaunchMetrics.markStartActivityDone(requestId = 42L, succeeded = true, nowNs = 1_025_000_000L)

        val trace = LaunchMetrics.lastTrace()
        assertNotNull(trace)
        assertEquals(42L, trace!!.requestId)
        assertTrue(trace.succeeded)
        assertEquals(2.5, trace.uiBindMs, 0.01)
        assertEquals(4.0, trace.keyUpToBeginMs, 0.01)
        assertEquals(5.0, trace.resolveMs, 0.01)
        assertEquals(16.0, trace.startActivityMs, 0.01)
        assertEquals(25.0, trace.keyUpToStartActivityMs, 0.01)
    }

    @Test
    fun immediateLaunchDispatchAndExternalTransitionModes() {
        val ctx = RuntimeEnvironment.getApplication()
        val overlay = LaunchMorphOverlay(ctx)
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        overlay.measure(spec(1920), spec(1080))
        overlay.layout(0, 0, 1920, 1080)
        val src = RectF(62f, 807f, 368f, 991f)

        // Synchronously dispatched BEFORE animation frame 0, never re-fired on cancel/end
        var count = 0
        overlay.start(src, 39f, 0xFF14151B.toInt(), reduceMotion = false, systemAnimatorScale = 1f, onDispatch = { count++ })
        assertEquals(1, count)
        assertTrue(overlay.isAnimating)
        overlay.resetImmediate()
        assertEquals(1, count)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(1, count)

        // reduceMotion skips animator entirely
        var reduceCount = 0
        overlay.start(src, 39f, 0xFF14151B.toInt(), reduceMotion = true, systemAnimatorScale = 1f, onDispatch = { reduceCount++ })
        assertEquals(1, reduceCount)
        assertFalse(overlay.isAnimating)

        // SceneHost external launch dispatches immediately WITHOUT solid LaunchMorphOverlay
        val (scene, stage) = createScene()
        val state = homeState()
        renderInto(scene, stage, state)

        var receivedOptions: Bundle? = null
        var callCount = 0
        scene.externalLaunchTransitionMode = SceneHost.ExternalLaunchTransitionMode.SYSTEM_SCALE_UP
        scene.runLaunchTransition(state) { opts ->
            callCount++
            receivedOptions = opts
        }
        assertEquals(1, callCount)
        assertFalse("External launch must NOT activate solid LaunchMorphOverlay", scene.launchMorphOverlay.isAnimating)
        assertNotNull("SYSTEM_SCALE_UP mode should pass ActivityOptions bundle", receivedOptions)

        // Variant 2: IMMEDIATE_NO_ANIM passes null
        scene.externalLaunchTransitionMode = SceneHost.ExternalLaunchTransitionMode.IMMEDIATE_NO_ANIM
        scene.runLaunchTransition(state) { opts -> receivedOptions = opts }
        assertNull(receivedOptions)

        // reduceMotion passes null
        scene.externalLaunchTransitionMode = SceneHost.ExternalLaunchTransitionMode.SYSTEM_SCALE_UP
        val reduced = homeState(reduceMotion = true)
        renderInto(scene, stage, reduced)
        scene.runLaunchTransition(reduced) { opts -> receivedOptions = opts }
        assertNull(receivedOptions)
    }

    @Test
    fun internalScreenMorphWiggleLiftAndNeighborSlide() {
        val red = KinoReducer()
        val (scene, stage) = createScene()
        val start = homeState()
        renderInto(scene, stage, start)

        // Internal transition S02 -> S11 activates tile-layer morph with artwork decay
        val prevChoreoPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        try {
            val settingsState = start.copy(
                stack = listOf(
                    start.top,
                    dev.kinotv.core.model.Frame(RouteId.S11, dev.kinotv.core.model.FocusId(RouteId.S11, "row0"))
                )
            )
            renderInto(scene, stage, settingsState, routeChanged = true, snap = false)
            assertTrue("Internal screen transition should start tile-layer morph", scene.launchMorphOverlay.isAnimating)
            stepFrames(22, 16L)
            assertFalse("Internal screen morph should finish cleanly after 260ms", scene.launchMorphOverlay.isAnimating)
            scene.resetLaunchMorph()
        } finally {
            ShadowChoreographer.setPaused(prevChoreoPaused)
        }

        // reduceMotion skips internal screen morph
        val (reducedScene, reducedStage) = createScene()
        val reducedStart = homeState(reduceMotion = true)
        renderInto(reducedScene, reducedStage, reducedStart)
        val reducedS11 = reducedStart.copy(
            stack = listOf(
                reducedStart.top,
                dev.kinotv.core.model.Frame(RouteId.S11, dev.kinotv.core.model.FocusId(RouteId.S11, "row0"))
            )
        )
        renderInto(reducedScene, reducedStage, reducedS11, routeChanged = true, snap = false)
        assertFalse(reducedScene.launchMorphOverlay.isAnimating)

        // Wiggle continuity across repeat boundary (0 == 4800 ms)
        assertEquals(0.55f, Motion.WIGGLE_AMPLITUDE_DEG, 0.0001f)
        assertEquals(480L, Motion.WIGGLE_PERIOD_MS)
        assertEquals(4800L, WiggleClock.CYCLE_MS)
        for (slot in 0 until 24) {
            assertEquals(
                WiggleClock.angleForSlot(0L, slot),
                WiggleClock.angleForSlot(WiggleClock.CYCLE_MS, slot),
                0.0001f
            )
        }

        // Grabbed dock tile has 0 deg rotation and +6.5% scale lift; neighbors wiggle gently
        val (wScene, wStage) = createScene()
        val edit = red.reduce(start, Action.LongSelect).next
        val grab = red.reduce(edit, Action.Select).next
        renderInto(wScene, wStage, grab, routeChanged = true, snap = false)
        wScene.previewWiggleFrame(82L)
        assertEquals(0f, findNodeView(wStage, "pin0")!!.rotation, 0.0001f)
        val neighborRot = findNodeView(wStage, "pin1")!!.rotation
        assertTrue("Neighbor should wiggle gently within ±0.55°", abs(neighborRot) > 0.01f && abs(neighborRot) <= 0.551f)
        assertEquals(
            "Grabbed dock tile must scale by +6.5%",
            Motion.REORDER_GRAB_SCALE_BOOST,
            findNodeView(wStage, "pin0")!!.scaleX,
            0.01f
        )

        // Neighbor slide: moving grabbed pin0 -> RIGHT displaces pin1 left (non-zero translationX mid-slide)
        val prevPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        try {
            val swapped = red.reduce(grab, Action.Move(Direction.RIGHT)).next
            renderInto(wScene, wStage, swapped, routeChanged = false, snap = false)
            val displacedTile = findNodeView(wStage, "pin0")!!
            assertTrue("Displaced neighbor must slide smoothly via non-zero translationX", abs(displacedTile.translationX) > 20f)
            stepFrames(22, 16L)
            assertEquals("Neighbor slide must settle cleanly to 0f", 0f, displacedTile.translationX, 0.5f)
        } finally {
            ShadowChoreographer.setPaused(prevPaused)
        }

        // Exiting edit mode stops wiggle and zeroes rotations
        val exited = red.reduce(red.reduce(grab, Action.Back).next, Action.Back).next
        renderInto(wScene, wStage, exited, routeChanged = true, snap = false)
        assertEquals(0f, findNodeView(wStage, "pin1")!!.rotation, 0.0001f)
    }

    @Test
    fun renderAllSixM6102VerificationShots() {
        val outDir = File("/tmp/kinotv_m6102_shots").apply { mkdirs() }
        val red = KinoReducer()
        val start = homeState()

        // 1. S02 Home in two-step tileEditMode with soft wiggle + Actions pill
        val s02Edit = red.reduce(start, Action.LongSelect).next
        val (s1, st1) = createScene()
        renderInto(s1, st1, s02Edit)
        s1.previewWiggleFrame(82L)
        savePng(st1, File(outDir, "M6102_S02_tileEditMode_wiggle.png"))

        // 2. S02 Home in tileEditMode with "Действия" pill focused
        val s02Actions = red.reduce(s02Edit, Action.Move(Direction.UP)).next
        assertEquals(FocusGraph.TILE_EDIT_ACTIONS, s02Actions.top.focus.node)
        val (s2, st2) = createScene()
        renderInto(s2, st2, s02Actions)
        s2.previewWiggleFrame(82L)
        savePng(st2, File(outDir, "M6102_S02_actions_focus.png"))

        // 3. S06a Dock grabbed tile level (0 deg) + lifted (+6.5%), neighbors wiggling (±0.55 deg)
        val s06aDock = red.reduce(s02Edit, Action.Select).next
        val (s3, st3) = createScene()
        renderInto(s3, st3, s06aDock)
        s3.previewWiggleFrame(82L)
        assertEquals(0f, findNodeView(st3, "pin0")!!.rotation, 0.0001f)
        savePng(st3, File(outDir, "M6102_S06a_dock_grabbed_0deg.png"))

        // 4. S06a Unified Dock <-> Library mid-slide with grabbed tile lifted & level
        val s06aUnified = red.reduce(s06aDock, Action.Move(Direction.DOWN)).next
        val s06aUnifiedRight = red.reduce(s06aUnified, Action.Move(Direction.RIGHT)).next
        val (s4, st4) = createScene()
        val prevPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        try {
            renderInto(s4, st4, s06aUnified, routeChanged = true, snap = true)
            renderInto(s4, st4, s06aUnifiedRight, routeChanged = false, snap = false)
            stepFrames(5, 16L)
            s4.previewWiggleFrame(82L)
            savePng(st4, File(outDir, "M6102_S06a_unified_neighbor_slide.png"))
        } finally {
            ShadowChoreographer.setPaused(prevPaused)
        }

        // 5. S04 Library in tileEditMode with hint bar + "Действия" pill
        val s04Edit = red.reduce(red.reduce(start, Action.Move(Direction.DOWN)).next, Action.LongSelect).next
        val (s5, st5) = createScene()
        renderInto(s5, st5, s04Edit)
        s5.previewWiggleFrame(82L)
        savePng(st5, File(outDir, "M6102_S04_tileEditMode_actions.png"))

        // 6. Internal screen tile-layer expansion mid-progress (38%) with rounded card + real Settings tile artwork
        val s11State = start.copy(
            stack = listOf(
                start.top,
                dev.kinotv.core.model.Frame(RouteId.S11, dev.kinotv.core.model.FocusId(RouteId.S11, "row0"))
            )
        )
        val (s6, st6) = createScene()
        // Render S02 first so ScreenSlot.HOME is visible and pin5 artwork/bounds are populated
        renderInto(s6, st6, start)
        val settingsTile = findNodeView(st6, "pin5") as? dev.kinotv.launcher.ui.widgets.TileView
        val srcRect = if (settingsTile != null && settingsTile.width > 0) {
            RectF(
                settingsTile.left.toFloat(),
                settingsTile.top.toFloat(),
                settingsTile.right.toFloat(),
                settingsTile.bottom.toFloat()
            )
        } else {
            RectF(1580f, 824f, 1830f, 974f)
        }
        val morphColor = settingsTile?.resolveMorphFillColor() ?: 0xFF3E4452.toInt()
        val morphBitmap = settingsTile?.iconBitmap
        val morphDrawable = settingsTile?.iconDrawable
        val morphIsBanner = settingsTile?.isBannerDrawable ?: false
        renderInto(s6, st6, s11State)
        s6.launchMorphOverlay.previewFrame(
            source = srcRect,
            startRadiusPx = 39f,
            color = morphColor,
            progress = 0.38f,
            iconBitmap = morphBitmap,
            iconDrawable = morphDrawable,
            isBannerDrawable = morphIsBanner
        )
        savePng(st6, File(outDir, "M6102_internal_launch_morph.png"))

        listOf(
            "M6102_S02_tileEditMode_wiggle.png",
            "M6102_S02_actions_focus.png",
            "M6102_S06a_dock_grabbed_0deg.png",
            "M6102_S06a_unified_neighbor_slide.png",
            "M6102_S04_tileEditMode_actions.png",
            "M6102_internal_launch_morph.png"
        ).forEach { fname ->
            val f = File(outDir, fname)
            assertTrue("Missing screenshot $fname", f.exists() && f.length() > 10_000L)
        }
    }
}
