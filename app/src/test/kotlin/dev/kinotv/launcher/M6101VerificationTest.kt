package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ControlTab
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Folder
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
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.input.AccessibilityLabels
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.system.SettingsGateway
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.screens.Control
import dev.kinotv.launcher.ui.widgets.AvatarCircleView
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M6101VerificationTest {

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
        Item(ItemId.app("com.spotify.tv.android"), "Spotify", "com.spotify.tv.android", true, "music", ItemCategory.APP, "ocean"),
        Item(ItemId.app("com.example.photos"), "Фото", "com.example.photos", true, "photos", ItemCategory.APP, "white"),
        Item(ItemId.app("com.example.files"), "Файлы", "com.example.files", true, "files", ItemCategory.APP, "blue")
    )

    private fun baseState(str: (String) -> String, reduceMotion: Boolean = false): UiState {
        val layout = Layout.safeDefault(locale = "ru", onboarded = true).copy(
            profiles = listOf(
                Profile(
                    id = "p_home",
                    title = "Дом",
                    pins = Layout.defaultPins(),
                    wallpaper = Layout.BUILTIN_WALLPAPERS[0],
                    folders = listOf(Folder("f1", "Кино", listOf(ItemId.app("com.netflix.ninja"), ItemId.app("com.amazon.firetv.youtube")))),
                    recent = listOf(
                        ItemId.app("com.netflix.ninja"),
                        ItemId.app("com.amazon.firetv.youtube"),
                        ItemId.LOCAL_YT_MUSIC,
                        ItemId.app("com.spotify.tv.android")
                    )
                ),
                Profile(
                    id = "p_cinema",
                    title = "Кино",
                    pins = Layout.defaultPins(),
                    wallpaper = Layout.BUILTIN_WALLPAPERS[2]
                )
            ),
            activeProfile = "p_home",
            appearance = Appearance(reduceMotion = reduceMotion)
        )
        return UiState.initial(layout, Capabilities(isDebugBuild = true, systemAnimatorScale = 1f)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = demoItems(str),
            networkConnected = true,
            networkTransport = SettingsGateway.TRANSPORT_WIFI,
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, installed = true, registered = true)
        )
    }

    private fun makeHost(ctx: Context): Pair<SceneHost, StageLayout> {
        val str = strFor(ctx)
        val stage = StageLayout(ctx)
        val cache = ImageCache()
        val loader = AppIconLoader(ctx, cache, queryPackageManager = false)
        val scene = SceneHost(
            context = ctx,
            stage = stage,
            str = str,
            strFmt = { k, args ->
                val id = ctx.resources.getIdentifier(k, "string", ctx.packageName)
                if (id == 0) k else ctx.getString(id, *args)
            },
            resolveDrawable = { null to false },
            imageCache = cache,
            iconLoader = loader
        )
        return scene to stage
    }

    private fun findByNode(stage: StageLayout, nodeId: String): View? {
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
            if (lp.nodeId == nodeId && child.visibility == View.VISIBLE) return child
        }
        return null
    }

    private fun saveShot(stage: StageLayout, name: String, dir: File) {
        dir.mkdirs()
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun settle(scene: SceneHost, stage: StageLayout, state: UiState, red: KinoReducer, routeChanged: Boolean, snap: Boolean) {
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

    @Test
    fun capsuleIndependentFocusA11yAndScreenshots() {
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val dir = File(System.getProperty("java.io.tmpdir"), "kinotv_m6101_shots")

        val home = baseState(str)
        val onControls = red.reduce(home, Action.Move(Direction.UP)).next
        settle(scene, stage, onControls, red, routeChanged = false, snap = true)

        val plate = findByNode(stage, "clock") as GlassPlate
        val ctrlIcon = findByNode(stage, FocusGraph.CAPSULE_CONTROLS) as ClockView.CapsuleControlsIconView
        val avatar = findByNode(stage, "avatar") as AvatarCircleView
        assertFalse("Outer capsule plate must NOT highlight", plate.focused)
        assertTrue("Controls icon MUST highlight", ctrlIcon.controlFocused)
        assertFalse("Avatar must NOT highlight when controls focused", avatar.avatarFocused)
        for (slot in 0..5) {
            val dockTile = findByNode(stage, "pin$slot") as? TileView
            if (dockTile != null) assertFalse("Dock pin$slot must be unfocused in capsule", dockTile.tileFocused)
        }
        assertEquals(str("a11y_capsule_controls"), ctrlIcon.contentDescription)
        assertEquals(str("a11y_capsule_controls"), AccessibilityLabels.activeDescription(onControls, str))
        saveShot(stage, "M6101_capsule_controls_focus", dir)

        val onAvatar = red.reduce(onControls, Action.Move(Direction.RIGHT)).next
        settle(scene, stage, onAvatar, red, routeChanged = false, snap = true)
        assertFalse(plate.focused)
        assertFalse(ctrlIcon.controlFocused)
        assertTrue(avatar.avatarFocused)
        assertTrue(avatar.contentDescription.toString().contains("Профили"))
        assertTrue(avatar.contentDescription.toString().contains("Дом"))
        assertTrue(AccessibilityLabels.activeDescription(onAvatar, str).contains("Дом"))
        saveShot(stage, "M6101_capsule_avatar_focus", dir)

        // Open S09 Controls -> Wi-Fi focused
        val s09Wifi = red.reduce(onControls, Action.Select).next
        settle(scene, stage, s09Wifi, red, routeChanged = true, snap = true)
        saveShot(stage, "M6101_S09_from_controls_wifi", dir)

        // Open embedded Profiles via S09_PROFILES
        val s09Profiles = s09Wifi
            .let { red.reduce(it, Action.Move(Direction.LEFT)).next }
            .let { red.reduce(it, Action.Move(Direction.DOWN)).next }
            .let { red.reduce(it, Action.Move(Direction.DOWN)).next }
            .let { red.reduce(it, Action.Select).next }
        assertEquals(RouteId.S09, s09Profiles.top.id)
        assertEquals(ControlTab.PROFILES, s09Profiles.s09Tab)
        settle(scene, stage, s09Profiles, red, routeChanged = false, snap = true)
        saveShot(stage, "M6101_S09_profiles_embedded", dir)

        // Mid-reveal 50% shot
        settle(scene, stage, s09Wifi, red, routeChanged = false, snap = true)
        scene.previewControlReveal(0.5f, scale = 1f)
        saveShot(stage, "M6101_S09_reveal_mid_50", dir)
    }

    @Test
    fun multiLayerOverlayVisibilityAndZOrderAboveRecents() {
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val dir = File(System.getProperty("java.io.tmpdir"), "kinotv_m6101_shots")
        val base = baseState(str)

        // [S02, S06b, S09]
        val overFolder = base.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S06b, FocusId(RouteId.S06b, "tile0"), argument = "f1"),
                Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls")
            )
        )
        settle(scene, stage, overFolder, red, routeChanged = true, snap = true)
        assertNotNull("Folder plate must stay visible under S09", findByNode(stage, "plate"))
        assertNotNull("S09 Wi-Fi must be visible", findByNode(stage, FocusGraph.S09_WIFI))

        // [S02, S04, S07, S09]
        val overRecents = base.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S04, FocusId(RouteId.S04, "cell0")),
                Frame(RouteId.S07, FocusId(RouteId.S07, "row0")),
                Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls")
            )
        )
        settle(scene, stage, overRecents, red, routeChanged = true, snap = true)
        assertNotNull("Recents plate must stay visible under S09", findByNode(stage, "recentsPlate"))
        val recentsTile = findByNode(stage, "row0") as? TileView
        assertNotNull(recentsTile)
        assertFalse("Background Recents focus must be suppressed under S09", recentsTile!!.tileFocused)

        var maxRecentsZ = 0f
        var minS09Z = Float.MAX_VALUE
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
            if (lp.nodeId.startsWith("recents") || lp.nodeId.startsWith("recentLabel") || lp.nodeId == "row0") {
                if (lp.zOrder > maxRecentsZ) maxRecentsZ = lp.zOrder
            }
            if (lp.nodeId.startsWith("ctrl_") || lp.nodeId == FocusGraph.S09_TAB_CONTROLS || lp.nodeId == FocusGraph.S09_TAB_PROFILES) {
                if (lp.zOrder < minS09Z) minS09Z = lp.zOrder
            }
        }
        assertTrue("Every S09 node zOrder ($minS09Z) must be strictly above Recents ($maxRecentsZ)", minS09Z > maxRecentsZ)
        val morphZ = (scene.launchMorphOverlay.layoutParams as StageLayout.LayoutParams).zOrder
        assertTrue("LaunchMorphOverlay ($morphZ) must stay above S09 focused (${Control.Z_FOCUSED})", morphZ > Control.Z_FOCUSED)
        saveShot(stage, "M6101_S09_over_S07_recents", dir)
    }

    @Test
    fun revealClipUniformScaleStaggerReversalAndReduceMotion() {
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))

            val home = baseState(str, reduceMotion = false)
            settle(scene, stage, home, red, routeChanged = true, snap = true)

            // Preview 50%: clip finite, uniform scale, row stagger monotonically non-increasing
            val s09 = red.reduce(home, Action.Menu).next
            settle(scene, stage, s09, red, routeChanged = true, snap = true)
            scene.previewControlReveal(0.5f, scale = 1f)

            val tab = findByNode(stage, FocusGraph.S09_TAB_CONTROLS)!!
            val wifi = findByNode(stage, FocusGraph.S09_WIFI)!!
            val bt = findByNode(stage, FocusGraph.S09_BLUETOOTH)!!
            val settings = findByNode(stage, FocusGraph.S09_SETTINGS)!!
            val profilesBtn = findByNode(stage, FocusGraph.S09_PROFILES)!!

            val clip = (wifi.layoutParams as StageLayout.LayoutParams).clipBottomStagePx
            assertTrue("clipBottomStagePx must be finite mid-reveal", clip.isFinite())
            assertTrue("scaleX == scaleY (uniform scaling, no stretched text)", abs(wifi.scaleX - wifi.scaleY) < 0.0001f)
            assertTrue("row0 alpha >= row1 alpha", tab.alpha >= wifi.alpha - 0.001f)
            assertTrue("row1 alpha >= row2 alpha", wifi.alpha >= bt.alpha - 0.001f)
            assertTrue("row2 alpha >= row3 alpha", bt.alpha >= settings.alpha - 0.001f)
            assertTrue("row3 alpha >= row4 alpha", settings.alpha >= profilesBtn.alpha - 0.001f)

            fun stepFrames(totalMs: Long) {
                var elapsed = 0L
                while (elapsed < totalMs) {
                    main.idleFor(16, TimeUnit.MILLISECONDS)
                    elapsed += 16L
                }
            }
            // Reset to closed, then open animated and reverse mid-open
            scene.cancelAnimations()
            settle(scene, stage, home, red, routeChanged = true, snap = true)
            val s09Anim = red.reduce(home, Action.Menu).next
            scene.render(RenderModelMapper.map(s09Anim, red, "21:41", "27 декабря"), routeChanged = true, snapAnimations = false)
            stepFrames(120)
            val pMidOpen = scene.controlRevealProgress
            assertTrue("Mid-open progress must be in (0, 1), got $pMidOpen", pMidOpen > 0.05f && pMidOpen < 0.99f)

            // Interrupt open with Back -> S09 stays visible and closes from pMidOpen
            val closingState = red.reduce(s09Anim, Action.Back).next
            scene.render(RenderModelMapper.map(closingState, red, "21:41", "27 декабря"), routeChanged = true, snapAnimations = false)
            assertEquals("S09 must remain visible at start of close animation", View.VISIBLE, findByNode(stage, FocusGraph.S09_WIFI)?.visibility)
            assertEquals("Close must start continuously from mid-open progress", pMidOpen, scene.controlRevealProgress, 0.05f)

            // Interrupt close with Menu -> smoothly reopens from intermediate progress
            stepFrames(64)
            val pMidClose = scene.controlRevealProgress
            assertTrue("Mid-close progress must drop below mid-open ($pMidClose < $pMidOpen)", pMidClose < pMidOpen)
            val reopen = red.reduce(closingState, Action.Menu).next
            scene.render(RenderModelMapper.map(reopen, red, "21:41", "27 декабря"), routeChanged = true, snapAnimations = false)
            assertEquals("Reopen must continue from mid-close progress", pMidClose, scene.controlRevealProgress, 0.05f)

            // Finish open, then close completely and confirm hidden & clip cleared
            stepFrames(400)
            assertEquals(1f, scene.controlRevealProgress, 0.001f)
            val finalClose = red.reduce(reopen, Action.Back).next
            scene.render(RenderModelMapper.map(finalClose, red, "21:41", "27 декабря"), routeChanged = true, snapAnimations = false)
            stepFrames(350)
            assertEquals(0f, scene.controlRevealProgress, 0.001f)
            assertEquals(null, findByNode(stage, FocusGraph.S09_WIFI))

            // ReduceMotion snaps synchronously
            val rmHome = baseState(str, reduceMotion = true)
            settle(scene, stage, rmHome, red, routeChanged = true, snap = false)
            val rmS09 = red.reduce(rmHome, Action.Menu).next
            scene.render(RenderModelMapper.map(rmS09, red, "21:41", "27 декабря"), routeChanged = true, snapAnimations = false)
            assertEquals(1f, scene.controlRevealProgress, 0.001f)
            val rmWifi = findByNode(stage, FocusGraph.S09_WIFI)!!
            assertFalse((rmWifi.layoutParams as StageLayout.LayoutParams).clipBottomStagePx.isFinite())
            val rmClosed = red.reduce(rmS09, Action.Back).next
            scene.render(RenderModelMapper.map(rmClosed, red, "21:41", "27 декабря"), routeChanged = true, snapAnimations = false)
            assertEquals(0f, scene.controlRevealProgress, 0.001f)
            assertEquals(null, findByNode(stage, FocusGraph.S09_WIFI))
        } finally {
            ShadowChoreographer.setPaused(paused)
            ShadowChoreographer.setFrameDelay(delay)
        }
    }
}
