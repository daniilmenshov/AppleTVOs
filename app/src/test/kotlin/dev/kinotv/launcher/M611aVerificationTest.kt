package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.HeroVisualKind
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer
import dev.kinotv.launcher.ui.widgets.HeroView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611aVerificationTest {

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
        Item(ItemId.app("com.amazon.cloud9"), "Silk", "com.amazon.cloud9", true, "silk", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_RECEIVER, "AirPlay", null, true, "local:receiver", ItemCategory.LOCAL, "amber"),
        Item(ItemId.app("com.amazon.venezia"), "App Store", "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, "Настройки", null, true, "local:settings", ItemCategory.LOCAL, "slate"),
        Item(ItemId.LOCAL_YT_MUSIC, "YouTube Music", null, true, "music", ItemCategory.LOCAL, "red"),
        Item(ItemId.app("com.amazon.avod"), "Prime Video", "com.amazon.avod", true, "primevideo", ItemCategory.APP, "blue"),
        Item(ItemId.app("com.spotify.tv.android"), "Spotify", "com.spotify.tv.android", true, "spotify", ItemCategory.APP, "green"),
        Item(ItemId.app("org.videolan.vlc"), "VLC", "org.videolan.vlc", true, "vlc", ItemCategory.APP, "amber"),
        Item(ItemId.LOCAL_SEARCH, "Поиск", null, true, "local:search", ItemCategory.LOCAL, "slate")
    )

    private fun baseState(
        pins: List<ItemId?> = Layout.defaultPins(),
        heroKey: String? = null
    ): UiState {
        val base = Layout.safeDefault("ru", onboarded = true)
        val profile = Profile(
            id = "home",
            title = "Даниил Меньшов",
            pins = pins,
            avatar = "memoji:0"
        )
        return UiState.initial(base.copy(profiles = listOf(profile), activeProfile = "home"), Capabilities(isDebugBuild = true)).copy(
            items = demoItems(),
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            heroKey = heroKey,
            heroRevision = 4L,
            networkConnected = true,
            networkTransport = "wifi",
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, registered = true, installed = true)
        )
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
            resolveDrawable = { null to false },
            imageCache = cache,
            iconLoader = loader
        )
        return host to stage
    }

    private fun renderAndSave(
        scene: SceneHost,
        stage: StageLayout,
        red: KinoReducer,
        state: UiState,
        name: String,
        dir: File
    ) {
        val model = RenderModelMapper.map(state, red, "21:41", "Среда, 30 декабря")
        scene.render(model, routeChanged = true, snapAnimations = true)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(4) {
            MediaWorkPool.awaitIdle()
            main.idle()
        }
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        dir.mkdirs()
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))
        val out = File(dir, "$name.png")
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("Screenshot missing: ${out.absolutePath}", out.exists() && out.length() > 1024L)
    }

    @Test
    fun resolveHeroShowcaseDistinguishesLocalShowcaseEmblemAndWallpaper() {
        val items = demoItems().associateBy { it.id }

        val netflix = RenderModelMapper.resolveHeroShowcase(baseState(heroKey = "app:com.netflix.ninja"), items)
        assertEquals("builtin:dusk", netflix.wallpaperId)
        assertEquals(HeroVisualKind.LOCAL_SHOWCASE, netflix.visualKind)
        assertTrue(netflix.showcaseKey.startsWith("showcase:app:com.netflix.ninja:"))
        assertNull(netflix.titleKey)
        assertEquals("home|app:com.netflix.ninja|ru|DE|4", netflix.requestKey?.raw)

        val settings = RenderModelMapper.resolveHeroShowcase(baseState(heroKey = ItemId.LOCAL_SETTINGS.raw), items)
        assertEquals(Profile.DEFAULT_WALLPAPER, settings.wallpaperId)
        assertEquals(HeroVisualKind.APP_EMBLEM, settings.visualKind)
        assertEquals("emblem:local:settings", settings.showcaseKey)
        assertNull(settings.titleKey)
        assertEquals("home|local:settings|ru|DE|4", settings.requestKey?.raw)

        val receiver = RenderModelMapper.resolveHeroShowcase(baseState(heroKey = ItemId.LOCAL_RECEIVER.raw), items)
        assertEquals("builtin:midnight", receiver.wallpaperId)
        assertEquals(HeroVisualKind.APP_EMBLEM, receiver.visualKind)
        assertNull(receiver.titleKey)

        val fallback = RenderModelMapper.resolveHeroShowcase(baseState(heroKey = "default"), items)
        assertEquals(HeroVisualKind.WALLPAPER, fallback.visualKind)
        assertEquals(Profile.DEFAULT_WALLPAPER, fallback.wallpaperId)
    }

    @Test
    fun heroViewFreezeHoldsMidFadeRejectsLateLoadAndResumesWithoutRestartOnSameKey() {
        val ctx = localizedCtx("ru")
        val cache = ImageCache()
        val loader = AppIconLoader(ctx, cache, queryPackageManager = false)
        val hero = HeroView(ctx, cache, loader)
        val prevSync = MediaWorkPool.runSynchronously
        MediaWorkPool.runSynchronously = true
        try {
            val specA = HeroView.HeroSpec("emblem:local:settings", "builtin:mountain", HeroVisualKind.APP_EMBLEM, emblemItemId = ItemId.LOCAL_SETTINGS)
            val specB = HeroView.HeroSpec("emblem:local:receiver", "builtin:midnight", HeroVisualKind.APP_EMBLEM, emblemItemId = ItemId.LOCAL_RECEIVER)
            val specC = HeroView.HeroSpec("emblem:app:com.amazon.cloud9", "builtin:ocean", HeroVisualKind.APP_EMBLEM, emblemItemId = ItemId.app("com.amazon.cloud9"))

            hero.setHeroSpec(specA, reduceMotion = false, systemAnimatorScale = 1f, forceImmediate = true)
            assertEquals("emblem:local:settings", hero.currentKeyForTest())

            // Start transition A -> B with motion enabled (fadeAlpha starts at 0f before Choreographer ticks)
            hero.setHeroSpec(specB, reduceMotion = false, systemAnimatorScale = 1f, forceImmediate = false)
            assertEquals("emblem:local:receiver", hero.currentKeyForTest())
            val alphaBeforeFreeze = hero.currentFadeAlphaForTest()

            // Freeze on Library entry
            hero.setBackdropFrozen(frozen = true, reduceMotion = false, systemAnimatorScale = 1f)
            assertTrue(hero.isBackdropFrozen)
            assertEquals(alphaBeforeFreeze, hero.currentFadeAlphaForTest(), 0.001f)

            // Late/new request while frozen must be ignored completely
            hero.setHeroSpec(specC, reduceMotion = false, systemAnimatorScale = 1f, forceImmediate = false)
            assertEquals("emblem:local:receiver", hero.currentKeyForTest())

            // Unfreeze with reduceMotion=true completes fade cleanly without resetting key
            hero.setBackdropFrozen(frozen = false, reduceMotion = true, systemAnimatorScale = 0f)
            assertFalse(hero.isBackdropFrozen)
            assertEquals("emblem:local:receiver", hero.currentKeyForTest())
            assertEquals(1f, hero.currentFadeAlphaForTest(), 0.001f)
        } finally {
            MediaWorkPool.runSynchronously = prevSync
        }
    }

    @Test
    fun heroBackdropRendererProducesBoundedRgb565AndDistinctPalettes() {
        val ctx = localizedCtx("ru")
        val cache = ImageCache()
        val loader = AppIconLoader(ctx, cache, queryPackageManager = false)
        val items = demoItems().associateBy { it.id }

        fun renderCenterGlow(key: String, itemId: ItemId): Pair<Bitmap, Int> {
            val spec = HeroView.HeroSpec("emblem:$key", "builtin:mountain", HeroVisualKind.APP_EMBLEM, items[itemId], itemId)
            val bmp = HeroBackdropRenderer.render(ctx, spec, loader)!!
            assertEquals(HeroBackdropRenderer.HERO_W, bmp.width)
            assertEquals(HeroBackdropRenderer.HERO_H, bmp.height)
            assertEquals(Bitmap.Config.RGB_565, bmp.config)
            assertEquals(1280 * 720 * 2, bmp.allocationByteCount)
            // Sample upper studio glow away from center emblem
            return bmp to bmp.getPixel(360, 220)
        }

        val (settingsBmp, settingsGlow) = renderCenterGlow("local:settings", ItemId.LOCAL_SETTINGS)
        val (airplayBmp, airplayGlow) = renderCenterGlow("local:receiver", ItemId.LOCAL_RECEIVER)
        val (safariBmp, safariGlow) = renderCenterGlow("app:com.amazon.cloud9", ItemId.app("com.amazon.cloud9"))
        val (ytmBmp, ytmGlow) = renderCenterGlow("local:yt_music", ItemId.LOCAL_YT_MUSIC)

        assertNotEquals("Settings vs AirPlay glow must differ", settingsGlow, airplayGlow)
        assertNotEquals("AirPlay vs Safari glow must differ", airplayGlow, safariGlow)
        assertNotEquals("Safari vs YT Music glow must differ", safariGlow, ytmGlow)
        assertTrue("AirPlay glow must be warm orange-ish", Color.red(airplayGlow) > Color.blue(airplayGlow))
        assertTrue("Safari glow must be blue-ish", Color.blue(safariGlow) > Color.red(safariGlow))
        assertTrue("YT Music glow must be red-ish", Color.red(ytmGlow) > Color.green(ytmGlow))

        // White seed color must be luminance-capped so it never washes out the clock
        val (center, mid, edge) = HeroBackdropRenderer.studioRadialPalette(Color.WHITE)
        val centerHsv = FloatArray(3)
        Color.colorToHSV(center, centerHsv)
        assertTrue("Pure white seed must clamp center V <= 0.48", centerHsv[2] <= 0.49f)
        val edgeHsv = FloatArray(3)
        Color.colorToHSV(edge, edgeHsv)
        assertTrue("Edge must stay deep dark", edgeHsv[2] < centerHsv[2])
        assertTrue("Mid must be strictly between center and edge", Color.red(mid) in Color.red(edge)..Color.red(center))

        settingsBmp.recycle()
        airplayBmp.recycle()
        safariBmp.recycle()
        ytmBmp.recycle()
    }

    @Test
    fun renderM611aVisualScreenshots() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val dir = File("/tmp/kinotv_m611a_shots")

        val defaultPins = Layout.defaultPins()
        val ytmPins = listOf(
            ItemId.app("com.netflix.ninja"),
            ItemId.app("com.amazon.firetv.youtube"),
            ItemId.LOCAL_YT_MUSIC,
            ItemId.LOCAL_RECEIVER,
            ItemId.app("com.amazon.cloud9"),
            ItemId.LOCAL_SETTINGS
        )

        // 1. Settings emblem (1-to-1 comparison with IMG_2614.png)
        val s02Settings = baseState(defaultPins, ItemId.LOCAL_SETTINGS.raw).copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin5", ItemId.LOCAL_SETTINGS), preferredCol = 5))
        )
        renderAndSave(scene, stage, red, s02Settings, "M611a_S02_settings_emblem", dir)

        // 2. Settings emblem + S09 Control Center open (direct visual comparison with IMG_2614.png)
        val s02SettingsCc = s02Settings.copy(
            stack = s02Settings.stack + Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls")
        )
        renderAndSave(scene, stage, red, s02SettingsCc, "M611a_S02_settings_with_control_center", dir)

        // 3. AirPlay orange glow & emblem
        val s02Airplay = baseState(defaultPins, ItemId.LOCAL_RECEIVER.raw).copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin3", ItemId.LOCAL_RECEIVER), preferredCol = 3))
        )
        renderAndSave(scene, stage, red, s02Airplay, "M611a_S02_airplay_emblem", dir)

        // 4. Silk / Apple Safari sapphire glow & circular compass emblem (zero white corners)
        val s02Safari = baseState(defaultPins, "app:com.amazon.cloud9").copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin2", ItemId.app("com.amazon.cloud9")), preferredCol = 2))
        )
        renderAndSave(scene, stage, red, s02Safari, "M611a_S02_safari_emblem", dir)

        // 5. YouTube Music crimson glow & red/white circular emblem
        val s02Ytm = baseState(ytmPins, ItemId.LOCAL_YT_MUSIC.raw).copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin2", ItemId.LOCAL_YT_MUSIC), preferredCol = 2))
        )
        renderAndSave(scene, stage, red, s02Ytm, "M611a_S02_ytmusic_emblem", dir)

        // 6. Library S04 frozen blurred Settings emblem backdrop
        val s04Frozen = s02Settings.copy(
            stack = s02Settings.stack + Frame(RouteId.S04, FocusId(RouteId.S04, "cell0", ItemId.app("com.amazon.avod")), firstRow = 0, preferredCol = 5)
        )
        renderAndSave(scene, stage, red, s04Frozen, "M611a_S04_library_frozen_blurred_emblem", dir)
    }
}
