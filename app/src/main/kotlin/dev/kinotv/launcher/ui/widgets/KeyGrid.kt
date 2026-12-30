package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.KeyboardLayout
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KeyboardMaps
import dev.kinotv.launcher.R
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme

/**
 * tvOS 26 Floating Liquid Glass keyboard (matches IMG_2612.png):
 * - Soft frosted keyboard panel [116, 132, 544, 792, r=48]
 * - Segmented pill switcher: АБВ (seg0) | ABC (seg1) | 123 (seg2)
 * - 6-column borderless lowercase letter grid with solid white pill focus
 * - Bottom action row: Space (func1), Backspace icon (func2), Clear (func_clear)
 * - Right side:
 *   - Prompt mode (Choose a Name / Folder): centered title, dark recessed oval input, oval Continue/Save pill (func3)
 *   - Search mode: recessed input + 7 frosted Liquid Glass result rows
 */
internal class KeyGrid(
    private val context: Context,
    private val stage: StageLayout,
    private val sharedBackdrop: SharedGlassBackdrop? = null
) {
    val keyboardPlate = GlassPlate(context).apply {
        cornerRadiusVirtual = 48f
        clearGlassMode = true
        castsPlateShadow = true
    }

    val segPlate = GlassPlate(context).apply {
        cornerRadiusVirtual = 27f
        clearGlassMode = true
        castsPlateShadow = false
    }

    val segTabs: List<TileView> = List(3) {
        TileView(context).apply {
            isBorderlessKey = true
            cornerRadiusVirtual = 23f
            textSizeVirtual = 23f
        }
    }

    val queryBox = TileView(context).apply {
        isRecessedInput = true
        alignStart = true
        cornerRadiusVirtual = 38f
        textSizeVirtual = 32f
    }

    val keys: List<TileView> = List(36) {
        TileView(context).apply {
            isBorderlessKey = true
            cornerRadiusVirtual = 24f
            textSizeVirtual = 34f
        }
    }

    val funcSpace = TileView(context).apply {
        isBorderlessKey = true
        cornerRadiusVirtual = 26f
        textSizeVirtual = 21f
    }

    val funcBackspace = TileView(context).apply {
        isBorderlessKey = true
        cornerRadiusVirtual = 26f
        leadingIcon = try { context.getDrawable(R.drawable.ic_key_backspace)?.mutate() } catch (_: Exception) { null }
    }

    val funcClear = TileView(context).apply {
        isBorderlessKey = true
        cornerRadiusVirtual = 26f
        textSizeVirtual = 21f
    }

    val confirmPill = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 34f
        textSizeVirtual = 28f
        bgColor = Theme.BUTTON
        glassBackdrop = sharedBackdrop
    }

    val results: List<TileView> = List(7) {
        TileView(context).apply {
            isButton = true
            alignStart = true
            cornerRadiusVirtual = 24f
            textSizeVirtual = 28f
            bgColor = Theme.BUTTON
            glassBackdrop = sharedBackdrop
        }
    }

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true

        stage.addNode(keyboardPlate, "keyboard_plate", KB_X, KB_Y, KB_W, KB_H, zOrder = 3.2f)
        stage.addNode(segPlate, "seg_plate", SEG_X, SEG_Y, SEG_W, SEG_H, zOrder = 3.4f)
        for (i in 0 until 3) {
            val sx = SEG_X + 6 + 138 * i
            stage.addNode(segTabs[i], FocusGraph.segNode(i), sx, SEG_Y + 4, 136, 46, zOrder = 3.6f)
        }

        val cols = KeyboardMaps.COLUMNS
        for (i in 0 until 36) {
            val row = i / cols
            val col = i % cols
            val kx = GRID_X + STEP_X * col
            val ky = GRID_Y + STEP_Y * row
            stage.addNode(keys[i], FocusGraph.keyNode(i), kx, ky, KEY_SIZE, KEY_SIZE, zOrder = 3.6f)
        }

        stage.addNode(funcSpace, FocusGraph.funcNode(1), 148, 812, 168, 64, zOrder = 3.6f)
        stage.addNode(funcBackspace, FocusGraph.funcNode(2), 332, 812, 112, 64, zOrder = 3.6f)
        stage.addNode(funcClear, FocusGraph.KEY_CLEAR, 460, 812, 168, 64, zOrder = 3.6f)

        stage.addNode(queryBox, "query", 940, 434, 660, 76, zOrder = 4.0f)
        stage.addNode(confirmPill, FocusGraph.funcNode(3), 1130, 568, 280, 68, zOrder = 4.0f)

        for (i in 0 until 7) {
            val ry = 312 + 86 * i
            results[i].glassVirtualX = 740
            results[i].glassVirtualY = ry
            results[i].glassVirtualW = 1084
            results[i].glassVirtualH = 74
            stage.addNode(results[i], FocusGraph.resultNode(i), 740, ry, 1084, 74, zOrder = 4.0f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        keyboardPlate.visibility = v
        segPlate.visibility = v
        segTabs.forEach { it.visibility = v }
        queryBox.visibility = v
        keys.forEach { it.visibility = v }
        funcSpace.visibility = v
        funcBackspace.visibility = v
        funcClear.visibility = v
        confirmPill.visibility = v
        results.forEach { it.visibility = v }
    }

    /** Shows always-present chrome while leaving keys, confirmPill, and results to bind(). */
    fun setBaseVisible() {
        keyboardPlate.visibility = View.VISIBLE
        segPlate.visibility = View.VISIBLE
        segTabs.forEach { it.visibility = View.VISIBLE }
        queryBox.visibility = View.VISIBLE
        funcSpace.visibility = View.VISIBLE
        funcBackspace.visibility = View.VISIBLE
        funcClear.visibility = View.VISIBLE
    }

    fun bind(
        isPromptMode: Boolean,
        queryText: String,
        placeholder: String,
        keyboardLayout: KeyboardLayout,
        segLabels: List<String>,
        spaceLabel: String,
        backspaceLabel: String,
        clearLabel: String,
        confirmLabel: String,
        resultLabels: List<String>,
        focusNode: String,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap? = null
    ) {
        keyboardPlate.stageScale = scale
        keyboardPlate.reduceTransparency = appearance.reduceTransparency
        keyboardPlate.highContrast = appearance.highContrast
        keyboardPlate.updateBackdrop(heroBitmap, KB_X, KB_Y, KB_W, KB_H)

        segPlate.stageScale = scale
        segPlate.reduceTransparency = appearance.reduceTransparency
        segPlate.highContrast = appearance.highContrast
        segPlate.updateBackdrop(heroBitmap, SEG_X, SEG_Y, SEG_W, SEG_H)

        val activeSeg = when (keyboardLayout) {
            KeyboardLayout.RU -> 0
            KeyboardLayout.DE -> 1
            KeyboardLayout.NUM -> 2
        }
        for (i in 0 until 3) {
            val t = segTabs[i]
            t.title = segLabels.getOrElse(i) { "" }
            t.segmentSelected = i == activeSeg
            t.tileFocused = focusNode == FocusGraph.segNode(i)
            t.stageScale = scale
            t.highContrast = appearance.highContrast
            t.reduceMotion = appearance.reduceMotion
            t.contentDescription = t.title
        }

        val chars = KeyboardMaps.keysFor(keyboardLayout)
        val cols = KeyboardMaps.COLUMNS
        for (i in 0 until 36) {
            val k = keys[i]
            if (i < chars.size) {
                val row = i / cols
                val col = i % cols
                val focused = focusNode == FocusGraph.keyNode(i)
                k.visibility = View.VISIBLE
                stage.updateNodeRect(k, GRID_X + STEP_X * col, GRID_Y + STEP_Y * row, KEY_SIZE, KEY_SIZE, zOrder = if (focused) 4.2f else 3.6f)
                k.title = chars[i]
                k.stageScale = scale
                k.tileFocused = focused
                k.highContrast = appearance.highContrast
                k.reduceMotion = appearance.reduceMotion
                k.contentDescription = chars[i]
            } else {
                k.visibility = View.GONE
            }
        }

        val bottomY = 812
        val spaceFocused = focusNode == FocusGraph.funcNode(1)
        stage.updateNodeRect(funcSpace, 148, bottomY, 168, 64, zOrder = if (spaceFocused) 4.2f else 3.6f)
        funcSpace.title = spaceLabel.uppercase()
        funcSpace.tileFocused = spaceFocused
        funcSpace.stageScale = scale
        funcSpace.highContrast = appearance.highContrast
        funcSpace.reduceMotion = appearance.reduceMotion
        funcSpace.contentDescription = spaceLabel

        val bsFocused = focusNode == FocusGraph.funcNode(2)
        stage.updateNodeRect(funcBackspace, 332, bottomY, 112, 64, zOrder = if (bsFocused) 4.2f else 3.6f)
        funcBackspace.title = ""
        funcBackspace.tileFocused = bsFocused
        funcBackspace.stageScale = scale
        funcBackspace.highContrast = appearance.highContrast
        funcBackspace.reduceMotion = appearance.reduceMotion
        funcBackspace.contentDescription = backspaceLabel

        val clearFocused = focusNode == FocusGraph.KEY_CLEAR
        stage.updateNodeRect(funcClear, 460, bottomY, 168, 64, zOrder = if (clearFocused) 4.2f else 3.6f)
        funcClear.title = clearLabel.uppercase()
        funcClear.tileFocused = clearFocused
        funcClear.stageScale = scale
        funcClear.highContrast = appearance.highContrast
        funcClear.reduceMotion = appearance.reduceMotion
        funcClear.contentDescription = clearLabel

        if (isPromptMode) {
            stage.updateNodeRect(queryBox, 940, 434, 660, 76, zOrder = 4.0f)
            queryBox.title = if (queryText.isEmpty()) placeholder else queryText
            queryBox.customTextColor = if (queryText.isEmpty()) 0x7AFFFFFF else 0xF5FFFFFF.toInt()
            queryBox.stageScale = scale
            queryBox.tileFocused = focusNode == "query"
            queryBox.highContrast = appearance.highContrast
            queryBox.reduceMotion = appearance.reduceMotion

            confirmPill.visibility = View.VISIBLE
            stage.updateNodeRect(confirmPill, 1130, 568, 280, 68, zOrder = 4.0f)
            confirmPill.glassVirtualX = 1130
            confirmPill.glassVirtualY = 568
            confirmPill.glassVirtualW = 280
            confirmPill.glassVirtualH = 68
            confirmPill.title = confirmLabel
            confirmPill.tileFocused = focusNode == FocusGraph.funcNode(3)
            confirmPill.stageScale = scale
            confirmPill.highContrast = appearance.highContrast
            confirmPill.reduceTransparency = appearance.reduceTransparency
            confirmPill.reduceMotion = appearance.reduceMotion
            confirmPill.bgColor = Theme.BUTTON
            confirmPill.contentDescription = confirmLabel

            results.forEach { it.visibility = View.GONE }
        } else {
            stage.updateNodeRect(queryBox, 740, 206, 1084, 76, zOrder = 4.0f)
            queryBox.title = if (queryText.isEmpty()) placeholder else queryText
            queryBox.customTextColor = if (queryText.isEmpty()) 0x7AFFFFFF else 0xF5FFFFFF.toInt()
            queryBox.stageScale = scale
            queryBox.tileFocused = focusNode == "query"
            queryBox.highContrast = appearance.highContrast
            queryBox.reduceMotion = appearance.reduceMotion

            confirmPill.visibility = View.GONE
            for (i in 0 until 7) {
                val r = results[i]
                if (i < resultLabels.size) {
                    r.visibility = View.VISIBLE
                    r.title = resultLabels[i]
                    r.stageScale = scale
                    r.tileFocused = focusNode == FocusGraph.resultNode(i)
                    r.highContrast = appearance.highContrast
                    r.reduceTransparency = appearance.reduceTransparency
                    r.reduceMotion = appearance.reduceMotion
                    r.bgColor = Theme.BUTTON
                    r.contentDescription = resultLabels[i]
                } else {
                    r.visibility = View.GONE
                }
            }
        }
    }

    companion object {
        private const val KB_X = 116
        private const val KB_Y = 132
        private const val KB_W = 544
        private const val KB_H = 792
        private const val SEG_X = 176
        private const val SEG_Y = 174
        private const val SEG_W = 424
        private const val SEG_H = 54
        private const val GRID_X = 160
        private const val GRID_Y = 262
        private const val STEP_X = 76
        private const val STEP_Y = 82
        private const val KEY_SIZE = 72
    }
}
