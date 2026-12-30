package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.ui.widgets.bindArtwork
import java.util.concurrent.atomic.AtomicLong

/**
 * S07 Basic Recent Apps strip (M6.9; full horizontal carousel with force-stop shortcut arrives in M6.12).
 * Uses a single floating Liquid Glass plate and reuses cached TileView artwork (zero extra bitmaps).
 */
class Recents(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val iconLoader: AppIconLoader,
    private val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>
) {
    private val scrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    private val plate = GlassPlate(context).apply { cornerRadiusVirtual = 50f }
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 48f }
    private val hint = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 24f }
    private val emptyLabel = ClockView.LabelView(context).apply {
        centered = true
        fontWeight = 500
        textSizeVirtual = 30f
    }
    private val tiles: List<TileView> = List(VISIBLE_SLOTS) {
        TileView(context).apply {
            cornerRadiusVirtual = 30f
            textSizeVirtual = 26f
            showTitleWithIcon = false
        }
    }
    private val labels: List<ClockView.LabelView> = List(VISIBLE_SLOTS) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 22f
        }
    }

    private val bindSeq = AtomicLong(1L)
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 6.7f, fullBleed = true)
        stage.addNode(plate, "recentsPlate", PLATE_X, PLATE_Y, PLATE_W, PLATE_H, zOrder = 6.9f)
        stage.addNode(title, "recentsTitle", PLATE_X + 56, PLATE_Y + 40, PLATE_W - 112, 64, zOrder = 7.1f)
        stage.addNode(hint, "recentsHint", PLATE_X + 56, PLATE_Y + PLATE_H - 58, PLATE_W - 112, 36, zOrder = 7.1f)
        stage.addNode(emptyLabel, "recentsEmpty", PLATE_X + 80, PLATE_Y + 185, PLATE_W - 160, 64, zOrder = 7.1f)
        for (i in 0 until VISIBLE_SLOTS) {
            val x = TILE_START_X + i * TILE_STEP_X
            stage.addNode(tiles[i], "recent$i", x, TILE_Y, TILE_W, TILE_H, zOrder = 7.2f)
            stage.addNode(labels[i], "recentLabel$i", x - 12, TILE_Y + TILE_H + 18, TILE_W + 24, 38, zOrder = 7.2f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        plate.visibility = v
        title.visibility = v
        hint.visibility = v
        emptyLabel.visibility = v
        tiles.forEach { it.visibility = v }
        labels.forEach { it.visibility = v }
    }

    fun modalViews(): List<View> = buildList {
        add(plate)
        add(title)
        add(hint)
        add(emptyLabel)
        addAll(tiles)
        addAll(labels)
    }

    fun focusedTile(state: UiState): TileView? {
        val byId = state.items.associateBy { it.id }
        val recents = state.activeLayout.currentProfile().recent.mapNotNull { byId[it] }
        if (recents.isEmpty()) return null
        val focusIdx = (FocusGraph.rowIndex(state.top.focus.node) ?: 0).coerceIn(0, recents.lastIndex)
        val firstVisible = when {
            recents.size <= VISIBLE_SLOTS -> 0
            focusIdx < VISIBLE_SLOTS - 1 -> 0
            else -> (focusIdx - (VISIBLE_SLOTS - 1)).coerceAtMost(recents.size - VISIBLE_SLOTS)
        }
        return tiles.getOrNull(focusIdx - firstVisible)?.takeIf { it.visibility == View.VISIBLE }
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
        plate.updateBackdrop(heroBitmap, PLATE_X, PLATE_Y, PLATE_W, PLATE_H)

        title.text = str("recents_title")
        title.stageScale = scale
        title.color = Theme.TEXT_PRIMARY

        hint.text = str("recents_hint")
        hint.stageScale = scale
        hint.color = Theme.TEXT_SECONDARY

        val recents = state.activeLayout.currentProfile().recent.mapNotNull { itemsById[it] }
        if (recents.isEmpty()) {
            emptyLabel.visibility = View.VISIBLE
            emptyLabel.text = str("recents_empty")
            emptyLabel.stageScale = scale
            emptyLabel.color = Theme.TEXT_SECONDARY
            tiles.forEach { it.visibility = View.GONE }
            labels.forEach { it.visibility = View.GONE }
            return
        }

        emptyLabel.visibility = View.GONE
        val focusIdx = (FocusGraph.rowIndex(state.top.focus.node) ?: 0).coerceIn(0, recents.lastIndex)
        val firstVisible = when {
            recents.size <= VISIBLE_SLOTS -> 0
            focusIdx < VISIBLE_SLOTS - 1 -> 0
            else -> (focusIdx - (VISIBLE_SLOTS - 1)).coerceAtMost(recents.size - VISIBLE_SLOTS)
        }
        val shown = recents.drop(firstVisible).take(VISIBLE_SLOTS)
        val tag = bindSeq.incrementAndGet()

        for (slot in 0 until VISIBLE_SLOTS) {
            val item = shown.getOrNull(slot)
            val tile = tiles[slot]
            val label = labels[slot]
            if (item == null) {
                tile.visibility = View.GONE
                label.visibility = View.GONE
                continue
            }
            val actualIdx = firstVisible + slot
            val isFocused = !suppressVisualFocus && actualIdx == focusIdx
            val x = TILE_START_X + slot * TILE_STEP_X
            tile.visibility = View.VISIBLE
            label.visibility = View.VISIBLE
            (tile.layoutParams as StageLayout.LayoutParams).nodeId = FocusGraph.rowNode(actualIdx)
            stage.updateNodeRect(tile, x, TILE_Y, TILE_W, TILE_H, zOrder = if (isFocused) 7.5f else 7.2f)
            stage.updateNodeRect(label, x - 12, TILE_Y + TILE_H + 18, TILE_W + 24, 38, zOrder = 7.2f)

            tile.iconBindTag = tag
            tile.stageScale = scale
            tile.tileFocused = isFocused
            tile.highContrast = appearance.highContrast
            tile.reduceMotion = appearance.reduceMotion
            tile.isUnavailableTile = !item.available
            tile.bgColor = Theme.styleColor(item.styleKey)
            tile.title = item.name
            tile.subtitle = null
            tile.bindArtwork(item, iconLoader, resolveDrawable, TILE_W, TILE_H, state, itemsById)
            tile.contentDescription = item.name

            label.text = item.name
            label.stageScale = scale
            label.textSizeVirtual = (22f * appearance.effectiveFontScale).coerceAtMost(27f)
            label.fontWeight = if (isFocused) 600 else 400
            label.color = if (isFocused) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY
        }
    }

    companion object {
        const val VISIBLE_SLOTS = 5
        private const val PLATE_X = 110
        private const val PLATE_Y = 300
        private const val PLATE_W = 1700
        private const val PLATE_H = 440
        private const val TILE_W = 280
        private const val TILE_H = 168
        private const val TILE_STEP_X = 320
        private const val TILE_START_X = PLATE_X + 70
        private const val TILE_Y = PLATE_Y + 132
    }
}
