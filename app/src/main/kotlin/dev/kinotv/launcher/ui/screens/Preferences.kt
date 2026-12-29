package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.CatalogClassifier
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.system.BootLaunchPreference

internal object PreferencesGeometry {
    const val S11_ROW_COUNT = 10
    const val S11_VISIBLE_ROWS = 8
    const val S12_ROW_COUNT = 6
    const val PLATE_BOTTOM = 994

    fun s11RowTop(index: Int): Int = 232 + 91 * index
    fun s11RowHeight(effectiveFontScale: Float): Int = (74 * effectiveFontScale).toInt().coerceIn(74, 83)
    fun s11RowFits(index: Int, effectiveFontScale: Float): Boolean =
        s11RowTop(index) + s11RowHeight(effectiveFontScale) <= PLATE_BOTTOM
}

/**
 * S11 Preferences & S12 Accessibility matching SPEC §5 exact coordinates:
 * title [96,76,1650,84,T=60], plate [80,202,708,792,r=50],
 * row0..7 visible slots (9 total rows with scrolling for Row 8 Avatar picker),
 * detail [884,242,878,88,T=48], hint [884,350,884,64,T=30],
 * S11 value_i [886,452+98*i,774,80,r=26,T=32],
 * S12 sample [884,492,706,106,r=26,T=40].
 */
class Preferences(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val strFmt: (String, Array<Any>) -> String
) {
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val plate = GlassPlate(context).apply { cornerRadiusVirtual = 50f }
    private val rows: List<TileView> = List(PreferencesGeometry.S11_VISIBLE_ROWS) {
        TileView(context).apply { isButton = true; alignStart = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    }
    private val detail = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 48f }
    private val hint = ClockView.LabelView(context).apply {
        fontWeight = 400
        textSizeVirtual = 30f
        multiline = true
        maxLines = 2
    }
    private val avatarPreview = dev.kinotv.launcher.ui.widgets.AvatarCircleView(context).apply {
        showActiveBadge = false
        drawSubtleBorder = true
        showFocusRingInNormalMode = false
    }
    val values: List<TileView> = List(4) {
        TileView(context).apply { isButton = true; alignStart = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    }
    val sample = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 26f
        textSizeVirtual = 40f
        tileFocused = true
    }

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(title, "title", 96, 76, 1650, 84, zOrder = 2f)
        stage.addNode(plate, "plate", 80, 202, 708, 792, zOrder = 3f)
        rows.forEachIndexed { i, r ->
            stage.addNode(r, "row$i", 124, PreferencesGeometry.s11RowTop(i), 620, 78, zOrder = 4f)
        }
        stage.addNode(detail, "detail", 884, 242, 878, 88, zOrder = 3f)
        stage.addNode(hint, "hint", 884, 344, 884, 76, zOrder = 3f)
        stage.addNode(avatarPreview, "avatarPreview", 886, 446, 148, 148, zOrder = 4f)
        values.forEachIndexed { i, v ->
            stage.addNode(v, "value$i", 886, 452 + 98 * i, 774, 80, zOrder = 4f)
        }
        stage.addNode(sample, "sample", 884, 492, 706, 106, zOrder = 4f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        title.visibility = v
        plate.visibility = v
        rows.forEach { it.visibility = v }
        detail.visibility = v
        hint.visibility = v
        avatarPreview.visibility = v
        values.forEach { it.visibility = v }
        sample.visibility = v
    }

    fun bind(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        setVisible(true)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, 80, 202, 708, 792)

        title.stageScale = scale
        detail.stageScale = scale
        hint.stageScale = scale
        hint.color = Theme.TEXT_SECONDARY

        val focusNode = state.top.focus.node
        val isAccess = state.top.id == RouteId.S12

        if (isAccess) {
            avatarPreview.visibility = View.GONE
            bindS12(state, appearance, focusNode, scale)
        } else {
            bindS11(state, itemsById, appearance, focusNode, scale)
        }
    }

    private fun bindS11(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        appearance: Appearance,
        focusNode: String,
        scale: Float
    ) {
        title.text = str("settings_title")
        sample.visibility = View.GONE

        val labels = listOf(
            str("settings_row_lang"),
            str("settings_row_wallpaper"),
            str("settings_row_hidden"),
            str("settings_row_access"),
            str("settings_row_firetv"),
            str("settings_row_recovery"),
            str("settings_row_boot_launch"),
            str("settings_row_utilities"),
            str("settings_row_avatar"),
            str("settings_row_font")
        )
        val maxFirst = (labels.size - PreferencesGeometry.S11_VISIBLE_ROWS).coerceAtLeast(0)
        val safeFirst = state.top.firstRow.coerceIn(0, maxFirst)
        val rowHeight = PreferencesGeometry.s11RowHeight(appearance.effectiveFontScale)
        rows.forEachIndexed { slot, r ->
            val actualIdx = safeFirst + slot
            val label = labels.getOrNull(actualIdx)
            if (label == null) {
                r.visibility = View.GONE
                return@forEachIndexed
            }
            r.visibility = View.VISIBLE
            (r.layoutParams as StageLayout.LayoutParams).nodeId = "row$actualIdx"
            r.title = label
            r.badgeText = if (actualIdx == 6) str(if (BootLaunchPreference.isEnabled(r.context)) "state_on" else "state_off") else null
            r.bgColor = Theme.BUTTON
            r.tileFocused = focusNode == "row$actualIdx"
            r.highContrast = appearance.highContrast
            r.reduceTransparency = appearance.reduceTransparency
            r.reduceMotion = appearance.reduceMotion
            r.stageScale = scale
            r.textSizeVirtual = (30f * appearance.effectiveFontScale).coerceAtMost(36f)
            stage.updateNodeRect(r, 124, PreferencesGeometry.s11RowTop(slot), 620, rowHeight, zOrder = if (r.tileFocused) 5f else 4f)
        }

        val activeRow = state.settingsDetailRow.coerceIn(0, PreferencesGeometry.S11_ROW_COUNT - 1)
        detail.text = labels[activeRow]
        avatarPreview.visibility = if (activeRow == 8) View.VISIBLE else View.GONE
        var valueStartIndex = 0
        var valueBaseY = 452
        val valueEntries: List<Pair<String, Boolean>> = when (activeRow) {
            0 -> {
                hint.text = str("settings_lang_hint")
                listOf(
                    str("setup_lang_ru") to (state.activeLayout.locale == "ru"),
                    str("setup_lang_de") to (state.activeLayout.locale == "de")
                )
            }
            1 -> {
                hint.text = str("settings_wallpaper_hint")
                val wp = state.activeLayout.currentProfile().wallpaper
                listOf(
                    str("shelf_title_mountain") to (wp == Layout.BUILTIN_WALLPAPERS[0]),
                    str("shelf_title_ocean") to (wp == Layout.BUILTIN_WALLPAPERS[1]),
                    str("shelf_title_dusk") to (wp == Layout.BUILTIN_WALLPAPERS[2]),
                    str("shelf_title_midnight") to (wp == Layout.BUILTIN_WALLPAPERS[3])
                )
            }
            2 -> {
                val hidden = state.activeLayout.currentProfile().hidden
                hint.text = if (hidden.isEmpty()) str("settings_hidden_empty") else str("settings_hidden_hint")
                val focusedValIdx = FocusGraph.valueIndex(focusNode) ?: 0
                valueStartIndex = (focusedValIdx - 3).coerceAtLeast(0)
                hidden.drop(valueStartIndex).take(4).map { id ->
                    val name = itemsById[id]?.name ?: id.packageNameOrNull ?: id.raw
                    name to false
                }
            }
            3 -> {
                hint.text = str("settings_access_hint")
                emptyList()
            }
            4 -> {
                hint.text = str("settings_firetv_hint")
                emptyList()
            }
            5 -> {
                hint.text = str("settings_recovery_hint")
                emptyList()
            }
            6 -> {
                val gateway = dev.kinotv.launcher.system.SettingsGateway(detail.context)
                val homeStatus = if (gateway.isDefaultHome() || gateway.isHomeAliasEnabled()) {
                    str("settings_home_status_default")
                } else {
                    str("settings_home_status_switch")
                }
                hint.text = "${str("settings_boot_launch_hint")} · $homeStatus"
                emptyList()
            }
            7 -> {
                hint.text = str("settings_utilities_hint")
                val utilities = buildList {
                    add(str("tile_recovery"))
                    state.items.filter { CatalogClassifier.isUtility(it) && it.id != ItemId.LOCAL_RECOVERY }
                        .forEach { add(it.name) }
                }
                val focusedValIdx = FocusGraph.valueIndex(focusNode) ?: 0
                valueStartIndex = (focusedValIdx - 3).coerceAtLeast(0)
                utilities.drop(valueStartIndex).take(4).map { it to false }
            }
            8 -> {
                val profile = state.activeLayout.currentProfile()
                val profileIds = state.activeLayout.profiles.map { it.id }
                val pal = Theme.avatarPalette(profile.id, profileIds)
                hint.text = str("settings_avatar_hint")
                avatarPreview.profileId = profile.id
                avatarPreview.profileIds = profileIds
                avatarPreview.initial = profile.avatarInitial
                avatarPreview.monogram = profile.avatarMonogram
                avatarPreview.avatarSpec = profile.avatar
                avatarPreview.gradientTop = pal.top
                avatarPreview.gradientBottom = pal.bottom
                avatarPreview.stageScale = scale
                avatarPreview.highContrast = appearance.highContrast
                avatarPreview.reduceTransparency = appearance.reduceTransparency
                avatarPreview.reduceMotion = appearance.reduceMotion
                avatarPreview.avatarFocused = false
                valueBaseY = 630
                listOf(str("settings_avatar_choose") to false)
            }
            else -> {
                val customName = state.customFontName ?: Theme.activeCustomFontName
                hint.text = if (customName != null) {
                    strFmt("settings_font_hint_custom", arrayOf(customName))
                } else {
                    str("settings_font_hint_inter")
                }
                listOf(
                    str("settings_font_inter") to (customName == null),
                    str("settings_font_load_folder") to (customName != null),
                    str("settings_font_pick_file") to false
                )
            }
        }

        values.forEachIndexed { i, v ->
            val entry = valueEntries.getOrNull(i)
            if (entry == null) {
                v.visibility = View.GONE
            } else {
                val globalIdx = valueStartIndex + i
                val vy = valueBaseY + 98 * i
                v.visibility = View.VISIBLE
                stage.updateNodeRect(v, 886, vy, 774, 80, zOrder = 4f)
                v.glassVirtualX = 886; v.glassVirtualY = vy; v.glassVirtualW = 774; v.glassVirtualH = 80
                v.title = entry.first
                v.badgeText = if (entry.second) "✓" else null
                v.bgColor = Theme.BUTTON
                v.tileFocused = focusNode == "value$globalIdx"
                v.highContrast = appearance.highContrast
                v.reduceTransparency = appearance.reduceTransparency
                v.reduceMotion = appearance.reduceMotion
                v.stageScale = scale
                v.textSizeVirtual = 32f * appearance.effectiveFontScale
            }
        }
    }

    private fun bindS12(state: UiState, appearance: Appearance, focusNode: String, scale: Float) {
        title.text = str("access_title")
        values.forEach { it.visibility = View.GONE }
        sample.visibility = View.VISIBLE

        val on = str("state_on")
        val off = str("state_off")
        val rowsData = listOf(
            str("access_row_font") to if (appearance.effectiveFontScale >= 1.25f) str("font_large") else str("font_normal"),
            str("access_row_contrast") to if (appearance.highContrast) on else off,
            str("access_row_motion") to if (appearance.reduceMotion) on else off,
            str("access_row_transparency") to if (appearance.reduceTransparency) on else off,
            str("access_row_overscan") to strFmt("overscan_fmt", arrayOf(appearance.overscan)),
            str("access_row_reset") to ""
        )
        val focusedIdx = FocusGraph.rowIndex(focusNode) ?: 0
        val rowHeight = (78 * appearance.effectiveFontScale).toInt().coerceAtLeast(78)
        rows.forEachIndexed { i, r ->
            if (i >= rowsData.size) {
                r.visibility = View.GONE
                return@forEachIndexed
            }
            r.visibility = View.VISIBLE
            (r.layoutParams as StageLayout.LayoutParams).nodeId = "row$i"
            r.title = rowsData[i].first
            r.badgeText = rowsData[i].second.takeIf { it.isNotEmpty() }
            r.bgColor = Theme.BUTTON
            r.tileFocused = i == focusedIdx
            r.highContrast = appearance.highContrast
            r.reduceTransparency = appearance.reduceTransparency
            r.reduceMotion = appearance.reduceMotion
            r.stageScale = scale
            r.textSizeVirtual = 32f * appearance.effectiveFontScale
            val step = maxOf(104, rowHeight + 12)
            stage.updateNodeRect(r, 124, 254 + step * i, 620, rowHeight, zOrder = if (r.tileFocused) 5f else 4f)
        }

        detail.text = rowsData[focusedIdx.coerceIn(0, 5)].first
        hint.text = str("access_hint_sample")
        sample.glassVirtualX = 884; sample.glassVirtualY = 492; sample.glassVirtualW = 706; sample.glassVirtualH = 106
        sample.title = str("access_sample_button")
        sample.textSizeVirtual = 40f * appearance.effectiveFontScale
        sample.stageScale = scale
        sample.tileFocused = true
        sample.highContrast = appearance.highContrast
        sample.reduceTransparency = appearance.reduceTransparency
        sample.reduceMotion = appearance.reduceMotion
        sample.bgColor = Theme.BUTTON
    }
}
