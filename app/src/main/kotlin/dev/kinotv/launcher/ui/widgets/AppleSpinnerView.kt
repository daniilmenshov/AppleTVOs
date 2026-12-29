package dev.kinotv.launcher.ui.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure Canvas 8-spoke Apple tvOS activity indicator (UIActivityIndicatorView, IMG_2611.png).
 * - 8 rounded radial spokes spaced 45° apart with stepped clockwise opacity trail.
 * - Zero allocations in onDraw; respects reduceMotion and systemAnimatorScale.
 * - Automatically stops animating when hidden or detached from window.
 */
class AppleSpinnerView(context: Context) : View(context) {

    var spinnerColor: Int = Color.WHITE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var reduceMotion: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (value) stop()
                invalidate()
            }
        }

    var systemAnimatorScale: Float = 1f

    private var step: Int = 0
    private var animator: ValueAnimator? = null
    private val spokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val alphas = floatArrayOf(1.00f, 0.85f, 0.68f, 0.54f, 0.42f, 0.30f, 0.20f, 0.12f)
    private val cosTable = FloatArray(8) { i ->
        val rad = Math.toRadians(i * 45.0 - 90.0)
        cos(rad).toFloat()
    }
    private val sinTable = FloatArray(8) { i ->
        val rad = Math.toRadians(i * 45.0 - 90.0)
        sin(rad).toFloat()
    }

    fun start() {
        if (reduceMotion || systemAnimatorScale <= 0f || visibility != VISIBLE) {
            stop()
            return
        }
        if (animator?.isRunning == true) return
        animator?.cancel()
        animator = ValueAnimator.ofInt(0, 8).apply {
            duration = CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val next = (anim.animatedValue as Int) % 8
                if (next != step) {
                    step = next
                    invalidate()
                }
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
    }

    /** Deterministic frame step for screenshot & unit tests. */
    fun previewStep(stepIndex: Int) {
        stop()
        step = ((stepIndex % 8) + 8) % 8
        invalidate()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            stop()
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val d = min(width, height).toFloat()
        if (d <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val r = d / 2f
        val innerR = r * 0.46f
        val outerR = r * 0.90f
        spokePaint.strokeWidth = (d * 0.115f).coerceAtLeast(1.8f)

        val baseR = Color.red(spinnerColor)
        val baseG = Color.green(spinnerColor)
        val baseB = Color.blue(spinnerColor)
        val baseA = Color.alpha(spinnerColor)

        for (i in 0 until 8) {
            val trailIdx = (step - i + 8) % 8
            val alpha = (baseA * alphas[trailIdx]).toInt().coerceIn(0, 255)
            spokePaint.color = Color.argb(alpha, baseR, baseG, baseB)
            val ux = cosTable[i]
            val uy = sinTable[i]
            canvas.drawLine(
                cx + ux * innerR,
                cy + uy * innerR,
                cx + ux * outerR,
                cy + uy * outerR,
                spokePaint
            )
        }
    }

    companion object {
        const val CYCLE_MS = 800L
    }
}
