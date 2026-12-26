package dev.kinotv.launcher

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

/**
 * Repeatable Robolectric API 28 frame-time and heap benchmark for comparing baseline 5.6.0 vs M6.x
 * under identical conditions (100 directional transitions in S02 and S04).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ru-rRU-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M6PerfBenchmarkTest {

    private fun demoItems(str: (String) -> String): List<dev.kinotv.core.model.Item> = listOf(
        dev.kinotv.core.model.Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "night"),
        dev.kinotv.core.model.Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "white"),
        dev.kinotv.core.model.Item(ItemId.app("com.amazon.cloud9"), str("tile_internet"), "com.amazon.cloud9", true, "silk", ItemCategory.APP, "ocean"),
        dev.kinotv.core.model.Item(ItemId.LOCAL_RECEIVER, str("tile_airplay"), null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
        dev.kinotv.core.model.Item(ItemId.app("com.amazon.venezia"), str("tile_store"), "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        dev.kinotv.core.model.Item(ItemId.LOCAL_SETTINGS, str("tile_settings"), null, true, "local:settings", ItemCategory.LOCAL, "gray"),
        dev.kinotv.core.model.Item(ItemId.LOCAL_SEARCH, str("tile_search"), null, true, "local:search", ItemCategory.LOCAL, "night"),
        dev.kinotv.core.model.Item(ItemId.app("com.example.photos"), "Фото", "com.example.photos", true, "photos", ItemCategory.APP, "white"),
        dev.kinotv.core.model.Item(ItemId.app("local.tv.language"), "Язык", "local.tv.language", true, "lang", ItemCategory.APP, "ocean"),
        dev.kinotv.core.model.Item(ItemId.app("com.example.files"), "Файлы", "com.example.files", true, "files", ItemCategory.APP, "blue"),
        dev.kinotv.core.model.Item(ItemId.app("com.example.music"), "Музыка", "com.example.music", true, "music", ItemCategory.APP, "night"),
        dev.kinotv.core.model.Item(ItemId.app("com.example.network"), "Сеть", "com.example.network", true, "net", ItemCategory.APP, "white"),
        dev.kinotv.core.model.Item(ItemId.app("com.example.games"), "Игры", "com.example.games", true, "games", ItemCategory.APP, "ocean"),
        dev.kinotv.core.model.Item(ItemId.app("com.example.downloads"), "Загрузки", "com.example.downloads", true, "dl", ItemCategory.APP, "blue"),
        dev.kinotv.core.model.Item(ItemId.LOCAL_RECOVERY, str("tile_recovery"), null, true, "local:recovery", ItemCategory.LOCAL, "gray"),
        dev.kinotv.core.model.Item(ItemId.app("com.spocky.projengmenu"), "Projectivy", "com.spocky.projengmenu", true, "projectivy", ItemCategory.APP, "purple")
    )

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    @Test
    fun benchmark100MovesS02AndS04() {
        val base = RuntimeEnvironment.getApplication()
        val cfg = Configuration(base.resources.configuration).apply { setLocale(Locale("ru")) }
        val ctx = base.createConfigurationContext(cfg)
        fun key(k: String) = ctx.resources.getIdentifier(k, "string", ctx.packageName)
        fun str(k: String) = if (key(k) == 0) k else ctx.getString(key(k))

        val stage = StageLayout(ctx)
        val imageCache = ImageCache()
        val iconLoader = AppIconLoader(ctx, imageCache, queryPackageManager = false)
        val scene = SceneHost(
            context = ctx,
            stage = stage,
            str = ::str,
            strFmt = { k, args -> if (key(k) == 0) k else ctx.getString(key(k), *args) },
            resolveDrawable = { null to false },
            imageCache = imageCache,
            iconLoader = iconLoader
        )
        val red = KinoReducer()
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val main = Shadows.shadowOf(Looper.getMainLooper())

        var state = UiState.initial(
            layout = Layout.safeDefault(locale = "ru", onboarded = true),
            capabilities = Capabilities(isDebugBuild = true)
        ).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = demoItems(::str)
        )

        // Warmup
        stage.measure(spec(1920), spec(1080))
        scene.render(RenderModelMapper.map(state, red, "21:41", "Четверг, 24 декабря"), routeChanged = true, snapAnimations = true)
        repeat(3) {
            MediaWorkPool.awaitIdle()
            main.idle()
        }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        stage.draw(canvas)

        val rt = Runtime.getRuntime()
        System.gc()
        Thread.sleep(20)
        val memBeforeKb = (rt.totalMemory() - rt.freeMemory()) / 1024L

        // 100 S02 directional moves
        val s02TimesMs = ArrayList<Double>(100)
        var s02LayoutRequests = 0
        var dir = Direction.RIGHT
        var steps = 0
        repeat(100) {
            if (steps >= 5) {
                dir = if (dir == Direction.RIGHT) Direction.LEFT else Direction.RIGHT
                steps = 0
            }
            state = red.reduce(state, Action.Move(dir)).next
            steps++
            val t0 = System.nanoTime()
            scene.render(RenderModelMapper.map(state, red, "21:41", "Четверг, 24 декабря"), routeChanged = false, snapAnimations = false)
            if (stage.isLayoutRequested) {
                s02LayoutRequests++
                stage.measure(spec(1920), spec(1080))
                stage.layout(0, 0, 1920, 1080)
            }
            stage.draw(canvas)
            val t1 = System.nanoTime()
            s02TimesMs.add((t1 - t0) / 1_000_000.0)
            main.idle()
        }

        // Transition into S04
        state = red.reduce(state, Action.Move(Direction.DOWN)).next
        scene.render(RenderModelMapper.map(state, red, "21:41", "Четверг, 24 декабря"), routeChanged = true, snapAnimations = false)
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        stage.draw(canvas)
        main.idle()

        // 100 S04 directional moves
        val s04TimesMs = ArrayList<Double>(100)
        var s04LayoutRequests = 0
        var s04Dir = Direction.RIGHT
        var s04Steps = 0
        repeat(100) {
            if (s04Steps >= 4) {
                s04Dir = if (s04Dir == Direction.RIGHT) Direction.LEFT else Direction.RIGHT
                s04Steps = 0
            }
            state = red.reduce(state, Action.Move(s04Dir)).next
            s04Steps++
            val t0 = System.nanoTime()
            scene.render(RenderModelMapper.map(state, red, "21:41", "Четверг, 24 декабря"), routeChanged = false, snapAnimations = false)
            if (stage.isLayoutRequested) {
                s04LayoutRequests++
                stage.measure(spec(1920), spec(1080))
                stage.layout(0, 0, 1920, 1080)
            }
            stage.draw(canvas)
            val t1 = System.nanoTime()
            s04TimesMs.add((t1 - t0) / 1_000_000.0)
            main.idle()
        }

        System.gc()
        Thread.sleep(20)
        val memAfterKb = (rt.totalMemory() - rt.freeMemory()) / 1024L

        val s02Sorted = s02TimesMs.sorted()
        val s04Sorted = s04TimesMs.sorted()
        val label = System.getProperty("m6.bench.label", "run")
        val report = buildString {
            appendLine("benchmark=$label")
            appendLine("s02_p50_ms=${"%.3f".format(Locale.US, percentile(s02Sorted, 0.50))}")
            appendLine("s02_p95_ms=${"%.3f".format(Locale.US, percentile(s02Sorted, 0.95))}")
            appendLine("s02_layout_requests=$s02LayoutRequests")
            appendLine("s04_p50_ms=${"%.3f".format(Locale.US, percentile(s04Sorted, 0.50))}")
            appendLine("s04_p95_ms=${"%.3f".format(Locale.US, percentile(s04Sorted, 0.95))}")
            appendLine("s04_layout_requests=$s04LayoutRequests")
            appendLine("heap_before_kb=$memBeforeKb")
            appendLine("heap_after_kb=$memAfterKb")
            appendLine("image_cache_bytes=${imageCache.cacheByteSize()}")
        }
        val outDir = File("build/m6_bench").apply { mkdirs() }
        File(outDir, "$label.txt").writeText(report)
        println(report)
    }
}
