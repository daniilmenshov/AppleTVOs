package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.core.state.Reorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReducerTest {
    private val reducer = KinoReducer()

    @Test
    fun m63PinnedDockAndLibraryGridShareProjectionAndReorderResolvesByItemId() {
        val layout = Layout.safeDefault(onboarded = true)
        val pins = layout.currentProfile().pins.filterNotNull()
        val pinItems = pins.map { id ->
            Item(id, id.packageNameOrNull?.substringAfterLast('.') ?: id.raw, id.packageNameOrNull, true, "app", ItemCategory.APP)
        }
        val firstUnpinned = Item(ItemId.app("com.example.first"), "First", "com.example.first", true, "app")
        val secondUnpinned = Item(ItemId.app("com.example.second"), "Second", "com.example.second", true, "app")
        val allItems = pinItems + firstUnpinned + secondUnpinned
        val state = UiState.initial(layout).copy(
            items = allItems,
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", pins.first())))
        )

        assertEquals(
            listOf(firstUnpinned.id, secondUnpinned.id),
            state.libraryGridItems(reducer.libraryItems(state)).map { it.id }
        )
        val entered = reducer.reduce(state, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, entered.top.id)
        assertEquals(firstUnpinned.id, entered.top.focus.item)
        val movedRight = reducer.reduce(entered, Action.Move(Direction.RIGHT)).next
        assertEquals(secondUnpinned.id, movedRight.top.focus.item)
        assertTrue(reducer.reduce(movedRight, Action.Select).effects.any {
            it is Effect.Launch && it.itemId == secondUnpinned.id
        })

        val assignment = entered.copy(pinAssignSlot = 5)
        assertEquals(allItems.map { it.id }, assignment.libraryGridItems(allItems).map { it.id })

        // Unified S06a keeps pinned items in the Dock above, so the first unpinned item stays index 0.
        val editMode = reducer.reduce(entered, Action.LongSelect).next
        assertTrue(editMode.tileEditMode)
        val onActions = reducer.reduce(editMode, Action.Move(Direction.UP)).next
        assertEquals(dev.kinotv.core.state.FocusGraph.TILE_EDIT_ACTIONS, onActions.top.focus.node)
        val menu = reducer.reduce(onActions, Action.Select).next
        assertEquals(RouteId.S05, menu.top.id)
        assertTrue(menu.top.argument.orEmpty().endsWith("|0"))
        val reorder = reducer.reduce(menu, Action.Select).next
        assertEquals(RouteId.S06a, reorder.top.id)
        assertTrue(reorder.reorderUnifiedView)
        assertEquals(0, reorder.reorderSlotIndex)
        assertEquals(firstUnpinned.id, reorder.reorderItemId)
        val reordered = reducer.reduce(reorder, Action.Move(Direction.RIGHT)).next
        assertEquals(1, reordered.reorderSlotIndex)
        assertEquals(firstUnpinned.id, reordered.reorderItemId)
        val commit = reducer.reduce(reordered, Action.Select)
        val persist = commit.effects.filterIsInstance<Effect.Persist>().single()
        val returned = reducer.reduce(commit.next, Action.Saved(persist.requestId, persist.next)).next
        assertEquals(RouteId.S04, returned.top.id)
        assertTrue(returned.tileEditMode)
        assertEquals(firstUnpinned.id, returned.top.focus.item)
        val exitedEdit = reducer.reduce(returned, Action.Back).next
        assertEquals(RouteId.S04, exitedEdit.top.id)
        assertFalse(exitedEdit.tileEditMode)
        assertTrue(reducer.reduce(exitedEdit, Action.Select).effects.any {
            it is Effect.Launch && it.itemId == firstUnpinned.id
        })
    }

    @Test
    fun m55_bootLaunchSettingIsOneShotUiEffectAndLeavesAirPlayModeUntouched() {
        for (locale in listOf("ru", "de")) {
            val layout = Layout.safeDefault(locale = locale, onboarded = true)
            val state = UiState.initial(layout, Capabilities(receiverIpcAvailable = true)).copy(
                stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "row6"))),
                settingsDetailRow = 6,
                desiredReceiverMode = ReceiverMode.VISIBLE
            )
            val transition = reducer.reduce(state, Action.Select)
            val effect = transition.effects.filterIsInstance<Effect.OpenBootLaunchSettings>().single()

            assertEquals(locale, effect.locale)
            assertEquals(ReceiverMode.VISIBLE, transition.next.desiredReceiverMode)
            assertTrue("Launcher autostart must not start/stop AirPlay", transition.effects.none { it is Effect.SetReceiverMode })
            assertEquals(RouteId.S11, transition.next.top.id)
        }
    }

    @Test
    fun t01_emptyCatalogOfflineCompletesSetupToHome() {
        var state = UiState.initial(Layout.safeDefault(locale = "ru", onboarded = false))
        assertEquals(RouteId.S01, state.top.id)

        // Step 0 -> Step 1 (RU)
        var t = reducer.reduce(state, Action.Select)
        state = t.next
        assertEquals(1, state.setupStep)

        // Step 1 -> Step 2
        t = reducer.reduce(state, Action.Select)
        state = t.next
        assertEquals(2, state.setupStep)

        // Step 2 -> Persist -> Saved -> S02
        t = reducer.reduce(state, Action.Select)
        val persist = t.effects.filterIsInstance<Effect.Persist>().single()
        assertTrue(persist.next.onboarded)
        t = reducer.reduce(t.next, Action.Saved(persist.requestId, persist.next))
        assertEquals(RouteId.S02, t.next.top.id)
        assertTrue(t.next.layout.currentProfile().pins.contains(ItemId.LOCAL_SETTINGS))
    }

    @Test
    fun t02_localeSwitchDeToRu() {
        val layout = Layout.safeDefault(locale = "de", onboarded = true)
        var state = UiState.initial(layout)
        // Open settings via local:settings (pin5)
        state = state.copy(stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value0"))))
        val t = reducer.reduce(state, Action.Select)
        val persist = t.effects.filterIsInstance<Effect.Persist>().single()
        assertEquals("ru", persist.next.locale)
        assertTrue(t.effects.any { it is Effect.ApplyLocale && it.locale == "ru" })
    }

    @Test
    fun t13_removingLastFolderItemRemovesFolderOnly() {
        val appId = ItemId.app("com.netflix.ninja")
        val folder = Folder("vid", "Видео", listOf(appId))
        val layout = Layout.safeDefault(onboarded = true).updateCurrentProfile { p ->
            p.copy(
                folders = listOf(folder),
                pins = listOf(folder.itemId, null, null, null, null, ItemId.LOCAL_SETTINGS)
            )
        }
        val updated = Reorder.removeFromFolder(layout, "vid", appId)
        assertTrue(updated.currentProfile().folders.isEmpty())
        assertTrue(updated.currentProfile().pins.none { it == folder.itemId })
        assertTrue(updated.currentProfile().hidden.none { it == appId })
    }

    @Test
    fun t17_missingAppLaunchUnlocksAndRefreshesCatalog() {
        val missing = ItemId.app("com.example.gone")
        val layout = Layout.safeDefault(onboarded = true).updateCurrentProfile {
            it.copy(pins = listOf(missing, null, null, null, null, ItemId.LOCAL_SETTINGS))
        }
        val state = UiState.initial(layout).copy(
            items = listOf(Item(missing, "Gone", "com.example.gone", true, "gone"))
        )
        val launchT = reducer.reduce(state, Action.Select)
        val reqId = launchT.next.pending!!
        val failT = reducer.reduce(launchT.next, Action.LaunchFailed(reqId, Failure.MissingApp("com.example.gone")))
        assertNull(failT.next.pending)
        assertTrue(failT.effects.any { it is Effect.ShowToast })
        assertTrue(failT.effects.any { it is Effect.QueryApps })
    }

    @Test
    fun t20_staleHeroReadyIgnored() {
        var state = UiState.initial(Layout.safeDefault(onboarded = true))
        val t1 = reducer.reduce(state, Action.Move(Direction.RIGHT))
        val rev1 = t1.next.heroRevision
        val t2 = reducer.reduce(t1.next, Action.Move(Direction.RIGHT))
        val rev2 = t2.next.heroRevision
        val t3 = reducer.reduce(t2.next, Action.Move(Direction.RIGHT))
        val rev3 = t3.next.heroRevision
        assertTrue(rev3 > rev2 && rev2 > rev1)

        val appliedLatest = reducer.reduce(t3.next, Action.HeroReady(rev3, "latest-hero")).next
        assertEquals("latest-hero", appliedLatest.heroKey)

        // Old hero arrives last -> MUST be ignored
        val afterStale = reducer.reduce(appliedLatest, Action.HeroReady(rev1, "stale-hero")).next
        assertEquals("latest-hero", afterStale.heroKey)
    }

    @Test
    fun t23_idle180sOpensScreensaverAndWakeDoesNotLaunch() {
        val state = UiState.initial(Layout.safeDefault(onboarded = true)).copy(isResumed = true, isVisible = true)
        val before = reducer.reduce(state, Action.IdleTick(179_999L))
        assertEquals(RouteId.S02, before.next.top.id)

        val atThreshold = reducer.reduce(before.next, Action.IdleTick(180_000L))
        assertEquals(RouteId.S19, atThreshold.next.top.id)

        val woken = reducer.reduce(atThreshold.next, Action.Select)
        assertEquals(RouteId.S02, woken.next.top.id)
        assertTrue(woken.effects.none { it is Effect.Launch })
    }

    @Test
    fun t24_streamingBlocksScreensaver() {
        val state = UiState.initial(Layout.safeDefault(onboarded = true)).copy(
            isResumed = true,
            isVisible = true,
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.STREAMING, sessionId = "s1")
        )
        val afterIdle = reducer.reduce(state, Action.IdleTick(180_000L))
        assertNotEquals(RouteId.S19, afterIdle.next.top.id)
    }

    @Test
    fun t25_to_t28_receiverGuards() {
        // T25: Default receiver without IPC is UNKNOWN, not STREAMING/ADVERTISED
        val base = UiState.initial(Layout.safeDefault(onboarded = true))
        assertEquals(ReceiverConnectionState.UNKNOWN, base.receiverStatus.state)

        // OFF / disabled state ignores incoming session events (R1)
        val disabledAttempt = reducer.reduce(base, Action.IncomingSession("off-1", "MacBook", "1111")).next
        assertEquals(RouteId.S02, disabledAttempt.top.id)
        assertEquals(ReceiverConnectionState.UNKNOWN, disabledAttempt.receiverStatus.state)

        // Explicit enable + confirmed registration for T26/T27
        val enabled = base.copy(
            layout = base.layout.copy(features = dev.kinotv.core.model.Features(receiver = true, receiverMode = "visible")),
            desiredReceiverMode = dev.kinotv.core.model.ReceiverMode.VISIBLE,
            receiverStatus = ReceiverSnapshot(
                sequence = 1,
                installed = true,
                state = ReceiverConnectionState.ADVERTISED,
                registered = true
            )
        )

        // T26: Incoming -> Reject -> stale Accepted ignored
        val inc = reducer.reduce(enabled, Action.IncomingSession("sess-1", "MacBook", "4826")).next
        assertEquals(RouteId.S15, inc.top.id)
        val rej = reducer.reduce(inc, Action.SessionRejected("sess-1")).next
        assertEquals(ReceiverConnectionState.ADVERTISED, rej.receiverStatus.state)
        val staleAcc = reducer.reduce(rej, Action.SessionAccepted("sess-1")).next
        assertNotEquals(ReceiverConnectionState.STREAMING, staleAcc.receiverStatus.state)
        assertNotEquals(ReceiverConnectionState.CONNECTING, staleAcc.receiverStatus.state)

        // T27: Authorization alone enters CONNECTING; STREAMING requires FirstFrameRendered; second sender cannot evict
        val pairing = reducer.reduce(enabled, Action.IncomingSession("s1", "Mac1", "1111")).next
        val connecting = reducer.reduce(pairing, Action.SessionAccepted("s1")).next
        assertEquals(ReceiverConnectionState.CONNECTING, connecting.receiverStatus.state)
        val streaming = reducer.reduce(connecting, Action.FirstFrameRendered("s1")).next
        assertEquals(ReceiverConnectionState.STREAMING, streaming.receiverStatus.state)
        val second = reducer.reduce(streaming, Action.IncomingSession("s2", "Mac2", "2222")).next
        assertEquals("s1", second.receiverStatus.sessionId)
        assertEquals("Mac1", second.receiverStatus.senderName)

        // T28: Max one retry after error
        val err = enabled.copy(
            stack = listOf(Frame(RouteId.S14, FocusId(RouteId.S14, "row0")), Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))),
            receiverStatus = ReceiverSnapshot(state = ReceiverConnectionState.ERROR, lastErrorCode = ReceiverErrorCode.OFFLINE, retryCount = 0)
        )
        val retry1 = reducer.reduce(err, Action.ReceiverRetry)
        assertEquals(1, retry1.next.receiverStatus.retryCount)
        assertTrue(retry1.effects.any { it is Effect.RefreshReceiver })

        val retry2 = reducer.reduce(retry1.next, Action.ReceiverRetry)
        assertEquals(1, retry2.next.receiverStatus.retryCount)
        assertTrue(retry2.effects.none { it is Effect.RefreshReceiver })
    }

    @Test
    fun s06a_reorderCancelRevertsAndOkCommits() {
        val initialLayout = Layout.safeDefault(onboarded = true)
        val initialPins = initialLayout.currentProfile().pins
        var state = UiState.initial(initialLayout)

        // LongSelect pin0 -> tileEditMode -> UP (Actions) -> OK -> S05 -> Move -> S06a
        state = reducer.reduce(state, Action.LongSelect).next
        assertTrue(state.tileEditMode)
        state = reducer.reduce(state, Action.Move(Direction.UP)).next
        assertEquals(dev.kinotv.core.state.FocusGraph.TILE_EDIT_ACTIONS, state.top.focus.node)
        state = reducer.reduce(state, Action.Select).next
        assertEquals(RouteId.S05, state.top.id)
        state = reducer.reduce(state, Action.Select).next
        assertEquals(RouteId.S06a, state.top.id)

        // Move right twice -> cancel with Back -> original order preserved, still in tileEditMode
        state = reducer.reduce(state, Action.Move(Direction.RIGHT)).next
        state = reducer.reduce(state, Action.Move(Direction.RIGHT)).next
        val canceled = reducer.reduce(state, Action.Back).next
        assertEquals(initialPins, canceled.layout.currentProfile().pins)
        assertNull(canceled.draftLayout)
        assertTrue(canceled.tileEditMode)

        // Repeat with short OK directly (no re-hold!) -> Persist commits swapped order
        state = reducer.reduce(canceled, Action.Select).next
        assertEquals(RouteId.S06a, state.top.id)
        state = reducer.reduce(state, Action.Move(Direction.RIGHT)).next
        state = reducer.reduce(state, Action.Move(Direction.RIGHT)).next
        val commitT = reducer.reduce(state, Action.Select)
        val persist = commitT.effects.filterIsInstance<Effect.Persist>().single()
        val saved = reducer.reduce(commitT.next, Action.Saved(persist.requestId, persist.next)).next
        assertEquals(initialPins[0], saved.layout.currentProfile().pins[2])
        assertEquals(RouteId.S02, saved.top.id)
        assertTrue(saved.tileEditMode)
    }

    @Test
    fun s05_rightEdgeFlipsMenuLeft() {
        assertEquals(false, dev.kinotv.core.state.FocusGraph.shouldFlipMenuLeft(0, 6))
        assertEquals(false, dev.kinotv.core.state.FocusGraph.shouldFlipMenuLeft(1, 6))
        assertEquals(true, dev.kinotv.core.state.FocusGraph.shouldFlipMenuLeft(4, 6))
        assertEquals(true, dev.kinotv.core.state.FocusGraph.shouldFlipMenuLeft(5, 6))
    }

    @Test
    fun s06b_folderEndToEndCreateVisibleAndRemoveLastItemDeletesOnlyFolder() {
        val netflixId = ItemId.app("com.netflix.ninja")
        val layout = Layout.safeDefault(onboarded = true)
        var state = UiState.initial(layout).copy(
            items = listOf(Item(netflixId, "Netflix", "com.netflix.ninja", true, "nf", styleKey = "night"))
        )
        // S02 pin0 -> LongSelect (tileEditMode) -> UP (Actions) -> OK (S05) -> row1 (TO_FOLDER) -> S08 NEW_FOLDER
        state = reducer.reduce(state, Action.LongSelect).next
        state = reducer.reduce(state, Action.Move(Direction.UP)).next
        state = reducer.reduce(state, Action.Select).next
        state = reducer.reduce(state, Action.Move(Direction.DOWN)).next
        state = reducer.reduce(state, Action.Select).next
        assertEquals(RouteId.S08, state.top.id)
        assertEquals(dev.kinotv.core.model.SearchMode.NEW_FOLDER, state.searchMode)

        // Type folder name "Кино" (use key presses or set searchQuery) and save via func3
        state = state.copy(searchQuery = "Кино")
        val createT = reducer.reduce(state.copy(stack = state.stack.dropLast(1) + Frame(RouteId.S08, FocusId(RouteId.S08, "func3"))), Action.Select)
        val createPersist = createT.effects.filterIsInstance<Effect.Persist>().single()
        // Committed layout remains unchanged until Saved arrives; activeLayout reflects draft
        assertTrue(createT.next.layout.currentProfile().folders.isEmpty())
        state = reducer.reduce(createT.next, Action.Saved(createPersist.requestId, createPersist.next)).next
        val folder = state.layout.currentProfile().folders.single()
        assertEquals("Кино", folder.title)
        assertEquals(folder.itemId, state.layout.currentProfile().pins[0])
        assertTrue(reducer.libraryItems(state).any { it.id == folder.itemId })

        // Exit tileEditMode -> open folder -> LongSelect member tile0 -> S25b -> apply -> folder deleted, Netflix remains in library
        state = reducer.reduce(state, Action.Back).next
        assertFalse(state.tileEditMode)
        state = reducer.reduce(state, Action.Select).next
        assertEquals(RouteId.S06b, state.top.id)
        state = reducer.reduce(state, Action.LongSelect).next
        assertEquals(RouteId.S25b, state.top.id)
        assertEquals("cancel", state.top.focus.node)
        state = reducer.reduce(state, Action.Move(Direction.RIGHT)).next
        val confirmT = reducer.reduce(state, Action.Select)
        val removePersist = confirmT.effects.filterIsInstance<Effect.Persist>().single()
        val after = reducer.reduce(confirmT.next, Action.Saved(removePersist.requestId, removePersist.next)).next
        assertTrue(after.layout.currentProfile().folders.isEmpty())
        assertTrue(after.layout.currentProfile().pins[0] == null)
        assertTrue(reducer.libraryItems(after).any { it.id == netflixId })
    }

    @Test
    fun s01_saveFailedKeepsStep2ForRetry() {
        var state = UiState.initial(Layout.safeDefault(locale = "ru", onboarded = false))
        state = reducer.reduce(state, Action.Select).next // step 1
        state = reducer.reduce(state, Action.Select).next // step 2
        val attempt = reducer.reduce(state, Action.Select)
        val reqId = attempt.next.saveInFlightRequestId!!
        val failed = reducer.reduce(attempt.next, Action.SaveFailed(reqId, Failure.OutOfSpace()))
        assertEquals(RouteId.S01, failed.next.top.id)
        assertEquals(2, failed.next.setupStep)
        assertTrue(failed.effects.any { it is Effect.ShowToast && it.key == "error_out_of_space" })
    }

    @Test
    fun s11_settingsOpenFailedShowsManualPathToast() {
        val state = UiState.initial(Layout.safeDefault(onboarded = true)).copy(
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "row4")))
        )
        val t = reducer.reduce(state, Action.SettingsOpenFailed)
        assertEquals("settings_manual_path", t.next.toast?.key)
        assertTrue(t.effects.any { it is Effect.ShowToast && it.key == "settings_manual_path" })
    }

    @Test
    fun s13_uninstalledSilkOrAppstoreOpensFallbackSheet() {
        val silkId = ItemId.app("com.amazon.cloud9")
        val caps = dev.kinotv.core.model.Capabilities(silkInstalled = false, appstoreInstalled = false)
        val layout = Layout.safeDefault(onboarded = true).updateCurrentProfile {
            it.copy(pins = listOf(silkId, ItemId.app("com.amazon.venezia"), null, null, null, ItemId.LOCAL_SETTINGS))
        }
        val state = UiState.initial(layout, caps).copy(
            items = listOf(
                Item(silkId, "Интернет", "com.amazon.cloud9", true, "silk"),
                Item(ItemId.app("com.amazon.venezia"), "Магазин", "com.amazon.venezia", true, "store")
            )
        )
        val silkSheet = reducer.reduce(state, Action.Select).next
        assertEquals(RouteId.S13, silkSheet.top.id)
        assertEquals("open", silkSheet.top.focus.node)
        assertEquals("sheet_silk_provider", silkSheet.sheetProviderKey)

        val storeBase = reducer.reduce(state, Action.Move(Direction.RIGHT)).next
        val storeSheet = reducer.reduce(storeBase, Action.Select).next
        assertEquals(RouteId.S13, storeSheet.top.id)
        assertEquals("sheet_store_provider", storeSheet.sheetProviderKey)
    }

    @Test
    fun s19_idleTimeoutEmitsWallpaperCycleAndWakeCancelsWork() {
        val state = UiState.initial(Layout.safeDefault(onboarded = true)).copy(isResumed = true, isVisible = true)
        val saverT = reducer.reduce(state, Action.IdleTimeout)
        assertEquals(RouteId.S19, saverT.next.top.id)
        assertTrue(saverT.effects.any { it is Effect.StartWallpaperCycle && it.intervalMs == 60_000L })

        val cycledT = reducer.reduce(saverT.next, Action.WallpaperCycle)
        assertEquals(1, cycledT.next.activeWallpaperIndex)
        assertTrue(cycledT.effects.any { it is Effect.StartWallpaperCycle && it.intervalMs == 60_000L })

        val wakeT = reducer.reduce(cycledT.next, Action.Wake)
        assertEquals(RouteId.S02, wakeT.next.top.id)
        assertTrue(wakeT.effects.any { it is Effect.CancelWork })
    }
}
