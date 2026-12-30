package dev.kinotv.launcher.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.SurfaceView
import android.view.View
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.input.AccessibilityLabels
import kotlin.math.roundToLong
import dev.kinotv.launcher.integration.ReceiverStatus
import dev.kinotv.launcher.storage.AerialCatalogSummary
import dev.kinotv.launcher.storage.AerialClip
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.system.LaunchTransitionOptions
import dev.kinotv.launcher.ui.screens.AvatarPicker
import dev.kinotv.launcher.ui.screens.Control
import dev.kinotv.launcher.ui.screens.Folder
import dev.kinotv.launcher.ui.screens.Home
import dev.kinotv.launcher.ui.screens.Library
import dev.kinotv.launcher.ui.screens.Preferences
import dev.kinotv.launcher.ui.screens.ProfilePicker
import dev.kinotv.launcher.ui.screens.Recents
import dev.kinotv.launcher.ui.screens.Recovery
import dev.kinotv.launcher.ui.screens.Search
import dev.kinotv.launcher.ui.screens.Setup
import dev.kinotv.launcher.ui.screens.Shelf
import dev.kinotv.launcher.ui.screens.TileMenu
import dev.kinotv.launcher.ui.widgets.AerialOverlayView
import dev.kinotv.launcher.ui.widgets.AerialPlaybackState
import dev.kinotv.launcher.ui.widgets.AerialPlayerController
import dev.kinotv.launcher.ui.widgets.AndroidMediaPlayerBackend
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.HeroView
import dev.kinotv.launcher.ui.widgets.LaunchMorphOverlay
import dev.kinotv.launcher.ui.widgets.MediaPlayerBackend
import dev.kinotv.launcher.ui.widgets.Sheet
import dev.kinotv.launcher.ui.widgets.TileView

/**
 * Single Activity scene host mapping every P0/EXT/LAB RouteId onto StageLayout children.
 * Layers follow SPEC §4 strictly: z0 hero, z1 scrim, z2 content, z3 glass, z4 tiles,
 * z5 focus, z6 menus/sidepanels, z7 modal dialogs, z8 transient toast.
 *
 * M3.1 improvements:
 * - Differential screen visibility (only hides screens leaving active/underlying roles).
 * - Fast clock-only update path without rebinding catalog or tiles.
 * - Background overlay node ID disambiguation (StageLayout bg: prefix).
 * - Full SPEC §4.1 Motion.animateOrSnap transitions (dock<->grid, side panels, modals, OK press).
 * - Re-blurs visible GlassPlates automatically when async HeroView WebP decode completes.
 */
class SceneHost(
    context: Context,
    val stage: StageLayout,
    private val str: (String) -> String,
    private val strFmt: (String, Array<Any>) -> String,
    resolveDrawable: (Item) -> Pair<Drawable?, Boolean>,
    imageCache: ImageCache = ImageCache(),
    iconLoader: AppIconLoader = AppIconLoader(context, imageCache, queryPackageManager = false),
    private val coverRepository: dev.kinotv.launcher.network.DynamicCoverRepository? = null,
    private val aerialSummaryProvider: () -> AerialCatalogSummary = { AerialCatalogSummary() },
    private val aerialClipsProvider: (locale: String) -> List<AerialClip> = { emptyList() },
    aerialPlayerFactory: () -> MediaPlayerBackend = { AndroidMediaPlayerBackend() },
    private val clock: dev.kinotv.core.ports.Clock = dev.kinotv.core.ports.Clock { android.os.SystemClock.elapsedRealtime() },
    private val onCoverPoolSync: ((dev.kinotv.core.model.CoverPoolSnapshot) -> Unit)? = null
) {
    private enum class ScreenSlot {
        SETUP, HOME, SHELF, LIBRARY, TILE_MENU, FOLDER, RECENTS, SEARCH, CONTROL, PROFILE_PICKER, AVATAR_PICKER, PREFERENCES, RECOVERY, RECEIVER, SHEET, SAVER
    }

    enum class ExternalLaunchTransitionMode {
        SYSTEM_SCALE_UP,
        IMMEDIATE_NO_ANIM
    }

    var externalLaunchTransitionMode: ExternalLaunchTransitionMode = ExternalLaunchTransitionMode.SYSTEM_SCALE_UP

    val heroView = HeroView(context, imageCache, iconLoader, clock)
    private val setupScreen = Setup(context, stage, str)
    private val homeScreen = Home(context, stage, str, iconLoader, resolveDrawable)
    private val shelfScreen = Shelf(context, stage, str)
    private val libraryScreen = Library(context, stage, str, iconLoader, resolveDrawable, homeScreen.dock)
    private val tileMenuScreen = TileMenu(context, stage, str, iconLoader, resolveDrawable)
    private val folderScreen = Folder(context, stage, str, iconLoader, resolveDrawable, heroView.glass)
    private val recentsScreen = Recents(context, stage, str, iconLoader, resolveDrawable)
    private val searchScreen = Search(context, stage, str, strFmt, heroView.glass)
    private val controlScreen = Control(context, stage, heroView.glass, str, strFmt)
    private val profilePickerScreen = ProfilePicker(context, stage, str)
    private val avatarPickerScreen = AvatarPicker(context, stage, heroView.glass, str, strFmt)
    private val preferencesScreen = Preferences(
        context, stage, str, strFmt,
        coverSummaryProvider = {
            coverRepository?.summary() ?: dev.kinotv.launcher.network.CoverSettingsSummary()
        },
        aerialSummaryProvider = aerialSummaryProvider
    )
    private val recoveryScreen = Recovery(context, stage, str)
    private val receiverScreen = ReceiverStatus(context, stage, str)
    private val sheet = Sheet(context, stage)
    val launchMorphOverlay = LaunchMorphOverlay(context)

    // S19 Aerial video layer (z=1.0), overlay/vignette/caption (z=1.5), and clock/date (z=3.0)
    val aerialSurfaceView = SurfaceView(context).apply {
        visibility = View.GONE
    }
    val aerialOverlayView = AerialOverlayView(context).apply {
        visibility = View.GONE
    }
    val aerialController = AerialPlayerController(
        surfaceView = aerialSurfaceView,
        playerFactory = aerialPlayerFactory,
        onStateChanged = ::onAerialPlaybackStateChanged
    )
    private val saverClock = ClockView.LabelView(context).apply {
        fontWeight = 600
        textSizeVirtual = 116f
        tabularNums = false
        clockStyle = true
        textShadow = true
    }
    private val saverDate = ClockView.LabelView(context).apply {
        fontWeight = 500
        textSizeVirtual = 36f
        textShadow = true
        color = 0xEBFFFFFF.toInt()
    }
    private val loadingSpinner = dev.kinotv.launcher.ui.widgets.AppleSpinnerView(context)

    // z8 transient Liquid Glass v2 toast
    private val toastPill = TileView(context).apply {
        isButton = false
        isGlassToast = true
        cornerRadiusVirtual = 34f
        textSizeVirtual = 28f
        bgColor = 0x52101B29
        drawStrokeWhenUnfocused = true
    }

    private var activeSlots: Set<ScreenSlot> = emptySet()
    private var lastRouteId: String? = null
    private var lastDisableBlur: Boolean? = null
    private var lastModel: RenderModel? = null
    private var transitionAnimator: ValueAnimator? = null
    private var controlPanelAnimator: ValueAnimator? = null
    var controlRevealProgress: Float = 0f
        private set
    private var controlClosing: Boolean = false
    private val dockMotion = SpringValue(0f)
    private var movingDock: List<View> = emptyList()
    private var movingLibrary: List<View> = emptyList()
    private var dockTravel = 1f
    private var movingToLibrary = false
    private val dockFrames = SpringFrames(finish = {
        dockMotion.reset(0f)
        positionDock()
        movingDock = emptyList()
        movingLibrary = emptyList()
        stage.invalidate()
    }) { seconds ->
        val active = dockMotion.advance(seconds)
        positionDock()
        if (!active) {
            movingDock = emptyList()
            movingLibrary = emptyList()
            stage.invalidate()
        }
        active
    }
    private val wiggleClock = WiggleClock(::applyWiggleFrame)

    private fun positionDock() {
        val fraction = (dockMotion.position / dockTravel).coerceIn(0f, 1f)
        if (movingDock.isNotEmpty()) heroView.setLibraryMix(if (movingToLibrary) 1f - fraction else fraction)
        for (view in movingLibrary) {
            view.translationY = dockMotion.position
            view.alpha = 1f
        }
        for (view in movingDock) {
            view.translationY = dockMotion.position
            if (view is GlassPlate) view.invalidate()
        }
        if (movingDock.isNotEmpty() || movingLibrary.isNotEmpty()) {
            stage.invalidate()
        }
    }
    private var animatedViews: List<View> = emptyList()
    private var pressedTile: TileView? = null
    private val backgroundFlaggedViews = LinkedHashSet<View>()

    init {
        Theme.init(context)
        stage.addNode(heroView, "wake", 0, 0, 1920, 1080, zOrder = 0f, fullBleed = true)
        setupScreen.attach()
        homeScreen.attach()
        shelfScreen.attach()
        libraryScreen.attach()
        tileMenuScreen.attach()
        folderScreen.attach()
        recentsScreen.attach()
        searchScreen.attach()
        controlScreen.attach()
        profilePickerScreen.attach()
        avatarPickerScreen.attach()
        preferencesScreen.attach()
        recoveryScreen.attach()
        receiverScreen.attach()
        sheet.attach()
        stage.addNode(launchMorphOverlay, "", 0, 0, 1920, 1080, zOrder = 8.20f, fullBleed = true)

        stage.addNode(aerialSurfaceView, "", 0, 0, 1920, 1080, zOrder = 1.0f, fullBleed = true)
        stage.addNode(aerialOverlayView, "", 0, 0, 1920, 1080, zOrder = 1.5f, fullBleed = true)
        stage.addNode(saverClock, "clock", 106, 794, 650, 138, zOrder = 3f)
        stage.addNode(saverDate, "date", 116, 944, 830, 60, zOrder = 3f)
        stage.addNode(loadingSpinner, "loadingSpinner", 924, 504, 72, 72, zOrder = 8.4f)
        loadingSpinner.visibility = View.GONE
        stage.addNode(toastPill, "", 460, 48, 1000, 68, zOrder = 8.50f)

        for (i in 0 until stage.childCount) {
            (stage.getChildAt(i) as? GlassPlate)?.backdrop = heroView.glass
        }
        fun attachGlass(v: TileView) {
            v.glassBackdrop = heroView.glass
            val vr = (v.layoutParams as? StageLayout.LayoutParams)?.virtualRect ?: return
            v.glassVirtualX = vr.x
            v.glassVirtualY = vr.y
            v.glassVirtualW = vr.w
            v.glassVirtualH = vr.h
        }
        attachGlass(toastPill)
        attachGlass(homeScreen.actionsBtn)
        attachGlass(libraryScreen.actionsBtn)
        attachGlass(libraryScreen.emptyBtn)
        attachGlass(shelfScreen.openBtn)
        attachGlass(shelfScreen.downBtn)
        attachGlass(searchScreen.keyGrid.confirmPill)
        searchScreen.keyGrid.results.forEach(::attachGlass)

        heroView.onGlassChanged = {
            for (i in 0 until stage.childCount) {
                val child = stage.getChildAt(i)
                if (child.visibility == View.VISIBLE &&
                    (child is GlassPlate || child is dev.kinotv.launcher.ui.widgets.ControlGlassTileView || (child is TileView && child.glassBackdrop != null))
                ) {
                    child.invalidate()
                }
            }
        }
        // Keep glass coordinates in sync with the current layout after asynchronous loads.
        heroView.onBitmapChanged = { bmp ->
            refreshVisibleGlassBackdrops(bmp)
            if (aerialOverlayView.visibility == View.VISIBLE) {
                aerialOverlayView.coverBitmap = bmp
            }
        }
        heroView.onCorruptCover = { file ->
            coverRepository?.invalidateMemoryForFile(file.name)
        }

        hideAllInitial()
    }

    private fun hideAllInitial() {
        ScreenSlot.entries.forEach { setSlotVisible(it, false) }
        toastPill.visibility = View.GONE
        launchMorphOverlay.resetImmediate()
    }

    private fun isUnifiedReorder(state: UiState): Boolean =
        state.top.id == RouteId.S06a && (state.reorderOrigin == RouteId.S04 || state.reorderUnifiedView)

    private fun setSlotVisible(slot: ScreenSlot, visible: Boolean) {
        when (slot) {
            ScreenSlot.SETUP -> setupScreen.setVisible(visible)
            ScreenSlot.HOME -> homeScreen.setVisible(visible)
            ScreenSlot.SHELF -> shelfScreen.setVisible(visible)
            ScreenSlot.LIBRARY -> libraryScreen.setVisible(visible)
            ScreenSlot.TILE_MENU -> tileMenuScreen.setVisible(visible)
            ScreenSlot.FOLDER -> folderScreen.setVisible(visible)
            ScreenSlot.RECENTS -> recentsScreen.setVisible(visible)
            ScreenSlot.SEARCH -> searchScreen.setVisible(visible)
            ScreenSlot.CONTROL -> controlScreen.setVisible(visible)
            ScreenSlot.PROFILE_PICKER -> profilePickerScreen.setVisible(visible)
            ScreenSlot.AVATAR_PICKER -> avatarPickerScreen.setVisible(visible)
            ScreenSlot.PREFERENCES -> preferencesScreen.setVisible(visible)
            ScreenSlot.RECOVERY -> recoveryScreen.setVisible(visible)
            ScreenSlot.RECEIVER -> receiverScreen.setVisible(visible)
            ScreenSlot.SHEET -> sheet.setVisible(visible)
            ScreenSlot.SAVER -> {
                val v = if (visible) View.VISIBLE else View.GONE
                saverClock.visibility = v
                saverDate.visibility = v
                aerialOverlayView.visibility = v
                if (!visible) {
                    aerialController.deactivate("slot_hidden")
                    aerialOverlayView.resetForStaticFallback()
                }
            }
        }
    }

    private fun screenSlotFor(routeId: String, state: UiState): ScreenSlot? = when (routeId) {
        RouteId.S01 -> ScreenSlot.SETUP
        RouteId.S02 -> ScreenSlot.HOME
        RouteId.S06a -> if (state.reorderOrigin == RouteId.S04 || state.reorderUnifiedView) ScreenSlot.LIBRARY else ScreenSlot.HOME
        RouteId.S03 -> ScreenSlot.SHELF
        RouteId.S04 -> ScreenSlot.LIBRARY
        RouteId.S05, RouteId.S05b, RouteId.S05c -> ScreenSlot.TILE_MENU
        RouteId.S06b -> ScreenSlot.FOLDER
        RouteId.S07 -> ScreenSlot.RECENTS
        RouteId.S08 -> ScreenSlot.SEARCH
        RouteId.S09 -> ScreenSlot.CONTROL
        RouteId.S10 -> ScreenSlot.PROFILE_PICKER
        RouteId.S10b -> ScreenSlot.AVATAR_PICKER
        RouteId.S11, RouteId.S12 -> ScreenSlot.PREFERENCES
        RouteId.S13, RouteId.S17, RouteId.S25b -> ScreenSlot.SHEET
        RouteId.S14, RouteId.S15, RouteId.S16 -> ScreenSlot.RECEIVER
        RouteId.S19 -> ScreenSlot.SAVER
        RouteId.S25 -> ScreenSlot.RECOVERY
        else -> null
    }

    fun updateClockOnly(timeText: String, dateText: String) {
        homeScreen.updateClockOnly(timeText)
        shelfScreen.updateClockOnly(timeText)
        controlScreen.updateClockOnly(timeText)
        if (saverClock.visibility == View.VISIBLE) {
            saverClock.text = timeText
        }
        if (saverDate.visibility == View.VISIBLE) {
            saverDate.text = dateText
        }
    }

    fun setActivePressState(state: UiState, pressed: Boolean) {
        val reduceMotion = state.activeLayout.appearance.reduceMotion
        val sysScale = state.capabilities.systemAnimatorScale
        if (!pressed) {
            pressedTile?.setPressedVisual(false, reduceMotion, sysScale)
            pressedTile = null
            return
        }
        val target = when (state.top.id) {
            RouteId.S02, RouteId.S06a -> if (state.reorderOrigin == RouteId.S04 || state.reorderUnifiedView) {
                libraryScreen.focusedTile(state)
            } else {
                homeScreen.focusedTile(state)
            }
            RouteId.S04 -> libraryScreen.focusedTile(state)
            RouteId.S01 -> setupScreen.focusedButton(state)
            else -> null
        }
        if (pressedTile !== target) {
            pressedTile?.setPressedVisual(false, reduceMotion, sysScale)
            pressedTile = target
        }
        target?.setPressedVisual(true, reduceMotion, sysScale)
    }

    fun render(model: RenderModel, routeChanged: Boolean, snapAnimations: Boolean) {
        val previousModel = lastModel
        lastModel = model
        val state = model.state
        val app = model.effectiveAppearance
        stage.overscanPercent = app.overscan
        val scale = stage.currentTransform.scale.toFloat().coerceAtLeast(0.1f)
        val activeRoute = state.top.id
        val prevRoute = lastRouteId
        lastRouteId = activeRoute

        val sysScale = state.capabilities.systemAnimatorScale
        val animateControlClose = routeChanged && prevRoute == RouteId.S09 && activeRoute != RouteId.S09 &&
            !snapAnimations && !app.reduceMotion && sysScale > 0f && controlRevealProgress > 0.01f
        if (animateControlClose) {
            controlClosing = true
        } else if (activeRoute == RouteId.S09 && !snapAnimations && !app.reduceMotion && sysScale > 0f) {
            if (controlClosing) {
                controlPanelAnimator?.cancel()
                controlPanelAnimator = null
                controlClosing = false
            }
        } else if (snapAnimations || app.reduceMotion || sysScale <= 0f) {
            if (controlClosing) {
                controlPanelAnimator?.cancel()
                controlPanelAnimator = null
                controlClosing = false
                controlRevealProgress = 0f
                controlScreen.resetRevealVisuals()
            }
        }

        // Walk down the stack to include all stacked overlay layers (e.g. [S02, S06b, S09] or [S02, S04, S07, S09]).
        var baseIdx = state.stack.lastIndex.coerceAtLeast(0)
        while (baseIdx > 0 && isOverlayRoute(state.stack[baseIdx].id)) {
            baseIdx--
        }
        val backdropRoute = state.stack.getOrNull(baseIdx)?.id ?: activeRoute
        val libraryBackdrop = backdropRoute == RouteId.S04 ||
            (backdropRoute == RouteId.S06a && (state.reorderOrigin == RouteId.S04 || state.reorderUnifiedView))
        val freezeBackdrop = libraryBackdrop ||
            activeRoute == RouteId.S05 ||
            activeRoute == RouteId.S05b ||
            activeRoute == RouteId.S05c ||
            activeRoute == RouteId.S06b ||
            activeRoute == RouteId.S07 ||
            activeRoute == RouteId.S08 ||
            activeRoute == RouteId.S09 ||
            activeRoute == RouteId.S10b ||
            activeRoute == RouteId.S13 ||
            activeRoute == RouteId.S15 ||
            activeRoute == RouteId.S17 ||
            activeRoute == RouteId.S25 ||
            activeRoute == RouteId.S25b
        val blurBackdrop = libraryBackdrop ||
            activeRoute == RouteId.S06b ||
            activeRoute == RouteId.S08 ||
            activeRoute == RouteId.S10b

        heroView.setBackdropFrozen(
            frozen = freezeBackdrop && !snapAnimations,
            reduceMotion = app.reduceMotion,
            systemAnimatorScale = sysScale
        )
        heroView.setBackdropBlurEnabled(
            enabled = blurBackdrop,
            disableBlur = app.reduceTransparency || app.highContrast || model.disableBlur
        )

        val airPlayBlocking = state.receiverStatus.state in setOf(
            ReceiverConnectionState.PAIRING,
            ReceiverConnectionState.CONNECTING,
            ReceiverConnectionState.STREAMING
        )
        val showcase = model.heroShowcase
        val emblemItem = showcase.emblemItemId?.let { model.itemsById[it] }
        heroView.setHeroSpec(
            spec = HeroView.HeroSpec(
                cacheKey = showcase.showcaseKey,
                wallpaperId = showcase.wallpaperId,
                visualKind = showcase.visualKind,
                emblemItem = emblemItem,
                emblemItemId = showcase.emblemItemId,
                requestKey = showcase.requestKey?.raw ?: showcase.showcaseKey,
                localCoverFile = showcase.localCoverFile,
                localCoverAspect = showcase.localCoverAspect,
                coverEntryId = showcase.coverEntryId,
                coverContentVersion = showcase.coverContentVersion,
                rotationGeneration = showcase.rotationGeneration
            ),
            reduceMotion = app.reduceMotion,
            systemAnimatorScale = sysScale,
            forceImmediate = snapAnimations
        )
        val rotationFetchAllowed = activeRoute == RouteId.S02 &&
            !snapAnimations &&
            state.isResumed &&
            state.isVisible &&
            !state.heroSettling &&
            state.pending == null &&
            !airPlayBlocking
        val request = showcase.requestKey
        if (rotationFetchAllowed && request != null) {
            val repo = coverRepository
            if (repo != null) {
                val provider = dev.kinotv.core.model.CoverProviderKind.forAppKey(request.appKey)
                if (provider != null && onCoverPoolSync != null) {
                    val rot = state.coverRotation
                    val hasValidPool = rot.poolFor(request.profileId, provider)?.let {
                        it.locale == request.locale && it.cacheEpoch == repo.currentCacheEpoch()
                    } == true
                    if (!hasValidPool) {
                        repo.peekPool(request.profileId, provider, request.locale, request.region)
                            ?.let { onCoverPoolSync.invoke(it) }
                    }
                }
                repo.requestForFocus(
                    requestKey = request,
                    selectedEntryId = showcase.selectedCoverEntryId,
                    preloadEntryId = showcase.downloadPreloadEntryId,
                    protectedFileNames = heroView.activeCoverFileNames()
                )
            }
            val nextCover = showcase.nextCover
            if (nextCover != null) {
                val nextKey = if (nextCover.contentVersion.isNotEmpty()) {
                    "cover:${request.appKey}:${nextCover.entryId}:${nextCover.contentVersion}"
                } else {
                    "cover:${request.appKey}:${nextCover.entryId}"
                }
                heroView.setPreloadCoverSpec(
                    HeroView.HeroSpec(
                        cacheKey = nextKey,
                        wallpaperId = showcase.wallpaperId,
                        visualKind = HeroVisualKind.DYNAMIC_COVER,
                        emblemItem = emblemItem,
                        emblemItemId = showcase.emblemItemId,
                        requestKey = request.raw,
                        localCoverFile = nextCover.file,
                        localCoverAspect = nextCover.aspect,
                        coverEntryId = nextCover.entryId,
                        coverContentVersion = nextCover.contentVersion,
                        rotationGeneration = showcase.rotationGeneration
                    )
                )
            } else {
                heroView.setPreloadCoverSpec(null)
            }
        } else {
            coverRepository?.clearFocus()
            heroView.setPreloadCoverSpec(null)
        }
        val heroBmp = heroView.currentBackdropBitmap()
        if (activeRoute != RouteId.S19 || !state.isResumed || airPlayBlocking) {
            aerialController.deactivate(
                when {
                    airPlayBlocking -> "airplay_preempt"
                    !state.isResumed -> "not_resumed"
                    else -> "route_exit"
                }
            )
            aerialOverlayView.resetForStaticFallback()
        }

        val disableBlur = model.disableBlur || heroView.isMemoryBlurDisabled
        if (lastDisableBlur != disableBlur) {
            lastDisableBlur = disableBlur
            for (i in 0 until stage.childCount) {
                val child = stage.getChildAt(i)
                if (child is GlassPlate) {
                    child.memoryLowDisableBlur = disableBlur
                }
            }
        }

        val desiredSlots = LinkedHashSet<ScreenSlot>(4)
        for (idx in baseIdx..state.stack.lastIndex) {
            screenSlotFor(state.stack[idx].id, state)?.let { desiredSlots.add(it) }
        }
        if (controlClosing) {
            desiredSlots.add(ScreenSlot.CONTROL)
        }

        // Differential visibility: only hide screens no longer needed
        for (slot in activeSlots) {
            if (slot !in desiredSlots) {
                setSlotVisible(slot, false)
            }
        }
        activeSlots = desiredSlots

        // Clear only nodes tagged by the previous overlay. The common S02 focus path has no
        // background flags, so it avoids walking every child in the full scene on each key press.
        if (backgroundFlaggedViews.isNotEmpty()) {
            for (child in backgroundFlaggedViews) {
                (child.layoutParams as? StageLayout.LayoutParams)?.isBackgroundLayer = false
            }
            backgroundFlaggedViews.clear()
        }

        // A personal wallpaper remains clean unless a locally supplied hero title exists.
        val heroTitleText = model.heroTitleKey?.let(str) ?: model.heroTitleFallback.orEmpty()

        val hasBackgroundLayers = baseIdx < state.stack.lastIndex
        if (hasBackgroundLayers) {
            val s09OnTop = activeRoute == RouteId.S09
            for (idx in baseIdx until state.stack.lastIndex) {
                val layerRoute = state.stack[idx].id
                val underState = state.copy(stack = state.stack.take(idx + 1))
                bindRoute(
                    layerRoute, underState, model, heroTitleText, app, scale, heroBmp,
                    snap = true,
                    suppressVisualFocus = true,
                    hideHomeClock = (s09OnTop || activeRoute == RouteId.S06b) && layerRoute == RouteId.S02
                )
            }
            // Tag all currently visible background screen views so overlay bounds export prefixes them with "bg:"
            for (i in 0 until stage.childCount) {
                val child = stage.getChildAt(i)
                if (child === heroView || child === toastPill || child === launchMorphOverlay) continue
                if (child.visibility == View.VISIBLE) {
                    val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
                    lp.isBackgroundLayer = true
                    backgroundFlaggedViews.add(child)
                }
            }
        }

        bindRoute(activeRoute, state, model, heroTitleText, app, scale, heroBmp, snap = snapAnimations, suppressVisualFocus = false)

        // Ensure active route (and closing S09) views are NOT marked as background layer
        clearBackgroundFlagForSlot(screenSlotFor(activeRoute, state))
        if (controlClosing) {
            clearBackgroundFlagForSlot(ScreenSlot.CONTROL)
        }

        // Re-apply reveal progress when focus updates inside S09 mid-animation
        if (activeRoute == RouteId.S09 && !routeChanged && controlRevealProgress < 0.999f) {
            controlScreen.applyRevealProgress(controlRevealProgress, scale)
        }

        // Drive a single shared wiggle clock strictly in tileEditMode selection or S06a reorder with motion enabled
        val shouldWiggle = activeRoute == RouteId.S06a ||
            (state.tileEditMode &&
                (activeRoute == RouteId.S02 || activeRoute == RouteId.S04) &&
                state.pinAssignSlot == null &&
                state.folderAssignId == null)
        if (shouldWiggle && !snapAnimations && !app.reduceMotion && sysScale > 0f) {
            wiggleClock.start(app.reduceMotion, sysScale)
        } else if (!shouldWiggle || app.reduceMotion || sysScale <= 0f) {
            wiggleClock.stop()
            clearWiggleRotations()
        }

        // Catalog loading AppleSpinnerView on Home before initial query completes
        val showCatalogSpinner = activeRoute == RouteId.S02 && !state.catalogLoaded && !state.safeMode
        loadingSpinner.visibility = if (showCatalogSpinner) View.VISIBLE else View.GONE
        loadingSpinner.reduceMotion = app.reduceMotion
        loadingSpinner.systemAnimatorScale = sysScale
        if (showCatalogSpinner) {
            loadingSpinner.start()
        } else {
            loadingSpinner.stop()
        }

        // z8 transient toast
        val toast = state.toast
        val suppressRedundantEditToast = toast?.key == "tile_edit_mode_on" &&
            (activeRoute == RouteId.S06a || activeRoute == RouteId.S04)
        if (toast != null && !suppressRedundantEditToast) {
            val (toastY, toastH) = when {
                activeRoute == RouteId.S04 || isUnifiedReorder(state) -> 988 to 64
                activeRoute == RouteId.S06a -> 164 to 68
                else -> 48 to 68
            }
            stage.updateNodeRect(toastPill, 460, toastY, 1000, toastH, zOrder = 8.50f)
            toastPill.glassVirtualX = 460
            toastPill.glassVirtualY = toastY
            toastPill.glassVirtualW = 1000
            toastPill.glassVirtualH = toastH
            toastPill.cornerRadiusVirtual = toastH / 2f
            toastPill.visibility = View.VISIBLE
            toastPill.title = if (toast.arg != null) strFmt(toast.key, arrayOf(toast.arg!!)) else str(toast.key)
            toastPill.stageScale = scale
            toastPill.highContrast = app.highContrast
            toastPill.reduceTransparency = app.reduceTransparency
        } else {
            toastPill.visibility = View.GONE
        }

        if (routeChanged) {
            runRouteTransition(prevRoute, activeRoute, state, scale, snapAnimations, previousModel?.state)
            stage.announceForAccessibility(AccessibilityLabels.activeDescription(state, str))
        } else if (activeRoute == RouteId.S02 &&
            state.top.focus.node != previousModel?.state?.top?.focus?.node &&
            FocusGraph.isCapsuleNode(state.top.focus.node)
        ) {
            stage.announceForAccessibility(AccessibilityLabels.activeDescription(state, str))
        }

        if (routeChanged || snapAnimations) {
            stage.requestLayout()
        }
        if (routeChanged || (activeRoute != RouteId.S02 && activeRoute != RouteId.S04) || snapAnimations) {
            stage.invalidate()
        }
    }

    private fun bindRoute(
        routeId: String,
        state: UiState,
        model: RenderModel,
        heroTitleText: String,
        app: dev.kinotv.core.model.Appearance,
        scale: Float,
        heroBmp: Bitmap?,
        snap: Boolean,
        suppressVisualFocus: Boolean = false,
        hideHomeClock: Boolean = false
    ) {
        when (routeId) {
            RouteId.S01 -> setupScreen.bind(state, app, scale, heroBmp)
            RouteId.S02 -> homeScreen.bind(state, model.itemsById, model.libraryItems, heroTitleText, model.timeText, app, scale, heroBmp, snap = snap, suppressVisualFocus = suppressVisualFocus, hideClock = hideHomeClock)
            RouteId.S06a -> {
                if (isUnifiedReorder(state)) {
                    libraryScreen.bind(state, model.itemsById, model.libraryItems, app, scale, heroBmp, snap = snap, suppressVisualFocus = suppressVisualFocus)
                } else {
                    homeScreen.bind(state, model.itemsById, model.libraryItems, heroTitleText, model.timeText, app, scale, heroBmp, snap = snap, suppressVisualFocus = suppressVisualFocus)
                }
            }
            RouteId.S03 -> shelfScreen.bind(state, model.timeText, app, scale, heroBmp)
            RouteId.S04 -> libraryScreen.bind(state, model.itemsById, model.libraryItems, app, scale, heroBmp, snap = snap, suppressVisualFocus = suppressVisualFocus)
            RouteId.S05 -> tileMenuScreen.bind(
                state,
                model.itemsById,
                model.s05Options,
                app,
                scale,
                heroBmp,
                parentFrame = state.stack.dropLast(1).lastOrNull()
            )
            RouteId.S05b -> tileMenuScreen.bindS05b(state, model.itemsById, app, scale, heroBmp)
            RouteId.S05c -> tileMenuScreen.bindS05c(state, app, scale, heroBmp)
            RouteId.S06b -> folderScreen.bind(state, model.itemsById, app, scale, heroBmp, suppressVisualFocus = suppressVisualFocus)
            RouteId.S07 -> recentsScreen.bind(state, model.itemsById, app, scale, heroBmp, suppressVisualFocus = suppressVisualFocus)
            RouteId.S08 -> searchScreen.bind(state, model.searchResults, app, scale, heroBmp)
            RouteId.S09 -> controlScreen.bind(state, app, scale, model.timeText)
            RouteId.S10 -> profilePickerScreen.bind(state, app, scale, snap = snap)
            RouteId.S10b -> avatarPickerScreen.bind(state, app, scale, heroBmp)
            RouteId.S11, RouteId.S12 -> preferencesScreen.bind(state, model.itemsById, app, scale, heroBmp)
            RouteId.S13 -> {
                sheet.bindS13(
                    titleText = str(state.sheetTitleKey ?: "tile_internet"),
                    providerText = str(state.sheetProviderKey ?: "sheet_silk_provider"),
                    openLabel = str("action_open"),
                    cancelLabel = str("action_cancel"),
                    focusNode = state.top.focus.node,
                    appearance = app,
                    scale = scale,
                    heroBitmap = heroBmp
                )
            }
            RouteId.S14, RouteId.S15, RouteId.S16 -> receiverScreen.bind(state, app, scale, heroBmp)
            RouteId.S17 -> {
                val baseHint = if (state.receiverStatus.errorStage == "media_start") {
                    str("receiver_safari_mirror_hint")
                } else {
                    str(state.receiverStatus.lastErrorCode?.let {
                        dev.kinotv.core.model.Failure.ReceiverFailed(it).userMessageKey
                    } ?: "receiver_error_hint")
                }
                val stageText = when (val stage = state.receiverStatus.errorStage?.takeIf { it.isNotBlank() }) {
                    null -> null
                    "stop" -> str("receiver_state_stopping")
                    else -> {
                        val stageKey = "receiver_stage_$stage"
                        str(stageKey).takeIf { it != stageKey }
                    }
                }
                val fullHint = if (stageText != null) "$stageText · $baseHint" else baseHint
                sheet.bindS17(
                    titleText = str("receiver_error_title"),
                    hintText = fullHint,
                    retryLabel = str("action_retry"),
                    closeLabel = str("action_close"),
                    focusNode = state.top.focus.node,
                    appearance = app,
                    scale = scale,
                    heroBitmap = heroBmp
                )
            }
            RouteId.S19 -> {
                aerialOverlayView.visibility = View.VISIBLE
                aerialOverlayView.stageScale = scale
                aerialOverlayView.reduceMotion = app.reduceMotion
                aerialOverlayView.systemAnimatorScale = state.capabilities.systemAnimatorScale
                aerialOverlayView.highContrast = app.highContrast
                aerialOverlayView.coverBitmap = heroBmp

                val airPlayBlocking = state.receiverStatus.state in setOf(
                    ReceiverConnectionState.PAIRING,
                    ReceiverConnectionState.CONNECTING,
                    ReceiverConnectionState.STREAMING
                )
                if (!suppressVisualFocus && state.isResumed && !airPlayBlocking) {
                    val clips = aerialClipsProvider(state.activeLayout.locale)
                    aerialController.activate(clips, airPlayBlocked = false)
                } else {
                    aerialController.deactivate(if (airPlayBlocking) "airplay_preempt" else "inactive_bind")
                    aerialOverlayView.resetForStaticFallback()
                }

                saverClock.visibility = View.VISIBLE
                saverClock.text = model.timeText
                saverClock.stageScale = scale
                saverClock.fontWeight = 600
                saverClock.textShadow = !app.highContrast
                saverDate.visibility = View.VISIBLE
                saverDate.text = model.dateText
                saverDate.stageScale = scale
                saverDate.fontWeight = 500
                saverDate.textShadow = !app.highContrast
                saverDate.color = 0xEBFFFFFF.toInt()
            }
            RouteId.S25 -> recoveryScreen.bind(state, app, scale, heroBmp)
            RouteId.S25b -> {
                val req = state.confirmRequest
                sheet.bindS25b(
                    titleText = str(req?.titleKey ?: "confirm_switch_screen_title"),
                    hintText = str(req?.hintKey ?: "confirm_projectivy_hint"),
                    cancelLabel = str("action_cancel"),
                    applyLabel = str(req?.applyKey ?: "action_continue"),
                    focusNode = state.top.focus.node,
                    appearance = app,
                    scale = scale,
                    heroBitmap = heroBmp
                )
            }
        }
    }

    private fun clearBackgroundFlagForSlot(slot: ScreenSlot?) {
        val views: List<View> = when (slot) {
            ScreenSlot.HOME -> homeScreen.allViews()
            ScreenSlot.LIBRARY -> libraryScreen.allViews()
            ScreenSlot.TILE_MENU -> tileMenuScreen.modalViews()
            ScreenSlot.FOLDER -> folderScreen.modalViews()
            ScreenSlot.RECENTS -> recentsScreen.modalViews()
            ScreenSlot.CONTROL -> controlScreen.panelViews()
            ScreenSlot.AVATAR_PICKER -> avatarPickerScreen.modalViews()
            ScreenSlot.RECOVERY -> recoveryScreen.modalViews()
            ScreenSlot.SHEET -> sheet.modalViews()
            else -> return
        }
        views.forEach { v ->
            (v.layoutParams as? StageLayout.LayoutParams)?.isBackgroundLayer = false
            backgroundFlaggedViews.remove(v)
        }
    }

    private fun refreshVisibleGlassBackdrops(heroBmp: Bitmap?) {
        val backdrop = heroView.currentBackdropBitmap() ?: heroBmp
        if (backdrop == null || backdrop.isRecycled) return
        for (i in 0 until stage.childCount) {
            val child = stage.getChildAt(i)
            if (child is GlassPlate && child.visibility == View.VISIBLE) {
                val lp = child.layoutParams as? StageLayout.LayoutParams ?: continue
                val vr = lp.virtualRect
                child.updateBackdrop(backdrop, vr.x, vr.y, vr.w, vr.h)
            }
        }
    }

    /**
     * Implements SPEC §4.1 route transition animations using Motion.animateOrSnap:
     * - S02 <-> S04: 220ms, 80px translate + alpha
     * - S09 side panel: 180ms, +56px -> 0 slide + alpha
     * - Modal overlays (S05, S06b, S13, S17, S25, S25b): 180ms, scale 0.96 -> 1 + alpha
     * Snaps synchronously when snapAnimations || reduceMotion || systemAnimatorScale <= 0f.
     */
    private fun runRouteTransition(
        prevRoute: String?,
        activeRoute: String,
        state: UiState,
        scale: Float,
        snapAnimations: Boolean,
        previousState: UiState?
    ) {
        val reversingDock = movingDock.isNotEmpty() &&
            ((prevRoute == RouteId.S02 && activeRoute == RouteId.S04 && usesPinnedLibraryDock(state)) ||
                (prevRoute == RouteId.S04 && activeRoute == RouteId.S02 && previousState != null && usesPinnedLibraryDock(previousState)))
        resetTransitionViews(keepDock = reversingDock)
        val reduceMotion = snapAnimations || state.activeLayout.appearance.reduceMotion
        val sysScale = state.capabilities.systemAnimatorScale

        when {
            (prevRoute == RouteId.S02 && activeRoute == RouteId.S04) -> {
                val content = libraryScreen.allViews().filter { it !in homeScreen.dock.allViews() && it.visibility == View.VISIBLE }
                if (usesPinnedLibraryDock(state)) {
                    val dock = homeScreen.dock.allViews().filter { it.visibility == View.VISIBLE }
                    animateDockLibraryTransition(dock, content, 779f * scale, 80f * scale, reduceMotion, sysScale)
                } else {
                    animateTranslateYAlpha(content, 80f * scale, Motion.DOCK_GRID_MS, Motion.dockGridInterpolator, reduceMotion, sysScale)
                }
            }
            (prevRoute == RouteId.S04 && activeRoute == RouteId.S02) -> {
                val content = homeScreen.allViews().filter { it !in homeScreen.dock.allViews() && it.visibility == View.VISIBLE }
                if (previousState == null || usesPinnedLibraryDock(previousState)) {
                    val dock = homeScreen.dock.allViews().filter { it.visibility == View.VISIBLE }
                    animateDockLibraryTransition(dock, content, -779f * scale, -80f * scale, reduceMotion, sysScale)
                } else {
                    animateTranslateYAlpha(content, -80f * scale, Motion.DOCK_GRID_MS, Motion.dockGridInterpolator, reduceMotion, sysScale)
                }
            }
            activeRoute == RouteId.S09 -> {
                animateControlReveal(opening = true, scale = scale, reduceMotion = reduceMotion, sysScale = sysScale)
            }
            prevRoute == RouteId.S09 && activeRoute != RouteId.S09 -> {
                animateControlReveal(opening = false, scale = scale, reduceMotion = reduceMotion, sysScale = sysScale)
            }
            activeRoute == RouteId.S10 -> {
                val targets = profilePickerScreen.contentViews().filter { it.visibility == View.VISIBLE }
                animateScaleAlpha(targets, 0.96f, Motion.PANEL_IN_MS, Motion.focusInterpolator, reduceMotion, sysScale)
            }
            activeRoute == RouteId.S10b -> {
                val targets = avatarPickerScreen.modalViews().filter { it.visibility == View.VISIBLE }
                animateScaleAlpha(targets, 0.96f, Motion.PANEL_IN_MS, Motion.focusInterpolator, reduceMotion, sysScale)
            }
            activeRoute == RouteId.S05 || activeRoute == RouteId.S05b || activeRoute == RouteId.S05c -> {
                val targets = tileMenuScreen.modalViews().filter { it.visibility == View.VISIBLE }
                animateScaleAlpha(targets, 0.96f, Motion.PANEL_IN_MS, Motion.focusInterpolator, reduceMotion, sysScale)
            }
            activeRoute == RouteId.S06b -> {
                val targets = folderScreen.modalViews().filter { it.visibility == View.VISIBLE }
                animateScaleAlpha(targets, 0.96f, Motion.PANEL_IN_MS, Motion.focusInterpolator, reduceMotion, sysScale)
            }
            activeRoute == RouteId.S07 -> {
                val targets = recentsScreen.modalViews().filter { it.visibility == View.VISIBLE }
                animateScaleAlpha(targets, 0.96f, Motion.PANEL_IN_MS, Motion.focusInterpolator, reduceMotion, sysScale)
            }
            activeRoute == RouteId.S25 -> {
                if (!tryStartInternalTileMorph(prevRoute, activeRoute, scale, reduceMotion, sysScale, previousState)) {
                    val targets = recoveryScreen.modalViews().filter { it.visibility == View.VISIBLE }
                    animateScaleAlpha(targets, 0.96f, Motion.PANEL_IN_MS, Motion.focusInterpolator, reduceMotion, sysScale)
                }
            }
            activeRoute == RouteId.S08 || activeRoute == RouteId.S11 || activeRoute == RouteId.S14 -> {
                tryStartInternalTileMorph(prevRoute, activeRoute, scale, reduceMotion, sysScale, previousState)
            }
            activeRoute == RouteId.S13 || activeRoute == RouteId.S17 || activeRoute == RouteId.S25b -> {
                val targets = sheet.modalViews().filter { it.visibility == View.VISIBLE }
                animateScaleAlpha(targets, 0.96f, Motion.PANEL_IN_MS, Motion.focusInterpolator, reduceMotion, sysScale)
            }
        }
    }

    private fun tryStartInternalTileMorph(
        prevRoute: String?,
        activeRoute: String,
        scale: Float,
        reduceMotion: Boolean,
        sysScale: Float,
        previousState: UiState?
    ): Boolean {
        if (reduceMotion || sysScale <= 0f) return false
        if (prevRoute !in INTERNAL_MORPH_SOURCES || activeRoute !in INTERNAL_MORPH_TARGETS) return false
        val sourceTile = previousState?.let { focusedLaunchTile(it) } ?: return false
        if (sourceTile.width <= 0 || sourceTile.height <= 0) return false
        val cx = (sourceTile.left + sourceTile.right) / 2f + sourceTile.translationX
        val cy = (sourceTile.top + sourceTile.bottom) / 2f + sourceTile.translationY
        val hw = sourceTile.width * sourceTile.scaleX / 2f
        val hh = sourceTile.height * sourceTile.scaleY / 2f
        launchMorphOverlay.start(
            source = RectF(cx - hw, cy - hh, cx + hw, cy + hh),
            startRadiusPx = sourceTile.cornerRadiusVirtual * scale,
            color = sourceTile.resolveMorphFillColor(),
            reduceMotion = false,
            systemAnimatorScale = sysScale,
            iconBitmap = sourceTile.iconBitmap,
            iconDrawable = sourceTile.iconDrawable,
            isBannerDrawable = sourceTile.isBannerDrawable
        )
        return true
    }

    private fun usesPinnedLibraryDock(state: UiState): Boolean =
        (state.top.id == RouteId.S04 || isUnifiedReorder(state)) &&
            state.pinAssignSlot == null && state.folderAssignId == null

    private fun animateTranslateYAlpha(
        targets: List<View>,
        startOffsetY: Float,
        durationMs: Long,
        interpolator: android.view.animation.Interpolator,
        reduceMotion: Boolean,
        sysScale: Float
    ) {
        if (targets.isEmpty()) return
        animatedViews = targets
        transitionAnimator = Motion.animateOrSnap(
            from = 0f,
            to = 1f,
            baseMs = durationMs,
            interpolator = interpolator,
            reduceMotion = reduceMotion,
            systemAnimatorScale = sysScale,
            onUpdate = { p ->
                val ty = startOffsetY * (1f - p)
                for (v in targets) {
                    v.translationY = ty
                    v.alpha = p
                }
            },
            onEnd = {
                for (v in targets) {
                    v.translationY = 0f
                    v.alpha = 1f
                }
            }
        )
    }

    /** Moves the shared pinned dock between the Home baseline and the top library row. */
    private fun animateDockLibraryTransition(
        dockTargets: List<View>,
        contentTargets: List<View>,
        dockStartOffsetY: Float,
        contentStartOffsetY: Float,
        reduceMotion: Boolean,
        sysScale: Float
    ) {
        if (dockTargets.isEmpty() && contentTargets.isEmpty()) return
        val offset = if (movingDock.isEmpty()) dockStartOffsetY else dockMotion.position + dockStartOffsetY
        val speed = dockMotion.velocity
        movingDock = dockTargets
        movingToLibrary = dockStartOffsetY > 0f
        dockTravel = dockStartOffsetY
        movingLibrary = if (movingToLibrary) contentTargets else emptyList()
        dockMotion.reset(offset)
        if (reduceMotion || sysScale <= 0f) {
            dockFrames.stop()
            dockMotion.reset(0f)
        } else {
            dockMotion.impulse(speed)
            dockMotion.retarget(0f, Motion.DOCK_SCROLL_OMEGA, Motion.DOCK_SCROLL_DAMPING)
            dockFrames.start(sysScale)
        }
        positionDock()
        if (reduceMotion || sysScale <= 0f) {
            movingDock = emptyList()
            movingLibrary = emptyList()
        }
        if (movingToLibrary) return
        animatedViews = contentTargets
        transitionAnimator = Motion.animateOrSnap(
            from = 0f,
            to = 1f,
            baseMs = Motion.DOCK_GRID_MS,
            interpolator = Motion.dockGridInterpolator,
            reduceMotion = reduceMotion,
            systemAnimatorScale = sysScale,
            onUpdate = { p ->
                val remaining = 1f - p
                for (v in contentTargets) {
                    v.translationY = contentStartOffsetY * remaining
                    v.alpha = p
                }
            },
            onEnd = {
                for (v in contentTargets) {
                    v.translationY = 0f
                    v.alpha = 1f
                }
            }
        )
    }

    private fun animateTranslateXAlpha(
        targets: List<View>,
        startOffsetX: Float,
        durationMs: Long,
        interpolator: android.view.animation.Interpolator,
        reduceMotion: Boolean,
        sysScale: Float
    ) {
        if (targets.isEmpty()) return
        animatedViews = targets
        transitionAnimator = Motion.animateOrSnap(
            from = 0f,
            to = 1f,
            baseMs = durationMs,
            interpolator = interpolator,
            reduceMotion = reduceMotion,
            systemAnimatorScale = sysScale,
            onUpdate = { p ->
                val tx = startOffsetX * (1f - p)
                for (v in targets) {
                    v.translationX = tx
                    if (v is dev.kinotv.launcher.ui.widgets.ControlGlassTileView) v.invalidate()
                    v.alpha = p
                }
            },
            onEnd = {
                for (v in targets) {
                    v.translationX = 0f
                    v.alpha = 1f
                }
            }
        )
    }

    private fun animateScaleAlpha(
        targets: List<View>,
        startScale: Float,
        durationMs: Long,
        interpolator: android.view.animation.Interpolator,
        reduceMotion: Boolean,
        sysScale: Float
    ) {
        if (targets.isEmpty()) return
        animatedViews = targets
        transitionAnimator = Motion.animateOrSnap(
            from = 0f,
            to = 1f,
            baseMs = durationMs,
            interpolator = interpolator,
            reduceMotion = reduceMotion,
            systemAnimatorScale = sysScale,
            onUpdate = { p ->
                val s = startScale + (1f - startScale) * p
                for (v in targets) {
                    v.scaleX = s
                    v.scaleY = s
                    v.alpha = p
                }
            },
            onEnd = {
                for (v in targets) {
                    v.scaleX = 1f
                    v.scaleY = 1f
                    v.alpha = 1f
                }
            }
        )
    }

    private fun resetTransitionViews(keepDock: Boolean = false) {
        if (!keepDock) {
            dockFrames.stop()
            dockMotion.reset(0f)
            positionDock()
            movingDock = emptyList()
            movingLibrary = emptyList()
            for (v in homeScreen.dock.allViews()) {
                v.translationY = 0f
            }
            stage.invalidate()
        }
        transitionAnimator?.cancel()
        transitionAnimator = null
        for (v in animatedViews) {
            v.translationX = 0f
            v.translationY = 0f
            if (v !is TileView) {
                v.scaleX = 1f
                v.scaleY = 1f
            }
            v.alpha = 1f
        }
        animatedViews = emptyList()
    }

    private fun focusedLaunchTile(state: UiState): TileView? {
        if (state.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) return null
        return when (state.top.id) {
            RouteId.S02 -> homeScreen.focusedTile(state)
            RouteId.S04 -> libraryScreen.focusedTile(state)
            RouteId.S07 -> recentsScreen.focusedTile(state)
            RouteId.S06b -> folderScreen.focusedTile(state)
            else -> null
        }
    }

    fun runLaunchTransition(state: UiState, onDispatch: (Bundle?) -> Unit) {
        val reduceMotion = state.activeLayout.appearance.reduceMotion || state.capabilities.systemAnimatorScale <= 0f
        val tile = focusedLaunchTile(state)
        val options = if (
            reduceMotion ||
            externalLaunchTransitionMode == ExternalLaunchTransitionMode.IMMEDIATE_NO_ANIM ||
            tile == null ||
            tile.visibility != View.VISIBLE ||
            tile.width <= 0 ||
            tile.height <= 0
        ) {
            null
        } else {
            LaunchTransitionOptions.fromView(tile)
        }
        // External launches dispatch immediately without solid LaunchMorphOverlay.
        onDispatch(options)
    }

    fun resetLaunchMorph() {
        launchMorphOverlay.resetImmediate()
    }

    private fun applyWiggleFrame(elapsedMs: Long) {
        val dockTiles = homeScreen.dock.tiles
        for (i in dockTiles.indices) {
            val tile = dockTiles[i]
            if (tile.visibility == View.VISIBLE) {
                val baseAngle = WiggleClock.angleForSlot(elapsedMs, i)
                tile.applyWiggleRotation(if (tile.reorderActive) 0f else baseAngle)
            }
        }
        val libCells = libraryScreen.allCells()
        for (i in libCells.indices) {
            val cell = libCells[i]
            if (cell.visibility == View.VISIBLE) {
                val baseAngle = WiggleClock.angleForSlot(elapsedMs, i + dockTiles.size)
                cell.applyWiggleRotation(if (cell.reorderActive) 0f else baseAngle)
            }
        }
        stage.invalidate()
    }

    /** Deterministic wiggle angle application for visual screenshot checks. */
    fun previewWiggleFrame(elapsedMs: Long) {
        applyWiggleFrame(elapsedMs)
    }

    private fun clearWiggleRotations() {
        homeScreen.dock.tiles.forEach { it.applyWiggleRotation(0f) }
        libraryScreen.allCells().forEach { it.applyWiggleRotation(0f) }
    }

    private fun animateControlReveal(
        opening: Boolean,
        scale: Float,
        reduceMotion: Boolean,
        sysScale: Float
    ) {
        controlPanelAnimator?.cancel()
        controlPanelAnimator = null
        if (reduceMotion || sysScale <= 0f) {
            controlClosing = false
            controlRevealProgress = if (opening) 1f else 0f
            controlScreen.resetRevealVisuals()
            if (!opening) {
                controlScreen.setVisible(false)
                activeSlots = activeSlots - ScreenSlot.CONTROL
            }
            stage.invalidate()
            return
        }

        val startP = controlRevealProgress.coerceIn(0f, 1f)
        val endP = if (opening) 1f else 0f
        val baseDur = if (opening) Motion.CONTROL_OPEN_MS else Motion.CONTROL_CLOSE_MS
        val delta = kotlin.math.abs(endP - startP)
        val durMs = (delta * baseDur).roundToLong().coerceAtLeast(1L)
        controlClosing = !opening
        controlScreen.applyRevealProgress(startP, scale)
        stage.invalidate()

        val interpolator = if (opening) Motion.controlOpenInterpolator else Motion.controlCloseInterpolator
        var canceled = false
        controlPanelAnimator = ValueAnimator.ofFloat(startP, endP).apply {
            duration = durMs
            this.interpolator = interpolator
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                controlRevealProgress = p
                controlScreen.applyRevealProgress(p, scale)
                stage.invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (canceled) return
                    controlPanelAnimator = null
                    controlClosing = false
                    controlRevealProgress = endP
                    controlScreen.resetRevealVisuals()
                    if (!opening) {
                        controlScreen.setVisible(false)
                        activeSlots = activeSlots - ScreenSlot.CONTROL
                    }
                    stage.invalidate()
                }
            })
            start()
        }
    }

    /** Deterministic reveal progress preview for visual screenshot checks. */
    fun previewControlReveal(
        progress: Float,
        scale: Float = stage.currentTransform.scale.toFloat().coerceAtLeast(0.1f)
    ) {
        controlPanelAnimator?.cancel()
        controlPanelAnimator = null
        controlClosing = false
        controlRevealProgress = progress.coerceIn(0f, 1f)
        controlScreen.applyRevealProgress(controlRevealProgress, scale)
        stage.invalidate()
    }

    private fun onAerialPlaybackStateChanged(pbState: AerialPlaybackState) {
        val clip = pbState.currentClip
        if (!pbState.isVideoActive || pbState.isStaticFallback || clip == null) {
            aerialOverlayView.resetForStaticFallback()
            stage.invalidate()
            return
        }
        aerialOverlayView.categoryEyebrow = str(clip.category.labelKey)
        aerialOverlayView.locationTitle = clip.locationSubtitle ?: clip.title
        aerialOverlayView.showLocationCaption = true
        if (!pbState.firstFrameRendered) {
            aerialOverlayView.setVideoPreparing()
        } else {
            aerialOverlayView.setVideoFirstFrameRendered(true)
        }
        stage.invalidate()
    }

    /** Deterministic Aerial active-playback preview for visual screenshot checks. */
    fun previewAerialPlayingForTest(clip: AerialClip, categoryLabel: String = str(clip.category.labelKey)) {
        aerialOverlayView.visibility = View.VISIBLE
        aerialOverlayView.previewPlayingForTest(
            eyebrow = categoryLabel,
            title = clip.locationSubtitle ?: clip.title
        )
        stage.invalidate()
    }

    fun cancelAnimations() {
        aerialController.deactivate("cancel_animations")
        aerialOverlayView.cancelAnimations()
        controlPanelAnimator?.cancel()
        controlPanelAnimator = null
        controlClosing = false
        controlRevealProgress = 0f
        controlScreen.resetRevealVisuals()
        if (lastRouteId != RouteId.S09) {
            controlScreen.setVisible(false)
            activeSlots = activeSlots - ScreenSlot.CONTROL
        }
        wiggleClock.stop()
        clearWiggleRotations()
        launchMorphOverlay.resetImmediate()
        resetTransitionViews()
        homeScreen.dock.cancelAnimations()
        libraryScreen.cancelAnimations()
        loadingSpinner.stop()
        receiverScreen.stopSpinners()
        preferencesScreen.stopSpinners()
        pressedTile?.resetPressImmediate()
        pressedTile = null
        heroView.cancelPendingWallpaperLoad()
    }

    private fun isOverlayRoute(id: String): Boolean = id in setOf(
        RouteId.S05,
        RouteId.S05b,
        RouteId.S05c,
        RouteId.S06b,
        RouteId.S07,
        RouteId.S09,
        RouteId.S13,
        RouteId.S15,
        RouteId.S17,
        RouteId.S25,
        RouteId.S25b
    )

    companion object {
        private val INTERNAL_MORPH_SOURCES = setOf(
            RouteId.S02,
            RouteId.S04,
            RouteId.S06b,
            RouteId.S07
        )
        private val INTERNAL_MORPH_TARGETS = setOf(
            RouteId.S08,
            RouteId.S11,
            RouteId.S14,
            RouteId.S25
        )
    }
}
