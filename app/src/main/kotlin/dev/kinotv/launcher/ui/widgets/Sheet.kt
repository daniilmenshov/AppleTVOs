package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import kotlin.math.ceil

/**
 * Modal glass dialog sheet covering S13 (Browser/Store), S17 (Receiver Error — R4), and S25b (Confirm).
 * Geometry per DESIGN.md M6.0:
 * - Default plate [460, 278, 1000, 454, R=48], bottom = 732 (clears dock top y=784 by 52px).
 * - Centered title (48px), multiline hint (32px), and two buttons 420x84 with 32px gap ([524, 594] & [976, 594]).
 * - Grows upward when large text (125%) or longer text wraps, keeping buttons untouched.
 */
class Sheet(context: Context, private val stage: StageLayout) {
    val scrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    val plate = GlassPlate(context).apply { cornerRadiusVirtual = 48f }
    val title = ClockView.LabelView(context).apply {
        fontWeight = 700
        centered = true
        multiline = true
        maxLines = 2
        textShadow = false
    }
    val hint = ClockView.LabelView(context).apply {
        fontWeight = 400
        centered = true
        multiline = true
        maxLines = 4
        textShadow = false
    }
    val leftBtn = TileView(context).apply { isButton = true; cornerRadiusVirtual = 24f; textSizeVirtual = 30f }
    val rightBtn = TileView(context).apply { isButton = true; cornerRadiusVirtual = 24f; textSizeVirtual = 30f }

    private val measurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 6.8f, fullBleed = true)
        stage.addNode(plate, "plate", 460, 278, 1000, 454, zOrder = 7f)
        stage.addNode(title, "title", 524, 344, 872, 76, zOrder = 7.2f)
        stage.addNode(hint, "hint", 524, 438, 872, 112, zOrder = 7.2f)
        stage.addNode(leftBtn, "cancel", 524, 594, 420, 84, zOrder = 7.2f)
        stage.addNode(rightBtn, "apply", 976, 594, 420, 84, zOrder = 7.2f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        plate.visibility = v
        title.visibility = v
        hint.visibility = v
        leftBtn.visibility = v
        rightBtn.visibility = v
    }

    fun modalViews(): List<View> = listOf(plate, title, hint, leftBtn, rightBtn)

    fun bindS13(
        titleText: String,
        providerText: String,
        openLabel: String,
        cancelLabel: String,
        focusNode: String,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        setVisible(true)
        (leftBtn.layoutParams as StageLayout.LayoutParams).nodeId = "open"
        (rightBtn.layoutParams as StageLayout.LayoutParams).nodeId = "cancel"
        (hint.layoutParams as StageLayout.LayoutParams).nodeId = "provider"
        bindDialog(
            titleText = titleText,
            hintText = providerText,
            leftText = openLabel,
            rightText = cancelLabel,
            leftFocused = focusNode == "open",
            rightFocused = focusNode == "cancel",
            appearance = appearance,
            scale = scale,
            heroBitmap = heroBitmap
        )
    }

    fun bindS17(
        titleText: String,
        hintText: String,
        retryLabel: String,
        closeLabel: String,
        focusNode: String,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        setVisible(true)
        (leftBtn.layoutParams as StageLayout.LayoutParams).nodeId = "retry"
        (rightBtn.layoutParams as StageLayout.LayoutParams).nodeId = "close"
        (hint.layoutParams as StageLayout.LayoutParams).nodeId = "hint"
        bindDialog(
            titleText = titleText,
            hintText = hintText,
            leftText = retryLabel,
            rightText = closeLabel,
            leftFocused = focusNode == "retry",
            rightFocused = focusNode == "close",
            appearance = appearance,
            scale = scale,
            heroBitmap = heroBitmap
        )
    }

    fun bindS25b(
        titleText: String,
        hintText: String,
        cancelLabel: String,
        applyLabel: String,
        focusNode: String,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        setVisible(true)
        (leftBtn.layoutParams as StageLayout.LayoutParams).nodeId = "cancel"
        (rightBtn.layoutParams as StageLayout.LayoutParams).nodeId = "apply"
        (hint.layoutParams as StageLayout.LayoutParams).nodeId = "hint"
        bindDialog(
            titleText = titleText,
            hintText = hintText,
            leftText = cancelLabel,
            rightText = applyLabel,
            leftFocused = focusNode == "cancel",
            rightFocused = focusNode == "apply",
            appearance = appearance,
            scale = scale,
            heroBitmap = heroBitmap
        )
    }

    private fun measureVirtualHeight(text: String, textSizeVirtual: Float, weight: Int, maxLines: Int, widthVirtual: Int): Int {
        if (text.isEmpty()) return 0
        Theme.configureTextPaint(measurePaint, weight, textSizeVirtual, stageScale = 1f)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, measurePaint, widthVirtual.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, Theme.LINE_HEIGHT_MULTIPLIER)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .build()
        return ceil(layout.height.toDouble()).toInt()
    }

    private fun bindDialog(
        titleText: String,
        hintText: String,
        leftText: String,
        rightText: String,
        leftFocused: Boolean,
        rightFocused: Boolean,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?
    ) {
        val fontScale = appearance.effectiveFontScale
        val titleSize = 48f * fontScale
        val hintSize = 32f * fontScale
        val btnTextSize = (30f * fontScale).coerceAtMost(38f)

        val contentX = 524
        val contentW = 872
        val plateX = 460
        val plateW = 1000
        val plateBottom = 732 // strictly <= 752 (clears dock top y=784)
        val btnY = 594
        val btnH = 84
        val btnW = 420
        val btnGap = 32 // 524 + 420 + 32 = 976, 976 + 420 = 1396 (centered at x=960)

        val titleH = measureVirtualHeight(titleText, titleSize, 700, 2, contentW).coerceAtLeast(64)
        val hintH = measureVirtualHeight(hintText, hintSize, 400, 4, contentW).coerceAtLeast(48)

        val topPad = 60
        val titleHintGap = 24
        val hintBtnGap = 42
        val neededTop = btnY - hintBtnGap - hintH - titleHintGap - titleH - topPad
        val plateY = neededTop.coerceIn(140, 278)
        val plateH = plateBottom - plateY

        // Vertically balance title and hint inside the space above buttons
        val availTextTop = plateY + topPad
        val availTextBottom = btnY - hintBtnGap
        val textBlockH = titleH + titleHintGap + hintH
        val titleY = (availTextTop + ((availTextBottom - availTextTop - textBlockH) / 2)).coerceAtLeast(plateY + 40)
        val hintY = titleY + titleH + titleHintGap

        stage.updateNodeRect(plate, plateX, plateY, plateW, plateH)
        stage.updateNodeRect(title, contentX, titleY, contentW, titleH + 8)
        stage.updateNodeRect(hint, contentX, hintY, contentW, hintH + 8)
        stage.updateNodeRect(leftBtn, contentX, btnY, btnW, btnH)
        stage.updateNodeRect(rightBtn, contentX + btnW + btnGap, btnY, btnW, btnH)

        plate.cornerRadiusVirtual = 48f
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, plateX, plateY, plateW, plateH)

        title.text = titleText
        title.stageScale = scale
        title.textSizeVirtual = titleSize
        title.color = Theme.TEXT_PRIMARY

        hint.text = hintText
        hint.stageScale = scale
        hint.textSizeVirtual = hintSize
        hint.color = Theme.TEXT_SECONDARY

        leftBtn.title = leftText
        leftBtn.textSizeVirtual = btnTextSize
        leftBtn.stageScale = scale
        leftBtn.tileFocused = leftFocused
        leftBtn.highContrast = appearance.highContrast
        leftBtn.reduceTransparency = appearance.reduceTransparency
        leftBtn.reduceMotion = appearance.reduceMotion
        leftBtn.bgColor = Theme.BUTTON
        leftBtn.contentDescription = leftText

        rightBtn.title = rightText
        rightBtn.textSizeVirtual = btnTextSize
        rightBtn.stageScale = scale
        rightBtn.tileFocused = rightFocused
        rightBtn.highContrast = appearance.highContrast
        rightBtn.reduceTransparency = appearance.reduceTransparency
        rightBtn.reduceMotion = appearance.reduceMotion
        rightBtn.bgColor = Theme.BUTTON
        rightBtn.contentDescription = rightText
    }
}
