package dev.kinotv.launcher

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.ports.Clock
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KeyInterpreter
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.core.state.RemoteKey
import dev.kinotv.launcher.storage.AtomicFileBackend
import dev.kinotv.launcher.storage.AtomicStateStore
import dev.kinotv.launcher.storage.ReadStateResult
import dev.kinotv.launcher.storage.StartupGuard
import dev.kinotv.launcher.ui.RenderModelMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Audit regression test suite covering A1–A8 plus all M3.1 acceptance criteria from REVIEW.md:
 * - A1: Separate monotonic input clock (549ms Select, 550/700ms LongSelect, 360/105ms repeat) while FakeClock stays deterministic.
 * - A2: Explicit folder picker mode (no Launch, Back cancels, duplicates/nesting/multi-folder/12-item cap).
 * - A3: Independent library reorder by ItemId (6->7, cross-row, cancel, save, CatalogReady preservation, dock untouched).
 * - A4: Unified effectiveFontScale & libraryColumns across 125% system scale, 6th dock slot, short last row, return UP.
 * - A5 & A8: Centralized idle timer arming after S01 Saved and after returning from S09 / panels.
 * - A6: AtomicStateStore preserves previous valid snapshot in backup, resists corrupt primary overwrite & write failures.
 * - A7: Deferred cold-start DebugOpenScenario until StateReady, recovery priority over debug scenario.
 * - M3.1 extras: S01 SaveFailed two actions + stale-save guard, first-launch focus policy, hero focus showcase, StartupGuard T29.
 */
class AuditRegressionTest {
    private val r = KinoReducer()
    private val layout = Layout.safeDefault(onboarded = true)
    private val demoItems = DemoCatalog { it }.list("ru")
    private val home = UiState.initial(layout).copy(
        isResumed = true,
        isVisible = true,
        catalogLoaded = true,
        items = demoItems
    )
    private val up = Action.Move(Direction.UP)
    private val down = Action.Move(Direction.DOWN)
    private val left = Action.Move(Direction.LEFT)
    private val right = Action.Move(Direction.RIGHT)

    private fun flow(start: UiState, vararg actions: Action): UiState =
        actions.fold(start) { s, a -> r.reduce(s, a).next }

    private class Mem(var failWith: IOException? = null) : AtomicFileBackend {
        var data = ByteArray(0)
        var writeCount = 0
        override fun exists() = data.isNotEmpty()
        override fun readFully() = data.copyOf()
        override fun writeAtomically(bytes: ByteArray) {
            writeCount++
            failWith?.let { throw it }
            data = bytes.copyOf()
        }
    }

    @Test
    fun A1_monotonicInputClockAndDeterministicFakeDisplayClock() {
        // FakeClock stays deterministic for unit tests & display time
        val fakeDisplay = FakeClock()
        assertEquals(100_000L, fakeDisplay.elapsedMs())
        assertEquals("21:41", fakeDisplay.fixedTimeText)

        // Input timing uses an advancing monotonic clock (tested deterministically without Thread.sleep)
        var elapsed = 1_000L
        val inputClock = Clock { elapsed }
        val keys = KeyInterpreter(inputClock)

        // 549ms -> single Select
        assertTrue(keys.onKeyDown(RemoteKey.OK, 0, "S02:pin0", supportsLongPress = true, isScreensaver = false).isEmpty())
        elapsed = 1_549L
        assertTrue(keys.pollLongPress().isEmpty())
        assertEquals(listOf(Action.Select), keys.onKeyUp(RemoteKey.OK, "S02:pin0"))

        // 550ms & 700ms -> single LongSelect, UP swallowed
        elapsed = 2_000L
        keys.onKeyDown(RemoteKey.OK, 0, "S02:pin0", supportsLongPress = true, isScreensaver = false)
        elapsed = 2_550L
        assertEquals(listOf(Action.LongSelect), keys.pollLongPress())
        elapsed = 2_700L
        assertTrue(keys.pollLongPress().isEmpty())
        assertTrue(keys.onKeyUp(RemoteKey.OK, "S02:pin0").isEmpty())

        // Directional repeat: immediate on DOWN, 360ms first repeat, 105ms subsequent repeats
        elapsed = 5_000L
        assertEquals(listOf(Action.Move(Direction.RIGHT)), keys.onKeyDown(RemoteKey.DPAD_RIGHT, 0, "S02:pin0", false, false))
        elapsed = 5_359L
        assertTrue(keys.pollRepeat().isEmpty())
        elapsed = 5_360L
        assertEquals(listOf(Action.Move(Direction.RIGHT)), keys.pollRepeat())
        elapsed = 5_464L
        assertTrue(keys.pollRepeat().isEmpty())
        elapsed = 5_465L
        assertEquals(listOf(Action.Move(Direction.RIGHT)), keys.pollRepeat())
        keys.onKeyUp(RemoteKey.DPAD_RIGHT, "S02:pin0")
    }

    @Test
    fun A2_folderPlusAddsWithoutLaunchAndValidatesAllEdgeCases() {
        val f1 = Folder("demo1", "Папка 1", listOf(demoItems[0].id))
        val f2 = Folder("demo2", "Папка 2", listOf(demoItems[2].id))
        val l = layout.updateCurrentProfile {
            it.copy(
                folders = listOf(f1, f2),
                pins = listOf(f1.itemId, f2.itemId) + it.pins.drop(2)
            )
        }
        val base = home.copy(layout = l)

        // Open f1 -> move to "+" -> select -> S04 in folder picker mode for demo1
        val picker = flow(base, Action.Select, right, Action.Select)
        assertEquals(RouteId.S04, picker.top.id)
        assertEquals("demo1", picker.folderAssignId)

        // Duplicate item (demoItems[0] already in demo1) is rejected without launch
        val dup = r.reduce(picker, Action.Select)
        assertFalse(dup.effects.any { it is Effect.Launch })
        assertEquals("folder_duplicate_item", dup.next.toast?.key)
        assertEquals(1, dup.next.activeLayout.currentProfile().folders.first { it.id == "demo1" }.items.size)

        // Back cancels picker cleanly without modifying folder
        val canceled = r.reduce(picker, Action.Back)
        assertEquals(RouteId.S06b, canceled.next.top.id)
        assertNull(canceled.next.folderAssignId)
        assertEquals(1, canceled.next.activeLayout.currentProfile().folders.first { it.id == "demo1" }.items.size)

        // Re-open picker on f2 (multi-folder check!) and add YouTube (demoItems[1])
        val pickerF2 = flow(base, right, Action.Select, right, Action.Select)
        assertEquals("demo2", pickerF2.folderAssignId)
        val addRes = r.reduce(flow(pickerF2, right), Action.Select)
        assertFalse("Unexpected effects: ${addRes.effects}", addRes.effects.any { it is Effect.Launch })
        assertEquals(RouteId.S06b, addRes.next.top.id)
        assertEquals("demo2", addRes.next.top.argument)
        assertTrue(addRes.next.activeLayout.currentProfile().folders.first { it.id == "demo2" }.items.contains(demoItems[1].id))
        assertFalse(addRes.next.activeLayout.currentProfile().folders.first { it.id == "demo1" }.items.contains(demoItems[1].id))

        // Nested folder forbidden
        val libWithFolders = r.libraryItems(picker)
        val folderIdx = libWithFolders.indexOfFirst { it.id == f2.itemId }
        assertTrue("Folder should appear in library", folderIdx >= 0)
        val focusedFolder = picker.copy(
            stack = picker.stack.dropLast(1) + picker.top.copy(focus = dev.kinotv.core.model.FocusId(RouteId.S04, "cell$folderIdx", f2.itemId))
        )
        val nestAttempt = r.reduce(focusedFolder, Action.Select)
        assertFalse(nestAttempt.effects.any { it is Effect.Launch })
        assertEquals("folder_nested_forbidden", nestAttempt.next.toast?.key)

        // 12-item limit: "+" slot hidden at 12 items and cannot add 13th
        val twelveItems = demoItems.take(Profile.MAX_FOLDER_ITEMS).map { it.id }
        val fullFolder = Folder("full", "Полная", twelveItems)
        val fullLayout = layout.updateCurrentProfile {
            it.copy(folders = listOf(fullFolder), pins = listOf(fullFolder.itemId) + it.pins.drop(1))
        }
        var fullState = flow(home.copy(layout = fullLayout), Action.Select)
        assertEquals(RouteId.S06b, fullState.top.id)
        // Navigate to last item (index 11) and press right: must stay on tile11, no tile12 "+" slot
        repeat(4) { fullState = flow(fullState, down) }
        repeat(3) { fullState = flow(fullState, right) }
        assertEquals("tile11", fullState.top.focus.node)
    }

    @Test
    fun A3_libraryReorderByIdAcrossRowsPreservesOrderAndNeverMutatesDock() {
        val originalPins = home.layout.currentProfile().pins
        val fullLibraryBefore = r.libraryItems(home)
        val gridBefore = home.libraryGridItems(fullLibraryBefore)
        val itemAtGrid6 = gridBefore[6].id
        val fullIndexBefore = fullLibraryBefore.indexOfFirst { it.id == itemAtGrid6 }

        // Enter S04 -> down to its second row cell6 -> LongSelect -> Move -> RIGHT.
        // The visible index is 6, while the full reorder index is shifted by the pinned dock row.
        val movedRight = flow(home, down, down, Action.LongSelect, Action.Select, right)
        assertEquals(RouteId.S06a, movedRight.top.id)
        assertEquals(RouteId.S04, movedRight.reorderOrigin)
        assertEquals(fullIndexBefore + 1, movedRight.reorderSlotIndex)
        assertEquals(itemAtGrid6, movedRight.reorderItemId)
        assertEquals(itemAtGrid6, r.libraryItems(movedRight)[fullIndexBefore + 1].id)
        assertEquals("Dock pins must never be modified by S04 reorder", originalPins, movedRight.activeLayout.currentProfile().pins)

        // Move UP across rows by the item ID, preserving its full-library slot semantics.
        val movedUp = flow(movedRight, up)
        val upIndex = (fullIndexBefore + 1) - 6
        assertEquals(upIndex, movedUp.reorderSlotIndex)
        assertEquals(itemAtGrid6, r.libraryItems(movedUp)[upIndex].id)
        assertEquals(originalPins, movedUp.activeLayout.currentProfile().pins)

        // Cancel with Back restores original order
        val canceled = flow(movedUp, Action.Back)
        assertEquals(RouteId.S04, canceled.top.id)
        assertEquals(itemAtGrid6, canceled.top.focus.item)
        assertEquals(itemAtGrid6, canceled.libraryGridItems(r.libraryItems(canceled))[6].id)

        // Re-open reorder, move 6 -> 7, commit OK -> Saved
        val commitT = r.reduce(flow(home, down, down, Action.LongSelect, Action.Select, right), Action.Select)
        val persist = commitT.effects.filterIsInstance<Effect.Persist>().single()
        val saved = r.reduce(commitT.next, Action.Saved(persist.requestId, persist.next)).next
        assertEquals(RouteId.S04, saved.top.id)
        val savedGrid = saved.libraryGridItems(r.libraryItems(saved))
        val savedGridIndex = savedGrid.indexOfFirst { it.id == itemAtGrid6 }
        assertEquals("cell$savedGridIndex", saved.top.focus.node)
        assertEquals(itemAtGrid6, saved.top.focus.item)
        assertEquals(itemAtGrid6, savedGrid[savedGridIndex].id)
        assertEquals(originalPins, saved.layout.currentProfile().pins)

        // CatalogReady refresh (even in shuffled order + new app) preserves user's saved library order
        val extraApp = Item(ItemId.app("com.example.fresh"), "Fresh", "com.example.fresh", true, "dl")
        val refreshed = r.reduce(saved, Action.CatalogReady(demoItems.reversed() + extraApp)).next
        assertEquals(itemAtGrid6, refreshed.libraryGridItems(r.libraryItems(refreshed))[savedGridIndex].id)
        assertTrue(r.libraryItems(refreshed).any { it.id == extraApp.id })
    }

    @Test
    fun A4_unifiedFontScale125UsesFiveColumnsEverywhere() {
        val extraItems = (0 until 8).map { index ->
            val packageName = "com.example.access$index"
            Item(ItemId.app(packageName), "Access $index", packageName, true, "dl")
        }
        val base125 = home.copy(
            capabilities = Capabilities(systemFontScale = 1.25f),
            items = demoItems + extraItems
        )
        assertEquals(1.25f, base125.effectiveFontScale(), 0.001f)
        assertEquals(5, base125.libraryColumns())

        // Enter S04 from pin0 -> cell0 -> DOWN -> cell5 (5 columns, NOT cell6!)
        val lib = flow(base125, down)
        val model = RenderModelMapper.map(lib, r, "21:41", "24 декабря")
        assertEquals(1.25f, model.effectiveAppearance.effectiveFontScale, 0.001f)
        assertEquals("cell5", flow(lib, down).top.focus.node)

        // 6th dock slot (pin5) -> DOWN enters row 0 last column (cell4, NOT row 1 cell5!), immediate UP returns to pin5
        val fromPin5 = flow(base125, right, right, right, right, right)
        assertEquals("pin5", fromPin5.top.focus.node)
        val enteredFrom6th = flow(fromPin5, down)
        assertEquals(RouteId.S04, enteredFrom6th.top.id)
        assertEquals("cell4", enteredFrom6th.top.focus.node)
        assertEquals("pin5", flow(enteredFrom6th, up).top.focus.node)

        // Sixteen unpinned items -> three full five-column rows and a one-item final row.
        val row1 = flow(enteredFrom6th, down)
        assertEquals("cell9", row1.top.focus.node)
        val row2 = flow(row1, down)
        assertEquals("cell14", row2.top.focus.node)
        val shortRow3 = flow(row2, down)
        assertEquals("cell15", shortRow3.top.focus.node)
        val backRow2 = flow(shortRow3, up)
        assertEquals("cell14", backRow2.top.focus.node)
    }

    @Test
    fun A5_idleTimerArmedAfterSetupSaved() {
        val state = flow(
            UiState.initial(),
            Action.Resume(),
            Action.StateReady(Layout.safeDefault()),
            Action.Select,
            Action.Select,
            Action.Select
        )
        val t = r.reduce(state, Action.Saved(state.saveInFlightRequestId!!, state.activeLayout))
        assertEquals(RouteId.S02, t.next.top.id)
        assertTrue("No idle timer: ${t.effects}", t.effects.contains(Effect.StartIdleTimer(180_000L)))
        assertEquals("Must emit exactly one idle timer", 1, t.effects.count { it is Effect.StartIdleTimer })
    }

    @Test
    fun A6_atomicStateStorePreservesPreviousValidSnapshotAndResistsCorruption() {
        val primary = Mem()
        val backup = Mem()
        val store = AtomicStateStore(primary, backup)

        // First write seeds both primary and backup
        assertTrue(store.commit(layout).isSuccess)
        assertTrue(primary.exists() && backup.exists())

        // Second write archives previous valid "ru" to backup before writing "de" to primary
        assertTrue(store.commit(layout.copy(locale = "de")).isSuccess)
        primary.data = byteArrayOf(1)
        val recovered = store.readDetailed()
        assertTrue(recovered is ReadStateResult.Loaded && recovered.fromBackup)
        assertEquals("ru", (recovered as ReadStateResult.Loaded).layout.locale)

        // Writing new valid snapshot while primary is corrupt must NOT copy corrupt primary over valid backup
        assertTrue(store.commit(layout.copy(locale = "de")).isSuccess)
        primary.data = byteArrayOf(2)
        assertEquals("ru", store.read().locale)

        // Write failure on backup aborts before touching primary
        val p2 = Mem()
        val b2 = Mem()
        val store2 = AtomicStateStore(p2, b2)
        assertTrue(store2.commit(layout).isSuccess)
        b2.failWith = IOException("ENOSPC")
        assertTrue(store2.commit(layout.copy(locale = "de")).isFailure)
        assertEquals("ru", store2.read().locale)
    }

    @Test
    fun A7_debugColdStartDefersUntilStateReadyAndRespectsSafeModePriority() {
        val s = flow(
            UiState.initial(capabilities = Capabilities(isDebugBuild = true)),
            Action.Boot(),
            Action.DebugOpenScenario(RouteId.S08),
            Action.StateReady(layout)
        )
        assertEquals(RouteId.S08, s.top.id)

        // SafeMode / recovery takes strict priority over DebugOpenScenario
        val recoveryWins = flow(
            UiState.initial(capabilities = Capabilities(isDebugBuild = true)),
            Action.Boot(),
            Action.DebugOpenScenario(RouteId.S08),
            Action.StateReady(layout, safeModeReason = "startup_crash_loop")
        )
        assertEquals(RouteId.S25, recoveryWins.top.id)
        assertTrue(recoveryWins.safeMode)
    }

    @Test
    fun A8_returnFromPanelRearmsExpiredIdleAndStreamingBlocksScreensaver() {
        val panel = flow(home, Action.Move(Direction.UP), Action.IdleTimeout)
        assertEquals(RouteId.S09, panel.top.id)
        val t = r.reduce(panel, Action.Back)
        assertEquals(RouteId.S02, t.next.top.id)
        assertTrue("No idle timer: ${t.effects}", t.effects.contains(Effect.StartIdleTimer(180_000L)))

        // Streaming state suppresses idle timer and IdleTimeout
        val streaming = home.copy(
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.STREAMING, sessionId = "s1")
        )
        val afterStreamingBack = r.reduce(flow(streaming, Action.Move(Direction.UP)), Action.Back)
        assertTrue(afterStreamingBack.effects.none { it is Effect.StartIdleTimer })
    }

    @Test
    fun M31_setupSaveFailedShowsTwoActionsAndDropsStaleSaves() {
        val step2 = flow(
            UiState.initial(Layout.safeDefault(onboarded = false)).copy(isResumed = true, items = demoItems, catalogLoaded = true),
            Action.Select, Action.Select
        )
        val attempt1 = r.reduce(step2, Action.Select)
        val req1 = attempt1.next.saveInFlightRequestId!!
        // Committed layout is still onboarded=false until Saved arrives
        assertFalse(attempt1.next.layout.onboarded)
        assertTrue(attempt1.next.draftLayout!!.onboarded)

        val failed = r.reduce(attempt1.next, Action.SaveFailed(req1, Failure.OutOfSpace()))
        assertEquals(RouteId.S01, failed.next.top.id)
        assertTrue(failed.next.setupSaveFailed)
        assertEquals("row0", failed.next.top.focus.node)

        // Option 1 (row0 = Retry) issues new Persist req2; stale Saved(req1) is strictly ignored
        val retry = r.reduce(failed.next, Action.Select)
        val req2 = retry.next.saveInFlightRequestId!!
        assertTrue(req2 > req1)
        val afterStale = r.reduce(retry.next, Action.Saved(req1, Layout.safeDefault(locale = "de", onboarded = true))).next
        assertEquals(RouteId.S01, afterStale.top.id)
        assertEquals("ru", afterStale.activeLayout.locale)

        // Option 2 (row1 = Continue without saving) enters S02 in memory without overwriting committed layout
        val chooseContinue = flow(failed.next, down)
        assertEquals("row1", chooseContinue.top.focus.node)
        val contT = r.reduce(chooseContinue, Action.Select)
        assertEquals(RouteId.S02, contT.next.top.id)
        assertFalse("Committed layout must remain un-onboarded", contT.next.layout.onboarded)
        assertTrue("Active draft layout is onboarded in memory", contT.next.activeLayout.onboarded)
        assertTrue(contT.effects.any { it is Effect.StartIdleTimer })
    }

    @Test
    fun M31_firstLaunchFocusAndHeroShowcaseMapping() {
        // New profile with Netflix installed -> pin0
        val afterSetupDebug = flow(
            UiState.initial(Layout.safeDefault(onboarded = false)).copy(isResumed = true, items = demoItems, catalogLoaded = true),
            Action.Select, Action.Select, Action.Select
        )
        val savedDebug = r.reduce(afterSetupDebug, Action.Saved(afterSetupDebug.saveInFlightRequestId!!, afterSetupDebug.activeLayout)).next
        assertEquals("pin0", savedDebug.top.focus.node)

        // New profile without Netflix but with YouTube available -> pin1
        val ytOnly = demoItems.filter { it.id == ItemId.app("com.amazon.firetv.youtube") || it.id == ItemId.LOCAL_SETTINGS }
        val afterSetupYt = flow(
            UiState.initial(Layout.safeDefault(onboarded = false)).copy(isResumed = true, items = ytOnly, catalogLoaded = true),
            Action.Select, Action.Select, Action.Select
        )
        val savedYt = r.reduce(afterSetupYt, Action.Saved(afterSetupYt.saveInFlightRequestId!!, afterSetupYt.activeLayout)).next
        assertEquals("pin1", savedYt.top.focus.node)

        // Existing profile preserves saved lastFocus
        val existingLayout = Layout.safeDefault(onboarded = true).updateCurrentProfile {
            it.copy(lastFocus = ItemId.app("com.amazon.cloud9"))
        }
        val restored = r.reduce(UiState.initial(existingLayout).copy(items = demoItems, catalogLoaded = true), Action.StateReady(existingLayout)).next
        assertEquals("pin2", restored.top.focus.node)

        // Focus -> Hero showcase updates wallpaper AND title together, keeping only latest of 3 rapid transitions
        val m1 = r.reduce(savedDebug, right)
        val m2 = r.reduce(m1.next, right)
        val m3 = r.reduce(m2.next, right)
        val rev1 = m1.next.heroRevision
        val rev3 = m3.next.heroRevision
        val settled = r.reduce(m3.next, Action.HeroReady(rev3, ItemId.LOCAL_RECEIVER.raw)).next
        val staleIgnored = r.reduce(settled, Action.HeroReady(rev1, ItemId.app("com.amazon.firetv.youtube").raw)).next
        val model = RenderModelMapper.map(staleIgnored, r, "21:41", "24 декабря")
        assertEquals("builtin:midnight", model.wallpaperId)
        assertNull("M6.8 removes top-left hero titles on S02", model.heroTitleKey)

        // Item without dedicated hero art (local:settings) preserves profile's wallpaper
        val settingsSettled = staleIgnored.copy(heroKey = ItemId.LOCAL_SETTINGS.raw)
        val settingsModel = RenderModelMapper.map(settingsSettled, r, "21:41", "24 декабря")
        assertEquals(staleIgnored.activeLayout.currentProfile().wallpaper, settingsModel.wallpaperId)
        assertNull("M6.8 removes top-left hero titles on S02", settingsModel.heroTitleKey)
    }

    @Test
    fun M31_startupGuardCrossProcessCrashLoopAndCleanBackExit() {
        val backend = Mem()
        val guard = StartupGuard(backend)

        // Process 1 starts and exits cleanly via Back -> NOT a crash
        assertFalse(guard.onProcessStart(10_000L).tripped)
        guard.onCleanExit()

        // Process 2 starts and crashes before healthy frame
        val p2 = guard.onProcessStart(20_000L)
        assertFalse(p2.tripped)
        assertEquals(0, p2.failuresWithinWindowMs.size)

        // Process 3 starts 15s later -> records crash #1, then crashes before healthy frame
        val p3 = guard.onProcessStart(35_000L)
        assertFalse(p3.tripped)
        assertEquals(1, p3.failuresWithinWindowMs.size)

        // Process 4 starts 15s later -> records crash #2 within 60s -> TRIPS safe mode!
        val p4 = guard.onProcessStart(50_000L)
        assertTrue(p4.tripped)
        assertEquals(2, p4.failuresWithinWindowMs.size)

        // Healthy frame resets guard cleanly
        guard.onFirstHealthyFrame()
        val p5 = guard.onProcessStart(60_000L)
        assertFalse(p5.tripped)
        assertTrue(p5.failuresWithinWindowMs.isEmpty())
    }
}
