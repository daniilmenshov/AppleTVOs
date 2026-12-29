package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Looper
import android.text.TextPaint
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
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.Motion
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.WiggleClock
import dev.kinotv.launcher.ui.widgets.LaunchMorphOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M610VerificationTest {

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

    private fun demoItems(str: (String) -> String, locale: String): List<Item> = listOf(
        Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "night"),
        Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "white"),
        Item(ItemId.app("com.amazon.cloud9"), str("tile_internet"), "com.amazon.cloud9", true, "silk", ItemCategory.APP, "ocean"),
        Item(ItemId.LOCAL_RECEIVER, str("tile_airplay"), null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
        Item(ItemId.app("com.amazon.venezia"), str("tile_store"), "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, str("tile_settings"), null, true, "local:settings", ItemCategory.LOCAL, "gray"),
        Item(ItemId.LOCAL_YT_MUSIC, str("tile_yt_music"), null, true, "local:yt_music", ItemCategory.LOCAL, "white"),
        Item(ItemId.LOCAL_SEARCH, str("tile_search"), null, true, "local:search", ItemCategory.LOCAL, "night"),
        Item(ItemId.app("com.example.photos"), if (locale == "de") "Fotos" else "Фото", "com.example.photos", true, "photos", ItemCategory.APP, "white"),
        Item(ItemId.app("com.example.files"), if (locale == "de") "Dateien" else "Файлы", "com.example.files", true, "files", ItemCategory.APP, "blue"),
        Item(ItemId.app("com.example.downloads"), if (locale == "de") "Downloads" else "Загрузки", "com.example.downloads", true, "dl", ItemCategory.APP, "night"),
        Item(ItemId.app("com.example.games"), if (locale == "de") "Spiele" else "Игры", "com.example.games", true, "games", ItemCategory.APP, "ocean"),
        Item(ItemId.app("com.example.video"), if (locale == "de") "Video" else "Видео", "com.example.video", true, "video", ItemCategory.APP, "purple"),
        Item(ItemId.app("com.spocky.projengmenu"), "Projectivy", "com.spocky.projengmenu", true, "projectivy", ItemCategory.APP, "purple")
    )

    private fun renderShot(
        name: String,
        state: UiState,
        destDir: File,
        localeTag: String = state.activeLayout.locale,
        timeText: String = "21:41",
        afterRender: ((SceneHost, StageLayout) -> Unit)? = null
    ) {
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
        val red = KinoReducer()
        val dateText = if (localeTag == "de") "Sonntag, 27. Dezember" else "Воскресенье, 27 декабря"
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)

        val model = RenderModelMapper.map(state, red, timeText, dateText)
        scene.render(model, routeChanged = true, snapAnimations = true)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(3) {
            MediaWorkPool.awaitIdle()
            main.idle()
        }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        afterRender?.invoke(scene, stage)

        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))
        File(destDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun typographyInterTrackingAndTabularClock() {
        val ctx = RuntimeEnvironment.getApplication()
        Theme.init(ctx)
        assertTrue("Inter static TTF fonts must load on API 28", Theme.isInterLoaded)
        val t400 = Theme.typeface(400)
        val t500 = Theme.typeface(500)
        val t600 = Theme.typeface(600)
        val t700 = Theme.typeface(700)
        assertNotSame(t400, t500)
        assertNotSame(t500, t600)
        assertNotSame(t600, t700)
        assertNotSame(t400, t700)

        assertEquals(-0.018f, Theme.letterSpacingFor(48f), 0.0001f)
        assertEquals(-0.010f, Theme.letterSpacingFor(32f), 0.0001f)
        assertEquals(0f, Theme.letterSpacingFor(20f), 0.0001f)

        val clockPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        Theme.configureTextPaint(clockPaint, weight = 500, textSizeVirtual = 32f, stageScale = 1f, tabularNums = true)
        val wNarrow = clockPaint.measureText("11:11")
        val wWide = clockPaint.measureText("88:88")
        assertEquals("Tabular numerals must keep clock width steady", wNarrow, wWide, 0.5f)
    }

    @Test
    fun motionConstantsLaunchMorphAndWiggleClock() {
        assertEquals(185L, Motion.FOCUS_MS)
        assertEquals(140L, Motion.BLUR_MS)
        assertEquals(70L, Motion.PRESS_DOWN_MS)
        assertEquals(100L, Motion.PRESS_UP_MS)
        assertEquals(0.965f, Motion.PRESS_SCALE, 0.0001f)
        assertEquals(220L, Motion.HERO_FADE_MS)
        assertEquals(330L, Motion.DOCK_GRID_MS)
        assertEquals(215L, Motion.PANEL_IN_MS)
        assertEquals(160L, Motion.PANEL_OUT_MS)
        assertEquals(260L, Motion.LAUNCH_EXPAND_MS)
        assertEquals(0f, Motion.LAUNCH_DISPATCH_FRACTION, 0.0001f)
        assertEquals(480L, Motion.WIGGLE_PERIOD_MS)
        assertEquals(0.55f, Motion.WIGGLE_AMPLITUDE_DEG, 0.0001f)

        val ctx = RuntimeEnvironment.getApplication()
        val overlay = LaunchMorphOverlay(ctx)
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        overlay.measure(spec(1920), spec(1080))
        overlay.layout(0, 0, 1920, 1080)

        val src = RectF(62f, 807f, 368f, 991f)
        overlay.previewFrame(src, startRadiusPx = 39f, color = 0xFF14151B.toInt(), progress = 0f)
        assertEquals(39f, overlay.currentCornerRadius, 0.01f)
        overlay.previewFrame(src, startRadiusPx = 39f, color = 0xFF14151B.toInt(), progress = 0.5f)
        assertEquals(19.5f, overlay.currentCornerRadius, 0.01f)
        overlay.previewFrame(src, startRadiusPx = 39f, color = 0xFF14151B.toInt(), progress = 1f)
        assertEquals(0f, overlay.currentCornerRadius, 0.01f)

        // reduceMotion dispatches immediately without starting ValueAnimator
        var reduceDispatches = 0
        overlay.start(src, 39f, 0xFF14151B.toInt(), reduceMotion = true, systemAnimatorScale = 1f, onDispatch = { reduceDispatches++ })
        assertEquals(1, reduceDispatches)
        assertFalse(overlay.isAnimating)
        assertEquals(View.GONE, overlay.visibility)

        // Animated start dispatches synchronously before frame 0 and never dispatches twice
        var animDispatches = 0
        overlay.start(src, 39f, 0xFF14151B.toInt(), reduceMotion = false, systemAnimatorScale = 1f, onDispatch = { animDispatches++ })
        assertEquals("Launch morph must dispatch immediately before animation frame 0", 1, animDispatches)
        assertTrue(overlay.isAnimating)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        assertEquals("Launch morph must dispatch target exactly once", 1, animDispatches)
        overlay.resetImmediate()
        assertFalse(overlay.isAnimating)
        assertEquals(View.GONE, overlay.visibility)

        // WiggleClock bounds, staggered phase, repeat continuity, and disable guards
        val angles = (0 until 6).map { WiggleClock.angleForSlot(elapsedMs = 68L, slotIndex = it) }
        assertTrue(angles.all { abs(it) <= Motion.WIGGLE_AMPLITUDE_DEG + 0.001f })
        assertTrue("Adjacent slots must use distinct wiggle phases", angles.distinct().size >= 4)
        assertEquals(
            WiggleClock.angleForSlot(0L, 2),
            WiggleClock.angleForSlot(WiggleClock.CYCLE_MS, 2),
            0.0001f
        )

        val wiggle = WiggleClock {}
        wiggle.start(reduceMotion = true, systemAnimatorScale = 1f)
        assertFalse(wiggle.isRunning)
        wiggle.start(reduceMotion = false, systemAnimatorScale = 0f)
        assertFalse(wiggle.isRunning)
        wiggle.start(reduceMotion = false, systemAnimatorScale = 1f)
        assertTrue(wiggle.isRunning)
        wiggle.stop()
        assertFalse(wiggle.isRunning)
    }

    @Test
    fun renderAllSixM610VerificationShots() {
        val outDir = File("/tmp/kinotv_m610_shots").apply { mkdirs() }
        val red = KinoReducer()
        val ruStr = strFor(localizedCtx("ru"))
        val deStr = strFor(localizedCtx("de"))

        val ruHome = UiState.initial(
            layout = Layout.safeDefault(locale = "ru", onboarded = true),
            capabilities = Capabilities(isDebugBuild = true)
        ).copy(
            items = demoItems(ruStr, "ru"),
            catalogLoaded = true,
            isResumed = true,
            isVisible = true,
            networkConnected = true,
            networkTransport = "wifi"
        )
        val deHomeHC = UiState.initial(
            layout = Layout.safeDefault(locale = "de", onboarded = true).copy(
                appearance = Appearance(highContrast = true, fontScale = 1.25f)
            ),
            capabilities = Capabilities(isDebugBuild = true, systemFontScale = 1.25f)
        ).copy(
            items = demoItems(deStr, "de"),
            catalogLoaded = true,
            isResumed = true,
            isVisible = true,
            networkConnected = true,
            networkTransport = "ethernet"
        )

        // 1. S02 Home with Inter RU
        renderShot("M610_S02_Inter_RU", ruHome, outDir)

        // 2. S09 Control Center Inter RU 100%
        val ruS09 = red.reduce(ruHome, Action.Menu).next
        assertEquals(RouteId.S09, ruS09.top.id)
        renderShot("M610_S09_Inter_RU_100", ruS09, outDir)

        // 3. S09 Control Center Inter DE 125% High Contrast
        val deS09 = red.reduce(deHomeHC, Action.Menu).next
        assertEquals(RouteId.S09, deS09.top.id)
        renderShot("M610_S09_Inter_DE_125_HC", deS09, outDir, localeTag = "de")

        // 4. S06a Dock wiggle
        var dockWiggle = red.reduce(ruHome, Action.LongSelect).next
        dockWiggle = red.reduce(dockWiggle, Action.Select).next
        assertEquals(RouteId.S06a, dockWiggle.top.id)
        renderShot("M610_S06a_dock_wiggle", dockWiggle, outDir) { scene, _ ->
            scene.previewWiggleFrame(68L)
        }

        // 5. S06a Unified Dock <-> Library (demoted pin0 into Library row 0, Dock visible above)
        val unified = red.reduce(dockWiggle, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S06a, unified.top.id)
        assertTrue(unified.reorderUnifiedView)
        renderShot("M610_S06a_unified_dock_lib", unified, outDir) { scene, _ ->
            scene.previewWiggleFrame(68L)
        }

        // 6. Launch Morph mid-expansion (45%)
        renderShot("M610_launch_morph_mid", ruHome, outDir) { scene, _ ->
            scene.launchMorphOverlay.previewFrame(
                source = RectF(62f, 807f, 368f, 991f),
                startRadiusPx = 39f,
                color = 0xFF14151B.toInt(),
                progress = 0.45f
            )
            assertEquals(View.VISIBLE, scene.launchMorphOverlay.visibility)
            assertEquals(1920, scene.launchMorphOverlay.width)
            assertEquals(1080, scene.launchMorphOverlay.height)
        }

        val expected = listOf(
            "M610_S02_Inter_RU.png",
            "M610_S09_Inter_RU_100.png",
            "M610_S09_Inter_DE_125_HC.png",
            "M610_S06a_dock_wiggle.png",
            "M610_S06a_unified_dock_lib.png",
            "M610_launch_morph_mid.png"
        )
        for (fileName in expected) {
            val f = File(outDir, fileName)
            assertTrue("Expected shot $fileName", f.isFile && f.length() > 10_000L)
        }
    }
}
