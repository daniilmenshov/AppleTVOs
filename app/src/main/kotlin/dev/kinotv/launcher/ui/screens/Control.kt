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
 * S09 Control Center (R1) & Quick Profiles tab (R2) matching Apple tvOS 26 1-to-1:
 * - Zero full-height slab! Independent floating clear Liquid Glass controls share a single 480x270 blur.
 * - Header y=52..108: compact 26px right-aligned clock beside pure white 56x56 active tab pill & 40x40 profile avatar.
 * - R1 Controls (x=1419..1855, y=128..560):
 *   - Left big square 209x208 R=48: Заставка (S09_SAVER)
 *   - Right pills 209x96 R=48 (16px vertical gap): AirPlay (cyan accent) & Настройки
 *   - Second row capsules 209x96 R=48 (16px gap): Все приложения & Правка
 *   - Bottom row 4 circles d=94 step 114 (20px gap, flush edges 1419..1855): Профили, Доступ, Восстановление, Поиск
 * - R2 Profiles: 2-column 164px portrait grid with borderless green checkmark & blurred Liquid Glass "+ Добавить".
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
        textSizeVirtual = 26f
        alignEnd = true
        color = 0xEBFFFFFF.toInt()
    }
    private val tabControls: ControlGlassTileView = ControlGlassTileView(context, sharedBackdrop).apply {
        style = ControlGlassTileView.Style.CIRCLE
        cornerRadiusVirtual = 28f
        icon = loadIcon(R.drawable.ic_panel_controls)
    }
    private val tabProfiles = AvatarCircleView(context).apply {
        showActiveBadge = false
        drawSubtleBorder = true
    }

    // R1 floating controls matching Apple tvOS 26 proportions & sleek SF-weight glyphs
    private val btnSaver = makeTile(ControlGlassTileView.Style.LARGE_SQUARE, 48f, R.drawable.ic_panel_saver)
    private val btnReceiver = makeTile(ControlGlassTileView.Style.WIDE_PILL, 48f, R.drawable.ic_panel_airplay).apply {
        accentIconColor = 0xFF00D4FF.toInt()
    }
    private val btnSettings = makeTile(ControlGlassTileView.Style.WIDE_PILL, 48f, R.drawable.ic_panel_settings).apply {
        iconBadgeBackdrop = true
    }
    private val btnAllApps = makeTile(ControlGlassTileView.Style.CAPSULE, 48f, R.drawable.ic_panel_all_apps)
    private val btnManageTiles = makeTile(ControlGlassTileView.Style.CAPSULE, 48f, R.drawable.ic_panel_edit)
    private val btnProfiles = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_panel_profiles)
    private val btnAccess = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_panel_access)
    private val btnRecovery = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_panel_recovery)
    private val btnSearch = makeTile(ControlGlassTileView.Style.CIRCLE, 47f, R.drawable.ic_panel_search)

    private val controlTiles: List<ControlGlassTileView> = listOf(
        btnSaver, btnReceiver, btnSettings, btnAllApps, btnManageTiles,
        btnProfiles, btnAccess, btnRecovery, btnSearch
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
        } else if (v is AvatarCircleView) {
            v.virtualRectX = x; v.virtualRectY = y; v.virtualW = w; v.virtualH = h
        }
        stage.addNode(v, nodeId, x, y, w, h, zOrder = z)
    }

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(edgeScrim, "", 0, 0, 1920, 1080, zOrder = 5.5f, fullBleed = true)
        // Compact Apple tvOS 26 header: right-aligned 26px clock beside white 56x56 active tab & 40x40 avatar
        stage.addNode(clockLabel, "ctrlClock", 1506, 62, 218, 36, zOrder = 6.2f)
        addControl(tabControls, FocusGraph.S09_TAB_CONTROLS, 1746, 52, 56, 56, z = 6.3f)
        addControl(tabProfiles, FocusGraph.S09_TAB_PROFILES, 1816, 60, 40, 40, z = 6.3f)

        // R1 Controls exact Apple tvOS 26 geometry (x=1419..1855, y=128..560)
        addControl(btnSaver, FocusGraph.S09_SAVER, 1419, 128, 209, 208)
        addControl(btnReceiver, FocusGraph.S09_RECEIVER, 1646, 128, 209, 96)
        addControl(btnSettings, FocusGraph.S09_SETTINGS, 1646, 240, 209, 96)
        addControl(btnAllApps, FocusGraph.S09_ALL_APPS, 1419, 352, 209, 96)
        addControl(btnManageTiles, FocusGraph.S09_MANAGE_TILES, 1646, 352, 209, 96)
        addControl(btnProfiles, FocusGraph.S09_PROFILES, 1419, 466, 94, 94)
        addControl(btnAccess, FocusGraph.S09_ACCESS, 1533, 466, 94, 94)
        addControl(btnRecovery, FocusGraph.S09_RECOVERY, 1647, 466, 94, 94)
        addControl(btnSearch, FocusGraph.S09_SEARCH, 1761, 466, 94, 94)

        // R2 Quick Profiles: 164px circular portraits aligned with R1 top=130 and clearing the dock (row3 label bottom = 780 < 784)
        for (i in 0 until Layout.MAX_PROFILES) {
            val cx = if (i % 2 == 0) 1528 else 1742
            val cy = 212 + (i / 2) * 222
            val d = 164
            addControl(profileAvatars[i], FocusGraph.profileNode(i), cx - d / 2, cy - d / 2, d, d, z = 6.2f)
            stage.addNode(profileLabels[i], "profileLabel$i", cx - 102, cy + d / 2 + 6, 204, 36, zOrder = 6.2f)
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

        // Header tab buttons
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
        tabProfiles.activeHeaderRing = onProfilesTab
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
            Triple(btnSaver, FocusGraph.S09_SAVER, str("control_saver") to null),
            Triple(btnReceiver, FocusGraph.S09_RECEIVER, str("tile_airplay") to receiverSub),
            Triple(btnSettings, FocusGraph.S09_SETTINGS, str("control_settings") to null),
            Triple(btnAllApps, FocusGraph.S09_ALL_APPS, str("control_all_apps") to null),
            Triple(btnManageTiles, FocusGraph.S09_MANAGE_TILES, (if (state.tileEditMode) str("control_manage_tiles_done") else str("control_edit_short")) to null),
            Triple(btnProfiles, FocusGraph.S09_PROFILES, str("control_profiles") to null),
            Triple(btnAccess, FocusGraph.S09_ACCESS, str("control_access") to null),
            Triple(btnRecovery, FocusGraph.S09_RECOVERY, str("control_recovery") to null),
            Triple(btnSearch, FocusGraph.S09_SEARCH, str("control_search") to null)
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

            val targetScale = if (isFocused && !appearance.reduceMotion) 1.07f else 1f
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
}
