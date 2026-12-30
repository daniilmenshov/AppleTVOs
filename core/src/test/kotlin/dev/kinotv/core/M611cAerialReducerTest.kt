package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M611cAerialReducerTest {

    private val red = KinoReducer()

    private fun baseState(): UiState {
        val layout = Layout.safeDefault("ru", onboarded = true)
        return UiState.initial(
            layout.copy(features = layout.features.copy(receiver = true)),
            Capabilities(canOpenSystemSettings = true, receiverIpcAvailable = true)
        ).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            receiverStatus = ReceiverSnapshot(
                state = ReceiverConnectionState.ADVERTISED,
                registered = true,
                installed = true
            )
        )
    }

    @Test
    fun s11Row1AerialActionsPreserveValue4AndCycleIdleTimerAndEmitEffects() {
        val sAt = { valueIdx: Int ->
            baseState().copy(
                settingsDetailRow = 1,
                stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, FocusGraph.valueNode(valueIdx))))
            )
        }

        // value4 preserves M6.10.3 start-screensaver behavior and emits wallpaper cycle for static fallback
        val startSaver = red.reduce(sAt(4), Action.Select)
        assertEquals(RouteId.S19, startSaver.next.top.id)
        assertTrue(startSaver.effects.any { it is Effect.StartWallpaperCycle })

        // value5 emits CycleAerialCategory
        val cycleCat = red.reduce(sAt(5), Action.Select)
        assertEquals(listOf(Effect.CycleAerialCategory), cycleCat.effects)

        // value6 cycles idleSeconds: 180 -> 300 -> 600 -> 0 -> 120 -> 180 and persists each step
        val expected = listOf(300, 600, 0, 120, 180)
        var cur = sAt(6)
        assertEquals(180, cur.activeLayout.appearance.idleSeconds)
        for (target in expected) {
            val t = red.reduce(cur, Action.Select)
            assertEquals(target, t.next.activeLayout.appearance.idleSeconds)
            assertTrue("Expected Effect.Persist for idleSeconds=$target", t.effects.any { it is Effect.Persist })
            cur = t.next
        }

        // value7 emits PickAerialVideoFile
        val pick = red.reduce(sAt(7), Action.Select)
        assertEquals(listOf(Effect.PickAerialVideoFile), pick.effects)
    }

    @Test
    fun incomingAirPlayStripsS19EvenWithoutSessionId() {
        val onS19 = baseState().copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S19, FocusId(RouteId.S19, "wake"))
            )
        )
        for (rxState in listOf(
            ReceiverConnectionState.PAIRING,
            ReceiverConnectionState.CONNECTING,
            ReceiverConnectionState.STREAMING
        )) {
            val snap = ReceiverSnapshot(
                state = rxState,
                sessionId = null,
                registered = true,
                installed = true,
                sequence = 10L
            )
            val next = red.reduce(onS19, Action.ReceiverChanged(snap)).next
            assertFalse(
                "S19 must be stripped immediately on AirPlay $rxState even with null sessionId",
                next.stack.any { it.id == RouteId.S19 }
            )
            assertNotEquals(RouteId.S19, next.top.id)
        }
    }

    @Test
    fun wakeFromS19RestoresPreviousRouteWithoutLaunching() {
        val onS19 = baseState().copy(
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin2")),
                Frame(RouteId.S19, FocusId(RouteId.S19, "wake"))
            )
        )
        val t = red.reduce(onS19, Action.Wake)
        assertEquals(RouteId.S02, t.next.top.id)
        assertEquals("pin2", t.next.top.focus.node)
        assertTrue(t.effects.contains(Effect.CancelWork))
        assertFalse(t.effects.any { it is Effect.Launch || it is Effect.LaunchPackage })
    }

    @Test
    fun aerialCatalogUpdatedBumpsRevisionAndOptionalToast() {
        val base = baseState()
        val silent = red.reduce(base, Action.AerialCatalogUpdated(revision = 3L))
        assertEquals(3L, silent.next.aerialRevision)
        assertEquals(null, silent.next.toast)
        assertTrue(silent.effects.isEmpty())

        val withToast = red.reduce(silent.next, Action.AerialCatalogUpdated(revision = 4L, toastKey = "toast_aerial_imported"))
        assertEquals(4L, withToast.next.aerialRevision)
        assertEquals("toast_aerial_imported", withToast.next.toast?.key)
        assertTrue(withToast.effects.any { it is Effect.ShowToast && it.key == "toast_aerial_imported" })
    }
}
