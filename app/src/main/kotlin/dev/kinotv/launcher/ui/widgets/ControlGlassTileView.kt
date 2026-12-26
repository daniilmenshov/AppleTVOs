package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.kinotv.launcher.ui.FocusShadowProvider
import dev.kinotv.launcher.ui.Theme
import kotlin.math.min

/**
 * Independent floating Liquid Glass control used in Control Center S09 (R1).
 * Unfocused: slices SharedGlassBackdrop + adaptive #10141C tint + specular sheen <= 14% + white rim 22-38%.
 * Focused: luminous frosted light glass (0xC7E4F6FF, or solid highContrast white) with dark icon and text.
 */
internal class ControlGlassTileView(
    context: Context,
    private val sharedBackdrop: SharedGlassBackdrop
) : View(context), FocusShadowProvider {

    enum class Style {
        LARGE_SQUARE,
        WIDE_PILL,
        CAPSULE,
        CIRCLE
    }

    var style: Style = Style.CAPSULE
    var title: String = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    var subtitle: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    var icon: Drawable? = null
        set(value) { if (field !== value) { field = value; invalidate() } }
    var cornerRadiusVirtual: Float = 46f
    var virtualRectX: Int = 0
    var virtualRectY: Int = 0
    var virtualW: Int = 0
    var virtualH: Int = 0
    var controlFocused: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var activeTab: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var reduceTransparency: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var highContrast: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var reduceMotion: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var stageScale: Float = 1f
        set(value) { if (field != value) { field = value; invalidate() } }
    var fontScale: Float = 1f
        set(value) { if (field != value) { field = value; invalidate() } }
    var accentIconColor: Int? = null

    override val castsFocusShadow: Boolean
        get() = controlFocused && !highContrast

    override val shadowCornerRadiusVirtual: Float
        get() = cornerRadiusVirtual

    override val shadowCircular: Boolean
        get() = style == Style.CIRCLE

    private val clipPath = Path()
    private val rectF = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var lastShaderH = -1
    private var cachedRim: Shader? = null

    private fun ensureShaders(h: Int) {
        if (h <= 0 || h == lastShaderH) return
        lastShaderH = h
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0x24FFFFFF, 0x08FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x10FFFFFF),
            floatArrayOf(0f, 0.2f, 0.42f, 0.85f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedRim = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0x61FFFFFF, 0x45FFFFFF, 0x38FFFFFF),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        ensureShaders(height)
        val r = if (style == Style.CIRCLE) min(w, h) / 2f else (cornerRadiusVirtual * stageScale).coerceAtMost(min(w, h) / 2f)
        rectF.set(0f, 0f, w, h)

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rectF, r, r, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val useBlur = !reduceTransparency && !highContrast
        val sampledTint = if (useBlur) {
            sharedBackdrop.drawSlice(canvas, virtualRectX + translationX / stageScale, virtualRectY + translationY / stageScale, virtualW, virtualH, rectF)
        } else null

        if (controlFocused) {
            fillPaint.color = if (highContrast || reduceTransparency) Theme.BUTTON_FOCUSED else 0xC7E4F6FF.toInt()
            canvas.drawRect(rectF, fillPaint)
        } else if (activeTab) {
            fillPaint.color = if (highContrast || reduceTransparency) 0xCC4B5568.toInt() else 0x44FFFFFF
            canvas.drawRect(rectF, fillPaint)
            if (useBlur) canvas.drawRect(rectF, sheenPaint)
        } else {
            fillPaint.color = when {
                highContrast -> Theme.GLASS_HIGH_CONTRAST
                reduceTransparency -> Theme.GLASS_SOLID
                sampledTint != null -> sampledTint
                else -> Theme.glassTintForLuminance(0.35f)
            }
            canvas.drawRect(rectF, fillPaint)
            if (useBlur) canvas.drawRect(rectF, sheenPaint)
        }

        val fg = if (controlFocused) Theme.TEXT_ON_LIGHT else Theme.TEXT_PRIMARY
        val subFg = if (controlFocused) 0xCC101728.toInt() else 0xCCD8E2F4.toInt()
        val iconColor = if (controlFocused) Theme.TEXT_ON_LIGHT else (accentIconColor ?: fg)

        when (style) {
            Style.LARGE_SQUARE -> drawLargeSquare(canvas, w, h, fg, iconColor)
            Style.WIDE_PILL -> drawWidePill(canvas, w, h, fg, subFg, iconColor)
            Style.CAPSULE -> drawCapsule(canvas, w, h, fg, iconColor)
            Style.CIRCLE -> drawCircle(canvas, w, h, iconColor)
        }

        canvas.restoreToCount(save)

        // Rim / Focus ring
        val sw = when {
            controlFocused -> (if (highContrast || reduceMotion) 4f else 2f) * stageScale
            activeTab -> 2f * stageScale
            else -> (if (highContrast) 2f else 1.4f) * stageScale
        }.coerceAtLeast(1f)
        val half = sw / 2f
        rimPaint.strokeWidth = sw
        if (controlFocused || activeTab || highContrast) {
            rimPaint.shader = null
            rimPaint.color = when {
                controlFocused -> Theme.FOCUS_STROKE
                activeTab -> 0xB8FFFFFF.toInt()
                else -> 0xA8FFFFFF.toInt()
            }
        } else {
            rimPaint.shader = cachedRim
        }
        rectF.set(half, half, w - half, h - half)
        canvas.drawRoundRect(rectF, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), rimPaint)
    }

    private fun drawLargeSquare(canvas: Canvas, w: Float, h: Float, fg: Int, iconColor: Int) {
        icon?.let { d ->
            // The all-apps mark is the panel's primary action; give it a little more visual weight.
            val side = (h * 0.43f).toInt().coerceAtLeast(24)
            val il = ((w - side) / 2f).toInt()
            val it = (h * 0.19f).toInt()
            d.setTint(iconColor)
            d.setBounds(il, it, il + side, it + side)
            d.draw(canvas)
        }
        titlePaint.color = fg
        titlePaint.typeface = Theme.typeface(if (controlFocused) 700 else 500)
        titlePaint.textAlign = Paint.Align.CENTER
        titlePaint.textSize = (22f * fontScale.coerceAtMost(1.18f) * stageScale).coerceAtLeast(10f)
        val availW = (w - 28f * stageScale).coerceAtLeast(1f)
        val drawn = Theme.ellipsizeText(title, titlePaint, availW)
        canvas.drawText(drawn, w / 2f, Theme.centeredBaseline(h * 0.65f, h * 0.24f, titlePaint), titlePaint)
    }

    private fun drawWidePill(canvas: Canvas, w: Float, h: Float, fg: Int, subFg: Int, iconColor: Int) {
        val padStart = 20f * stageScale
        val iconSide = (h * 0.44f).toInt().coerceAtLeast(18)
        icon?.let { d ->
            d.setTint(iconColor)
            val il = padStart.toInt()
            val it = ((h - iconSide) / 2f).toInt()
            d.setBounds(il, it, il + iconSide, it + iconSide)
            d.draw(canvas)
        }
        val textX = padStart + iconSide + 14f * stageScale
        val availW = (w - textX - 18f * stageScale).coerceAtLeast(1f)
        titlePaint.color = fg
        titlePaint.typeface = Theme.typeface(if (controlFocused) 700 else 500)
        titlePaint.textAlign = Paint.Align.LEFT
        titlePaint.textSize = (21f * fontScale.coerceAtMost(1.15f) * stageScale).coerceAtLeast(10f)
        val sub = subtitle?.takeIf { it.isNotBlank() }
        if (sub != null) {
            val drawnT = Theme.ellipsizeText(title, titlePaint, availW)
            canvas.drawText(drawnT, textX, Theme.centeredBaseline(h * 0.16f, h * 0.36f, titlePaint), titlePaint)
            subPaint.color = subFg
            subPaint.typeface = Theme.typeface(400)
            subPaint.textAlign = Paint.Align.LEFT
            subPaint.textSize = (17f * fontScale.coerceAtMost(1.15f) * stageScale).coerceAtLeast(9f)
            val drawnS = Theme.ellipsizeText(sub, subPaint, availW)
            canvas.drawText(drawnS, textX, Theme.centeredBaseline(h * 0.50f, h * 0.32f, subPaint), subPaint)
        } else {
            val drawnT = Theme.ellipsizeText(title, titlePaint, availW)
            canvas.drawText(drawnT, textX, Theme.centeredBaseline(0f, h, titlePaint), titlePaint)
        }
    }

    private fun drawCapsule(canvas: Canvas, w: Float, h: Float, fg: Int, iconColor: Int) {
        val padStart = 20f * stageScale
        val iconSide = (h * 0.42f).toInt().coerceAtLeast(18)
        icon?.let { d ->
            d.setTint(iconColor)
            val il = padStart.toInt()
            val it = ((h - iconSide) / 2f).toInt()
            d.setBounds(il, it, il + iconSide, it + iconSide)
            d.draw(canvas)
        }
        val textX = padStart + iconSide + 14f * stageScale
        val availW = (w - textX - 18f * stageScale).coerceAtLeast(1f)
        titlePaint.color = fg
        titlePaint.typeface = Theme.typeface(if (controlFocused) 700 else 500)
        titlePaint.textAlign = Paint.Align.LEFT
        titlePaint.textSize = (21f * fontScale.coerceAtMost(1.15f) * stageScale).coerceAtLeast(10f)
        val drawnT = Theme.ellipsizeText(title, titlePaint, availW)
        canvas.drawText(drawnT, textX, Theme.centeredBaseline(0f, h, titlePaint), titlePaint)
    }

    private fun drawCircle(canvas: Canvas, w: Float, h: Float, iconColor: Int) {
        icon?.let { d ->
            val side = (min(w, h) * 0.48f).toInt().coerceAtLeast(16)
            val il = ((w - side) / 2f).toInt()
            val it = ((h - side) / 2f).toInt()
            d.setTint(iconColor)
            d.setBounds(il, it, il + side, it + side)
            d.draw(canvas)
        }
    }
}
