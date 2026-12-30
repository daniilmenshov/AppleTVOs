package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.core.state.StageMath
import dev.kinotv.launcher.R
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.DockView
import dev.kinotv.launcher.ui.widgets.FriendlyAppLabels
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.ui.widgets.bindArtwork
import dev.kinotv.launcher.ui.widgets.bindBuiltInArtwork
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * S05 / S05b / S05c Compact tvOS 26 Liquid Glass popover menu (matches IMG_2615.png):
 * - Subtle scrim keeps surrounding Home/Library icons clearly visible behind the popover.
 * - Highlights the exact long-pressed tile at its real screen position with crisp focus pop.
 * - Anchors a compact rounded Liquid Glass popover directly adjacent to the tile (auto-flips left near right edge).
 * - Focused row renders as a flat solid white capsule with dark icon/text; destructive row uses red #FF453A.
 */
class TileMenu(
    private val context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val iconLoader: AppIconLoader,
    private val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>
) {
    private val scrim = View(context).apply { setBackgroundColor(POPOVER_SCRIM) }
    private val targetTile = TileView(context).apply { cornerRadiusVirtual = 32f; textSizeVirtual = 30f }
    private val plate = GlassPlate(context).apply {
        cornerRadiusVirtual = 34f
        clearGlassMode = true
        castsPlateShadow = true
    }
    private val title = ClockView.LabelView(context).apply {
        fontWeight = 600
        textSizeVirtual = 24f
        color = 0xB8FFFFFF.toInt()
        textShadow = false
    }
    private val rows: List<TileView> = List(4) {
        TileView(context).apply {
            isButton = true
            isPopoverRow = true
            cornerRadiusVirtual = 31f
            textSizeVirtual = 26f
        }
    }

    private val iconEditHome: Drawable? = loadDrawable(R.drawable.ic_menu_edit_home)
    private val iconDeleteMinus: Drawable? = loadDrawable(R.drawable.ic_menu_delete_minus)
    private val iconInfo: Drawable? = loadDrawable(R.drawable.ic_menu_info)

    private val bindSeq = AtomicLong(1L)
    private var attached = false

    private fun loadDrawable(resId: Int): Drawable? = try {
        context.getDrawable(resId)?.mutate()
    } catch (_: Exception) {
        null
    }

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 6.8f, fullBleed = true)
        stage.addNode(targetTile, "target", 336, 436, 274, 164, zOrder = 7.1f)
        stage.addNode(plate, "plate", 752, 340, POP_W, 304, zOrder = 7.2f)
        stage.addNode(title, "title", 776, 356, POP_W - 48, 36, zOrder = 7.3f)
        rows.forEachIndexed { i, r ->
            stage.addNode(r, "row$i", 764, 352 + 66 * i, POP_W - 24, 62, zOrder = 7.3f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        targetTile.visibility = v
        if (!visible) {
            targetTile.iconDrawable = null
            targetTile.iconBitmap = null
            targetTile.folderPreview = null
        }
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
        heroBitmap: Bitmap?,
        parentFrame: Frame? = null
    ) {
        scrim.visibility = View.VISIBLE
        targetTile.visibility = View.VISIBLE
        plate.visibility = View.VISIBLE
        scrim.setBackgroundColor(if (appearance.highContrast) Theme.MODAL_SCRIM else POPOVER_SCRIM)
        val arg = state.top.argument.orEmpty()
        val rawItem = arg.substringBefore('|')
        val slotOrIdx = arg.substringAfter('|', "0").toIntOrNull() ?: 0
        val effectiveParent = parentFrame ?: state.stack.dropLast(1).lastOrNull()
        val fromLibrary = effectiveParent?.id == RouteId.S04
        val cols = if (fromLibrary) state.libraryColumns() else 6
        val flipLeft = FocusGraph.shouldFlipMenuLeft(slotOrIdx, cols)

        // Position highlighted target tile directly over the real Dock/Library tile
        val (targetX, targetY, targetW, targetH) = if (fromLibrary) {
            val base = StageMath.libraryTileRect(slotOrIdx, effectiveParent?.firstRow ?: 0, state.isLargeText())
            val tw = (base.w * 1.08f).roundToInt()
            val th = (base.h * 1.08f).roundToInt()
            val tx = (base.x + base.w / 2 - tw / 2).coerceIn(24, 1920 - 24 - tw)
            val ty = (base.y + base.h / 2 - th / 2).coerceIn(24, 1080 - 24 - th)
            intArrayOf(tx, ty, tw, th)
        } else {
            val slot = slotOrIdx.coerceIn(0, 5)
            val cx = DockView.CENTERS_X[slot]
            val cy = DockView.CENTER_Y
            val tw = if (slot == 0) 316 else 274
            val th = if (slot == 0) 190 else 164
            intArrayOf((cx - tw / 2).coerceIn(24, 1920 - 24 - tw), cy - th / 2, tw, th)
        }

        val popW = if (state.isLargeText()) POP_W_LARGE else POP_W
        val rowsCount = options.size.coerceIn(1, 4)
        val rowH = 62
        val rowStep = 66
        val padV = 12
        val padH = 12
        val popH = padV * 2 + rowsCount * rowH + (rowsCount - 1) * (rowStep - rowH)
        val gap = 24
        val shouldFlip = flipLeft || (targetX + targetW + gap + popW > 1864)
        val plateX = (if (shouldFlip) targetX - gap - popW else targetX + targetW + gap)
            .coerceIn(48, 1920 - 48 - popW)
        val plateY = (targetY + targetH / 2 - popH / 2).coerceIn(48, 1080 - 48 - popH)

        stage.updateNodeRect(targetTile, targetX, targetY, targetW, targetH, zOrder = 7.1f)
        stage.updateNodeRect(plate, plateX, plateY, popW, popH, zOrder = 7.2f)
        title.visibility = View.GONE

        val itemId = rawItem.takeIf { it.isNotEmpty() }?.let(::ItemId)
        val item = itemId?.let { itemsById[it] }
        targetTile.stageScale = scale
        targetTile.tileFocused = true
        targetTile.highContrast = appearance.highContrast
        targetTile.reduceMotion = appearance.reduceMotion
        val reqTag = bindSeq.incrementAndGet()
        targetTile.iconBindTag = reqTag

        if (item != null) {
            targetTile.showTitleWithIcon = false
            targetTile.title = item.name
            targetTile.subtitle = null
            targetTile.isUnavailableTile = !item.available
            targetTile.bgColor = Theme.styleColor(item.styleKey)
            targetTile.bannerEdgeColor = null
            targetTile.bindArtwork(item, iconLoader, resolveDrawable, targetW, targetH, state, itemsById)
        } else if (itemId != null) {
            targetTile.showTitleWithIcon = true
            val resolved = FriendlyAppLabels.resolveMissing(itemId, state, str)
            targetTile.title = resolved.title
            targetTile.subtitle = resolved.subtitle
            targetTile.isUnavailableTile = resolved.unavailableStyle
            targetTile.bgColor = Theme.styleColor(resolved.styleKey)
            targetTile.iconBitmap = null
            targetTile.isBannerDrawable = false
            targetTile.bindBuiltInArtwork(iconLoader, resolved.iconKey)
        } else {
            targetTile.title = str("tile_add")
            targetTile.subtitle = null
            targetTile.isUnavailableTile = false
            targetTile.bgColor = Theme.GRAY
            targetTile.iconBitmap = null
            targetTile.bindBuiltInArtwork(iconLoader, "add")
        }

        plate.cornerRadiusVirtual = 34f
        plate.clearGlassMode = true
        plate.castsPlateShadow = true
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, plateX, plateY, popW, popH)

        val focusIdx = FocusGraph.rowIndex(state.top.focus.node) ?: 0
        rows.forEachIndexed { i, row ->
            val opt = options.getOrNull(i)
            if (opt == null) {
                row.visibility = View.GONE
            } else {
                row.visibility = View.VISIBLE
                (row.layoutParams as StageLayout.LayoutParams).nodeId = "row$i"
                stage.updateNodeRect(row, plateX + padH, plateY + padV + rowStep * i, popW - padH * 2, rowH, zOrder = if (i == focusIdx) 7.5f else 7.3f)
                row.isPopoverRow = true
                row.cornerRadiusVirtual = rowH / 2f
                row.isDestructive = opt == KinoReducer.S05Option.HIDE
                row.trailingChevron = opt == KinoReducer.S05Option.TO_FOLDER
                row.leadingIcon = when (opt) {
                    KinoReducer.S05Option.MOVE -> iconEditHome
                    KinoReducer.S05Option.HIDE -> iconDeleteMinus
                    KinoReducer.S05Option.APP_INFO -> iconInfo
                    else -> null
                }
                row.title = when (opt) {
                    KinoReducer.S05Option.ADD -> str("menu_add")
                    KinoReducer.S05Option.MOVE -> str("menu_edit_home")
                    KinoReducer.S05Option.TO_FOLDER -> str("menu_move_to")
                    KinoReducer.S05Option.HIDE -> str("menu_hide_app")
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
                row.textSizeVirtual = 25f * appearance.effectiveFontScale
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
     * S05b Folder destination picker styled as the same sleek compact glass popover.
     */
    fun bindS05b(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        scrim.visibility = View.VISIBLE
        plate.visibility = View.VISIBLE
        title.visibility = View.VISIBLE
        scrim.setBackgroundColor(if (appearance.highContrast) Theme.MODAL_SCRIM else POPOVER_SCRIM)
        targetTile.visibility = View.GONE

        val folders = state.activeLayout.currentProfile().folders
        val targetItemId = state.top.argument?.takeIf { it.isNotEmpty() }?.let(::ItemId)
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

        val safeFirst = state.top.firstRow.coerceIn(0, (labels.size - 4).coerceAtLeast(0))
        val visible = labels.drop(safeFirst).take(4)
        val popW = if (state.isLargeText()) 560 else 500
        val popH = 68 + visible.size * 66 + 14
        val plateX = (1920 - popW) / 2
        val plateY = (1080 - popH) / 2

        stage.updateNodeRect(plate, plateX, plateY, popW, popH, zOrder = 7.2f)
        title.visibility = View.VISIBLE
        stage.updateNodeRect(title, plateX + 28, plateY + 18, popW - 56, 36, zOrder = 7.3f)
        plate.cornerRadiusVirtual = 34f
        plate.clearGlassMode = true
        plate.castsPlateShadow = true
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, plateX, plateY, popW, popH)

        val targetName = targetItemId?.let { itemsById[it]?.name }
        title.text = if (!targetName.isNullOrBlank()) {
            "${str("folder_picker_title")} · $targetName"
        } else {
            str("folder_picker_title")
        }
        title.textSizeVirtual = 22f * appearance.effectiveFontScale
        title.color = 0xB8FFFFFF.toInt()
        title.stageScale = scale

        val focusIdx = FocusGraph.rowIndex(state.top.focus.node) ?: 0
        rows.forEachIndexed { slot, row ->
            val actualIdx = safeFirst + slot
            val text = visible.getOrNull(slot)
            if (text == null) {
                row.visibility = View.GONE
            } else {
                row.visibility = View.VISIBLE
                (row.layoutParams as StageLayout.LayoutParams).nodeId = "row$actualIdx"
                stage.updateNodeRect(row, plateX + 12, plateY + 62 + 66 * slot, popW - 24, 62, zOrder = if (actualIdx == focusIdx) 7.5f else 7.3f)
                row.isPopoverRow = true
                row.cornerRadiusVirtual = 31f
                row.isDestructive = false
                row.leadingIcon = null
                row.trailingChevron = actualIdx == 0
                row.title = text
                row.tileFocused = actualIdx == focusIdx
                row.stageScale = scale
                row.textSizeVirtual = 25f * appearance.effectiveFontScale
                row.highContrast = appearance.highContrast
                row.reduceTransparency = appearance.reduceTransparency
                row.reduceMotion = appearance.reduceMotion
                row.contentDescription = text
            }
        }
    }

    /**
     * S05c Folder on-screen actions popover (triggered by clicking the top oval Folder Name Pill).
     */
    fun bindS05c(
        state: UiState,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        scrim.visibility = View.VISIBLE
        plate.visibility = View.VISIBLE
        title.visibility = View.VISIBLE
        scrim.setBackgroundColor(if (appearance.highContrast) Theme.MODAL_SCRIM else POPOVER_SCRIM)
        targetTile.visibility = View.GONE

        val popW = if (state.isLargeText()) 520 else 460
        val popH = 68 + 2 * 66 + 14
        val plateX = (1920 - popW) / 2
        val plateY = 158

        stage.updateNodeRect(plate, plateX, plateY, popW, popH, zOrder = 7.2f)
        title.visibility = View.VISIBLE
        stage.updateNodeRect(title, plateX + 28, plateY + 18, popW - 56, 36, zOrder = 7.3f)
        plate.cornerRadiusVirtual = 34f
        plate.clearGlassMode = true
        plate.castsPlateShadow = true
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, plateX, plateY, popW, popH)

        val folderId = state.top.argument
        val folder = state.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId }
        title.text = folder?.title ?: str("folder_actions_btn")
        title.textSizeVirtual = 22f * appearance.effectiveFontScale
        title.color = 0xB8FFFFFF.toInt()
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
                stage.updateNodeRect(row, plateX + 12, plateY + 62 + 66 * i, popW - 24, 62, zOrder = if (i == focusIdx) 7.5f else 7.3f)
                row.isPopoverRow = true
                row.cornerRadiusVirtual = 31f
                row.isDestructive = i == 1
                row.leadingIcon = if (i == 1) iconDeleteMinus else iconEditHome
                row.trailingChevron = false
                row.title = text
                row.tileFocused = i == focusIdx
                row.stageScale = scale
                row.textSizeVirtual = 25f * appearance.effectiveFontScale
                row.highContrast = appearance.highContrast
                row.reduceTransparency = appearance.reduceTransparency
                row.reduceMotion = appearance.reduceMotion
                row.contentDescription = text
            }
        }
    }

    companion object {
        private const val POPOVER_SCRIM = 0x48000000
        private const val POP_W = 436
        private const val POP_W_LARGE = 476
    }
}
