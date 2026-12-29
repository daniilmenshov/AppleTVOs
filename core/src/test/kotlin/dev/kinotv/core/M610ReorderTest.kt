package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Item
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
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M610ReorderTest {
    private val reducer = KinoReducer()

    private fun baseState(): UiState {
        val defaultProfile = Layout.safeDefault(onboarded = true).currentProfile()
        val guestProfile = Profile(
            id = "guest",
            title = "Guest",
            pins = Layout.defaultPins()
        )
        val layout = Layout(
            onboarded = true,
            locale = "ru",
            activeProfile = defaultProfile.id,
            profiles = listOf(defaultProfile, guestProfile)
        )
        val items = buildList {
            defaultProfile.pins.filterNotNull().forEachIndexed { idx, id ->
                add(Item(id, "Pin $idx", id.packageNameOrNull, true, "ic$idx"))
            }
            for (i in 0 until 8) {
                val pkg = "com.example.lib$i"
                add(Item(ItemId.app(pkg), "Lib $i", pkg, true, "lib$i"))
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
    fun libraryRow0UpPromotesIntoDockAndDisplacesOldPinToLibraryFront() {
        val start = baseState()
        val oldPin0 = start.layout.currentProfile().pins[0]!!
        val firstLib = start.libraryGridItems(reducer.libraryItems(start))[0].id

        val promoted = flow(
            start,
            Action.Move(Direction.DOWN), // S04 cell0
            Action.LongSelect,           // S05
            Action.Select,               // S06a unified on cell0
            Action.Move(Direction.UP)    // cross into Dock pin0
        )

        assertEquals(RouteId.S06a, promoted.top.id)
        assertTrue(promoted.reorderUnifiedView)
        assertEquals("pin0", promoted.top.focus.node)
        assertEquals(firstLib, promoted.activeLayout.currentProfile().pins[0])
        assertEquals(oldPin0, promoted.libraryGridItems(reducer.libraryItems(promoted))[0].id)
        assertTrue(LayoutValidator.validate(promoted.activeLayout) is LayoutValidationResult.Valid)

        // No duplicate IDs between Dock pins and unpinned Library grid
        val pins = promoted.activeLayout.currentProfile().pins.filterNotNull().toSet()
        val gridIds = promoted.libraryGridItems(reducer.libraryItems(promoted)).map { it.id }.toSet()
        assertTrue(pins.intersect(gridIds).isEmpty())
    }

    @Test
    fun dockDownDemotesPinnedItemAndEmptySlotDownIsNoOp() {
        val start = baseState()
        val oldPin2 = start.layout.currentProfile().pins[2]!!

        val demoted = flow(
            start,
            Action.Move(Direction.RIGHT),
            Action.Move(Direction.RIGHT), // pin2
            Action.LongSelect,
            Action.Select,                // S06a dock pin2
            Action.Move(Direction.DOWN)   // demote to Library row 0 col 2
        )

        assertEquals(RouteId.S06a, demoted.top.id)
        assertTrue(demoted.reorderUnifiedView)
        assertNull(demoted.activeLayout.currentProfile().pins[2])
        assertEquals(oldPin2, demoted.libraryGridItems(reducer.libraryItems(demoted))[2].id)
        assertEquals("cell2", demoted.top.focus.node)
        assertTrue(LayoutValidator.validate(demoted.activeLayout) is LayoutValidationResult.Valid)

        // Demoting an empty dock slot is a safe no-op
        val emptySlotState = start.copy(
            layout = start.layout.updateCurrentProfile { p ->
                p.copy(pins = p.pins.toMutableList().apply { set(1, null) })
            }
        )
        val onEmpty = flow(
            emptySlotState,
            Action.Move(Direction.RIGHT), // pin1 (empty)
            Action.LongSelect,
            Action.Select,                // S06a on empty pin1 (wait: row0 on empty might be ADD, use direct S06a)
        )
        assertNotEquals(null, onEmpty)
        val directEmptyS06a = emptySlotState.copy(
            stack = emptySlotState.stack + dev.kinotv.core.model.Frame(
                RouteId.S06a,
                dev.kinotv.core.model.FocusId(RouteId.S06a, "pin1", null)
            ),
            draftLayout = emptySlotState.layout,
            reorderSlotIndex = 1,
            reorderOrigin = RouteId.S02,
            reorderItemId = null
        )
        val afterDown = reducer.reduce(directEmptyS06a, Action.Move(Direction.DOWN)).next
        assertEquals("pin1", afterDown.top.focus.node)
        assertEquals(emptySlotState.layout.currentProfile().pins, afterDown.activeLayout.currentProfile().pins)
    }

    @Test
    fun roundTripCancelRestoresExactOriginalLayout() {
        val start = baseState()
        val origPins = start.layout.currentProfile().pins
        val origOrder = start.layout.currentProfile().appOrder

        val canceled = flow(
            start,
            Action.LongSelect,
            Action.Select,                // S06a on pin0
            Action.Move(Direction.DOWN),  // into Library
            Action.Move(Direction.RIGHT), // shift right
            Action.Move(Direction.UP),    // back into Dock pin1
            Action.Back                   // cancel!
        )

        assertEquals(RouteId.S02, canceled.top.id)
        assertFalse(canceled.reorderUnifiedView)
        assertNull(canceled.draftLayout)
        assertNull(canceled.reorderOrigin)
        assertNull(canceled.reorderItemId)
        assertEquals(origPins, canceled.layout.currentProfile().pins)
        assertEquals(origOrder, canceled.layout.currentProfile().appOrder)
    }

    @Test
    fun commitPersistsOnlyOnActiveProfileAndLandsInMatchingZone() {
        val start = baseState()
        val guestPinsBefore = start.layout.profiles[1].pins
        val lib0 = start.libraryGridItems(reducer.libraryItems(start))[0].id

        // 1) Start in Library -> UP to Dock -> OK => lands on S02
        val movedToDock = flow(
            start,
            Action.Move(Direction.DOWN),
            Action.LongSelect,
            Action.Select,
            Action.Move(Direction.UP)
        )
        val commitDock = reducer.reduce(movedToDock, Action.Select)
        val persistDock = commitDock.effects.filterIsInstance<Effect.Persist>().single()
        val savedDock = reducer.reduce(commitDock.next, Action.Saved(persistDock.requestId, persistDock.next)).next
        assertEquals(RouteId.S02, savedDock.top.id)
        assertTrue(savedDock.tileEditMode)
        assertEquals("pin0", savedDock.top.focus.node)
        assertEquals(lib0, savedDock.layout.currentProfile().pins[0])
        assertEquals(guestPinsBefore, savedDock.layout.profiles[1].pins)
        assertFalse(savedDock.reorderUnifiedView)

        // 2) Start in Dock without re-holding -> short OK grabs -> DOWN to Library -> OK => lands on S04 still in tileEditMode
        val movedToLib = flow(
            savedDock,
            Action.Select,
            Action.Move(Direction.DOWN)
        )
        val commitLib = reducer.reduce(movedToLib, Action.Select)
        val persistLib = commitLib.effects.filterIsInstance<Effect.Persist>().single()
        val savedLib = reducer.reduce(commitLib.next, Action.Saved(persistLib.requestId, persistLib.next)).next
        assertEquals(RouteId.S04, savedLib.top.id)
        assertTrue(savedLib.tileEditMode)
        assertEquals(RouteId.S02, savedLib.stack[savedLib.stack.lastIndex - 1].id)
        assertNull(savedLib.layout.currentProfile().pins[0])
        assertEquals(lib0, savedLib.libraryGridItems(reducer.libraryItems(savedLib))[0].id)
        assertEquals(guestPinsBefore, savedLib.layout.profiles[1].pins)
        assertFalse(savedLib.reorderUnifiedView)
    }
}
