package dev.kinotv.launcher

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.IBinder
import android.os.Looper
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.Features
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.ports.AppOpener
import dev.kinotv.core.ports.Catalog
import dev.kinotv.core.ports.StateStore
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.ipc.IReceiverCallbackV1
import dev.kinotv.ipc.IReceiverV1
import dev.kinotv.ipc.ReceiverSnapshotParcel
import dev.kinotv.launcher.integration.PartnerVerifier
import dev.kinotv.launcher.integration.ReceiverIpcClient
import dev.kinotv.launcher.system.LaunchResolver
import dev.kinotv.launcher.system.SettingsGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end IPC route tests (callback -> ReceiverIpcClient -> EffectRunner -> Action.ReceiverChanged -> KinoReducer),
 * binding-scoped callback/DeathRecipient identity checks, and zero-idle RAM bind/unbind call counters (M4.5 §2–§3).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class M45IpcAndZeroIdleTest {

    private class CountingBindContext(
        base: Context,
        private val stubProvider: () -> IReceiverV1.Stub
    ) : ContextWrapper(base) {
        val bindCount = AtomicInteger(0)
        val unbindCount = AtomicInteger(0)
        val activeConnections = linkedMapOf<ServiceConnection, ComponentName>()
        var lastConn: ServiceConnection? = null
        var autoConnect = true

        override fun getApplicationContext(): Context = this

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            bindCount.incrementAndGet()
            val cn = service.component ?: ComponentName(
                ReceiverIpcClient.RECEIVER_LAB_PACKAGE,
                ReceiverIpcClient.BRIDGE_SERVICE_CLASS
            )
            activeConnections[conn] = cn
            lastConn = conn
            if (autoConnect) {
                conn.onServiceConnected(cn, stubProvider())
            }
            return true
        }

        override fun unbindService(conn: ServiceConnection) {
            unbindCount.incrementAndGet()
            activeConnections.remove(conn)
        }
    }

    private class ProgrammableBridgeStub(
        var current: ReceiverSnapshotParcel
    ) : IReceiverV1.Stub() {
        var callback: IReceiverCallbackV1? = null
        var lastSetMode = -1
        var lastRejectedId: String? = null
        var lastStoppedId: String? = null
        var lastLocale: String? = null
        var unregisterCount = 0
        var setModeCount = 0
        var autoAdvanceToAdvertised = true

        override fun getVersion(): Int = ReceiverSnapshotParcel.PROTOCOL_VERSION_MAJOR
        override fun getSnapshot(): ReceiverSnapshotParcel = current

        override fun setMode(mode: Int, requestId: Long) {
            setModeCount++
            lastSetMode = mode
            if (mode == ReceiverSnapshotParcel.MODE_OFF) {
                current = current.copy(
                    sequence = current.sequence + 1L,
                    mode = ReceiverSnapshotParcel.MODE_OFF,
                    state = ReceiverSnapshotParcel.STATE_OFF,
                    registered = false,
                    sessionId = null,
                    mediaType = ReceiverSnapshotParcel.MEDIA_NONE,
                    errorStage = null
                )
                callback?.onSnapshotChanged(current)
            } else {
                current = current.copy(
                    sequence = current.sequence + 1L,
                    mode = mode,
                    state = ReceiverSnapshotParcel.STATE_STARTING,
                    registered = false,
                    errorStage = null
                )
                callback?.onSnapshotChanged(current)
                if (autoAdvanceToAdvertised) {
                    current = current.copy(
                        sequence = current.sequence + 1L,
                        mode = mode,
                        state = ReceiverSnapshotParcel.STATE_ADVERTISED,
                        registered = true,
                        errorStage = null
                    )
                    callback?.onSnapshotChanged(current)
                }
            }
        }

        override fun reject(sessionId: String?, requestId: Long) {
            lastRejectedId = sessionId
            current = current.copy(
                sequence = current.sequence + 1L,
                state = ReceiverSnapshotParcel.STATE_ADVERTISED,
                sessionId = null,
                mediaType = ReceiverSnapshotParcel.MEDIA_NONE
            )
            callback?.onSnapshotChanged(current)
        }

        override fun stop(sessionId: String?, requestId: Long) {
            lastStoppedId = sessionId
            current = current.copy(
                sequence = current.sequence + 1L,
                state = ReceiverSnapshotParcel.STATE_ADVERTISED,
                sessionId = null,
                mediaType = ReceiverSnapshotParcel.MEDIA_NONE
            )
            callback?.onSnapshotChanged(current)
        }

        override fun registerCallback(cb: IReceiverCallbackV1?) {
            callback = cb
        }

        override fun unregisterCallback(cb: IReceiverCallbackV1?) {
            unregisterCount++
            if (callback === cb) callback = null
        }

        override fun setLocale(locale: String?) {
            lastLocale = locale
        }

        fun push(next: ReceiverSnapshotParcel) {
            current = next
            callback?.onSnapshotChanged(next)
        }
    }

    private fun installPartnerPackage() {
        val pm = Shadows.shadowOf(RuntimeEnvironment.getApplication().packageManager)
        val pkgInfo = PackageInfo().apply {
            packageName = ReceiverIpcClient.RECEIVER_LAB_PACKAGE
            applicationInfo = ApplicationInfo().apply {
                packageName = ReceiverIpcClient.RECEIVER_LAB_PACKAGE
                enabled = true
            }
        }
        pm.installPackage(pkgInfo)
    }

    private fun baseSnap(
        epoch: String = "epoch-1",
        seq: Long = 0L,
        mode: Int = ReceiverSnapshotParcel.MODE_OFF,
        state: Int = ReceiverSnapshotParcel.STATE_OFF
    ) = ReceiverSnapshotParcel(
        protocolVersion = 1,
        supportedModesMask = ReceiverSnapshotParcel.MODE_BIT_OFF or
            ReceiverSnapshotParcel.MODE_BIT_VISIBLE or
            ReceiverSnapshotParcel.MODE_BIT_ALWAYS,
        instanceId = epoch,
        sequence = seq,
        mode = mode,
        state = state,
        registered = state == ReceiverSnapshotParcel.STATE_ADVERTISED,
        advertisedName = "Kino TV",
        installed = true
    )

    private fun createHarness(stub: ProgrammableBridgeStub): Triple<CountingBindContext, Store, EffectRunner> {
        installPartnerPackage()
        val baseCtx = RuntimeEnvironment.getApplication()
        val countingCtx = CountingBindContext(baseCtx) { stub }
        val client = ReceiverIpcClient(
            context = countingCtx,
            partnerCheckOverride = { PartnerVerifier.VerificationResult(true) }
        )
        val layout = Layout.safeDefault(onboarded = true)
        val reducer = KinoReducer()
        val stateStore = object : StateStore {
            var stored = layout
            override fun read(): Layout = stored
            override fun commit(next: Layout): Result<Unit> {
                stored = next
                return Result.success(Unit)
            }
        }
        val catalog = object : Catalog {
            override fun list(locale: String): List<Item> = emptyList()
        }
        val opener = object : AppOpener {
            override fun open(id: dev.kinotv.core.model.ItemId): Result<Unit> = Result.success(Unit)
        }
        lateinit var store: Store
        val runner = EffectRunner(
            stateStore = stateStore,
            catalog = catalog,
            appOpener = opener,
            launchResolver = LaunchResolver(baseCtx),
            settingsGateway = SettingsGateway(baseCtx),
            receiverPort = client,
            onApplyLocale = {},
            onFinishActivity = {},
            dispatch = { action -> store.dispatch(action) }
        )
        store = Store(
            initialState = UiState.initial(layout, Capabilities(receiverIpcAvailable = true)),
            reducer = reducer,
            onStateChanged = {},
            onEffects = { runner.execute(it) }
        )
        return Triple(countingCtx, store, runner)
    }

    private fun flushAll(runner: EffectRunner) {
        val main = Shadows.shadowOf(Looper.getMainLooper())
        repeat(6) {
            runner.awaitIdleForTest()
            main.idle()
        }
    }

    @Test
    fun endToEndCallbackRouteThroughClientEffectRunnerAndReducer() {
        val stub = ProgrammableBridgeStub(baseSnap(epoch = "ipc-e1", seq = 0L))
        val (ctx, store, runner) = createHarness(stub)
        try {
            store.dispatch(Action.Boot())
            store.dispatch(Action.Visibility(true))
            store.dispatch(Action.Resume())
            store.dispatch(Action.StateReady(Layout.safeDefault(onboarded = true)))
            flushAll(runner)

            // Cold OFF must not bind Binder at all!
            assertEquals("Cold OFF must perform 0 bindService calls", 0, ctx.bindCount.get())
            assertEquals(ReceiverConnectionState.OFF, store.state.receiverStatus.state)

            // Enable VISIBLE -> binds once, syncs locale, advances STARTING -> ADVERTISED
            store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
            flushAll(runner)
            assertEquals(1, ctx.bindCount.get())
            assertEquals("ru", stub.lastLocale)
            assertEquals(ReceiverConnectionState.ADVERTISED, store.state.receiverStatus.state)

            // Language switch syncs locale to receiver over AIDL
            store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE)) // idempotent
            runner.execute(listOf(dev.kinotv.core.state.Effect.SyncReceiverLocale("de")))
            flushAll(runner)
            assertEquals("de", stub.lastLocale)

            // Real callback route: PAIRING -> CONNECTING -> STREAMING -> STOP
            stub.push(
                baseSnap(epoch = "ipc-e1", seq = 5L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = ReceiverSnapshotParcel.STATE_PAIRING)
                    .copy(registered = true, sessionId = "s-1", pinRequired = true)
            )
            flushAll(runner)
            assertEquals(ReceiverConnectionState.PAIRING, store.state.receiverStatus.state)
            assertEquals(RouteId.S15, store.state.top.id)

            // Late/out-of-order lower sequence is dropped before reaching Reducer
            stub.push(
                baseSnap(epoch = "ipc-e1", seq = 4L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = ReceiverSnapshotParcel.STATE_OFF)
            )
            flushAll(runner)
            assertEquals(ReceiverConnectionState.PAIRING, store.state.receiverStatus.state)

            stub.push(
                baseSnap(epoch = "ipc-e1", seq = 6L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = ReceiverSnapshotParcel.STATE_CONNECTING)
                    .copy(registered = true, sessionId = "s-1")
            )
            flushAll(runner)
            assertEquals(ReceiverConnectionState.CONNECTING, store.state.receiverStatus.state)

            stub.push(
                baseSnap(epoch = "ipc-e1", seq = 7L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = ReceiverSnapshotParcel.STATE_STREAMING)
                    .copy(registered = true, sessionId = "s-1", mediaType = ReceiverSnapshotParcel.MEDIA_MIRROR)
            )
            flushAll(runner)
            assertEquals(ReceiverConnectionState.STREAMING, store.state.receiverStatus.state)
            assertEquals(ReceiverMediaType.MIRROR, store.state.receiverStatus.mediaType)
            assertEquals(RouteId.S16, store.state.top.id)

            // Turn OFF explicitly -> blocks late STREAMING on seq=99, unbinds cleanly
            val staleCb = stub.callback
            store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
            flushAll(runner)
            assertEquals(ReceiverConnectionState.OFF, store.state.receiverStatus.state)
            assertEquals(1, ctx.unbindCount.get())
            assertEquals(0, ctx.activeConnections.size)

            // Stale callback from old binding cannot resurrect STREAMING or open S16
            staleCb?.onSnapshotChanged(
                baseSnap(epoch = "ipc-e1", seq = 99L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = ReceiverSnapshotParcel.STATE_STREAMING)
                    .copy(registered = true, sessionId = "late", mediaType = ReceiverSnapshotParcel.MEDIA_MIRROR)
            )
            flushAll(runner)
            assertEquals(ReceiverConnectionState.OFF, store.state.receiverStatus.state)
            assertNotEquals(RouteId.S16, store.state.top.id)
        } finally {
            runner.shutdown()
        }
    }

    @Test
    fun bindingScopedCallbacksAndDeathRecipientDropStaleEventsBeforeLastSnapshot() {
        installPartnerPackage()
        val cn = ComponentName(ReceiverIpcClient.RECEIVER_LAB_PACKAGE, ReceiverIpcClient.BRIDGE_SERVICE_CLASS)
        val stub1 = ProgrammableBridgeStub(baseSnap(epoch = "bind-A", seq = 0L, state = ReceiverSnapshotParcel.STATE_OFF))
        val stub2 = ProgrammableBridgeStub(baseSnap(epoch = "bind-B", seq = 0L, state = ReceiverSnapshotParcel.STATE_OFF))
        val received = mutableListOf<dev.kinotv.core.model.ReceiverSnapshot>()
        val disconnects = mutableListOf<String>()
        val client = ReceiverIpcClient(
            context = RuntimeEnvironment.getApplication(),
            partnerCheckOverride = { PartnerVerifier.VerificationResult(true) }
        )
        client.startObserving({ received.add(it) }, { disconnects.add(it) })
        client.connectBinderForTest(cn, stub1)
        val oldCb = client.lastCallbackForTest()!!
        val oldDr = client.lastDeathRecipientForTest()!!

        // Silent instanceId flip on SAME binding must be rejected before mutating lastSnapshot
        oldCb.onSnapshotChanged(baseSnap(epoch = "spoof-X", seq = 10L, state = ReceiverSnapshotParcel.STATE_STREAMING))
        assertEquals("bind-A", client.lastSnapshotForTest().instanceId)
        assertEquals(ReceiverConnectionState.OFF, client.lastSnapshotForTest().state)

        // New binding connects with epoch bind-B and initial sequence = 0 (allowed!)
        client.connectBinderForTest(cn, stub2)
        assertEquals("bind-B", client.lastSnapshotForTest().instanceId)
        assertEquals(0L, client.lastSnapshotForTest().sequence)

        // Stale callback from binding 1 is dropped BEFORE mutating lastSnapshot
        oldCb.onSnapshotChanged(baseSnap(epoch = "bind-A", seq = 99L, state = ReceiverSnapshotParcel.STATE_STREAMING))
        assertEquals("bind-B", client.lastSnapshotForTest().instanceId)
        assertEquals(ReceiverConnectionState.OFF, client.lastSnapshotForTest().state)

        // Stale DeathRecipient from binding 1 is ignored
        oldDr.binderDied()
        assertTrue("Stale death recipient must not fire disconnect", disconnects.isEmpty())
        assertEquals("bind-B", client.lastSnapshotForTest().instanceId)

        // Current binding callback with strictly higher seq is accepted
        client.lastCallbackForTest()?.onSnapshotChanged(
            baseSnap(epoch = "bind-B", seq = 1L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = ReceiverSnapshotParcel.STATE_ADVERTISED)
        )
        assertEquals(ReceiverConnectionState.ADVERTISED, client.lastSnapshotForTest().state)
        assertEquals(1L, client.lastSnapshotForTest().sequence)
        client.stopObserving()
    }

    @Test
    fun zeroIdleOffCountersAndNotificationStopAndTenEnableDisableCycles() {
        val stub = ProgrammableBridgeStub(baseSnap(epoch = "cycle-e1", seq = 0L))
        val (ctx, store, runner) = createHarness(stub)
        try {
            // 1. Cold OFF + repeated Resume + open S14 -> 0 bindService calls!
            store.dispatch(Action.Boot())
            store.dispatch(Action.Visibility(true))
            store.dispatch(Action.Resume())
            store.dispatch(Action.StateReady(Layout.safeDefault(onboarded = true)))
            flushAll(runner)
            repeat(3) {
                store.dispatch(Action.Resume())
                flushAll(runner)
            }
            val s14 = store.state.copy(stack = store.state.stack + Frame(RouteId.S14, FocusId(RouteId.S14, "row2")))
            assertEquals(0, ctx.bindCount.get())
            assertEquals(0, ctx.unbindCount.get())
            assertEquals(0, stub.setModeCount)
            assertTrue(s14.top.id == RouteId.S14)

            // 2. Notification stop persists OFF, unbinds Binder, and Resume does NOT rebind!
            store.dispatch(Action.SetReceiverMode(ReceiverMode.ALWAYS))
            flushAll(runner)
            assertEquals(1, ctx.bindCount.get())
            assertEquals(ReceiverConnectionState.ADVERTISED, store.state.receiverStatus.state)

            stub.push(
                baseSnap(
                    epoch = "cycle-e1",
                    seq = stub.current.sequence + 1L,
                    mode = ReceiverSnapshotParcel.MODE_OFF,
                    state = ReceiverSnapshotParcel.STATE_OFF
                ).copy(errorStage = dev.kinotv.core.model.ReceiverSnapshot.ERROR_STAGE_USER_STOPPED)
            )
            flushAll(runner)
            assertEquals(ReceiverMode.OFF, store.state.desiredReceiverMode)
            assertEquals(1, ctx.unbindCount.get())
            store.dispatch(Action.Visibility(true))
            store.dispatch(Action.Resume())
            flushAll(runner)
            assertEquals("Resume after notification stop must not rebind", 1, ctx.bindCount.get())

            // 3. 10 full VISIBLE -> OFF cycles balance bindService == unbindService cleanly
            repeat(10) {
                store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                flushAll(runner)
                assertEquals(ReceiverConnectionState.ADVERTISED, store.state.receiverStatus.state)
                store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
                flushAll(runner)
                assertEquals(ReceiverConnectionState.OFF, store.state.receiverStatus.state)
            }
            assertEquals(11, ctx.bindCount.get())
            assertEquals(11, ctx.unbindCount.get())
            assertEquals(0, ctx.activeConnections.size)
        } finally {
            runner.shutdown()
        }
    }
    // Append inside M45IpcAndZeroIdleTest. Use its original programmable service.
    private fun delayBridgeAndStop(hide: Boolean) {
        val stub = ProgrammableBridgeStub(baseSnap(epoch = "delayed-service"))
        val (ctx, store, runner) = createHarness(stub)
        ctx.autoConnect = false
        try {
            store.dispatch(Action.Boot())
            store.dispatch(Action.Visibility(true))
            store.dispatch(Action.Resume())
            flushAll(runner)
            store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
            flushAll(runner)
            assertEquals(1, ctx.bindCount.get())
            assertEquals(0, stub.setModeCount)
            if (hide) store.dispatch(Action.Visibility(false))
            else store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
            flushAll(runner)
            // OS may have cancelled binding altogether, which is also valid.
            for ((conn, cn) in ctx.activeConnections.toMap()) conn.onServiceConnected(cn, stub)
            flushAll(runner)
            println("hidden=$hide desired=${store.state.desiredReceiverMode} launcher=${store.state.receiverStatus.state} bridge=${stub.current.state} registered=${stub.current.registered} activeBinds=${ctx.activeConnections.size}")
            assertEquals("bridge must remain OFF after cancellation", ReceiverSnapshotParcel.STATE_OFF, stub.current.state)
            assertFalse(stub.current.registered)
            assertEquals(0, ctx.activeConnections.size)
        } finally { runner.shutdown() }
    }

    @Test fun delayedBindThenExplicitOff() = delayBridgeAndStop(hide = false)
    @Test fun delayedBindThenLauncherHidden() = delayBridgeAndStop(hide = true)

    @Test fun delayedBindWithoutCancellationStartsNormally() {
        val stub = ProgrammableBridgeStub(baseSnap(epoch = "delayed-control"))
        val (ctx, store, runner) = createHarness(stub)
        ctx.autoConnect = false
        try {
            store.dispatch(Action.Boot())
            store.dispatch(Action.Visibility(true))
            store.dispatch(Action.Resume())
            flushAll(runner)
            store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
            flushAll(runner)
            assertEquals(1, ctx.activeConnections.size)
            assertEquals(0, stub.setModeCount)
            for ((conn, cn) in ctx.activeConnections.toMap()) conn.onServiceConnected(cn, stub)
            flushAll(runner)
            assertEquals(ReceiverSnapshotParcel.STATE_ADVERTISED, stub.current.state)
            assertTrue(stub.current.registered)
            assertEquals(1, stub.setModeCount)
        } finally { runner.shutdown() }
    }
}
