package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.GridMath
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M6102eScrollAndFontTest {
    private val red = KinoReducer()

    private fun itemsCount(n: Int): List<Item> = (0 until n).map { i ->
        Item(
            id = ItemId.app("com.example.app$i"),
            name = "App $i",
            packageName = "com.example.app$i",
            available = true,
            iconKey = "app$i",
            category = ItemCategory.APP,
            styleKey = "blue"
        )
    }

    private fun baseState(unpinnedCount: Int = 24): UiState {
        val layout = Layout.safeDefault("ru", onboarded = true)
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = itemsCount(unpinnedCount)
        )
    }

    @Test
    fun libraryFirstRowForFocusScrollsRowByRowAndClamps() {
        // 1 row (5 items, 6 cols)
        assertEquals(0, GridMath.libraryFirstRowForFocus(0, 5, 6))
        assertEquals(0, GridMath.libraryFirstRowForFocus(4, 5, 6))

        // 2 rows (10 items, 6 cols) -> maxFirst = 0
        assertEquals(0, GridMath.libraryFirstRowForFocus(0, 10, 6))
        assertEquals(0, GridMath.libraryFirstRowForFocus(7, 10, 6))

        // 3 rows (18 items, 6 cols) -> maxFirst = 1
        assertEquals(0, GridMath.libraryFirstRowForFocus(2, 18, 6))
        assertEquals(1, GridMath.libraryFirstRowForFocus(6, 18, 6))
        assertEquals(1, GridMath.libraryFirstRowForFocus(15, 18, 6))

        // 4 rows (24 items, 6 cols) -> maxFirst = 2
        assertEquals(0, GridMath.libraryFirstRowForFocus(0, 24, 6))
        assertEquals(1, GridMath.libraryFirstRowForFocus(6, 24, 6))
        assertEquals(2, GridMath.libraryFirstRowForFocus(12, 24, 6))
        assertEquals(2, GridMath.libraryFirstRowForFocus(18, 24, 6))

        // 5 rows (30 items, 6 cols) -> maxFirst = 3
        assertEquals(0, GridMath.libraryFirstRowForFocus(0, 30, 6))
        assertEquals(1, GridMath.libraryFirstRowForFocus(6, 30, 6))
        assertEquals(2, GridMath.libraryFirstRowForFocus(12, 30, 6))
        assertEquals(3, GridMath.libraryFirstRowForFocus(18, 30, 6))
        assertEquals(3, GridMath.libraryFirstRowForFocus(29, 30, 6))
    }

    @Test
    fun reducerScrollsLibraryRowByRowAndReturnsToDock() {
        var st = baseState(unpinnedCount = 24)
        // Enter Library from pin0 -> row 0, firstRow = 0
        st = red.reduce(st, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, st.top.id)
        assertEquals(0, st.top.firstRow)

        // Move DOWN to row 1 -> firstRow = 1
        st = red.reduce(st, Action.Move(Direction.DOWN)).next
        assertEquals("cell6", st.top.focus.node)
        assertEquals(1, st.top.firstRow)

        // Move DOWN to row 2 -> firstRow = 2
        st = red.reduce(st, Action.Move(Direction.DOWN)).next
        assertEquals("cell12", st.top.focus.node)
        assertEquals(2, st.top.firstRow)

        // Move DOWN to row 3 -> clamped at maxFirst = 2
        st = red.reduce(st, Action.Move(Direction.DOWN)).next
        assertEquals("cell18", st.top.focus.node)
        assertEquals(2, st.top.firstRow)

        // Move UP to row 2 -> firstRow = 2
        st = red.reduce(st, Action.Move(Direction.UP)).next
        assertEquals("cell12", st.top.focus.node)
        assertEquals(2, st.top.firstRow)

        // Move UP to row 1 -> firstRow = 1
        st = red.reduce(st, Action.Move(Direction.UP)).next
        assertEquals("cell6", st.top.focus.node)
        assertEquals(1, st.top.firstRow)

        // Move UP to row 0 -> firstRow = 0
        st = red.reduce(st, Action.Move(Direction.UP)).next
        assertEquals("cell0", st.top.focus.node)
        assertEquals(0, st.top.firstRow)

        // Move UP from row 0 -> back to Dock S02
        st = red.reduce(st, Action.Move(Direction.UP)).next
        assertEquals(RouteId.S02, st.top.id)
    }

    @Test
    fun s11Row9ExposesFontEffectsAndHandlesCustomFontActions() {
        var st = baseState().copy(stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "row0"))))
        repeat(9) {
            st = red.reduce(st, Action.Move(Direction.DOWN)).next
        }
        assertEquals("row9", st.top.focus.node)
        assertEquals(9, st.settingsDetailRow)
        assertEquals(2, st.top.firstRow)

        val enterDetail = red.reduce(st, Action.Select).next
        assertEquals("value0", enterDetail.top.focus.node)

        val resetTr = red.reduce(enterDetail, Action.Select)
        assertTrue(resetTr.effects.contains(Effect.ResetCustomFont))

        val down1 = red.reduce(enterDetail, Action.Move(Direction.DOWN)).next
        val folderTr = red.reduce(down1, Action.Select)
        assertTrue(folderTr.effects.contains(Effect.ImportCustomFontFromFolder))

        val down2 = red.reduce(down1, Action.Move(Direction.DOWN)).next
        val fileTr = red.reduce(down2, Action.Select)
        assertTrue(fileTr.effects.contains(Effect.PickCustomFontFile))

        val applied = red.reduce(st, Action.CustomFontChanged("SF Pro", showToast = true))
        assertEquals("SF Pro", applied.next.customFontName)
        assertEquals("font_updated", applied.next.toast?.key)

        val cleared = red.reduce(applied.next, Action.CustomFontChanged(null, showToast = true))
        assertNull(cleared.next.customFontName)
        assertEquals("font_reset", cleared.next.toast?.key)

        val missing = red.reduce(st, Action.CustomFontNotFound)
        assertEquals("font_not_found", missing.next.toast?.key)
    }
}
