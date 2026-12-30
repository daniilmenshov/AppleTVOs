package dev.kinotv.launcher

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.view.View
import java.io.File
import java.io.FileOutputStream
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
import dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer
import dev.kinotv.launcher.ui.widgets.HeroView
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ShortBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611fOptimizationTest {

    private fun blurHorizontalRef(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val diameter = radius * 2 + 1
        for (y in 0 until h) for (x in 0 until w) {
            var a = 0; var r = 0; var g = 0; var b = 0
            for (offset in -radius..radius) {
                val color = src[y * w + (x + offset).coerceIn(0, w - 1)]
                a += (color ushr 24) and 0xFF; r += (color ushr 16) and 0xFF
                g += (color ushr 8) and 0xFF; b += color and 0xFF
            }
            dst[y * w + x] = ((a / diameter) shl 24) or ((r / diameter) shl 16) or
                ((g / diameter) shl 8) or (b / diameter)
        }
    }

    private fun blurVerticalRef(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val diameter = radius * 2 + 1
        for (y in 0 until h) for (x in 0 until w) {
            var a = 0; var r = 0; var g = 0; var b = 0
            for (offset in -radius..radius) {
                val color = src[(y + offset).coerceIn(0, h - 1) * w + x]
                a += (color ushr 24) and 0xFF; r += (color ushr 16) and 0xFF
                g += (color ushr 8) and 0xFF; b += color and 0xFF
            }
            dst[y * w + x] = ((a / diameter) shl 24) or ((r / diameter) shl 16) or
                ((g / diameter) shl 8) or (b / diameter)
        }
    }

    private fun randomArgb(w: Int, h: Int, seed: Long): IntArray {
        val rng = Random(seed)
        return IntArray(w * h) { rng.nextInt() }
    }

    @Test
    fun perf5_slidingWindowBlurIsBitExactAcrossEdgeSizesAndFullFrame() {
        val sizes = listOf(1 to 1, 7 to 5, 480 to 270)
        for ((w, h) in sizes) {
            val src = randomArgb(w, h, seed = (w * 1000 + h).toLong())
            val refPixels = src.copyOf()
            val refScratch = IntArray(src.size)
            val fastPixels = src.copyOf()
            val fastScratch = IntArray(src.size)

            repeat(HeroView.BLUR_PASSES) {
                blurHorizontalRef(refPixels, refScratch, w, h, HeroView.BLUR_RADIUS)
                blurVerticalRef(refScratch, refPixels, w, h, HeroView.BLUR_RADIUS)

                HeroView.blurHorizontalFast(fastPixels, fastScratch, w, h, HeroView.BLUR_RADIUS)
                HeroView.blurVerticalFast(fastScratch, fastPixels, w, h, HeroView.BLUR_RADIUS)
            }

            assertArrayEquals("Bit-exact ARGB mismatch for ${w}x$h", refPixels, fastPixels)
        }
    }

    @Test
    fun perf5_slidingWindowBlurBenchmarkAndScratchTrim() {
        val w = HeroView.BLUR_W
        val h = HeroView.BLUR_H
        val base = randomArgb(w, h, seed = 42L)
        val p1 = base.copyOf()
        val s1 = IntArray(base.size)
        val p2 = base.copyOf()
        val s2 = IntArray(base.size)

        // Warmup
        HeroView.blurHorizontalFast(p2, s2, w, h, HeroView.BLUR_RADIUS)
        HeroView.blurVerticalFast(s2, p2, w, h, HeroView.BLUR_RADIUS)

        val refStart = System.nanoTime()
        repeat(2) {
            System.arraycopy(base, 0, p1, 0, base.size)
            repeat(HeroView.BLUR_PASSES) {
                blurHorizontalRef(p1, s1, w, h, HeroView.BLUR_RADIUS)
                blurVerticalRef(s1, p1, w, h, HeroView.BLUR_RADIUS)
            }
        }
        val refMs = (System.nanoTime() - refStart) / 2.0 / 1_000_000.0

        val fastStart = System.nanoTime()
        repeat(10) {
            System.arraycopy(base, 0, p2, 0, base.size)
            repeat(HeroView.BLUR_PASSES) {
                HeroView.blurHorizontalFast(p2, s2, w, h, HeroView.BLUR_RADIUS)
                HeroView.blurVerticalFast(s2, p2, w, h, HeroView.BLUR_RADIUS)
            }
        }
        val fastMs = (System.nanoTime() - fastStart) / 10.0 / 1_000_000.0
        println("M611f PERF-5 blur 480x270 r=5 x2: ref=${"%.2f".format(refMs)}ms fast=${"%.2f".format(fastMs)}ms speedup=${"%.2f".format(refMs / fastMs)}x")
        assertTrue("Expected sliding-window blur to beat naive reference (ref=$refMs fast=$fastMs)", fastMs < refMs)

        // Verify bounded scratch is populated on blur and released on memory pressure.
        val ctx = RuntimeEnvironment.getApplication()
        val cache = ImageCache()
        val hero = HeroView(ctx, cache)
        val prevSync = MediaWorkPool.runSynchronously
        try {
            MediaWorkPool.runSynchronously = true
            hero.setBackdropBlurEnabled(true)
            hero.setWallpaper("builtin:ocean", reduceMotion = true, systemAnimatorScale = 0f, forceImmediate = true)
            assertTrue("Scratch buffer should be cached after blur", HeroView.hasBlurScratchForTest())
            assertNotNull("Blur tones should be cached in ImageCache", cache.getBlurTones("hero-blur:builtin:ocean"))

            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertFalse("Scratch buffer must be released on UI_HIDDEN", HeroView.hasBlurScratchForTest())

            hero.setWallpaper("builtin:dusk", reduceMotion = true, systemAnimatorScale = 0f, forceImmediate = true)
            assertTrue(HeroView.hasBlurScratchForTest())
            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertFalse("Scratch buffer must be released on RUNNING_CRITICAL", HeroView.hasBlurScratchForTest())
        } finally {
            MediaWorkPool.runSynchronously = prevSync
        }
    }

    @Test
    fun perf6_precomputedTonesMatchGetPixelWithin1e6() {
        val w = HeroView.BLUR_W
        val h = HeroView.BLUR_H
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            Color.argb(255, (x * 255) / w, (y * 255) / h, ((x + y) * 127) / (w + h))
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)

        val expected = SharedGlassBackdrop().apply { update(bmp, null, 1f) }.tonesSnapshotForTest()
        val fastTones = SharedGlassBackdrop.computeTonesFromPixels(pixels, w, h)
        val actual = SharedGlassBackdrop().apply { update(bmp, null, 1f, fastTones) }.tonesSnapshotForTest()

        assertEquals(SharedGlassBackdrop.TONES_SIZE, fastTones.size)
        for (i in expected.indices) {
            assertTrue("Tone mismatch at $i: ${expected[i]} vs ${actual[i]}", abs(expected[i] - actual[i]) < 1e-6f)
        }
    }

    private fun drawStudioBackdropRef(
        bmp: Bitmap,
        cx: Float,
        cy: Float,
        palette: Triple<Int, Int, Int>,
        scale: Float
    ): ShortArray {
        val bayer4x4 = floatArrayOf(
             0f / 16f - 0.5f,  8f / 16f - 0.5f,  2f / 16f - 0.5f, 10f / 16f - 0.5f,
            12f / 16f - 0.5f,  4f / 16f - 0.5f, 14f / 16f - 0.5f,  6f / 16f - 0.5f,
             3f / 16f - 0.5f, 11f / 16f - 0.5f,  1f / 16f - 0.5f,  9f / 16f - 0.5f,
            15f / 16f - 0.5f,  7f / 16f - 0.5f, 13f / 16f - 0.5f,  5f / 16f - 0.5f
        )
        val w = bmp.width
        val h = bmp.height
        val invRadius = 1f / (760f * scale).coerceAtLeast(1f)
        val c0r = Color.red(palette.first).toFloat()
        val c0g = Color.green(palette.first).toFloat()
        val c0b = Color.blue(palette.first).toFloat()
        val c1r = Color.red(palette.second).toFloat()
        val c1g = Color.green(palette.second).toFloat()
        val c1b = Color.blue(palette.second).toFloat()
        val c2r = Color.red(palette.third).toFloat()
        val c2g = Color.green(palette.third).toFloat()
        val c2b = Color.blue(palette.third).toFloat()
        val stepR = 255f / 31f
        val stepG = 255f / 63f
        val stepB = 255f / 31f
        val buf = ShortBuffer.allocate(w * h)
        val arr = buf.array()
        val invMid = 1f / 0.56f
        val invTail = 1f / 0.44f
        val anchorStart = h * 0.48f
        val invAnchorSpan = 1f / (h - anchorStart).coerceAtLeast(1f)
        var idx = 0
        for (y in 0 until h) {
            val dy = y - cy
            val dy2 = dy * dy
            val rowOff = (y and 3) shl 2
            val ay = ((y - anchorStart) * invAnchorSpan).coerceIn(0f, 1f)
            val anchorDim = 1f - 0.52f * (ay * ay * (3f - 2f * ay))
            for (x in 0 until w) {
                val dx = x - cx
                val t = (sqrt(dx * dx + dy2) * invRadius).coerceIn(0f, 1f)
                val r: Float; val g: Float; val b: Float
                if (t <= 0.56f) {
                    val u = t * invMid; val s = u * u * (3f - 2f * u)
                    r = c0r + (c1r - c0r) * s; g = c0g + (c1g - c0g) * s; b = c0b + (c1b - c0b) * s
                } else {
                    val u = (t - 0.56f) * invTail; val s = u * u * (3f - 2f * u)
                    r = c1r + (c2r - c1r) * s; g = c1g + (c2g - c1g) * s; b = c1b + (c2b - c1b) * s
                }
                val d = bayer4x4[rowOff + (x and 3)]
                val r5 = ((r * anchorDim + d * stepR) * (31f / 255f)).roundToInt().coerceIn(0, 31)
                val g6 = ((g * anchorDim + d * stepG) * (63f / 255f)).roundToInt().coerceIn(0, 63)
                val b5 = ((b * anchorDim + d * stepB) * (31f / 255f)).roundToInt().coerceIn(0, 31)
                arr[idx++] = ((r5 shl 11) or (g6 shl 5) or b5).toShort()
            }
        }
        buf.rewind()
        bmp.copyPixelsFromBuffer(buf)
        return arr
    }

    @Test
    fun perf4_studioBackdropLutMatchesReferenceBenchmarkAndTrims() {
        val w = HeroBackdropRenderer.HERO_W
        val h = HeroBackdropRenderer.HERO_H
        val palettes = listOf(
            "Settings" to Triple(0xFF282A30.toInt(), 0xFF16181C.toInt(), 0xFF0A0B0E.toInt()),
            "AirPlay" to Triple(0xFFC95B12.toInt(), 0xFF5E2408.toInt(), 0xFF120703.toInt()),
            "AppStore" to Triple(0xFF0C72E8.toInt(), 0xFF072B66.toInt(), 0xFF040D20.toInt())
        )
        val refBmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val lutBmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val lutBuf = ShortBuffer.allocate(w * h)

        for ((name, palette) in palettes) {
            val refArr = drawStudioBackdropRef(refBmp, 640f, 278f, palette, 1f)
            HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, palette, 1f)
            lutBuf.clear()
            lutBmp.copyPixelsToBuffer(lutBuf)
            val lutArr = lutBuf.array()

            var maxDiff = 0
            var totalDiff = 0L
            for (i in refArr.indices) {
                val p0 = refArr[i].toInt() and 0xFFFF
                val p1 = lutArr[i].toInt() and 0xFFFF
                val dr = abs(((p0 ushr 11) and 0x1F) - ((p1 ushr 11) and 0x1F))
                val dg = abs(((p0 ushr 5) and 0x3F) - ((p1 ushr 5) and 0x3F))
                val db = abs((p0 and 0x1F) - (p1 and 0x1F))
                val m = maxOf(dr, dg, db)
                if (m > maxDiff) maxDiff = m
                totalDiff += dr + dg + db
            }
            val meanDiff = totalDiff.toDouble() / (refArr.size * 3.0)
            println("M611f PERF-4 $name: maxDiff=$maxDiff meanDiff=${"%.5f".format(meanDiff)}")
            assertTrue("$name maxDiff=$maxDiff > 1", maxDiff <= 1)
            assertTrue("$name meanDiff=$meanDiff >= 0.05", meanDiff < 0.05)
        }

        // 5-iteration benchmark on 1280x720
        val airplay = palettes[1].second
        // Warmup
        HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, airplay, 1f)

        val refStart = System.nanoTime()
        repeat(5) {
            drawStudioBackdropRef(refBmp, 640f, 278f, airplay, 1f)
        }
        val refMs = (System.nanoTime() - refStart) / 5.0 / 1_000_000.0

        val fastStart = System.nanoTime()
        repeat(5) {
            HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, airplay, 1f)
        }
        val fastMs = (System.nanoTime() - fastStart) / 5.0 / 1_000_000.0
        println("M611f PERF-4 studio 1280x720: ref=${"%.2f".format(refMs)}ms lut=${"%.2f".format(fastMs)}ms speedup=${"%.2f".format(refMs / fastMs)}x")

        assertTrue("Expected LUT scratch pool to be populated", HeroBackdropRenderer.hasScratchForTest())
        val cache = ImageCache()
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertFalse("Expected LUT scratch pool to be cleared on UI_HIDDEN", HeroBackdropRenderer.hasScratchForTest())

        HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, airplay, 1f)
        assertTrue(HeroBackdropRenderer.hasScratchForTest())
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertFalse("Expected LUT scratch pool to be cleared on RUNNING_CRITICAL", HeroBackdropRenderer.hasScratchForTest())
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

    private fun baseSceneState(stack: List<Frame>, fontScale: Float = 1.0f): UiState {
        val folder = Folder(
            id = "f1",
            title = "Media",
            items = listOf(ItemId.app("com.netflix.ninja"), ItemId.app("com.amazon.firetv.youtube"))
        )
        val p1 = Profile(id = "home", title = "Daniil", pins = Layout.defaultPins(), avatar = "memoji:0", folders = listOf(folder))
        val p2 = Profile(id = "guest", title = "Guest", pins = Layout.defaultPins(), avatar = "memoji:1")
        val layout = Layout.safeDefault("ru", onboarded = true).copy(
            profiles = listOf(p1, p2),
            activeProfile = "home"
        )
        val st = UiState.initial(
            layout,
            Capabilities(isDebugBuild = true, systemAnimatorScale = 0f)
        ).copy(
            stack = stack,
            items = demoItems(),
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            networkConnected = true,
            networkTransport = "wifi",
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, registered = true, installed = true)
        )
        return st.copy(
            layout = st.layout.copy(
                appearance = st.layout.appearance.copy(fontScale = fontScale)
            )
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

    private fun layoutStage(stage: StageLayout) {
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
    }

    private fun renderFrame(scene: SceneHost, reducer: KinoReducer, state: UiState, routeChanged: Boolean) {
        val model = RenderModelMapper.map(state, reducer, "21:41", "Среда")
        scene.render(model, routeChanged = routeChanged, snapAnimations = routeChanged)
    }

    private fun findVisibleNodeWidth(stage: StageLayout, nodeId: String): Int {
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
            if (lp.nodeId == nodeId && child.visibility == View.VISIBLE) return lp.virtualRect.w
        }
        return -1
    }

    private fun findVisibleNodeHeight(stage: StageLayout, nodeId: String): Int {
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
            if (lp.nodeId == nodeId && child.visibility == View.VISIBLE) return lp.virtualRect.h
        }
        return -1
    }

    private fun countVisibleNodesWithPrefix(stage: StageLayout, prefix: String): Int {
        var count = 0
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
            if (lp.nodeId.startsWith(prefix) && child.visibility == View.VISIBLE) count++
        }
        return count
    }

    private fun frame(route: String, node: String, firstRow: Int = 0, argument: String? = null): Frame =
        Frame(route, FocusId(route, node), firstRow = firstRow, argument = argument)

    @Test
    fun perf7_intraScreenFocusMovesAvoidRequestLayout() {
        val ctx = localizedCtx("ru")
        val reducer = KinoReducer()
        val prevSync = MediaWorkPool.runSynchronously
        try {
            MediaWorkPool.runSynchronously = true
            val (scene, stage) = makeHost(ctx)

            fun assertNoLayoutOnFocusMove(label: String, first: UiState, second: UiState) {
                renderFrame(scene, reducer, first, routeChanged = true)
                layoutStage(stage)
                assertFalse("$label: stage should be clean after layout()", stage.isLayoutRequested)
                renderFrame(scene, reducer, second, routeChanged = false)
                assertFalse("$label: intra-screen focus move must not requestLayout()", stage.isLayoutRequested)
            }

            // S05 TileMenu row0 -> row1
            val s05Base = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S05, "row0", argument = "app:com.netflix.ninja|0")
            ))
            assertNoLayoutOnFocusMove(
                "S05 row0->row1",
                s05Base,
                s05Base.copy(stack = listOf(s05Base.stack[0], frame(RouteId.S05, "row1", argument = "app:com.netflix.ninja|0")))
            )

            // S08 Search key0 -> key1
            val s08Base = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S08, FocusGraph.keyNode(0))
            )).copy(searchMode = SearchMode.SEARCH, searchQuery = "")
            assertNoLayoutOnFocusMove(
                "S08 key0->key1",
                s08Base,
                s08Base.copy(stack = listOf(s08Base.stack[0], frame(RouteId.S08, FocusGraph.keyNode(1))))
            )

            // S09 Control Center controls tab & profiles tab
            val s09Ctrl = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S09, FocusGraph.S09_RECEIVER)
            )).copy(s09Tab = ControlTab.CONTROLS)
            assertNoLayoutOnFocusMove(
                "S09 controls",
                s09Ctrl,
                s09Ctrl.copy(stack = listOf(s09Ctrl.stack[0], frame(RouteId.S09, FocusGraph.S09_WIFI)))
            )

            val s09Prof = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S09, FocusGraph.profileNode(0))
            )).copy(s09Tab = ControlTab.PROFILES)
            assertNoLayoutOnFocusMove(
                "S09 profiles",
                s09Prof,
                s09Prof.copy(stack = listOf(s09Prof.stack[0], frame(RouteId.S09, FocusGraph.profileNode(1))))
            )

            // S11 root row0 -> row1
            val s11Root = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S11, "row0")
            ))
            assertNoLayoutOnFocusMove(
                "S11 root row0->row1",
                s11Root,
                s11Root.copy(stack = listOf(s11Root.stack[0], frame(RouteId.S11, "row1")))
            )

            // S11 subpage value0 -> value1 (row0 language subpage)
            val s11Sub = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S11, "value0", argument = "0")
            ))
            assertNoLayoutOnFocusMove(
                "S11 subpage value0->value1",
                s11Sub,
                s11Sub.copy(stack = listOf(s11Sub.stack[0], frame(RouteId.S11, "value1", argument = "0")))
            )

            // S11 row8 profile subpage value0 -> value1
            val s11Row8 = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S11, "value0", argument = "8")
            ))
            assertNoLayoutOnFocusMove(
                "S11 row8 subpage value0->value1",
                s11Row8,
                s11Row8.copy(stack = listOf(s11Row8.stack[0], frame(RouteId.S11, "value1", argument = "8")))
            )

            // S12 Accessibility row0 -> row1
            val s12Base = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S12, "row0")
            ))
            assertNoLayoutOnFocusMove(
                "S12 row0->row1",
                s12Base,
                s12Base.copy(stack = listOf(s12Base.stack[0], frame(RouteId.S12, "row1")))
            )
        } finally {
            MediaWorkPool.runSynchronously = prevSync
        }
    }

    @Test
    fun perf7_layoutStillUpdatesWhenGeometryVisibilityOrFontScaleChanges() {
        val ctx = localizedCtx("ru")
        val reducer = KinoReducer()
        val prevSync = MediaWorkPool.runSynchronously
        try {
            MediaWorkPool.runSynchronously = true
            val (scene, stage) = makeHost(ctx)

            // S06b folder focus label reveal/hide + dynamic actions pill width
            val s06bShort = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S06b, "tile0", argument = "f1")
            ))
            renderFrame(scene, reducer, s06bShort, routeChanged = true)
            layoutStage(stage)
            val shortPillW = findVisibleNodeWidth(stage, "actions")
            assertEquals("Expected focused folder label visible", 1, countVisibleNodesWithPrefix(stage, "tileLabel"))

            val s06bLong = s06bShort.copy(
                layout = s06bShort.layout.copy(
                    profiles = s06bShort.layout.profiles.map { p ->
                        if (p.id == "home") p.copy(folders = listOf(Folder("f1", "Very Long Folder Title Here", p.folders.first().items))) else p
                    }
                ),
                stack = listOf(s06bShort.stack[0], frame(RouteId.S06b, "actions", argument = "f1"))
            )
            renderFrame(scene, reducer, s06bLong, routeChanged = false)
            assertTrue("Expected dynamic pill resize to requestLayout()", stage.isLayoutRequested)
            layoutStage(stage)
            val longPillW = findVisibleNodeWidth(stage, "actions")
            assertTrue("Expected longer folder title to widen pill ($longPillW <= $shortPillW)", longPillW > shortPillW)
            assertEquals("Expected folder tile labels hidden when pill focused", 0, countVisibleNodesWithPrefix(stage, "tileLabel"))

            // S08 typing changes visible result count
            val s08Empty = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S08, FocusGraph.keyNode(0))
            )).copy(searchMode = SearchMode.SEARCH, searchQuery = "")
            renderFrame(scene, reducer, s08Empty, routeChanged = true)
            layoutStage(stage)
            val countAll = countVisibleNodesWithPrefix(stage, "result")

            val s08Filtered = s08Empty.copy(searchQuery = "netflix")
            renderFrame(scene, reducer, s08Filtered, routeChanged = false)
            assertTrue("Expected result count change to requestLayout()", stage.isLayoutRequested)
            layoutStage(stage)
            val countFiltered = countVisibleNodesWithPrefix(stage, "result")
            assertTrue("Expected fewer results for 'netflix' ($countFiltered >= $countAll)", countFiltered < countAll)

            // S10b AvatarPicker scrolling row updates visible row headings/layout
            val s10bRow0 = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S10b, FocusGraph.cellNode(0), firstRow = 0, argument = "home")
            ))
            renderFrame(scene, reducer, s10bRow0, routeChanged = true)
            layoutStage(stage)
            val s10bRow1 = s10bRow0.copy(
                stack = listOf(s10bRow0.stack[0], frame(RouteId.S10b, FocusGraph.cellNode(8), firstRow = 1, argument = "home"))
            )
            renderFrame(scene, reducer, s10bRow1, routeChanged = false)
            assertTrue("Expected AvatarPicker scroll to requestLayout()", stage.isLayoutRequested)
            layoutStage(stage)

            // S11 switching root <-> subpage and fontScale 1.0 -> 1.25
            val s11Normal = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S11, "row0")
            ), fontScale = 1.0f)
            renderFrame(scene, reducer, s11Normal, routeChanged = true)
            layoutStage(stage)
            val normalH = findVisibleNodeHeight(stage, "row0")

            val s11Large = baseSceneState(listOf(
                frame(RouteId.S02, "tile0"),
                frame(RouteId.S11, "row0")
            ), fontScale = 1.25f)
            renderFrame(scene, reducer, s11Large, routeChanged = false)
            assertTrue("Expected fontScale change to requestLayout()", stage.isLayoutRequested)
            layoutStage(stage)
            val largeH = findVisibleNodeHeight(stage, "row0")
            assertNotEquals("Expected S11 row height to scale with fontScale", normalH, largeH)

            val s11ToSub = s11Large.copy(
                stack = listOf(s11Large.stack[0], frame(RouteId.S11, "value0", argument = "0"))
            )
            renderFrame(scene, reducer, s11ToSub, routeChanged = false)
            assertTrue("Expected S11 root->subpage switch to requestLayout()", stage.isLayoutRequested)
            layoutStage(stage)
            assertTrue("Expected subpage value rows visible", countVisibleNodesWithPrefix(stage, "value") > 0)
        } finally {
            MediaWorkPool.runSynchronously = prevSync
        }
    }

    @Test
    fun perf8_opaqueBuiltInTilesUseSharedTrimmedRgb565AndRenderComparisonPng() {
        val ctx = localizedCtx("ru")
        val cache = ImageCache()
        val loader = AppIconLoader(ctx, cache, queryPackageManager = false)
        fun loadForTest(key: String): android.graphics.drawable.Drawable? {
            val previous = MediaWorkPool.runSynchronously
            return try {
                MediaWorkPool.runSynchronously = true
                loader.getOrLoadBuiltInAsync(key, { true }) { }
            } finally { MediaWorkPool.runSynchronously = previous }
        }

        val tileEntries = listOf(
            "local:receiver" to R.drawable.ic_tile_airplay,
            "games" to R.drawable.ic_tile_games,
            "silk" to R.drawable.ic_tile_internet,
            "music" to R.drawable.ic_tile_music,
            "photos" to R.drawable.ic_tile_photos,
            "primevideo" to R.drawable.ic_tile_primevideo,
            "local:search" to R.drawable.ic_tile_search,
            "local:settings" to R.drawable.ic_tile_settings,
            "spotify" to R.drawable.ic_tile_spotify,
            "store" to R.drawable.ic_tile_store,
            "youtube" to R.drawable.ic_tile_stream,
            "netflix" to R.drawable.ic_tile_video,
            "vlc" to R.drawable.ic_tile_vlc
        )

        val retainedBitmaps = mutableListOf<Bitmap>()
        for ((key, resId) in tileEntries) {
            assertEquals("Resource mismatch for $key", resId, loader.builtInIconRes(key))
            val d1 = loadForTest(key) as? BitmapDrawable
            val d2 = loadForTest(key) as? BitmapDrawable
            assertNotNull("Expected BitmapDrawable for $key", d1)
            assertNotNull("Expected BitmapDrawable on second load for $key", d2)
            val b1 = d1!!.bitmap
            val b2 = d2!!.bitmap
            assertEquals("Expected RGB_565 for $key", Bitmap.Config.RGB_565, b1.config)
            assertEquals("Expected 500x300 width for $key", 500, b1.width)
            assertEquals("Expected 500x300 height for $key", 300, b1.height)
            assertEquals("Expected 300_000 bytes for $key", 300_000, b1.allocationByteCount)
            assertEquals("Expected intrinsicWidth 500 for $key", 500, d1.intrinsicWidth)
            assertEquals("Expected intrinsicHeight 300 for $key", 300, d1.intrinsicHeight)
            assertTrue("Expected cache hit to reuse Bitmap for $key", b1 === b2)
            assertTrue("Expected distinct BitmapDrawable wrappers for $key", d1 !== d2)
            retainedBitmaps.add(b1)
        }

        val fullBytes = cache.builtInTileByteSize()
        assertEquals("Expected 13 * 300_000 cached bytes", 13 * 300_000, fullBytes)

        // Vector drawables must still load cleanly and not pollute builtInTileCache.
        for (vecKey in listOf("local:recovery", "folder", "add", "lang")) {
            assertNotNull("Expected vector drawable for $vecKey", loadForTest(vecKey))
        }
        assertEquals("Vectors must not enter builtInTileCache", fullBytes, cache.builtInTileByteSize())

        // Trim behavior must never recycle live bitmaps.
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue(
            "UI_HIDDEN should halve builtInTileCache (${cache.builtInTileByteSize()} > ${ImageCache.DEFAULT_BUILTIN_TILE_MAX_BYTES / 2})",
            cache.builtInTileByteSize() <= ImageCache.DEFAULT_BUILTIN_TILE_MAX_BYTES / 2
        )
        assertTrue("UI_HIDDEN should retain some warm tiles", cache.builtInTileByteSize() > 0)
        retainedBitmaps.forEach { assertFalse("Evicted bitmap must never be recycled", it.isRecycled) }

        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals("RUNNING_CRITICAL must clear builtInTileCache", 0, cache.builtInTileByteSize())
        retainedBitmaps.forEach { assertFalse("Evicted bitmap must never be recycled", it.isRecycled) }

        // Render side-by-side comparison PNG (ARGB_8888 left vs RGB_565 right + 2x center zoom crop).
        val compareTargets = listOf(
            "settings" to R.drawable.ic_tile_settings,
            "store" to R.drawable.ic_tile_store,
            "airplay" to R.drawable.ic_tile_airplay,
            "search" to R.drawable.ic_tile_search,
            "vlc" to R.drawable.ic_tile_vlc
        )
        val rowH = 340
        val outW = 1480
        val outH = 40 + compareTargets.size * rowH
        val sheet = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(0xFF14161A.toInt())
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 20f
        }
        val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawText("ARGB_8888 (left)  |  RGB_565 (center)  |  2x zoom ARGB vs 565 (right)", 24f, 26f, textPaint)

        for ((idx, pair) in compareTargets.withIndex()) {
            val (name, resId) = pair
            val argb = BitmapFactory.decodeResource(
                ctx.resources, resId,
                BitmapFactory.Options().apply { inScaled = false; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            )
            val rgb565 = BitmapFactory.decodeResource(
                ctx.resources, resId,
                BitmapFactory.Options().apply { inScaled = false; inPreferredConfig = Bitmap.Config.RGB_565 }
            )
            val p0 = IntArray(argb.width * argb.height)
            val p1 = IntArray(rgb565.width * rgb565.height)
            argb.getPixels(p0, 0, argb.width, 0, 0, argb.width, argb.height)
            rgb565.getPixels(p1, 0, rgb565.width, 0, 0, rgb565.width, rgb565.height)
            var sumErr = 0L
            for (i in p0.indices) {
                sumErr += abs(Color.red(p0[i]) - Color.red(p1[i]))
                sumErr += abs(Color.green(p0[i]) - Color.green(p1[i]))
                sumErr += abs(Color.blue(p0[i]) - Color.blue(p1[i]))
            }
            val meanErr = sumErr.toDouble() / (p0.size * 3.0)
            println("M611f PERF-8 $name: meanErr=${"%.3f".format(meanErr)}/255")
            assertTrue("$name meanErr=$meanErr >= 2.5", meanErr < 2.5)

            val top = 40 + idx * rowH
            canvas.drawBitmap(argb, 20f, (top + 28).toFloat(), filterPaint)
            canvas.drawBitmap(rgb565, 540f, (top + 28).toFloat(), filterPaint)

            val crop = Rect(180, 80, 280, 220) // 100x140 -> 2x = 200x280
            canvas.drawBitmap(argb, crop, Rect(1060, top + 28, 1260, top + 308), null)
            canvas.drawBitmap(rgb565, crop, Rect(1264, top + 28, 1464, top + 308), null)
            canvas.drawText("$name (meanErr=${"%.2f".format(meanErr)}/255)", 24f, (top + 20).toFloat(), textPaint)
        }

        val probeDir = File("build/probes").apply { mkdirs() }
        val outFile = File(probeDir, "M611f_PERF8_tile_compare.png")
        FileOutputStream(outFile).use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("Expected comparison PNG to exist at ${outFile.absolutePath}", outFile.isFile && outFile.length() > 10_000L)
    }
}
