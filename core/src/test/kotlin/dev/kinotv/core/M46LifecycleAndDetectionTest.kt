package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Features
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for M4.6 stop confirmation, operation-scoped watchdog timers,
 * initial-snapshot rejection during STOPPING, and package re-detection recovery.
 */
class M46LifecycleAndDetectionTest {
    private val reducer = KinoReducer()
    private val offLayout = Layout.safeDefault(onboarded = true)
    private val visibleLayout = offLayout.copy(features = Features(receiver = true, receiverMode = "visible"))
    private val boot = UiState.initial(offLayout, Capabilities(receiverIpcAvailable = true))
        .copy(stateLoaded = true, isVisible = true)

    private val localMissing = ReceiverSnapshot(
        state = ReceiverConnectionState.MISSING,
        installed = false,
        supportedModes = setOf(ReceiverMode.OFF)
    )
    private val localPresentOff = ReceiverSnapshot(
        state = ReceiverConnectionState.OFF,
        installed = true,
        supportedModes = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS)
    )
    private val localBadSig = ReceiverSnapshot(
        state = ReceiverConnectionState.ERROR,
        lastErrorCode = ReceiverErrorCode.UNAUTHORIZED_SIGNATURE,
        errorStage = "ipc_signature",
        installed = true,
        supportedModes = setOf(ReceiverMode.OFF)
    )

    private fun remote(
        state: ReceiverConnectionState,
        seq: Long,
        epoch: String = "E1",
        mode: ReceiverMode = ReceiverMode.VISIBLE,
        registered: Boolean = (state == ReceiverConnectionState.ADVERTISED),
        isInitial: Boolean = false
    ) = ReceiverSnapshot(
        state = state,
        sequence = seq,
        instanceId = epoch,
        mode = mode,
        installed = true,
        registered = registered,
        supportedModes = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS),
        isInitialSnapshot = isInitial
    )

    @Test
    fun stopConfirmationFlowRejectsInitialSnapshotAndTimesOutToRetryableS17() {
        val active = boot.copy(
            layout = visibleLayout,
            desiredReceiverMode = ReceiverMode.VISIBLE,
            receiverCapabilitiesFetched = true,
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S14, FocusId(RouteId.S14, "row0"))),
            receiverStatus = remote(ReceiverConnectionState.ADVERTISED, 5L, "E1")
        )
        val stop = reducer.reduce(active, Action.SetReceiverMode(ReceiverMode.OFF))
        val stopReqId = stop.next.receiverCommandRequestId!!
        assertEquals(ReceiverMode.OFF, stop.next.desiredReceiverMode)
        assertEquals(ReceiverConnectionState.STOPPING, stop.next.receiverStatus.state)
        assertTrue(stop.effects.any { it is Effect.ScheduleStartTimeout && it.requestId == stopReqId })

        // Pre-command initial snapshot from a connecting/old binding must NOT confirm OFF
        val afterInitial = reducer.reduce(
            stop.next,
            Action.ReceiverChanged(remote(ReceiverConnectionState.OFF, 0L, "E2", mode = ReceiverMode.OFF, isInitial = true))
        )
        assertEquals(ReceiverConnectionState.STOPPING, afterInitial.next.receiverStatus.state)
        assertEquals(ReceiverMode.OFF, afterInitial.next.receiverCommandInFlight)
        assertEquals(stopReqId, afterInitial.next.receiverCommandRequestId)
        assertTrue(afterInitial.effects.none { it is Effect.CancelReceiverTimers })

        // Remote STOPPING snapshot must also keep watchdog timer alive
        val afterRemoteStopping = reducer.reduce(
            afterInitial.next,
            Action.ReceiverChanged(remote(ReceiverConnectionState.STOPPING, 1L, "E2", mode = ReceiverMode.OFF))
        )
        assertEquals(ReceiverConnectionState.STOPPING, afterRemoteStopping.next.receiverStatus.state)
        assertTrue(afterRemoteStopping.effects.none { it is Effect.CancelReceiverTimers })

        // Delayed ADVERTISED must keep STOPPING without cancelling watchdog
        val afterDelayedAdv = reducer.reduce(
            afterRemoteStopping.next,
            Action.ReceiverChanged(remote(ReceiverConnectionState.ADVERTISED, 2L, "E2", mode = ReceiverMode.VISIBLE))
        )
        assertEquals(ReceiverConnectionState.STOPPING, afterDelayedAdv.next.receiverStatus.state)
        assertTrue(afterDelayedAdv.effects.none { it is Effect.CancelReceiverTimers })

        // Timeout fires for stopReqId -> ERROR(TIMEOUT, "stop") + S17
        val timedOut = reducer.reduce(afterDelayedAdv.next, Action.ReceiverOperationTimeout(stopReqId))
        assertEquals(ReceiverConnectionState.ERROR, timedOut.next.receiverStatus.state)
        assertEquals(ReceiverErrorCode.TIMEOUT, timedOut.next.receiverStatus.lastErrorCode)
        assertEquals("stop", timedOut.next.receiverStatus.errorStage)
        assertEquals(RouteId.S17, timedOut.next.top.id)

        // Retry from S17 reissues OFF (never re-enables VISIBLE)
        val retry = reducer.reduce(timedOut.next, Action.ReceiverRetry)
        assertEquals(ReceiverConnectionState.STOPPING, retry.next.receiverStatus.state)
        assertEquals(listOf(ReceiverMode.OFF), retry.effects.filterIsInstance<Effect.SetReceiverMode>().map { it.mode })
        val retryReqId = retry.next.receiverCommandRequestId!!
        assertTrue(retry.effects.any { it is Effect.ScheduleStartTimeout && it.requestId == retryReqId })

        // Engine confirms OFF -> clean transition & disconnect
        val confirmed = reducer.reduce(
            retry.next,
            Action.ReceiverChanged(remote(ReceiverConnectionState.OFF, 3L, "E2", mode = ReceiverMode.OFF))
        )
        assertEquals(ReceiverConnectionState.OFF, confirmed.next.receiverStatus.state)
        assertNull(confirmed.next.receiverCommandInFlight)
        assertTrue(confirmed.effects.any { it is Effect.DisconnectReceiver })
    }

    @Test
    fun staleOperationTimeoutCannotAffectNewStartCommand() {
        val active = boot.copy(
            layout = visibleLayout,
            desiredReceiverMode = ReceiverMode.VISIBLE,
            receiverCapabilitiesFetched = true,
            receiverStatus = remote(ReceiverConnectionState.ADVERTISED, 1L, "E1")
        )
        val stop = reducer.reduce(active, Action.SetReceiverMode(ReceiverMode.OFF))
        val oldStopReqId = stop.next.receiverCommandRequestId!!

        // User immediately turns VISIBLE back on
        val restart = reducer.reduce(stop.next, Action.SetReceiverMode(ReceiverMode.VISIBLE))
        val newStartReqId = restart.next.receiverCommandRequestId!!
        assertTrue(newStartReqId > oldStopReqId)
        assertEquals(ReceiverConnectionState.STARTING, restart.next.receiverStatus.state)

        // Stale timer for oldStopReqId must be ignored completely
        val afterStale = reducer.reduce(restart.next, Action.ReceiverOperationTimeout(oldStopReqId))
        assertEquals(ReceiverConnectionState.STARTING, afterStale.next.receiverStatus.state)
        assertEquals(newStartReqId, afterStale.next.receiverCommandRequestId)
        assertNull(afterStale.next.receiverStatus.lastErrorCode)

        // Current timer for newStartReqId fires normally
        val afterCurrent = reducer.reduce(afterStale.next, Action.ReceiverOperationTimeout(newStartReqId))
        assertEquals(ReceiverConnectionState.ERROR, afterCurrent.next.receiverStatus.state)
        assertEquals(ReceiverErrorCode.REGISTER_FAILED, afterCurrent.next.receiverStatus.lastErrorCode)
    }

    @Test
    fun packageRedetectionCoversMissingSignatureFixReinstallAndProtectsLiveSession() {
        // 1. Missing -> Resume -> PackageChanged -> installed OFF (0 binds in cold OFF)
        val sMissing = reducer.reduce(boot, Action.ReceiverChanged(localMissing)).next
        assertEquals(ReceiverConnectionState.MISSING, sMissing.receiverStatus.state)
        val pkgChange = reducer.reduce(sMissing, Action.PackageChanged(setOf("dev.kinotv.receiver.lab")))
        assertTrue(pkgChange.effects.any { it is Effect.ProbeReceiver })
        val sInstalled = reducer.reduce(pkgChange.next, Action.ReceiverChanged(localPresentOff))
        assertEquals(ReceiverConnectionState.OFF, sInstalled.next.receiverStatus.state)
        assertTrue(sInstalled.next.receiverStatus.installed)
        assertTrue("Cold OFF must not bind", sInstalled.effects.none { it is Effect.RefreshReceiver })

        // 2. Bad signature -> fixed signature -> OFF
        val sBadSig = reducer.reduce(sInstalled.next, Action.ReceiverChanged(localBadSig)).next
        assertEquals(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, sBadSig.receiverStatus.lastErrorCode)
        val resumeBadSig = reducer.reduce(sBadSig, Action.Resume())
        assertTrue(resumeBadSig.effects.any { it is Effect.ProbeReceiver })
        val sFixed = reducer.reduce(resumeBadSig.next, Action.ReceiverChanged(localPresentOff)).next
        assertEquals(ReceiverConnectionState.OFF, sFixed.receiverStatus.state)
        assertNull(sFixed.receiverStatus.lastErrorCode)

        // 3. Saved VISIBLE mode after uninstall -> reinstall automatically triggers RefreshReceiver
        val savedVisible = boot.copy(
            layout = visibleLayout,
            desiredReceiverMode = ReceiverMode.VISIBLE,
            receiverCapabilitiesFetched = true,
            receiverStatus = remote(ReceiverConnectionState.ADVERTISED, 4L, "OLD")
        )
        val uninstalled = reducer.reduce(savedVisible, Action.ReceiverChanged(localMissing)).next
        assertEquals(ReceiverConnectionState.MISSING, uninstalled.receiverStatus.state)
        assertTrue("OLD" in uninstalled.retiredReceiverEpochs)
        val resumeAfterMissing = reducer.reduce(uninstalled, Action.Resume())
        assertTrue(resumeAfterMissing.effects.any { it is Effect.ProbeReceiver })
        val reinstalled = reducer.reduce(resumeAfterMissing.next, Action.ReceiverChanged(localPresentOff))
        assertEquals(ReceiverConnectionState.OFF, reinstalled.next.receiverStatus.state)
        assertTrue(reinstalled.next.receiverStatus.installed)
        assertTrue("Saved VISIBLE must re-query receiver after reinstall", reinstalled.effects.any { it is Effect.RefreshReceiver })

        // 4. Live remote session must NOT be overwritten by late local OFF or bad-sig probe
        val live = boot.copy(
            layout = visibleLayout,
            desiredReceiverMode = ReceiverMode.VISIBLE,
            receiverCapabilitiesFetched = true,
            receiverStatus = remote(ReceiverConnectionState.STREAMING, 7L, "LIVE").copy(sessionId = "s-7")
        )
        val afterLateLocalOff = reducer.reduce(live, Action.ReceiverChanged(localPresentOff)).next
        assertEquals(ReceiverConnectionState.STREAMING, afterLateLocalOff.receiverStatus.state)
        assertEquals("LIVE", afterLateLocalOff.receiverStatus.instanceId)
        val afterLateBadSig = reducer.reduce(afterLateLocalOff, Action.ReceiverChanged(localBadSig)).next
        assertEquals(ReceiverConnectionState.STREAMING, afterLateBadSig.receiverStatus.state)
        assertFalse(afterLateBadSig.receiverStatus.lastErrorCode == ReceiverErrorCode.UNAUTHORIZED_SIGNATURE)
    }
}
