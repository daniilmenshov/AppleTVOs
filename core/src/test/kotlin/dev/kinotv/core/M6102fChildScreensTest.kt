package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.KeyboardLayout
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.SearchMode
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KeyboardMaps
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M6102fChildScreensTest {
    private val red = KinoReducer()

    private fun items(count: Int = 12): List<Item> =
        (0 until count).map { i ->
            val pkg = "com.example.app$i"
            Item(ItemId.app(pkg), "App $i", pkg, true, "app$i", ItemCategory.APP, "blue")
        }

    private fun baseState(): UiState {
        val list = items(12)
        val pins = listOf(list[0].id, list[1].id, list[2].id, list[3].id, list[4].id, ItemId.LOCAL_SETTINGS)
        val layout = Layout.safeDefault("ru", onboarded = true).copy(
            profiles = listOf(Profile(id = "home", title = "Даниил Меньшов", pins = pins, avatar = "memoji:0")),
            activeProfile = "home"
        )
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = list + Item(ItemId.LOCAL_SETTINGS, "Настройки", null, true, "local:settings", ItemCategory.LOCAL, "gray")
        )
    }

    @Test
    fun longOkOpensS05DirectlyAndMoveStartsReorderWithEditMode() {
        val start = baseState()
        val menu = red.reduce(start, Action.LongSelect).next
        assertEquals(RouteId.S05, menu.top.id)
        assertEquals("row0", menu.top.focus.node)
        assertFalse(menu.tileEditMode)

        // HIDE opens S25b confirmation
        val onHide = red.reduce(red.reduce(menu, Action.Move(Direction.DOWN)).next, Action.Move(Direction.DOWN)).next
        assertEquals("row2", onHide.top.focus.node)
        val confirm = red.reduce(onHide, Action.Select).next
        assertEquals(RouteId.S25b, confirm.top.id)

        // MOVE grabs item in S06a and enables tileEditMode
        val grab = red.reduce(menu, Action.Select).next
        assertEquals(RouteId.S06a, grab.top.id)
        assertTrue(grab.tileEditMode)
        assertEquals(start.layout.currentProfile().pins[0], grab.reorderItemId)

        // Library Long-OK also opens S05 directly
        val lib = red.reduce(start, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, lib.top.id)
        val libMenu = red.reduce(lib, Action.LongSelect).next
        assertEquals(RouteId.S05, libMenu.top.id)
    }

    @Test
    fun folder3x3KeepsNineItemsWithoutScrollingAndScrollsOnTenth() {
        val list = items(11)
        val folder = Folder(id = "f1", title = "Медиа", items = list.take(10).map { it.id })
        val layout = Layout.safeDefault("ru", onboarded = true).copy(
            profiles = listOf(Profile(id = "home", title = "Даниил", pins = listOf(folder.itemId, null, null, null, null, ItemId.LOCAL_SETTINGS), folders = listOf(folder))),
            activeProfile = "home"
        )
        var s = UiState.initial(layout).copy(
            catalogLoaded = true,
            items = list,
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S06b, FocusId(RouteId.S06b, "tile0"), firstRow = 0, argument = "f1")
            )
        )
        // UP from top row focuses top oval name pill ("actions")
        val onPill = red.reduce(s, Action.Move(Direction.UP)).next
        assertEquals("actions", onPill.top.focus.node)
        val backDown = red.reduce(onPill, Action.Move(Direction.DOWN)).next
        assertEquals("tile0", backDown.top.focus.node)

        // Move DOWN to row 2 (tile6, 7th item) -> firstRow MUST stay 0 because 3x3 shows 9 tiles!
        s = red.reduce(red.reduce(s, Action.Move(Direction.DOWN)).next, Action.Move(Direction.DOWN)).next
        assertEquals("tile6", s.top.focus.node)
        assertEquals(0, s.top.firstRow)

        // Move DOWN to row 3 (tile9, 10th item) -> firstRow scrolls to 1
        s = red.reduce(s, Action.Move(Direction.DOWN)).next
        assertEquals("tile9", s.top.focus.node)
        assertEquals(1, s.top.firstRow)
    }

    @Test
    fun keyboardSupportsSixColumnRuDeNumSegmentsAutoCapitalizationAndClear() {
        assertEquals(6, KeyboardMaps.COLUMNS)
        assertEquals(33, KeyboardMaps.RU_KEYS.size)
        assertEquals(30, KeyboardMaps.DE_KEYS.size)
        assertEquals(24, KeyboardMaps.NUM_KEYS.size)

        var s = baseState().copy(
            searchMode = SearchMode.NEW_PROFILE,
            searchQuery = "",
            searchKeyboard = KeyboardLayout.RU,
            stack = listOf(Frame(RouteId.S08, FocusId(RouteId.S08, "key0")))
        )
        // First typed letter auto-capitalizes, second stays lowercase
        s = red.reduce(s, Action.Select).next
        assertEquals("А", s.searchQuery)
        s = red.reduce(s, Action.Move(Direction.RIGHT)).next // key1 = "б"
        s = red.reduce(s, Action.Select).next
        assertEquals("Аб", s.searchQuery)

        // UP from row 0 moves to segment tabs -> select DE and NUM
        s = red.reduce(s, Action.Move(Direction.UP)).next
        assertEquals("seg0", s.top.focus.node)
        s = red.reduce(s, Action.Move(Direction.RIGHT)).next
        assertEquals("seg1", s.top.focus.node)
        s = red.reduce(s, Action.Select).next
        assertEquals(KeyboardLayout.DE, s.searchKeyboard)
        s = red.reduce(s, Action.Move(Direction.RIGHT)).next
        assertEquals("seg2", s.top.focus.node)
        s = red.reduce(s, Action.Select).next
        assertEquals(KeyboardLayout.NUM, s.searchKeyboard)

        // RIGHT from seg2 jumps directly to Continue pill (func3)
        s = red.reduce(s, Action.Move(Direction.RIGHT)).next
        assertEquals("func3", s.top.focus.node)

        // Clear button resets query
        val onClear = s.copy(stack = listOf(Frame(RouteId.S08, FocusId(RouteId.S08, FocusGraph.KEY_CLEAR))))
        val cleared = red.reduce(onClear, Action.Select).next
        assertEquals("", cleared.searchQuery)
    }

    @Test
    fun stepByStepProfileCreationSupportsBackAndFinalizesWithChosenAvatar() {
        val start = baseState().copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S10, FocusId(RouteId.S10, FocusGraph.PROFILE_ADD))
            )
        )
        // S10 "+" -> S08 NEW_PROFILE
        var s = red.reduce(start, Action.Select).next
        assertEquals(RouteId.S08, s.top.id)
        assertEquals(SearchMode.NEW_PROFILE, s.searchMode)

        // Type name "Алексей" -> Continue (func3) -> advances to S10b Step 2 (NOT persisted yet!)
        s = s.copy(
            searchQuery = "Алексей",
            stack = s.stack.dropLast(1) + Frame(RouteId.S08, FocusId(RouteId.S08, "func3"))
        )
        val step2T = red.reduce(s, Action.Select)
        val step2 = step2T.next
        assertEquals(RouteId.S10b, step2.top.id)
        assertEquals("new:Алексей", step2.top.argument)
        assertEquals("Алексей", step2.pendingProfileName)
        assertNotNull(step2.pendingProfileId)
        assertTrue(step2T.effects.none { it is Effect.Persist })
        assertEquals(1, step2.layout.profiles.size)

        // Back from S10b returns to S08 preserving typed name
        val backToName = red.reduce(step2, Action.Back).next
        assertEquals(RouteId.S08, backToName.top.id)
        assertEquals("Алексей", backToName.searchQuery)
        assertNull(backToName.pendingProfileName)
        assertNull(backToName.pendingProfileId)

        // Continue again -> navigate to Row 2 monogram cell12 (initials:2) -> creates profile & lands on S02
        var again = red.reduce(backToName, Action.Select).next
        again = red.reduce(again, Action.Move(Direction.DOWN)).next // Row 1
        again = red.reduce(again, Action.Move(Direction.DOWN)).next // Row 2 (firstRow=1)
        assertEquals(1, again.top.firstRow)
        again = red.reduce(again, Action.Move(Direction.RIGHT)).next // cell11
        again = red.reduce(again, Action.Move(Direction.RIGHT)).next // cell12
        assertEquals("cell12", again.top.focus.node)

        val finishT = red.reduce(again, Action.Select)
        val persist = finishT.effects.filterIsInstance<Effect.Persist>().single()
        val done = red.reduce(finishT.next, Action.Saved(persist.requestId, persist.next)).next
        assertEquals(RouteId.S02, done.top.id)
        assertNull(done.pendingProfileName)
        assertEquals(2, done.layout.profiles.size)
        val created = done.layout.currentProfile()
        assertEquals("Алексей", created.title)
        assertEquals("initials:2", created.avatar)
    }
}
