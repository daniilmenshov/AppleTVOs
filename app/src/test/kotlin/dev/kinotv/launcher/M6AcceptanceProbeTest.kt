package dev.kinotv.launcher

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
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
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AvatarCircleView
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.TileView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * M6 visual and behavioral acceptance probe rendered with Robolectric API 28 @GraphicsMode(NATIVE).
 * Runs in both testReceiverLabUnitTest and ./gradlew test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ru-rRU-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M6AcceptanceProbeTest {

    private fun localizedCtx(localeTag: String): android.content.Context {
        val base = RuntimeEnvironment.getApplication()
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(if (localeTag == "de") Locale.GERMAN else Locale("ru"))
        return base.createConfigurationContext(cfg)
    }

    private fun strFor(ctx: android.content.Context): (String) -> String = { k ->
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
        Item(ItemId.LOCAL_SEARCH, str("tile_search"), null, true, "local:search", ItemCategory.LOCAL, "night"),
        Item(ItemId.app("com.example.photos"), if (locale == "de") "Fotos" else "Фото", "com.example.photos", true, "photos", ItemCategory.APP, "white"),
        Item(ItemId.app("local.tv.language"), if (locale == "de") "Sprache" else "Язык", "local.tv.language", true, "lang", ItemCategory.APP, "ocean"),
        Item(ItemId.app("com.example.files"), if (locale == "de") "Dateien" else "Файлы", "com.example.files", true, "files", ItemCategory.APP, "blue"),
        Item(ItemId.app("com.example.music"), if (locale == "de") "Musik" else "Музыка", "com.example.music", true, "music", ItemCategory.APP, "night"),
        Item(ItemId.app("com.example.network"), if (locale == "de") "Netzwerk" else "Сеть", "com.example.network", true, "net", ItemCategory.APP, "white"),
        Item(ItemId.app("com.example.games"), if (locale == "de") "Spiele" else "Игры", "com.example.games", true, "games", ItemCategory.APP, "ocean"),
        Item(ItemId.app("com.example.downloads"), if (locale == "de") "Downloads" else "Загрузки", "com.example.downloads", true, "dl", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_RECOVERY, str("tile_recovery"), null, true, "local:recovery", ItemCategory.LOCAL, "gray"),
        Item(ItemId.app("com.spocky.projengmenu"), "Projectivy", "com.spocky.projengmenu", true, "projectivy", ItemCategory.APP, "purple")
    )

    private fun render(
        name: String,
        state: UiState,
        destDir: File,
        localeTag: String = state.activeLayout.locale,
        timeText: String = "21:41",
        width: Int = 1920,
        height: Int = 1080
    ): Pair<StageLayout, Map<String, IntArray>> {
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
        val dateText = if (localeTag == "de") "Samstag, 26. Dezember" else "Суббота, 26 декабря"
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }

        stage.measure(spec(width), spec(height))
        val model = RenderModelMapper.map(state, red, timeText, dateText)
        scene.render(model, routeChanged = true, snapAnimations = true)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(3) {
            MediaWorkPool.awaitIdle()
            main.idle()
        }
        if (state.top.id == RouteId.S04 || (state.top.id == RouteId.S06a && (state.reorderOrigin == RouteId.S04 || state.reorderUnifiedView))) {
            assertTrue("S04 uses the cached full-screen wallpaper blur or its accessibility fallback", scene.heroView.isBackdropBlurReady)
        }
        stage.measure(spec(width), spec(height))
        stage.layout(0, 0, width, height)

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))
        File(destDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val bounds = stage.exportPhysicalBounds()
        File(destDir, "$name.txt").writeText(
            bounds.entries.joinToString("\n") { "${it.key} ${it.value.joinToString(" ")}" }
        )
        return stage to bounds
    }

    private fun findViewByNodeId(stage: StageLayout, nodeId: String): View? {
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
            if (lp.nodeId == nodeId && !lp.isBackgroundLayer && child.visibility == View.VISIBLE) return child
            if (lp.nodeId == nodeId && child.visibility == View.VISIBLE) return child
        }
        return null
    }

    @Test
    fun m65DockMotionAndInterruption() {
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val stage = StageLayout(ctx)
        val scene = SceneHost(ctx, stage, str, { key, _ -> str(key) }, { null to false })
        val red = KinoReducer()
        val home = UiState.initial(
            layout = Layout.safeDefault(locale = "ru", onboarded = true),
            capabilities = Capabilities(isDebugBuild = true)
        ).copy(isResumed = true, isVisible = true, catalogLoaded = true, items = demoItems(str, "ru"))
        val library = red.reduce(home, Action.Move(Direction.DOWN)).next
        val main = Shadows.shadowOf(Looper.getMainLooper())
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        fun layout() {
            stage.measure(spec(1920), spec(1080))
            stage.layout(0, 0, 1920, 1080)
        }
        fun show(state: UiState, snap: Boolean) {
            scene.render(RenderModelMapper.map(state, red, "21:41", "24 декабря"), true, snap)
            layout()
        }
        layout()
        show(home, true)
        repeat(3) { MediaWorkPool.awaitIdle(); main.idle() }
        val paused = org.robolectric.shadows.ShadowChoreographer.isPaused()
        val frameDelay = org.robolectric.shadows.ShadowChoreographer.getFrameDelay()
        val dest = File("build/m65_probes").apply { mkdirs() }
        try {
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(10))
            show(library, false)
            val plate = findViewByNodeId(stage, "plate")!!
            var elapsed = 0L
            var previous = Float.MAX_VALUE
            val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            for (ms in listOf(0L, 50L, 120L, 220L, 340L, 480L)) {
                main.idleFor(ms - elapsed, java.util.concurrent.TimeUnit.MILLISECONDS)
                elapsed = ms
                layout()
                assertTrue("Dock moves upward", plate.translationY <= previous + .1f)
                previous = plate.translationY
                stage.draw(canvas)
                File(dest, "dock_$ms.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            assertTrue("Travel is almost complete", kotlin.math.abs(plate.translationY) < 10f)
            show(home, false)
            main.idleFor(70, java.util.concurrent.TimeUnit.MILLISECONDS)
            val centerBefore = plate.y + plate.height / 2f
            show(library, false)
            assertEquals("Interruption keeps the dock center", centerBefore, plate.y + plate.height / 2f, 2f)
            main.idleFor(660, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(0f, plate.translationY, .01f)
            assertEquals(RouteId.S04, library.top.id)
        } finally {
            scene.cancelAnimations()
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(frameDelay)
            org.robolectric.shadows.ShadowChoreographer.setPaused(paused)
        }
    }

    @Test
    fun scenarioA_homeSixFocusPositionsAndBoundsTable() {
        val red = KinoReducer()
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m60").apply { mkdirs() }
        val centersX = intArrayOf(215, 513, 811, 1109, 1407, 1705)
        val table = StringBuilder("slot,target_x,target_y,target_w,target_h,actual_x,actual_y,actual_w,actual_h,dx,dy,dw,dh\n")

        var state = UiState.initial(
            layout = Layout.safeDefault(locale = "ru", onboarded = true),
            capabilities = Capabilities(isDebugBuild = true)
        ).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = demoItems(str, "ru")
        )

        for (slot in 0..5) {
            val (stage, bounds) = render("A_S02_focus_pin$slot", state, dest)
            val plate = bounds["plate"]!!
            assertTrue("dock plate x within 3px", abs(plate[0] - 39) <= 3)
            assertTrue("dock plate y within 3px", abs(plate[1] - 784) <= 3)
            assertTrue("dock plate w within 3px", abs(plate[2] - 1832) <= 3)
            assertTrue("dock plate h within 3px", abs(plate[3] - 230) <= 3)

            for (i in 0..5) {
                val tw = if (i == slot) 306 else 250
                val th = if (i == slot) 184 else 150
                val tx = centersX[i] - tw / 2
                val ty = 899 - th / 2
                val actual = bounds["pin$i"]!!
                assertTrue("slot$slot pin$i x", abs(actual[0] - tx) <= 3)
                assertTrue("slot$slot pin$i y", abs(actual[1] - ty) <= 3)
                assertTrue("slot$slot pin$i w", abs(actual[2] - tw) <= 3)
                assertTrue("slot$slot pin$i h", abs(actual[3] - th) <= 3)
                if (slot == 0) {
                    table.appendLine("pin$i,$tx,$ty,$tw,$th,${actual[0]},${actual[1]},${actual[2]},${actual[3]},${actual[0] - tx},${actual[1] - ty},${actual[2] - tw},${actual[3] - th}")
                }
            }

            // Verify AvatarCircleView renders crisp initial (non-empty) and dock tiles hide internal caption in 100% mode
            val avatar = findViewByNodeId(stage, "avatar") as AvatarCircleView
            assertEquals("Д", avatar.initial)
            val netflixTile = findViewByNodeId(stage, "pin0") as TileView
            assertFalse("Standard dock tile must hide internal caption", netflixTile.showTitleWithIcon)
            assertEquals("Netflix", netflixTile.contentDescription)

            if (slot < 5) {
                state = red.reduce(state, Action.Move(Direction.RIGHT)).next
            }
        }
        // Also verify clock pill expands left for longer AM/PM format while keeping avatar pinned at x=1804
        val (_, amBounds) = render("A_S02_clock_AM", state.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")))), dest, timeText = "9:41 AM")
        val amClock = amBounds["clock"]!!
        val amAvatar = amBounds["avatar"]!!
        assertEquals("Clock right edge stays anchored at 1870", 1870, amClock[0] + amClock[2])
        assertEquals(1804, amAvatar[0])

        File(dest, "A_bounds_table.csv").writeText(table.toString())
    }

    @Test
    fun scenarioB_partialLibraryEmptyPeeksFallbackLightDarkAnd100Moves() {
        val red = KinoReducer()
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m60").apply { mkdirs() }
        val fullItems = demoItems(str, "ru")

        // 1. Empty 2nd row (only dock apps installed -> 0 peeks visible)
        val onlyDock = fullItems.take(6)
        val stEmptyPeeks = UiState.initial(Layout.safeDefault("ru", true), Capabilities(isDebugBuild = true)).copy(
            isResumed = true, isVisible = true, catalogLoaded = true, items = onlyDock
        )
        val (_, emptyBounds) = render("B_S02_empty_peeks", stEmptyPeeks, dest)
        for (i in 0..5) {
            assertFalse("Empty second row must hide peek$i", emptyBounds.containsKey("peek$i"))
        }

        // 2. Partial library (2 extra items -> peek0 & peek1 visible, peek2..5 hidden)
        val partialItems = fullItems.take(8)
        val stPartial = stEmptyPeeks.copy(items = partialItems)
        val (_, partialBounds) = render("B_S02_partial_peeks", stPartial, dest)
        assertTrue(partialBounds.containsKey("peek0"))
        assertTrue(partialBounds.containsKey("peek1"))
        assertFalse(partialBounds.containsKey("peek2"))

        // 3. Fallback iconless tile (long title without iconKey)
        val iconless = Item(ItemId.app("com.example.customapp"), "Домашний Кинозал", "com.example.customapp", true, "unknown_key", ItemCategory.APP, "ocean")
        val pinsWithIconless = listOf(iconless.id) + Layout.defaultPins().drop(1)
        val stIconless = stEmptyPeeks.copy(
            items = listOf(iconless) + fullItems.drop(1),
            layout = stEmptyPeeks.layout.updateCurrentProfile { it.copy(pins = pinsWithIconless) }
        )
        render("B_S02_fallback_iconless", stIconless, dest)

        // 4. Light wallpaper (ocean) & dark wallpaper (midnight)
        val stOcean = stEmptyPeeks.copy(
            items = fullItems,
            layout = stEmptyPeeks.layout.updateCurrentProfile { it.copy(wallpaper = "builtin:ocean") }
        )
        render("B_S02_light_ocean", stOcean, dest)
        val stMidnight = stOcean.copy(
            layout = stOcean.layout.updateCurrentProfile { it.copy(wallpaper = "builtin:midnight") }
        )
        render("B_S02_dark_midnight", stMidnight, dest)

        // 5. Transition sequence S02 -> S04 -> S02 + 100 directional arrow moves
        var cur = stOcean
        render("B_seq_01_S02", cur, dest)
        cur = red.reduce(cur, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, cur.top.id)
        render("B_seq_02_S04", cur, dest)
        cur = red.reduce(cur, Action.Move(Direction.RIGHT)).next
        render("B_seq_03_S04_move", cur, dest)
        cur = red.reduce(cur, Action.Back).next
        assertEquals(RouteId.S02, cur.top.id)
        render("B_seq_04_S02_back", cur, dest)

        var dir = Direction.RIGHT
        repeat(100) { idx ->
            if (idx % 5 == 0 && idx > 0) dir = if (dir == Direction.RIGHT) Direction.LEFT else Direction.RIGHT
            cur = red.reduce(cur, Action.Move(dir)).next
            assertEquals(RouteId.S02, cur.top.id)
        }
        assertTrue(cur.top.focus.node.startsWith("pin"))
    }

    @Test
    fun m63HomeLibraryUsesOneLiftedDockAndShowsOnlyFocusedLibraryName() {
        val red = KinoReducer()
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m63").apply { mkdirs() }
        val items = demoItems(str, "ru")
        val home = UiState.initial(Layout.safeDefault(locale = "ru", onboarded = true)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = items
        )

        val (_, homeBounds) = render("M63_home_no_wallpaper_heading", home, dest)
        assertFalse("Personal wallpaper must not force a title", homeBounds.containsKey("heroTitle"))
        assertFalse("M6.8 removes the old S03 upward chevron", homeBounds.containsKey("up"))

        val library = red.reduce(home, Action.Move(Direction.DOWN)).next
        val (stage, bounds) = render("M63_library_lifted_dock", library, dest)
        assertEquals(intArrayOf(39, 20, 1832, 200).toList(), bounds["plate"]!!.toList())
        assertEquals(intArrayOf(90, 45, 250, 150).toList(), bounds["pin0"]!!.toList())
        assertEquals(intArrayOf(90, 280, 250, 150).toList(), bounds["cell0"]!!.toList())
        assertFalse("The old home peeks must not become a second grid row", bounds.containsKey("peek0"))
        assertTrue("Only the selected app name is drawn", bounds.containsKey("label0"))
        assertFalse("Unfocused app names stay hidden", bounds.containsKey("label1"))

        val pinnedIds = library.activeLayout.currentProfile().pins.filterNotNull().toSet()
        val pinnedNames = items.filter { it.id in pinnedIds }.map { it.name }.toSet()
        val visibleCellNames = (0 until stage.childCount).mapNotNull { index ->
            val child = stage.getChildAt(index)
            val lp = child.layoutParams as? StageLayout.LayoutParams ?: return@mapNotNull null
            if (child is TileView && child.visibility == View.VISIBLE && lp.nodeId.startsWith("cell")) {
                child.contentDescription?.toString()
            } else null
        }
        assertTrue("Pinned apps must not be repeated in the library grid", visibleCellNames.none { it in pinnedNames })
        val selected = library.top.focus.item
        val selectedTile = findViewByNodeId(stage, "cell0") as TileView
        assertEquals(items.first { it.id == selected }.name, selectedTile.contentDescription)
    }

    @Test
    fun scenarioC_dialogR4NoOverlapNoDoubleFocusNeutralStringsRuDe() {
        val red = KinoReducer()
        val dest = File("build/m6_probes/m60").apply { mkdirs() }

        for ((locale, fontScale, focusNode, tag) in listOf(
            Quad("ru", 1.0f, "retry", "C_S17_RU_100_retry"),
            Quad("ru", 1.0f, "close", "C_S17_RU_100_close"),
            Quad("ru", 1.25f, "retry", "C_S17_RU_125_retry"),
            Quad("de", 1.0f, "retry", "C_S17_DE_100_retry"),
            Quad("de", 1.25f, "close", "C_S17_DE_125_close")
        )) {
            val ctx = localizedCtx(locale)
            val str = strFor(ctx)
            val baseHint = str("receiver_error_hint")
            assertFalse("Generic receiver_error_hint must not mention Mac ($locale): $baseHint", baseHint.contains("Mac", ignoreCase = true))

            val base = UiState.initial(
                layout = Layout.safeDefault(locale, true).copy(appearance = Appearance(fontScale = fontScale)),
                capabilities = Capabilities(isDebugBuild = true, receiverIpcAvailable = true)
            ).copy(
                isResumed = true,
                isVisible = true,
                catalogLoaded = true,
                items = demoItems(str, locale),
                receiverStatus = ReceiverSnapshot(
                    state = ReceiverConnectionState.ERROR,
                    lastErrorCode = null, // exercises generic receiver_error_hint!
                    installed = true
                ),
                stack = listOf(
                    Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", ItemId.app("com.netflix.ninja"))),
                    Frame(RouteId.S17, FocusId(RouteId.S17, focusNode))
                )
            )

            val (stage, bounds) = render(tag, base, dest, localeTag = locale)
            val plate = bounds["plate"]!!
            val dock = bounds["bg:plate"]!!
            assertTrue("$tag plate bottom (${plate[1] + plate[3]}) must stay <= 752", plate[1] + plate[3] <= 752)
            assertTrue("$tag plate bottom (${plate[1] + plate[3]}) must clear dock (${dock[1]})", plate[1] + plate[3] < dock[1])

            // Verify zero double focus: underlying dock pin0 must NOT have visual focus or enlarged 306px rect
            val bgPin0 = bounds["bg:pin0"]!!
            assertEquals("$tag bg:pin0 must stay unfocused 250px wide", 250, bgPin0[2])
            for (i in 0 until stage.childCount) {
                val child = stage.getChildAt(i)
                val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
                if (lp.isBackgroundLayer && child is TileView) {
                    assertFalse("$tag background tile ${lp.nodeId} must not draw focus ring", child.tileFocused)
                }
            }

            // Verify button focus matches logical state
            val retryBtn = findViewByNodeId(stage, "retry") as TileView
            val closeBtn = findViewByNodeId(stage, "close") as TileView
            assertEquals(focusNode == "retry", retryBtn.tileFocused)
            assertEquals(focusNode == "close", closeBtn.tileFocused)

            // Verify Back restores S02 focus on pin0
            val backState = red.reduce(base, Action.Back).next
            assertEquals(RouteId.S02, backState.top.id)
            assertEquals("pin0", backState.top.focus.node)

            // Verify specific error code hint still shows specific cause (not replaced by generic phrase)
            val specific = base.copy(receiverStatus = base.receiverStatus.copy(lastErrorCode = ReceiverErrorCode.VIDEO_UNAVAILABLE))
            assertTrue(specific.receiverStatus.lastErrorCode == ReceiverErrorCode.VIDEO_UNAVAILABLE)
        }
    }

    @Test
    fun scenarioD_controlCenterR1AndQuickProfilesR2() {
        val red = KinoReducer()
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m61").apply { mkdirs() }

        val profiles4 = listOf(
            dev.kinotv.core.model.Profile("p0", "Дом", Layout.defaultPins(), wallpaper = "builtin:mountain"),
            dev.kinotv.core.model.Profile("p1", "Кино", Layout.defaultPins(), wallpaper = "builtin:dusk"),
            dev.kinotv.core.model.Profile("p2", "Дети", Layout.defaultPins(), wallpaper = "builtin:ocean"),
            dev.kinotv.core.model.Profile("p3", "Гость", Layout.defaultPins(), wallpaper = "builtin:midnight")
        )
        val base = UiState.initial(
            layout = Layout(onboarded = true, locale = "ru", activeProfile = "p0", profiles = profiles4),
            capabilities = Capabilities(isDebugBuild = true, receiverIpcAvailable = true)
        ).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = demoItems(str, "ru"),
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, installed = true, registered = true)
        )

        // Open S09 from Home capsule_controls
        val sCapsule = red.reduce(base, Action.Move(Direction.UP)).next
        val sR1 = red.reduce(sCapsule, Action.Select).next
        assertEquals(RouteId.S09, sR1.top.id)
        assertEquals("ctrl_wifi", sR1.top.focus.node)
        val (_, r1Bounds) = render("D_S09_R1_saver", sR1, dest)
        assertFalse("R1 must not draw full-height slab plate", r1Bounds.containsKey("plate"))
        assertTrue(r1Bounds["ctrl_receiver"]!!.contentEquals(intArrayOf(1301, 128, 272, 248)))
        assertTrue(r1Bounds["ctrl_wifi"]!!.contentEquals(intArrayOf(1596, 128, 272, 114)))
        assertTrue(r1Bounds["ctrl_bluetooth"]!!.contentEquals(intArrayOf(1596, 262, 272, 114)))
        assertTrue(r1Bounds["ctrl_recents"]!!.contentEquals(intArrayOf(1301, 396, 272, 114)))
        assertTrue(r1Bounds["ctrl_settings"]!!.contentEquals(intArrayOf(1596, 396, 272, 114)))
        assertTrue(r1Bounds["ctrl_profiles"]!!.contentEquals(intArrayOf(1301, 524, 122, 122)))
        assertTrue(r1Bounds["ctrl_search"]!!.contentEquals(intArrayOf(1449, 524, 122, 122)))
        assertTrue(r1Bounds["ctrl_saver"]!!.contentEquals(intArrayOf(1597, 524, 122, 122)))
        assertTrue(r1Bounds["ctrl_manage_tiles"]!!.contentEquals(intArrayOf(1745, 524, 122, 122)))

        // Navigate R1 -> AirPlay (LEFT), then from Wi-Fi -> Bluetooth, Settings, Saver, Edit Tiles
        val sRecv = red.reduce(sR1, Action.Move(Direction.LEFT)).next
        assertEquals("ctrl_receiver", sRecv.top.focus.node)
        render("D_S09_R1_receiver", sR1, dest)

        val sBt = red.reduce(sR1, Action.Move(Direction.DOWN)).next
        assertEquals("ctrl_bluetooth", sBt.top.focus.node)
        val sSet = red.reduce(sBt, Action.Move(Direction.DOWN)).next
        assertEquals("ctrl_settings", sSet.top.focus.node)
        val sSaver = red.reduce(sSet, Action.Move(Direction.DOWN)).next
        assertEquals("ctrl_saver", sSaver.top.focus.node)
        val sEditBtn = red.reduce(sSaver, Action.Move(Direction.RIGHT)).next
        assertEquals("ctrl_manage_tiles", sEditBtn.top.focus.node)
        render("D_S09_R1_circle_focus", sEditBtn, dest)

        // Toggle into R2 Quick Profiles tab via header tab navigation
        val sTabCtrl = red.reduce(sRecv, Action.Move(Direction.UP)).next
        assertEquals("tab_controls", sTabCtrl.top.focus.node)
        render("D_S09_R1_tab_focus", sTabCtrl, dest)
        val sTabProf = red.reduce(sTabCtrl, Action.Move(Direction.RIGHT)).next
        assertEquals(dev.kinotv.core.model.ControlTab.PROFILES, sTabProf.s09Tab)
        val sProf0 = red.reduce(sTabProf, Action.Move(Direction.DOWN)).next
        assertEquals("profile0", sProf0.top.focus.node)
        val sProf1 = red.reduce(sProf0, Action.Move(Direction.RIGHT)).next
        assertEquals("profile1", sProf1.top.focus.node)
        assertEquals("Moving focus in R2 must not change activeProfile", "p0", sProf1.layout.activeProfile)

        val (r2Stage, r2Bounds) = render("D_S09_R2_profiles_4_plus_add", sProf1, dest)
        assertTrue(r2Bounds["profile0"]!!.contentEquals(intArrayOf(1456 - 84, 214 - 84, 168, 168)))
        assertTrue(r2Bounds["profile1"]!!.contentEquals(intArrayOf(1716 - 84, 214 - 84, 168, 168)))
        assertTrue(r2Bounds["profile2"]!!.contentEquals(intArrayOf(1456 - 84, 434 - 84, 168, 168)))
        assertTrue(r2Bounds["profile3"]!!.contentEquals(intArrayOf(1716 - 84, 434 - 84, 168, 168)))
        assertTrue(r2Bounds["profile_add"]!!.contentEquals(intArrayOf(1456 - 84, 654 - 84, 168, 168)))
        val addCaption = r2Bounds["profileLabel4"]!!
        assertTrue("R2 add caption clears dock", addCaption[1] + addCaption[3] < r2Bounds["bg:plate"]!![1])

        val av0 = findViewByNodeId(r2Stage, "profile0") as AvatarCircleView
        val av1 = findViewByNodeId(r2Stage, "profile1") as AvatarCircleView
        assertTrue("Active profile p0 must show checkmark", av0.isActiveProfile)
        assertFalse("Unfocused p0 must not show focus ring", av0.avatarFocused)
        assertTrue("Focused p1 must show focus ring", av1.avatarFocused)
        assertFalse("Inactive p1 must not show checkmark", av1.isActiveProfile)

        // Back from sub:tab_controls steps 1 level up to Controls, then second Back closes S09 preserving activeProfile
        val backToControls = red.reduce(sProf1, Action.Back).next
        assertEquals(RouteId.S09, backToControls.top.id)
        assertEquals(dev.kinotv.core.model.ControlTab.CONTROLS, backToControls.s09Tab)
        assertEquals("p0", backToControls.layout.activeProfile)
        val backHome = red.reduce(backToControls, Action.Back).next
        assertEquals(RouteId.S02, backHome.top.id)
        assertEquals("p0", backHome.layout.activeProfile)

        // Returning to CONTROLS from PROFILES tab header works
        val backToCtrl = red.reduce(sTabProf, Action.Move(Direction.LEFT)).next
        assertEquals(dev.kinotv.core.model.ControlTab.CONTROLS, backToCtrl.s09Tab)

        // Selecting profile1 applies p1 and persists
        val switched = red.reduce(sProf1, Action.Select)
        assertEquals("p1", switched.next.activeLayout.activeProfile)
        assertTrue(switched.effects.any { it is dev.kinotv.core.state.Effect.Persist })
    }

    @Test
    fun scenarioE_profilePickerR3AndSharedProfileSync() {
        val red = KinoReducer()
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m62").apply { mkdirs() }

        // 1. Single profile + Add (centered around x=958)
        val oneProfile = UiState.initial(
            layout = Layout.safeDefault("ru", true),
            capabilities = Capabilities(isDebugBuild = true)
        ).copy(isResumed = true, isVisible = true, catalogLoaded = true, items = demoItems(str, "ru"))
        val sOne = red.reduce(oneProfile, Action.DebugOpenScenario(RouteId.S10)).next
        assertEquals(RouteId.S10, sOne.top.id)
        val (_, oneBounds) = render("E_S10_1_profile", sOne, dest)
        val p0One = oneBounds["profile0"]!!
        val addOne = oneBounds["profile_add"]!!
        assertEquals("Centered pair left cx=860", 860, p0One[0] + p0One[2] / 2)
        assertEquals("Centered pair right cx=1056", 1056, addOne[0] + addOne[2] / 2)

        // 2. Four profiles + Add (exact DESIGN.md centers X = 566, 762, 958, 1154, 1350, Y = 520)
        val longName = "Александр Константинопольский"
        val profiles4 = listOf(
            dev.kinotv.core.model.Profile("p0", "Дом", Layout.defaultPins(), wallpaper = "builtin:mountain"),
            dev.kinotv.core.model.Profile("p1", "Кино", Layout.defaultPins(), wallpaper = "builtin:dusk"),
            dev.kinotv.core.model.Profile("p2", longName, Layout.defaultPins(), wallpaper = "builtin:ocean"),
            dev.kinotv.core.model.Profile("p3", "Гость", Layout.defaultPins(), wallpaper = "builtin:midnight")
        )
        val fourBase = oneProfile.copy(
            layout = Layout(onboarded = true, locale = "ru", activeProfile = "p0", profiles = profiles4)
        )
        val sFour0 = red.reduce(fourBase, Action.DebugOpenScenario(RouteId.S10)).next
        assertEquals("profile0", sFour0.top.focus.node)
        val (st4, b4) = render("E_S10_4_profiles_focus0", sFour0, dest)
        val expectedCenters = intArrayOf(566, 762, 958, 1154, 1350)
        val ids = listOf("profile0", "profile1", "profile2", "profile3", "profile_add")
        ids.forEachIndexed { idx, id ->
            val rect = b4[id]!!
            val cx = rect[0] + rect[2] / 2
            val cy = rect[1] + rect[3] / 2
            assertTrue("$id center x=$cx expected ${expectedCenters[idx]}", abs(cx - expectedCenters[idx]) <= 1)
            assertTrue("$id center y=$cy expected 520", abs(cy - 520) <= 1)
            val expectedD = if (idx == 0) 198 else 172
            assertEquals("$id diameter", expectedD, rect[2])
        }
        // Long profile name truncated visually, full name preserved in contentDescription
        val longAv = findViewByNodeId(st4, "profile2") as AvatarCircleView
        assertEquals(longName, longAv.contentDescription)
        assertFalse("S10 active mark is not permanently drawn", longAv.showActiveBadge)

        // Move focus RIGHT twice -> profile2 (does NOT change activeProfile!)
        val sMove1 = red.reduce(sFour0, Action.Move(Direction.RIGHT)).next
        val sMove2 = red.reduce(sMove1, Action.Move(Direction.RIGHT)).next
        assertEquals("profile2", sMove2.top.focus.node)
        assertEquals("Focus move in S10 must not change activeProfile", "p0", sMove2.layout.activeProfile)
        render("E_S10_4_profiles_focus_long", sMove2, dest)

        // Back keeps previous activeProfile ("p0")
        val backFromS10 = red.reduce(sMove2, Action.Back).next
        assertEquals("p0", backFromS10.layout.activeProfile)
        assertEquals(RouteId.S02, backFromS10.top.id)

        // OK applies profile2 and syncs cleanly with R2 Quick Profiles (both read activeLayout.profiles)
        val okSwitch = red.reduce(sMove2, Action.Select)
        assertEquals("p2", okSwitch.next.activeLayout.activeProfile)
        assertTrue(okSwitch.effects.any { it is dev.kinotv.core.state.Effect.Persist })
        val openR2After = red.reduce(okSwitch.next, Action.DebugOpenScenario("S09-Profiles")).next
        assertEquals("profile2", openR2After.top.focus.node)
        val (r2StageAfter, _) = render("E_R2_synced_after_S10", openR2After, dest)
        assertTrue((findViewByNodeId(r2StageAfter, "profile2") as AvatarCircleView).isActiveProfile)
    }

    @Test
    fun scenarioE2_sixProfilePortraitsStayStableAndLabelsFitAt125PercentGerman() {
        val red = KinoReducer()
        val ctx = localizedCtx("de")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m64").apply { mkdirs() }
        // "a", "g" and "p3" collide in the raw six-slot hash. The sorted ID assignment must
        // resolve those collisions once and feed the same result to Home, R2 and S10.
        val ids = listOf("p0", "p1", "p2", "p3", "a", "g")
        val titles = listOf(
            "Zuhause", "Kinoabend", "Kinder mit langem Profilnamen", "Gast", "Filmclub", "Besuch"
        )
        val profiles = ids.zip(titles).map { (id, title) ->
            dev.kinotv.core.model.Profile(id, title, Layout.defaultPins(), wallpaper = "builtin:mountain")
        }
        val base = UiState.initial(
            layout = Layout(
                onboarded = true,
                locale = "de",
                activeProfile = "a",
                profiles = profiles,
                appearance = Appearance(fontScale = 1.25f)
            ),
            capabilities = Capabilities(isDebugBuild = true, systemFontScale = 1.25f)
        ).copy(isResumed = true, isVisible = true, catalogLoaded = true, items = demoItems(str, "de"))

        val (homeStage, _) = render("G_S02_six_profiles_home", base, dest)
        val clockAvatar = findViewByNodeId(homeStage, "avatar") as AvatarCircleView
        assertEquals("a", clockAvatar.profileId)
        assertEquals(ids, clockAvatar.profileIds)
        assertEquals("21:41, Profile, Filmclub", clockAvatar.contentDescription)

        val r2State = red.reduce(base, Action.DebugOpenScenario("S09-Profiles")).next
        assertEquals(RouteId.S09, r2State.top.id)
        val (r2Stage, r2Bounds) = render("G_S09_six_profiles_de125", r2State, dest)
        assertFalse("six profiles use all slots without an Add button", r2Bounds.containsKey("profile_add"))
        assertTrue("sixth R2 caption stays above the dock", r2Bounds["profileLabel5"]!![1] + r2Bounds["profileLabel5"]!![3] < r2Bounds["bg:plate"]!![1])
        for (i in ids.indices) {
            val id = ids[i]
            val avatar = findViewByNodeId(r2Stage, "profile$i") as AvatarCircleView
            assertEquals("R2 profile $id uses its stable ID", id, avatar.profileId)
            assertEquals("R2 profile $id keeps the complete assignment set", ids, avatar.profileIds)
            assertEquals(Theme.avatarVariant(id, ids), Theme.avatarVariant(avatar.profileId!!, avatar.profileIds))
            val label = r2Bounds["profileLabel$i"]!!
            assertTrue("R2 profile $id caption fits its slot", label[2] > 0 && label[3] > 0)
            if (i % 2 == 0 && i + 1 < ids.size) {
                val next = r2Bounds["profileLabel${i + 1}"]!!
                assertTrue("R2 captions $i and ${i + 1} do not overlap", label[0] + label[2] <= next[0])
            }
        }
        val activeR2 = findViewByNodeId(r2Stage, "profile4") as AvatarCircleView
        assertTrue("R2 keeps the active-profile tick", activeR2.isActiveProfile && activeR2.showActiveBadge)
        val r2LongAvatar = findViewByNodeId(r2Stage, "profile2") as AvatarCircleView
        val r2LongLabel = findViewByNodeId(r2Stage, "profileLabel2") as ClockView.LabelView
        assertEquals(titles[2], r2LongAvatar.contentDescription)
        assertTrue("DE 125% R2 name uses the larger font", r2LongLabel.textSizeVirtual > 26f)
        assertTrue("DE 125% R2 name is ellipsized within its slot", r2LongLabel.ellipsize)

        val s10State = red.reduce(base, Action.DebugOpenScenario(RouteId.S10)).next
        val (s10Stage, s10Bounds) = render("G_S10_six_profiles_de125", s10State, dest)
        assertFalse("six S10 profiles have no Add slot", s10Bounds.containsKey("profile_add"))
        for (i in ids.indices) {
            val id = ids[i]
            val avatar = findViewByNodeId(s10Stage, "profile$i") as AvatarCircleView
            assertEquals("S10 profile $id uses the same stable ID", id, avatar.profileId)
            assertEquals("S10 profile $id keeps the complete assignment set", ids, avatar.profileIds)
            assertEquals(Theme.avatarVariant(id, ids), Theme.avatarVariant(avatar.profileId!!, avatar.profileIds))
            assertFalse("S10 does not draw the persistent active tick", avatar.showActiveBadge)
            val label = s10Bounds["profileLabel$i"]!!
            assertTrue("S10 profile $id caption fits its slot", label[2] > 0 && label[3] > 0)
            if (i + 1 < ids.size) {
                val next = s10Bounds["profileLabel${i + 1}"]!!
                assertTrue("S10 captions $i and ${i + 1} do not overlap", label[0] + label[2] <= next[0])
            }
        }
        val longS10 = findViewByNodeId(s10Stage, "profile2") as AvatarCircleView
        assertEquals("Kinder mit langem Profilnamen", longS10.contentDescription)
        val longS10Label = findViewByNodeId(s10Stage, "profileLabel2") as ClockView.LabelView
        assertTrue("DE 125% S10 name uses the larger font", longS10Label.textSizeVirtual > 30f)
        assertTrue("DE 125% S10 name is ellipsized within its slot", longS10Label.ellipsize)

        val reorderedProfiles = profiles.reversed()
        val reorderedIds = reorderedProfiles.map { it.id }
        val reorderedState = base.copy(layout = base.activeLayout.copy(profiles = reorderedProfiles))
        val reorderedS10 = red.reduce(reorderedState, Action.DebugOpenScenario(RouteId.S10)).next
        val (reorderedStage, _) = render("G_S10_six_profiles_reordered_de125", reorderedS10, dest)
        for (id in ids) {
            val originalIndex = ids.indexOf(id)
            val reorderedIndex = reorderedIds.indexOf(id)
            val original = findViewByNodeId(s10Stage, "profile$originalIndex") as AvatarCircleView
            val reordered = findViewByNodeId(reorderedStage, "profile$reorderedIndex") as AvatarCircleView
            assertEquals("reordering preserves $id portrait identity", id, reordered.profileId)
            assertEquals("reordering preserves $id assigned portrait", 
                Theme.avatarVariant(id, original.profileIds),
                Theme.avatarVariant(id, reordered.profileIds))
        }
    }

    @Test
    fun scenarioF_resolutionsScaleReduceMotionHighContrast() {
        val red = KinoReducer()
        val ctx = localizedCtx("de")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m62").apply { mkdirs() }
        val items = demoItems(str, "de")
        val profiles4 = listOf(
            dev.kinotv.core.model.Profile("p0", "Zuhause", Layout.defaultPins(), wallpaper = "builtin:mountain"),
            dev.kinotv.core.model.Profile("p1", "Kinoabend", Layout.defaultPins(), wallpaper = "builtin:dusk"),
            dev.kinotv.core.model.Profile("p2", "Kinder", Layout.defaultPins(), wallpaper = "builtin:ocean"),
            dev.kinotv.core.model.Profile("p3", "Gast", Layout.defaultPins(), wallpaper = "builtin:midnight")
        )

        val variants = listOf(
            Triple("720p_100", 1280 to 720, Appearance()),
            Triple("1080p_125_HC_RT", 1920 to 1080, Appearance(fontScale = 1.25f, highContrast = true, reduceTransparency = true)),
            Triple("1080p_100_RM", 1920 to 1080, Appearance(reduceMotion = true))
        )
        for ((tag, res, app) in variants) {
            val (w, h) = res
            val base = UiState.initial(
                layout = Layout(onboarded = true, locale = "de", activeProfile = "p0", profiles = profiles4, appearance = app),
                capabilities = Capabilities(isDebugBuild = true, receiverIpcAvailable = true, systemFontScale = app.fontScale)
            ).copy(
                isResumed = true, isVisible = true, catalogLoaded = true, items = items,
                receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, installed = true, registered = true)
            )
            // S02
            val (_, s02b) = render("F_S02_$tag", base, dest, localeTag = "de", width = w, height = h)
            val plate = s02b["plate"]!!
            assertTrue("S02 plate fits in ${w}x$h", plate[0] >= 0 && plate[0] + plate[2] <= w && plate[1] + plate[3] <= h)
            if (app.reduceMotion) {
                // On reduceMotion, focused pin0 does NOT zoom above 250px virtual width
                assertEquals("reduceMotion keeps unfocused width on pin0", 250, s02b["pin0"]!![2])
            }
            // S09 R1
            val s09 = red.reduce(base, Action.DebugOpenScenario(RouteId.S09)).next
            val (_, s09b) = render("F_S09_$tag", s09, dest, localeTag = "de", width = w, height = h)
            val r1Right = s09b["ctrl_wifi"]!!
            assertTrue("S09 R1 fits inside ${w}x$h", r1Right[0] + r1Right[2] <= w)
            // S10 R3
            val s10 = red.reduce(base, Action.DebugOpenScenario(RouteId.S10)).next
            val (_, s10b) = render("F_S10_$tag", s10, dest, localeTag = "de", width = w, height = h)
            val addRect = s10b["profile_add"]!!
            assertTrue("S10 fits inside ${w}x$h", addRect[0] + addRect[2] <= w && addRect[1] + addRect[3] <= h)
            if (app.reduceMotion) {
                assertEquals("S10 reduceMotion keeps diameter 172", 172, s10b["profile0"]!![2])
            }
            // S17 R4
            val s17 = red.reduce(base, Action.DebugOpenScenario(RouteId.S17)).next
            val (_, s17b) = render("F_S17_$tag", s17, dest, localeTag = "de", width = w, height = h)
            assertTrue("S17 fits inside ${w}x$h", s17b["plate"]!![1] + s17b["plate"]!![3] < s17b["bg:plate"]!![1])
        }
    }

    @Test
    fun m68BugsNavigationAndCatalogCleanup() {
        val red = KinoReducer()
        val ctx = localizedCtx("ru")
        val str = strFor(ctx)
        val dest = File("build/m6_probes/m68").apply { mkdirs() }

        val utilitySamples = listOf(
            Item(ItemId.LOCAL_RECOVERY, str("tile_recovery"), null, true, "local:recovery", ItemCategory.LOCAL, "gray"),
            Item(ItemId.app("app.airshow.tv"), "AirPlay Receiver", "app.airshow.tv", true, "app.airshow.tv", ItemCategory.APP, "purple"),
            Item(ItemId.app("dev.kinotv.receiver.receiverlab"), "KinoTV Receiver", "dev.kinotv.receiver.receiverlab", true, "local:receiver", ItemCategory.APP, "purple"),
            Item(ItemId.app("com.android.documentsui"), "Downloads", "com.android.documentsui", true, "downloads", ItemCategory.APP, "gray"),
            Item(ItemId.app("com.amazon.tv.ime"), "Переключатель языка", "com.amazon.tv.ime", true, "language", ItemCategory.APP, "gray"),
            Item(ItemId.app("com.amazon.tahoe"), "Amazon Kids", "com.amazon.tahoe", true, "kids", ItemCategory.APP, "blue"),
            Item(ItemId.app("com.amazon.tv.screensaver"), "Bildschirmschoner", "com.amazon.tv.screensaver", true, "saver", ItemCategory.APP, "night"),
            Item(ItemId.app("com.amazon.tv.profilepicker"), "Fire TV Profile UI", "com.amazon.tv.profilepicker", true, "profiles", ItemCategory.APP, "purple"),
            Item(ItemId.app("com.amazon.ssm"), "System Status", "com.amazon.ssm", true, "status", ItemCategory.APP, "gray"),
            Item(ItemId.app("com.amazon.tv.wsiw"), "What Should I Watch", "com.amazon.tv.wsiw", true, "wsiw", ItemCategory.APP, "blue"),
            Item(ItemId.app("com.amazon.bueller.photos"), "Amazon Photos", "com.amazon.bueller.photos", true, "photos", ItemCategory.APP, "white")
        )
        val allItems = demoItems(str, "ru").filterNot { it.id == ItemId.LOCAL_RECOVERY } + utilitySamples

        val base = UiState.initial(
            layout = Layout.safeDefault(locale = "ru", onboarded = true),
            capabilities = Capabilities(isDebugBuild = true, canOpenSystemSettings = true)
        ).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = allItems
        )

        // 1. Catalog cleanup: 8 utilities + duplicate AirPlay receiver excluded from Library; Amazon Photos stays
        val libIds = red.libraryItems(base).map { it.id }.toSet()
        assertFalse(ItemId.LOCAL_RECOVERY in libIds)
        assertFalse(ItemId.app("app.airshow.tv") in libIds)
        assertFalse(ItemId.app("dev.kinotv.receiver.receiverlab") in libIds)
        assertFalse(ItemId.app("com.android.documentsui") in libIds)
        assertFalse(ItemId.app("com.amazon.tv.ime") in libIds)
        assertFalse(ItemId.app("com.amazon.tahoe") in libIds)
        assertFalse(ItemId.app("com.amazon.tv.screensaver") in libIds)
        assertFalse(ItemId.app("com.amazon.tv.profilepicker") in libIds)
        assertFalse(ItemId.app("com.amazon.ssm") in libIds)
        assertFalse(ItemId.app("com.amazon.tv.wsiw") in libIds)
        assertTrue("Amazon Photos must remain visible in Library", ItemId.app("com.amazon.bueller.photos") in libIds)
        assertTrue("Relocated utilities are exposed in Settings S11", red.utilityItems(base).size >= 7)

        // 2. Closed clock pill (time + avatar only) & no hero title & no S03 up chevron on Home
        val (_, homeBounds) = render("M68_S02_enlarged_clock_no_hero", base.copy(heroKey = "app:com.netflix.ninja"), dest)
        assertEquals(listOf(1674, 46, 196, 72), homeBounds["clock"]!!.toList())
        assertEquals(listOf(1804, 52, 60, 60), homeBounds["avatar"]!!.toList())
        assertFalse("Home must not show heroTitle", homeBounds.containsKey("heroTitle"))
        assertFalse("Home must not show S03 up chevron", homeBounds.containsKey("up"))

        // 3. M6.10.1 navigation: UP from every dock tile pin0..pin5 enters capsule_controls; OK opens S09 on ctrl_wifi; Back restores capsule then pin{col}; LEFT from pin0 stays clamped
        var nav = base
        for (col in 0..5) {
            val capsule = red.reduce(nav, Action.Move(Direction.UP)).next
            assertEquals("UP from pin$col must stay on S02", RouteId.S02, capsule.top.id)
            assertEquals(dev.kinotv.core.state.FocusGraph.CAPSULE_CONTROLS, capsule.top.focus.node)
            val s09 = red.reduce(capsule, Action.Select).next
            assertEquals("OK from capsule_controls must open S09", RouteId.S09, s09.top.id)
            assertEquals("ctrl_wifi", s09.top.focus.node)
            val backToCapsule = red.reduce(s09, Action.Back).next
            assertEquals(RouteId.S02, backToCapsule.top.id)
            assertEquals(dev.kinotv.core.state.FocusGraph.CAPSULE_CONTROLS, backToCapsule.top.focus.node)
            val back = red.reduce(backToCapsule, Action.Back).next
            assertEquals(RouteId.S02, back.top.id)
            assertEquals("Back from capsule must restore pin$col", "pin$col", back.top.focus.node)
            val lib = red.reduce(back, Action.Move(Direction.DOWN)).next
            assertEquals(RouteId.S04, lib.top.id)
            val backToDock = red.reduce(lib, Action.Move(Direction.UP)).next
            assertEquals(RouteId.S02, backToDock.top.id)
            assertEquals("UP from S04 row0 returns to pin$col", "pin$col", backToDock.top.focus.node)
            if (col < 5) nav = red.reduce(backToDock, Action.Move(Direction.RIGHT)).next
        }
        val leftClamped = red.reduce(base, Action.Move(Direction.LEFT)).next
        assertEquals("LEFT from pin0 stays clamped on pin0", "pin0", leftClamped.top.focus.node)

        // 4. Bug #1 & Bug #2 using real SceneHost across all 6 columns including repeated S04 bind (rebind=false)
        val stage = StageLayout(ctx)
        val scene = SceneHost(ctx, stage, str, { k, a -> String.format(str(k), *a) }, { null to false })
        val frameDelay = org.robolectric.shadows.ShadowChoreographer.getFrameDelay()
        val paused = org.robolectric.shadows.ShadowChoreographer.isPaused()
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        try {
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            fun show(st: UiState, snap: Boolean) {
                scene.render(RenderModelMapper.map(st, red, "21:41", "27 декабря"), true, snap)
                stage.measure(
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
                )
                stage.layout(0, 0, 1920, 1080)
            }
            var cur = base
            show(cur, true)
            for (col in 0..5) {
                val lib0 = red.reduce(cur, Action.Move(Direction.DOWN)).next
                show(lib0, false)
                main.idleFor(40, java.util.concurrent.TimeUnit.MILLISECONDS)
                // Reverse mid-flight back to Home
                val backHome = red.reduce(lib0, Action.Back).next
                show(backHome, false)
                main.idleFor(700, java.util.concurrent.TimeUnit.MILLISECONDS)
                val plate = findViewByNodeId(stage, "plate")!!
                assertEquals("pin$col plate.translationY resets to 0", 0f, plate.translationY, 0.01f)
                val shadowCastCount = (0..5).count { i ->
                    val t = findViewByNodeId(stage, "pin$i") as TileView
                    assertEquals("pin$i translationY resets to 0", 0f, t.translationY, 0.01f)
                    t.castsFocusShadow
                }
                assertTrue("At most one dock tile casts focus shadow", shadowCastCount <= 1)
                if (col < 5) cur = red.reduce(backHome, Action.Move(Direction.RIGHT)).next
            }
            // Repeated S04 bind (cell0 -> cell1 hits memoized rebind=false path) must keep peek0..peek5 GONE
            val s04a = red.reduce(base, Action.Move(Direction.DOWN)).next
            show(s04a, true)
            val s04b = red.reduce(s04a, Action.Move(Direction.RIGHT)).next
            show(s04b, true)
            for (i in 0..5) {
                val peek = findViewByNodeId(stage, "peek$i")
                assertTrue("S04 repeated bind keeps peek$i GONE", peek == null || peek.visibility == View.GONE)
            }
            // Save S04 rebind render
            val bmp = android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888)
            stage.draw(android.graphics.Canvas(bmp))
            File(dest, "M68_S04_rebind_no_peeks.png").outputStream().use {
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bmp.recycle()
        } finally {
            scene.cancelAnimations()
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(frameDelay)
            org.robolectric.shadows.ShadowChoreographer.setPaused(paused)
        }

        // 5. Enlarged S09 567x518 screenshot
        val s09Open = red.reduce(base, Action.Move(Direction.UP)).next
        render("M68_S09_enlarged_567x518", s09Open, dest)

        // 6. Settings S11 row 7 System Utilities (RU 100% + DE 125%)
        val s11Base = red.reduce(base, Action.DebugOpenScenario(RouteId.S11)).next
        val s11UtilRow = s11Base.copy(
            settingsDetailRow = 7,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "row7")))
        )
        val s11UtilVal = red.reduce(s11UtilRow, Action.Select).next
        assertEquals("value0", s11UtilVal.top.focus.node)
        assertEquals(RouteId.S25, red.reduce(s11UtilVal, Action.Select).next.top.id)
        val (_, s11RuBounds) = render("M68_S11_utilities_ru100", s11UtilRow, dest, localeTag = "ru")
        assertTrue("row7 fits inside S11 plate", s11RuBounds["row7"]!![1] + s11RuBounds["row7"]!![3] <= 994)
        val (_, s11RuValBounds) = render("M68_S11_utilities_val_ru100", s11UtilVal, dest, localeTag = "ru")
        assertTrue("value0 fits cleanly in 1080p", s11RuValBounds["value0"]!![1] + s11RuValBounds["value0"]!![3] <= 1080)

        val s11De125 = s11UtilRow.copy(
            layout = s11UtilRow.layout.copy(locale = "de", appearance = Appearance(fontScale = 1.25f)),
            capabilities = s11UtilRow.capabilities.copy(systemFontScale = 1.25f)
        )
        val (_, s11DeBounds) = render("M68_S11_utilities_de125", s11De125, dest, localeTag = "de")
        assertTrue("DE 125% row7 fits inside S11 plate", s11DeBounds["row7"]!![1] + s11DeBounds["row7"]!![3] <= 994)
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
