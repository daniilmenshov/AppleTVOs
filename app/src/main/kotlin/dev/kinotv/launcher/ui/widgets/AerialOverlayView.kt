package dev.kinotv.launcher.ui.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.animation.PathInterpolator
import dev.kinotv.launcher.ui.Theme
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full-bleed Apple tvOS 26 Aerial overlay drawn between the SurfaceView video layer (z=1.0)
 * and the bottom-left clock/date (z=3.0).
 *
 * - Draws a cover backdrop veil while the video decoder prepares, crossfading smoothly to
 *   transparent on the first decoded frame to avoid any black flash.
 * - Renders a soft bottom cinematic legibility scrim so white text stays crisp over bright scenes.
 * - Renders the tvOS 26 bottom-right Aerial category eyebrow and location caption when playing.
 */
class AerialOverlayView(context: Context) : View(context) {
    var stageScale: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var reduceMotion: Boolean = false
    var systemAnimatorScale: Float = 1f
    var highContrast: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                lastGradH = -1
                invalidate()
            }
        }

    var coverBitmap: Bitmap? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    var showLocationCaption: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) {
                    captionAnimator?.cancel()
                    captionAnimator = null
                    captionAlpha = 0f
                }
                invalidate()
            }
        }

    var categoryEyebrow: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var locationTitle: String = ""
        set(value) {
            if (field != value) {
                field = value
                if (value.isNotBlank() && showLocationCaption) {
                    animateCaptionFadeIn()
                }
                invalidate()
            }
        }

    private var coverAlpha: Float = 0f
    private var captionAlpha: Float = 0f
    private var firstFrameRendered: Boolean = false
    private var coverAnimator: ValueAnimator? = null
    private var captionAnimator: ValueAnimator? = null

    private val coverPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val scrimPaint = Paint()
    private val eyebrowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val srcRect = Rect()
    private val dstRect = RectF()
    private var lastGradH = -1

    fun resetForStaticFallback() {
        cancelAnimations()
        firstFrameRendered = false
        coverAlpha = 0f
        captionAlpha = 0f
        showLocationCaption = false
        invalidate()
    }

    fun setVideoPreparing() {
        coverAnimator?.cancel()
        coverAnimator = null
        firstFrameRendered = false
        coverAlpha = 1f
        invalidate()
    }

    fun setVideoFirstFrameRendered(rendered: Boolean) {
        if (!rendered) {
            if (!firstFrameRendered) {
                coverAlpha = 1f
                invalidate()
            }
            return
        }
        if (firstFrameRendered) return
        firstFrameRendered = true
        if (showLocationCaption && locationTitle.isNotBlank()) {
            animateCaptionFadeIn()
        }
        if (reduceMotion || systemAnimatorScale <= 0f) {
            coverAnimator?.cancel()
            coverAnimator = null
            coverAlpha = 0f
            invalidate()
            return
        }
        coverAnimator?.cancel()
        coverAnimator = ValueAnimator.ofFloat(coverAlpha, 0f).apply {
            duration = COVER_FADE_MS
            interpolator = EASE_OUT
            addUpdateListener { anim ->
                coverAlpha = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** Deterministic visual preview state for Robolectric screenshot verification. */
    fun previewPlayingForTest(eyebrow: String, title: String) {
        cancelAnimations()
        firstFrameRendered = true
        coverAlpha = 0f
        showLocationCaption = true
        categoryEyebrow = eyebrow
        locationTitle = title
        captionAlpha = 1f
        invalidate()
    }

    fun cancelAnimations() {
        coverAnimator?.cancel()
        coverAnimator = null
        captionAnimator?.cancel()
        captionAnimator = null
    }

    private fun animateCaptionFadeIn() {
        captionAnimator?.cancel()
        captionAnimator = null
        if (reduceMotion || systemAnimatorScale <= 0f) {
            captionAlpha = 1f
            invalidate()
            return
        }
        captionAlpha = 0f
        captionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CAPTION_FADE_MS
            interpolator = EASE_OUT
            addUpdateListener { anim ->
                captionAlpha = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Zero-black-flash cover veil while hardware video decoder prepares.
        val bmp = coverBitmap
        if (coverAlpha > 0.001f && bmp != null && !bmp.isRecycled) {
            coverPaint.alpha = (coverAlpha.coerceIn(0f, 1f) * 255f).roundToInt()
            drawCenterCrop(canvas, bmp, w, h, coverPaint)
        }

        // 2. Soft cinematic bottom legibility gradient (bottom 34%).
        val gradTop = h * 0.66f
        if (lastGradH != height || scrimPaint.shader == null) {
            lastGradH = height
            val colors = if (highContrast) {
                intArrayOf(0x00000000, 0x3A000000, 0x8C000000.toInt())
            } else {
                intArrayOf(0x00000000, 0x1C000000, 0x52000000)
            }
            scrimPaint.shader = LinearGradient(
                0f, gradTop, 0f, h,
                colors,
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, gradTop, w, h, scrimPaint)

        // 3. Bottom-right tvOS 26 Aerial category eyebrow & location title (hidden on static fallback).
        if (!showLocationCaption || locationTitle.isBlank() || captionAlpha <= 0.001f) return

        val s = stageScale.coerceAtLeast(0.1f)
        val rightEdge = w - 110f * s
        val maxWidth = 760f * s
        val alphaInt = (captionAlpha.coerceIn(0f, 1f) * 255f).roundToInt()

        val eyebrowText = categoryEyebrow.trim().uppercase(Locale.getDefault())
        if (eyebrowText.isNotEmpty()) {
            Theme.configureTextPaint(
                eyebrowPaint,
                weight = 600,
                textSizeVirtual = 22f,
                stageScale = s
            )
            eyebrowPaint.textAlign = Paint.Align.RIGHT
            eyebrowPaint.letterSpacing = 0.08f
            eyebrowPaint.color = 0xB8FFFFFF.toInt()
            eyebrowPaint.alpha = (0xB8 * captionAlpha.coerceIn(0f, 1f)).roundToInt()
            if (!highContrast) {
                eyebrowPaint.setShadowLayer(8f * s, 0f, 2f * s, 0x66000000)
            } else {
                eyebrowPaint.clearShadowLayer()
            }
            val clippedEyebrow = TextUtils.ellipsize(eyebrowText, eyebrowPaint, maxWidth, TextUtils.TruncateAt.END).toString()
            canvas.drawText(clippedEyebrow, rightEdge, 924f * s, eyebrowPaint)
        }

        Theme.configureTextPaint(
            titlePaint,
            weight = 500,
            textSizeVirtual = 32f,
            stageScale = s
        )
        titlePaint.textAlign = Paint.Align.RIGHT
        titlePaint.letterSpacing = -0.01f
        titlePaint.color = 0xF2FFFFFF.toInt()
        titlePaint.alpha = ((0xF2 * alphaInt) / 255).coerceIn(0, 255)
        if (!highContrast) {
            titlePaint.setShadowLayer(10f * s, 0f, 2f * s, 0x66000000)
        } else {
            titlePaint.clearShadowLayer()
        }
        val clippedTitle = TextUtils.ellipsize(locationTitle, titlePaint, maxWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(clippedTitle, rightEdge, 972f * s, titlePaint)
    }

    private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap, dstW: Float, dstH: Float, paint: Paint) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = maxOf(dstW / bw, dstH / bh)
        val cropW = (dstW / scale).roundToInt().coerceIn(1, bmp.width)
        val cropH = (dstH / scale).roundToInt().coerceIn(1, bmp.height)
        val left = ((bmp.width - cropW) / 2).coerceAtLeast(0)
        val top = ((bmp.height - cropH) / 2).coerceAtLeast(0)
        srcRect.set(left, top, left + cropW, top + cropH)
        dstRect.set(0f, 0f, dstW, dstH)
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)
    }

    companion object {
        private const val COVER_FADE_MS = 420L
        private const val CAPTION_FADE_MS = 360L
        private val EASE_OUT = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    }
}
