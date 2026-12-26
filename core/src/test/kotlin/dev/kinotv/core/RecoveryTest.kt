package dev.kinotv.core

import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryTest {
    private val reducer = KinoReducer()

    @Test
    fun t29_twoStartupFailuresWithin60SecondsOpenSafeModeS25() {
        val base = UiState.initial(Layout.safeDefault(onboarded = true))
        val first = reducer.reduce(base, Action.StartupFailure(10_000L, "crash_1")).next
        assertFalse(first.safeMode)
        assertEquals(RouteId.S02, first.top.id)

        val second = reducer.reduce(first, Action.StartupFailure(50_000L, "crash_2")).next
        assertTrue(second.safeMode)
        assertEquals(RouteId.S25, second.top.id)
        assertEquals("row0", second.top.focus.node)
    }

    @Test
    fun startupFailuresOutsideWindowDoNotTripSafeMode() {
        val base = UiState.initial(Layout.safeDefault(onboarded = true))
        val first = reducer.reduce(base, Action.StartupFailure(10_000L, "crash_1")).next
        val second = reducer.reduce(first, Action.StartupFailure(90_000L, "crash_2")).next
        assertFalse(second.safeMode)
    }

    @Test
    fun s25RetryRunsOnlyOnceAndProjectivyOpensS25bWithCancelFocus() {
        val base = UiState.initial(Layout.safeDefault(onboarded = true))
        val s25 = reducer.reduce(base, Action.StartupFailure(1_000L, "e1")).next.let {
            reducer.reduce(it, Action.StartupFailure(2_000L, "e2")).next
        }
        val r1 = reducer.reduce(s25, Action.Select)
        assertTrue(r1.next.retryUsed)
        assertTrue(r1.effects.any { it is Effect.LoadState })

        val r2 = reducer.reduce(r1.next, Action.Select)
        assertTrue(r2.effects.none { it is Effect.LoadState })

        // Move to row1 (Open Projectivy) -> opens S25b with focus on cancel
        val moved = reducer.reduce(s25, Action.Move(dev.kinotv.core.state.Direction.DOWN)).next
        val confirm = reducer.reduce(moved, Action.Select).next
        assertEquals(RouteId.S25b, confirm.top.id)
        assertEquals("cancel", confirm.top.focus.node)
    }
}
