package dev.kinotv.launcher.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.min

interface FocusShadowProvider {
    val castsFocusShadow: Boolean
    val castsAmbientShadow: Boolean get() = false
    val shadowCornerRadiusVirtual: Float
    val shadowCircular: Boolean get() = false
    val focusShadowAlphaMultiplier: Float get() = 1f
    val ambientShadowAlphaMultiplier: Float get() = 0.42f
    val shadowElevationScale: Float get() = 1f
}

class FocusRing {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Theme.FOCUS_STROKE
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Theme.SHADOW_COLOR
    }

    private val rectF = RectF()

    fun strokeWidthVirtual(highContrast: Boolean, reduceMotion: Boolean): Float =
        if (highContrast || reduceMotion) 4f else 1.5f

    fun drawShadow(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        scale: Float,
        alphaMultiplier: Float = 1f,
        circular: Boolean = false,
        elevationScale: Float = 1f
    ) {
        val w = right - left
        val h = bottom - top
        if (w <= 0f || h <= 0f || alphaMultiplier <= 0.01f) return
        val baseR = if (circular) min(w, h) / 2f else radius.coerceAtMost(min(w, h) / 2f)
        // Smooth 6-layer feathered elevation drop shadow without BlurMaskFilter or saveLayer (API 28 safe)
        val spreads = floatArrayOf(20f, 15f, 11f, 7.5f, 4.5f, 2f)
        val offsetsY = floatArrayOf(24f, 19f, 15f, 11f, 8f, 5f)
        val alphas = intArrayOf(0x09, 0x0B, 0x0E, 0x11, 0x14, 0x18)
        val elev = elevationScale.coerceAtLeast(0.5f)
        for (i in spreads.indices) {
            val spread = spreads[i] * scale * elev
            val offY = offsetsY[i] * scale * elev
            val a = (alphas[i] * alphaMultiplier.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            shadowPaint.color = a shl 24
            val l = left - spread
            val t = top + offY - spread * 0.42f
            val r = right + spread
            val b = bottom + offY + spread * 0.68f
            if (circular) {
                val cx = (l + r) / 2f
                val cy = (t + b) / 2f
                val rad = min(r - l, b - t) / 2f
                canvas.drawCircle(cx, cy, rad, shadowPaint)
            } else {
                val cr = baseR + spread * 0.5f
                rectF.set(l, t, r, b)
                canvas.drawRoundRect(rectF, cr, cr, shadowPaint)
            }
        }
    }

    /**
     * Lightweight 2-layer soft contact shadow for unfocused floating Liquid Glass controls & profile circles.
     */
    fun drawAmbientShadow(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        scale: Float,
        alphaMultiplier: Float = 0.42f,
        circular: Boolean = false
    ) {
        val w = right - left
        val h = bottom - top
        if (w <= 0f || h <= 0f || alphaMultiplier <= 0.01f) return
        val baseR = if (circular) min(w, h) / 2f else radius.coerceAtMost(min(w, h) / 2f)
        val spreads = floatArrayOf(8f, 3.5f)
        val offsetsY = floatArrayOf(9f, 5f)
        val alphas = intArrayOf(0x16, 0x20)
        for (i in spreads.indices) {
            val spread = spreads[i] * scale
            val offY = offsetsY[i] * scale
            val a = (alphas[i] * alphaMultiplier.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            shadowPaint.color = a shl 24
            val l = left - spread
            val t = top + offY - spread * 0.35f
            val r = right + spread
            val b = bottom + offY + spread * 0.55f
            if (circular) {
                val cx = (l + r) / 2f
                val cy = (t + b) / 2f
                val rad = min(r - l, b - t) / 2f
                canvas.drawCircle(cx, cy, rad, shadowPaint)
            } else {
                val cr = baseR + spread * 0.45f
                rectF.set(l, t, r, b)
                canvas.drawRoundRect(rectF, cr, cr, shadowPaint)
            }
        }
    }

    /**
     * Draws an inset rounded stroke strictly inside [left, top, right, bottom].
     */
    fun drawInsetRing(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        stageScale: Float,
        highContrast: Boolean,
        reduceMotion: Boolean,
        color: Int = Theme.FOCUS_STROKE
    ) {
        val sw = (strokeWidthVirtual(highContrast, reduceMotion) * stageScale).coerceAtLeast(1f)
        val half = sw / 2f
        val maxR = min(right - left, bottom - top) / 2f
        val r = (radius - half).coerceIn(0f, maxR)
        strokePaint.strokeWidth = sw
        strokePaint.color = color
        rectF.set(left + half, top + half, right - half, bottom - half)
        canvas.drawRoundRect(rectF, r, r, strokePaint)
    }
}
