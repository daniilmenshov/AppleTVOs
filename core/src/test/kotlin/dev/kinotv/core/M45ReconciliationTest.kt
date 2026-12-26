package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ConfirmKind
import dev.kinotv.core.model.Features
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for M4.5 centralized receiver reconciliation, ordering permutations,
 * notification stop persistence, hidden VISIBLE teardown after session end,
 * provisional ALWAYS selection, and epoch-scoped session cancellation.
 */
class M45ReconciliationTest {
    private val reducer = KinoReducer()
    private val offLayout = Layout.safeDefault(onboarded = true)
    private val visibleLayout = offLayout.copy(features = Features(receiver = true, receiverMode = "visible"))
    private val alwaysLayout = offLayout.copy(features = Features(receiver = true, receiverMode = "always"))
    private val boot = UiState.initial(offLayout, Capabilities(receiverIpcAvailable = true))

    private fun snap(
        state: ReceiverConnectionState,
        seq: Long,
        epoch: String = "A",
        mode: ReceiverMode = ReceiverMode.OFF,
        supported: Set<ReceiverMode> = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS),
        registered: Boolean = (state == ReceiverConnectionState.ADVERTISED),
        sessionId: String? = null,
        errorStage: String? = null
    ) = ReceiverSnapshot(
        state = state,
        sequence = seq,
        instanceId = epoch,
        mode = mode,
        installed = true,
        supportedModes = supported,
        registered = registered,
        sessionId = sessionId,
        errorStage = errorStage
    )

    private fun runSequence(start: UiState, actions: List<Action>): Pair<UiState, List<Effect>> {
        val effects = mutableListOf<Effect>()
        val final = actions.fold(start) { s, a ->
            val t = reducer.reduce(s, a)
            effects.addAll(t.effects)
            t.next
        }
        return final to effects
    }

    @Test
    fun bothOrderingsOfStateReadyAndVisibilityRestoreOnceWithoutDuplicateStarts() {
        val seq1 = listOf(
            Action.Boot(),
            Action.StateReady(visibleLayout),
            Action.Visibility(true),
            Action.Resume(),
            Action.ReceiverChanged(snap(ReceiverConnectionState.OFF, 0, "E1")),
            Action.Resume(),
            Action.ReceiverChanged(snap(ReceiverConnectionState.STARTING, 1, "E1", mode = ReceiverMode.VISIBLE)),
            Action.ReceiverChanged(snap(ReceiverConnectionState.ADVERTISED, 2, "E1", mode = ReceiverMode.VISIBLE))
        )
        val (s1, e1) = runSequence(boot, seq1)
        assertEquals(listOf(ReceiverMode.VISIBLE), e1.filterIsInstance<Effect.SetReceiverMode>().map { it.mode })
        assertEquals(ReceiverConnectionState.ADVERTISED, s1.receiverStatus.state)

        // StateReady arrives while hidden -> OFF snapshot disconnects cleanly -> Visibility(true) starts ONCE
        val seq2 = listOf(
            Action.Boot(),
            Action.Visibility(false),
            Action.StateReady(visibleLayout),
            Action.ReceiverChanged(snap(ReceiverConnectionState.OFF, 0, "E2")),
            Action.Visibility(true),
            Action.ReceiverChanged(snap(ReceiverConnectionState.STARTING, 1, "E2", mode = ReceiverMode.VISIBLE)),
            Action.ReceiverChanged(snap(ReceiverConnectionState.ADVERTISED, 2, "E2", mode = ReceiverMode.VISIBLE))
        )
        val (s2, e2) = runSequence(boot, seq2)
        assertEquals(listOf(ReceiverMode.VISIBLE), e2.filterIsInstance<Effect.SetReceiverMode>().map { it.mode })
        assertEquals(ReceiverConnectionState.ADVERTISED, s2.receiverStatus.state)
    }

    @Test
    fun activeSessionInVisibleModeDoesNotStopOnHideButStopsOnceSessionEndsWhileHidden() {
        val active = boot.copy(
            layout = visibleLayout,
            stateLoaded = true,
            isVisible = true,
            desiredReceiverMode = ReceiverMode.VISIBLE,
            receiverCapabilitiesFetched = true,
            receiverStatus = snap(ReceiverConnectionState.PAIRING, 3, "E1", mode = ReceiverMode.VISIBLE, registered = true, sessionId = "s-1")
        )
        // Hiding KinoTV while PAIRING/STREAMING preserves active session
        val hiddenDuringPairing = reducer.reduce(active, Action.Visibility(false))
        assertTrue(hiddenDuringPairing.effects.none { it is Effect.SetReceiverMode })

        // Session finishes while KinoTV is still hidden -> enters grace window before sending OFF
        val endedWhileHidden = reducer.reduce(
            hiddenDuringPairing.next,
            Action.ReceiverChanged(snap(ReceiverConnectionState.ADVERTISED, 4, "E1", mode = ReceiverMode.VISIBLE, registered = true))
        )
        assertTrue(endedWhileHidden.effects.none { it is Effect.SetReceiverMode })
        val grace = endedWhileHidden.effects.filterIsInstance<Effect.ScheduleSessionReturnGrace>().single()
        assertTrue(endedWhileHidden.next.receiverAwaitingVisibleReturn)

        // Grace expires while still hidden -> reconciliation sends OFF
        val graceExpired = reducer.reduce(
            endedWhileHidden.next,
            Action.SessionReturnGraceTimeout(grace.requestId)
        )
        assertEquals(
            listOf(ReceiverMode.OFF),
            graceExpired.effects.filterIsInstance<Effect.SetReceiverMode>().map { it.mode }
        )
        assertEquals(ReceiverMode.VISIBLE, graceExpired.next.desiredReceiverMode)
        assertTrue(graceExpired.next.receiverPausedForHiddenVisible)

        // Confirmed OFF triggers DisconnectReceiver
        val offConfirmed = reducer.reduce(
            graceExpired.next,
            Action.ReceiverChanged(snap(ReceiverConnectionState.OFF, 5, "E1", mode = ReceiverMode.OFF))
        )
        assertTrue(offConfirmed.effects.any { it is Effect.DisconnectReceiver })
    }

    @Test
    fun userStopFromNotificationPersistsOffAndDoesNotRestartOnResume() {
        val running = boot.copy(
            layout = alwaysLayout,
            stateLoaded = true,
            isVisible = true,
            desiredReceiverMode = ReceiverMode.ALWAYS,
            receiverCapabilitiesFetched = true,
            receiverStatus = snap(ReceiverConnectionState.ADVERTISED, 5, "E1", mode = ReceiverMode.ALWAYS, registered = true)
        )
        val stopped = reducer.reduce(
            running,
            Action.ReceiverChanged(
                snap(
                    ReceiverConnectionState.OFF,
                    6,
                    "E1",
                    mode = ReceiverMode.OFF,
                    errorStage = ReceiverSnapshot.ERROR_STAGE_USER_STOPPED
                )
            )
        )
        assertEquals(ReceiverMode.OFF, stopped.next.desiredReceiverMode)
        assertFalse(stopped.next.activeLayout.features.receiver)
        assertTrue(stopped.next.receiverStopRequestedByUser)
        assertTrue(stopped.effects.any { it is Effect.Persist })
        assertTrue(stopped.effects.any { it is Effect.DisconnectReceiver })

        // Returning to KinoTV does NOT re-enable the receiver
        val (afterReturn, returnEffects) = runSequence(stopped.next, listOf(Action.Visibility(true), Action.Resume()))
        assertEquals(ReceiverMode.OFF, afterReturn.desiredReceiverMode)
        assertTrue(returnEffects.none { it is Effect.SetReceiverMode })
        assertTrue(returnEffects.any { it is Effect.ProbeReceiver })
    }

    @Test
    fun coldOffEmitsProbeNotRefreshAndAllowsFirstAlwaysSelectionBeforeBind() {
        val (cold, coldEffects) = runSequence(
            boot,
            listOf(Action.Boot(), Action.Visibility(true), Action.Resume(), Action.StateReady(offLayout))
        )
        assertTrue("Cold OFF must not emit RefreshReceiver", coldEffects.none { it is Effect.RefreshReceiver })
        assertTrue("Cold OFF must emit ProbeReceiver", coldEffects.any { it is Effect.ProbeReceiver })
        assertTrue(coldEffects.none { it is Effect.SetReceiverMode })

        // Local probe returns OFF(installed=true, empty instanceId)
        val probed = reducer.reduce(
            cold,
            Action.ReceiverChanged(
                ReceiverSnapshot(
                    state = ReceiverConnectionState.OFF,
                    sequence = 0L,
                    instanceId = "",
                    installed = true,
                    supportedModes = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS)
                )
            )
        ).next
        assertFalse(probed.receiverCapabilitiesFetched)

        // User opens S14 -> mode picker -> ALWAYS -> S25b confirm is NOT blocked before first bind
        val s14 = probed.copy(stack = probed.stack + Frame(RouteId.S14, FocusId(RouteId.S14, "row0")))
        val picker = reducer.reduce(s14, Action.Select).next
        val onAlways = reducer.reduce(
            reducer.reduce(picker, Action.Move(Direction.DOWN)).next,
            Action.Move(Direction.DOWN)
        ).next
        val confirm = reducer.reduce(onAlways, Action.Select).next
        assertEquals(RouteId.S25b, confirm.top.id)
        assertEquals(ConfirmKind.ENABLE_ALWAYS_RECEIVER, confirm.confirmRequest?.kind)

        // If bridge responds after bind that ALWAYS is NOT supported, revert to OFF and toast
        val confirmed = reducer.reduce(reducer.reduce(confirm, Action.Move(Direction.RIGHT)).next, Action.Select)
        val unsupported = reducer.reduce(
            confirmed.next,
            Action.ReceiverChanged(
                snap(
                    ReceiverConnectionState.OFF,
                    1,
                    "E-NO-ALWAYS",
                    mode = ReceiverMode.OFF,
                    supported = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE)
                )
            )
        )
        assertEquals(ReceiverMode.OFF, unsupported.next.desiredReceiverMode)
        assertTrue(unsupported.effects.any { it is Effect.ShowToast && it.key == "receiver_always_unavailable" })
        assertTrue(unsupported.effects.any { it is Effect.DisconnectReceiver })
    }

    @Test
    fun cancelledSessionIdsAreScopedByInstanceEpoch() {
        val epoch1 = boot.copy(
            layout = visibleLayout,
            stateLoaded = true,
            desiredReceiverMode = ReceiverMode.VISIBLE,
            receiverCapabilitiesFetched = true,
            receiverStatus = snap(ReceiverConnectionState.PAIRING, 2, "E1", mode = ReceiverMode.VISIBLE, registered = true, sessionId = "s-1"),
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S15, FocusId(RouteId.S15, "cancel"), argument = "s-1"))
        )
        val rejected = reducer.reduce(epoch1, Action.Back).next
        assertTrue("E1:s-1" in rejected.cancelledSessionIds)

        // Same instance E1 trying to resurrect s-1 is blocked
        val resurrected = reducer.reduce(
            rejected,
            Action.ReceiverChanged(snap(ReceiverConnectionState.STREAMING, 3, "E1", mode = ReceiverMode.VISIBLE, registered = true, sessionId = "s-1"))
        ).next
        assertFalse(resurrected.receiverStatus.state == ReceiverConnectionState.STREAMING)

        // New instance E2 resetting its sessionCounter to s-1 MUST be accepted
        val newEpochAdv = reducer.reduce(
            resurrected,
            Action.ReceiverChanged(snap(ReceiverConnectionState.ADVERTISED, 0, "E2", mode = ReceiverMode.VISIBLE, registered = true))
        ).next
        val newEpochPair = reducer.reduce(
            newEpochAdv,
            Action.ReceiverChanged(snap(ReceiverConnectionState.PAIRING, 1, "E2", mode = ReceiverMode.VISIBLE, registered = true, sessionId = "s-1"))
        ).next
        assertEquals("E2", newEpochPair.receiverStatus.instanceId)
        assertEquals(ReceiverConnectionState.PAIRING, newEpochPair.receiverStatus.state)
        assertEquals("s-1", newEpochPair.receiverStatus.sessionId)
    }

    @Test
    fun reconnectAfterBinderLossRecoversInVisibleAndAlways() {
        val running = boot.copy(
            layout = alwaysLayout,
            stateLoaded = true,
            isVisible = true,
            desiredReceiverMode = ReceiverMode.ALWAYS,
            receiverCapabilitiesFetched = true,
            receiverStatus = snap(ReceiverConnectionState.ADVERTISED, 5, "E1", mode = ReceiverMode.ALWAYS, registered = true)
        )
        val disc = reducer.reduce(running, Action.ReceiverDisconnected("E1"))
        assertTrue(disc.effects.any { it is Effect.RefreshReceiver })
        assertTrue("E1" in disc.next.retiredReceiverEpochs)

        // Reconnected bridge emits E2 OFF(0) -> reconciliation restarts ALWAYS once
        val reconnected = reducer.reduce(
            disc.next,
            Action.ReceiverChanged(snap(ReceiverConnectionState.OFF, 0, "E2", mode = ReceiverMode.OFF))
        )
        assertEquals(
            listOf(ReceiverMode.ALWAYS),
            reconnected.effects.filterIsInstance<Effect.SetReceiverMode>().map { it.mode }
        )
        // Old E1 arriving with higher seq is permanently dropped
        val staleE1 = reducer.reduce(
            reconnected.next,
            Action.ReceiverChanged(snap(ReceiverConnectionState.STREAMING, 99, "E1", mode = ReceiverMode.ALWAYS, registered = true, sessionId = "old"))
        )
        assertEquals("E2", staleE1.next.receiverStatus.instanceId)
    }

    @Test
    fun missingWithUnauthorizedSignatureShowsErrorWithoutStarting() {
        val t = reducer.reduce(
            boot,
            Action.ReceiverChanged(
                ReceiverSnapshot(
                    state = ReceiverConnectionState.ERROR,
                    sequence = 0L,
                    instanceId = "",
                    lastErrorCode = ReceiverErrorCode.UNAUTHORIZED_SIGNATURE,
                    errorStage = "ipc_signature",
                    installed = true,
                    supportedModes = setOf(ReceiverMode.OFF)
                )
            )
        )
        assertEquals(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, t.next.receiverStatus.lastErrorCode)
        assertTrue(t.effects.none { it is Effect.SetReceiverMode })
    }
}
