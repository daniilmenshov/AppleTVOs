package dev.kinotv.launcher.ui.widgets

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.launcher.ui.Motion
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Layer-2 GPU tile-layer expansion overlay used for internal screen transitions (240–300 ms).
 * Dispatches [onDispatch] synchronously before frame 0 (never deferred to animation progress,
 * never re-fired on cancel/end). Allocates zero bitmaps and clears drawable/bitmap references
 * immediately on reset or completion.
 */
class LaunchMorphOverlay(context: Context) : View(context) {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clipPath = Path()
    private val sourceRect = RectF()
    private val currentRect = RectF()
    private val drawRect = RectF()
    private val savedDrawableBounds = Rect()

    private var fillColor: Int = 0xFF132743.toInt()
    private var startRadiusPx: Float = 36f
    private var progress: Float = 0f
    private var dispatched: Boolean = false
    private var animator: ValueAnimator? = null
    private var tileBitmap: Bitmap? = null
    private var tileDrawable: Drawable? = null
    private var tileIsBanner: Boolean = false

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
        onDispatch: () -> Unit = {},
        onComplete: (() -> Unit)? = null,
        iconBitmap: Bitmap? = null,
        iconDrawable: Drawable? = null,
        isBannerDrawable: Boolean = false
    ) {
        resetImmediate()
        ensureBounds()
        var dispatchedLocally = false
        fun dispatchOnce() {
            if (!dispatchedLocally) {
                dispatchedLocally = true
                dispatched = true
                onDispatch()
            }
        }
        if (reduceMotion || systemAnimatorScale <= 0f || width <= 0 || height <= 0) {
            dispatchOnce()
            onComplete?.invoke()
            return
        }
        sourceRect.set(source)
        this.startRadiusPx = startRadiusPx.coerceAtLeast(0f)
        fillColor = (color and 0x00FFFFFF) or (0xFF shl 24)
        tileBitmap = iconBitmap
        tileDrawable = iconDrawable
        tileIsBanner = isBannerDrawable
        isAnimating = true
        visibility = VISIBLE
        applyProgress(0f)

        // Dispatch synchronously before frame 0 so launch/transition never waits for animation progress.
        dispatchOnce()

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.LAUNCH_EXPAND_MS
            interpolator = Motion.launchExpandInterpolator
            addUpdateListener { a ->
                val p = a.animatedValue as Float
                applyProgress(p)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    tileBitmap = null
                    tileDrawable = null
                    tileIsBanner = false
                    isAnimating = false
                    animator = null
                    visibility = GONE
                    if (!canceled) {
                        onComplete?.invoke()
                    }
                }
            })
        }
        animator = anim
        anim.start()
    }

    /** Deterministic progress driver used by unit tests and frame captures. */
    fun previewFrame(
        source: RectF,
        startRadiusPx: Float,
        color: Int,
        progress: Float,
        iconBitmap: Bitmap? = null,
        iconDrawable: Drawable? = null,
        isBannerDrawable: Boolean = false
    ) {
        animator?.cancel()
        animator = null
        ensureBounds()
        sourceRect.set(source)
        this.startRadiusPx = startRadiusPx.coerceAtLeast(0f)
        fillColor = (color and 0x00FFFFFF) or (0xFF shl 24)
        tileBitmap = iconBitmap
        tileDrawable = iconDrawable
        tileIsBanner = isBannerDrawable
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
        tileBitmap = null
        tileDrawable = null
        tileIsBanner = false
        progress = 0f
        currentProgress = 0f
        currentCornerRadius = 0f
        visibility = GONE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE || currentRect.width() <= 0f || currentRect.height() <= 0f) return
        val cardFade = if (progress <= 0.45f) 1f else (1f - ((progress - 0.45f) / 0.55f)).coerceIn(0f, 1f)
        val bgAlpha = (242f * cardFade).roundToInt().coerceIn(0, 255)
        val artAlpha = (255f * (1f - progress * 0.85f)).roundToInt().coerceIn(0, 255)

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(currentRect, currentCornerRadius, currentCornerRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        fillPaint.color = Color.argb(bgAlpha, Color.red(fillColor), Color.green(fillColor), Color.blue(fillColor))
        canvas.drawRect(currentRect, fillPaint)

        val bmp = tileBitmap
        val drawable = tileDrawable
        if (bmp != null && !bmp.isRecycled && artAlpha > 2) {
            val cw = currentRect.width()
            val ch = currentRect.height()
            if ((tileIsBanner || bmp.width > bmp.height * 1.15f) && bmp.width > 0 && bmp.height > 0) {
                val scale = max(cw / bmp.width.toFloat(), ch / bmp.height.toFloat())
                val dw = bmp.width * scale
                val dh = bmp.height * scale
                drawRect.set(
                    currentRect.centerX() - dw / 2f,
                    currentRect.centerY() - dh / 2f,
                    currentRect.centerX() + dw / 2f,
                    currentRect.centerY() + dh / 2f
                )
            } else {
                val side = min(cw, ch) * 0.46f
                drawRect.set(
                    currentRect.centerX() - side / 2f,
                    currentRect.centerY() - side / 2f,
                    currentRect.centerX() + side / 2f,
                    currentRect.centerY() + side / 2f
                )
            }
            bitmapPaint.alpha = artAlpha
            canvas.drawBitmap(bmp, null, drawRect, bitmapPaint)
        } else if (drawable != null && artAlpha > 2) {
            savedDrawableBounds.set(drawable.bounds)
            val prevAlpha = drawable.alpha
            drawable.alpha = artAlpha
            val iw = drawable.intrinsicWidth.toFloat()
            val ih = drawable.intrinsicHeight.toFloat()
            if ((drawable is BitmapDrawable || tileIsBanner || (iw > 0f && ih > 0f && iw > ih * 1.15f)) &&
                iw > 0f && ih > 0f
            ) {
                val scale = max(currentRect.width() / iw, currentRect.height() / ih)
                val dw = iw * scale
                val dh = ih * scale
                val il = (currentRect.centerX() - dw / 2f).roundToInt()
                val it = (currentRect.centerY() - dh / 2f).roundToInt()
                drawable.setBounds(il, it, (il + dw).roundToInt(), (it + dh).roundToInt())
            } else {
                val side = (min(currentRect.width(), currentRect.height()) * 0.42f).roundToInt().coerceAtLeast(1)
                val il = (currentRect.centerX() - side / 2f).roundToInt()
                val it = (currentRect.centerY() - side / 2f).roundToInt()
                drawable.setBounds(il, it, il + side, it + side)
            }
            drawable.draw(canvas)
            drawable.bounds = savedDrawableBounds
            drawable.alpha = prevAlpha
        }
        canvas.restoreToCount(save)

        // Subtle fading specular rim while expanding out of tile bounds
        val rimAlpha = ((1f - progress) * 90f).roundToInt().coerceIn(0, 90)
        if (rimAlpha > 2) {
            rimPaint.strokeWidth = 2f
            rimPaint.color = Color.argb(rimAlpha, 255, 255, 255)
            canvas.drawRoundRect(currentRect, currentCornerRadius, currentCornerRadius, rimPaint)
        }
    }
}
