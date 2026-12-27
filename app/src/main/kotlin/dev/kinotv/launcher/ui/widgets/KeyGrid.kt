package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.KeyboardLayout
import dev.kinotv.core.state.KeyboardMaps
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme

/**
 * S08 5x9 keyboard + 4 functional buttons + 7 result rows matching SPEC §5 coordinates verbatim:
 * - query:   [96, 186, 1728, 92, r=26, T=34]
 * - key0..44:[96 + 95*c, 339 + 94*r, 84, 82, r=26, T=33]
 * - func0..3:[96 + 214*i, 824, 202, 86, r=26, T=32]
 * - result0..6:[1030, 334 + 91*i, 794, 77, r=26, T=32]
 */
class KeyGrid(context: Context, private val stage: StageLayout) {
    val queryBox = TileView(context).apply {
        isButton = true
        alignStart = true
        cornerRadiusVirtual = 26f
        textSizeVirtual = 34f
        bgColor = Theme.BUTTON
    }

    val keys: List<TileView> = List(45) {
        TileView(context).apply {
            isButton = true
            cornerRadiusVirtual = 26f
            textSizeVirtual = 33f
            bgColor = Theme.BUTTON
        }
    }

    val funcKeys: List<TileView> = List(4) {
        TileView(context).apply {
            isButton = true
            cornerRadiusVirtual = 26f
            textSizeVirtual = 32f
            bgColor = Theme.BUTTON
        }
    }

    val results: List<TileView> = List(7) {
        TileView(context).apply {
            isButton = true
            alignStart = true
            cornerRadiusVirtual = 26f
            textSizeVirtual = 32f
            bgColor = Theme.BUTTON
        }
    }

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(queryBox, "query", 96, 186, 1728, 92, zOrder = 4f)
        for (i in 0 until 45) {
            val row = i / 9
            val col = i % 9
            stage.addNode(keys[i], "key$i", 96 + 95 * col, 339 + 94 * row, 84, 82, zOrder = 4f)
        }
        for (i in 0 until 4) {
            stage.addNode(funcKeys[i], "func$i", 96 + 214 * i, 824, 202, 86, zOrder = 4f)
        }
        for (i in 0 until 7) {
            stage.addNode(results[i], "result$i", 1030, 334 + 91 * i, 794, 77, zOrder = 4f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        queryBox.visibility = v
        keys.forEach { it.visibility = v }
        funcKeys.forEach { it.visibility = v }
        results.forEach { it.visibility = v }
    }

    fun bind(
        queryText: String,
        placeholder: String,
        keyboardLayout: KeyboardLayout,
        funcLabels: List<String>,
        resultLabels: List<String>,
        focusNode: String,
        appearance: Appearance,
        scale: Float
    ) {
        queryBox.title = if (queryText.isEmpty()) placeholder else queryText
        queryBox.customTextColor = if (queryText.isEmpty() && focusNode != "query") Theme.TEXT_SECONDARY else null
        queryBox.stageScale = scale
        queryBox.tileFocused = focusNode == "query"
        queryBox.highContrast = appearance.highContrast
        queryBox.reduceMotion = appearance.reduceMotion
        queryBox.bgColor = Theme.BUTTON

        val chars = KeyboardMaps.keysFor(keyboardLayout)
        for (i in 0 until 45) {
            val k = keys[i]
            k.title = chars[i]
            k.stageScale = scale
            k.tileFocused = focusNode == "key$i"
            k.highContrast = appearance.highContrast
            k.reduceMotion = appearance.reduceMotion
            k.bgColor = Theme.BUTTON
            k.contentDescription = chars[i]
        }
        for (i in 0 until 4) {
            val f = funcKeys[i]
            f.title = funcLabels.getOrElse(i) { "" }
            f.stageScale = scale
            f.tileFocused = focusNode == "func$i"
            f.highContrast = appearance.highContrast
            f.reduceMotion = appearance.reduceMotion
            f.bgColor = Theme.BUTTON
            f.contentDescription = f.title
        }
        for (i in 0 until 7) {
            val r = results[i]
            if (i < resultLabels.size) {
                r.visibility = View.VISIBLE
                r.title = resultLabels[i]
                r.stageScale = scale
                r.tileFocused = focusNode == "result$i"
                r.highContrast = appearance.highContrast
                r.reduceMotion = appearance.reduceMotion
                r.bgColor = Theme.BUTTON
                r.contentDescription = resultLabels[i]
            } else {
                r.visibility = View.GONE
            }
        }
    }
}
