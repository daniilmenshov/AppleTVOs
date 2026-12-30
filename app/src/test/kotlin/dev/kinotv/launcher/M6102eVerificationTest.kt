package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import android.text.TextPaint
import android.view.View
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
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.FontStorage
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AppleSpinnerView
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.ControlGlassTileView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView
import org.junit.After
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
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M6102eVerificationTest {

    @After
    fun tearDown() {
        val ctx = RuntimeEnvironment.getApplication()
        FontStorage.resetToBuiltIn(ctx)
        Theme.reloadFonts(ctx)
    }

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
                    ItemId.app("com.amazon.bueller.photos") -> "ic_tile_photos"
                    ItemId.app("com.amazon.bueller.music") -> "ic_tile_music"
                    ItemId.app("org.videolan.vlc") -> "ic_tile_vlc"
                    ItemId.app("com.amazon.firetv.video") -> "ic_tile_video"
                    ItemId.app("com.amazon.firetv.games") -> "ic_tile_games"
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

    private fun demoItems(): List<Item> {
        val core = listOf(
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
        val extra = (0 until 18).map { i ->
            val style = listOf("ocean", "blue", "purple", "pink", "gold", "gray")[i % 6]
            Item(ItemId.app("com.demo.app$i"), "Сервис ${i + 1}", "com.demo.app$i", true, "app$i", ItemCategory.APP, style)
        }
        return core + extra
    }

    private fun baseState(): UiState {
        val folder = Folder(
            id = "f_media",
            title = "Медиа",
            items = listOf(
                ItemId.app("com.netflix.ninja"),
                ItemId.app("com.amazon.firetv.youtube"),
                ItemId.app("org.videolan.vlc"),
                ItemId.app("com.amazon.firetv.games")
            )
        )
        val profile = Profile(
            id = "home",
            title = "Даниил",
            pins = Layout.defaultPins(),
            folders = listOf(folder),
            avatar = "memoji:0"
        )
        val layout = Layout.safeDefault("ru", onboarded = true).copy(
            profiles = listOf(profile),
            activeProfile = "home"
        )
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
        routeChanged: Boolean = true,
        beforeDraw: (() -> Unit)? = null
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
        beforeDraw?.invoke()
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
    fun fontStorageImportsMultiWeightValidatesRejectsCorruptAndResets() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals("SF Pro", FontStorage.deriveDisplayName("SF-Pro-Display-Regular.otf"))
        assertEquals(FontStorage.FontWeightSlot.SEMIBOLD, FontStorage.classifyWeight("SF-Pro-Display-Semibold.otf"))
        assertFalse(FontStorage.isAllowedFontFilename("../evil.ttf"))
        assertFalse(FontStorage.isAllowedFontFilename("notes.txt"))

        // Copy real bundled Inter TTF bytes into a temp drop-in dir renamed as SF-Pro-Display-*
        val tempDir = File(ctx.cacheDir, "font_dropin_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val resDir = File("src/main/res/font")
        File(resDir, "inter_regular.ttf").copyTo(File(tempDir, "SF-Pro-Display-Regular.ttf"), overwrite = true)
        File(resDir, "inter_medium.ttf").copyTo(File(tempDir, "SF-Pro-Display-Medium.ttf"), overwrite = true)
        File(resDir, "inter_semibold.ttf").copyTo(File(tempDir, "SF-Pro-Display-Semibold.ttf"), overwrite = true)
        File(resDir, "inter_bold.ttf").copyTo(File(tempDir, "SF-Pro-Display-Bold.ttf"), overwrite = true)

        val imported = FontStorage.importFromDirectory(ctx, tempDir)
        assertEquals("SF Pro", imported)
        Theme.reloadFonts(ctx)
        assertEquals("SF Pro", Theme.activeCustomFontName)
        assertNotNull(FontStorage.loadCustomFontSet(ctx))

        // Invalid/corrupt stream must be rejected without clobbering active font
        val bad = FontStorage.importFromStream(ctx, "Broken.ttf") {
            ByteArrayInputStream("not a valid font file".toByteArray())
        }
        assertNull(bad)
        assertEquals("SF Pro", FontStorage.activeCustomFontName(ctx))

        // Reset restores built-in Inter
        FontStorage.resetToBuiltIn(ctx)
        Theme.reloadFonts(ctx)
        assertNull(Theme.activeCustomFontName)
        assertTrue(Theme.isInterLoaded)
        tempDir.deleteRecursively()
    }

    @Test
    fun proportionalClockShadowlessControlsSpinnerScrollAndSixScreenshots() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val dir = File(System.getProperty("java.io.tmpdir"), "kinotv_m6102e_shots")
        val base = baseState()

        // 1. S02 Home with proportional clockStyle numerals
        renderAndSave(scene, stage, red, base, "M6102e_S02_clock_proportional", dir)
        val timeLabel = findByNode(stage, "time") as ClockView.LabelView
        assertFalse(timeLabel.tabularNums)
        assertTrue(timeLabel.clockStyle)
        val clockPlate = findByNode(stage, "clock") as GlassPlate
        assertEquals(196, (clockPlate.layoutParams as StageLayout.LayoutParams).virtualRect.w)
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
        Theme.configureTextPaint(p, weight = 500, textSizeVirtual = 32f, stageScale = 1f, tabularNums = false, clockStyle = true)
        assertTrue("Proportional clock: 11:11 should be narrower than 88:88", p.measureText("11:11") < p.measureText("88:88"))
        assertEquals("case", p.fontFeatureSettings)

        // 2. S04 Library scrolled to row 1 (dock glides up, row 1 is anchored at top)
        val s04Row1 = base.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S04, FocusId(RouteId.S04, FocusGraph.cellNode(6)), firstRow = 1, preferredCol = 0)
            )
        )
        renderAndSave(scene, stage, red, s04Row1, "M6102e_S04_row1_scrolled", dir)
        assertNotNull(findByNode(stage, "label6"))
        assertNull(findByNode(stage, "label7"))
        val plateInS04 = findByNode(stage, "plate")
        assertNull("Dock must slide off-screen above top edge at firstRow=1", plateInS04)

        // 3. S06b Folder with clean icon-only tiles and focused-only caption below tile
        val s06b = base.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S06b, FocusId(RouteId.S06b, FocusGraph.tileNode(0)), argument = "f_media")
            )
        )
        renderAndSave(scene, stage, red, s06b, "M6102e_S06b_folder_focused_label", dir)
        val tile0 = findByNode(stage, "tile0") as TileView
        assertFalse(tile0.showTitleWithIcon)
        assertNotNull(findByNode(stage, "tileLabel0"))
        assertNull(findByNode(stage, "tileLabel1"))

        // 4. S09 Control Center without shadows (IMG_2614)
        val s09 = base.copy(
            s09Tab = ControlTab.CONTROLS,
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls")
            )
        )
        renderAndSave(scene, stage, red, s09, "M6102e_S09_controls_no_shadows", dir)
        val wifi = findByNode(stage, FocusGraph.S09_WIFI) as ControlGlassTileView
        val airplay = findByNode(stage, FocusGraph.S09_RECEIVER) as ControlGlassTileView
        assertFalse(wifi.castsFocusShadow)
        assertFalse(wifi.castsAmbientShadow)
        assertFalse(airplay.castsFocusShadow)
        assertFalse(airplay.castsAmbientShadow)

        // 5. S11 Row 9 Interface Font settings (root then subpage)
        val s11Font = base.copy(
            settingsDetailRow = 9,
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S11, FocusId(RouteId.S11, "row9"), firstRow = 2)
            )
        )
        renderAndSave(scene, stage, red, s11Font, "M6102e_S11_font_settings", dir)
        assertNotNull(findByNode(stage, "row9"))
        val s11FontSub = red.reduce(s11Font, dev.kinotv.core.state.Action.Select).next
        renderAndSave(scene, stage, red, s11FontSub, "M6102e_S11_font_settings", dir)
        assertNotNull(findByNode(stage, "value0"))
        assertNotNull(findByNode(stage, "value1"))
        assertNotNull(findByNode(stage, "value2"))

        // 6. S15 Pairing dialog with 8-spoke AppleSpinnerView (IMG_2611)
        val s15 = base.copy(
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.CONNECTING, senderName = "iPhone", pinDisplay = "4821"),
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S15, FocusId(RouteId.S15, "cancel"))
            )
        )
        renderAndSave(scene, stage, red, s15, "M6102e_S15_apple_spinner", dir) {
            val sp = findByNode(stage, "pairSpinner") as AppleSpinnerView
            sp.previewStep(3)
        }
        val spinner = findByNode(stage, "pairSpinner") as AppleSpinnerView
        assertEquals(View.VISIBLE, spinner.visibility)
        spinner.stop()
    }
}
