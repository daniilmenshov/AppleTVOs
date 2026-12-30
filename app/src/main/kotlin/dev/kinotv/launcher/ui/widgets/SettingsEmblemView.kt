package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.launcher.ui.Theme
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Large matte tvOS 26 Settings emblem squircle (440x440, r=84, matching IMG_2608 & IMG_2609).
 * Zero allocations inside onDraw. Supports:
 * - Centered white vector glyph + optional live status dot
 * - Live typography specimen ("Aa") to preview Inter vs local SF Pro
 * - Rounded wallpaper swatch strip behind glyph for Wallpapers & Screensaver
 */
internal class SettingsEmblemView(context: Context) : View(context) {

    var iconDrawable: Drawable? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    var specimenText: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var swatchColors: IntArray? = null
        set(value) {
            field = value
            lastSwatchW = -1
            invalidate()
        }

    var statusDotColor: Int? = null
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
                lastBgH = -1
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

    var cornerRadiusVirtual: Float = 84f

    private val rectF = RectF()
    private val swatchRect = RectF()
    private val clipPath = Path()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private var lastBgH = -1
    private var lastSwatchW = -1

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = (cornerRadiusVirtual * stageScale).coerceAtMost(min(w, h) / 2f)
        rectF.set(0f, 0f, w, h)

        val hi = h.roundToInt()
        if (hi != lastBgH || bgPaint.shader == null) {
            lastBgH = hi
            val topCol = if (highContrast) 0xFF282D37.toInt() else 0xFFB3B6BE.toInt()
            val botCol = if (highContrast) 0xFF1A1E26.toInt() else 0xFF9C9FA8.toInt()
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                topCol, botCol,
                Shader.TileMode.CLAMP
            )
        }

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rectF, r, r, Path.Direction.CW)
        canvas.clipPath(clipPath)

        canvas.drawRect(rectF, bgPaint)

        val swatch = swatchColors
        if (swatch != null && swatch.size >= 2) {
            swatchRect.set(0f, 0f, w, h)
            val wi = width
            if (wi != lastSwatchW || swatchPaint.shader == null) {
                lastSwatchW = wi
                swatchPaint.shader = LinearGradient(
                    0f, 0f, w, h,
                    swatch, null, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(swatchRect, swatchPaint)
            // Soft overlay scrim so white glyph pops clearly over bright swatch colors
            dotPaint.color = 0x18000000
            canvas.drawRect(swatchRect, dotPaint)
        }

        val specimen = specimenText
        if (!specimen.isNullOrEmpty()) {
            textPaint.color = 0xF5FFFFFF.toInt()
            Theme.configureTextPaint(textPaint, 600, 168f, stageScale, minPx = 28f)
            canvas.drawText(specimen, w / 2f, Theme.centeredBaseline(0f, h, textPaint), textPaint)
        } else {
            val icon = iconDrawable
            if (icon != null) {
                val side = (184f * stageScale).coerceAtMost(min(w, h) * 0.50f)
                val ix = (w - side) / 2f
                val iy = (h - side) / 2f
                icon.setTint(0xF5FFFFFF.toInt())
                icon.setBounds(ix.roundToInt(), iy.roundToInt(), (ix + side).roundToInt(), (iy + side).roundToInt())
                icon.draw(canvas)
            }
        }

        val dotCol = statusDotColor
        if (dotCol != null) {
            val dotR = 16f * stageScale
            val cx = w - 48f * stageScale
            val cy = 48f * stageScale
            dotPaint.color = Color.WHITE
            canvas.drawCircle(cx, cy, dotR + 4f * stageScale, dotPaint)
            dotPaint.color = dotCol
            canvas.drawCircle(cx, cy, dotR, dotPaint)
        }

        canvas.restoreToCount(save)

        val sw = (if (highContrast) 3f else 1.25f) * stageScale.coerceAtLeast(1f)
        val half = sw / 2f
        borderPaint.strokeWidth = sw
        borderPaint.color = if (highContrast) 0xCC000000.toInt() else 0x18000000
        rectF.set(half, half, w - half, h - half)
        canvas.drawRoundRect(rectF, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), borderPaint)
    }
}
