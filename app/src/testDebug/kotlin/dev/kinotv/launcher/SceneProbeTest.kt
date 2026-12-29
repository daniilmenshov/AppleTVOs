package dev.kinotv.launcher

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.JsonCodec
import dev.kinotv.core.model.Layout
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
import dev.kinotv.launcher.ui.widgets.GlassPlate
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

/**
 * Full Robolectric API 28 native-graphics screenshot & geometry verification suite:
 * - Renders ALL 19 implemented screens + S01-SaveFailed + S02-HeroSettled + S06a-Library.
 * - Renders RU/DE, 100%/125%, High Contrast, and 720p/1080p/4K variants.
 * - Verifies screens.json geometry bounds, zero overlay ID collisions (bg: separation), and real off-UI-thread GlassPlate blur.
 * - Renders real sequential transition frames for building an authentic animated preview.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ru-rRU-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SceneProbeTest {

    private fun localizedCtx(localeTag: String): android.content.Context {
        val base = RuntimeEnvironment.getApplication()
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(if (localeTag == "de") Locale.GERMAN else Locale("ru"))
        return base.createConfigurationContext(cfg)
    }

    private fun renderAndSave(
        name: String,
        state: UiState,
        localeTag: String = state.activeLayout.locale,
        width: Int = 1920,
        height: Int = 1080,
        destDir: File,
        checkBlur: Boolean = true
    ): Map<String, IntArray> {
        val ctx = localizedCtx(localeTag)
        val stage = StageLayout(ctx)
        val imageCache = ImageCache()
        val iconLoader = AppIconLoader(ctx, imageCache, queryPackageManager = false)
        fun key(k: String) = ctx.resources.getIdentifier(k, "string", ctx.packageName)
        fun str(k: String): String = if (key(k) == 0) k else ctx.getString(key(k))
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
        val dateText = if (localeTag == "de") "Donnerstag, 24. Dezember" else "Четверг, 24 декабря"
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }

        // First measure establishes StageTransform for target resolution
        stage.measure(spec(width), spec(height))
        val model = RenderModelMapper.map(state, red, "21:41", dateText)
        scene.render(model, routeChanged = true, snapAnimations = true)

        // Wait for async WebP wallpaper decode + async GlassPlate blur on MediaWorkPool
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(3) {
            MediaWorkPool.awaitIdle()
            main.idle()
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

        if (checkBlur && !model.effectiveAppearance.reduceTransparency && !model.effectiveAppearance.highContrast) {
            val visibleGlass = (0 until stage.childCount)
                .map { stage.getChildAt(it) }
                .filterIsInstance<GlassPlate>()
                .filter { it.visibility == View.VISIBLE && !it.reduceTransparency && !it.highContrast }
            for (plate in visibleGlass) {
                assertTrue("Visible plate must use the shared scene texture in $name", plate.backdrop === scene.heroView.glass)
                assertTrue("Expected ready wallpaper texture in $name", plate.backdrop?.isReady == true)
            }
        }
        return bounds
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun renderAllScreensVariantsAndVerifyGeometry() {
        val red = KinoReducer()
        val ruCtx = localizedCtx("ru")
        fun ruStr(k: String): String {
            val id = ruCtx.resources.getIdentifier(k, "string", ruCtx.packageName)
            return if (id == 0) k else ruCtx.getString(id)
        }
        val deCtx = localizedCtx("de")
        fun deStr(k: String): String {
            val id = deCtx.resources.getIdentifier(k, "string", deCtx.packageName)
            return if (id == 0) k else deCtx.getString(id)
        }

        val ruBase = UiState.initial(
            layout = Layout.safeDefault(locale = "ru", onboarded = true),
            capabilities = Capabilities(isDebugBuild = true)
        ).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = DemoCatalog(::ruStr).list("ru")
        )

        val dest = File("build/probes").apply { mkdirs() }

        // 1. Render ALL 19 implemented screens in RU 1080p
        val allScreens = listOf(
            "S01", "S02", "S03", "S04", "S05", "S06a", "S06b", "S08", "S09",
            "S11", "S12", "S13", "S14", "S15", "S16", "S17", "S19", "S25", "S25b"
        )
        val renderedBounds = LinkedHashMap<String, Map<String, IntArray>>()
        for (id in allScreens) {
            val st = red.reduce(ruBase, Action.DebugOpenScenario(id)).next
            renderedBounds[id] = renderAndSave(id, st, localeTag = "ru", destDir = dest)
        }

        // Verify exact S02 geometry against fixtures/screens.json
        val screensJson = JsonCodec.parse(
            javaClass.classLoader!!.getResource("fixtures/screens.json")!!.readText(Charsets.UTF_8)
        ) as Map<String, Any?>
        val specScreens = screensJson["screens"] as List<Map<String, Any?>>
        val specS02 = specScreens.first { it["id"] == "S02" }["nodes"] as List<Map<String, Any?>>
        val actualS02 = renderedBounds["S02"]!!
        for (node in specS02) {
            val nid = node["id"] as String
            if (nid == "heroTitle") {
                assertFalse("M6.8 removes top-left heroTitle from Home", actualS02.containsKey(nid))
                continue
            }
            if (nid == "up") {
                assertFalse("M6.8 removes S03 upward chevron from Home dock", actualS02.containsKey(nid))
                continue
            }
            val expected = when (nid) {
                "clock" -> listOf(1629, 46, 241, 72)
                "time" -> listOf(1641, 52, 92, 60)
                "avatar" -> listOf(1804, 52, 60, 60)
                else -> (node["rect"] as List<Number>).map { it.toInt() }
            }
            val actual = actualS02[nid] ?: error("Missing node $nid in S02 bounds")
            assertEquals("S02 $nid x", expected[0], actual[0])
            assertEquals("S02 $nid y", expected[1], actual[1])
            assertEquals("S02 $nid w", expected[2], actual[2])
            assertEquals("S02 $nid h", expected[3], actual[3])
        }
        assertTrue(
            "S02 capsule_controls must be [1740,54,56,56]",
            actualS02["capsule_controls"]!!.contentEquals(intArrayOf(1740, 54, 56, 56))
        )

        // Verify overlay ID disambiguation: S05 & S09 expose foreground "plate" AND background "bg:plate" without collision
        val s05Bounds = renderedBounds["S05"]!!
        assertTrue("S05 must export foreground plate [752,220,810,640]", s05Bounds["plate"]!!.contentEquals(intArrayOf(752, 220, 810, 640)))
        assertTrue("S05 must export background dock plate as bg:plate", s05Bounds["bg:plate"]!!.contentEquals(intArrayOf(39, 784, 1832, 230)))
        val s09Bounds = renderedBounds["S09"]!!
        assertFalse("S09 R1 must not render full-height slab plate", s09Bounds.containsKey("plate"))
        assertTrue("S09 R1 must export ctrl_receiver [1301,128,272,248]", s09Bounds["ctrl_receiver"]!!.contentEquals(intArrayOf(1301, 128, 272, 248)))
        assertTrue("S09 R1 must export ctrl_wifi [1596,128,272,114]", s09Bounds["ctrl_wifi"]!!.contentEquals(intArrayOf(1596, 128, 272, 114)))
        assertTrue("S09 R1 must export ctrl_bluetooth [1596,262,272,114]", s09Bounds["ctrl_bluetooth"]!!.contentEquals(intArrayOf(1596, 262, 272, 114)))
        assertTrue("S09 must export background dock plate as bg:plate", s09Bounds["bg:plate"]!!.contentEquals(intArrayOf(39, 784, 1832, 230)))

        // 2. Render M3.1 new functional states
        // S01 SaveFailed (two actions: Повторить + Продолжить без сохранения)
        var s01Fail = UiState.initial(Layout.safeDefault(locale = "ru", onboarded = false))
        s01Fail = red.reduce(s01Fail, Action.Select).next
        s01Fail = red.reduce(s01Fail, Action.Select).next
        val s01Persist = red.reduce(s01Fail, Action.Select)
        s01Fail = red.reduce(s01Persist.next, Action.SaveFailed(s01Persist.next.saveInFlightRequestId!!, Failure.OutOfSpace())).next
        renderAndSave("S01-SaveFailed", s01Fail, localeTag = "ru", destDir = dest)

        // S02 with settled focus-linked hero showcase (AirPlay -> Aurora fjord + "Приём экрана Mac")
        var s02Hero = red.reduce(ruBase, Action.Move(Direction.RIGHT)).next
        s02Hero = red.reduce(s02Hero, Action.Move(Direction.RIGHT)).next
        s02Hero = red.reduce(s02Hero, Action.Move(Direction.RIGHT)).next
        s02Hero = red.reduce(s02Hero, Action.HeroReady(s02Hero.heroRevision, ItemId.LOCAL_RECEIVER.raw)).next
        renderAndSave("S02-HeroSettled", s02Hero, localeTag = "ru", destDir = dest)

        // S06a in Library reorder mode (A3)
        var s06aLib = red.reduce(ruBase, Action.Move(Direction.DOWN)).next
        s06aLib = red.reduce(s06aLib, Action.Move(Direction.DOWN)).next
        s06aLib = red.reduce(s06aLib, Action.LongSelect).next
        s06aLib = red.reduce(s06aLib, Action.Select).next
        s06aLib = red.reduce(s06aLib, Action.Move(Direction.RIGHT)).next
        renderAndSave("S06a-Library", s06aLib, localeTag = "ru", destDir = dest)

        // 3. Render RU/DE, 100/125%, High Contrast, and 720p/1080p/4K variants (REVIEW.md visual #4)
        val deBase = UiState.initial(
            layout = Layout.safeDefault(locale = "de", onboarded = true),
            capabilities = Capabilities(isDebugBuild = true)
        ).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = DemoCatalog(::deStr).list("de")
        )
        renderAndSave("S02-DE", deBase, localeTag = "de", destDir = dest)

        val s04Large = red.reduce(
            ruBase.copy(capabilities = Capabilities(isDebugBuild = true, systemFontScale = 1.25f)),
            Action.Move(Direction.DOWN)
        ).next
        val s04LargeBounds = renderAndSave("S04-125", s04Large, localeTag = "ru", destDir = dest)
        assertTrue("125% S04 must render remaining 8 unpinned non-utility items", s04LargeBounds.containsKey("cell7"))
        assertFalse("Pinned apps and relocated utilities must not appear in library grid", s04LargeBounds.containsKey("cell8"))

        val s11DeLarge = red.reduce(
            deBase.copy(layout = deBase.layout.copy(appearance = Appearance(fontScale = 1.25f))),
            Action.DebugOpenScenario("S11")
        ).next
        renderAndSave("S11-DE-125", s11DeLarge, localeTag = "de", destDir = dest)

        val s12Hc = red.reduce(
            ruBase.copy(layout = ruBase.layout.copy(appearance = Appearance(highContrast = true, reduceTransparency = true))),
            Action.DebugOpenScenario("S12")
        ).next
        renderAndSave("S12-HC", s12Hc, localeTag = "ru", destDir = dest, checkBlur = false)

        // Multi-resolution checks: 720p & 4K
        val b720 = renderAndSave("S02-720p", ruBase, localeTag = "ru", width = 1280, height = 720, destDir = dest)
        assertTrue(b720["plate"]!![2] in 1220..1224)
        val b4k = renderAndSave("S02-4K", ruBase, localeTag = "ru", width = 3840, height = 2160, destDir = dest)
        assertEquals(3664, b4k["plate"]!![2])

        // 3b. Render M4 screens (RU + DE, 100% + 125%, zero real PINs)
        val s02Capsule = red.reduce(ruBase, Action.Move(Direction.UP)).next
        renderAndSave("S02-ClockFocus", s02Capsule, localeTag = "ru", destDir = dest)

        val s09Manage = red.reduce(s02Capsule, Action.Select).next.let { st0 ->
            red.reduce(st0, Action.Move(Direction.DOWN)).next
        }.let { st1 ->
            red.reduce(st1, Action.Move(Direction.DOWN)).next
        }.let { st2 ->
            red.reduce(st2, Action.Move(Direction.DOWN)).next
        }.let { st3 ->
            red.reduce(st3, Action.Move(Direction.RIGHT)).next
        }
        val s09ManageBounds = renderAndSave("S09-ManageTiles", s09Manage, localeTag = "ru", destDir = dest)
        assertTrue("S09 ManageTiles must render ctrl_manage_tiles", s09ManageBounds.containsKey("ctrl_manage_tiles"))

        val f1 = dev.kinotv.core.model.Folder("f1", "Кино", listOf(ruBase.items[1].id, ruBase.items[2].id))
        val f2 = dev.kinotv.core.model.Folder("f2", "Спорт", listOf(ruBase.items[0].id))
        val withFolders = ruBase.copy(layout = ruBase.layout.updateCurrentProfile { it.copy(folders = listOf(f1, f2)) })
        val s05bState = red.reduce(withFolders, Action.LongSelect).next
            .let { red.reduce(it, Action.Move(Direction.UP)).next }
            .let { red.reduce(it, Action.Select).next }
            .let { red.reduce(it, Action.Move(Direction.DOWN)).next }
            .let { red.reduce(it, Action.Select).next }
        renderAndSave("S05b-FolderPicker", s05bState, localeTag = "ru", destDir = dest)

        val s06bActions = red.reduce(
            withFolders.copy(
                stack = listOf(
                    dev.kinotv.core.model.Frame(RouteId.S02, dev.kinotv.core.model.FocusId(RouteId.S02, "pin0")),
                    dev.kinotv.core.model.Frame(RouteId.S06b, dev.kinotv.core.model.FocusId(RouteId.S06b, "actions"), argument = "f1")
                )
            ),
            Action.HeroReady(0L, "default")
        ).next
        val s06bBounds = renderAndSave("S06b-Actions", s06bActions, localeTag = "ru", destDir = dest)
        assertTrue("S06b must render on-screen actions button", s06bBounds.containsKey("actions"))

        val s05cState = red.reduce(s06bActions, Action.Select).next
        renderAndSave("S05c-FolderActions", s05cState, localeTag = "ru", destDir = dest)

        val m4Caps = Capabilities(isDebugBuild = true, receiverIpcAvailable = true)
        val m4SnapAdv = dev.kinotv.core.model.ReceiverSnapshot(
            version = 1,
            sequence = 2L,
            instanceId = "demo-inst",
            mode = dev.kinotv.core.model.ReceiverMode.VISIBLE,
            supportedModes = setOf(
                dev.kinotv.core.model.ReceiverMode.OFF,
                dev.kinotv.core.model.ReceiverMode.VISIBLE,
                dev.kinotv.core.model.ReceiverMode.ALWAYS
            ),
            state = dev.kinotv.core.model.ReceiverConnectionState.ADVERTISED,
            registered = true,
            advertisedName = "Кино ТВ",
            installed = true
        )
        val s14Ru = ruBase.copy(
            capabilities = m4Caps,
            layout = ruBase.layout.copy(features = dev.kinotv.core.model.Features(receiver = true, receiverMode = "visible")),
            desiredReceiverMode = dev.kinotv.core.model.ReceiverMode.VISIBLE,
            receiverStatus = m4SnapAdv,
            stack = listOf(dev.kinotv.core.model.Frame(RouteId.S14, dev.kinotv.core.model.FocusId(RouteId.S14, "row0")))
        )
        renderAndSave("S14-RU", s14Ru, localeTag = "ru", destDir = dest)
        val s14Picker = red.reduce(s14Ru, Action.Select).next
        renderAndSave("S14-ModePicker", s14Picker, localeTag = "ru", destDir = dest)

        val s14De = deBase.copy(
            capabilities = m4Caps,
            layout = deBase.layout.copy(features = dev.kinotv.core.model.Features(receiver = true, receiverMode = "visible")),
            desiredReceiverMode = dev.kinotv.core.model.ReceiverMode.VISIBLE,
            receiverStatus = m4SnapAdv.copy(advertisedName = "Kino TV"),
            stack = listOf(dev.kinotv.core.model.Frame(RouteId.S14, dev.kinotv.core.model.FocusId(RouteId.S14, "row0")))
        )
        renderAndSave("S14-DE", s14De, localeTag = "de", destDir = dest)
        renderAndSave("S14-DE-125", s14De.copy(layout = s14De.layout.copy(appearance = Appearance(fontScale = 1.25f))), localeTag = "de", destDir = dest)

        // S15 RU & DE strictly without real PINs (masked placeholder only)
        val s15Ru = red.reduce(s14Ru, Action.IncomingSession("demo-s15", "MacBook Pro", "• • • •")).next
        renderAndSave("S15-RU", s15Ru, localeTag = "ru", destDir = dest)
        val s15De = red.reduce(s14De, Action.IncomingSession("demo-s15-de", "MacBook Pro", "• • • •")).next
        renderAndSave("S15-DE", s15De, localeTag = "de", destDir = dest)

        // S16 RU, DE & AudioOnly
        val s16Ru = red.reduce(red.reduce(s15Ru, Action.SessionAccepted("demo-s15")).next, Action.FirstFrameRendered("demo-s15", dev.kinotv.core.model.ReceiverMediaType.MIRROR)).next
        renderAndSave("S16-RU", s16Ru, localeTag = "ru", destDir = dest, checkBlur = false)
        val s16De = red.reduce(red.reduce(s15De, Action.SessionAccepted("demo-s15-de")).next, Action.FirstFrameRendered("demo-s15-de", dev.kinotv.core.model.ReceiverMediaType.MIRROR)).next
        renderAndSave("S16-DE", s16De, localeTag = "de", destDir = dest, checkBlur = false)
        val s16Audio = s16Ru.copy(receiverStatus = s16Ru.receiverStatus.copy(mediaType = dev.kinotv.core.model.ReceiverMediaType.AUDIO))
        renderAndSave("S16-AudioOnly", s16Audio, localeTag = "ru", destDir = dest, checkBlur = false)

        // S17 RU & DE with explicit failure stage
        val s17Ru = red.reduce(s14Ru, Action.ReceiverError(dev.kinotv.core.model.ReceiverErrorCode.VIDEO_UNAVAILABLE, "first_frame")).next
        renderAndSave("S17-RU", s17Ru, localeTag = "ru", destDir = dest)
        val s17De = red.reduce(s14De, Action.ReceiverError(dev.kinotv.core.model.ReceiverErrorCode.AUDIO_FOCUS_DENIED, "audio")).next
        renderAndSave("S17-DE", s17De, localeTag = "de", destDir = dest)

        // 4. Capture real rendered transition sequence frames (for real animated showcase GIF)
        val framesDir = File(dest, "anim_frames").apply { mkdirs() }
        val seq = listOf(
            ruBase,
            red.reduce(ruBase, Action.Move(Direction.RIGHT)).next.let { red.reduce(it, Action.HeroReady(it.heroRevision, ItemId.app("com.amazon.firetv.youtube").raw)).next },
            s02Hero,
            s02Capsule,
            red.reduce(s02Hero, Action.Menu).next,
            s14Ru,
            s15Ru,
            s16Ru
        )
        seq.forEachIndexed { idx, st ->
            renderAndSave("frame_%02d".format(idx), st, localeTag = "ru", width = 1280, height = 720, destDir = framesDir, checkBlur = false)
        }
    }
}
