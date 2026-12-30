package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.FriendlyAppLabels
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.ui.widgets.bindArtwork
import dev.kinotv.launcher.ui.widgets.bindBuiltInArtwork
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * S06b Frosted 3x3 Folder overlay matching tvOS 26 reference IMG_2610.png:
 * - Centered top oval Folder Name Pill (node "actions"; OK opens S05c rename/remove popover).
 * - Frosted Liquid Glass container plate [340, 166, 1240, 824, r=52].
 * - Clean 3x3 icon-only tiles (300x168, r=30) with focused-only bottom caption.
 */
internal class Folder(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val iconLoader: AppIconLoader,
    private val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>,
    private val sharedBackdrop: SharedGlassBackdrop? = null
) {
    private val scrim = View(context).apply { setBackgroundColor(FOLDER_SCRIM) }
    private val namePill = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 33f
        textSizeVirtual = 30f
        bgColor = Theme.BUTTON
        glassBackdrop = sharedBackdrop
    }
    private val plate = GlassPlate(context).apply {
        cornerRadiusVirtual = 52f
        clearGlassMode = true
        castsPlateShadow = true
    }
    private val hintLabel = ClockView.LabelView(context).apply {
        fontWeight = 500
        textSizeVirtual = 24f
        centered = true
        color = Theme.TEXT_PRIMARY
        textShadow = true
    }
    private val tiles: List<TileView> = List(9) {
        TileView(context).apply { cornerRadiusVirtual = 30f; textSizeVirtual = 28f }
    }
    private val tileLabels: List<ClockView.LabelView> = List(9) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 24f
            textShadow = true
        }
    }
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bindSeq = AtomicLong(1L)
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 5.8f, fullBleed = true)
        stage.addNode(namePill, "actions", 830, 74, 260, 66, zOrder = 6.4f)
        stage.addNode(plate, "plate", PLATE_X, PLATE_Y, PLATE_W, PLATE_H, zOrder = 6.0f)
        stage.addNode(hintLabel, "", PLATE_X, 1004, PLATE_W, 38, zOrder = 6.3f)
        for (i in 0 until 9) {
            val r = i / 3
            val c = i % 3
            val tx = GRID_X + STEP_X * c
            val ty = GRID_Y + STEP_Y * r
            stage.addNode(tiles[i], "tile$i", tx, ty, TILE_W, TILE_H, zOrder = 6.2f)
            stage.addNode(tileLabels[i], "tileLabel$i", tx - 20, ty + TILE_H + 12, TILE_W + 40, 36, zOrder = 6.3f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        namePill.visibility = v
        plate.visibility = v
        hintLabel.visibility = v
        tiles.forEach {
            it.visibility = v
            if (!visible) {
                it.iconDrawable = null
                it.iconBitmap = null
                it.folderPreview = null
            }
        }
        tileLabels.forEach { it.visibility = v }
    }

    fun modalViews(): List<View> = buildList {
        add(namePill)
        add(plate)
        add(hintLabel)
        addAll(tiles)
        addAll(tileLabels)
    }

    fun focusedTile(state: UiState): TileView? {
        if (state.top.focus.node == "actions") return null
        val firstRow = state.top.firstRow.coerceAtLeast(0)
        val focusIdx = FocusGraph.tileIndex(state.top.focus.node) ?: return null
        return tiles.getOrNull(focusIdx - firstRow * 3)?.takeIf { it.visibility == View.VISIBLE }
    }

    fun bind(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?,
        suppressVisualFocus: Boolean = false
    ) {
        scrim.visibility = View.VISIBLE
        namePill.visibility = View.VISIBLE
        plate.visibility = View.VISIBLE
        scrim.setBackgroundColor(if (appearance.highContrast) Theme.MODAL_SCRIM else FOLDER_SCRIM)

        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, PLATE_X, PLATE_Y, PLATE_W, PLATE_H)

        val folderId = state.top.argument
        val folder = state.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId }
        val folderTitle = folder?.title ?: str("folder_default_title")

        // Dynamic centered top oval name pill (node "actions")
        Theme.configureTextPaint(measurePaint, 600, 30f * appearance.effectiveFontScale, 1f, minPx = 12f)
        val pillW = (measurePaint.measureText(folderTitle) + 84f).roundToInt().coerceIn(220, 560)
        val pillX = (1920 - pillW) / 2
        val actionsFocused = !suppressVisualFocus && state.top.focus.node == "actions"
        stage.updateNodeRect(namePill, pillX, 74, pillW, 66, zOrder = if (actionsFocused) 6.6f else 6.4f)
        namePill.glassVirtualX = pillX
        namePill.glassVirtualY = 74
        namePill.glassVirtualW = pillW
        namePill.glassVirtualH = 66
        namePill.cornerRadiusVirtual = 33f
        namePill.title = folderTitle
        namePill.bgColor = Theme.BUTTON
        namePill.tileFocused = actionsFocused
        namePill.stageScale = scale
        namePill.textSizeVirtual = 30f * appearance.effectiveFontScale
        namePill.highContrast = appearance.highContrast
        namePill.reduceTransparency = appearance.reduceTransparency
        namePill.reduceMotion = appearance.reduceMotion
        namePill.contentDescription = "$folderTitle, ${str("folder_actions_btn")}"

        if (state.folderRemoveMode) {
            hintLabel.visibility = View.VISIBLE
            hintLabel.text = str("folder_remove_hint")
            hintLabel.stageScale = scale
        } else {
            hintLabel.visibility = View.GONE
        }

        val members = folder?.items.orEmpty()
        val firstRow = state.top.firstRow.coerceAtLeast(0)
        val startIdx = firstRow * 3
        val focusIdx = if (suppressVisualFocus || actionsFocused) -1 else (FocusGraph.tileIndex(state.top.focus.node) ?: 0)

        for (slot in 0 until 9) {
            val memberIdx = startIdx + slot
            val tile = tiles[slot]
            val label = tileLabels[slot]
            val isFocused = memberIdx == focusIdx
            val r = slot / 3
            val c = slot % 3
            val tx = GRID_X + STEP_X * c
            val ty = GRID_Y + STEP_Y * r
            stage.updateNodeRect(tile, tx, ty, TILE_W, TILE_H, zOrder = if (isFocused) 6.5f else 6.2f)
            stage.updateNodeRect(label, tx - 20, ty + TILE_H + 12, TILE_W + 40, 36, zOrder = 6.3f)
            tile.stageScale = scale
            tile.tileFocused = isFocused
            tile.highContrast = appearance.highContrast
            tile.reduceMotion = appearance.reduceMotion
            tile.isEmptySlot = false
            tile.showTitleWithIcon = false
            label.stageScale = scale
            label.textShadow = !appearance.highContrast
            label.color = Theme.TEXT_PRIMARY
            val reqTag = bindSeq.incrementAndGet()
            tile.iconBindTag = reqTag

            if (memberIdx < members.size) {
                tile.visibility = View.VISIBLE
                val memberId = members[memberIdx]
                val item = itemsById[memberId]
                if (item != null) {
                    tile.title = item.name
                    tile.subtitle = null
                    tile.isUnavailableTile = !item.available
                    tile.bgColor = Theme.styleColor(item.styleKey)
                    tile.bannerEdgeColor = null
                    tile.bindArtwork(item, iconLoader, resolveDrawable, TILE_W, TILE_H, state, itemsById)
                    label.text = item.name
                    label.visibility = if (isFocused) View.VISIBLE else View.GONE
                } else {
                    val resolved = FriendlyAppLabels.resolveMissing(memberId, state, str)
                    tile.title = resolved.title
                    tile.subtitle = resolved.subtitle
                    tile.isUnavailableTile = resolved.unavailableStyle
                    tile.showTitleWithIcon = resolved.unavailableStyle
                    tile.bgColor = Theme.styleColor(resolved.styleKey)
                    tile.iconBitmap = null
                    tile.isBannerDrawable = false
                    tile.bindBuiltInArtwork(iconLoader, resolved.iconKey)
                    label.text = resolved.title
                    label.visibility = if (isFocused) View.VISIBLE else View.GONE
                }
            } else if (memberIdx == members.size && members.size < Profile.MAX_FOLDER_ITEMS) {
                tile.visibility = View.VISIBLE
                tile.title = str("tile_add")
                tile.subtitle = null
                tile.isUnavailableTile = false
                tile.isEmptySlot = true
                tile.showTitleWithIcon = false
                tile.bgColor = Theme.GRAY
                tile.iconBitmap = null
                tile.isBannerDrawable = false
                    tile.bindBuiltInArtwork(iconLoader, "add")
                label.text = str("tile_add")
                label.visibility = if (isFocused) View.VISIBLE else View.GONE
            } else {
                tile.visibility = View.GONE
                label.visibility = View.GONE
            }
        }
    }

    companion object {
        private const val FOLDER_SCRIM = 0x42141E2B
        private const val PLATE_X = 340
        private const val PLATE_Y = 166
        private const val PLATE_W = 1240
        private const val PLATE_H = 824
        private const val GRID_X = 434
        private const val GRID_Y = 224
        private const val STEP_X = 376
        private const val STEP_Y = 244
        private const val TILE_W = 300
        private const val TILE_H = 168
    }
}
