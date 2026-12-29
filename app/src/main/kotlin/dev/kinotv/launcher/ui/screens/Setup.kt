package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.UiState
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.TileView

/**
 * S01 Setup matching SPEC §5 coordinates:
 * plate [432,150,1056,780,r=60], title [512,220,900,84,T=60], sub [514,322,880,54,T=34],
 * row0 [512,452,896,92,r=26,T=32], row1 [512,564,896,92,r=26,T=32], hint [514,795,870,54,T=30].
 * On SaveFailed displays both SPEC actions: "Повторить" (row0) and "Продолжить без сохранения" (row1).
 */
class Setup(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String
) {
    private val plate = GlassPlate(context).apply { cornerRadiusVirtual = 60f }
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val sub = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 34f }
    private val row0 = TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    private val row1 = TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    private val hint = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 30f }

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(plate, "plate", 432, 150, 1056, 780, zOrder = 3f)
        stage.addNode(title, "title", 512, 220, 900, 84, zOrder = 4f)
        stage.addNode(sub, "sub", 514, 322, 880, 54, zOrder = 4f)
        stage.addNode(row0, "row0", 512, 452, 896, 92, zOrder = 4f)
        stage.addNode(row1, "row1", 512, 564, 896, 92, zOrder = 4f)
        stage.addNode(hint, "hint", 514, 795, 870, 54, zOrder = 4f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        plate.visibility = v
        title.visibility = v
        sub.visibility = v
        row0.visibility = v
        row1.visibility = v
        hint.visibility = v
    }

    fun focusedButton(state: UiState): TileView =
        if (state.top.focus.node == "row0" && (state.setupStep == 0 || state.setupSaveFailed)) row0 else row1

    fun bind(state: UiState, appearance: Appearance, scale: Float, heroBitmap: Bitmap?) {
        setVisible(true)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, 432, 150, 1056, 780)

        title.text = str("setup_title")
        title.stageScale = scale
        sub.stageScale = scale
        hint.stageScale = scale
        hint.color = Theme.TEXT_SECONDARY

        val focusNode = state.top.focus.node
        if (state.setupSaveFailed) {
            sub.text = str("setup_sub_step3")
            row0.visibility = View.VISIBLE
            row0.isButton = true
            row0.textSizeVirtual = 32f * appearance.effectiveFontScale
            row0.title = str("action_retry")
            row0.bgColor = Theme.BUTTON
            row0.tileFocused = focusNode == "row0"
            row0.stageScale = scale
            row0.highContrast = appearance.highContrast
            row0.reduceTransparency = appearance.reduceTransparency
            row0.reduceMotion = appearance.reduceMotion
            row0.drawStrokeWhenUnfocused = true

            row1.visibility = View.VISIBLE
            row1.isButton = true
            row1.textSizeVirtual = 32f * appearance.effectiveFontScale
            row1.title = str("setup_continue_without_saving")
            row1.bgColor = Theme.BUTTON
            row1.tileFocused = focusNode == "row1"
            row1.stageScale = scale
            row1.highContrast = appearance.highContrast
            row1.reduceTransparency = appearance.reduceTransparency
            row1.reduceMotion = appearance.reduceMotion
            row1.drawStrokeWhenUnfocused = true

            hint.text = str("setup_save_failed_info")
            return
        }

        when (state.setupStep) {
            0 -> {
                sub.text = str("setup_sub_step1")
                row0.visibility = View.VISIBLE
                row0.isButton = true
                row0.textSizeVirtual = 32f * appearance.effectiveFontScale
                row0.title = str("setup_lang_ru")
                row0.bgColor = Theme.BUTTON
                row0.tileFocused = focusNode == "row0"
                row0.stageScale = scale
                row0.highContrast = appearance.highContrast
                row0.reduceTransparency = appearance.reduceTransparency
                row0.reduceMotion = appearance.reduceMotion
                row0.drawStrokeWhenUnfocused = true

                row1.title = str("setup_lang_de")
                row1.textSizeVirtual = 32f * appearance.effectiveFontScale
                row1.bgColor = Theme.BUTTON
                row1.tileFocused = focusNode == "row1"
                row1.stageScale = scale
                row1.highContrast = appearance.highContrast
                row1.reduceTransparency = appearance.reduceTransparency
                row1.reduceMotion = appearance.reduceMotion

                hint.text = str("setup_hint_step1")
            }
            1 -> {
                sub.text = str("setup_sub_step2")
                row0.visibility = View.VISIBLE
                row0.isButton = false
                row0.title = str("setup_remote_info")
                row0.bgColor = 0x00000000
                row0.tileFocused = false
                row0.drawStrokeWhenUnfocused = false
                row0.stageScale = scale
                row0.textSizeVirtual = 28f

                row1.title = str("setup_next")
                row1.textSizeVirtual = 32f * appearance.effectiveFontScale
                row1.bgColor = Theme.BUTTON
                row1.tileFocused = true
                row1.stageScale = scale
                row1.highContrast = appearance.highContrast
                row1.reduceTransparency = appearance.reduceTransparency
                row1.reduceMotion = appearance.reduceMotion

                hint.text = str("setup_hint_step2")
            }
            else -> {
                sub.text = str("setup_sub_step3")
                row0.visibility = View.VISIBLE
                row0.isButton = false
                row0.title = str("setup_profile_info")
                row0.bgColor = 0x00000000
                row0.tileFocused = false
                row0.drawStrokeWhenUnfocused = false
                row0.stageScale = scale
                row0.textSizeVirtual = 28f

                row1.title = str("setup_done")
                row1.textSizeVirtual = 32f * appearance.effectiveFontScale
                row1.bgColor = Theme.BUTTON
                row1.tileFocused = true
                row1.stageScale = scale
                row1.highContrast = appearance.highContrast
                row1.reduceTransparency = appearance.reduceTransparency
                row1.reduceMotion = appearance.reduceMotion

                hint.text = str("setup_hint_step3")
            }
        }
    }
}
