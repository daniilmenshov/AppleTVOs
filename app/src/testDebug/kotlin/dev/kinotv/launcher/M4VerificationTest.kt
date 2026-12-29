package dev.kinotv.launcher

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ConfirmKind
import dev.kinotv.core.model.Features
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.LoadedTileIcon
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.storage.StartupGuard
import dev.kinotv.launcher.ui.RenderModelMapper
import dev.kinotv.launcher.ui.StageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * M4.0–M4.4 verification suite covering V01–V12 (launcher side), B1–B3 edge cases,
 * ImageCache/MediaWorkPool trim & invalidation, StartupGuard async draw marker,
 * and overlay hero preservation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class M4VerificationTest {

    private val reducer = KinoReducer()

    private fun demoItems(locale: String = "ru") = DemoCatalog { it }.list(locale)

    private fun ipcReadyHome(
        locale: String = "ru",
        fontScale: Float = 1.0f,
        mode: ReceiverMode = ReceiverMode.OFF,
        supportedModes: Set<ReceiverMode> = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS),
        snapState: ReceiverConnectionState = ReceiverConnectionState.OFF,
        registered: Boolean = false
    ): UiState {
        val layout = Layout.safeDefault(locale = locale, onboarded = true).copy(
            features = Features(
                receiver = mode != ReceiverMode.OFF,
                receiverMode = when (mode) {
                    ReceiverMode.OFF -> "off"
                    ReceiverMode.VISIBLE -> "visible"
                    ReceiverMode.ALWAYS -> "always"
                }
            )
        )
        return UiState.initial(
            layout = layout,
            capabilities = Capabilities(
                systemFontScale = fontScale,
                receiverIpcAvailable = true
            )
        ).copy(
            isResumed = true,
            isVisible = true,
            stateLoaded = true,
            catalogLoaded = true,
            items = demoItems(locale),
            desiredReceiverMode = mode,
            receiverStatus = ReceiverSnapshot(
                version = 1,
                sequence = 1L,
                instanceId = "inst-1",
                mode = mode,
                supportedModes = supportedModes,
                state = snapState,
                registered = registered,
                installed = true
            )
        )
    }

    private fun apply(s: UiState, vararg actions: Action): UiState =
        actions.fold(s) { acc, a -> reducer.reduce(acc, a).next }

    @Test
    fun v01_sixKeyNavigationRuDe100And125WithoutHomeMenuOrLongPress() {
        for (locale in listOf("ru", "de")) {
            for (scale in listOf(1.0f, 1.25f)) {
                var s = ipcReadyHome(locale = locale, fontScale = scale)
                // Hide receiver tile from dock to confirm S14 stays accessible from S09
                val hiddenPins = s.layout.currentProfile().pins.map { if (it == ItemId.LOCAL_RECEIVER) null else it }
                s = s.copy(layout = s.layout.updateCurrentProfile { it.copy(pins = hiddenPins) })

                // pin0 -> UP -> capsule_controls -> OK -> S09 (ctrl_wifi) -> DOWN -> ctrl_bluetooth -> DOWN -> ctrl_settings -> DOWN -> ctrl_saver -> RIGHT -> ctrl_manage_tiles -> OK
                s = apply(s, Action.Move(Direction.UP))
                assertEquals(dev.kinotv.core.state.FocusGraph.CAPSULE_CONTROLS, s.top.focus.node)
                s = apply(s, Action.Select)
                assertEquals(RouteId.S09, s.top.id)
                assertEquals("ctrl_wifi", s.top.focus.node)

                s = apply(s, Action.Move(Direction.DOWN))
                assertEquals("ctrl_bluetooth", s.top.focus.node)
                s = apply(s, Action.Move(Direction.DOWN))
                assertEquals("ctrl_settings", s.top.focus.node)
                s = apply(s, Action.Move(Direction.DOWN))
                assertEquals("ctrl_saver", s.top.focus.node)
                s = apply(s, Action.Move(Direction.RIGHT))
                assertEquals("ctrl_manage_tiles", s.top.focus.node)
                s = apply(s, Action.Select)
                assertEquals(RouteId.S02, s.top.id)
                assertTrue("Manage tiles must enable tileEditMode", s.tileEditMode)
                assertEquals("pin0", s.top.focus.node)

                // In two-step tileEditMode: short OK grabs S06a, Back returns to tileEditMode; UP -> Actions -> OK opens S05.
                s = apply(s, Action.Select)
                assertEquals(RouteId.S06a, s.top.id)
                s = apply(s, Action.Back)
                assertEquals(RouteId.S02, s.top.id)
                assertTrue(s.tileEditMode)
                s = apply(s, Action.Move(Direction.UP), Action.Select)
                assertEquals(RouteId.S05, s.top.id)
                s = apply(s, Action.Back)
                assertEquals(RouteId.S02, s.top.id)
                // Back on S02 exits tileEditMode first (does not finish activity)
                val exitEdit = reducer.reduce(s, Action.Back)
                assertFalse(exitEdit.next.tileEditMode)
                assertTrue(exitEdit.effects.none { it is Effect.FinishActivity })

                // S14 reachable from S09 (UP -> OK -> LEFT to ctrl_receiver -> OK) even when removed from dock
                s = apply(exitEdit.next, Action.Move(Direction.UP), Action.Select, Action.Move(Direction.LEFT), Action.Select)
                assertEquals(RouteId.S14, s.top.id)
                // S14 mode picker opens on same right panel, Back preserves old mode
                s = apply(s, Action.Select)
                assertTrue(s.s14ModePickerOpen)
                s = apply(s, Action.Move(Direction.DOWN), Action.Back)
                assertFalse(s.s14ModePickerOpen)
                assertEquals(ReceiverMode.OFF, s.desiredReceiverMode)

                // Folder B1 (2 existing folders) + on-screen Actions button (rename & remove)
                val f1 = Folder("f1", "One", listOf(s.items[1].id))
                val f2 = Folder("f2", "Two", listOf(s.items[0].id)) // already contains items[0]
                s = ipcReadyHome(locale = locale, fontScale = scale).copy(
                    layout = s.layout.updateCurrentProfile { it.copy(folders = listOf(f1, f2)) }
                )
                s = apply(s, Action.LongSelect, Action.Move(Direction.UP), Action.Select, Action.Move(Direction.DOWN), Action.Select)
                assertEquals(RouteId.S05b, s.top.id)
                // Selecting f2 (duplicate of items[0]) must NOT persist
                val dupAttempt = reducer.reduce(apply(s, Action.Move(Direction.DOWN), Action.Move(Direction.DOWN)), Action.Select)
                assertTrue(dupAttempt.effects.none { it is Effect.Persist })
                assertEquals("folder_duplicate_item", dupAttempt.next.toast?.key)
                // Selecting f1 succeeds and opens S06b
                val okAdd = reducer.reduce(apply(dupAttempt.next, Action.Move(Direction.UP)), Action.Select)
                assertEquals(RouteId.S06b, okAdd.next.top.id)
                val persist = okAdd.effects.filterIsInstance<Effect.Persist>().single()
                s = reducer.reduce(okAdd.next, Action.Saved(persist.requestId, persist.next)).next
                // UP from row0 focuses on-screen "actions" button -> S05c -> remove mode -> S25b confirm
                s = apply(s, Action.Move(Direction.UP))
                assertEquals("actions", s.top.focus.node)
                s = apply(s, Action.Select)
                assertEquals(RouteId.S05c, s.top.id)
                s = apply(s, Action.Move(Direction.DOWN), Action.Select)
                assertEquals(RouteId.S06b, s.top.id)
                assertTrue(s.folderRemoveMode)
                s = apply(s, Action.Select)
                assertEquals(RouteId.S25b, s.top.id)
                assertEquals(ConfirmKind.REMOVE_FROM_FOLDER, s.confirmRequest?.kind)
            }
        }
    }

    @Test
    fun v03_ipcDisconnectTriggersOneRebindThenEscalatesToS17Error() {
        val base = ipcReadyHome(mode = ReceiverMode.VISIBLE, snapState = ReceiverConnectionState.ADVERTISED, registered = true).let {
            it.copy(stack = it.stack + Frame(RouteId.S14, FocusId(RouteId.S14, "row0")))
        }
        val first = reducer.reduce(base, Action.ReceiverDisconnected("inst-1"))
        assertEquals(ReceiverConnectionState.UNKNOWN, first.next.receiverStatus.state)
        assertTrue(first.next.receiverIpcRebindAttempted)
        assertTrue(first.effects.any { it is Effect.RefreshReceiver })

        val second = reducer.reduce(first.next, Action.ReceiverDisconnected("inst-1"))
        assertEquals(ReceiverConnectionState.ERROR, second.next.receiverStatus.state)
        assertEquals(ReceiverErrorCode.CRASH, second.next.receiverStatus.lastErrorCode)
        assertEquals("ipc_binder", second.next.receiverStatus.errorStage)
        assertEquals(RouteId.S17, second.next.top.id)
    }

    @Test
    fun v04_offDuringStartingWinsOverDelayedAdvertisedSnapshot() {
        val starting = ipcReadyHome(mode = ReceiverMode.VISIBLE, snapState = ReceiverConnectionState.STARTING, registered = false)
        val turnedOff = reducer.reduce(starting, Action.SetReceiverMode(ReceiverMode.OFF))
        assertEquals(ReceiverMode.OFF, turnedOff.next.desiredReceiverMode)
        assertEquals(ReceiverConnectionState.STOPPING, turnedOff.next.receiverStatus.state)
        assertTrue(turnedOff.effects.any { it is Effect.ScheduleStartTimeout && it.requestId == turnedOff.next.receiverCommandRequestId })

        val delayed = reducer.reduce(
            turnedOff.next,
            Action.ReceiverChanged(
                ReceiverSnapshot(
                    sequence = 2L,
                    instanceId = "inst-1",
                    mode = ReceiverMode.VISIBLE,
                    state = ReceiverConnectionState.ADVERTISED,
                    registered = true
                )
            )
        )
        assertEquals(ReceiverConnectionState.STOPPING, delayed.next.receiverStatus.state)
        assertFalse(delayed.next.receiverStatus.registered)
        assertTrue(delayed.effects.none { it is Effect.CancelReceiverTimers })

        val confirmedOff = reducer.reduce(
            delayed.next,
            Action.ReceiverChanged(
                ReceiverSnapshot(
                    sequence = 3L,
                    instanceId = "inst-1",
                    mode = ReceiverMode.OFF,
                    state = ReceiverConnectionState.OFF,
                    registered = false,
                    installed = true
                )
            )
        )
        assertEquals(ReceiverConnectionState.OFF, confirmedOff.next.receiverStatus.state)
        assertFalse(confirmedOff.next.receiverStatus.registered)
    }

    @Test
    fun v05_networkLossDuringPairingClearsPinAndOpensS17() {
        val adv = ipcReadyHome(mode = ReceiverMode.VISIBLE, snapState = ReceiverConnectionState.ADVERTISED, registered = true)
        val pairing = reducer.reduce(adv, Action.IncomingSession("p-1", "Mac", "1234")).next
        assertEquals(RouteId.S15, pairing.top.id)
        val err = reducer.reduce(pairing, Action.ReceiverError(ReceiverErrorCode.OFFLINE, "network", "p-1"))
        assertEquals(RouteId.S17, err.next.top.id)
        assertNull(err.next.receiverStatus.pinDisplay)
        assertNull(err.next.receiverStatus.sessionId)
        assertEquals(ReceiverErrorCode.OFFLINE, err.next.receiverStatus.lastErrorCode)
        assertEquals("network", err.next.receiverStatus.errorStage)
    }

    @Test
    fun v06_and_v07_connectTimeoutOpensS17AndRetryIsBoundedToOneAttempt() {
        val adv = ipcReadyHome(mode = ReceiverMode.VISIBLE, snapState = ReceiverConnectionState.ADVERTISED, registered = true)
        val pairing = reducer.reduce(adv, Action.IncomingSession("c-1", "Mac", "1234")).next
        val connT = reducer.reduce(pairing, Action.SessionAccepted("c-1"))
        assertEquals(ReceiverConnectionState.CONNECTING, connT.next.receiverStatus.state)
        assertTrue(connT.effects.any { it is Effect.ScheduleConnectTimeout && it.delayMs == 50_000L })

        val timeoutT = reducer.reduce(connT.next, Action.ConnectTimeout("c-1"))
        assertEquals(RouteId.S17, timeoutT.next.top.id)
        assertEquals(ReceiverErrorCode.VIDEO_UNAVAILABLE, timeoutT.next.receiverStatus.lastErrorCode)
        assertEquals("first_frame", timeoutT.next.receiverStatus.errorStage)
        assertTrue(timeoutT.effects.any { it is Effect.StopReceiverSession && it.sessionId == "c-1" })

        // First retry permitted, second blocked (V07)
        val r1 = reducer.reduce(timeoutT.next, Action.ReceiverRetry)
        assertEquals(1, r1.next.receiverStatus.retryCount)
        assertTrue(r1.effects.any { it is Effect.RefreshReceiver })
        val r2 = reducer.reduce(r1.next, Action.ReceiverRetry)
        assertEquals(1, r2.next.receiverStatus.retryCount)
        assertTrue(r2.effects.none { it is Effect.RefreshReceiver })
    }

    @Test
    fun v08_audioFocusDeniedReportsClearStageWithoutCrash() {
        val adv = ipcReadyHome(mode = ReceiverMode.VISIBLE, snapState = ReceiverConnectionState.ADVERTISED, registered = true)
        val pairing = reducer.reduce(adv, Action.IncomingSession("a-1", "Mac", "1234")).next
        val conn = reducer.reduce(pairing, Action.SessionAccepted("a-1")).next
        val denied = reducer.reduce(conn, Action.ReceiverError(ReceiverErrorCode.AUDIO_FOCUS_DENIED, "audio", "a-1"))
        assertEquals(RouteId.S17, denied.next.top.id)
        assertEquals(ReceiverErrorCode.AUDIO_FOCUS_DENIED, denied.next.receiverStatus.lastErrorCode)
        assertEquals("audio", denied.next.receiverStatus.errorStage)
    }

    @Test
    fun v09_and_v10_screensaverBlockedDuringSessionAndS16BarAutoHideFirstOkShowsWithoutStop() {
        val adv = ipcReadyHome(mode = ReceiverMode.VISIBLE, snapState = ReceiverConnectionState.ADVERTISED, registered = true)
        val pairing = reducer.reduce(adv, Action.IncomingSession("s-1", "Mac", "1234")).next
        assertEquals(RouteId.S15, reducer.reduce(pairing, Action.IdleTimeout).next.top.id)
        val conn = reducer.reduce(pairing, Action.SessionAccepted("s-1")).next
        assertNotEquals(RouteId.S19, reducer.reduce(conn, Action.IdleTimeout).next.top.id)
        val streaming = reducer.reduce(conn, Action.FirstFrameRendered("s-1", ReceiverMediaType.MIRROR)).next
        assertEquals(RouteId.S16, streaming.top.id)
        assertNotEquals(RouteId.S19, reducer.reduce(streaming, Action.IdleTimeout).next.top.id)

        // V10: duplicate FirstFrameRendered keeps single S16
        val repeatFrame = reducer.reduce(streaming, Action.FirstFrameRendered("s-1", ReceiverMediaType.MIRROR)).next
        assertEquals(1, repeatFrame.stack.count { it.id == RouteId.S16 })

        // Auto-hide bar after 3s -> first OK shows bar WITHOUT stopping -> second OK stops
        val hidden = reducer.reduce(repeatFrame, Action.HideStreamBar).next
        assertFalse(hidden.s16ControlsVisible)
        val shown = reducer.reduce(hidden, Action.Select)
        assertTrue(shown.next.s16ControlsVisible)
        assertEquals(RouteId.S16, shown.next.top.id)
        assertTrue(shown.effects.none { it is Effect.StopReceiverSession })
        val stopped = reducer.reduce(shown.next, Action.Select)
        assertTrue(stopped.effects.any { it is Effect.StopReceiverSession && it.sessionId == "s-1" })
        assertNotEquals(RouteId.S16, stopped.next.top.id)
    }

    @Test
    fun v11_and_v12_visibleModePreservesActiveSessionOnHideButPausesWhenIdleAndAlwaysRequiresConfirm() {
        val adv = ipcReadyHome(mode = ReceiverMode.VISIBLE, snapState = ReceiverConnectionState.ADVERTISED, registered = true)
        // Idle hide pauses advertising without erasing saved VISIBLE preference
        val hidIdle = reducer.reduce(adv, Action.Visibility(false))
        assertEquals(ReceiverMode.VISIBLE, hidIdle.next.desiredReceiverMode)
        assertTrue(hidIdle.effects.any { it is Effect.SetReceiverMode && it.mode == ReceiverMode.OFF })

        // Active PAIRING hide does NOT send OFF (protects ReceiverSessionActivity)
        val pairing = reducer.reduce(adv, Action.IncomingSession("v-1", "Mac", "1234")).next
        val hidActive = reducer.reduce(pairing, Action.Visibility(false))
        assertTrue(hidActive.effects.none { it is Effect.SetReceiverMode })

        // Enabling ALWAYS on S14 requires explicit S25b confirmation
        val s14 = adv.copy(stack = adv.stack + Frame(RouteId.S14, FocusId(RouteId.S14, "row0")))
        val picker = reducer.reduce(s14, Action.Select).next
        val alwaysRow = apply(picker, Action.Move(Direction.DOWN))
        assertEquals("row2", alwaysRow.top.focus.node)
        val confirm = reducer.reduce(alwaysRow, Action.Select).next
        assertEquals(RouteId.S25b, confirm.top.id)
        assertEquals(ConfirmKind.ENABLE_ALWAYS_RECEIVER, confirm.confirmRequest?.kind)
        // Back leaves old mode unchanged
        assertEquals(ReceiverMode.VISIBLE, reducer.reduce(confirm, Action.Back).next.desiredReceiverMode)

        // Confirm switches to ALWAYS
        val confirmed = reducer.reduce(apply(confirm, Action.Move(Direction.RIGHT)), Action.Select)
        assertEquals(ReceiverMode.ALWAYS, confirmed.next.desiredReceiverMode)
        assertTrue(confirmed.effects.any { it is Effect.SetReceiverMode && it.mode == ReceiverMode.ALWAYS })

        // V11: OFF enters STOPPING with watchdog, ignores late session events, and transitions to OFF on confirmation
        val off = reducer.reduce(confirmed.next, Action.SetReceiverMode(ReceiverMode.OFF))
        assertEquals(ReceiverConnectionState.STOPPING, off.next.receiverStatus.state)
        assertTrue(off.effects.any { it is Effect.ScheduleStartTimeout && it.requestId == off.next.receiverCommandRequestId })
        assertEquals(off.next.top.id, reducer.reduce(off.next, Action.IncomingSession("late", "Mac", "9999")).next.top.id)
        val offConfirmed = reducer.reduce(
            off.next,
            Action.ReceiverChanged(
                ReceiverSnapshot(
                    sequence = 2L,
                    instanceId = "inst-1",
                    mode = ReceiverMode.OFF,
                    state = ReceiverConnectionState.OFF,
                    registered = false,
                    installed = true
                )
            )
        )
        assertEquals(ReceiverConnectionState.OFF, offConfirmed.next.receiverStatus.state)
    }

    @Suppress("DEPRECATION")
    @Test
    fun b2_imageCacheTrimLevelsAndPackageInvalidationAndBoundedPoolAndOverlayHero() {
        val cache = ImageCache()
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        cache.putIcon("com.example:1:100x100", LoadedTileIcon(bmp, isBanner = true, edgeColor = null))

        // Level 5, 10, 20 (UI_HIDDEN), 40, 60 must NOT disable blur
        for (lvl in listOf(
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, // 5
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,      // 10
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,        // 20
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,       // 40
            ComponentCallbacks2.TRIM_MEMORY_MODERATE          // 60
        )) {
            cache.onTrimMemory(lvl)
            assertFalse("Level $lvl must not disable blur", cache.blurDisabledDueToMemory)
        }
        // Level 15 (RUNNING_CRITICAL) & 80 (COMPLETE) disable blur
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertTrue(cache.blurDisabledDueToMemory)
        cache.onReturnToForeground()
        assertFalse(cache.blurDisabledDueToMemory)

        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertTrue(cache.blurDisabledDueToMemory)
        cache.onReturnToForeground()
        assertFalse(cache.blurDisabledDueToMemory)

        // Package icon invalidation
        cache.putIcon("com.pkg.a:1:100x100", LoadedTileIcon(bmp, true, null))
        cache.putIcon("com.pkg.b:1:100x100", LoadedTileIcon(bmp, true, null))
        val loader = AppIconLoader(RuntimeEnvironment.getApplication(), cache, queryPackageManager = false)
        loader.invalidatePackage("com.pkg.a")
        assertNull(cache.getIcon("com.pkg.a:1:100x100"))
        assertTrue(cache.getIcon("com.pkg.b:1:100x100") != null)

        // Overlay hero preservation: opening S09 over S02 with settled heroKey keeps Netflix showcase
        val s02Settled = ipcReadyHome().copy(heroKey = "app:com.netflix.ninja")
        val s09Overlay = s02Settled.copy(stack = s02Settled.stack + Frame(RouteId.S09, FocusId(RouteId.S09, "row0")))
        val pres = RenderModelMapper.resolveHeroShowcase(s09Overlay, emptyMap())
        assertEquals("builtin:dusk", pres.wallpaperId)
        assertNull("M6.8 removes top-left hero title captions", pres.titleKey)

        // Bounded MediaWorkPool dedup + StartupGuard async exit-before-draw + crash loop
        val runs = AtomicInteger(0)
        repeat(80) { MediaWorkPool.submitKeyed("same-key") { Thread.sleep(2L); runs.incrementAndGet() } }
        assertTrue(MediaWorkPool.queuedTaskCount() <= MediaWorkPool.MAX_QUEUE_SIZE)
        MediaWorkPool.awaitIdle()
        assertTrue("Deduped keyed tasks should collapse drastically", runs.get() < 80)

        val dir = Files.createTempDirectory("kinotv-guard-m4").toFile()
        try {
            val g1 = StartupGuard(dir)
            g1.onProcessStart(1000L).also { assertFalse(it.tripped) }
            assertTrue(g1.awaitIdle(30_000L))
            // Crash #1 (no frame drawn)
            val g2 = StartupGuard(dir)
            val c2 = g2.onProcessStart(5000L)
            assertFalse(c2.tripped)
            assertTrue(g2.awaitIdle(30_000L))
            // Crash #2 (no frame drawn) within 60s -> trips S25!
            val g3 = StartupGuard(dir)
            val c3 = g3.onProcessStart(9000L)
            assertTrue(c3.tripped)
            g3.onFirstHealthyFrame()
            assertTrue(g3.awaitIdle(30_000L))
            val g4 = StartupGuard(dir)
            assertFalse(g4.onProcessStart(12000L).tripped)
            assertTrue(g4.awaitIdle(30_000L))
        } finally {
            dir.deleteRecursively()
        }

        // StageLayout.dispatchDraw callback fires when drawn
        val stage = StageLayout(RuntimeEnvironment.getApplication())
        var drawn = false
        stage.onFirstFrameDrawn = { drawn = true }
        val spec = View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY)
        stage.measure(spec, spec)
        stage.layout(0, 0, 100, 100)
        stage.draw(android.graphics.Canvas(bmp))
        assertTrue(drawn)
    }
}
