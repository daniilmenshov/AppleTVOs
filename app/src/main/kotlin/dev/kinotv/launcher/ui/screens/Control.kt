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
 * S09 Control Center (R1) & Quick Profiles tab (R2) per DESIGN.md M6.1:
 * - Zero full-height slab! Independent floating Liquid Glass buttons share a single 480x270 blur.
 * - Header y=68: local clock left (x=1422), controls & profiles tab buttons right (x=1736, 1804).
 * - R1 Controls (x=1422..1856, y=130..558): big square 210x210, two pills 206x94, capsule pair h=92, 4 circles d=94 step 112.
 * - R2 Profiles: compact 2-column portrait grid above the dock, with active checkmark & "+" Add.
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
        fontWeight = 600
        textSizeVirtual = 38f
        color = Theme.TEXT_PRIMARY
    }
    private val tabControls: ControlGlassTileView = ControlGlassTileView(context, sharedBackdrop).apply {
        style = ControlGlassTileView.Style.CIRCLE
        cornerRadiusVirtual = 26f
        icon = loadIcon(R.drawable.ic_panel_controls)
    }
    private val tabProfiles = AvatarCircleView(context).apply {
        showActiveBadge = false
        drawSubtleBorder = true
    }

    // R1 floating controls
    private val btnAllApps = makeTile(ControlGlassTileView.Style.LARGE_SQUARE, 38f, R.drawable.ic_tile_launcher)
    private val btnReceiver = makeTile(ControlGlassTileView.Style.WIDE_PILL, 47f, R.drawable.ic_panel_airplay).apply {
        accentIconColor = 0xFF4CA5F5.toInt()
    }
    private val btnSettings = makeTile(ControlGlassTileView.Style.WIDE_PILL, 47f, R.drawable.ic_panel_settings)
    private val btnManageTiles = makeTile(ControlGlassTileView.Style.CAPSULE, 46f, R.drawable.ic_tile_edit)
    private val btnSaver = makeTile(ControlGlassTileView.Style.CAPSULE, 46f, R.drawable.ic_panel_saver)
    private val btnSearch = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_panel_search)
    private val btnAccess = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_tile_access)
    private val btnRecovery = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_panel_recovery)
    private val btnProfiles = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_tile_profiles)

    private val controlTiles: List<ControlGlassTileView> = listOf(
        btnAllApps, btnReceiver, btnSettings, btnManageTiles, btnSaver,
        btnSearch, btnAccess, btnRecovery, btnProfiles
    )

    // R2 Quick Profiles pool (up to MAX_PROFILES = 6 slots)
    private val profileAvatars = List(Layout.MAX_PROFILES) {
        AvatarCircleView(context).apply {
            showActiveBadge = true
            drawSubtleBorder = true
            addIcon = loadIcon(R.drawable.ic_tile_add)
        }
    }
    private val profileLabels = List(Layout.MAX_PROFILES) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 25f
            color = Theme.TEXT_PRIMARY
        }
    }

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

    private fun addControl(v: View, nodeId: String, x: Int, y: Int, w: Int, h: Int, z: Float = 6.2f) {
        if (v is ControlGlassTileView) {
            v.virtualRectX = x; v.virtualRectY = y; v.virtualW = w; v.virtualH = h
        }
        stage.addNode(v, nodeId, x, y, w, h, zOrder = z)
    }

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(edgeScrim, "", 0, 0, 1920, 1080, zOrder = 5.5f, fullBleed = true)
        stage.addNode(clockLabel, "ctrlClock", 1422, 68, 280, 52, zOrder = 6.2f)
        addControl(tabControls, FocusGraph.S09_TAB_CONTROLS, 1736, 68, 52, 52, z = 6.3f)
        stage.addNode(tabProfiles, FocusGraph.S09_TAB_PROFILES, 1804, 68, 52, 52, zOrder = 6.3f)

        // R1 Controls exact DESIGN.md geometry (x=1422..1856, y=130..558)
        addControl(btnAllApps, FocusGraph.S09_ALL_APPS, 1422, 130, 210, 210)
        addControl(btnReceiver, FocusGraph.S09_RECEIVER, 1650, 130, 206, 94)
        addControl(btnSettings, FocusGraph.S09_SETTINGS, 1650, 246, 206, 94)
        addControl(btnManageTiles, FocusGraph.S09_MANAGE_TILES, 1422, 356, 210, 92)
        addControl(btnSaver, FocusGraph.S09_SAVER, 1650, 356, 206, 92)
        addControl(btnSearch, FocusGraph.S09_SEARCH, 1422, 464, 94, 94)
        addControl(btnAccess, FocusGraph.S09_ACCESS, 1534, 464, 94, 94)
        addControl(btnRecovery, FocusGraph.S09_RECOVERY, 1646, 464, 94, 94)
        addControl(btnProfiles, FocusGraph.S09_PROFILES, 1758, 464, 94, 94)

        // R2 portrait grid clears the dock and leaves the header row unobstructed.
        for (i in 0 until Layout.MAX_PROFILES) {
            val cx = if (i % 2 == 0) 1530 else 1735
            val cy = 205 + (i / 2) * 195
            stage.addNode(profileAvatars[i], FocusGraph.profileNode(i), cx - 72, cy - 72, 144, 144, zOrder = 6.2f)
            stage.addNode(profileLabels[i], "profileLabel$i", cx - 95, cy + 81, 190, 32, zOrder = 6.2f)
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

    fun updateClockOnly(timeText: String) {
        if (visible && clockLabel.visibility == View.VISIBLE) {
            clockLabel.text = timeText
        }
    }

    fun bind(state: UiState, appearance: Appearance, scale: Float, timeText: String = "21:41") {
        visible = true
        edgeScrim.visibility = View.VISIBLE
        edgeScrim.highContrast = appearance.highContrast
        edgeScrim.profilesMode = state.s09Tab == ControlTab.PROFILES

        val focusNode = state.top.focus.node
        val onProfilesTab = state.s09Tab == ControlTab.PROFILES
        val fontScale = appearance.effectiveFontScale

        clockLabel.visibility = View.VISIBLE
        clockLabel.text = timeText
        clockLabel.stageScale = scale

        // Header tab buttons (y=68)
        tabControls.visibility = View.VISIBLE
        tabControls.activeTab = !onProfilesTab
        tabControls.controlFocused = focusNode == FocusGraph.S09_TAB_CONTROLS
        tabControls.reduceTransparency = appearance.reduceTransparency
        tabControls.highContrast = appearance.highContrast
        tabControls.reduceMotion = appearance.reduceMotion
        tabControls.stageScale = scale
        tabControls.contentDescription = str("control_title")

        val activeProfile = state.activeLayout.currentProfile()
        val profileIds = state.activeLayout.profiles.map { it.id }
        val activePalette = Theme.avatarPalette(activeProfile.id, profileIds)
        tabProfiles.visibility = View.VISIBLE
        tabProfiles.initial = activeProfile.avatarInitial
        tabProfiles.profileId = activeProfile.id
        tabProfiles.profileIds = profileIds
        tabProfiles.gradientTop = activePalette.top
        tabProfiles.gradientBottom = activePalette.bottom
        tabProfiles.stageScale = scale
        tabProfiles.avatarFocused = focusNode == FocusGraph.S09_TAB_PROFILES
        tabProfiles.highContrast = appearance.highContrast
        tabProfiles.reduceMotion = appearance.reduceMotion
        tabProfiles.contentDescription = "${str("control_profiles")}, ${activeProfile.title}"

        if (!onProfilesTab) {
            profileAvatars.forEach { it.visibility = View.GONE }
            profileLabels.forEach { it.visibility = View.GONE }
            bindControlsGrid(state, focusNode, appearance, scale, fontScale)
        } else {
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

        val specs = listOf(
            Triple(btnAllApps, FocusGraph.S09_ALL_APPS, str("control_all_apps") to null),
            Triple(btnReceiver, FocusGraph.S09_RECEIVER, str("tile_airplay") to receiverSub),
            Triple(btnSettings, FocusGraph.S09_SETTINGS, str("control_settings") to null),
            Triple(btnManageTiles, FocusGraph.S09_MANAGE_TILES, (if (state.tileEditMode) str("control_manage_tiles_done") else str("control_edit_short")) to null),
            Triple(btnSaver, FocusGraph.S09_SAVER, str("control_saver") to null),
            Triple(btnSearch, FocusGraph.S09_SEARCH, str("control_search") to null),
            Triple(btnAccess, FocusGraph.S09_ACCESS, str("control_access") to null),
            Triple(btnRecovery, FocusGraph.S09_RECOVERY, str("control_recovery") to null),
            Triple(btnProfiles, FocusGraph.S09_PROFILES, str("control_profiles") to null)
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
            val targetZ = if (isFocused) 6.6f else 6.2f
            if (lp != null && lp.zOrder != targetZ) {
                lp.zOrder = targetZ
                stage.invalidateDrawingOrder()
            }
            val targetScale = if (isFocused && !appearance.reduceMotion) 1.04f else 1f
            tile.scaleX = targetScale
            tile.scaleY = targetScale
        }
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
            (avatar.layoutParams as StageLayout.LayoutParams).nodeId = nodeId
            (avatar.layoutParams as StageLayout.LayoutParams).zOrder = if (isFocused) 6.6f else 6.2f
            stage.invalidateDrawingOrder()

            avatar.stageScale = scale
            avatar.highContrast = appearance.highContrast
            avatar.reduceMotion = appearance.reduceMotion
            avatar.avatarFocused = isFocused

            if (isAdd) {
                avatar.isAddButton = true
                avatar.isActiveProfile = false
                avatar.profileId = null
                avatar.contentDescription = str("profile_add")
                label.text = str("profile_add")
            } else {
                val p = profiles[i]
                val palette = Theme.avatarPalette(p.id, profileIds)
                avatar.isAddButton = false
                avatar.initial = p.avatarInitial
                avatar.profileId = p.id
                avatar.profileIds = profileIds
                avatar.gradientTop = palette.top
                avatar.gradientBottom = palette.bottom
                avatar.isActiveProfile = p.id == activeId
                avatar.contentDescription = p.title
                label.text = p.title
            }
            label.stageScale = scale
            label.textSizeVirtual = 23f * fontScale.coerceAtMost(1.18f)
            label.fontWeight = if (isFocused) 700 else 500
            label.color = if (isFocused) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY

            val targetScale = if (isFocused && !appearance.reduceMotion) 1.06f else 1f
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
                val edgeAlpha = when {
                    highContrast -> 0xA8
                    profilesMode -> 0x7A
                    else -> 0x48
                }
                paint.shader = LinearGradient(
                    width * 0.56f, 0f, width.toFloat(), 0f,
                    intArrayOf(0x00060B14, (edgeAlpha shl 24) or 0x060B14),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }
}
