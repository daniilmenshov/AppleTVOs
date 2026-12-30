package dev.kinotv.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.KeyInterpreter
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.input.RemoteAdapter
import dev.kinotv.launcher.storage.StartupGuard
import dev.kinotv.launcher.system.LaunchMetrics
import dev.kinotv.launcher.system.PackageObserver
import dev.kinotv.launcher.ui.SceneHost
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.UiBinder
import java.util.Locale

class HomeActivity : Activity() {
    private lateinit var appGraph: AppGraph
    private lateinit var stage: StageLayout
    private lateinit var sceneHost: SceneHost
    private lateinit var store: Store
    private lateinit var effectRunner: EffectRunner
    private lateinit var remoteAdapter: RemoteAdapter
    private lateinit var packageObserver: PackageObserver
    private lateinit var startupGuard: StartupGuard
    private var coverRepository: dev.kinotv.launcher.network.DynamicCoverRepository? = null
    @Volatile private var cachedAerialSummary = dev.kinotv.launcher.storage.AerialCatalogSummary()
    @Volatile private var cachedAerialClips: List<dev.kinotv.launcher.storage.AerialClip> = emptyList()
    private val aerialPublication = AerialCatalogPublication()
    private val aerialGeneration = java.util.concurrent.atomic.AtomicLong()
    private val aerialExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "kino-aerial-scan").apply { isDaemon = true }
    }

    private val reducer = KinoReducer()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var localizedContext: Context? = null
    private var activeLocaleTag: String = Layout.DEFAULT_LOCALE
    private var pendingDebugScenario: String? = null
    private var healthyFrameRecorded: Boolean = false

    private val minuteTickRunnable = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed) {
                uiBinder.updateClockOnly()
                scheduleNextMinuteTick()
            }
        }
    }
    private lateinit var uiBinder: UiBinder

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.init(this)

        // Immediately paint window background before PackageManager or disk calls (SPEC §2.1)
        stage = StageLayout(this).apply {
            setBackgroundColor(Theme.WINDOW_BG)
            isFocusable = true
            isFocusableInTouchMode = true
            onTransformChanged = {
                if (!isDestroyed && ::uiBinder.isInitialized && ::store.isInitialized) {
                    uiBinder.bind(store.state, snapAnimations = true)
                }
            }
        }
        setContentView(stage)

        startupGuard = StartupGuard(filesDir)
        val startupCheck = startupGuard.onProcessStart(System.currentTimeMillis())

        val kinoApp = application as KinoApp
        appGraph = Bindings.createGraph(
            context = this,
            imageCache = kinoApp.imageCache,
            str = ::resolveString,
            pinnedProvider = {
                if (::store.isInitialized) store.state.activeLayout.currentProfile().pins else Layout.defaultPins()
            },
            localeProvider = { activeLocaleTag }
        )

        val initialLayout = Layout.safeDefault(locale = activeLocaleTag, onboarded = false)
        val initialState = UiState.initial(initialLayout, appGraph.capabilities)
            .copy(customFontName = Theme.activeCustomFontName)

        val coverStorage = dev.kinotv.launcher.storage.CoverConfigStorage.fromContext(applicationContext)
        val coverDiskCache = dev.kinotv.launcher.storage.CoverDiskCache.fromContext(applicationContext)
        lateinit var localStore: Store
        val repo = dev.kinotv.launcher.network.DynamicCoverRepository(
            configStorage = coverStorage,
            diskCache = coverDiskCache,
            mainHandler = mainHandler,
            networkAllowed = {
                dev.kinotv.launcher.network.DynamicCoverRepository.hasInternetPermission(applicationContext) &&
                    (!::store.isInitialized || store.state.networkConnected != false)
            },
            onCoverUpdated = {
                if (!isDestroyed) {
                    localStore.dispatch(
                        Action.CoverStatusUpdated(
                            localStore.state.coverRevision + 1L,
                            cacheEpoch = coverRepository?.currentCacheEpoch()
                        )
                    )
                }
            },
            onRepositoryUpdated = {
                if (!isDestroyed) {
                    localStore.dispatch(
                        Action.CoverStatusUpdated(
                            localStore.state.coverRevision + 1L,
                            cacheEpoch = coverRepository?.currentCacheEpoch()
                        )
                    )
                }
            },
            onPoolUpdated = { snapshot ->
                if (!isDestroyed) {
                    localStore.dispatch(Action.CoverPoolUpdated(snapshot, appGraph.clock.elapsedMs()))
                }
            },
            protectedFileNamesProvider = {
                if (::sceneHost.isInitialized) sceneHost.heroView.activeCoverFileNames() else emptySet()
            }
        )
        coverRepository = repo

        sceneHost = SceneHost(
            context = this,
            stage = stage,
            str = ::resolveString,
            strFmt = ::resolveStringFormat,
            resolveDrawable = appGraph.resolveDrawable,
            imageCache = appGraph.imageCache,
            iconLoader = appGraph.iconLoader,
            coverRepository = repo,
            aerialSummaryProvider = { cachedAerialSummary },
            aerialClipsProvider = { cachedAerialClips },
            clock = appGraph.clock,
            onCoverPoolSync = { snapshot ->
                mainHandler.post {
                    if (!isDestroyed) {
                        localStore.dispatch(Action.CoverPoolUpdated(snapshot, appGraph.clock.elapsedMs()))
                    }
                }
            }
        )
        sceneHost.heroView.onCoverFrameVisible = { gen, entryId, ver, nowMs ->
            mainHandler.post {
                if (!isDestroyed) {
                    localStore.dispatch(Action.CoverFrameVisible(gen, entryId, ver, nowMs))
                }
            }
        }
        uiBinder = UiBinder(
            sceneHost = sceneHost,
            reducer = reducer,
            timeProvider = appGraph.timeStringProvider,
            dateProvider = appGraph.dateStringProvider,
            blurDisabledProvider = { appGraph.imageCache.blurDisabledDueToMemory },
            coverLookup = repo::peekResolvedCover,
            coverEntryLookup = repo::peekResolvedCoverForEntry
        )

        effectRunner = EffectRunner(
            stateStore = appGraph.stateStore,
            catalog = appGraph.catalog,
            appOpener = appGraph.appOpener,
            launchResolver = appGraph.launchResolver,
            settingsGateway = appGraph.settingsGateway,
            receiverPort = appGraph.receiverPort,
            onApplyLocale = ::applyAppLocale,
            onFinishActivity = {
                // Normal user Back exit is never counted as a startup crash (REVIEW.md T29)
                startupGuard.onCleanExit()
                finish()
            },
            dispatch = { action -> localStore.dispatch(action) },
            mainHandler = mainHandler,
            getYtMusicStrategy = { dev.kinotv.launcher.system.YtMusicPreference.get(this) },
            cycleYtMusicStrategy = { dev.kinotv.launcher.system.YtMusicPreference.cycle(this) },
            launchTransitionRunner = { onDispatch ->
                sceneHost.runLaunchTransition(store.state, onDispatch)
            },
            onLaunchFailedVisualReset = { sceneHost.resetLaunchMorph() },
            onPickProfilePhoto = ::startPickProfilePhoto,
            onImportCustomFontFromFolder = ::importCustomFontFromFolder,
            onPickCustomFontFile = ::startPickCustomFontFile,
            onResetCustomFont = ::resetCustomFont,
            onToggleCoverSource = { source ->
                repo.toggleSource(source)
                localStore.dispatch(
                    Action.CoverStatusUpdated(
                        localStore.state.coverRevision + 1L,
                        cacheEpoch = repo.currentCacheEpoch()
                    )
                )
            },
            onImportCoverConfig = {
                repo.importDropInConfig { res ->
                        if (isDestroyed) return@importDropInConfig
                        if (res?.imported == true) {
                            repo.forceRefreshAll(localStore.state.activeLayout.activeProfile, localStore.state.activeLayout.locale)
                            showTransientCoverToast("toast_covers_imported")
                        } else {
                            showTransientCoverToast(if (res == null || res.invalidOrUnreadable) "toast_covers_import_failed" else "toast_covers_not_found")
                        }
                }
                localStore.dispatch(
                    Action.CoverStatusUpdated(
                        localStore.state.coverRevision + 1L,
                        cacheEpoch = repo.currentCacheEpoch()
                    )
                )
            },
            onRefreshDynamicCovers = {
                repo.forceRefreshAll(localStore.state.activeLayout.activeProfile, localStore.state.activeLayout.locale) { count ->
                    if (!isDestroyed) showTransientCoverToast(if (count > 0) "toast_covers_refreshed" else "toast_covers_refresh_unavailable")
                }
            },
            onClearCoverCache = {
                repo.clearCache { cleared ->
                    if (!isDestroyed) showTransientCoverToast(if (cleared) "toast_covers_cleared" else "toast_covers_clear_failed")
                }
                localStore.dispatch(
                    Action.CoverStatusUpdated(
                        localStore.state.coverRevision + 1L,
                        cacheEpoch = repo.currentCacheEpoch()
                    )
                )
            },
            onCycleAerialCategory = {
                val nextCat = dev.kinotv.launcher.storage.AerialVideoStorage.cycleCategory(applicationContext)
                refreshAerialCatalogAsync(ensureStructure = false, toastKey = null, categoryOverride = nextCat)
            },
            onPickAerialVideoFile = ::startPickAerialVideoFile,
            clock = appGraph.clock
        )
        localStore = Store(
            initialState = initialState,
            reducer = reducer,
            onStateChanged = { state ->
                repo.setActiveProfile(state.activeLayout.activeProfile)
                val bindStartNs = SystemClock.elapsedRealtimeNanos()
                uiBinder.bind(state, snapAnimations = !state.isResumed)
                LaunchMetrics.recordUiBind(SystemClock.elapsedRealtimeNanos() - bindStartNs)
                maybeMarkHealthyFrame(state)
                maybeDispatchPendingDebugScenario(state)
            },
            onEffects = { effects -> effectRunner.execute(effects) },
            mainHandler = mainHandler
        )
        store = localStore

        remoteAdapter = RemoteAdapter(
            interpreter = KeyInterpreter(appGraph.clock),
            stateProvider = { store.state },
            dispatch = { store.dispatch(it) },
            handler = mainHandler,
            onOkPressStateChanged = { pressed ->
                sceneHost.setActivePressState(store.state, pressed)
            },
            onOkKeyUp = { LaunchMetrics.recordKeyUp() }
        )
        stage.onFirstFrameDrawn = {
            if (!healthyFrameRecorded && !isDestroyed && ::store.isInitialized && store.state.stateLoaded && !store.state.safeMode) {
                healthyFrameRecorded = true
                startupGuard.onFirstHealthyFrame()
            }
        }
        packageObserver = PackageObserver(
            context = this,
            handler = mainHandler,
            onPackagesChanged = { changed ->
                changed.forEach { appGraph.iconLoader.invalidatePackage(it) }
                store.dispatch(Action.PackageChanged(changed))
            },
            onPackageReplacing = { pkg, replacing ->
                if (!replacing) appGraph.iconLoader.invalidatePackage(pkg)
                store.dispatch(Action.PackageReplacing(pkg, replacing))
            }
        )

        // Feed persisted unfinished startups across process restarts into Reducer (T29)
        for (failureTs in startupCheck.failuresWithinWindowMs) {
            store.dispatch(Action.StartupFailure(failureTs, "startup_crash_loop"))
        }

        captureDebugIntentScenario(intent)
        store.dispatch(Action.Boot(appGraph.clock.elapsedMs()))
        refreshAerialCatalogAsync(ensureStructure = true)
        maybeDispatchPendingDebugScenario(store.state)
    }

    override fun onStart() {
        super.onStart()
        packageObserver.register()
        store.dispatch(Action.Visibility(true))
    }

    override fun onResume() {
        super.onResume()
        sceneHost.resetLaunchMorph()
        (application as KinoApp).imageCache.onReturnToForeground()
        stage.requestFocus()
        effectRunner.refreshSystemStatus()
        store.dispatch(Action.YtMusicStrategyChanged(dev.kinotv.launcher.system.YtMusicPreference.get(this).prefValue))
        store.dispatch(Action.Resume(appGraph.clock.elapsedMs()))
        refreshAerialCatalogAsync(ensureStructure = false)
        scheduleNextMinuteTick()
    }

    override fun onPause() {
        mainHandler.removeCallbacks(minuteTickRunnable)
        remoteAdapter.cancelAll()
        coverRepository?.clearFocus()
        store.dispatch(Action.Pause(appGraph.clock.elapsedMs()))
        // Cancel work after the paused-state bind so a pending decode cannot be restarted by it.
        sceneHost.cancelAnimations()
        if (isFinishing) {
            startupGuard.onCleanExit()
        }
        super.onPause()
    }

    override fun onStop() {
        packageObserver.unregister()
        coverRepository?.clearFocus()
        sceneHost.cancelAnimations()
        store.dispatch(Action.Visibility(false))
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            remoteAdapter.cancelAll()
        }
    }

    @Suppress("DEPRECATION")
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        overridePendingTransition(0, 0)
        store.dispatch(Action.NewIntentHome(appGraph.clock.elapsedMs()))
        captureDebugIntentScenario(intent)
        maybeDispatchPendingDebugScenario(store.state)
    }

    override fun onDestroy() {
        aerialGeneration.incrementAndGet()
        aerialExecutor.shutdownNow()
        stage.onFirstFrameDrawn = null
        sceneHost.heroView.onCoverFrameVisible = null
        mainHandler.removeCallbacks(minuteTickRunnable)
        remoteAdapter.cancelAll()
        sceneHost.cancelAnimations()
        coverRepository?.shutdown()
        effectRunner.shutdown()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (remoteAdapter.handleKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun captureDebugIntentScenario(intent: Intent?) {
        if (!appGraph.capabilities.isDebugBuild || intent == null) return
        val scenario = intent.getStringExtra(EXTRA_DEBUG_SCENARIO)
        if (!scenario.isNullOrBlank()) {
            // One-shot per Intent: consume extra so configuration/re-entry never replays stale debug scenario (A7)
            intent.removeExtra(EXTRA_DEBUG_SCENARIO)
            pendingDebugScenario = scenario
        }
    }

    private fun maybeDispatchPendingDebugScenario(state: UiState) {
        val scenario = pendingDebugScenario ?: return
        if (!appGraph.capabilities.isDebugBuild) {
            pendingDebugScenario = null
            return
        }
        if (state.safeMode) {
            // Recovery / safe mode has strict priority over debug scenario requests (A7)
            pendingDebugScenario = null
            return
        }
        if (state.stateLoaded && state.catalogLoaded) {
            pendingDebugScenario = null
            store.dispatch(Action.DebugOpenScenario(scenario))
        }
    }

    private fun maybeMarkHealthyFrame(@Suppress("UNUSED_PARAMETER") state: UiState) {
        // Healthy frame marker is strictly driven by StageLayout.dispatchDraw -> onFirstFrameDrawn (REVIEW-M31)
    }

    private fun applyAppLocale(localeTag: String) {
        if (localeTag == activeLocaleTag && localizedContext != null) return
        activeLocaleTag = if (localeTag in Layout.ALLOWED_LOCALES) localeTag else Layout.DEFAULT_LOCALE
        val locale = if (activeLocaleTag == "de") Locale.GERMAN else Locale("ru")
        val config = Configuration(resources.configuration)
        config.setLocale(locale)
        localizedContext = createConfigurationContext(config)
        refreshAerialCatalogAsync(ensureStructure = false)
        uiBinder.bind(store.state, snapAnimations = true)
    }

    private fun resolveString(key: String): String {
        val ctx = localizedContext ?: this
        val resId = ctx.resources.getIdentifier(key, "string", packageName)
        return if (resId != 0) ctx.getString(resId) else key
    }

    private fun resolveStringFormat(key: String, args: Array<Any>): String {
        val ctx = localizedContext ?: this
        val resId = ctx.resources.getIdentifier(key, "string", packageName)
        return if (resId != 0) ctx.getString(resId, *args) else key
    }

    private var pendingPhotoProfileId: String? = null

    @Suppress("DEPRECATION")
    private fun startPickProfilePhoto(profileId: String) {
        pendingPhotoProfileId = profileId
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(intent, REQ_PICK_AVATAR_PHOTO)
        } catch (_: android.content.ActivityNotFoundException) {
            Thread {
                val spec = dev.kinotv.launcher.storage.AvatarStorage.importLatestFromDropIn(applicationContext, profileId)
                mainHandler.post {
                    if (isDestroyed) return@post
                    if (spec != null) {
                        store.dispatch(Action.ProfileAvatarSelected(profileId, spec))
                    } else {
                        store.dispatch(Action.ProfilePhotoPickerUnavailable)
                    }
                }
            }.start()
        }
    }

    @Deprecated("Using framework Activity result without adding AndroidX dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_CUSTOM_FONT) {
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) return
            Thread {
                val imported = dev.kinotv.launcher.storage.FontStorage.importFromUri(applicationContext, uri)
                mainHandler.post {
                    if (isDestroyed) return@post
                    if (imported != null) {
                        Theme.reloadFonts(applicationContext)
                        store.dispatch(Action.CustomFontChanged(Theme.activeCustomFontName, showToast = true))
                        invalidateStageRecursive()
                    } else {
                        store.dispatch(Action.CustomFontNotFound)
                    }
                }
            }.start()
            return
        }
        if (requestCode == REQ_PICK_AERIAL_VIDEO) {
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) return
            val generation = aerialGeneration.incrementAndGet()
            val localeTag = activeLocaleTag
            aerialExecutor.execute {
                val imported = dev.kinotv.launcher.storage.AerialVideoStorage.importFromUri(applicationContext, uri)
                scanAerialCatalog(
                    generation, localeTag,
                    ensureStructure = false,
                    toastKey = if (imported != null) "toast_aerial_imported" else "toast_aerial_invalid"
                )
            }
            return
        }
        if (requestCode != REQ_PICK_AVATAR_PHOTO) return
        val profileId = pendingPhotoProfileId ?: return
        pendingPhotoProfileId = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        Thread {
            val spec = dev.kinotv.launcher.storage.AvatarStorage.importFromUri(applicationContext, profileId, uri)
            mainHandler.post {
                if (isDestroyed) return@post
                if (spec != null) {
                    store.dispatch(Action.ProfileAvatarSelected(profileId, spec))
                } else {
                    store.dispatch(Action.ProfilePhotoPickerUnavailable)
                }
            }
        }.start()
    }

    private fun importCustomFontFromFolder() {
        Thread {
            val imported = dev.kinotv.launcher.storage.FontStorage.importFromDropIn(applicationContext)
            mainHandler.post {
                if (isDestroyed) return@post
                if (imported != null) {
                    Theme.reloadFonts(applicationContext)
                    store.dispatch(Action.CustomFontChanged(Theme.activeCustomFontName, showToast = true))
                    invalidateStageRecursive()
                } else {
                    store.dispatch(Action.CustomFontNotFound)
                }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun startPickCustomFontFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/x-font-opentype", "application/octet-stream")
            )
        }
        try {
            startActivityForResult(intent, REQ_PICK_CUSTOM_FONT)
        } catch (_: android.content.ActivityNotFoundException) {
            importCustomFontFromFolder()
        }
    }

    private fun resetCustomFont() {
        dev.kinotv.launcher.storage.FontStorage.resetToBuiltIn(applicationContext)
        Theme.reloadFonts(applicationContext)
        store.dispatch(Action.CustomFontChanged(null, showToast = true))
        invalidateStageRecursive()
    }

    private fun showTransientCoverToast(messageKey: String) {
        store.dispatch(
            Action.CoverStatusUpdated(
                store.state.coverRevision + 1L,
                messageKey,
                cacheEpoch = coverRepository?.currentCacheEpoch()
            )
        )
    }

    private fun invalidateStageRecursive() {
        for (i in 0 until stage.childCount) {
            stage.getChildAt(i).invalidate()
        }
        stage.invalidate()
    }

    private fun scheduleNextMinuteTick() {
        mainHandler.removeCallbacks(minuteTickRunnable)
        val now = System.currentTimeMillis()
        val delayMs = (60_000L - (now % 60_000L)).coerceAtLeast(1_000L)
        mainHandler.postDelayed(minuteTickRunnable, delayMs)
    }

    @Suppress("DEPRECATION")
    private fun startPickAerialVideoFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("video/mp4", "video/quicktime", "video/x-m4v")
            )
        }
        try {
            startActivityForResult(intent, REQ_PICK_AERIAL_VIDEO)
        } catch (_: android.content.ActivityNotFoundException) {
            refreshAerialCatalogAsync(
                ensureStructure = true,
                toastKeyIfNonEmpty = "toast_aerial_imported",
                toastKeyIfEmpty = "toast_aerial_not_found"
            )
        }
    }

    private fun refreshAerialCatalogAsync(
        ensureStructure: Boolean,
        toastKey: String? = null,
        toastKeyIfNonEmpty: String? = null,
        toastKeyIfEmpty: String? = null,
        categoryOverride: dev.kinotv.launcher.storage.AerialCategory? = null
    ) {
        val localeTag = activeLocaleTag
        val generation = aerialGeneration.incrementAndGet()
        aerialExecutor.execute {
            if (generation == aerialGeneration.get() || toastKey != null || toastKeyIfNonEmpty != null || toastKeyIfEmpty != null || ensureStructure) {
                scanAerialCatalog(generation, localeTag, ensureStructure, toastKey, toastKeyIfNonEmpty, toastKeyIfEmpty, categoryOverride)
            }
        }
    }

    private fun scanAerialCatalog(
        generation: Long,
        localeTag: String,
        ensureStructure: Boolean,
        toastKey: String? = null,
        toastKeyIfNonEmpty: String? = null,
        toastKeyIfEmpty: String? = null,
        categoryOverride: dev.kinotv.launcher.storage.AerialCategory? = null
    ) {
        if (ensureStructure) {
            dev.kinotv.launcher.storage.AerialVideoStorage.ensureDropInStructure(applicationContext)
        }
        val selectedCat = categoryOverride
            ?: dev.kinotv.launcher.storage.AerialVideoStorage.getSelectedCategory(applicationContext)
        val catalog = dev.kinotv.launcher.storage.AerialVideoStorage.catalogFromDirs(
            internalDir = dev.kinotv.launcher.storage.AerialVideoStorage.internalDir(applicationContext),
            dropInDir = dev.kinotv.launcher.storage.AerialVideoStorage.dropInDir(applicationContext),
            selectedCategory = selectedCat,
            locale = localeTag
        )
        val effectiveToast = toastKey ?: if (catalog.summary.totalClipCount > 0) toastKeyIfNonEmpty else toastKeyIfEmpty
        mainHandler.post {
            if (isDestroyed || isFinishing || !::store.isInitialized) return@post
            val result = aerialPublication.accept(generation, aerialGeneration.get(), catalog, effectiveToast) ?: return@post
            if (result.changed) {
                cachedAerialSummary = catalog.summary
                cachedAerialClips = catalog.clips
            }
            store.dispatch(Action.AerialCatalogUpdated(store.state.aerialRevision + if (result.changed) 1L else 0L, toastKey = result.toastKey))
        }
    }

    companion object {
        const val EXTRA_DEBUG_SCENARIO = "dev.kinotv.DEBUG_SCENARIO"
        private const val REQ_PICK_AVATAR_PHOTO = 6102
        private const val REQ_PICK_CUSTOM_FONT = 6103
        private const val REQ_PICK_AERIAL_VIDEO = 6104
    }
}
