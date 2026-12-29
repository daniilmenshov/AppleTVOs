package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ControlTab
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
import dev.kinotv.core.model.ToastMessage
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.AvatarStorage
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M6102dVerificationTest {

    private fun localizedCtx(tag: String): Context {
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

    private fun makeHost(ctx: Context): Pair<SceneHost, StageLayout> {
        Theme.init(ctx)
        val stage = StageLayout(ctx)
        val cache = ImageCache()
        val loader = AppIconLoader(ctx, cache, queryPackageManager = false)
        val host = SceneHost(
            context = ctx,
            stage = stage,
            str = strFor(ctx),
            strFmt = strFmtFor(ctx),
            resolveDrawable = { item ->
                val resName = when (item.id) {
                    ItemId.app("com.netflix.ninja") -> "ic_tile_netflix"
                    ItemId.app("com.amazon.firetv.youtube") -> "ic_tile_youtube"
                    ItemId.app("com.amazon.cloud9") -> "ic_tile_internet"
                    ItemId.LOCAL_RECEIVER -> "ic_tile_airplay"
                    ItemId.app("com.amazon.venezia") -> "ic_tile_store"
                    ItemId.LOCAL_SETTINGS -> "ic_tile_settings"
                    ItemId.LOCAL_YT_MUSIC -> "ic_tile_yt_music"
                    else -> null
                }
                val id = resName?.let { ctx.resources.getIdentifier(it, "drawable", ctx.packageName) } ?: 0
                val d = if (id != 0) ctx.getDrawable(id) else null
                d to (item.id == ItemId.app("com.netflix.ninja") || item.id == ItemId.app("com.amazon.firetv.youtube") || item.id == ItemId.LOCAL_YT_MUSIC)
            },
            imageCache = cache,
            iconLoader = loader
        )
        return host to stage
    }

    private fun demoItems(): List<Item> = listOf(
        Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "white"),
        Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "white"),
        Item(ItemId.app("com.amazon.cloud9"), "Silk", "com.amazon.cloud9", true, "silk", ItemCategory.APP, "white"),
        Item(ItemId.LOCAL_RECEIVER, "AirPlay", null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
        Item(ItemId.app("com.amazon.venezia"), "Store", "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, "Настройки", null, true, "local:settings", ItemCategory.LOCAL, "gray"),
        Item(ItemId.LOCAL_YT_MUSIC, "YouTube Music", null, true, "local:yt_music", ItemCategory.LOCAL, "white"),
        Item(ItemId.app("com.amazon.bueller.photos"), "Фото", "com.amazon.bueller.photos", true, "photos", ItemCategory.APP, "ocean"),
        Item(ItemId.app("com.amazon.bueller.music"), "Музыка", "com.amazon.bueller.music", true, "music", ItemCategory.APP, "pink"),
        Item(ItemId.app("org.videolan.vlc"), "VLC", "org.videolan.vlc", true, "vlc", ItemCategory.APP, "gold"),
        Item(ItemId.app("com.amazon.firetv.video"), "Видео", "com.amazon.firetv.video", true, "video", ItemCategory.APP, "blue"),
        Item(ItemId.app("com.amazon.firetv.games"), "Игры", "com.amazon.firetv.games", true, "games", ItemCategory.APP, "purple")
    )

    private fun familyProfiles(): List<Profile> = listOf(
        Profile(id = "home", title = "Даниил", pins = Layout.defaultPins(), avatar = "memoji:0"),
        Profile(id = "kate", title = "Катя", pins = Layout.defaultPins(), avatar = "memoji:1"),
        Profile(id = "cat", title = "Оливия", pins = Layout.defaultPins(), avatar = "memoji:2"),
        Profile(id = "dog", title = "Вилли", pins = Layout.defaultPins(), avatar = "memoji:3")
    )

    private fun baseState(profiles: List<Profile> = familyProfiles()): UiState {
        val base = Layout.safeDefault("ru", onboarded = true)
        val layout = base.copy(profiles = profiles, activeProfile = profiles.first().id)
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = demoItems(),
            networkConnected = true,
            networkTransport = "wifi",
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, registered = true, installed = true)
        )
    }

    private fun renderAndSave(
        scene: SceneHost,
        stage: StageLayout,
        red: KinoReducer,
        state: UiState,
        name: String,
        dir: File,
        routeChanged: Boolean = true
    ) {
        val model = RenderModelMapper.map(state, red, "21:41", "Вторник, 29 декабря")
        scene.render(model, routeChanged = routeChanged, snapAnimations = true)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(3) {
            MediaWorkPool.awaitIdle()
            main.idle()
        }
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        dir.mkdirs()
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun findByNode(stage: StageLayout, nodeId: String): View? {
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
            if (lp.nodeId == nodeId && child.visibility == View.VISIBLE) return child
        }
        return null
    }

    @Test
    fun defaultProfileVariantAndAllEightMemojiDrawablesExist() {
        val ctx = localizedCtx("ru")
        val ids = listOf("home", "kate", "p3", "p4", "p5", "p6")
        assertEquals(0, Theme.avatarVariant("home", ids))
        for (i in 0 until Profile.MEMOJI_COUNT) {
            val resId = ctx.resources.getIdentifier("avatar_memoji_$i", "drawable", ctx.packageName)
            assertTrue("Missing drawable avatar_memoji_$i", resId != 0)
        }
        assertTrue(ctx.resources.getIdentifier("ic_panel_controls", "drawable", ctx.packageName) != 0)
        assertTrue(ctx.resources.getIdentifier("ic_panel_photo", "drawable", ctx.packageName) != 0)
    }

    @Test
    fun avatarStorageImportsCenterCropsAndReloadsSafely() {
        val ctx = RuntimeEnvironment.getApplication()
        AvatarStorage.clearCacheForTest()

        // Create a 400x200 landscape bitmap and import via stream
        val src = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val bytes = ByteArrayOutputStream().also { src.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val spec = AvatarStorage.importFromStream(ctx, "home") { ByteArrayInputStream(bytes) }
        assertNotNull(spec)
        assertTrue(spec!!.startsWith("photo:custom_home_"))
        assertTrue(Profile.isValidAvatarSpec(spec))

        val cached = AvatarStorage.loadBitmap(ctx, spec)
        assertNotNull(cached)
        assertEquals(256, cached!!.width)
        assertEquals(256, cached.height)

        // Evict cache and reload from disk
        AvatarStorage.clearCacheForTest()
        val reloaded = AvatarStorage.loadBitmap(ctx, spec)
        assertNotNull(reloaded)
        assertEquals(256, reloaded!!.width)

        // Reject traversal paths
        assertNull(AvatarStorage.loadBitmap(ctx, "photo:../evil.jpg"))
    }

    @Test
    fun glassPlateAndS16TransparencyUpgradeAndRenderAll10Screenshots() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val dir = File(System.getProperty("java.io.tmpdir"), "kinotv_m6102d_shots")
        val base = baseState()

        // 1. S02 closed pill unfocused
        renderAndSave(scene, stage, red, base, "M6102d_S02_pill_unfocused", dir)
        val clockPlate = findByNode(stage, "clock") as GlassPlate
        assertTrue(clockPlate.clearGlassMode)
        assertFalse(clockPlate.focused)
        assertTrue(clockPlate.castsAmbientShadow)
        assertNull(findByNode(stage, FocusGraph.CAPSULE_CONTROLS))

        // 2. S02 closed pill focused
        val pillFocused = base.copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, FocusGraph.CAPSULE_CONTROLS)))
        )
        renderAndSave(scene, stage, red, pillFocused, "M6102d_S02_pill_focused", dir, routeChanged = false)
        assertTrue(clockPlate.focused)
        assertTrue(clockPlate.castsFocusShadow)

        // 3. S09 Controls with exact Apple switch.2 icon
        val s09Ctrl = base.copy(
            s09Tab = ControlTab.CONTROLS,
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls")
            )
        )
        renderAndSave(scene, stage, red, s09Ctrl, "M6102d_S09_controls_switch2", dir)

        // 4. S09 embedded Profiles with generated Memoji/Animoji
        val s09Prof = base.copy(
            s09Tab = ControlTab.PROFILES,
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.profileNode(0)), argument = "root:profiles")
            )
        )
        renderAndSave(scene, stage, red, s09Prof, "M6102d_S09_profiles_memoji", dir, routeChanged = false)

        // 5. S10 full-screen ProfilePicker with Memoji/Animoji
        val s10 = base.copy(
            stack = listOf(Frame(RouteId.S10, FocusId(RouteId.S10, FocusGraph.profileNode(0))))
        )
        renderAndSave(scene, stage, red, s10, "M6102d_S10_picker_memoji", dir)

        // 6. S10b Avatar Picker modal
        val s10b = base.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(1)), argument = "home")
            )
        )
        renderAndSave(scene, stage, red, s10b, "M6102d_S10b_avatar_picker", dir)

        // 7. S02 with Initials monogram ("ДМ") in pill + Liquid Glass v2 toast
        val initialsProfiles = listOf(
            Profile(id = "home", title = "Даниил Меньшов", pins = Layout.defaultPins(), avatar = "initials:0")
        )
        val s02InitialsToast = baseState(initialsProfiles).copy(
            toast = ToastMessage("avatar_updated", id = 42L)
        )
        renderAndSave(scene, stage, red, s02InitialsToast, "M6102d_S02_initials_pill_toast", dir)

        // 8. S17 error sheet Liquid Glass v2
        val s17 = base.copy(
            receiverStatus = ReceiverConnectionState.ERROR.let {
                ReceiverSnapshot(state = it, lastErrorCode = dev.kinotv.core.model.ReceiverErrorCode.OFFLINE)
            },
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
            )
        )
        renderAndSave(scene, stage, red, s17, "M6102d_S17_sheet_liquid_glass", dir)

        // 9. S05 tile menu Liquid Glass v2
        val s05 = base.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin1")),
                Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "${ItemId.app("com.amazon.firetv.youtube").raw}|1")
            )
        )
        renderAndSave(scene, stage, red, s05, "M6102d_S05_menu_liquid_glass", dir)

        // 10. S08 search keyboard Liquid Glass v2
        val s08 = base.copy(
            stack = listOf(Frame(RouteId.S08, FocusId(RouteId.S08, "key0")))
        )
        renderAndSave(scene, stage, red, s08, "M6102d_S08_search_liquid_glass", dir)

        // Verify S16 streamPlate honors appearance.reduceTransparency = false
        val s16 = base.copy(
            s16ControlsVisible = true,
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.STREAMING, senderName = "iPhone"),
            stack = listOf(Frame(RouteId.S16, FocusId(RouteId.S16, "stop")))
        )
        renderAndSave(scene, stage, red, s16, "M6102d_S16_check", dir)
        val s16Plate = findByNode(stage, "plate") as GlassPlate
        assertFalse("S16 streamPlate must NOT hardcode reduceTransparency=true", s16Plate.reduceTransparency)
        File(dir, "M6102d_S16_check.png").delete()

        // Verify tvOS 26 keyboard plate uses clear Liquid Glass v2 and result row samples shared backdrop
        renderAndSave(scene, stage, red, s08, "M6102d_S08_check", dir)
        val kbPlate = findByNode(stage, "keyboard_plate") as GlassPlate
        assertTrue("S08 keyboard_plate must use clearGlassMode", kbPlate.clearGlassMode)
        assertTrue("S08 keyboard_plate must cast ambient shadow", kbPlate.castsAmbientShadow)
        val result0 = findByNode(stage, "result0") as TileView
        assertNotNull("S08 result0 must sample shared Liquid Glass backdrop", result0.glassBackdrop)
        assertTrue(result0.castsAmbientShadow)
        File(dir, "M6102d_S08_check.png").delete()
    }
}
