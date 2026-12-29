package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.FriendlyAppLabels
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.ui.widgets.bindArtwork
import java.util.concurrent.atomic.AtomicLong

/**
 * S05 Tile quick-action menu matching SPEC §5:
 * target [336,436,360,216,r=32], plate [752,220,810,640,r=50],
 * title [812,274,654,84,T=60], row0..3 [810,394+94*i,694,78,r=26,T=32].
 * Automatically flips plate to the left side near right edge (pin4/pin5) using unified libraryColumns().
 */
class TileMenu(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val iconLoader: AppIconLoader,
    private val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>
) {
    private val scrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    private val targetTile = TileView(context).apply { cornerRadiusVirtual = 32f; textSizeVirtual = 34f }
    private val plate = GlassPlate(context).apply { cornerRadiusVirtual = 50f }
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val rows: List<TileView> = List(4) {
        TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    }

    private val bindSeq = AtomicLong(1L)
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 6.8f, fullBleed = true)
        stage.addNode(targetTile, "target", 336, 436, 360, 216, zOrder = 7.2f)
        stage.addNode(plate, "plate", 752, 220, 810, 640, zOrder = 7.0f)
        stage.addNode(title, "title", 812, 274, 654, 84, zOrder = 7.3f)
        rows.forEachIndexed { i, r ->
            stage.addNode(r, "row$i", 810, 394 + 94 * i, 694, 78, zOrder = 7.3f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        targetTile.visibility = v
        plate.visibility = v
        title.visibility = v
        rows.forEach { it.visibility = v }
    }

    fun modalViews(): List<View> = buildList {
        add(targetTile)
        add(plate)
        add(title)
        addAll(rows)
    }

    fun bind(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        options: List<KinoReducer.S05Option>,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        setVisible(true)
        val arg = state.top.argument.orEmpty()
        val rawItem = arg.substringBefore('|')
        val slotOrIdx = arg.substringAfter('|', "0").toIntOrNull() ?: 0
        val cols = if (state.stack.any { it.id == RouteId.S04 }) state.libraryColumns() else 6
        val flipLeft = FocusGraph.shouldFlipMenuLeft(slotOrIdx, cols)

        val plateX = if (flipLeft) 358 else 752
        val targetX = if (flipLeft) 1224 else 336
        val titleX = plateX + 60
        val rowX = plateX + 58

        stage.updateNodeRect(targetTile, targetX, 436, 360, 216)
        stage.updateNodeRect(plate, plateX, 220, 810, 640)
        stage.updateNodeRect(title, titleX, 274, 654, 84)

        val itemId = rawItem.takeIf { it.isNotEmpty() }?.let(::ItemId)
        val item = itemId?.let { itemsById[it] }
        targetTile.stageScale = scale
        targetTile.tileFocused = false
        val reqTag = bindSeq.incrementAndGet()
        targetTile.iconBindTag = reqTag

        if (item != null) {
            targetTile.showTitleWithIcon = false
            targetTile.title = item.name
            targetTile.subtitle = null
            targetTile.isUnavailableTile = !item.available
            targetTile.bgColor = Theme.styleColor(item.styleKey)
            targetTile.bannerEdgeColor = null
            targetTile.bindArtwork(item, iconLoader, resolveDrawable, 360, 216, state, itemsById)
            title.text = item.name
        } else if (itemId != null) {
            targetTile.showTitleWithIcon = true
            val resolved = FriendlyAppLabels.resolveMissing(itemId, state, str)
            targetTile.title = resolved.title
            targetTile.subtitle = resolved.subtitle
            targetTile.isUnavailableTile = resolved.unavailableStyle
            targetTile.bgColor = Theme.styleColor(resolved.styleKey)
            targetTile.iconBitmap = null
            targetTile.isBannerDrawable = false
            targetTile.iconDrawable = iconLoader.loadBuiltInDrawable(resolved.iconKey)
            title.text = resolved.title
        } else {
            targetTile.title = str("tile_add")
            targetTile.subtitle = null
            targetTile.isUnavailableTile = false
            targetTile.bgColor = Theme.GRAY
            targetTile.iconBitmap = null
            targetTile.iconDrawable = iconLoader.loadBuiltInDrawable("add")
            title.text = str("tile_empty")
        }

        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, plateX, 220, 810, 640)
        title.stageScale = scale

        val focusIdx = FocusGraph.rowIndex(state.top.focus.node) ?: 0
        rows.forEachIndexed { i, row ->
            val opt = options.getOrNull(i)
            if (opt == null) {
                row.visibility = View.GONE
            } else {
                row.visibility = View.VISIBLE
                stage.updateNodeRect(row, rowX, 394 + 94 * i, 694, 78, zOrder = if (i == focusIdx) 7.5f else 7.3f)
                row.title = when (opt) {
                    KinoReducer.S05Option.ADD -> str("menu_add")
                    KinoReducer.S05Option.MOVE -> str("menu_move")
                    KinoReducer.S05Option.TO_FOLDER -> str("menu_folder")
                    KinoReducer.S05Option.HIDE -> str("menu_hide")
                    KinoReducer.S05Option.REPLACE -> str("menu_replace")
                    KinoReducer.S05Option.APP_INFO -> str("menu_app_info")
                    KinoReducer.S05Option.YT_MUSIC_MODE -> {
                        val modeLabel = when (state.ytMusicStrategy) {
                            "youtube" -> str("yt_music_mode_youtube")
                            "silk" -> str("yt_music_mode_silk")
                            else -> str("yt_music_mode_auto")
                        }
                        str("yt_music_mode_fmt").replace("%1\$s", modeLabel)
                    }
                }
                row.bgColor = Theme.BUTTON
                row.tileFocused = i == focusIdx
                row.stageScale = scale
                row.highContrast = appearance.highContrast
                row.reduceTransparency = appearance.reduceTransparency
                row.reduceMotion = appearance.reduceMotion
                row.contentDescription = row.title
            }
        }
    }

    /**
     * S05b Folder destination picker (fixes B1): row0 = "Новая папка", row1..N = existing folders
     * (showing duplicate / full badges before persisting). Supports scrolling over 4 visible rows.
     */
    fun bindS05b(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        setVisible(true)
        val plateX = 555
        val titleX = plateX + 60
        val rowX = plateX + 58
        targetTile.visibility = View.GONE
        stage.updateNodeRect(plate, plateX, 220, 810, 640)
        stage.updateNodeRect(title, titleX, 274, 690, 84)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, plateX, 220, 810, 640)

        val targetItemId = state.top.argument?.takeIf { it.isNotEmpty() }?.let(::ItemId)
        val targetName = targetItemId?.let { itemsById[it]?.name }
        title.text = if (!targetName.isNullOrBlank()) {
            "${str("folder_picker_title")} · $targetName"
        } else {
            str("folder_picker_title")
        }
        title.stageScale = scale

        val folders = state.activeLayout.currentProfile().folders
        val labels = ArrayList<String>(1 + folders.size)
        labels.add(str("folder_picker_new"))
        for (f in folders) {
            val badge = when {
                targetItemId != null && targetItemId in f.items -> " · ${str("folder_badge_duplicate")}"
                f.items.size >= dev.kinotv.core.model.Profile.MAX_FOLDER_ITEMS -> " · ${str("folder_badge_full")}"
                else -> " (${f.items.size}/${dev.kinotv.core.model.Profile.MAX_FOLDER_ITEMS})"
            }
            labels.add("${f.title}$badge")
        }

        val focusIdx = FocusGraph.rowIndex(state.top.focus.node) ?: 0
        val safeFirst = state.top.firstRow.coerceIn(0, (labels.size - 4).coerceAtLeast(0))
        val visible = labels.drop(safeFirst).take(4)

        rows.forEachIndexed { slot, row ->
            val actualIdx = safeFirst + slot
            val text = visible.getOrNull(slot)
            if (text == null) {
                row.visibility = View.GONE
            } else {
                row.visibility = View.VISIBLE
                (row.layoutParams as StageLayout.LayoutParams).nodeId = "row$actualIdx"
                stage.updateNodeRect(row, rowX, 394 + 94 * slot, 694, 78, zOrder = if (actualIdx == focusIdx) 7.5f else 7.3f)
                row.title = text
                row.bgColor = Theme.BUTTON
                row.tileFocused = actualIdx == focusIdx
                row.stageScale = scale
                row.textSizeVirtual = 30f * appearance.effectiveFontScale
                row.highContrast = appearance.highContrast
                row.reduceTransparency = appearance.reduceTransparency
                row.reduceMotion = appearance.reduceMotion
                row.contentDescription = text
            }
        }
    }

    /**
     * S05c Folder on-screen actions menu (6-key nav without Menu/long-press).
     */
    fun bindS05c(
        state: UiState,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        setVisible(true)
        val plateX = 555
        val titleX = plateX + 60
        val rowX = plateX + 58
        targetTile.visibility = View.GONE
        stage.updateNodeRect(plate, plateX, 260, 810, 520)
        stage.updateNodeRect(title, titleX, 314, 690, 84)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, plateX, 260, 810, 520)

        val folderId = state.top.argument
        val folder = state.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId }
        title.text = folder?.title ?: str("folder_actions_btn")
        title.stageScale = scale

        val labels = listOf(str("folder_action_rename"), str("folder_action_remove"))
        val focusIdx = FocusGraph.rowIndex(state.top.focus.node) ?: 0
        rows.forEachIndexed { i, row ->
            val text = labels.getOrNull(i)
            if (text == null) {
                row.visibility = View.GONE
            } else {
                row.visibility = View.VISIBLE
                (row.layoutParams as StageLayout.LayoutParams).nodeId = "row$i"
                stage.updateNodeRect(row, rowX, 434 + 94 * i, 694, 78, zOrder = if (i == focusIdx) 7.5f else 7.3f)
                row.title = text
                row.bgColor = Theme.BUTTON
                row.tileFocused = i == focusIdx
                row.stageScale = scale
                row.textSizeVirtual = 32f * appearance.effectiveFontScale
                row.highContrast = appearance.highContrast
                row.reduceTransparency = appearance.reduceTransparency
                row.reduceMotion = appearance.reduceMotion
                row.contentDescription = text
            }
        }
    }
}
