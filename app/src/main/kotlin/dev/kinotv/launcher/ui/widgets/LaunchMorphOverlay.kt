package dev.kinotv.launcher.ui.widgets

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import dev.kinotv.launcher.ui.Motion
import kotlin.math.roundToInt

/**
 * Layer-2 GPU app launch morph overlay: expands a crisp rounded rectangle from the pressed tile's
 * screen rect to fill the entire stage while decaying corner radius to 0f and dispatching the target
 * Activity once at [Motion.LAUNCH_DISPATCH_FRACTION] (42%).
 * Allocates zero bitmaps and resets immediately on cancel/error/resume.
 */
class LaunchMorphOverlay(context: Context) : View(context) {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sourceRect = RectF()
    private val currentRect = RectF()

    private var fillColor: Int = 0xFF132743.toInt()
    private var startRadiusPx: Float = 36f
    private var progress: Float = 0f
    private var dispatched: Boolean = false
    private var animator: ValueAnimator? = null

    var isAnimating: Boolean = false
        private set

    var currentCornerRadius: Float = 0f
        private set

    var currentProgress: Float = 0f
        private set

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
    }

    private fun ensureBounds() {
        if (width <= 0 || height <= 0) {
            val p = parent as? View
            if (p != null && p.width > 0 && p.height > 0) {
                layout(0, 0, p.width, p.height)
            }
        }
    }

    fun start(
        source: RectF,
        startRadiusPx: Float,
        color: Int,
        reduceMotion: Boolean,
        systemAnimatorScale: Float,
        onDispatch: () -> Unit,
        onComplete: (() -> Unit)? = null
    ) {
        resetImmediate()
        ensureBounds()
        if (reduceMotion || systemAnimatorScale <= 0f || width <= 0 || height <= 0) {
            onDispatch()
            onComplete?.invoke()
            return
        }
        sourceRect.set(source)
        this.startRadiusPx = startRadiusPx.coerceAtLeast(0f)
        fillColor = (color and 0x00FFFFFF) or (0xFF shl 24)
        dispatched = false
        isAnimating = true
        visibility = VISIBLE
        applyProgress(0f)

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.LAUNCH_EXPAND_MS
            interpolator = Motion.launchExpandInterpolator
            addUpdateListener { a ->
                val p = a.animatedValue as Float
                applyProgress(p)
                if (!dispatched && p >= Motion.LAUNCH_DISPATCH_FRACTION) {
                    dispatched = true
                    onDispatch()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled) {
                        if (!dispatched) {
                            dispatched = true
                            onDispatch()
                        }
                        onComplete?.invoke()
                    }
                    isAnimating = false
                    animator = null
                    visibility = GONE
                }
            })
        }
        animator = anim
        anim.start()
    }

    /** Deterministic progress driver used by unit tests and frame captures. */
    fun previewFrame(source: RectF, startRadiusPx: Float, color: Int, progress: Float) {
        animator?.cancel()
        animator = null
        ensureBounds()
        sourceRect.set(source)
        this.startRadiusPx = startRadiusPx.coerceAtLeast(0f)
        fillColor = (color and 0x00FFFFFF) or (0xFF shl 24)
        isAnimating = progress in 0f..0.999f
        visibility = VISIBLE
        applyProgress(progress.coerceIn(0f, 1f))
    }

    private fun applyProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
        currentProgress = progress
        val pView = parent as? View
        val targetW = (if (width > 0) width else pView?.width ?: 1920).toFloat().coerceAtLeast(1f)
        val targetH = (if (height > 0) height else pView?.height ?: 1080).toFloat().coerceAtLeast(1f)
        val l = sourceRect.left * (1f - progress)
        val t = sourceRect.top * (1f - progress)
        val r = sourceRect.right + (targetW - sourceRect.right) * progress
        val b = sourceRect.bottom + (targetH - sourceRect.bottom) * progress
        currentRect.set(l, t, r, b)
        currentCornerRadius = startRadiusPx * (1f - progress)
        invalidate()
    }

    fun resetImmediate() {
        animator?.cancel()
        animator = null
        isAnimating = false
        dispatched = false
        progress = 0f
        currentProgress = 0f
        currentCornerRadius = 0f
        visibility = GONE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || currentRect.width() <= 0f || currentRect.height() <= 0f) return
        val alpha = (232f + 23f * progress).roundToInt().coerceIn(0, 255)
        fillPaint.color = Color.argb(alpha, Color.red(fillColor), Color.green(fillColor), Color.blue(fillColor))
        canvas.drawRoundRect(currentRect, currentCornerRadius, currentCornerRadius, fillPaint)

        // Subtle fading specular rim while expanding out of tile bounds
        val rimAlpha = ((1f - progress) * 90f).roundToInt().coerceIn(0, 90)
        if (rimAlpha > 2) {
            rimPaint.strokeWidth = 2f
            rimPaint.color = Color.argb(rimAlpha, 255, 255, 255)
            canvas.drawRoundRect(currentRect, currentCornerRadius, currentCornerRadius, rimPaint)
        }
    }
}
