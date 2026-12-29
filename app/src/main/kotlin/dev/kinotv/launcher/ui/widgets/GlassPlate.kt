package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import dev.kinotv.launcher.ui.FocusShadowProvider
import dev.kinotv.launcher.ui.Theme
import kotlin.math.min

/**
 * Shared Apple tvOS 26 Liquid Glass v2 plate matching ControlGlassTileView:
 * - Clear refracted SharedGlassBackdrop slice (1.06x lens magnification) when clearGlassMode = true
 * - 45-degree diagonal specular catch-light rim + delicate inner sheen
 * - Ambient & focus shadows via FocusShadowProvider (no muddy hardcoded pill overrides)
 */
class GlassPlate(context: Context) : View(context), FocusShadowProvider {
    internal var backdrop: SharedGlassBackdrop? = null
    private var leftVirtual = 0
    private var topVirtual = 0
    private var widthVirtual = 1
    private var heightVirtual = 1

    var cornerRadiusVirtual: Float = 50f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var stageScale: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var reduceTransparency: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var highContrast: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var memoryLowDisableBlur: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var focused: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                lastShaderW = -1
                lastShaderH = -1
                invalidate()
            }
        }

    /** True for pills/dialogs/panels (Liquid Glass v2); false for deep high-contrast dock bar. */
    var clearGlassMode: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var castsPlateShadow: Boolean = true

    override val castsFocusShadow: Boolean
        get() = focused && !highContrast

    override val castsAmbientShadow: Boolean
        get() = castsPlateShadow && !focused && !highContrast

    override val ambientShadowAlphaMultiplier: Float
        get() = if (heightVirtual <= 80) 0.44f else 0.36f

    override val shadowCornerRadiusVirtual: Float
        get() = cornerRadiusVirtual

    private val clipPath = Path()
    private val rectF = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var lastShaderW = -1
    private var lastShaderH = -1
    private var lastShaderContrast = false
    private var lastShaderFocused = false

    private fun ensureShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w == lastShaderW && h == lastShaderH &&
            highContrast == lastShaderContrast && focused == lastShaderFocused &&
            rimPaint.shader != null && sheenPaint.shader != null
        ) {
            return
        }
        lastShaderW = w
        lastShaderH = h
        lastShaderContrast = highContrast
        lastShaderFocused = focused
        val wf = w.toFloat()
        val hf = h.toFloat()
        sheenPaint.shader = LinearGradient(
            0f, 0f, wf * 0.65f, hf,
            intArrayOf(
                when {
                    highContrast -> 0x16FFFFFF
                    focused -> 0x34FFFFFF
                    else -> 0x1CFFFFFF
                },
                if (focused) 0x12FFFFFF else 0x05FFFFFF,
                0x00FFFFFF,
                0x00FFFFFF,
                if (focused) 0x1CFFFFFF else 0x0FFFFFFF
            ),
            floatArrayOf(0f, 0.24f, 0.50f, 0.84f, 1f),
            Shader.TileMode.CLAMP
        )
        // 45-degree diagonal specular rim light matching ControlGlassTileView
        rimPaint.shader = LinearGradient(
            0f, 0f, wf, hf,
            when {
                highContrast -> intArrayOf(
                    0xD8FFFFFF.toInt(), 0xA8FFFFFF.toInt(), 0x80FFFFFF.toInt(), 0xA8FFFFFF.toInt(), 0xD8FFFFFF.toInt()
                )
                focused -> intArrayOf(
                    0xF5FFFFFF.toInt(), 0xBAFFFFFF.toInt(), 0x99FFFFFF.toInt(), 0xBAFFFFFF.toInt(), 0xECFFFFFF.toInt()
                )
                else -> intArrayOf(
                    0xAAFFFFFF.toInt(), 0x34FFFFFF, 0x1CFFFFFF, 0x40FFFFFF, 0x86FFFFFF.toInt()
                )
            },
            floatArrayOf(0f, 0.25f, 0.50f, 0.77f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ensureShaders(w, h)
    }

    fun updateBackdrop(@Suppress("UNUSED_PARAMETER") heroBitmap: Bitmap?, virtualRectX: Int, virtualRectY: Int, virtualW: Int, virtualH: Int) {
        if (virtualRectX == leftVirtual && virtualRectY == topVirtual &&
            virtualW == widthVirtual && virtualH == heightVirtual) return
        leftVirtual = virtualRectX
        topVirtual = virtualRectY
        widthVirtual = virtualW
        heightVirtual = virtualH
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = (cornerRadiusVirtual * stageScale).coerceAtMost(min(w, h) / 2f)
        rectF.set(0f, 0f, w, h)

        ensureShaders(width, height)

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rectF, r, r, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val material = if (!reduceTransparency && !highContrast && !memoryLowDisableBlur) backdrop else null
        val x = leftVirtual + translationX / stageScale
        val y = topVirtual + translationY / stageScale
        val lens = if (clearGlassMode) 1.06f else 1.0f
        val tint = material?.drawSlice(canvas, x, y, widthVirtual, heightVirtual, rectF, refractScale = lens, clearGlass = clearGlassMode)
        if (tint != null) {
            if (focused && clearGlassMode) {
                fillPaint.color = 0x3AFFFFFF
                canvas.drawRect(rectF, fillPaint)
                canvas.drawRect(rectF, sheenPaint)
            } else {
                fillPaint.color = tint
                canvas.drawRect(rectF, fillPaint)
                // Gentle dark readability veil on larger modal/panel plates while preserving clear glass refraction
                if (clearGlassMode && heightVirtual > 80) {
                    fillPaint.color = 0x260A121C
                    canvas.drawRect(rectF, fillPaint)
                }
                canvas.drawRect(rectF, sheenPaint)
            }
        } else {
            fillPaint.shader = null
            fillPaint.color = when {
                highContrast -> Theme.GLASS_HIGH_CONTRAST
                focused && clearGlassMode -> 0x48FFFFFF
                else -> Theme.GLASS_SOLID
            }
            canvas.drawRect(rectF, fillPaint)
            if (!highContrast) {
                canvas.drawRect(rectF, sheenPaint)
            }
        }
        canvas.restoreToCount(save)

        val strokeW = when {
            highContrast -> 2.5f
            focused -> 2.0f
            else -> 1.35f
        } * stageScale
        val effectiveStroke = strokeW.coerceAtLeast(1f)
        val half = effectiveStroke / 2f
        val innerR = (r - half).coerceIn(0f, min(w, h) / 2f)
        rectF.set(half, half, w - half, h - half)
        rimPaint.strokeWidth = effectiveStroke
        canvas.drawRoundRect(rectF, innerR, innerR, rimPaint)
    }

}
