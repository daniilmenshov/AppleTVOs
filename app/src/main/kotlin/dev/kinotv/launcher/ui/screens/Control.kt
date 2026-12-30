package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.ControlTab
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.R
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AvatarCircleView
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.ControlGlassTileView
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop

/**
 * S09 Control Center (R1) & Quick Profiles tab (R2) scaled to M6.8/M6.9 567x518 geometry:
 * - Zero full-height slab! Independent floating clear Liquid Glass controls share a single 480x270 blur.
 * - Header y=46..114: 32px right-aligned clock beside white 68x68 active tab pill & 48x48 profile avatar.
 * - R1 Controls (x=1301..1868, y=128..646, 567x518, clearance 138px above dock y=784):
 *   - Left big square 272x248 R=54: AirPlay (S09_RECEIVER, cyan accent + live state)
 *   - Right pills 272x114 R=54 (20px gap): Wi-Fi (live status) & Bluetooth
 *   - Middle capsules 272x114 R=54 (20px gap): Недавние (S07) & Настройки (S11)
 *   - Bottom row 4 circles d=122 step 148 (y=524..646): Профили, Поиск, Заставка, Правка
 * - R2 Profiles: 2-column 168px portrait grid clearing the dock cleanly (row3 label bottom = 780 < 784).
 */
internal class Control(
    private val context: Context,
    private val stage: StageLayout,
    private val sharedBackdrop: SharedGlassBackdrop,
    private val str: (String) -> String,
    @Suppress("UNUSED_PARAMETER") private val strFmt: (String, Array<Any>) -> String
) {
    private val edgeScrim = RightEdgeScrimView(context)
    private val clockLabel = ClockView.LabelView(context).apply {
        fontWeight = 500
        textSizeVirtual = 32f
        alignEnd = true
        tabularNums = false
        clockStyle = true
        color = 0xEBFFFFFF.toInt()
    }
    private val tabControls: ControlGlassTileView = ControlGlassTileView(context, sharedBackdrop).apply {
        style = ControlGlassTileView.Style.CIRCLE
        cornerRadiusVirtual = 34f
        icon = loadIcon(R.drawable.ic_panel_controls)
    }
    private val tabProfiles = AvatarCircleView(context).apply {
        showActiveBadge = false
        drawSubtleBorder = true
    }

    // R1 floating controls — M6.9 layout in 567x518 geometry (x=1301..1868, y=128..646):
    // Big left: AirPlay; Right top pills: Wi-Fi, Bluetooth; Middle capsules: Recents, Settings;
    // Bottom 4 circles: Profiles, Search, Saver, Edit Tiles.
    private val btnReceiver = makeTile(ControlGlassTileView.Style.LARGE_SQUARE, 54f, R.drawable.ic_panel_airplay).apply {
        accentIconColor = 0xFF00D4FF.toInt()
    }
    private val btnWifi = makeTile(ControlGlassTileView.Style.WIDE_PILL, 54f, R.drawable.ic_panel_wifi).apply {
        iconBadgeBackdrop = true
    }
    private val btnBluetooth = makeTile(ControlGlassTileView.Style.WIDE_PILL, 54f, R.drawable.ic_panel_bluetooth).apply {
        iconBadgeBackdrop = true
    }
    private val btnRecents = makeTile(ControlGlassTileView.Style.CAPSULE, 54f, R.drawable.ic_panel_recents)
    private val btnSettings = makeTile(ControlGlassTileView.Style.CAPSULE, 54f, R.drawable.ic_panel_settings)
    private val btnProfiles = makeTile(ControlGlassTileView.Style.CIRCLE, 61f, R.drawable.ic_panel_profiles)
    private val btnSearch = makeTile(ControlGlassTileView.Style.CIRCLE, 61f, R.drawable.ic_panel_search)
    private val btnSaver = makeTile(ControlGlassTileView.Style.CIRCLE, 61f, R.drawable.ic_panel_saver)
    private val btnManageTiles = makeTile(ControlGlassTileView.Style.CIRCLE, 61f, R.drawable.ic_panel_edit)
    private val receiverSpinner = dev.kinotv.launcher.ui.widgets.AppleSpinnerView(context)

    private val controlTiles: List<ControlGlassTileView> = listOf(
        btnReceiver, btnWifi, btnBluetooth, btnRecents, btnSettings,
        btnProfiles, btnSearch, btnSaver, btnManageTiles
    )

    // R2 Quick Profiles pool (up to MAX_PROFILES = 6 slots)
    private val profileAvatars = List(Layout.MAX_PROFILES) {
        AvatarCircleView(context).apply {
            showActiveBadge = true
            drawSubtleBorder = false
            sharedBackdrop = this@Control.sharedBackdrop
            addIcon = loadIcon(R.drawable.ic_tile_add)
        }
    }
    private val profileLabels = List(Layout.MAX_PROFILES) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 23f
            color = Theme.TEXT_PRIMARY
        }
    }

    private val baseScales = HashMap<View, Float>(24)
    private var isProfilesMode = false
    private var attached = false
    private var visible = false

    private fun loadIcon(resId: Int) = try {
        context.getDrawable(resId)?.mutate()
    } catch (_: Exception) {
        null
    }

    private fun makeTile(style: ControlGlassTileView.Style, radius: Float, iconRes: Int): ControlGlassTileView =
        ControlGlassTileView(context, sharedBackdrop).apply {
            this.style = style
            this.cornerRadiusVirtual = radius
            this.icon = loadIcon(iconRes)
        }

    private fun addControl(v: View, nodeId: String, x: Int, y: Int, w: Int, h: Int, z: Float = Z_ITEM) {
        if (v is ControlGlassTileView) {
            v.virtualRectX = x; v.virtualRectY = y; v.virtualW = w; v.virtualH = h
        } else if (v is AvatarCircleView) {
            v.virtualRectX = x; v.virtualRectY = y; v.virtualW = w; v.virtualH = h
        }
        stage.addNode(v, nodeId, x, y, w, h, zOrder = z)
    }

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(edgeScrim, "", 0, 0, 1920, 1080, zOrder = Z_SCRIM, fullBleed = true)
        // Enlarged header: right-aligned 32px clock beside white 68x68 active tab & 48x48 avatar
        stage.addNode(clockLabel, "ctrlClock", 1480, 58, 238, 44, zOrder = Z_ITEM)
        addControl(tabControls, FocusGraph.S09_TAB_CONTROLS, 1738, 46, 68, 68, z = Z_HEADER)
        addControl(tabProfiles, FocusGraph.S09_TAB_PROFILES, 1820, 56, 48, 48, z = Z_HEADER)

        // R1 Controls enlarged 567x518 geometry (x=1301..1868, y=128..646)
        addControl(btnReceiver, FocusGraph.S09_RECEIVER, 1301, 128, 272, 248)
        stage.addNode(receiverSpinner, "ctrlReceiverSpinner", 1524, 150, 28, 28, zOrder = Z_FOCUSED + 0.1f)
        addControl(btnWifi, FocusGraph.S09_WIFI, 1596, 128, 272, 114)
        addControl(btnBluetooth, FocusGraph.S09_BLUETOOTH, 1596, 262, 272, 114)
        addControl(btnRecents, FocusGraph.S09_RECENTS, 1301, 396, 272, 114)
        addControl(btnSettings, FocusGraph.S09_SETTINGS, 1596, 396, 272, 114)
        addControl(btnProfiles, FocusGraph.S09_PROFILES, 1301, 524, 122, 122)
        addControl(btnSearch, FocusGraph.S09_SEARCH, 1449, 524, 122, 122)
        addControl(btnSaver, FocusGraph.S09_SAVER, 1597, 524, 122, 122)
        addControl(btnManageTiles, FocusGraph.S09_MANAGE_TILES, 1745, 524, 122, 122)

        // R2 Quick Profiles: 168px circular portraits balanced inside x=1301..1868, clearing the dock (row3 label bottom = 780 < 784)
        for (i in 0 until Layout.MAX_PROFILES) {
            val cx = if (i % 2 == 0) 1456 else 1716
            val cy = 214 + (i / 2) * 220
            val d = 168
            addControl(profileAvatars[i], FocusGraph.profileNode(i), cx - d / 2, cy - d / 2, d, d, z = Z_ITEM)
            stage.addNode(profileLabels[i], "profileLabel$i", cx - 112, cy + d / 2 + 6, 224, 36, zOrder = Z_ITEM)
        }
    }

    fun setVisible(v: Boolean) {
        visible = v
        val vis = if (v) View.VISIBLE else View.GONE
        edgeScrim.visibility = vis
        clockLabel.visibility = vis
        tabControls.visibility = vis
        tabProfiles.visibility = vis
        if (!v) {
            receiverSpinner.stop()
            receiverSpinner.visibility = View.GONE
            resetRevealVisuals()
            controlTiles.forEach { it.visibility = View.GONE; it.animate().cancel(); it.scaleX = 1f; it.scaleY = 1f }
            profileAvatars.forEach { it.visibility = View.GONE; it.animate().cancel(); it.scaleX = 1f; it.scaleY = 1f }
            profileLabels.forEach { it.visibility = View.GONE }
        }
    }

    fun panelViews(): List<View> = buildList {
        add(clockLabel)
        add(tabControls)
        add(tabProfiles)
        addAll(controlTiles)
        addAll(profileAvatars)
        addAll(profileLabels)
    }

    fun rowIndexFor(v: View): Int = when (v) {
        clockLabel, tabControls, tabProfiles -> 0
        btnReceiver, btnWifi, profileAvatars[0], profileAvatars[1], profileLabels[0], profileLabels[1] -> 1
        btnBluetooth, profileAvatars[2], profileAvatars[3], profileLabels[2], profileLabels[3] -> 2
        btnRecents, btnSettings, profileAvatars[4], profileAvatars[5], profileLabels[4], profileLabels[5] -> 3
        else -> 4
    }

    /** Applies downward clip-reveal + uniform scale (never stretches text) with 20ms per-row stagger. */
    fun applyRevealProgress(progress: Float, stageScale: Float) {
        val p = progress.coerceIn(0f, 1f)
        edgeScrim.alpha = p
        val panelBottomV = if (isProfilesMode) 784f else 660f
        val clipBottomPx = if (p >= 0.999f) Float.POSITIVE_INFINITY else (118f + (panelBottomV - 118f) * p) * stageScale
        for (v in panelViews()) {
            if (v.visibility != View.VISIBLE) continue
            val row = rowIndexFor(v)
            val start = (row * dev.kinotv.launcher.ui.Motion.CONTROL_ROW_STAGGER_MS.toFloat() /
                dev.kinotv.launcher.ui.Motion.CONTROL_OPEN_MS.toFloat()).coerceAtMost(0.45f)
            val rowP = ((p - start) / (1f - start)).coerceIn(0f, 1f)
            val revealScale = dev.kinotv.launcher.ui.Motion.CONTROL_REVEAL_MIN_SCALE +
                (1f - dev.kinotv.launcher.ui.Motion.CONTROL_REVEAL_MIN_SCALE) * rowP
            val baseScale = baseScales[v] ?: 1f
            v.scaleX = baseScale * revealScale
            v.scaleY = baseScale * revealScale
            val lp = v.layoutParams as? StageLayout.LayoutParams
            val topV = lp?.virtualRect?.y?.toFloat() ?: 46f
            v.translationY = ((topV - 46f) * stageScale) * (revealScale - 1f)
            v.alpha = rowP
            lp?.clipBottomStagePx = clipBottomPx
            if (v is ControlGlassTileView) v.invalidate()
        }
    }

    fun resetRevealVisuals() {
        edgeScrim.alpha = 1f
        for (v in panelViews()) {
            val lp = v.layoutParams as? StageLayout.LayoutParams
            lp?.clipBottomStagePx = Float.POSITIVE_INFINITY
            v.translationY = 0f
            v.translationX = 0f
            v.alpha = 1f
            val baseScale = baseScales[v] ?: 1f
            v.scaleX = baseScale
            v.scaleY = baseScale
        }
    }

    fun updateClockOnly(timeText: String) {
        if (visible && clockLabel.visibility == View.VISIBLE) {
            clockLabel.text = timeText
        }
    }

    fun bind(state: UiState, appearance: Appearance, scale: Float, timeText: String = "21:41") {
        visible = true
        edgeScrim.visibility = View.VISIBLE
        edgeScrim.highContrast = appearance.highContrast
        isProfilesMode = state.s09Tab == ControlTab.PROFILES
        edgeScrim.profilesMode = isProfilesMode

        val focusNode = state.top.focus.node
        val onProfilesTab = isProfilesMode
        val fontScale = appearance.effectiveFontScale

        clockLabel.visibility = View.VISIBLE
        clockLabel.text = timeText
        clockLabel.stageScale = scale
        baseScales[clockLabel] = 1f

        // Header tab buttons
        tabControls.visibility = View.VISIBLE
        tabControls.activeTab = !onProfilesTab
        tabControls.controlFocused = focusNode == FocusGraph.S09_TAB_CONTROLS
        tabControls.reduceTransparency = appearance.reduceTransparency
        tabControls.highContrast = appearance.highContrast
        tabControls.reduceMotion = appearance.reduceMotion
        tabControls.stageScale = scale
        tabControls.contentDescription = str("control_title")
        baseScales[tabControls] = 1f

        val activeProfile = state.activeLayout.currentProfile()
        val profileIds = state.activeLayout.profiles.map { it.id }
        val activePalette = Theme.avatarPalette(activeProfile.id, profileIds)
        tabProfiles.visibility = View.VISIBLE
        tabProfiles.initial = activeProfile.avatarInitial
        tabProfiles.monogram = activeProfile.avatarMonogram
        tabProfiles.avatarSpec = activeProfile.avatar
        tabProfiles.profileId = activeProfile.id
        tabProfiles.profileIds = profileIds
        tabProfiles.gradientTop = activePalette.top
        tabProfiles.gradientBottom = activePalette.bottom
        tabProfiles.stageScale = scale
        tabProfiles.avatarFocused = focusNode == FocusGraph.S09_TAB_PROFILES
        tabProfiles.activeHeaderRing = onProfilesTab
        tabProfiles.highContrast = appearance.highContrast
        tabProfiles.reduceMotion = appearance.reduceMotion
        tabProfiles.contentDescription = "${str("control_profiles")}, ${activeProfile.title}"
        baseScales[tabProfiles] = 1f

        if (!onProfilesTab) {
            profileAvatars.forEach { it.visibility = View.GONE }
            profileLabels.forEach { it.visibility = View.GONE }
            bindControlsGrid(state, focusNode, appearance, scale, fontScale)
        } else {
            receiverSpinner.stop()
            receiverSpinner.visibility = View.GONE
            controlTiles.forEach { it.visibility = View.GONE }
            bindProfilesGrid(state, focusNode, appearance, scale, fontScale)
        }
    }

    private fun bindControlsGrid(
        state: UiState,
        focusNode: String,
        appearance: Appearance,
        scale: Float,
        fontScale: Float
    ) {
        val receiverSub = when (state.receiverStatus.state) {
            ReceiverConnectionState.STREAMING -> str("receiver_state_streaming")
            ReceiverConnectionState.ADVERTISED -> str("receiver_state_advertised")
            ReceiverConnectionState.PAIRING -> str("receiver_state_pairing")
            ReceiverConnectionState.CONNECTING -> str("receiver_state_connecting")
            ReceiverConnectionState.STARTING -> str("receiver_state_starting")
            ReceiverConnectionState.STOPPING -> str("receiver_state_stopping")
            ReceiverConnectionState.MISSING -> str("receiver_state_missing")
            ReceiverConnectionState.UNKNOWN -> str("receiver_state_unknown")
            ReceiverConnectionState.ERROR -> str("receiver_state_error")
            ReceiverConnectionState.OFF -> str("receiver_state_off")
        }

        val wifiSub = when {
            state.networkConnected == false -> str("net_offline")
            state.networkTransport == "ethernet" -> str("net_ethernet")
            state.networkTransport == "wifi" -> str("net_wifi")
            state.networkConnected == true -> str("net_connected")
            else -> null
        }

        val specs = listOf(
            Triple(btnReceiver, FocusGraph.S09_RECEIVER, str("tile_airplay") to receiverSub),
            Triple(btnWifi, FocusGraph.S09_WIFI, str("control_wifi") to wifiSub),
            Triple(btnBluetooth, FocusGraph.S09_BLUETOOTH, str("control_bluetooth") to str("control_bluetooth_sub")),
            Triple(btnRecents, FocusGraph.S09_RECENTS, str("control_recents") to null),
            Triple(btnSettings, FocusGraph.S09_SETTINGS, str("control_settings") to null),
            Triple(btnProfiles, FocusGraph.S09_PROFILES, str("control_profiles") to null),
            Triple(btnSearch, FocusGraph.S09_SEARCH, str("control_search") to null),
            Triple(btnSaver, FocusGraph.S09_SAVER, str("control_saver") to null),
            Triple(btnManageTiles, FocusGraph.S09_MANAGE_TILES, (if (state.tileEditMode) str("control_manage_tiles_done") else str("control_edit_short")) to null)
        )

        for ((tile, id, labelPair) in specs) {
            val isFocused = focusNode == id
            tile.visibility = View.VISIBLE
            tile.title = labelPair.first
            tile.subtitle = labelPair.second
            tile.controlFocused = isFocused
            tile.reduceTransparency = appearance.reduceTransparency
            tile.highContrast = appearance.highContrast
            tile.reduceMotion = appearance.reduceMotion
            tile.stageScale = scale
            tile.fontScale = fontScale
            tile.contentDescription = if (labelPair.second != null) "${labelPair.first}, ${labelPair.second}" else labelPair.first
            val lp = tile.layoutParams as? StageLayout.LayoutParams
            val targetZ = if (isFocused) Z_FOCUSED else Z_ITEM
            if (lp != null && lp.zOrder != targetZ) {
                lp.zOrder = targetZ
                stage.invalidateDrawingOrder()
            }
            val targetScale = if (isFocused && !appearance.reduceMotion) 1.04f else 1f
            baseScales[tile] = targetScale
            tile.scaleX = targetScale
            tile.scaleY = targetScale
        }

        val showRxSpinner = state.receiverStatus.state in setOf(
            ReceiverConnectionState.STARTING,
            ReceiverConnectionState.CONNECTING,
            ReceiverConnectionState.STOPPING
        )
        receiverSpinner.visibility = if (showRxSpinner) View.VISIBLE else View.GONE
        receiverSpinner.spinnerColor = if (focusNode == FocusGraph.S09_RECEIVER) 0xFF111216.toInt() else 0xFFFFFFFF.toInt()
        receiverSpinner.reduceMotion = appearance.reduceMotion
        receiverSpinner.systemAnimatorScale = state.capabilities.systemAnimatorScale
        if (showRxSpinner) receiverSpinner.start() else receiverSpinner.stop()
    }

    private fun bindProfilesGrid(
        state: UiState,
        focusNode: String,
        appearance: Appearance,
        scale: Float,
        fontScale: Float
    ) {
        val profiles = state.activeLayout.profiles
        val profileIds = profiles.map { it.id }
        val activeId = state.activeLayout.activeProfile
        val showAdd = profiles.size < Layout.MAX_PROFILES
        val total = (profiles.size + if (showAdd) 1 else 0).coerceAtMost(Layout.MAX_PROFILES)

        for (i in 0 until Layout.MAX_PROFILES) {
            val avatar = profileAvatars[i]
            val label = profileLabels[i]
            if (i >= total) {
                avatar.visibility = View.GONE
                label.visibility = View.GONE
                continue
            }
            val isAdd = showAdd && i == profiles.size
            val nodeId = if (isAdd) FocusGraph.PROFILE_ADD else FocusGraph.profileNode(i)
            val isFocused = focusNode == nodeId

            avatar.visibility = View.VISIBLE
            label.visibility = View.VISIBLE
            val lp = avatar.layoutParams as StageLayout.LayoutParams
            lp.nodeId = nodeId
            val nextZ = if (isFocused) Z_FOCUSED else Z_ITEM
            if (lp.zOrder != nextZ) {
                lp.zOrder = nextZ
                stage.invalidateDrawingOrder()
            }

            avatar.stageScale = scale
            avatar.highContrast = appearance.highContrast
            avatar.reduceTransparency = appearance.reduceTransparency
            avatar.reduceMotion = appearance.reduceMotion
            avatar.avatarFocused = isFocused
            avatar.showFocusRingInNormalMode = isAdd

            if (isAdd) {
                avatar.isAddButton = true
                avatar.lightGlassAddButton = false
                avatar.isActiveProfile = false
                avatar.profileId = null
                avatar.contentDescription = str("profile_add")
                label.text = str("profile_add")
            } else {
                val p = profiles[i]
                val palette = Theme.avatarPalette(p.id, profileIds)
                avatar.isAddButton = false
                avatar.initial = p.avatarInitial
                avatar.monogram = p.avatarMonogram
                avatar.avatarSpec = p.avatar
                avatar.profileId = p.id
                avatar.profileIds = profileIds
                avatar.gradientTop = palette.top
                avatar.gradientBottom = palette.bottom
                avatar.isActiveProfile = p.id == activeId
                avatar.contentDescription = p.title
                label.text = p.title
            }
            label.stageScale = scale
            label.textSizeVirtual = (22.5f * fontScale).coerceAtMost(29f)
            label.fontWeight = if (isFocused) 600 else 400
            label.color = if (isFocused) Theme.TEXT_PRIMARY else 0xD4E2ECF8.toInt()
            baseScales[label] = 1f

            val targetScale = if (isFocused && !appearance.reduceMotion) 1.07f else 1f
            baseScales[avatar] = targetScale
            avatar.scaleX = targetScale
            avatar.scaleY = targetScale
        }
    }

    private class RightEdgeScrimView(context: Context) : View(context) {
        var highContrast: Boolean = false
            set(value) { if (field != value) { field = value; lastW = -1; invalidate() } }
        var profilesMode: Boolean = false
            set(value) { if (field != value) { field = value; lastW = -1; invalidate() } }
        private val paint = Paint()
        private var lastW = -1

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            if (width != lastW) {
                lastW = width
                // Restrained right vignette so vivid wallpaper colors shine richly through Liquid Glass
                val edgeAlpha = when {
                    highContrast -> 0xA8
                    profilesMode -> 0x52
                    else -> 0x1E
                }
                paint.shader = LinearGradient(
                    width * 0.58f, 0f, width.toFloat(), 0f,
                    intArrayOf(0x00060B14, (edgeAlpha shl 24) or 0x060B14),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    companion object {
        const val Z_SCRIM = 7.60f
        const val Z_ITEM = 7.75f
        const val Z_HEADER = 7.80f
        const val Z_FOCUSED = 7.90f
    }
}
