package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutValidationResult
import dev.kinotv.core.model.LayoutValidator
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Full TZ acceptance suite for M6.10.2a (launch failure focus restore) and
 * M6.10.2c (two-step tvOS tileEditMode, Actions button, cancel/exit, save failure, disappeared app).
 */
class M6102ReorderAndLaunchTest {
    private val reducer = KinoReducer()

    private fun baseState(extraLibCount: Int = 8): UiState {
        val profile = Layout.safeDefault(onboarded = true).currentProfile()
        val guest = Profile(id = "guest", title = "Guest", pins = Layout.defaultPins())
        val layout = Layout(
            onboarded = true,
            locale = "ru",
            activeProfile = profile.id,
            profiles = listOf(profile, guest)
        )
        val items = buildList {
            profile.pins.filterNotNull().forEachIndexed { idx, id ->
                add(Item(id, "Pin $idx", id.packageNameOrNull, true, "ic$idx", if (id.isLocal) ItemCategory.LOCAL else ItemCategory.APP))
            }
            for (i in 0 until extraLibCount) {
                val pkg = "com.example.lib$i"
                add(Item(ItemId.app(pkg), "Lib $i", pkg, true, "lib$i", ItemCategory.APP))
            }
        }
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            items = items,
            catalogLoaded = true,
            isResumed = true,
            isVisible = true
        )
    }

    private fun flow(start: UiState, vararg actions: Action): UiState {
        var s = start
        for (a in actions) s = reducer.reduce(s, a).next
        return s
    }

    @Test
    fun twoStepDockAndLibraryReorderWithoutReholding() {
        val start = baseState()
        val origPins = start.layout.currentProfile().pins
        val netflix = origPins[0]!!
        val youtube = origPins[1]!!

        // 1. Hold OK on Netflix (pin0) -> opens compact S05 popover directly (NO S06a, NO launch)
        val holdT = reducer.reduce(start, Action.LongSelect)
        val menu = holdT.next
        assertEquals(RouteId.S05, menu.top.id)
        assertTrue(menu.top.argument.orEmpty().endsWith("|0"))
        assertTrue(holdT.effects.none { it is Effect.Launch })

        // 2. Choose Edit Home Screen (row0 MOVE) -> grabs Netflix in S06a AND enables tileEditMode
        val firstGrab = reducer.reduce(menu, Action.Select).next
        assertEquals(RouteId.S06a, firstGrab.top.id)
        assertTrue(firstGrab.tileEditMode)
        assertEquals(netflix, firstGrab.reorderItemId)
        val drop0 = reducer.reduce(firstGrab, Action.Select)
        val persist0 = drop0.effects.filterIsInstance<Effect.Persist>().single()
        val edit = reducer.reduce(drop0.next, Action.Saved(persist0.requestId, persist0.next)).next
        assertTrue(edit.tileEditMode)
        assertEquals(RouteId.S02, edit.top.id)
        assertEquals("pin0", edit.top.focus.node)

        // 3. Move right to YouTube (pin1) -> short OK grabs YouTube (S06a, NO launch)
        val onYoutube = reducer.reduce(edit, Action.Move(Direction.RIGHT)).next
        assertEquals("pin1", onYoutube.top.focus.node)
        val grabT = reducer.reduce(onYoutube, Action.Select)
        assertEquals(RouteId.S06a, grabT.next.top.id)
        assertEquals(youtube, grabT.next.reorderItemId)
        assertTrue(grabT.effects.none { it is Effect.Launch })

        // 4. Move left to pin0 -> OK saves -> returns to S02 STILL in tileEditMode
        val movedLeft = reducer.reduce(grabT.next, Action.Move(Direction.LEFT)).next
        val commit1 = reducer.reduce(movedLeft, Action.Select)
        val persist1 = commit1.effects.filterIsInstance<Effect.Persist>().single()
        val saved1 = reducer.reduce(commit1.next, Action.Saved(persist1.requestId, persist1.next)).next
        assertEquals(RouteId.S02, saved1.top.id)
        assertTrue("tileEditMode must remain active after saving first move", saved1.tileEditMode)
        assertEquals(youtube, saved1.layout.currentProfile().pins[0])
        assertEquals(netflix, saved1.layout.currentProfile().pins[1])

        // 5. Without re-holding, move DOWN into Library (S04 keeps tileEditMode) and move a library tile into Dock
        val inLib = reducer.reduce(saved1, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, inLib.top.id)
        assertTrue(inLib.tileEditMode)
        val firstLib = inLib.libraryGridItems(reducer.libraryItems(inLib))[0].id

        val grabLibT = reducer.reduce(inLib, Action.Select)
        assertEquals(RouteId.S06a, grabLibT.next.top.id)
        assertTrue(grabLibT.next.reorderUnifiedView)
        assertEquals(firstLib, grabLibT.next.reorderItemId)
        assertTrue(grabLibT.effects.none { it is Effect.Launch })

        val promoted = reducer.reduce(grabLibT.next, Action.Move(Direction.UP)).next
        assertEquals("pin0", promoted.top.focus.node)
        assertEquals(firstLib, promoted.activeLayout.currentProfile().pins[0])

        val commit2 = reducer.reduce(promoted, Action.Select)
        val persist2 = commit2.effects.filterIsInstance<Effect.Persist>().single()
        val saved2 = reducer.reduce(commit2.next, Action.Saved(persist2.requestId, persist2.next)).next
        assertEquals(RouteId.S02, saved2.top.id)
        assertTrue(saved2.tileEditMode)
        assertEquals(firstLib, saved2.layout.currentProfile().pins[0])
        assertTrue(LayoutValidator.validate(saved2.layout) is LayoutValidationResult.Valid)
    }

    @Test
    fun incompleteLastLibraryRowStaysInBoundsWhileGrabbed() {
        // 8 unpinned items in 6-column grid -> row 0 has 6 items, row 1 has 2 items (cell6, cell7)
        val start = baseState(extraLibCount = 8)
        val editLib = flow(start, Action.Move(Direction.DOWN), Action.LongSelect, Action.Select, Action.Back)
        assertEquals(RouteId.S04, editLib.top.id)
        assertTrue(editLib.tileEditMode)

        // Move to cell7 (end of incomplete row 1), grab, try RIGHT and DOWN -> must stay in bounds
        val onLast = flow(editLib, Action.Move(Direction.DOWN), Action.Move(Direction.RIGHT))
        assertEquals("cell7", onLast.top.focus.node)
        val grabbed = reducer.reduce(onLast, Action.Select).next
        assertEquals(RouteId.S06a, grabbed.top.id)
        val afterRight = reducer.reduce(grabbed, Action.Move(Direction.RIGHT)).next
        assertEquals("cell7", afterRight.top.focus.node)
        val afterDown = reducer.reduce(afterRight, Action.Move(Direction.DOWN)).next
        assertEquals("cell7", afterDown.top.focus.node)
        assertNotNull(afterDown.top.focus.item)
    }

    @Test
    fun backCancelsCurrentGrabThenExitsEditModeInBothDockAndLibrary() {
        val start = baseState()
        val origPins = start.layout.currentProfile().pins

        // Dock: LongSelect -> S05 -> MOVE (S06a + tileEditMode) -> RIGHT -> Back cancels grab (keeps tileEditMode), second Back exits
        val dockGrab = flow(start, Action.LongSelect, Action.Select, Action.Move(Direction.RIGHT))
        assertEquals(RouteId.S06a, dockGrab.top.id)
        assertNotEquals(origPins, dockGrab.activeLayout.currentProfile().pins)

        val dockAfterBack1 = reducer.reduce(dockGrab, Action.Back).next
        assertEquals(RouteId.S02, dockAfterBack1.top.id)
        assertTrue(dockAfterBack1.tileEditMode)
        assertNull(dockAfterBack1.draftLayout)
        assertEquals(origPins, dockAfterBack1.layout.currentProfile().pins)

        val dockBack2 = reducer.reduce(dockAfterBack1, Action.Back)
        assertEquals(RouteId.S02, dockBack2.next.top.id)
        assertFalse(dockBack2.next.tileEditMode)
        assertTrue(dockBack2.effects.none { it is Effect.FinishActivity })

        // Library: Back cancels grab (keeps tileEditMode), second Back exits tileEditMode WITHOUT popping S04
        val libGrab = flow(start, Action.Move(Direction.DOWN), Action.LongSelect, Action.Select, Action.Move(Direction.RIGHT))
        assertEquals(RouteId.S06a, libGrab.top.id)

        val libAfterBack1 = reducer.reduce(libGrab, Action.Back).next
        assertEquals(RouteId.S04, libAfterBack1.top.id)
        assertTrue(libAfterBack1.tileEditMode)
        assertNull(libAfterBack1.draftLayout)

        val libAfterBack2 = reducer.reduce(libAfterBack1, Action.Back).next
        assertEquals(RouteId.S04, libAfterBack2.top.id)
        assertFalse("Second Back on S04 must exit tileEditMode before popping S04", libAfterBack2.tileEditMode)

        val libAfterBack3 = reducer.reduce(libAfterBack2, Action.Back).next
        assertEquals(RouteId.S02, libAfterBack3.top.id)
    }

    @Test
    fun saveFailedKeepsPriorCommittedMovesAndDraftForRetryOrCancel() {
        val start = baseState()
        val origPins = start.layout.currentProfile().pins

        // Commit first swap: pin0 <-> pin1
        val move1 = flow(start, Action.LongSelect, Action.Select, Action.Move(Direction.RIGHT))
        val commit1 = reducer.reduce(move1, Action.Select)
        val p1 = commit1.effects.filterIsInstance<Effect.Persist>().single()
        val afterMove1 = reducer.reduce(commit1.next, Action.Saved(p1.requestId, p1.next)).next
        assertEquals(origPins[0], afterMove1.layout.currentProfile().pins[1])
        assertEquals(origPins[1], afterMove1.layout.currentProfile().pins[0])
        val committedPins = afterMove1.layout.currentProfile().pins

        // Attempt second swap: move back left -> fail save
        val move2 = flow(afterMove1, Action.Select, Action.Move(Direction.LEFT))
        val commit2 = reducer.reduce(move2, Action.Select)
        val p2 = commit2.effects.filterIsInstance<Effect.Persist>().single()
        val failed = reducer.reduce(commit2.next, Action.SaveFailed(p2.requestId, Failure.OutOfSpace())).next

        // Prior committed layout stays intact; draft stays available for retry or cancel
        assertEquals(RouteId.S06a, failed.top.id)
        assertEquals(committedPins, failed.layout.currentProfile().pins)
        assertNotNull(failed.draftLayout)
        assertNull(failed.saveInFlightRequestId)
        assertEquals(origPins[0], failed.draftLayout!!.currentProfile().pins[0])

        // Retry OK succeeds
        val retry = reducer.reduce(failed, Action.Select)
        val pRetry = retry.effects.filterIsInstance<Effect.Persist>().single()
        val savedRetry = reducer.reduce(retry.next, Action.Saved(pRetry.requestId, pRetry.next)).next
        assertEquals(RouteId.S02, savedRetry.top.id)
        assertEquals(origPins[0], savedRetry.layout.currentProfile().pins[0])
    }

    @Test
    fun disappearedPackageCancelsS06aGrabInBothDockAndLibrary() {
        val start = baseState()
        val netflix = start.layout.currentProfile().pins[0]!!

        // Dock grab -> Netflix disappears from CatalogReady -> S06a canceled cleanly
        val dockGrab = flow(start, Action.LongSelect, Action.Select)
        assertEquals(RouteId.S06a, dockGrab.top.id)
        assertEquals(netflix, dockGrab.reorderItemId)

        val withoutNetflix = start.items.filterNot { it.id == netflix }
        val dockAfterRemove = reducer.reduce(dockGrab, Action.CatalogReady(withoutNetflix)).next
        assertEquals(RouteId.S02, dockAfterRemove.top.id)
        assertNull(dockAfterRemove.draftLayout)
        assertNull(dockAfterRemove.reorderItemId)
        assertNull(dockAfterRemove.reorderOrigin)
        assertTrue(dockAfterRemove.tileEditMode)

        // Library grab -> lib0 disappears from CatalogReady -> S06a canceled cleanly
        val lib0 = start.libraryGridItems(reducer.libraryItems(start))[0].id
        val libGrab = flow(start, Action.Move(Direction.DOWN), Action.LongSelect, Action.Select)
        assertEquals(RouteId.S06a, libGrab.top.id)
        assertEquals(lib0, libGrab.reorderItemId)

        val withoutLib0 = start.items.filterNot { it.id == lib0 }
        val libAfterRemove = reducer.reduce(libGrab, Action.CatalogReady(withoutLib0)).next
        assertEquals(RouteId.S04, libAfterRemove.top.id)
        assertNull(libAfterRemove.draftLayout)
        assertNull(libAfterRemove.reorderItemId)
        assertTrue(libAfterRemove.tileEditMode)
    }

    @Test
    fun actionsButtonOpensS05FromBothDockAndLibraryAndBackReturnsToTile() {
        val start = baseState()

        // Dock: enter tileEditMode -> RIGHT (pin1) -> UP (TILE_EDIT_ACTIONS) -> OK -> S05 -> Back -> pin1
        val dockEdit = flow(start.copy(tileEditMode = true), Action.Move(Direction.RIGHT))
        val dockActions = reducer.reduce(dockEdit, Action.Move(Direction.UP)).next
        assertEquals(FocusGraph.TILE_EDIT_ACTIONS, dockActions.top.focus.node)
        val dockMenu = reducer.reduce(dockActions, Action.Select).next
        assertEquals(RouteId.S05, dockMenu.top.id)
        assertTrue(dockMenu.top.argument.orEmpty().endsWith("|1"))
        val dockReturn = reducer.reduce(dockMenu, Action.Back).next
        assertEquals(RouteId.S02, dockReturn.top.id)
        assertEquals("pin1", dockReturn.top.focus.node)
        assertTrue(dockReturn.tileEditMode)

        // Back from dock TILE_EDIT_ACTIONS returns focus to tile AND exits tileEditMode
        val exitFromDockActions = reducer.reduce(dockActions, Action.Back).next
        assertEquals(RouteId.S02, exitFromDockActions.top.id)
        assertEquals("pin1", exitFromDockActions.top.focus.node)
        assertFalse(exitFromDockActions.tileEditMode)

        // Library row 0: tileEditMode -> RIGHT (cell1) -> UP (TILE_EDIT_ACTIONS) -> OK -> S05 -> Back -> cell1
        val libEdit = flow(start.copy(tileEditMode = true), Action.Move(Direction.DOWN), Action.Move(Direction.RIGHT))
        val libActions = reducer.reduce(libEdit, Action.Move(Direction.UP)).next
        assertEquals(FocusGraph.TILE_EDIT_ACTIONS, libActions.top.focus.node)
        val libMenu = reducer.reduce(libActions, Action.Select).next
        assertEquals(RouteId.S05, libMenu.top.id)
        assertTrue(libMenu.top.argument.orEmpty().endsWith("|1"))
        val libReturn = reducer.reduce(libMenu, Action.Back).next
        assertEquals(RouteId.S04, libReturn.top.id)
        assertEquals("cell1", libReturn.top.focus.node)
        assertTrue(libReturn.tileEditMode)

        // Back from library TILE_EDIT_ACTIONS restores cell1 AND exits tileEditMode
        val exitFromLibActions = reducer.reduce(libActions, Action.Back).next
        assertEquals(RouteId.S04, exitFromLibActions.top.id)
        assertEquals("cell1", exitFromLibActions.top.focus.node)
        assertFalse(exitFromLibActions.tileEditMode)
    }

    @Test
    fun launchFailedRestoresPendingOriginFocus() {
        val start = baseState()
        val launchT = reducer.reduce(start, Action.Select)
        val reqId = launchT.next.pending!!
        val origFocus = launchT.next.pendingOrigin!!
        // Simulate focus drifting while launch was pending
        val drifted = launchT.next.copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin3", start.layout.currentProfile().pins[3])))
        )
        val failed = reducer.reduce(drifted, Action.LaunchFailed(reqId, Failure.MissingApp("com.netflix.ninja"))).next
        assertNull(failed.pending)
        assertNull(failed.pendingOrigin)
        assertEquals(origFocus, failed.top.focus)
    }
}
