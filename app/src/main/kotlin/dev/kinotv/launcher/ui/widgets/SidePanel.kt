package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme

/**
 * Reusable right-side glass panel matching S09 & S14 exact coordinates:
 * - plate: [1180, 56, 678, 968, r=50]
 * - sideTitle: [1236, 110, 574, 84, T=60]
 * - row_i: [1230, 238 + 94*i, 578, 78, r=26, T=32]
 */
class SidePanel(context: Context, private val stage: StageLayout, private val maxRows: Int = 5) {
    val scrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    val plate = GlassPlate(context).apply { cornerRadiusVirtual = 50f }
    val title = ClockView.LabelView(context).apply {
        textSizeVirtual = 60f
        fontWeight = 700
    }
    val rows: List<TileView> = List(maxRows) {
        TileView(context).apply {
            isButton = true
            cornerRadiusVirtual = 26f
            textSizeVirtual = 32f
            bgColor = Theme.BUTTON
        }
    }
    val badge = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 28f
        textSizeVirtual = 32f
        bgColor = Theme.BUTTON
    }

    private val scrollHint = ClockView.LabelView(context).apply {
        textSizeVirtual = 24f
        fontWeight = 500
        centered = true
        color = Theme.TEXT_SECONDARY
    }

    private var attached = false

    fun attach(withScrim: Boolean = true) {
        if (attached) return
        attached = true
        if (withScrim) {
            stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 5.5f, fullBleed = true)
        }
        stage.addNode(plate, "plate", 1180, 56, 678, 968, zOrder = 6f)
        stage.addNode(title, "sideTitle", 1236, 110, 574, 84, zOrder = 6.2f)
        rows.forEachIndexed { i, row ->
            stage.addNode(row, "row$i", 1230, 238 + 94 * i, 578, 78, zOrder = 6.2f)
        }
        stage.addNode(scrollHint, "", 1230, 742, 578, 36, zOrder = 6.2f)
        stage.addNode(badge, "badge", 1230, 792, 576, 96, zOrder = 6.2f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        plate.visibility = v
        title.visibility = v
        rows.forEach { it.visibility = v }
        scrollHint.visibility = v
        badge.visibility = v
    }

    fun panelViews(): List<View> = buildList {
        add(plate)
        add(title)
        addAll(rows)
        add(scrollHint)
        add(badge)
    }

    fun bind(
        titleText: String,
        rowLabels: List<String>,
        focusedRow: Int,
        badgeLabel: String?,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?,
        showScrim: Boolean = true,
        firstRow: Int = 0
    ) {
        scrim.visibility = if (showScrim) View.VISIBLE else View.GONE
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, 1180, 56, 678, 968)

        title.text = titleText
        title.stageScale = scale
        title.textSizeVirtual = 60f * appearance.effectiveFontScale

        val safeFirst = firstRow.coerceIn(0, (rowLabels.size - maxRows).coerceAtLeast(0))
        val visibleLabels = rowLabels.drop(safeFirst).take(maxRows)
        val rowStep = (78 * appearance.effectiveFontScale).toInt().coerceAtLeast(78)
        rows.forEachIndexed { slot, row ->
            val actualIdx = safeFirst + slot
            if (slot < visibleLabels.size) {
                row.visibility = View.VISIBLE
                (row.layoutParams as StageLayout.LayoutParams).nodeId = "row$actualIdx"
                row.title = visibleLabels[slot]
                row.stageScale = scale
                row.textSizeVirtual = 32f * appearance.effectiveFontScale
                row.tileFocused = actualIdx == focusedRow
                row.highContrast = appearance.highContrast
                row.reduceTransparency = appearance.reduceTransparency
                row.reduceMotion = appearance.reduceMotion
                row.bgColor = Theme.BUTTON
                row.contentDescription = visibleLabels[slot]
                val h = rowStep
                stage.updateNodeRect(row, 1230, 238 + (h + 16) * slot, 578, h, zOrder = if (actualIdx == focusedRow) 6.5f else 6.2f)
            } else {
                row.visibility = View.GONE
            }
        }
        val hasAbove = safeFirst > 0
        val hasBelow = safeFirst + maxRows < rowLabels.size
        if (hasAbove || hasBelow) {
            scrollHint.visibility = View.VISIBLE
            scrollHint.text = when {
                hasAbove && hasBelow -> "▲ ▼"
                hasBelow -> "▼"
                else -> "▲"
            }
            scrollHint.stageScale = scale
        } else {
            scrollHint.visibility = View.GONE
        }
        if (badgeLabel != null) {
            badge.visibility = View.VISIBLE
            badge.title = badgeLabel
            badge.stageScale = scale
            badge.textSizeVirtual = 32f * appearance.effectiveFontScale
            badge.tileFocused = false
            badge.highContrast = appearance.highContrast
            badge.reduceTransparency = appearance.reduceTransparency
            badge.bgColor = Theme.BUTTON
        } else {
            badge.visibility = View.GONE
        }
    }
}
