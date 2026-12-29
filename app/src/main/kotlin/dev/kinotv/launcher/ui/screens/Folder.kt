package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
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
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.ui.widgets.bindArtwork
import java.util.concurrent.atomic.AtomicLong

/**
 * S06b Folder overlay matching SPEC §5:
 * plate [300,152,1320,776,r=68], title [384,210,1130,84,T=60],
 * 3x2 visible grid: x=387+394*c, y=354+228*r, w=358, h=194, r=32.
 * Hides "+" add slot once folder reaches MAX_FOLDER_ITEMS (12).
 */
class Folder(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val iconLoader: AppIconLoader,
    private val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>
) {
    private val scrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    private val plate = GlassPlate(context).apply { cornerRadiusVirtual = 68f }
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val actionsBtn = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 26f
        textSizeVirtual = 30f
        bgColor = Theme.BUTTON
    }
    private val hintLabel = ClockView.LabelView(context).apply {
        fontWeight = 400
        textSizeVirtual = 28f
        color = Theme.TEXT_SECONDARY
    }
    private val tiles: List<TileView> = List(6) {
        TileView(context).apply { cornerRadiusVirtual = 32f; textSizeVirtual = 32f }
    }
    private val tileLabels: List<ClockView.LabelView> = List(6) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 24f
            textShadow = true
        }
    }
    private val bindSeq = AtomicLong(1L)
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 5.8f, fullBleed = true)
        stage.addNode(plate, "plate", 300, 152, 1320, 776, zOrder = 6f)
        stage.addNode(title, "title", 384, 210, 820, 84, zOrder = 6.2f)
        stage.addNode(actionsBtn, "actions", 1234, 212, 298, 78, zOrder = 6.4f)
        stage.addNode(hintLabel, "", 384, 294, 1148, 42, zOrder = 6.2f)
        for (i in 0 until 6) {
            val r = i / 3
            val c = i % 3
            val tx = 387 + 394 * c
            val ty = 336 + 242 * r
            stage.addNode(tiles[i], "tile$i", tx, ty, 358, 186, zOrder = 6.2f)
            stage.addNode(tileLabels[i], "tileLabel$i", tx, ty + 196, 358, 34, zOrder = 6.3f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        plate.visibility = v
        title.visibility = v
        actionsBtn.visibility = v
        hintLabel.visibility = v
        tiles.forEach { it.visibility = v }
        tileLabels.forEach { it.visibility = v }
    }

    fun modalViews(): List<View> = buildList {
        add(plate)
        add(title)
        add(actionsBtn)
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
        setVisible(true)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, 300, 152, 1320, 776)

        val folderId = state.top.argument
        val folder = state.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId }
        title.text = folder?.title ?: str("folder_default_title")
        title.stageScale = scale

        val actionsFocused = !suppressVisualFocus && state.top.focus.node == "actions"
        actionsBtn.title = str("folder_actions_btn")
        actionsBtn.bgColor = Theme.BUTTON
        actionsBtn.tileFocused = actionsFocused
        actionsBtn.stageScale = scale
        actionsBtn.textSizeVirtual = 28f * appearance.effectiveFontScale
        actionsBtn.highContrast = appearance.highContrast
        actionsBtn.reduceTransparency = appearance.reduceTransparency
        actionsBtn.reduceMotion = appearance.reduceMotion
        actionsBtn.contentDescription = actionsBtn.title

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

        for (slot in 0 until 6) {
            val memberIdx = startIdx + slot
            val tile = tiles[slot]
            val label = tileLabels[slot]
            val isFocused = memberIdx == focusIdx
            val r = slot / 3
            val c = slot % 3
            val tx = 387 + 394 * c
            val ty = 336 + 242 * r
            stage.updateNodeRect(tile, tx, ty, 358, 186, zOrder = if (isFocused) 6.5f else 6.2f)
            stage.updateNodeRect(label, tx, ty + 196, 358, 34, zOrder = 6.3f)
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
                    tile.bindArtwork(item, iconLoader, resolveDrawable, 358, 194, state, itemsById)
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
                    tile.iconDrawable = iconLoader.loadBuiltInDrawable(resolved.iconKey)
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
                tile.iconDrawable = iconLoader.loadBuiltInDrawable("add")
                label.text = str("tile_add")
                label.visibility = if (isFocused) View.VISIBLE else View.GONE
            } else {
                tile.visibility = View.GONE
                label.visibility = View.GONE
            }
        }
    }
}
