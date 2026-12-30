package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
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
class M6103VerificationTest {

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

    private fun baseState(): UiState {
        val base = Layout.safeDefault("ru", onboarded = true)
        val profile = Profile(
            id = "home",
            title = "Даниил Меньшов",
            pins = Layout.defaultPins(),
            avatar = "memoji:0"
        )
        return UiState.initial(base.copy(profiles = listOf(profile), activeProfile = "home"), Capabilities(isDebugBuild = true)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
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
        dir: File
    ) {
        val model = RenderModelMapper.map(state, red, "21:41", "Среда, 30 декабря")
        scene.render(model, routeChanged = true, snapAnimations = true)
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
        val out = File(dir, "$name.png")
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("Screenshot missing: ${out.absolutePath}", out.exists() && out.length() > 1024L)
    }

    @Test
    fun renderAllSixM6103LightMatteSettingsScreenshots() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val dir = File("/tmp/kinotv_m6103_shots").apply { mkdirs() }
        val base = baseState()

        // 1. S11 Root light matte matching IMG_2608.png
        val s11Root = base.copy(
            settingsDetailRow = 4,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "row4"), firstRow = 0))
        )
        renderAndSave(scene, stage, red, s11Root, "M6103_S11_root_light_matte", dir)

        // 2. S11 Grouped Network & Wi-Fi subpage matching IMG_2609.png
        val s11Wifi = base.copy(
            settingsDetailRow = 10,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value0"), firstRow = 5))
        )
        renderAndSave(scene, stage, red, s11Wifi, "M6103_S11_subpage_wifi", dir)

        // 3. S11 Grouped Wallpapers & Screensaver subpage
        val s11Saver = base.copy(
            settingsDetailRow = 1,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value4"), firstRow = 0))
        )
        renderAndSave(scene, stage, red, s11Saver, "M6103_S11_subpage_screensaver", dir)

        // 4. S11 Interface Font subpage with live "Aa" specimen
        val s11Font = base.copy(
            settingsDetailRow = 9,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value0"), firstRow = 2))
        )
        renderAndSave(scene, stage, red, s11Font, "M6103_S11_subpage_font_aa", dir)

        // 5. S11 Root on Row 8 Profile Avatar showing Daniil's live Memoji inside matte squircle
        val s11Avatar = base.copy(
            settingsDetailRow = 8,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "row8"), firstRow = 2))
        )
        renderAndSave(scene, stage, red, s11Avatar, "M6103_S11_row8_avatar_preview", dir)

        // 6. S12 Light matte Accessibility with grouped headers & live sample card
        val s12 = base.copy(
            stack = listOf(Frame(RouteId.S12, FocusId(RouteId.S12, "row0")))
        )
        renderAndSave(scene, stage, red, s12, "M6103_S12_accessibility_light_matte", dir)
    }
}
