package dev.kinotv.launcher

import android.os.Handler
import android.os.Looper
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.ports.AppOpener
import dev.kinotv.core.ports.Catalog
import dev.kinotv.core.ports.Clock
import dev.kinotv.core.ports.ReceiverPort
import dev.kinotv.core.ports.StateStore
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Effect
import dev.kinotv.launcher.storage.AtomicStateStore
import dev.kinotv.launcher.storage.ReadStateResult
import dev.kinotv.launcher.storage.StateWriteException
import dev.kinotv.launcher.system.LaunchFailureException
import dev.kinotv.launcher.system.LaunchMetrics
import dev.kinotv.launcher.system.LaunchResolver
import dev.kinotv.launcher.system.PrivacyLog
import dev.kinotv.launcher.system.SettingsGateway
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Executes side effects off the main thread (SPEC §2.1, M4.2/M4.3/M4.6):
 * - Single-thread executor for StateStore writes/reads.
 * - Separate single-thread executor for Catalog queries and receiver control calls.
 * - Synchronous main-thread intent sequencing for SetReceiverMode / RefreshReceiver / DisconnectReceiver.
 * - Callback-driven ReceiverPort observation (zero polling timers).
 * - Main Handler delivery with generation counter to drop stale tasks after pause/destroy.
 */
class EffectRunner(
    private val stateStore: StateStore,
    private val catalog: Catalog,
    private val appOpener: AppOpener,
    private val launchResolver: LaunchResolver,
    private val settingsGateway: SettingsGateway,
    private val receiverPort: ReceiverPort,
    private val onApplyLocale: (String) -> Unit,
    private val onFinishActivity: () -> Unit,
    private val dispatch: (Action) -> Unit,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-io").apply { isDaemon = true }
    },
    private val catalogExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-catalog").apply { isDaemon = true }
    },
    private val readNetworkStatus: () -> dev.kinotv.launcher.system.NetworkStatus = { settingsGateway.readNetworkStatus() },
    private val readHomeActive: () -> Boolean = { settingsGateway.isDefaultHome() || settingsGateway.isHomeAliasEnabled() },
    private val readBootLaunch: () -> Boolean = { settingsGateway.isBootLaunchEnabled() },
    private val getYtMusicStrategy: () -> dev.kinotv.launcher.system.YtMusicStrategy = { dev.kinotv.launcher.system.YtMusicStrategy.AUTO },
    private val cycleYtMusicStrategy: () -> dev.kinotv.launcher.system.YtMusicStrategy = { dev.kinotv.launcher.system.YtMusicStrategy.AUTO },
    private val launchTransitionRunner: (onDispatch: (android.os.Bundle?) -> Unit) -> Unit = { it(null) },
    private val onLaunchFailedVisualReset: () -> Unit = {},
    private val onPickProfilePhoto: (String) -> Unit = {},
    private val onImportCustomFontFromFolder: () -> Unit = {},
    private val onPickCustomFontFile: () -> Unit = {},
    private val onResetCustomFont: () -> Unit = {},
    private val onToggleCoverSource: (String) -> Unit = {},
    private val onImportCoverConfig: () -> Unit = {},
    private val onRefreshDynamicCovers: () -> Unit = {},
    private val onClearCoverCache: () -> Unit = {},
    private val onCycleAerialCategory: () -> Unit = {},
    private val onPickAerialVideoFile: () -> Unit = {},
    private val clock: Clock = Clock { android.os.SystemClock.elapsedRealtime() }
) {
    private val generation = AtomicLong(0L)
    private val statusSequence = AtomicLong(0L)
    private val receiverIntentSeq = AtomicLong(0L)

    private var idleRunnable: Runnable? = null
    private var wallpaperCycleRunnable: Runnable? = null
    private var heroRunnable: Runnable? = null
    private var coverRotationRunnable: Runnable? = null
    private var activeCoverRotationGen: Long = -1L
    private var toastRunnable: Runnable? = null
    private var queryRunnable: Runnable? = null
    private var startTimeoutRunnable: Runnable? = null
    private var pairingTimeoutRunnable: Runnable? = null
    private var connectTimeoutRunnable: Runnable? = null
    private var streamBarHideRunnable: Runnable? = null
    private var sessionReturnGraceRunnable: Runnable? = null
    private val timeoutRunnables = HashMap<Long, Runnable>()
    private val observerLock = Any()
    @Volatile private var observingReceiver = false

    fun execute(effects: List<Effect>) {
        for (effect in effects) {
            when (effect) {
                Effect.LoadState -> runLoadState()
                is Effect.QueryApps -> scheduleCatalogQuery(effect.locale, effect.coalesceMs)
                is Effect.ScheduleHero -> scheduleHero(effect)
                is Effect.Launch -> runLaunch(effect)
                is Effect.LaunchPackage -> runLaunchPackage(effect)
                Effect.OpenSystemSettings -> {
                    val res = settingsGateway.openSystemSettings()
                    if (res.isFailure) {
                        dispatch(Action.SettingsOpenFailed)
                    }
                }
                Effect.OpenWifiSettings -> {
                    val res = settingsGateway.openWifiSettings()
                    if (res.isFailure) {
                        dispatch(Action.SettingsOpenFailed)
                    }
                }
                Effect.OpenBluetoothSettings -> {
                    val res = settingsGateway.openBluetoothSettings()
                    if (res.isFailure) {
                        dispatch(Action.SettingsOpenFailed)
                    }
                }
                Effect.RefreshNetworkStatus -> refreshSystemStatus()
                is Effect.OpenYouTubeMusic -> runOpenYouTubeMusic(effect)
                Effect.CycleYtMusicStrategy -> {
                    val next = cycleYtMusicStrategy()
                    dispatch(Action.YtMusicStrategyChanged(next.prefValue))
                }
                is Effect.OpenBootLaunchSettings -> {
                    if (settingsGateway.openBootLaunchSettings(effect.locale).isFailure) {
                        dispatch(Action.SettingsOpenFailed)
                    }
                }
                is Effect.OpenAppInfo -> launchResolver.openAppInfo(effect.packageName)
                is Effect.OpenBrowserQuery -> {
                    val res = launchResolver.openBrowserQuery(effect.query)
                    if (res.isFailure) {
                        val err = (res.exceptionOrNull() as? LaunchFailureException)?.failure ?: Failure.MissingApp("com.amazon.cloud9")
                        dispatch(Action.LaunchFailed(-1L, err))
                    }
                }
                Effect.OpenExternalReceiver -> {
                    val res = receiverPort.openSettings()
                    if (res.isFailure) {
                        dispatch(Action.LaunchFailed(-1L, Failure.ReceiverFailed()))
                    }
                }
                Effect.OpenReceiverSessionUi -> {
                    val res = receiverPort.openSessionUi()
                    if (res.isFailure) {
                        dispatch(Action.LaunchFailed(-1L, Failure.ReceiverFailed()))
                    }
                }
                is Effect.Persist -> runPersist(effect.next, effect.requestId)
                is Effect.StartIdleTimer -> startIdleTimer(effect.delayMs)
                is Effect.StartWallpaperCycle -> startWallpaperCycle(effect.intervalMs)
                Effect.CancelWork -> cancelTransientWork()
                is Effect.ApplyLocale -> onApplyLocale(effect.locale)
                is Effect.ScheduleLaunchTimeout -> scheduleLaunchTimeout(effect.requestId, effect.delayMs)
                Effect.FinishActivity -> onFinishActivity()
                is Effect.ShowToast -> scheduleToastDismiss(effect.durationMs)
                Effect.RefreshReceiver -> runRefreshReceiver()
                Effect.ProbeReceiver -> runProbeReceiver()
                Effect.DisconnectReceiver -> runDisconnectReceiver()
                is Effect.SyncReceiverLocale -> runSyncReceiverLocale(effect.locale)
                is Effect.SetReceiverMode -> runSetReceiverMode(effect)
                is Effect.RejectReceiverSession -> runRejectSession(effect)
                is Effect.StopReceiverSession -> runStopSession(effect)
                is Effect.ScheduleStartTimeout -> scheduleStartTimeout(effect.delayMs, effect.requestId)
                is Effect.SchedulePairingTimeout -> schedulePairingTimeout(effect.sessionId, effect.delayMs)
                is Effect.ScheduleConnectTimeout -> scheduleConnectTimeout(effect.sessionId, effect.delayMs)
                is Effect.ScheduleStreamBarHide -> scheduleStreamBarHide(effect.delayMs)
                is Effect.ScheduleSessionReturnGrace -> scheduleSessionReturnGrace(effect.delayMs, effect.requestId)
                Effect.CancelReceiverTimers -> cancelReceiverTimers()
                is Effect.PickProfilePhoto -> onPickProfilePhoto(effect.profileId)
                Effect.ImportCustomFontFromFolder -> onImportCustomFontFromFolder()
                Effect.PickCustomFontFile -> onPickCustomFontFile()
                Effect.ResetCustomFont -> onResetCustomFont()
                is Effect.ToggleCoverSource -> onToggleCoverSource(effect.source)
                Effect.ImportCoverConfig -> onImportCoverConfig()
                Effect.RefreshDynamicCovers -> onRefreshDynamicCovers()
                Effect.ClearCoverCache -> onClearCoverCache()
                is Effect.ScheduleCoverRotation -> scheduleCoverRotation(effect.generation, effect.delayMs)
                Effect.CancelCoverRotation -> cancelCoverRotation()
                Effect.CycleAerialCategory -> onCycleAerialCategory()
                Effect.PickAerialVideoFile -> onPickAerialVideoFile()
            }
        }
    }

    private fun ensureObservingReceiver() {
        synchronized(observerLock) {
            if (observingReceiver) return
            observingReceiver = true
        }
        val gen = generation.get()
        receiverPort.startObserving(
            onSnapshot = { snap ->
                mainHandler.post {
                    if (generation.get() == gen) dispatch(Action.ReceiverChanged(snap))
                }
            },
            onDisconnected = { instanceId ->
                mainHandler.post {
                    if (generation.get() == gen) dispatch(Action.ReceiverDisconnected(instanceId))
                }
            }
        )
    }

    private fun runLoadState() {
        val gen = generation.get()
        ioExecutor.execute {
            val action = if (stateStore is AtomicStateStore) {
                when (val res = stateStore.readDetailed()) {
                    is ReadStateResult.Loaded -> Action.StateReady(res.layout)
                    is ReadStateResult.SafeMode -> Action.StateCorrupt(res.failure, res.fallback)
                }
            } else {
                try {
                    Action.StateReady(stateStore.read())
                } catch (_: Exception) {
                    Action.StateCorrupt(Failure.BadLayout("read_error"), Layout.safeDefault(onboarded = true))
                }
            }
            mainHandler.post {
                if (generation.get() == gen) dispatch(action)
            }
        }
    }

    fun refreshSystemStatus() {
        val gen = generation.get()
        val sequence = statusSequence.incrementAndGet()
        catalogExecutor.execute {
            val status = readNetworkStatus()
            val home = readHomeActive()
            val bootLaunch = readBootLaunch()
            mainHandler.post {
                if (generation.get() == gen && statusSequence.get() == sequence) {
                    dispatch(Action.NetworkStatusChanged(status.connected, status.transport))
                    dispatch(Action.HomeStatusChanged(home, bootLaunch))
                }
            }
        }
    }

    private fun scheduleCatalogQuery(locale: String, coalesceMs: Long) {
        queryRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            val gen = generation.get()
            catalogExecutor.execute {
                val action: Action = try {
                    Action.CatalogReady(catalog.list(locale))
                } catch (_: Exception) {
                    PrivacyLog.w("EffectRunner", "Catalog query failed")
                    Action.CatalogFailed(Failure.BadLayout("catalog_query_failed"))
                }
                mainHandler.post {
                    if (generation.get() == gen) dispatch(action)
                }
            }
        }
        queryRunnable = r
        if (coalesceMs > 0L) mainHandler.postDelayed(r, coalesceMs) else r.run()
    }

    private fun runPersist(layout: Layout, requestId: Long) {
        ioExecutor.execute {
            val res = stateStore.commit(layout)
            val action = if (res.isSuccess) {
                Action.Saved(requestId, layout)
            } else {
                val failure = (res.exceptionOrNull() as? StateWriteException)?.failure
                    ?: Failure.BadLayout("save_failed")
                Action.SaveFailed(requestId, failure)
            }
            mainHandler.post { dispatch(action) }
        }
    }

    private fun runLaunch(effect: Effect.Launch) {
        LaunchMetrics.beginLaunch(effect.requestId)
        launchTransitionRunner { options ->
            val res = if (appOpener is LaunchResolver) {
                appOpener.open(effect.itemId, options, effect.requestId)
            } else {
                appOpener.open(effect.itemId)
            }
            if (res.isSuccess) {
                dispatch(Action.LaunchStarted(effect.requestId))
            } else {
                onLaunchFailedVisualReset()
                cancelLaunchTimeout(effect.requestId)
                val failure = (res.exceptionOrNull() as? LaunchFailureException)?.failure
                    ?: Failure.MissingApp(effect.itemId.packageNameOrNull)
                dispatch(Action.LaunchFailed(effect.requestId, failure))
            }
        }
    }

    private fun runLaunchPackage(effect: Effect.LaunchPackage) {
        LaunchMetrics.beginLaunch(effect.requestId)
        launchTransitionRunner { options ->
            val res = launchResolver.openPackage(effect.packageName, options, effect.requestId)
            if (res.isSuccess) {
                dispatch(Action.LaunchStarted(effect.requestId))
            } else {
                onLaunchFailedVisualReset()
                cancelLaunchTimeout(effect.requestId)
                val failure = (res.exceptionOrNull() as? LaunchFailureException)?.failure
                    ?: Failure.MissingApp(effect.packageName)
                dispatch(Action.LaunchFailed(effect.requestId, failure))
            }
        }
    }

    private fun runOpenYouTubeMusic(effect: Effect.OpenYouTubeMusic) {
        LaunchMetrics.beginLaunch(effect.requestId)
        launchTransitionRunner { options ->
            val res = launchResolver.openYouTubeMusic(getYtMusicStrategy(), options, effect.requestId)
            if (res.isSuccess) {
                dispatch(Action.LaunchStarted(effect.requestId))
            } else {
                onLaunchFailedVisualReset()
                cancelLaunchTimeout(effect.requestId)
                val failure = (res.exceptionOrNull() as? LaunchFailureException)?.failure
                    ?: Failure.MissingApp(dev.kinotv.launcher.integration.AppLinks.YOUTUBE_TV_PACKAGE)
                dispatch(Action.LaunchFailed(effect.requestId, failure))
            }
        }
    }

    private fun runProbeReceiver() {
        val gen = generation.get()
        catalogExecutor.execute {
            val snap = receiverPort.probeLocalStatus()
            mainHandler.post {
                if (generation.get() == gen) dispatch(Action.ReceiverChanged(snap))
            }
        }
    }

    private fun runDisconnectReceiver() {
        val disconnectSeq = receiverIntentSeq.get()
        catalogExecutor.execute {
            if (receiverIntentSeq.get() != disconnectSeq) return@execute
            val shouldStop = synchronized(observerLock) {
                if (!observingReceiver) false else {
                    observingReceiver = false
                    true
                }
            }
            if (shouldStop) {
                receiverPort.stopObserving()
            }
        }
    }

    private fun runSyncReceiverLocale(locale: String) {
        catalogExecutor.execute {
            receiverPort.setLocale(locale)
        }
    }

    private fun runRefreshReceiver() {
        val gen = generation.get()
        receiverIntentSeq.incrementAndGet()
        catalogExecutor.execute {
            ensureObservingReceiver()
            val snap = receiverPort.snapshot()
            mainHandler.post {
                if (generation.get() == gen) dispatch(Action.ReceiverChanged(snap))
            }
        }
    }

    private fun runSetReceiverMode(effect: Effect.SetReceiverMode) {
        val gen = generation.get()
        val mySeq = receiverIntentSeq.incrementAndGet()
        // Synchronously publish latest intent on main thread before async executor runs (M4.6 §2)
        receiverPort.updateIntent(effect.mode, effect.requestId)
        catalogExecutor.execute {
            if (receiverIntentSeq.get() != mySeq) return@execute
            if (effect.mode == ReceiverMode.OFF && !observingReceiver) {
                receiverPort.setMode(ReceiverMode.OFF, effect.requestId)
                val probe = receiverPort.probeLocalStatus()
                val snap = if (probe.state == ReceiverConnectionState.OFF) {
                    probe.copy(localStopConfirmed = true)
                } else probe
                mainHandler.post {
                    if (generation.get() == gen && receiverIntentSeq.get() == mySeq) {
                        dispatch(Action.ReceiverChanged(snap))
                    }
                }
                return@execute
            }
            ensureObservingReceiver()
            if (receiverIntentSeq.get() != mySeq) return@execute
            val res = receiverPort.setMode(effect.mode, effect.requestId)
            if (res.isFailure) {
                PrivacyLog.w("EffectRunner", "setMode failed")
                val snap = receiverPort.probeLocalStatus()
                mainHandler.post {
                    if (generation.get() == gen && receiverIntentSeq.get() == mySeq) {
                        dispatch(Action.ReceiverChanged(snap))
                    }
                }
            }
        }
    }

    private fun runRejectSession(effect: Effect.RejectReceiverSession) {
        catalogExecutor.execute {
            receiverPort.reject(effect.sessionId, effect.requestId, effect.reason)
        }
    }

    private fun runStopSession(effect: Effect.StopReceiverSession) {
        catalogExecutor.execute {
            receiverPort.stop(effect.sessionId, effect.requestId)
        }
    }

    private fun scheduleHero(effect: Effect.ScheduleHero) {
        heroRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) {
                dispatch(Action.HeroReady(effect.revision, effect.itemId?.raw ?: "default"))
            }
        }
        heroRunnable = r
        mainHandler.postDelayed(r, effect.delayMs)
    }

    private fun scheduleCoverRotation(rotationGen: Long, delayMs: Long) {
        cancelCoverRotation()
        val gen = generation.get()
        val safeDelay = delayMs.coerceAtLeast(0L)
        activeCoverRotationGen = rotationGen
        val r = Runnable {
            if (activeCoverRotationGen != rotationGen) return@Runnable
            coverRotationRunnable = null
            activeCoverRotationGen = -1L
            if (generation.get() == gen) {
                dispatch(Action.CoverRotationTick(rotationGen, clock.elapsedMs()))
            }
        }
        coverRotationRunnable = r
        mainHandler.postDelayed(r, safeDelay)
    }

    private fun cancelCoverRotation() {
        coverRotationRunnable?.let { mainHandler.removeCallbacks(it) }
        coverRotationRunnable = null
        activeCoverRotationGen = -1L
    }

    private fun startIdleTimer(delayMs: Long) {
        idleRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) {
                dispatch(Action.IdleTimeout)
            }
        }
        idleRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun startWallpaperCycle(intervalMs: Long) {
        wallpaperCycleRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) {
                dispatch(Action.WallpaperCycle)
            }
        }
        wallpaperCycleRunnable = r
        mainHandler.postDelayed(r, intervalMs)
    }

    private fun scheduleStartTimeout(delayMs: Long, requestId: Long) {
        startTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) {
                if (requestId > 0L) {
                    dispatch(Action.ReceiverOperationTimeout(requestId))
                } else {
                    dispatch(Action.StartTimeout)
                }
            }
        }
        startTimeoutRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun schedulePairingTimeout(sessionId: String, delayMs: Long) {
        pairingTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) dispatch(Action.PairingTimeout(sessionId))
        }
        pairingTimeoutRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun scheduleConnectTimeout(sessionId: String, delayMs: Long) {
        connectTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) dispatch(Action.ConnectTimeout(sessionId))
        }
        connectTimeoutRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun scheduleStreamBarHide(delayMs: Long) {
        streamBarHideRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) dispatch(Action.HideStreamBar)
        }
        streamBarHideRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun scheduleSessionReturnGrace(delayMs: Long, requestId: Long) {
        sessionReturnGraceRunnable?.let { mainHandler.removeCallbacks(it) }
        val gen = generation.get()
        val r = Runnable {
            if (generation.get() == gen) dispatch(Action.SessionReturnGraceTimeout(requestId))
        }
        sessionReturnGraceRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelReceiverTimers() {
        startTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        pairingTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        connectTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        streamBarHideRunnable?.let { mainHandler.removeCallbacks(it) }
        sessionReturnGraceRunnable?.let { mainHandler.removeCallbacks(it) }
        startTimeoutRunnable = null
        pairingTimeoutRunnable = null
        connectTimeoutRunnable = null
        streamBarHideRunnable = null
        sessionReturnGraceRunnable = null
    }

    private fun scheduleLaunchTimeout(requestId: Long, delayMs: Long) {
        cancelLaunchTimeout(requestId)
        val r = Runnable {
            timeoutRunnables.remove(requestId)
            dispatch(Action.LaunchTimeout(requestId))
        }
        timeoutRunnables[requestId] = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelLaunchTimeout(requestId: Long) {
        timeoutRunnables.remove(requestId)?.let { mainHandler.removeCallbacks(it) }
    }

    private fun scheduleToastDismiss(durationMs: Long) {
        toastRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable { dispatch(Action.DismissToast) }
        toastRunnable = r
        mainHandler.postDelayed(r, durationMs)
    }

    fun cancelTransientWork() {
        statusSequence.incrementAndGet()
        idleRunnable?.let { mainHandler.removeCallbacks(it) }
        wallpaperCycleRunnable?.let { mainHandler.removeCallbacks(it) }
        heroRunnable?.let { mainHandler.removeCallbacks(it) }
        cancelCoverRotation()
        queryRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        timeoutRunnables.clear()
    }

    /** Deterministic barrier for unit tests instead of blind Thread.sleep. */
    internal fun awaitIdleForTest(timeoutMs: Long = 5_000L) {
        val ioLatch = CountDownLatch(1)
        val catLatch = CountDownLatch(1)
        if (!ioExecutor.isShutdown) ioExecutor.execute { ioLatch.countDown() } else ioLatch.countDown()
        if (!catalogExecutor.isShutdown) catalogExecutor.execute { catLatch.countDown() } else catLatch.countDown()
        ioLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        catLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun shutdown() {
        generation.incrementAndGet()
        cancelTransientWork()
        cancelReceiverTimers()
        toastRunnable?.let { mainHandler.removeCallbacks(it) }
        val shouldStop = synchronized(observerLock) {
            if (!observingReceiver) false else {
                observingReceiver = false
                true
            }
        }
        if (shouldStop) {
            receiverPort.stopObserving()
        }
        ioExecutor.shutdownNow()
        catalogExecutor.shutdownNow()
    }
}
