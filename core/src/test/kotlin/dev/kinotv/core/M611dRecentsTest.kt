package dev.kinotv.core

import dev.kinotv.core.model.*
import dev.kinotv.core.state.*
import org.junit.Assert.*
import org.junit.Test

class M611dRecentsTest {
    private val reducer = KinoReducer()
    private val a = ItemId.app("com.example.a")
    private val b = ItemId.app("com.example.b")
    private val c = ItemId.app("com.example.c")
    private fun item(id: ItemId) = Item(id, id.raw, id.packageNameOrNull, true, "app")
    private fun state(): UiState {
        val layout = Layout.safeDefault(onboarded = true).updateCurrentProfile { it.copy(recent = listOf(a, b, c)) }
        return UiState.initial(layout).copy(items = listOf(item(b), item(c)), stack = listOf(
            Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
            Frame(RouteId.S07, FocusId(RouteId.S07, "row0", b))))
    }

    @Test fun missingRecentUsesVisibleIndexForLaunchAndRemoval() {
        val initial = state()
        assertEquals(listOf(b, c), reducer.recentItems(initial).map { it.id })
        val selected = reducer.reduce(initial, Action.Select)
        assertEquals(RouteId.S07, selected.next.top.id)
        val launch = selected.effects.filterIsInstance<Effect.Launch>().single()
        assertEquals(b, launch.itemId)
        assertTrue(reducer.reduce(selected.next, Action.Select).effects.none { it is Effect.Launch })
        assertEquals(RouteId.S07, reducer.reduce(selected.next, Action.LaunchStarted(launch.requestId + 1)).next.top.id)
        val confirmed = reducer.reduce(selected.next, Action.LaunchStarted(launch.requestId)).next
        assertEquals(RouteId.S02, confirmed.top.id)
        val singleRoute = initial.copy(stack = listOf(initial.top))
        val singleLaunch = reducer.reduce(singleRoute, Action.Select).next
        assertEquals(RouteId.S02, reducer.reduce(singleLaunch, Action.LaunchStarted(singleLaunch.pending!!)).next.top.id)
        val removed = reducer.reduce(initial, Action.RemoveRecent(b)).next
        assertEquals(c, removed.top.focus.item)
        assertEquals("row0", removed.top.focus.node)
        assertTrue(removed.activeLayout.currentProfile().recent.contains(a))
        val focusedC = initial.copy(stack = initial.stack.dropLast(1) + Frame(RouteId.S07, FocusId(RouteId.S07, "row1", c)))
        val removedOther = reducer.reduce(focusedC, Action.RemoveRecent(b)).next
        assertEquals(c, removedOther.top.focus.item)
        assertEquals("row0", removedOther.top.focus.node)
    }

    @Test fun catalogChangesPreserveSelectedIdAndClampIfGone() {
        val initial = state().copy(stack = state().stack.dropLast(1) + Frame(RouteId.S07, FocusId(RouteId.S07, "row1", c)))
        val changed = reducer.reduce(initial, Action.CatalogReady(listOf(item(a), item(b), item(c)))).next
        assertEquals(c, changed.top.focus.item)
        assertEquals("row2", changed.top.focus.node)
        val gone = reducer.reduce(changed, Action.CatalogReady(listOf(item(b)))).next
        assertEquals(b, gone.top.focus.item)
        assertEquals("row0", gone.top.focus.node)
        assertEquals(listOf(a, b, c), gone.activeLayout.currentProfile().recent)
    }

    @Test fun failedOrTimedOutLaunchKeepsRecentsAndDropsLateResponses() {
        val selected = reducer.reduce(state(), Action.Select).next
        val requestId = selected.pending!!
        val failed = reducer.reduce(selected, Action.LaunchFailed(requestId, Failure.MissingApp("com.example.b"))).next
        assertEquals(RouteId.S07, failed.top.id)
        assertEquals(b, failed.top.focus.item)
        val back = reducer.reduce(selected, Action.Back).next
        assertEquals(RouteId.S02, back.top.id)
        assertEquals(RouteId.S02, reducer.reduce(back, Action.LaunchStarted(requestId)).next.top.id)
        val timedOut = reducer.reduce(selected, Action.LaunchTimeout(requestId)).next
        assertEquals(RouteId.S07, timedOut.top.id)
        assertEquals(b, timedOut.top.focus.item)
        assertEquals(timedOut, reducer.reduce(timedOut, Action.LaunchStarted(requestId)).next)
        assertEquals(timedOut, reducer.reduce(timedOut, Action.LaunchFailed(requestId, Failure.MissingApp("com.example.b"))).next)
    }

    @Test fun coverNotificationsUseExistingToastState() {
        val initial = state()
        val quiet = reducer.reduce(initial, Action.CoverStatusUpdated(3))
        assertNull(quiet.next.toast)
        val notified = reducer.reduce(quiet.next, Action.CoverStatusUpdated(4, "toast_covers_cleared"))
        assertEquals("toast_covers_cleared", notified.next.toast?.key)
        assertEquals(1, notified.effects.filterIsInstance<Effect.ShowToast>().size)
    }

    @Test fun receiverSettingsFailureWithoutPendingLaunchIsStillReported() {
        val result = reducer.reduce(state(), Action.LaunchFailed(-1L, Failure.ReceiverFailed()))
        assertEquals(Failure.ReceiverFailed().userMessageKey, result.next.toast?.key)
        assertTrue(result.effects.any { it is Effect.ShowToast })
    }
}
