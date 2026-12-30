package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.CatalogClassifier
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.R
import dev.kinotv.launcher.system.BootLaunchPreference
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AppleSpinnerView
import dev.kinotv.launcher.ui.widgets.AvatarCircleView
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.SettingsEmblemView
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.network.CoverSettingsSummary
import dev.kinotv.launcher.storage.AerialCatalogSummary
import dev.kinotv.launcher.storage.AerialCategory
import kotlin.math.roundToInt

internal object PreferencesGeometry {
    const val S11_ROW_COUNT = 14
    const val S11_VISIBLE_ROWS = 8
    const val S12_ROW_COUNT = 6
    const val PLATE_BOTTOM = 994

    fun s11RowTop(index: Int): Int = 232 + 91 * index
    fun s11RowHeight(effectiveFontScale: Float): Int = (74 * effectiveFontScale).toInt().coerceIn(74, 83)
    fun s11RowFits(index: Int, effectiveFontScale: Float): Boolean =
        s11RowTop(index) + s11RowHeight(effectiveFontScale) <= PLATE_BOTTOM
}

/**
 * Light matte Apple tvOS 26 Settings (S11) & Accessibility (S12) matching IMG_2608 & IMG_2609:
 * - Full-screen studio matte off-white backdrop (#ECEEF2 -> #E2E5EB).
 * - Centered muted header title at top.
 * - Large matte rounded squircle emblem on left (440x440, r=84) with live glyph / "Aa" font specimen /
 *   wallpaper swatch / profile avatar preview, plus centered contextual hint & optional dark AppleSpinnerView.
 * - Right grouped list (x=910, w=850) with soft ivory rows, crisp elevated white focused pill,
 *   right-aligned status badges, trailing chevrons, and uppercase section headers on subpages & S12.
 */
class Preferences(
    private val context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val strFmt: (String, Array<Any>) -> String,
    private val coverSummaryProvider: () -> CoverSettingsSummary = { CoverSettingsSummary() },
    private val aerialSummaryProvider: () -> AerialCatalogSummary = { AerialCatalogSummary() }
) {
    private val matteBackdrop = LightMatteBackdropView(context)
    private val title = ClockView.LabelView(context).apply {
        fontWeight = 600
        textSizeVirtual = 46f
        centered = true
        textShadow = false
        color = COLOR_HEADER
    }
    private val emblem = SettingsEmblemView(context)
    private val avatarPreview = AvatarCircleView(context).apply {
        showActiveBadge = false
        drawSubtleBorder = true
        showFocusRingInNormalMode = false
    }
    private val hint = ClockView.LabelView(context).apply {
        fontWeight = 400
        textSizeVirtual = 24f
        centered = true
        textShadow = false
        multiline = true
        maxLines = 3
        color = COLOR_HINT
    }
    private val statusSpinner = AppleSpinnerView(context).apply {
        spinnerColor = 0xFF555963.toInt()
    }
    private val sectionHeaders: List<ClockView.LabelView> = List(2) {
        ClockView.LabelView(context).apply {
            fontWeight = 600
            textSizeVirtual = 18f
            centered = false
            textShadow = false
            color = COLOR_SECTION
        }
    }
    private val rows: List<TileView> = List(PreferencesGeometry.S11_VISIBLE_ROWS) {
        TileView(context).apply {
            isButton = false
            isSettingsRow = true
            alignStart = true
            cornerRadiusVirtual = 16f
            textSizeVirtual = 26f
        }
    }
    val values: List<TileView> = List(MAX_VALUES) {
        TileView(context).apply {
            isButton = false
            isSettingsRow = true
            alignStart = true
            cornerRadiusVirtual = 16f
            textSizeVirtual = 26f
        }
    }
    val sample = TileView(context).apply {
        isButton = false
        isSettingsRow = true
        alignStart = false
        cornerRadiusVirtual = 20f
        textSizeVirtual = 34f
        tileFocused = true
    }

    private val iconLang = loadIcon(R.drawable.ic_tile_language)
    private val iconSaver = loadIcon(R.drawable.ic_panel_saver)
    private val iconHidden = loadIcon(R.drawable.ic_tile_edit)
    private val iconAccess = loadIcon(R.drawable.ic_panel_access)
    private val iconSettings = loadIcon(R.drawable.ic_panel_settings)
    private val iconRecovery = loadIcon(R.drawable.ic_panel_recovery)
    private val iconLauncher = loadIcon(R.drawable.ic_tile_launcher)
    private val iconUtilities = loadIcon(R.drawable.ic_tile_controls)
    private val iconWifi = loadIcon(R.drawable.ic_panel_wifi)
    private val iconBluetooth = loadIcon(R.drawable.ic_panel_bluetooth)
    private val iconAirplay = loadIcon(R.drawable.ic_panel_airplay)

    private var attached = false

    private fun loadIcon(resId: Int): Drawable? = try {
        context.getDrawable(resId)?.mutate()
    } catch (_: Exception) {
        null
    }

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(matteBackdrop, "", 0, 0, 1920, 1080, zOrder = 1.5f, fullBleed = true)
        stage.addNode(title, "title", 260, 62, 1400, 68, zOrder = 3f)
        stage.addNode(emblem, "emblem", EMBLEM_X, EMBLEM_Y, EMBLEM_SIZE, EMBLEM_SIZE, zOrder = 3f)
        stage.addNode(avatarPreview, "avatarPreview", EMBLEM_X + 100, EMBLEM_Y + 100, 240, 240, zOrder = 3.4f)
        stage.addNode(hint, "hint", 156, 742, 600, 146, zOrder = 3f)
        stage.addNode(statusSpinner, "statusSpinner", 434, 898, 44, 44, zOrder = 3.2f)
        sectionHeaders.forEachIndexed { i, h ->
            stage.addNode(h, "sectionHeader$i", RIGHT_X + 24, 210 + i * 260, RIGHT_W - 48, 30, zOrder = 3.5f)
        }
        rows.forEachIndexed { i, r ->
            stage.addNode(r, "row$i", RIGHT_X, PreferencesGeometry.s11RowTop(i), RIGHT_W, 74, zOrder = 4f)
        }
        values.forEachIndexed { i, v ->
            stage.addNode(v, "value$i", RIGHT_X, 246 + i * 86, RIGHT_W, 74, zOrder = 4f)
        }
        stage.addNode(sample, "sample", 196, 742, 520, 96, zOrder = 4f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        matteBackdrop.visibility = v
        title.visibility = v
        emblem.visibility = v
        avatarPreview.visibility = v
        hint.visibility = v
        sectionHeaders.forEach { it.visibility = v }
        rows.forEach { it.visibility = v }
        values.forEach { it.visibility = v }
        sample.visibility = v
        if (!visible) {
            statusSpinner.stop()
            statusSpinner.visibility = View.GONE
        }
    }

    fun stopSpinners() {
        statusSpinner.stop()
    }

    fun bind(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        appearance: Appearance,
        scale: Float,
        @Suppress("UNUSED_PARAMETER") heroBitmap: Bitmap?
    ) {
        matteBackdrop.visibility = View.VISIBLE
        title.visibility = View.VISIBLE
        emblem.visibility = View.VISIBLE
        matteBackdrop.highContrast = appearance.highContrast
        title.stageScale = scale
        title.color = if (appearance.highContrast) 0xFF111216.toInt() else COLOR_HEADER

        emblem.stageScale = scale
        emblem.highContrast = appearance.highContrast

        hint.stageScale = scale
        hint.color = if (appearance.highContrast) 0xFF111216.toInt() else COLOR_HINT

        sectionHeaders.forEach {
            it.stageScale = scale
            it.color = if (appearance.highContrast) 0xFF111216.toInt() else COLOR_SECTION
        }

        val focusNode = state.top.focus.node
        if (state.top.id == RouteId.S12) {
            bindS12(appearance, focusNode, scale)
        } else {
            bindS11(state, itemsById, appearance, focusNode, scale)
        }
    }

    private fun networkLabel(state: UiState): String = when {
        state.networkConnected == null -> str("settings_wifi_checking")
        state.networkConnected == false -> str("net_offline")
        state.networkTransport == "ethernet" -> str("net_ethernet")
        state.networkTransport == "wifi" -> str("net_wifi")
        else -> str("net_connected")
    }

    private fun receiverLabel(state: UiState): String = when (state.receiverStatus.state) {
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

    private fun wallpaperSwatch(wpId: String): IntArray = when (wpId) {
        Layout.BUILTIN_WALLPAPERS[1] -> intArrayOf(0xFF2B8CB0.toInt(), 0xFF0F3B5C.toInt())
        Layout.BUILTIN_WALLPAPERS[2] -> intArrayOf(0xFFA86482.toInt(), 0xFF38446E.toInt())
        Layout.BUILTIN_WALLPAPERS[3] -> intArrayOf(0xFF2C3A5A.toInt(), 0xFF111827.toInt())
        else -> intArrayOf(0xFF5E83A8.toInt(), 0xFF2A4361.toInt())
    }

    private fun bindEmblemForRow(state: UiState, activeRow: Int, scale: Float, appearance: Appearance) {
        if (activeRow != 8) avatarPreview.visibility = View.GONE
        emblem.specimenText = null
        emblem.swatchColors = null
        emblem.statusDotColor = null
        when (activeRow) {
            0 -> emblem.iconDrawable = iconLang
            1 -> {
                emblem.iconDrawable = iconSaver
                emblem.swatchColors = wallpaperSwatch(state.activeLayout.currentProfile().wallpaper)
            }
            2 -> emblem.iconDrawable = iconHidden
            3 -> emblem.iconDrawable = iconAccess
            4 -> emblem.iconDrawable = iconSettings
            5 -> emblem.iconDrawable = iconRecovery
            6 -> emblem.iconDrawable = iconLauncher
            7 -> emblem.iconDrawable = iconUtilities
            8 -> {
                emblem.iconDrawable = null
                val profile = state.activeLayout.currentProfile()
                val profileIds = state.activeLayout.profiles.map { it.id }
                val pal = Theme.avatarPalette(profile.id, profileIds)
                avatarPreview.visibility = View.VISIBLE
                stage.updateNodeRect(avatarPreview, EMBLEM_X + 100, EMBLEM_Y + 100, 240, 240, zOrder = 3.4f)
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
            }
            9 -> {
                emblem.iconDrawable = null
                emblem.specimenText = "Aa"
            }
            10 -> {
                emblem.iconDrawable = iconWifi
                emblem.statusDotColor = when (state.networkConnected) {
                    true -> 0xFF30D158.toInt()
                    false -> 0xFFFF453A.toInt()
                    null -> 0xFFFF9F0A.toInt()
                }
            }
            11 -> emblem.iconDrawable = iconBluetooth
            12 -> {
                emblem.iconDrawable = iconAirplay
                emblem.statusDotColor = when (state.receiverStatus.state) {
                    ReceiverConnectionState.STREAMING,
                    ReceiverConnectionState.ADVERTISED -> 0xFF30D158.toInt()
                    ReceiverConnectionState.ERROR -> 0xFFFF453A.toInt()
                    ReceiverConnectionState.STARTING,
                    ReceiverConnectionState.CONNECTING,
                    ReceiverConnectionState.PAIRING,
                    ReceiverConnectionState.STOPPING -> 0xFFFF9F0A.toInt()
                    else -> null
                }
            }
            else -> emblem.iconDrawable = iconSaver
        }
    }

    private fun formatCacheSize(bytes: Long): String {
        val mib = bytes / (1024.0 * 1024.0)
        return if (mib < 0.1) "0.0 MiB" else String.format(java.util.Locale.US, "%.1f MiB", mib)
    }

    private fun formatIdleTimer(idleSeconds: Int): String =
        if (idleSeconds <= 0) str("idle_timer_off")
        else strFmt("idle_timer_min_fmt", arrayOf((idleSeconds / 60).coerceAtLeast(1)))

    private fun bindS11(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        appearance: Appearance,
        focusNode: String,
        scale: Float
    ) {
        sample.visibility = View.GONE
        val inSubpage = focusNode.startsWith("value")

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
            str("settings_row_font"),
            str("settings_row_wifi"),
            str("settings_row_bluetooth"),
            str("settings_row_airplay"),
            str("settings_row_covers")
        )
        val activeRow = state.settingsDetailRow.coerceIn(0, labels.lastIndex)
        title.text = if (inSubpage) labels[activeRow] else str("settings_title")
        bindEmblemForRow(state, activeRow, scale, appearance)

        val customName = state.customFontName ?: Theme.activeCustomFontName
        val netText = networkLabel(state)
        val rxText = receiverLabel(state)
        val bootText = str(if (BootLaunchPreference.isEnabled(context)) "state_on" else "state_off")
        val coverSummary = coverSummaryProvider()
        val aerialSummary = aerialSummaryProvider()

        // Left hint & optional spinner for active row
        hint.visibility = View.VISIBLE
        hint.text = when (activeRow) {
            0 -> str("settings_lang_hint")
            1 -> if (aerialSummary.totalClipCount > 0) {
                strFmt("settings_aerial_hint_clips", arrayOf(aerialSummary.totalClipCount, formatCacheSize(aerialSummary.totalBytes)))
            } else {
                str("settings_aerial_hint_empty")
            }
            2 -> if (state.activeLayout.currentProfile().hidden.isEmpty()) str("settings_hidden_empty") else str("settings_hidden_hint")
            3 -> str("settings_access_hint")
            4 -> str("settings_firetv_hint")
            5 -> str("settings_recovery_hint")
            6 -> {
                val gateway = dev.kinotv.launcher.system.SettingsGateway(context)
                val homeStatus = if (gateway.isDefaultHome() || gateway.isHomeAliasEnabled()) {
                    str("settings_home_status_default")
                } else {
                    str("settings_home_status_switch")
                }
                "${str("settings_boot_launch_hint")} · $homeStatus"
            }
            7 -> str("settings_utilities_hint")
            8 -> str("settings_avatar_hint")
            9 -> if (customName != null) strFmt("settings_font_hint_custom", arrayOf(customName)) else str("settings_font_hint_inter")
            10 -> str("settings_wifi_hint")
            11 -> str("settings_bt_hint")
            12 -> str("settings_airplay_hint")
            else -> strFmt("settings_covers_hint", arrayOf(formatCacheSize(coverSummary.cacheBytes)))
        }

        val showSpinner = (activeRow == 10 && state.networkConnected == null) ||
            (activeRow == 12 && state.receiverStatus.state in setOf(
                ReceiverConnectionState.STARTING,
                ReceiverConnectionState.CONNECTING,
                ReceiverConnectionState.STOPPING
            ))
        statusSpinner.visibility = if (showSpinner) View.VISIBLE else View.GONE
        statusSpinner.reduceMotion = appearance.reduceMotion
        statusSpinner.systemAnimatorScale = state.capabilities.systemAnimatorScale
        if (showSpinner) statusSpinner.start() else statusSpinner.stop()

        if (!inSubpage) {
            // Mode A: Root Settings list (IMG_2608.png)
            sectionHeaders.forEach { it.visibility = View.GONE }
            values.forEach { it.visibility = View.GONE }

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
                val isFocused = focusNode == "row$actualIdx"
                r.visibility = View.VISIBLE
                (r.layoutParams as StageLayout.LayoutParams).nodeId = "row$actualIdx"
                r.isSettingsRow = true
                r.cornerRadiusVirtual = if (isFocused) 18f else 16f
                r.title = label
                r.badgeText = when (actualIdx) {
                    0 -> state.activeLayout.locale.uppercase()
                    1 -> if (aerialSummary.totalClipCount > 0 && aerialSummary.selectedCategory != AerialCategory.STATIC_ONLY) {
                        "Aerial · ${aerialSummary.matchingClipCount}"
                    } else {
                        str("aerial_cat_static")
                    }
                    6 -> bootText
                    9 -> customName ?: "Inter"
                    10 -> netText
                    12 -> rxText
                    13 -> "${coverSummary.activeSourceCount}/3"
                    else -> null
                }
                r.trailingChevron = actualIdx != 6
                r.tileFocused = isFocused
                r.highContrast = appearance.highContrast
                r.reduceTransparency = appearance.reduceTransparency
                r.reduceMotion = appearance.reduceMotion
                r.stageScale = scale
                r.textSizeVirtual = (26f * appearance.effectiveFontScale).coerceAtMost(32f)
                val sc = if (isFocused && !appearance.reduceMotion) 1.03f else 1f
                r.scaleX = sc
                r.scaleY = sc
                stage.updateNodeRect(
                    r, RIGHT_X, PreferencesGeometry.s11RowTop(slot), RIGHT_W, rowHeight,
                    zOrder = if (isFocused) 5f else 4f
                )
            }
            return
        }

        // Mode B: Grouped Subpage (IMG_2609.png)
        rows.forEach { it.visibility = View.GONE }
        var valueStartIndex = 0
        val focusedValIdx = FocusGraph.valueIndex(focusNode) ?: 0
        val sections: List<Pair<String, List<ValueSpec>>> = when (activeRow) {
            0 -> listOf(
                str("settings_sec_language") to listOf(
                    ValueSpec(str("setup_lang_ru"), badge = if (state.activeLayout.locale == "ru") "✓" else null),
                    ValueSpec(str("setup_lang_de"), badge = if (state.activeLayout.locale == "de") "✓" else null)
                )
            )
            1 -> {
                val wp = state.activeLayout.currentProfile().wallpaper
                val catLabel = str(aerialSummary.selectedCategory.labelKey)
                val catBadge = if (aerialSummary.selectedCategory == AerialCategory.STATIC_ONLY || aerialSummary.totalClipCount == 0) {
                    catLabel
                } else {
                    "$catLabel · ${aerialSummary.matchingClipCount}"
                }
                val importBadge = if (aerialSummary.totalBytes > 0L) formatCacheSize(aerialSummary.totalBytes) else null
                listOf(
                    str("settings_sec_wallpapers") to listOf(
                        ValueSpec(str("shelf_title_mountain"), badge = if (wp == Layout.BUILTIN_WALLPAPERS[0]) "✓" else null),
                        ValueSpec(str("shelf_title_ocean"), badge = if (wp == Layout.BUILTIN_WALLPAPERS[1]) "✓" else null),
                        ValueSpec(str("shelf_title_dusk"), badge = if (wp == Layout.BUILTIN_WALLPAPERS[2]) "✓" else null),
                        ValueSpec(str("shelf_title_midnight"), badge = if (wp == Layout.BUILTIN_WALLPAPERS[3]) "✓" else null)
                    ),
                    str("settings_sec_aerial") to listOf(
                        ValueSpec(str("settings_saver_start_now"), chevron = true),
                        ValueSpec(str("settings_aerial_category"), badge = catBadge),
                        ValueSpec(str("settings_aerial_idle_timer"), badge = formatIdleTimer(state.activeLayout.appearance.idleSeconds)),
                        ValueSpec(str("settings_aerial_import"), badge = importBadge, chevron = true)
                    )
                )
            }
            2 -> {
                val hidden = state.activeLayout.currentProfile().hidden
                valueStartIndex = (focusedValIdx - (MAX_VALUES - 1)).coerceAtLeast(0)
                val items = hidden.drop(valueStartIndex).take(MAX_VALUES).map { id ->
                    ValueSpec(itemsById[id]?.name ?: id.packageNameOrNull ?: id.raw)
                }
                listOf(str("settings_sec_hidden") to items)
            }
            7 -> {
                val utilities = buildList {
                    add(str("tile_recovery"))
                    state.items.filter { CatalogClassifier.isUtility(it) && it.id != ItemId.LOCAL_RECOVERY }
                        .forEach { add(it.name) }
                }
                valueStartIndex = (focusedValIdx - (MAX_VALUES - 1)).coerceAtLeast(0)
                listOf(str("settings_sec_utilities") to utilities.drop(valueStartIndex).take(MAX_VALUES).map { ValueSpec(it, chevron = true) })
            }
            8 -> listOf(
                str("settings_row_avatar") to listOf(
                    ValueSpec(str("settings_avatar_choose"), chevron = true)
                )
            )
            9 -> listOf(
                str("settings_sec_font") to listOf(
                    ValueSpec(str("settings_font_inter"), badge = if (customName == null) "✓" else null),
                    ValueSpec(str("settings_font_load_folder"), badge = if (customName != null) "✓" else null),
                    ValueSpec(str("settings_font_pick_file"), chevron = true)
                )
            )
            10 -> listOf(
                str("settings_sec_network_status") to listOf(
                    ValueSpec(str("settings_wifi_refresh"), badge = netText)
                ),
                str("settings_sec_fireos") to listOf(
                    ValueSpec(str("settings_wifi_open_fireos"), chevron = true)
                )
            )
            11 -> listOf(
                str("settings_sec_devices") to listOf(
                    ValueSpec(str("settings_bt_open_fireos"), chevron = true)
                )
            )
            12 -> listOf(
                str("settings_sec_airplay") to listOf(
                    ValueSpec(str("settings_airplay_open"), badge = rxText, chevron = true),
                    ValueSpec(str("settings_airplay_refresh"))
                )
            )
            13 -> {
                val on = str("state_on")
                val off = str("state_off")
                val noKey = str("settings_cover_no_key")
                val tmdbBadge = when {
                    !coverSummary.tmdbEnabled -> off
                    !coverSummary.hasTmdbKey -> noKey
                    else -> on
                }
                val ytBadge = when {
                    !coverSummary.youtubeEnabled -> off
                    !coverSummary.hasYoutubeKey -> noKey
                    coverSummary.youtubeChannelCount > 0 -> "$on · ${coverSummary.youtubeChannelCount}"
                    else -> on
                }
                val musicBadge = if (coverSummary.musicEnabled) on else off
                listOf(
                    str("settings_sec_cover_sources") to listOf(
                        ValueSpec(str("settings_cover_netflix"), badge = tmdbBadge),
                        ValueSpec(str("settings_cover_youtube"), badge = ytBadge),
                        ValueSpec(str("settings_cover_music"), badge = musicBadge)
                    ),
                    str("settings_sec_cover_manage") to listOf(
                        ValueSpec(str("settings_covers_import"), chevron = true),
                        ValueSpec(str("settings_covers_refresh")),
                        ValueSpec(str("settings_covers_clear_cache"), badge = formatCacheSize(coverSummary.cacheBytes))
                    )
                )
            }
            else -> emptyList()
        }

        renderGroupedValues(sections, valueStartIndex, focusedValIdx, focusNode, appearance, scale)
    }

    private fun renderGroupedValues(
        sections: List<Pair<String, List<ValueSpec>>>,
        baseStartIndex: Int,
        focusedValIdx: Int,
        focusNode: String,
        appearance: Appearance,
        scale: Float
    ) {
        val flat = ArrayList<Pair<String, ValueSpec>>()
        for ((headerTitle, specs) in sections) {
            for (spec in specs) {
                flat.add(headerTitle to spec)
            }
        }
        if (flat.isEmpty()) {
            sectionHeaders.forEach { it.visibility = View.GONE }
            values.forEach { it.visibility = View.GONE }
            return
        }

        val needsWindow = flat.size > MAX_VALUES
        val localOffset = if (needsWindow) (focusedValIdx - (MAX_VALUES - 1)).coerceIn(0, flat.size - MAX_VALUES) else 0
        val slice = flat.subList(localOffset, minOf(flat.size, localOffset + MAX_VALUES))
        val effectiveStartIndex = baseStartIndex + localOffset

        val rowH = (74 * appearance.effectiveFontScale).roundToInt().coerceIn(74, 82)
        val rowStep = rowH + 12
        var curY = 214
        var valueSlot = 0
        var headerSlot = 0
        var lastHeader: String? = null

        for ((headerTitle, spec) in slice) {
            if (valueSlot >= values.size) break
            if (headerTitle != lastHeader) {
                if (lastHeader != null) {
                    curY += 28
                }
                if (headerSlot < sectionHeaders.size) {
                    val h = sectionHeaders[headerSlot++]
                    h.visibility = View.VISIBLE
                    h.text = headerTitle
                    stage.updateNodeRect(h, RIGHT_X + 24, curY, RIGHT_W - 48, 28, zOrder = 3.5f)
                }
                curY += 36
                lastHeader = headerTitle
            }
            val v = values[valueSlot]
            val globalIdx = effectiveStartIndex + valueSlot
            val isFocused = focusNode == "value$globalIdx"
            v.visibility = View.VISIBLE
            (v.layoutParams as StageLayout.LayoutParams).nodeId = "value$globalIdx"
            v.isSettingsRow = true
            v.cornerRadiusVirtual = if (isFocused) 18f else 16f
            v.title = spec.title
            v.badgeText = spec.badge
            v.trailingChevron = spec.chevron
            v.tileFocused = isFocused
            v.highContrast = appearance.highContrast
            v.reduceTransparency = appearance.reduceTransparency
            v.reduceMotion = appearance.reduceMotion
            v.stageScale = scale
            v.textSizeVirtual = (26f * appearance.effectiveFontScale).coerceAtMost(32f)
            val sc = if (isFocused && !appearance.reduceMotion) 1.03f else 1f
            v.scaleX = sc
            v.scaleY = sc
            stage.updateNodeRect(v, RIGHT_X, curY, RIGHT_W, rowH, zOrder = if (isFocused) 5f else 4f)
            curY += rowStep
            valueSlot++
        }
        for (i in headerSlot until sectionHeaders.size) {
            sectionHeaders[i].visibility = View.GONE
        }
        for (i in valueSlot until values.size) {
            values[i].visibility = View.GONE
        }
    }

    private fun bindS12(appearance: Appearance, focusNode: String, scale: Float) {
        title.text = str("access_title")
        values.forEach { it.visibility = View.GONE }
        avatarPreview.visibility = View.GONE
        statusSpinner.stop()
        statusSpinner.visibility = View.GONE
        hint.visibility = View.GONE
        emblem.iconDrawable = iconAccess
        emblem.specimenText = null
        emblem.swatchColors = null
        emblem.statusDotColor = null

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
        val rowH = (74 * appearance.effectiveFontScale).roundToInt().coerceIn(74, 82)
        val rowStep = rowH + 12

        var curY = 214
        sectionHeaders[0].visibility = View.VISIBLE
        sectionHeaders[0].text = str("settings_sec_access_display")
        stage.updateNodeRect(sectionHeaders[0], RIGHT_X + 24, curY, RIGHT_W - 48, 28, zOrder = 3.5f)
        curY += 36

        for (i in 0 until rowsData.size) {
            if (i == 5) {
                curY += 26
                sectionHeaders[1].visibility = View.VISIBLE
                sectionHeaders[1].text = str("settings_sec_access_reset")
                stage.updateNodeRect(sectionHeaders[1], RIGHT_X + 24, curY, RIGHT_W - 48, 28, zOrder = 3.5f)
                curY += 36
            }
            val r = rows[i]
            val isFocused = i == focusedIdx
            r.visibility = View.VISIBLE
            (r.layoutParams as StageLayout.LayoutParams).nodeId = "row$i"
            r.isSettingsRow = true
            r.cornerRadiusVirtual = if (isFocused) 18f else 16f
            r.title = rowsData[i].first
            r.badgeText = rowsData[i].second.takeIf { it.isNotEmpty() }
            r.trailingChevron = i == 5
            r.tileFocused = isFocused
            r.highContrast = appearance.highContrast
            r.reduceTransparency = appearance.reduceTransparency
            r.reduceMotion = appearance.reduceMotion
            r.stageScale = scale
            r.textSizeVirtual = (26f * appearance.effectiveFontScale).coerceAtMost(32f)
            val sc = if (isFocused && !appearance.reduceMotion) 1.03f else 1f
            r.scaleX = sc
            r.scaleY = sc
            stage.updateNodeRect(r, RIGHT_X, curY, RIGHT_W, rowH, zOrder = if (isFocused) 5f else 4f)
            curY += rowStep
        }
        for (i in 2 until sectionHeaders.size) {
            sectionHeaders[i].visibility = View.GONE
        }
        for (i in rowsData.size until rows.size) {
            rows[i].visibility = View.GONE
        }

        sample.visibility = View.VISIBLE
        stage.updateNodeRect(sample, 196, 742, 520, 96, zOrder = 4f)
        sample.isSettingsRow = true
        sample.cornerRadiusVirtual = 20f
        sample.title = str("access_sample_button")
        sample.badgeText = null
        sample.trailingChevron = false
        sample.textSizeVirtual = 32f * appearance.effectiveFontScale
        sample.stageScale = scale
        sample.tileFocused = true
        sample.highContrast = appearance.highContrast
        sample.reduceTransparency = appearance.reduceTransparency
        sample.reduceMotion = appearance.reduceMotion
    }

    private data class ValueSpec(
        val title: String,
        val badge: String? = null,
        val chevron: Boolean = false
    )

    private class LightMatteBackdropView(context: Context) : View(context) {
        var highContrast: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    lastW = -1
                    lastH = -1
                    invalidate()
                }
            }

        private val linearPaint = Paint()
        private val glowPaint = Paint()
        private var lastW = -1
        private var lastH = -1

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (width != lastW || height != lastH || linearPaint.shader == null) {
                lastW = width
                lastH = height
                linearPaint.shader = if (highContrast) {
                    LinearGradient(0f, 0f, 0f, h, 0xFFF7F8FA.toInt(), 0xFFECEEF3.toInt(), Shader.TileMode.CLAMP)
                } else {
                    LinearGradient(0f, 0f, 0f, h, 0xFFEEF0F4.toInt(), 0xFFE1E4EA.toInt(), Shader.TileMode.CLAMP)
                }
                glowPaint.shader = if (highContrast) null else {
                    RadialGradient(
                        w * 0.42f, h * 0.36f, h * 0.85f,
                        intArrayOf(0x66FFFFFF, 0x00FFFFFF),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
            }
            canvas.drawRect(0f, 0f, w, h, linearPaint)
            if (glowPaint.shader != null) {
                canvas.drawRect(0f, 0f, w, h, glowPaint)
            }
        }
    }

    companion object {
        private const val EMBLEM_X = 236
        private const val EMBLEM_Y = 266
        private const val EMBLEM_SIZE = 440
        private const val RIGHT_X = 910
        private const val RIGHT_W = 850
        private const val MAX_VALUES = 6

        private const val COLOR_HEADER = 0xFF6E727B.toInt()
        private const val COLOR_HINT = 0xFF5B6069.toInt()
        private const val COLOR_SECTION = 0xFF747882.toInt()
    }
}
