package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Features
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for M5.6.2 VISIBLE mode session-return grace window, preventing redundant
 * receiver teardown/re-registration during AirPlay session UI -> Launcher transitions.
 */
class M56VisibleReturnTest {
    private val reducer = KinoReducer()
    private val visibleLayout = Layout.safeDefault(onboarded = true).copy(
        features = Features(receiver = true, receiverMode = "visible")
    )

    private fun snap(
        state: ReceiverConnectionState,
        seq: Long,
        instanceId: String = "E1",
        mode: ReceiverMode = ReceiverMode.VISIBLE,
        registered: Boolean = state == ReceiverConnectionState.ADVERTISED,
        sessionId: String? = null,
        errorStage: String? = null
    ) = ReceiverSnapshot(
        version = 1,
        sequence = seq,
        state = state,
        instanceId = instanceId,
        mode = mode,
        supportedModes = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS),
        registered = registered,
        installed = true,
        sessionId = sessionId,
        errorStage = errorStage
    )

    private fun hiddenStreamingState(): UiState = UiState.initial(
        layout = visibleLayout,
        capabilities = Capabilities(receiverIpcAvailable = true, isDebugBuild = true)
    ).copy(
        stateLoaded = true,
        isVisible = false,
        desiredReceiverMode = ReceiverMode.VISIBLE,
        receiverCapabilitiesFetched = true,
        receiverStatus = snap(
            ReceiverConnectionState.STREAMING,
            seq = 3,
            registered = true,
            sessionId = "s-1"
        )
    )

    @Test
    fun returningToLauncherWithinGraceAvoidsStopAndIgnoresStaleTimeout() {
        val t1 = reducer.reduce(
            hiddenStreamingState(),
            Action.ReceiverChanged(snap(ReceiverConnectionState.ADVERTISED, seq = 4, registered = true))
        )
        assertTrue(t1.effects.none { it is Effect.SetReceiverMode })
        val grace = t1.effects.filterIsInstance<Effect.ScheduleSessionReturnGrace>().single()
        assertEquals(KinoReducer.SESSION_RETURN_GRACE_MS, grace.delayMs)
        assertTrue(t1.next.receiverAwaitingVisibleReturn)

        // User returns to launcher before grace expires
        val t2 = reducer.reduce(t1.next, Action.Visibility(true))
        assertFalse(t2.next.receiverAwaitingVisibleReturn)
        assertTrue(t2.effects.none { it is Effect.SetReceiverMode })

        // Delayed grace timeout is ignored cleanly
        val t3 = reducer.reduce(t2.next, Action.SessionReturnGraceTimeout(grace.requestId))
        assertTrue(t3.effects.none { it is Effect.SetReceiverMode })
        assertEquals(ReceiverConnectionState.ADVERTISED, t3.next.receiverStatus.state)
    }

    @Test
    fun stayingHiddenPastGraceStopsReceiverCleanly() {
        val t1 = reducer.reduce(
            hiddenStreamingState(),
            Action.ReceiverChanged(snap(ReceiverConnectionState.ADVERTISED, seq = 4, registered = true))
        )
        val grace = t1.effects.filterIsInstance<Effect.ScheduleSessionReturnGrace>().single()

        // Wrong requestId ignored
        val ignored = reducer.reduce(t1.next, Action.SessionReturnGraceTimeout(grace.requestId + 99L))
        assertTrue(ignored.effects.none { it is Effect.SetReceiverMode })
        assertTrue(ignored.next.receiverAwaitingVisibleReturn)

        // Matching grace timeout sends OFF
        val stopped = reducer.reduce(t1.next, Action.SessionReturnGraceTimeout(grace.requestId))
        assertFalse(stopped.next.receiverAwaitingVisibleReturn)
        assertEquals(
            listOf(ReceiverMode.OFF),
            stopped.effects.filterIsInstance<Effect.SetReceiverMode>().map { it.mode }
        )
        assertTrue(stopped.next.receiverPausedForHiddenVisible)

        val offConfirmed = reducer.reduce(
            stopped.next,
            Action.ReceiverChanged(snap(ReceiverConnectionState.OFF, seq = 5, mode = ReceiverMode.OFF))
        )
        assertTrue(offConfirmed.effects.any { it is Effect.DisconnectReceiver })
    }

    @Test
    fun explicitOffAndUserStopCancelGraceImmediately() {
        val t1 = reducer.reduce(
            hiddenStreamingState(),
            Action.ReceiverChanged(snap(ReceiverConnectionState.ADVERTISED, seq = 4, registered = true))
        )
        val grace = t1.effects.filterIsInstance<Effect.ScheduleSessionReturnGrace>().single()

        val explicitOff = reducer.reduce(t1.next, Action.SetReceiverMode(ReceiverMode.OFF))
        assertFalse(explicitOff.next.receiverAwaitingVisibleReturn)
        assertTrue(explicitOff.effects.any { it is Effect.CancelReceiverTimers })
        assertTrue(reducer.reduce(explicitOff.next, Action.SessionReturnGraceTimeout(grace.requestId)).effects.isEmpty())

        val userStop = reducer.reduce(
            t1.next,
            Action.ReceiverChanged(
                snap(
                    ReceiverConnectionState.OFF,
                    seq = 5,
                    mode = ReceiverMode.OFF,
                    errorStage = ReceiverSnapshot.ERROR_STAGE_USER_STOPPED
                )
            )
        )
        assertFalse(userStop.next.receiverAwaitingVisibleReturn)
        assertTrue(userStop.next.receiverStopRequestedByUser)
        assertTrue(userStop.effects.any { it is Effect.CancelReceiverTimers })
        assertTrue(userStop.effects.any { it is Effect.DisconnectReceiver })
    }
}
