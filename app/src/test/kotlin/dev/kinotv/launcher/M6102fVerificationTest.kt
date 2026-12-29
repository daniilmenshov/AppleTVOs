package dev.kinotv.launcher

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.KeyboardLayout
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.SearchMode
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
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
class M6102fVerificationTest {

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
                    ItemId.app("com.amazon.firetv.search") -> "ic_tile_search"
                    else -> null
                }
                val id = resName?.let { ctx.resources.getIdentifier(it, "drawable", ctx.packageName) } ?: 0
                val d = if (id != 0) ctx.getDrawable(id) else null
                val banner = item.id in setOf(
                    ItemId.app("com.netflix.ninja"),
                    ItemId.app("com.amazon.firetv.youtube"),
                    ItemId.LOCAL_YT_MUSIC
                )
                d to banner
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
        Item(ItemId.app("com.amazon.firetv.games"), "Игры", "com.amazon.firetv.games", true, "games", ItemCategory.APP, "purple"),
        Item(ItemId.app("com.amazon.firetv.search"), "Поиск", "com.amazon.firetv.search", true, "search", ItemCategory.APP, "gray")
    )

    private fun baseState(folders: List<Folder> = emptyList()): UiState {
        val base = Layout.safeDefault("ru", onboarded = true)
        val profile = Profile(
            id = "home",
            title = "Даниил Меньшов",
            pins = Layout.defaultPins(),
            folders = folders,
            avatar = "memoji:0"
        )
        return UiState.initial(base.copy(profiles = listOf(profile), activeProfile = "home"), Capabilities(isDebugBuild = true)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = demoItems()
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
        val model = RenderModelMapper.map(state, red, "21:41", "Вторник, 29 декабря")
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
    fun renderAllSevenM6102fScreenshots() {
        val ctx = localizedCtx("ru")
        val red = KinoReducer()
        val (scene, stage) = makeHost(ctx)
        val dir = File("/tmp/kinotv_m6102f_shots").apply { mkdirs() }

        // 1. S05 compact glass popover next to focused YouTube tile on Home
        val s05Home = baseState().copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin1")),
                Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "${ItemId.app("com.amazon.firetv.youtube").raw}|1")
            )
        )
        renderAndSave(scene, stage, red, s05Home, "M6102f_S05_popover_home", dir)

        // 2. S05 compact glass popover on Library with destructive red row focused
        val vlcId = ItemId.app("org.videolan.vlc")
        val s05Lib = baseState().copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S04, FocusId(RouteId.S04, "cell3", vlcId), firstRow = 0),
                Frame(RouteId.S05, FocusId(RouteId.S05, "row2"), argument = "${vlcId.raw}|3")
            )
        )
        renderAndSave(scene, stage, red, s05Lib, "M6102f_S05_popover_library_destructive", dir)

        // 3. S06b Frosted 3x3 Folder with top oval name pill and focused-only caption
        val folder = Folder(
            id = "f_apple",
            title = "Медиа",
            items = listOf(
                ItemId.app("com.netflix.ninja"),
                ItemId.app("com.amazon.firetv.youtube"),
                ItemId.app("com.amazon.cloud9"),
                ItemId.LOCAL_RECEIVER,
                ItemId.app("com.amazon.venezia"),
                ItemId.app("com.amazon.bueller.photos"),
                ItemId.app("com.amazon.bueller.music"),
                ItemId.app("org.videolan.vlc"),
                ItemId.LOCAL_SETTINGS
            )
        )
        val s06b = baseState(folders = listOf(folder)).copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S06b, FocusId(RouteId.S06b, FocusGraph.tileNode(6)), firstRow = 0, argument = "f_apple")
            )
        )
        renderAndSave(scene, stage, red, s06b, "M6102f_S06b_folder_3x3_pill", dir)

        // 4. S08 Floating glass keyboard + Choose a Name recessed input + Continue pill
        val s08Name = baseState().copy(
            searchMode = SearchMode.NEW_PROFILE,
            searchQuery = "Алекс",
            searchKeyboard = KeyboardLayout.RU,
            stack = listOf(Frame(RouteId.S08, FocusId(RouteId.S08, "key7")))
        )
        renderAndSave(scene, stage, red, s08Name, "M6102f_S08_keyboard_choose_name", dir)

        // 5. S08 Floating glass keyboard in Search mode with results
        val s08Search = baseState().copy(
            searchMode = SearchMode.SEARCH,
            searchQuery = "you",
            searchKeyboard = KeyboardLayout.DE,
            stack = listOf(Frame(RouteId.S08, FocusId(RouteId.S08, "key7")))
        )
        renderAndSave(scene, stage, red, s08Search, "M6102f_S08_keyboard_search", dir)

        // 6. S10b Full-screen Choose an Image (Row 0 Personal, Row 1 Animals, Row 2 peeking)
        val s10bRow0 = baseState().copy(
            pendingProfileName = "Даниил Меньшов",
            pendingProfileId = "p_99",
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(0)), firstRow = 0, argument = "new:Даниил Меньшов")
            )
        )
        renderAndSave(scene, stage, red, s10bRow0, "M6102f_S10b_choose_image_row0", dir)

        // 7. S10b Scrolled to Row 2 Monograms showing live initials in 6 vibrant gradients
        val s10bRow2 = s10bRow0.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(12)), firstRow = 1, argument = "new:Даниил Меньшов")
            )
        )
        renderAndSave(scene, stage, red, s10bRow2, "M6102f_S10b_choose_image_monograms", dir)
    }
}
