package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.kinotv.launcher.ui.FocusShadowProvider
import dev.kinotv.launcher.ui.Theme
import kotlin.math.min

/**
 * Independent floating Apple tvOS 26 Liquid Glass control used in Control Center S09 (R1).
 * - Unfocused: clear refracted SharedGlassBackdrop slice (1.04x lens magnification) + vivid light tint +
 *   diagonal 45-deg specular rim + soft ambient drop shadow.
 * - Active header tab: luminous pure white circle with crisp dark glyph (matches Apple tvOS 26).
 * - Focused: pure luminous frosted white glass with crisp dark icon/text and smooth elevation shadow.
 * - Supports 2-line StaticLayout text wrapping in pills and capsules so RU/DE titles never truncate harshly.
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
    var cornerRadiusVirtual: Float = 48f
    var virtualRectX: Int = 0
    var virtualRectY: Int = 0
    var virtualW: Int = 0
    var virtualH: Int = 0
    var controlFocused: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var activeTab: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var iconBadgeBackdrop: Boolean = false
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

    override val castsAmbientShadow: Boolean
        get() = !controlFocused && !highContrast

    override val ambientShadowAlphaMultiplier: Float
        get() = if (activeTab) 0.50f else 0.44f

    override val shadowCornerRadiusVirtual: Float
        get() = cornerRadiusVirtual

    override val shadowCircular: Boolean
        get() = style == Style.CIRCLE

    private val clipPath = Path()
    private val rectF = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var lastShaderW = -1
    private var lastShaderH = -1
    private var cachedRim: Shader? = null

    private fun ensureShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == lastShaderW && h == lastShaderH)) return
        lastShaderW = w
        lastShaderH = h
        val wf = w.toFloat()
        val hf = h.toFloat()
        // Subtle Apple Liquid Glass inner sheen (delicate top-left highlight + faint bottom reflection)
        sheenPaint.shader = LinearGradient(
            0f, 0f, wf * 0.65f, hf,
            intArrayOf(0x1CFFFFFF, 0x05FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x0FFFFFFF),
            floatArrayOf(0f, 0.24f, 0.50f, 0.84f, 1f),
            Shader.TileMode.CLAMP
        )
        // Diagonal 45-degree specular rim light (bright top-left & bottom-right catch-lights, quiet mid-edges)
        cachedRim = LinearGradient(
            0f, 0f, wf, hf,
            intArrayOf(0xAAFFFFFF.toInt(), 0x34FFFFFF, 0x1CFFFFFF, 0x40FFFFFF, 0x86FFFFFF.toInt()),
            floatArrayOf(0f, 0.25f, 0.50f, 0.77f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        ensureShaders(width, height)
        val r = if (style == Style.CIRCLE) min(w, h) / 2f else (cornerRadiusVirtual * stageScale).coerceAtMost(min(w, h) / 2f)
        rectF.set(0f, 0f, w, h)

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rectF, r, r, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val useBlur = !reduceTransparency && !highContrast
        val isLuminousLight = controlFocused || activeTab
        val sampledTint = if (useBlur && !isLuminousLight) {
            sharedBackdrop.drawSlice(
                canvas,
                virtualRectX + translationX / stageScale,
                virtualRectY + translationY / stageScale,
                virtualW,
                virtualH,
                rectF,
                refractScale = 1.06f,
                clearGlass = true
            )
        } else null

        if (controlFocused) {
            fillPaint.color = if (highContrast || reduceTransparency) Theme.BUTTON_FOCUSED else 0xECFFFFFF.toInt()
            canvas.drawRect(rectF, fillPaint)
        } else if (activeTab) {
            // Apple tvOS 26 active Control Center tab in header: crisp bright white circle with dark glyph
            fillPaint.color = 0xF5FFFFFF.toInt()
            canvas.drawRect(rectF, fillPaint)
        } else {
            fillPaint.color = when {
                highContrast -> Theme.GLASS_HIGH_CONTRAST
                reduceTransparency -> Theme.GLASS_SOLID
                sampledTint != null -> sampledTint
                else -> 0x3A0C141E
            }
            canvas.drawRect(rectF, fillPaint)
            if (useBlur) canvas.drawRect(rectF, sheenPaint)
        }

        val fg = if (isLuminousLight) Theme.TEXT_ON_LIGHT else Theme.TEXT_PRIMARY
        val subFg = if (isLuminousLight) 0xB8101728.toInt() else 0xC4E4ECF7.toInt()
        val iconColor = if (isLuminousLight) Theme.TEXT_ON_LIGHT else (accentIconColor ?: fg)

        when (style) {
            Style.LARGE_SQUARE -> drawLargeSquare(canvas, w, h, fg, iconColor)
            Style.WIDE_PILL -> drawWidePill(canvas, w, h, fg, subFg, iconColor)
            Style.CAPSULE -> drawCapsule(canvas, w, h, fg, iconColor)
            Style.CIRCLE -> drawCircle(canvas, w, h, iconColor)
        }

        canvas.restoreToCount(save)

        // Specular Rim / Focus ring
        val sw = when {
            controlFocused -> (if (highContrast || reduceMotion) 4f else 1.8f) * stageScale
            activeTab -> (if (highContrast) 2.5f else 1.2f) * stageScale
            else -> (if (highContrast) 2f else 1.35f) * stageScale
        }.coerceAtLeast(1f)
        val half = sw / 2f
        rimPaint.strokeWidth = sw
        if (controlFocused || activeTab || highContrast) {
            rimPaint.shader = null
            rimPaint.color = when {
                controlFocused -> Theme.FOCUS_STROKE
                activeTab -> 0xFFFFFFFF.toInt()
                else -> 0xA8FFFFFF.toInt()
            }
        } else {
            rimPaint.shader = cachedRim
        }
        rectF.set(half, half, w - half, h - half)
        canvas.drawRoundRect(rectF, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), rimPaint)
    }

    private fun drawLargeSquare(canvas: Canvas, w: Float, h: Float, fg: Int, iconColor: Int) {
        val sub = subtitle?.takeIf { it.isNotBlank() }
        icon?.let { d ->
            val ratio = if (sub != null) 0.44f else 0.54f
            val side = (h * ratio).toInt().coerceAtLeast(24)
            val il = ((w - side) / 2f).toInt()
            val it = (h * 0.13f).toInt()
            d.setTint(iconColor)
            d.setBounds(il, it, il + side, it + side)
            d.draw(canvas)
        }
        titlePaint.color = fg
        titlePaint.typeface = Theme.typeface(if (controlFocused) 600 else 500)
        titlePaint.textAlign = Paint.Align.CENTER
        titlePaint.textSize = (25f * fontScale.coerceAtMost(1.16f) * stageScale).coerceAtLeast(10f)
        val availW = (w - 30f * stageScale).coerceAtLeast(1f)
        val drawn = Theme.ellipsizeText(title, titlePaint, availW)
        if (sub != null) {
            canvas.drawText(drawn, w / 2f, Theme.centeredBaseline(h * 0.60f, h * 0.16f, titlePaint), titlePaint)
            subPaint.color = if (controlFocused) 0xB8101728.toInt() else 0xC4E4ECF7.toInt()
            subPaint.typeface = Theme.typeface(400)
            subPaint.textAlign = Paint.Align.CENTER
            subPaint.textSize = (18.5f * fontScale.coerceAtMost(1.12f) * stageScale).coerceAtLeast(9f)
            val drawnS = Theme.ellipsizeText(sub, subPaint, availW)
            canvas.drawText(drawnS, w / 2f, Theme.centeredBaseline(h * 0.76f, h * 0.14f, subPaint), subPaint)
        } else {
            canvas.drawText(drawn, w / 2f, Theme.centeredBaseline(h * 0.70f, h * 0.22f, titlePaint), titlePaint)
        }
    }

    private fun drawWidePill(canvas: Canvas, w: Float, h: Float, fg: Int, subFg: Int, iconColor: Int) {
        val padStart = 20f * stageScale
        val badgeD = h * 0.50f
        val iconSide = (if (iconBadgeBackdrop) badgeD * 0.64f else h * 0.44f).toInt().coerceAtLeast(18)
        val iconCenterX = padStart + (if (iconBadgeBackdrop) badgeD / 2f else iconSide / 2f)
        if (iconBadgeBackdrop) {
            badgePaint.color = if (controlFocused) 0x1A101728 else 0x33FFFFFF
            canvas.drawCircle(iconCenterX, h / 2f, badgeD / 2f, badgePaint)
        }
        icon?.let { d ->
            d.setTint(iconColor)
            val il = (iconCenterX - iconSide / 2f).toInt()
            val it = ((h - iconSide) / 2f).toInt()
            d.setBounds(il, it, il + iconSide, it + iconSide)
            d.draw(canvas)
        }
        val textX = padStart + (if (iconBadgeBackdrop) badgeD else iconSide.toFloat()) + 12f * stageScale
        val availW = (w - textX - 14f * stageScale).coerceAtLeast(1f)
        titlePaint.color = fg
        titlePaint.typeface = Theme.typeface(if (controlFocused) 600 else 500)
        titlePaint.textAlign = Paint.Align.LEFT
        titlePaint.textSize = (22f * fontScale.coerceAtMost(1.14f) * stageScale).coerceAtLeast(10f)
        val sub = subtitle?.takeIf { it.isNotBlank() }
        if (sub != null) {
            val drawnT = Theme.ellipsizeText(title, titlePaint, availW)
            canvas.drawText(drawnT, textX, Theme.centeredBaseline(h * 0.17f, h * 0.34f, titlePaint), titlePaint)
            subPaint.color = subFg
            subPaint.typeface = Theme.typeface(400)
            subPaint.textAlign = Paint.Align.LEFT
            subPaint.textSize = (19f * fontScale.coerceAtMost(1.14f) * stageScale).coerceAtLeast(9f)
            val drawnS = Theme.ellipsizeText(sub, subPaint, availW)
            canvas.drawText(drawnS, textX, Theme.centeredBaseline(h * 0.49f, h * 0.32f, subPaint), subPaint)
        } else {
            drawWrappedLabel(canvas, title, textX, availW, h)
        }
    }

    private fun drawCapsule(canvas: Canvas, w: Float, h: Float, fg: Int, iconColor: Int) {
        val padStart = 20f * stageScale
        val iconSide = (h * 0.43f).toInt().coerceAtLeast(18)
        icon?.let { d ->
            d.setTint(iconColor)
            val il = padStart.toInt()
            val it = ((h - iconSide) / 2f).toInt()
            d.setBounds(il, it, il + iconSide, it + iconSide)
            d.draw(canvas)
        }
        val textX = padStart + iconSide + 12f * stageScale
        val availW = (w - textX - 14f * stageScale).coerceAtLeast(1f)
        titlePaint.color = fg
        titlePaint.typeface = Theme.typeface(if (controlFocused) 600 else 500)
        titlePaint.textAlign = Paint.Align.LEFT
        titlePaint.textSize = (22f * fontScale.coerceAtMost(1.14f) * stageScale).coerceAtLeast(10f)
        drawWrappedLabel(canvas, title, textX, availW, h)
    }

    private fun drawWrappedLabel(canvas: Canvas, text: String, x: Float, availW: Float, h: Float) {
        if (text.isEmpty()) return
        val measured = titlePaint.measureText(text)
        if (measured <= availW) {
            canvas.drawText(text, x, Theme.centeredBaseline(0f, h, titlePaint), titlePaint)
            return
        }
        // Single-word labels (e.g. "Einstellungen") smoothly shrink to stay on one crisp unbroken line
        if (!text.contains(' ') && !text.contains('-')) {
            val fittedSize = (titlePaint.textSize * (availW / measured)).coerceAtLeast(13f * stageScale)
            titlePaint.textSize = fittedSize
            val drawn = Theme.ellipsizeText(text, titlePaint, availW)
            canvas.drawText(drawn, x, Theme.centeredBaseline(0f, h, titlePaint), titlePaint)
            return
        }
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, titlePaint, availW.toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.06f)
            .setIncludePad(false)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        val dy = ((h - layout.height) / 2f).coerceAtLeast(2f * stageScale)
        val save = canvas.save()
        canvas.translate(x, dy)
        layout.draw(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawCircle(canvas: Canvas, w: Float, h: Float, iconColor: Int) {
        icon?.let { d ->
            val ratio = if (activeTab) 0.54f else 0.48f
            val side = (min(w, h) * ratio).toInt().coerceAtLeast(16)
            val il = ((w - side) / 2f).toInt()
            val it = ((h - side) / 2f).toInt()
            d.setTint(iconColor)
            d.setBounds(il, it, il + side, it + side)
            d.draw(canvas)
        }
    }
}
