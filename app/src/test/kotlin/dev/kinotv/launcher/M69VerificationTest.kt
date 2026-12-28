package dev.kinotv.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent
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
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.ports.Clock
import dev.kinotv.core.search.SearchIndex
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KeyInterpreter
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.input.RemoteAdapter
import dev.kinotv.launcher.integration.AppLinks
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.system.LaunchResolver
import dev.kinotv.launcher.system.SettingsGateway
import dev.kinotv.launcher.system.YtMusicPreference
import dev.kinotv.launcher.system.YtMusicStrategy
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-land-mdpi")
class M69VerificationTest {

    private fun appContext() = RuntimeEnvironment.getApplication()

    private fun localizedContext(base: Context, tag: String): Context {
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(if (tag == "de") Locale.GERMAN else Locale("ru"))
        return base.createConfigurationContext(cfg)
    }

    private fun makeStr(ctx: Context): (String) -> String = { key ->
        val id = ctx.resources.getIdentifier(key, "string", ctx.packageName)
        if (id != 0) ctx.getString(id) else key
    }

    private fun catalog(str: (String) -> String): List<Item> = listOf(
        Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "night"),
        Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "white"),
        Item(ItemId.app("com.amazon.cloud9"), str("tile_internet"), "com.amazon.cloud9", true, "silk", ItemCategory.APP, "ocean"),
        Item(ItemId.LOCAL_RECEIVER, str("tile_airplay"), null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
        Item(ItemId.app("com.amazon.venezia"), str("tile_store"), "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, str("tile_settings"), null, true, "local:settings", ItemCategory.LOCAL, "gray"),
        Item(ItemId.LOCAL_YT_MUSIC, str("tile_yt_music"), null, true, "local:yt_music", ItemCategory.LOCAL, "white"),
        Item(ItemId.LOCAL_SEARCH, str("tile_search"), null, true, "local:search", ItemCategory.LOCAL, "night"),
        Item(ItemId.app("com.spotify.tv.android"), "Spotify", "com.spotify.tv.android", true, "spotify", ItemCategory.APP, "night"),
        Item(ItemId.app("org.videolan.vlc"), "VLC", "org.videolan.vlc", true, "vlc", ItemCategory.APP, "orange")
    )

    private fun render(
        name: String,
        state: UiState,
        dest: File,
        localeTag: String = "ru"
    ) {
        val baseCtx = appContext()
        val ctx = localizedContext(baseCtx, localeTag)
        val str = makeStr(ctx)
        val stage = StageLayout(ctx)
        val cache = ImageCache()
        val loader = AppIconLoader(ctx, cache, queryPackageManager = false)
        val scene = SceneHost(ctx, stage, str, { k, a -> String.format(str(k), *a) }, { null to false }, cache, loader)
        val red = KinoReducer()
        val model = RenderModelMapper.map(state, red, "21:41", if (localeTag == "de") "Sonntag, 27. Dez." else "Воскресенье, 27 дек.")
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        stage.measure(spec(1920), spec(1080))
        scene.render(model, routeChanged = true, snapAnimations = true)
        val main = Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(3) {
            dev.kinotv.launcher.storage.MediaWorkPool.awaitIdle()
            main.idle()
        }
        stage.measure(spec(1920), spec(1080))
        stage.layout(0, 0, 1920, 1080)
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        stage.draw(Canvas(bmp))
        dest.mkdirs()
        File(dest, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun registerPackageActivity(
        pm: org.robolectric.shadows.ShadowPackageManager,
        comp: ComponentName,
        filter: IntentFilter? = null
    ) {
        val appInfo = ApplicationInfo().apply {
            packageName = comp.packageName
            enabled = true
        }
        val actInfo = ActivityInfo().apply {
            packageName = comp.packageName
            name = comp.className
            exported = true
            enabled = true
            applicationInfo = appInfo
        }
        val pkgInfo = PackageInfo().apply {
            packageName = comp.packageName
            applicationInfo = appInfo
            activities = arrayOf(actInfo)
        }
        pm.installPackage(pkgInfo)
        if (filter != null) {
            pm.addIntentFilterForActivity(comp, filter)
        }
    }

    @Test
    fun m69_settingsGatewayResolvesVerifiedAftkaWifiAndBluetoothChains() {
        val ctx = appContext()
        val pm = Shadows.shadowOf(ctx.packageManager)
        val gateway = SettingsGateway(ctx)

        val wifiV2 = ComponentName(SettingsGateway.AMAZON_SETTINGS_V2_PKG, SettingsGateway.AMAZON_WIFI_V2_ACTIVITY)
        val btV2 = ComponentName(SettingsGateway.AMAZON_SETTINGS_V2_PKG, SettingsGateway.AMAZON_BLUETOOTH_V2_ACTIVITY)
        val wifiCandidates = gateway.wifiSettingCandidates()
        val btCandidates = gateway.bluetoothSettingCandidates()

        assertEquals(wifiV2, wifiCandidates.first().component)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, wifiCandidates[1].action)
        assertEquals(SettingsGateway.AMAZON_SETTINGS_V1_PKG, wifiCandidates[4].component?.packageName)
        assertEquals(Settings.ACTION_SETTINGS, wifiCandidates.last().action)

        assertEquals(btV2, btCandidates.first().component)
        assertEquals(SettingsGateway.ACTION_AMAZON_CONTROLLERS, btCandidates[1].action)
        assertEquals(SettingsGateway.ACTION_CONTROLLERS_SETTINGS, btCandidates[2].action)
        assertEquals(SettingsGateway.AMAZON_SETTINGS_V1_PKG, btCandidates[3].component?.packageName)
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, btCandidates[4].action)
        assertEquals(Settings.ACTION_SETTINGS, btCandidates.last().action)

        // When Settings v2 activities exist, step 1 wins
        val settingsV2App = ApplicationInfo().apply {
            packageName = SettingsGateway.AMAZON_SETTINGS_V2_PKG
            enabled = true
        }
        val wifiAct = ActivityInfo().apply {
            packageName = wifiV2.packageName
            name = wifiV2.className
            exported = true
            enabled = true
            applicationInfo = settingsV2App
        }
        val btAct = ActivityInfo().apply {
            packageName = btV2.packageName
            name = btV2.className
            exported = true
            enabled = true
            applicationInfo = settingsV2App
        }
        pm.installPackage(PackageInfo().apply {
            packageName = SettingsGateway.AMAZON_SETTINGS_V2_PKG
            applicationInfo = settingsV2App
            activities = arrayOf(wifiAct, btAct)
        })
        assertEquals(wifiV2, gateway.resolveFirstCandidate(wifiCandidates)?.component)
        assertEquals(btV2, gateway.resolveFirstCandidate(btCandidates)?.component)

        // Remove Settings v2 and register standard Android Wi-Fi / BT settings -> fallback selects standard actions
        pm.removePackage(SettingsGateway.AMAZON_SETTINGS_V2_PKG)
        val stdApp = ApplicationInfo().apply {
            packageName = "com.android.settings"
            enabled = true
        }
        val stdWifi = ComponentName("com.android.settings", "WifiSettings")
        val stdBt = ComponentName("com.android.settings", "BtSettings")
        val wifiActStd = ActivityInfo().apply {
            packageName = stdWifi.packageName
            name = stdWifi.className
            exported = true
            enabled = true
            applicationInfo = stdApp
        }
        val btActStd = ActivityInfo().apply {
            packageName = stdBt.packageName
            name = stdBt.className
            exported = true
            enabled = true
            applicationInfo = stdApp
        }
        pm.installPackage(PackageInfo().apply {
            packageName = stdApp.packageName
            applicationInfo = stdApp
            activities = arrayOf(wifiActStd, btActStd)
        })
        @Suppress("DEPRECATION")
        pm.addResolveInfoForIntent(Intent(Settings.ACTION_WIFI_SETTINGS), ResolveInfo().apply {
            activityInfo = wifiActStd
        })
        @Suppress("DEPRECATION")
        pm.addResolveInfoForIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), ResolveInfo().apply {
            activityInfo = btActStd
        })
        // Also assert step 1 no longer resolves once v2 is removed
        assertEquals(null, ctx.packageManager.resolveActivity(wifiCandidates[0], 0))
        val wifiChosen = gateway.resolveFirstCandidate(wifiCandidates)
        val btChosen = gateway.resolveFirstCandidate(btCandidates)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, wifiChosen?.action)
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, btChosen?.action)
    }

    @Test
    fun m69_remoteAdapterPassthroughForSystemMediaAndServiceKeys() {
        val dispatched = mutableListOf<Action>()
        val state = UiState.initial(Layout.safeDefault(onboarded = true)).copy(isResumed = true)
        val adapter = RemoteAdapter(
            interpreter = KeyInterpreter(Clock { 100L }),
            stateProvider = { state },
            dispatch = { dispatched.add(it) }
        )

        val passthroughCodes = listOf(
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_SEARCH,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_BUTTON_1,
            KeyEvent.KEYCODE_GUIDE
        )
        for (code in passthroughCodes) {
            assertFalse("Key $code must pass through to Fire OS", adapter.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            assertFalse("Key $code UP must pass through to Fire OS", adapter.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)))
        }
        assertTrue("No actions dispatched for passthrough keys", dispatched.isEmpty())

        assertTrue(adapter.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU)))
        assertTrue(adapter.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MENU)))
        assertEquals(listOf(Action.Menu), dispatched)
    }

    @Test
    fun m69_menuOpensS09GloballyAndClosesFromPanel() {
        val red = KinoReducer()
        val ctx = appContext()
        val items = catalog(makeStr(ctx))
        val home = UiState.initial(Layout.safeDefault(onboarded = true)).copy(
            isResumed = true,
            items = items,
            catalogLoaded = true
        )

        // S02 dock tile Menu -> global S09 on Wi-Fi
        val s09FromHome = red.reduce(home, Action.Menu).next
        assertEquals(RouteId.S09, s09FromHome.top.id)
        assertEquals(FocusGraph.S09_WIFI, s09FromHome.top.focus.node)
        assertEquals(RouteId.S02, red.reduce(s09FromHome, Action.Menu).next.top.id)

        // S02 UP -> capsule_controls -> OK -> S09 on Wi-Fi (no LEFT clock fallback)
        val capsule = red.reduce(home, Action.Move(Direction.UP)).next
        assertEquals(FocusGraph.CAPSULE_CONTROLS, capsule.top.focus.node)
        val s09FromCapsule = red.reduce(capsule, Action.Select).next
        assertEquals(RouteId.S09, s09FromCapsule.top.id)
        assertEquals(FocusGraph.S09_WIFI, s09FromCapsule.top.focus.node)

        // S04 library Menu -> global S09 on top of S04
        val lib = red.reduce(home, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, lib.top.id)
        val s09FromLib = red.reduce(lib, Action.Menu).next
        assertEquals(RouteId.S09, s09FromLib.top.id)
        assertEquals(RouteId.S04, red.reduce(s09FromLib, Action.Menu).next.top.id)

        // S09 Menu closes cleanly
        val closed = red.reduce(s09FromCapsule, Action.Menu).next
        assertEquals(RouteId.S02, closed.top.id)
        assertEquals(FocusGraph.CAPSULE_CONTROLS, closed.top.focus.node)
    }

    @Test
    fun m69_youtubeMusicSearchMenuStrategyAndThreeTierLaunch() {
        val ctx = appContext()
        val str = makeStr(localizedContext(ctx, "ru"))
        val items = catalog(str)
        val index = SearchIndex()

        // Search aliases
        for (q in listOf("ютуб музыка", "youtube music", "yt music", "музыка", "musik")) {
            val hits = index.search(items, emptySet(), q, "ru")
            assertTrue("Query '$q' must find LOCAL_YT_MUSIC, got ${hits.map { it.id.raw }}", hits.any { it.id == ItemId.LOCAL_YT_MUSIC })
        }

        // HTTPS URL allowlist
        assertTrue(AppLinks.isAllowedYtMusicUrl(AppLinks.YT_MUSIC_APP_URL))
        assertTrue(AppLinks.isAllowedYtMusicUrl(AppLinks.YT_MUSIC_WEB_URL))
        assertFalse(AppLinks.isAllowedYtMusicUrl("http://music.youtube.com"))
        assertFalse(AppLinks.isAllowedYtMusicUrl("https://evil.example.com"))

        // Preference cycle persistence
        YtMusicPreference.set(ctx, YtMusicStrategy.AUTO)
        assertEquals(YtMusicStrategy.YOUTUBE, YtMusicPreference.cycle(ctx))
        assertEquals(YtMusicStrategy.SILK_WEB, YtMusicPreference.cycle(ctx))
        assertEquals(YtMusicStrategy.AUTO, YtMusicPreference.cycle(ctx))

        // S05 shows YT_MUSIC_MODE instead of APP_INFO
        val red = KinoReducer()
        val s05Yt = UiState.initial(Layout.safeDefault(onboarded = true)).copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S05, FocusId(RouteId.S05, "row3"), argument = "${ItemId.LOCAL_YT_MUSIC.raw}|0")
            ),
            items = items,
            catalogLoaded = true
        )
        val opts = red.menuOptionsForS05(s05Yt)
        assertEquals(listOf(KinoReducer.S05Option.MOVE, KinoReducer.S05Option.TO_FOLDER, KinoReducer.S05Option.HIDE, KinoReducer.S05Option.YT_MUSIC_MODE), opts)
        val cycleTr = red.reduce(s05Yt, Action.Select)
        assertTrue(cycleTr.effects.contains(Effect.CycleYtMusicStrategy))

        // Library contains LOCAL_YT_MUSIC
        val libState = red.reduce(
            UiState.initial(Layout.safeDefault(onboarded = true)).copy(items = items, catalogLoaded = true),
            Action.DebugOpenScenario(RouteId.S04)
        ).next
        val ytIdx = red.libraryItems(libState).let { libState.libraryGridItems(it) }.indexOfFirst { it.id == ItemId.LOCAL_YT_MUSIC }
        assertTrue("LOCAL_YT_MUSIC must appear in library grid", ytIdx >= 0)

        // 3-tier launch order in LaunchResolver
        val pm = Shadows.shadowOf(ctx.packageManager)
        val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(AppLinks.YT_MUSIC_APP_URL)).setPackage(AppLinks.YOUTUBE_TV_PACKAGE)
        val silkIntent = Intent(Intent.ACTION_VIEW, Uri.parse(AppLinks.YT_MUSIC_WEB_URL)).setPackage(AppLinks.SILK_PACKAGE)
        pm.addResolveInfoForIntent(ytIntent, ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = AppLinks.YOUTUBE_TV_PACKAGE
                name = "YtActivity"
                exported = true
                enabled = true
            }
        })
        pm.addResolveInfoForIntent(silkIntent, ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = AppLinks.SILK_PACKAGE
                name = "SilkActivity"
                exported = true
                enabled = true
            }
        })
        val resolver = LaunchResolver(ctx)
        assertTrue(resolver.openYouTubeMusic(YtMusicStrategy.AUTO).isSuccess)
        val started1 = Shadows.shadowOf(ctx).nextStartedActivity
        assertNotNull(started1)
        assertEquals(AppLinks.YOUTUBE_TV_PACKAGE, started1.`package`)
        assertEquals(Uri.parse(AppLinks.YT_MUSIC_APP_URL), started1.data)

        assertTrue(resolver.openYouTubeMusic(YtMusicStrategy.SILK_WEB).isSuccess)
        val started2 = Shadows.shadowOf(ctx).nextStartedActivity
        assertNotNull(started2)
        assertEquals(AppLinks.SILK_PACKAGE, started2.`package`)
        assertEquals(Uri.parse(AppLinks.YT_MUSIC_WEB_URL), started2.data)
    }

    @Test
    fun m69_recentsRecordedAndRenderVisualGallery() {
        val ctx = appContext()
        val itemsRu = catalog(makeStr(localizedContext(ctx, "ru")))
        val itemsDe = catalog(makeStr(localizedContext(ctx, "de")))
        val red = KinoReducer()
        val dest = File(System.getProperty("java.io.tmpdir"), "kinotv_m69_shots")

        // Launch Netflix -> LaunchStarted records it in profile.recent & persists
        val s = UiState.initial(Layout.safeDefault(locale = "ru", onboarded = true)).copy(
            isResumed = true,
            items = itemsRu,
            catalogLoaded = true,
            networkConnected = true,
            networkTransport = SettingsGateway.TRANSPORT_WIFI,
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, installed = true, registered = true)
        )
        val launchNetflix = red.reduce(s, Action.Select)
        val req1 = launchNetflix.next.pending!!
        val started = red.reduce(launchNetflix.next, Action.LaunchStarted(req1))
        assertEquals(listOf(ItemId.app("com.netflix.ninja")), started.next.activeLayout.currentProfile().recent)
        assertTrue(started.effects.any { it is Effect.Persist })

        // Render S09 RU 100% with AirPlay subtitle + Wi-Fi Подключено + Bluetooth + Recents + Settings
        val s09OpenTr = red.reduce(s, Action.Move(Direction.UP)).next
            .let { red.reduce(it, Action.Select) }
        assertTrue(s09OpenTr.effects.contains(Effect.RefreshNetworkStatus))
        assertEquals(FocusGraph.S09_WIFI, s09OpenTr.next.top.focus.node)
        render("M69_S09_RU_100", s09OpenTr.next, dest, localeTag = "ru")

        // Render S09 DE 125% High Contrast (check WLAN / Bluetooth / Geräte & Audio / Zuletzt / Einstellungen)
        val deLayout = Layout.safeDefault(locale = "de", onboarded = true).copy(
            appearance = Appearance(fontScale = 1.25f, highContrast = true)
        )
        val s09De = UiState.initial(deLayout, Capabilities(systemFontScale = 1.25f)).copy(
            isResumed = true,
            items = itemsDe,
            catalogLoaded = true,
            networkConnected = true,
            networkTransport = SettingsGateway.TRANSPORT_WIFI,
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ADVERTISED, installed = true, registered = true)
        ).let { red.reduce(it, Action.Menu).next }
        render("M69_S09_DE_125_HC", s09De, dest, localeTag = "de")

        // Render S07 Recents empty (Wi-Fi -> LEFT AirPlay -> DOWN Recents)
        val s07Empty = red.reduce(s09OpenTr.next, Action.Move(Direction.LEFT)).next
            .let { red.reduce(it, Action.Move(Direction.DOWN)).next }
        assertEquals(FocusGraph.S09_RECENTS, s07Empty.top.focus.node)
        val s07EmptyOpen = red.reduce(s07Empty, Action.Select).next
        assertEquals(RouteId.S07, s07EmptyOpen.top.id)
        render("M69_S07_recents_empty", s07EmptyOpen, dest, localeTag = "ru")

        // Render S07 Recents populated + Menu opens global S09, Action.RemoveRecent removes item
        val withRecents = s.copy(
            layout = s.layout.updateCurrentProfile {
                it.copy(
                    recent = listOf(
                        ItemId.app("com.netflix.ninja"),
                        ItemId.app("com.amazon.firetv.youtube"),
                        ItemId.LOCAL_YT_MUSIC,
                        ItemId.app("com.spotify.tv.android")
                    )
                )
            }
        )
        val s07Pop = red.reduce(withRecents, Action.Menu).next
            .let { red.reduce(it, Action.Move(Direction.LEFT)).next }
            .let { red.reduce(it, Action.Move(Direction.DOWN)).next }
            .let { red.reduce(it, Action.Select).next }
        assertEquals(RouteId.S07, s07Pop.top.id)
        render("M69_S07_recents_populated", s07Pop, dest, localeTag = "ru")

        val s09OverRecents = red.reduce(s07Pop, Action.Menu).next
        assertEquals(RouteId.S09, s09OverRecents.top.id)
        assertEquals(RouteId.S07, red.reduce(s09OverRecents, Action.Back).next.top.id)

        val afterRemove = red.reduce(s07Pop, Action.RemoveRecent(ItemId.app("com.netflix.ninja")))
        assertEquals(3, afterRemove.next.activeLayout.currentProfile().recent.size)
        assertFalse(ItemId.app("com.netflix.ninja") in afterRemove.next.activeLayout.currentProfile().recent)

        // Render S04 Library showing YouTube Music 1-to-1 icon
        val s04 = red.reduce(withRecents, Action.Move(Direction.DOWN)).next
        render("M69_S04_yt_music", s04, dest, localeTag = "ru")

        // Render S05 YouTube Music menu showing Режим: Авто
        val s05Yt = s.copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S05, FocusId(RouteId.S05, "row3"), argument = "${ItemId.LOCAL_YT_MUSIC.raw}|0")
            )
        )
        render("M69_S05_yt_music_menu", s05Yt, dest, localeTag = "ru")

        // Verify Wi-Fi / BT effects from S09 and capture cyan AirPlay accent state
        val sWifi = red.reduce(s09OpenTr.next, Action.Move(Direction.RIGHT)).next
        render("M69_S09_RU_wifi_focus", sWifi, dest, localeTag = "ru")
        assertTrue(red.reduce(sWifi, Action.Select).effects.contains(Effect.OpenWifiSettings))
        val sBt = red.reduce(sWifi, Action.Move(Direction.DOWN)).next
        assertTrue(red.reduce(sBt, Action.Select).effects.contains(Effect.OpenBluetoothSettings))
    }
}
