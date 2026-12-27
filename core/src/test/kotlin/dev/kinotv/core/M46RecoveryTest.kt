package dev.kinotv.core

import dev.kinotv.core.model.*
import dev.kinotv.core.state.*
import org.junit.Assert.*
import org.junit.Test

class M46RecoveryTest {
    private val reducer = KinoReducer()
    private val boot = UiState.initial(Layout.safeDefault(onboarded = true), Capabilities(receiverIpcAvailable = true))
        .copy(stateLoaded = true, isVisible = true)
    private val missing = ReceiverSnapshot(state = ReceiverConnectionState.MISSING, installed = false)
    private val present = ReceiverSnapshot(state = ReceiverConnectionState.OFF, installed = true,
        supportedModes = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS))
    @Test fun installedAfterMissingOnResume() {
        val before = reducer.reduce(boot, Action.ReceiverChanged(missing)).next
        assertEquals(ReceiverConnectionState.MISSING, before.receiverStatus.state)
        val resume = reducer.reduce(before, Action.Resume())
        assertTrue(resume.effects.contains(Effect.ProbeReceiver))
        val after = reducer.reduce(resume.next, Action.ReceiverChanged(present)).next
        assertEquals(ReceiverConnectionState.OFF, after.receiverStatus.state)
        assertTrue(after.receiverStatus.installed)
    }

    @Test fun connectWatchdogUsesLiveIpcFallbackForBothPathsAndDemoKeepsShortTimeout() {
        val enabled = boot.copy(
            layout = boot.layout.copy(features = Features(receiver = true, receiverMode = "visible")),
            desiredReceiverMode = ReceiverMode.VISIBLE,
            receiverCapabilitiesFetched = true,
            receiverStatus = present.copy(
                instanceId = "A",
                sequence = 3L,
                mode = ReceiverMode.VISIBLE,
                state = ReceiverConnectionState.ADVERTISED,
                registered = true
            )
        )

        // Pairing -> SessionAccepted path.
        val pairing = reducer.reduce(enabled, Action.IncomingSession("live-1", "Phone", "1234")).next
        val accepted = reducer.reduce(pairing, Action.SessionAccepted("live-1"))
        assertTrue(accepted.effects.any {
            it is Effect.ScheduleConnectTimeout && it.sessionId == "live-1" && it.delayMs == 50_000L
        })

        // Remote IPC snapshot -> CONNECTING path uses the same live watchdog.
        val remoteConnecting = reducer.reduce(
            enabled,
            Action.ReceiverChanged(
                enabled.receiverStatus.copy(
                    sequence = 4L,
                    state = ReceiverConnectionState.CONNECTING,
                    sessionId = "live-2"
                )
            )
        )
        assertTrue(remoteConnecting.effects.any {
            it is Effect.ScheduleConnectTimeout && it.sessionId == "live-2" && it.delayMs == 50_000L
        })

        // Hiding the launcher while an IPC session is connecting keeps receiver mode active.
        val hidden = reducer.reduce(accepted.next, Action.Visibility(false))
        assertEquals(ReceiverConnectionState.CONNECTING, hidden.next.receiverStatus.state)
        assertTrue(hidden.effects.none { it is Effect.SetReceiverMode && it.mode == ReceiverMode.OFF })

        // Demo/mock receiver keeps the short watchdog.
        val demo = enabled.copy(
            capabilities = Capabilities(receiverIpcAvailable = false)
        )
        val demoPairing = reducer.reduce(demo, Action.IncomingSession("demo-1", "Phone", "1234")).next
        val demoAccepted = reducer.reduce(demoPairing, Action.SessionAccepted("demo-1"))
        assertTrue(demoAccepted.effects.any {
            it is Effect.ScheduleConnectTimeout && it.sessionId == "demo-1" && it.delayMs == 10_000L
        })
    }

    @Test fun stopNeedsConfirmationOrBoundedFailure() {
        val enabled = boot.copy(desiredReceiverMode = ReceiverMode.VISIBLE, receiverCapabilitiesFetched = true,
            layout = boot.layout.copy(features = Features(receiver = true, receiverMode = "visible")),
            receiverStatus = present.copy(instanceId = "A", sequence = 3, mode = ReceiverMode.VISIBLE,
                state = ReceiverConnectionState.ADVERTISED, registered = true))
        val stop = reducer.reduce(enabled, Action.SetReceiverMode(ReceiverMode.OFF))
        assertTrue(stop.effects.any { it is Effect.SetReceiverMode && it.mode == ReceiverMode.OFF })
        assertTrue("missing watchdog for explicit OFF", stop.effects.any { it is Effect.ScheduleStartTimeout })
        val expired = reducer.reduce(stop.next, Action.StartTimeout)
        assertEquals(ReceiverConnectionState.ERROR, expired.next.receiverStatus.state)
    }
}
