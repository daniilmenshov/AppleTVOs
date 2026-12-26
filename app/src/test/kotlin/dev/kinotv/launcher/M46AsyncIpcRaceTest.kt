package dev.kinotv.launcher

import dev.kinotv.receiver.lab.engine.ReceiverEngineController as Engine
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverMode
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.ArrayDeque
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic M4.6 async IPC race tests using a manually controlled executor (zero blind sleeps):
 * - 10x repetitions of all 3 delayed-bind scenarios with full command history verification.
 * - Return to KinoTV restores VISIBLE once after hidden pause; explicit OFF restores nothing.
 * - VISIBLE -> OFF -> VISIBLE, ALWAYS -> OFF before bind, stale callback after new bind.
 * - Active PAIRING/CONNECTING/STREAMING preserved when Launcher hides.
 * - Race immediately after extracting pending command (beforeRemoteSetModeForTest) + compensating stop.
 * - Real PackageManager re-detection (MISSING -> installed -> uninstalled -> reinstalled) with 0 binds in OFF.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class M46AsyncIpcRaceTest {

    private class ManualExecutor : AbstractExecutorService() {
        private val queue = ArrayDeque<Runnable>()
        private var shutdown = false

        override fun execute(command: Runnable) {
            if (!shutdown) queue.addLast(command)
        }

        fun runAll() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }

        override fun shutdown() { shutdown = true }
        override fun shutdownNow(): MutableList<Runnable> {
            shutdown = true
            val rem = queue.toMutableList()
            queue.clear()
            return rem
        }
        override fun isShutdown(): Boolean = shutdown
        override fun isTerminated(): Boolean = shutdown && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = isTerminated
    }

    private class CountingBindContext(
        base: Context,
        var autoConnect: Boolean = false
    ) : ContextWrapper(base) {
        val bindCount = AtomicInteger(0)
        val unbindCount = AtomicInteger(0)
        val activeConnections = linkedMapOf<ServiceConnection, ComponentName>()
        val bindHistory = mutableListOf<ServiceConnection>()
        var stubProvider: (() -> IReceiverV1.Stub)? = null

        override fun getApplicationContext(): Context = this

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            bindCount.incrementAndGet()
            val cn = service.component ?: ComponentName(
                ReceiverIpcClient.RECEIVER_LAB_PACKAGE,
                ReceiverIpcClient.BRIDGE_SERVICE_CLASS
            )
            activeConnections[conn] = cn
            bindHistory.add(conn)
            if (autoConnect) {
                stubProvider?.invoke()?.let { conn.onServiceConnected(cn, it) }
            }
            return true
        }

        override fun unbindService(conn: ServiceConnection) {
            unbindCount.incrementAndGet()
            activeConnections.remove(conn)
        }
    }

    private class HistoryBridgeStub(
        var current: ReceiverSnapshotParcel
    ) : IReceiverV1.Stub() {
        var callback: IReceiverCallbackV1? = null
        val setModeHistory = mutableListOf<Int>()
        var engine: Engine? = null
        var onSetMode: ((Int, Long) -> Unit)? = null

        override fun getVersion(): Int = ReceiverSnapshotParcel.PROTOCOL_VERSION_MAJOR
        override fun getSnapshot(): ReceiverSnapshotParcel = current

        override fun setMode(mode: Int, requestId: Long) {
            setModeHistory.add(mode)
            onSetMode?.invoke(mode, requestId)
            engine?.let { it.setMode(mode, requestId); return }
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
                    state = ReceiverSnapshotParcel.STATE_ADVERTISED,
                    registered = true,
                    errorStage = null
                )
                callback?.onSnapshotChanged(current)
            }
        }

        override fun reject(sessionId: String?, requestId: Long) {}
        override fun stop(sessionId: String?, requestId: Long) {}
        override fun registerCallback(cb: IReceiverCallbackV1?) { callback = cb }
        override fun unregisterCallback(cb: IReceiverCallbackV1?) {
            if (callback === cb) callback = null
        }
        override fun setLocale(locale: String?) {}

        fun push(next: ReceiverSnapshotParcel) {
            current = next
            callback?.onSnapshotChanged(next)
        }
    }

    private class Harness(
        val ctx: CountingBindContext,
        val client: ReceiverIpcClient,
        val store: Store,
        val runner: EffectRunner,
        val ioExec: ManualExecutor,
        val catExec: ManualExecutor
    ) {
        fun drain() {
            val main = Shadows.shadowOf(Looper.getMainLooper())
            repeat(12) {
                main.idle()
                ioExec.runAll()
                catExec.runAll()
                main.idle()
            }
        }
    }

    private fun setPartnerInstalled(installed: Boolean) {
        val pm = Shadows.shadowOf(RuntimeEnvironment.getApplication().packageManager)
        if (installed) {
            pm.installPackage(PackageInfo().apply {
                packageName = ReceiverIpcClient.RECEIVER_LAB_PACKAGE
                applicationInfo = ApplicationInfo().apply {
                    packageName = ReceiverIpcClient.RECEIVER_LAB_PACKAGE
                    enabled = true
                }
            })
        } else {
            try {
                pm.removePackage(ReceiverIpcClient.RECEIVER_LAB_PACKAGE)
            } catch (_: Exception) {
                // Already removed
            }
        }
    }

    private fun baseSnap(
        epoch: String = "e1",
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

    private fun createHarness(
        stub: HistoryBridgeStub,
        autoConnect: Boolean = false,
        layout: Layout = Layout.safeDefault(onboarded = true),
        sigAllowed: () -> Boolean = { true }
    ): Harness {
        setPartnerInstalled(true)
        val baseCtx = RuntimeEnvironment.getApplication()
        val ctx = CountingBindContext(baseCtx, autoConnect = autoConnect).apply {
            stubProvider = { stub }
        }
        val client = ReceiverIpcClient(
            context = ctx,
            partnerCheckOverride = {
                if (sigAllowed()) PartnerVerifier.VerificationResult(true)
                else PartnerVerifier.VerificationResult(false, "signature_mismatch")
            }
        )
        val ioExec = ManualExecutor()
        val catExec = ManualExecutor()
        val stateStore = object : StateStore {
            var stored = layout
            override fun read(): Layout = stored
            override fun commit(next: Layout): Result<Unit> {
                stored = next
                return Result.success(Unit)
            }
        }
        val catalog = object : Catalog {
            override fun list(locale: String) = emptyList<dev.kinotv.core.model.Item>()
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
            dispatch = { store.dispatch(it) },
            ioExecutor = ioExec,
            catalogExecutor = catExec
        )
        store = Store(
            initialState = UiState.initial(layout, Capabilities(receiverIpcAvailable = true)),
            reducer = KinoReducer(),
            onStateChanged = {},
            onEffects = { runner.execute(it) }
        )
        return Harness(ctx, client, store, runner, ioExec, catExec)
    }

    @Test
    fun delayedBindScenariosPassTenTimesWithCleanCommandHistoryAndRestoreOnce() {
        val cn = ComponentName(ReceiverIpcClient.RECEIVER_LAB_PACKAGE, ReceiverIpcClient.BRIDGE_SERVICE_CLASS)
        repeat(10) { iter ->
            // 1. Explicit OFF before delayed connect: 0 start commands ever sent
            run {
                val stub = HistoryBridgeStub(baseSnap("off-$iter"))
                val h = createHarness(stub, autoConnect = false)
                try {
                    h.store.dispatch(Action.Boot())
                    h.store.dispatch(Action.Visibility(true))
                    h.store.dispatch(Action.Resume())
                    h.drain()
                    h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                    h.drain()
                    assertEquals(1, h.ctx.bindCount.get())
                    assertTrue(stub.setModeHistory.isEmpty())

                    val oldConn = h.ctx.bindHistory.single()
                    h.store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
                    h.drain()
                    // Late OS connect on cancelled ServiceConnection must be ignored
                    oldConn.onServiceConnected(cn, stub)
                    h.drain()

                    assertTrue("No MODE_VISIBLE may leak after OFF: ${stub.setModeHistory}", stub.setModeHistory.isEmpty())
                    assertEquals(ReceiverSnapshotParcel.STATE_OFF, stub.current.state)
                    assertFalse(stub.current.registered)
                    assertEquals(0, h.ctx.activeConnections.size)

                    // Returning to KinoTV after explicit OFF must restore NOTHING
                    h.store.dispatch(Action.Visibility(false))
                    h.store.dispatch(Action.Visibility(true))
                    h.store.dispatch(Action.Resume())
                    h.drain()
                    assertTrue(stub.setModeHistory.isEmpty())
                    assertEquals(1, h.ctx.bindCount.get())
                } finally {
                    h.runner.shutdown()
                }
            }

            // 2. Hidden in VISIBLE before delayed connect: 0 start commands, restores ONCE on return
            run {
                val stub = HistoryBridgeStub(baseSnap("hid-$iter"))
                val h = createHarness(stub, autoConnect = false)
                try {
                    h.store.dispatch(Action.Boot())
                    h.store.dispatch(Action.Visibility(true))
                    h.store.dispatch(Action.Resume())
                    h.drain()
                    h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                    h.drain()
                    val oldConn = h.ctx.bindHistory.single()
                    h.store.dispatch(Action.Visibility(false))
                    h.drain()
                    oldConn.onServiceConnected(cn, stub)
                    h.drain()

                    assertTrue("No MODE_VISIBLE may leak after hide: ${stub.setModeHistory}", stub.setModeHistory.isEmpty())
                    assertEquals(ReceiverSnapshotParcel.STATE_OFF, stub.current.state)
                    assertEquals(0, h.ctx.activeConnections.size)
                    assertEquals(ReceiverMode.VISIBLE, h.store.state.desiredReceiverMode)

                    // Return to KinoTV restores VISIBLE exactly once
                    h.store.dispatch(Action.Visibility(true))
                    h.store.dispatch(Action.Resume())
                    h.drain()
                    h.ctx.activeConnections.toMap().forEach { (c, name) -> c.onServiceConnected(name, stub) }
                    h.drain()
                    assertEquals(listOf(ReceiverSnapshotParcel.MODE_VISIBLE), stub.setModeHistory)
                    assertEquals(ReceiverSnapshotParcel.STATE_ADVERTISED, stub.current.state)
                    assertTrue(stub.current.registered)
                } finally {
                    h.runner.shutdown()
                }
            }

            // 3. Control: delayed connect without cancellation starts VISIBLE exactly once
            run {
                val stub = HistoryBridgeStub(baseSnap("ctl-$iter"))
                val h = createHarness(stub, autoConnect = false)
                try {
                    h.store.dispatch(Action.Boot())
                    h.store.dispatch(Action.Visibility(true))
                    h.store.dispatch(Action.Resume())
                    h.drain()
                    h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                    h.drain()
                    h.ctx.activeConnections.toMap().forEach { (c, name) -> c.onServiceConnected(name, stub) }
                    h.drain()
                    assertEquals(listOf(ReceiverSnapshotParcel.MODE_VISIBLE), stub.setModeHistory)
                    assertEquals(ReceiverSnapshotParcel.STATE_ADVERTISED, stub.current.state)
                } finally {
                    h.runner.shutdown()
                }
            }
        }
    }

    @Test
    fun visibleOffVisibleAlwaysOffBeforeBindAndStaleCallbackAfterNewBind() {
        val cn = ComponentName(ReceiverIpcClient.RECEIVER_LAB_PACKAGE, ReceiverIpcClient.BRIDGE_SERVICE_CLASS)
        // VISIBLE -> OFF -> VISIBLE before executor drains drops intermediate commands
        run {
            val stub = HistoryBridgeStub(baseSnap("vov-1"))
            val h = createHarness(stub, autoConnect = false)
            try {
                h.store.dispatch(Action.Boot())
                h.store.dispatch(Action.Visibility(true))
                h.store.dispatch(Action.Resume())
                h.drain()
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                h.drain()
                assertEquals(1, h.ctx.activeConnections.size)
                h.ctx.activeConnections.toMap().forEach { (c, name) -> c.onServiceConnected(name, stub) }
                h.drain()
                assertEquals(listOf(ReceiverSnapshotParcel.MODE_VISIBLE), stub.setModeHistory)
                assertEquals(ReceiverSnapshotParcel.STATE_ADVERTISED, stub.current.state)

                // Old callback from cancelled/replaced binding must not mutate new binding
                val firstCb = stub.callback!!
                val stub2 = HistoryBridgeStub(baseSnap("vov-2"))
                h.client.connectBinderForTest(cn, stub2)
                h.drain()
                firstCb.onSnapshotChanged(
                    baseSnap("vov-1", seq = 99L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = ReceiverSnapshotParcel.STATE_STREAMING)
                        .copy(registered = true, sessionId = "old-s")
                )
                h.drain()
                assertEquals("vov-2", h.store.state.receiverStatus.instanceId)
                assertFalse(h.store.state.receiverStatus.state == ReceiverConnectionState.STREAMING)
            } finally {
                h.runner.shutdown()
            }
        }

        // ALWAYS -> OFF before bind sends zero start commands
        run {
            val stub = HistoryBridgeStub(baseSnap("aoff-1"))
            val h = createHarness(stub, autoConnect = false)
            try {
                h.store.dispatch(Action.Boot())
                h.store.dispatch(Action.Visibility(true))
                h.store.dispatch(Action.Resume())
                h.drain()
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.ALWAYS))
                h.drain()
                val conn = h.ctx.bindHistory.single()
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
                h.drain()
                conn.onServiceConnected(cn, stub)
                h.drain()
                assertTrue(stub.setModeHistory.isEmpty())
                assertEquals(ReceiverSnapshotParcel.STATE_OFF, stub.current.state)
                assertEquals(0, h.ctx.activeConnections.size)
            } finally {
                h.runner.shutdown()
            }
        }
    }

    @Test
    fun raceAfterPendingExtractionAbortsStartAndLateCancellationSendsCompensatingStop() {
        // 1. Cancel right after pending command extraction, BEFORE remote.setMode -> aborted cleanly (0 calls)
        run {
            val stub = HistoryBridgeStub(baseSnap("ext-abort"))
            val h = createHarness(stub, autoConnect = false)
            try {
                h.store.dispatch(Action.Boot())
                h.store.dispatch(Action.Visibility(true))
                h.store.dispatch(Action.Resume())
                h.drain()
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                h.drain()

                var fired = false
                h.client.beforeRemoteSetModeForTest = { mode, _ ->
                    if (!fired && mode == ReceiverMode.VISIBLE) {
                        fired = true
                        h.client.updateIntent(ReceiverMode.OFF, 999L)
                    }
                }
                h.ctx.activeConnections.toMap().forEach { (c, name) -> c.onServiceConnected(name, stub) }
                h.drain()
                assertFalse("Aborted extraction must not send MODE_VISIBLE: ${stub.setModeHistory}", ReceiverSnapshotParcel.MODE_VISIBLE in stub.setModeHistory)
                assertEquals(listOf(ReceiverSnapshotParcel.MODE_OFF), stub.setModeHistory)
                assertEquals(ReceiverSnapshotParcel.STATE_OFF, stub.current.state)
            } finally {
                h.runner.shutdown()
            }
        }

        // 2. Start already entered remote.setMode when OFF arrives -> compensating MODE_OFF sent immediately
        run {
            val stub = HistoryBridgeStub(baseSnap("comp-stop"))
            val h = createHarness(stub, autoConnect = false)
            try {
                h.store.dispatch(Action.Boot())
                h.store.dispatch(Action.Visibility(true))
                h.store.dispatch(Action.Resume())
                h.drain()
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                h.drain()

                var injected = false
                stub.onSetMode = { mode, _ ->
                    if (!injected && mode == ReceiverSnapshotParcel.MODE_VISIBLE) {
                        injected = true
                        h.store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
                    }
                }
                h.ctx.activeConnections.toMap().forEach { (c, name) -> c.onServiceConnected(name, stub) }
                h.drain()
                assertEquals(
                    listOf(ReceiverSnapshotParcel.MODE_VISIBLE, ReceiverSnapshotParcel.MODE_OFF),
                    stub.setModeHistory
                )
                assertEquals(ReceiverSnapshotParcel.STATE_OFF, stub.current.state)
                assertFalse(stub.current.registered)
                assertEquals(0, h.ctx.activeConnections.size)
            } finally {
                h.runner.shutdown()
            }
        }
    }

    @Test
    fun activeSessionPreservedOnLauncherHideAndRedetectionUsesZeroBindsInOff() {
        // Active session (PAIRING / CONNECTING / STREAMING) survives Visibility(false)
        for (sessionState in listOf(
            ReceiverSnapshotParcel.STATE_PAIRING,
            ReceiverSnapshotParcel.STATE_CONNECTING,
            ReceiverSnapshotParcel.STATE_STREAMING
        )) {
            val stub = HistoryBridgeStub(baseSnap("sess-$sessionState"))
            val h = createHarness(stub, autoConnect = true)
            try {
                h.store.dispatch(Action.Boot())
                h.store.dispatch(Action.Visibility(true))
                h.store.dispatch(Action.Resume())
                h.drain()
                h.store.dispatch(Action.SetReceiverMode(ReceiverMode.VISIBLE))
                h.drain()
                stub.push(
                    baseSnap("sess-$sessionState", seq = 5L, mode = ReceiverSnapshotParcel.MODE_VISIBLE, state = sessionState)
                        .copy(registered = true, sessionId = "s-active")
                )
                h.drain()
                h.store.dispatch(Action.Visibility(false))
                h.drain()
                assertEquals(listOf(ReceiverSnapshotParcel.MODE_VISIBLE), stub.setModeHistory)
                assertEquals(sessionState, stub.current.state)
            } finally {
                h.runner.shutdown()
            }
        }

        // PackageManager re-detection: MISSING -> installed -> bad signature -> fixed -> 0 binds in OFF
        var sigOk = true
        val stub = HistoryBridgeStub(baseSnap("pm-e1"))
        val h = createHarness(stub, autoConnect = false, sigAllowed = { sigOk })
        try {
            setPartnerInstalled(false)
            h.store.dispatch(Action.Boot())
            h.store.dispatch(Action.Visibility(true))
            h.store.dispatch(Action.Resume())
            h.drain()
            assertEquals(ReceiverConnectionState.MISSING, h.store.state.receiverStatus.state)

            setPartnerInstalled(true)
            h.store.dispatch(Action.Resume())
            h.drain()
            assertEquals(ReceiverConnectionState.OFF, h.store.state.receiverStatus.state)
            assertTrue(h.store.state.receiverStatus.installed)

            sigOk = false
            h.store.dispatch(Action.PackageChanged(setOf(ReceiverIpcClient.RECEIVER_LAB_PACKAGE)))
            h.drain()
            assertEquals(ReceiverConnectionState.ERROR, h.store.state.receiverStatus.state)

            sigOk = true
            h.store.dispatch(Action.PackageChanged(setOf(ReceiverIpcClient.RECEIVER_LAB_PACKAGE)))
            h.drain()
            assertEquals(ReceiverConnectionState.OFF, h.store.state.receiverStatus.state)
            assertTrue(h.store.state.receiverStatus.installed)
            assertEquals("Cold OFF re-detection must perform 0 bindService calls", 0, h.ctx.bindCount.get())
        } finally {
            setPartnerInstalled(true)
            h.runner.shutdown()
        }
    }
    // Real M4.6 controller and launcher. Hold driver completion while the other
    // process handles STOPPING. No actual network, media or Android services.
    private fun exerciseStop(mode: ReceiverMode, notification: Boolean, hold: Boolean, temporary: Boolean = false) {
        var complete: (() -> Unit)? = null
        var starts = 0
        val engine = Engine(
            driver = object : Engine.EngineDriver {
                override fun start() { starts++ }
                override fun stop() {}
                override fun stop(onStopped: () -> Unit) { complete = onStopped }
                override fun rejectAndRotatePin() {}
                override fun stopSessionAndRotatePin() {}
                override fun acquireSessionWakeLock() {}
                override fun releaseSessionWakeLock() {}
                override fun setAudioMuted(muted: Boolean) {}
                override fun setAudioDucking(ducking: Boolean) {}
            },
            clock = object : Engine.Clock { override fun elapsedMs() = 0L },
            scheduler = object : Engine.Scheduler {
                override fun schedule(key: String, delayMs: Long, task: () -> Unit) {}
                override fun cancel(key: String) {}
                override fun cancelAll() {}
            },
            audioFocus = object : Engine.AudioFocusPort {
                override fun requestFocus(listener: (Engine.FocusEvent) -> Unit) = true
                override fun abandonFocus() {}
            },
            network = object : Engine.NetworkPort { override fun isNetworkAvailable() = true },
            instanceId = "stop-check"
        )
        val stub = HistoryBridgeStub(engine.snapshot())
        stub.engine = engine
        engine.addListener { stub.push(it) }
        val h = createHarness(stub, autoConnect = true)
        try {
            h.store.dispatch(Action.Boot())
            h.store.dispatch(Action.Visibility(true))
            h.store.dispatch(Action.Resume())
            h.drain()
            h.store.dispatch(Action.SetReceiverMode(mode))
            h.drain()
            engine.onEngineAdvertised(7000)
            h.drain()
            assertEquals(ReceiverConnectionState.ADVERTISED, h.store.state.receiverStatus.state)
            assertEquals(1, starts)
            if (mode == ReceiverMode.ALWAYS) {
                h.store.dispatch(Action.Visibility(false))
                h.drain()
            }
            if (temporary) {
                h.store.dispatch(Action.Visibility(false))
                h.drain()
                assertFalse(engine.isServerDesired())
                h.store.dispatch(Action.Visibility(true))
                h.store.dispatch(Action.Resume())
                h.drain()
                checkNotNull(complete).invoke()
                h.drain()
                engine.onEngineAdvertised(7000)
                h.drain()
                assertEquals(2, starts)
                assertEquals(ReceiverMode.VISIBLE, h.store.state.desiredReceiverMode)
                assertEquals(ReceiverConnectionState.ADVERTISED, h.store.state.receiverStatus.state)
                return
            }
            if (notification) engine.stopFromNotification()
            else h.store.dispatch(Action.SetReceiverMode(ReceiverMode.OFF))
            if (hold || !notification) h.drain()
            checkNotNull(complete).invoke()
            h.drain()
            if (engine.isServerDesired()) engine.onEngineAdvertised(7000)
            h.drain()
            h.store.dispatch(Action.Visibility(true))
            h.store.dispatch(Action.Resume())
            h.drain()
            val ui = h.store.state
            println("audit: initial=$mode notice=$notification delayed=$hold commands=${stub.setModeHistory} starts=$starts engineWantsOn=${engine.isServerDesired()} desired=${ui.desiredReceiverMode} screen=${ui.receiverStatus.state}")
            assertEquals("No second start after user stop", 1, starts)
            assertFalse(engine.isServerDesired())
            assertEquals(ReceiverMode.OFF, ui.desiredReceiverMode)
            assertEquals(ReceiverConnectionState.OFF, ui.receiverStatus.state)
            assertFalse(ui.activeLayout.features.receiver)
        } finally { h.runner.shutdown() }
    }

    @Test fun auditTemporaryPauseRestoresOnce() = exerciseStop(ReceiverMode.VISIBLE, false, true, true)
    @Test fun auditNotificationAlways() = exerciseStop(ReceiverMode.ALWAYS, true, true)
    @Test fun auditNotificationVisible() = exerciseStop(ReceiverMode.VISIBLE, true, true)
    @Test fun auditNotificationCompleteEarly() = exerciseStop(ReceiverMode.ALWAYS, true, false)
    @Test fun auditControlLauncherOff() = exerciseStop(ReceiverMode.VISIBLE, false, true)
}
