package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ControlTab
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M6103SettingsAndQuickActionsTest {
    private val red = KinoReducer()

    private fun baseState(): UiState = UiState.initial(
        Layout.safeDefault("ru", onboarded = true),
        Capabilities(isDebugBuild = true, receiverIpcAvailable = true)
    ).copy(
        isResumed = true,
        isVisible = true,
        catalogLoaded = true
    )

    @Test
    fun s11ScrollsAcrossThirteenRowsAndOpensQuickActionSubpages() {
        var s = baseState().copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S11, FocusId(RouteId.S11, "row0"))))
        repeat(12) { s = red.reduce(s, Action.Move(Direction.DOWN)).next }
        assertEquals("row12", s.top.focus.node)
        assertEquals(12, s.settingsDetailRow)
        assertEquals(5, s.top.firstRow)

        // Row 12 (AirPlay) -> enter subpage emits RefreshReceiver, value0 opens S14, value1 refreshes
        val rxEnter = red.reduce(s, Action.Select)
        assertEquals("value0", rxEnter.next.top.focus.node)
        assertTrue(rxEnter.effects.contains(Effect.RefreshReceiver))
        assertEquals(RouteId.S14, red.reduce(rxEnter.next, Action.Select).next.top.id)
        val rxRefresh = red.reduce(red.reduce(rxEnter.next, Action.Move(Direction.DOWN)).next, Action.Select)
        assertTrue(rxRefresh.effects.contains(Effect.RefreshReceiver))

        // Back from subpage returns to row12 WITHOUT popping S11; second Back pops S11 to S02
        val backToRoot = red.reduce(rxEnter.next, Action.Back).next
        assertEquals(RouteId.S11, backToRoot.top.id)
        assertEquals("row12", backToRoot.top.focus.node)
        val popped = red.reduce(backToRoot, Action.Back).next
        assertEquals(RouteId.S02, popped.top.id)

        // Row 11 (Bluetooth) -> value0 emits OpenBluetoothSettings
        val btRow = red.reduce(backToRoot, Action.Move(Direction.UP)).next
        assertEquals("row11", btRow.top.focus.node)
        val btSub = red.reduce(btRow, Action.Select).next
        assertEquals("value0", btSub.top.focus.node)
        assertTrue(red.reduce(btSub, Action.Select).effects.contains(Effect.OpenBluetoothSettings))

        // Row 10 (Network & Wi-Fi) -> enter emits RefreshNetworkStatus, value0 refreshes, value1 opens Fire OS
        val wifiRow = red.reduce(btRow, Action.Move(Direction.UP)).next
        assertEquals("row10", wifiRow.top.focus.node)
        val wifiEnter = red.reduce(wifiRow, Action.Select)
        assertEquals("value0", wifiEnter.next.top.focus.node)
        assertTrue(wifiEnter.effects.contains(Effect.RefreshNetworkStatus))
        assertTrue(red.reduce(wifiEnter.next, Action.Select).effects.contains(Effect.RefreshNetworkStatus))
        val wifiOpen = red.reduce(red.reduce(wifiEnter.next, Action.Move(Direction.DOWN)).next, Action.Select)
        assertTrue(wifiOpen.effects.contains(Effect.OpenWifiSettings))

        // Row 1 (Wallpapers & Screensaver) -> value4 starts S19 screensaver
        val wpSub = baseState().copy(
            settingsDetailRow = 1,
            stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "value4")))
        )
        assertEquals(RouteId.S19, red.reduce(wpSub, Action.Select).next.top.id)
    }

    @Test
    fun s09LongOkOpensDetailedSubpagesWhileShortOkKeepsQuickActions() {
        val base = baseState()
        val s09At = { node: String ->
            base.copy(
                s09Tab = ControlTab.CONTROLS,
                stack = listOf(
                    Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                    Frame(RouteId.S09, FocusId(RouteId.S09, node), argument = "root:controls")
                )
            )
        }

        // Wi-Fi: short OK -> OpenWifiSettings; long OK -> S11 row10 subpage + RefreshNetworkStatus
        assertTrue(red.reduce(s09At(FocusGraph.S09_WIFI), Action.Select).effects.contains(Effect.OpenWifiSettings))
        val wifiLong = red.reduce(s09At(FocusGraph.S09_WIFI), Action.LongSelect)
        assertEquals(RouteId.S11, wifiLong.next.top.id)
        assertEquals(10, wifiLong.next.settingsDetailRow)
        assertEquals("value0", wifiLong.next.top.focus.node)
        assertTrue(wifiLong.effects.contains(Effect.RefreshNetworkStatus))

        // Bluetooth: short OK -> OpenBluetoothSettings; long OK -> S11 row11 subpage
        assertTrue(red.reduce(s09At(FocusGraph.S09_BLUETOOTH), Action.Select).effects.contains(Effect.OpenBluetoothSettings))
        val btLong = red.reduce(s09At(FocusGraph.S09_BLUETOOTH), Action.LongSelect).next
        assertEquals(RouteId.S11, btLong.top.id)
        assertEquals(11, btLong.settingsDetailRow)
        assertEquals("value0", btLong.top.focus.node)

        // AirPlay: short OK -> S14; long OK -> S11 row12 subpage + RefreshReceiver
        assertEquals(RouteId.S14, red.reduce(s09At(FocusGraph.S09_RECEIVER), Action.Select).next.top.id)
        val rxLong = red.reduce(s09At(FocusGraph.S09_RECEIVER), Action.LongSelect)
        assertEquals(RouteId.S11, rxLong.next.top.id)
        assertEquals(12, rxLong.next.settingsDetailRow)
        assertEquals("value0", rxLong.next.top.focus.node)
        assertTrue(rxLong.effects.contains(Effect.RefreshReceiver))

        // Saver: short OK -> S19; long OK -> S11 row1 subpage
        assertEquals(RouteId.S19, red.reduce(s09At(FocusGraph.S09_SAVER), Action.Select).next.top.id)
        val saverLong = red.reduce(s09At(FocusGraph.S09_SAVER), Action.LongSelect).next
        assertEquals(RouteId.S11, saverLong.top.id)
        assertEquals(1, saverLong.settingsDetailRow)
        assertEquals("value0", saverLong.top.focus.node)
    }
}
