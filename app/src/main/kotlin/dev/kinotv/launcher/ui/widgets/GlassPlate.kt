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
import dev.kinotv.launcher.ui.Theme
import kotlin.math.min

/** Local glass sampling from the shared blurred wallpaper, with an inset light-catching rim. */
class GlassPlate(context: Context) : View(context) {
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
                lastShaderH = -1
                invalidate()
            }
        }

    private val clipPath = Path()
    private val rectF = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var lastShaderH = -1
    private var lastShaderContrast = false
    private var lastShaderFocused = false

    private fun ensureShaders(h: Int) {
        if (h <= 0) return
        if (h == lastShaderH && highContrast == lastShaderContrast && focused == lastShaderFocused &&
            rimPaint.shader != null && sheenPaint.shader != null
        ) {
            return
        }
        lastShaderH = h
        lastShaderContrast = highContrast
        lastShaderFocused = focused
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                if (highContrast) 0x16FFFFFF else if (focused) 0x28FFFFFF else 0x18FFFFFF, // <= 14% top sheen
                if (focused) 0x0EFFFFFF else 0x08FFFFFF,
                0x00FFFFFF,
                0x00FFFFFF,
                if (focused) 0x18FFFFFF else 0x0CFFFFFF // subtle bottom catch-light
            ),
            floatArrayOf(0f, 0.18f, 0.36f, 0.86f, 1f),
            Shader.TileMode.CLAMP
        )
        rimPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                when {
                    highContrast -> 0xD0FFFFFF.toInt()
                    focused -> 0xCCFFFFFF.toInt()
                    else -> 0x52FFFFFF // 32%
                },
                when {
                    highContrast -> 0x99FFFFFF.toInt()
                    focused -> 0x99FFFFFF.toInt()
                    else -> 0x32FFFFFF // 20%
                },
                when {
                    highContrast -> 0x66FFFFFF
                    focused -> 0x77FFFFFF
                    else -> 0x1CFFFFFF // 11%
                }
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ensureShaders(h)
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

        ensureShaders(height)

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rectF, r, r, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val material = if (!reduceTransparency && !highContrast && !memoryLowDisableBlur) backdrop else null
        val x = leftVirtual + translationX / stageScale
        val y = topVirtual + translationY / stageScale
        val tint = material?.drawSlice(canvas, x, y, widthVirtual, heightVirtual, rectF)
        if (tint != null) {
            val edge = (8f * stageScale).coerceAtMost(h / 4f)
            val delta = 2f * stageScale
            val rimSave = canvas.save()
            canvas.clipRect(0f, 0f, w, edge)
            material.drawSlice(canvas, x, y + delta / stageScale, widthVirtual, heightVirtual, rectF)
            canvas.restoreToCount(rimSave)
            val bottomSave = canvas.save()
            canvas.clipRect(0f, h - edge, w, h)
            material.drawSlice(canvas, x, y - delta / stageScale, widthVirtual, heightVirtual, rectF)
            canvas.restoreToCount(bottomSave)
            fillPaint.color = if (heightVirtual <= 80) 0x7A101E32 else tint
            canvas.drawRect(rectF, fillPaint)
            canvas.drawRect(rectF, sheenPaint)
        } else {
            fillPaint.shader = null
            fillPaint.color = if (highContrast) Theme.GLASS_HIGH_CONTRAST else Theme.GLASS_SOLID
            canvas.drawRect(rectF, fillPaint)
            if (!highContrast) {
                canvas.drawRect(rectF, sheenPaint)
            }
        }
        canvas.restoreToCount(save)

        // Subtle luminous vertical specular bevel rim (1.5px inset)
        val strokeW = (if (highContrast) 2.5f else 1.5f) * stageScale
        val effectiveStroke = strokeW.coerceAtLeast(1f)
        val half = effectiveStroke / 2f
        val innerR = (r - half).coerceIn(0f, min(w, h) / 2f)
        rectF.set(half, half, w - half, h - half)
        rimPaint.strokeWidth = effectiveStroke
        canvas.drawRoundRect(rectF, innerR, innerR, rimPaint)
    }

}
