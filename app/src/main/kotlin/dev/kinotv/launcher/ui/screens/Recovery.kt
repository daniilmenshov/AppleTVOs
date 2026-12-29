package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView

/**
 * S25 Recovery screen matching SPEC §5 exact coordinates:
 * plate [412,144,1096,792,r=50], title [488,230,940,84,T=60], hint [490,356,900,60,T=34],
 * row0..2 [490,484+112*i,940,94,r=26,T=32].
 */
class Recovery(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String
) {
    private val scrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    private val plate = GlassPlate(context).apply { cornerRadiusVirtual = 50f }
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val hint = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 34f }
    private val rows: List<TileView> = List(3) {
        TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    }
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 5.8f, fullBleed = true)
        stage.addNode(plate, "plate", 412, 144, 1096, 792, zOrder = 6f)
        stage.addNode(title, "title", 488, 230, 940, 84, zOrder = 6.2f)
        stage.addNode(hint, "hint", 490, 356, 900, 60, zOrder = 6.2f)
        rows.forEachIndexed { i, r ->
            stage.addNode(r, "row$i", 490, 484 + 112 * i, 940, 94, zOrder = 6.2f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        plate.visibility = v
        title.visibility = v
        hint.visibility = v
        rows.forEach { it.visibility = v }
    }

    fun modalViews(): List<View> = buildList {
        add(plate)
        add(title)
        add(hint)
        addAll(rows)
    }

    fun bind(state: UiState, appearance: Appearance, scale: Float, heroBitmap: Bitmap?) {
        setVisible(true)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, 412, 144, 1096, 792)

        title.text = str("recovery_title")
        title.stageScale = scale

        hint.text = if (state.safeModeReason == "future_schema") {
            str("error_future_schema")
        } else {
            str("recovery_hint")
        }
        hint.stageScale = scale
        hint.color = Theme.TEXT_SECONDARY

        val labels = listOf(
            str("recovery_retry"),
            str("recovery_open_projectivy"),
            str("recovery_amazon")
        )
        val focusIdx = FocusGraph.rowIndex(state.top.focus.node) ?: 0
        rows.forEachIndexed { i, r ->
            r.title = labels[i]
            r.bgColor = Theme.BUTTON
            r.tileFocused = i == focusIdx
            r.highContrast = appearance.highContrast
            r.reduceTransparency = appearance.reduceTransparency
            r.reduceMotion = appearance.reduceMotion
            r.stageScale = scale
            r.contentDescription = labels[i]
        }
    }
}
