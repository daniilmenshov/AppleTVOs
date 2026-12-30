package dev.kinotv.launcher.ui.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.launcher.R
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.CoverAspect
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.HeroVisualKind
import dev.kinotv.launcher.ui.Motion
import dev.kinotv.launcher.ui.Theme
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Full-bleed background view (z0 wallpaper/showcase/emblem + z1 top/bottom legibility scrims).
 * - Decodes built-in WebP wallpapers & renders studio emblem backdrops off the UI thread as RGB_565 (SPEC §2.1, M6.11a).
 * - Latest-wins generation guard drops stale decodes under rapid focus changes or while frozen.
 * - Holds at most one previous and one current bitmap for crossfade (SPEC §4.1).
 * - Supports freezing the visible composition (including mid-fade blend) when entering Library or overlays.
 * - Falls back smoothly to layered twilight gradient if decode fails or OOM occurs.
 */
class HeroView(
    context: Context,
    private val imageCache: ImageCache = ImageCache(),
    private val iconLoader: AppIconLoader? = null
) : View(context) {

    data class HeroSpec(
        val cacheKey: String,
        val wallpaperId: String,
        val visualKind: HeroVisualKind = HeroVisualKind.WALLPAPER,
        val emblemItem: Item? = null,
        val emblemItemId: ItemId? = null,
        val requestKey: String = cacheKey,
        val localCoverFile: File? = null,
        val localCoverAspect: CoverAspect? = null
    )

    private val appContext = context.applicationContext ?: context
    private var previousBitmap: Bitmap? = null
    private var currentBitmap: Bitmap? = null
    private var previousKey: String = ""
    private var currentKey: String = ""
    private var fadeAlpha: Float = 1f
    private var fadeAnimator: ValueAnimator? = null
    private val loadRequests = WallpaperRequestState()
    private val blurGeneration = AtomicLong(0L)
    private var backdropBlurEnabled = false
    private var backdropFrozen = false
    private var frozenBlendBlurKey: String? = null
    private var libraryMix = 0f

    internal fun setLibraryMix(mix: Float) {
        val value = if (allowGlass) mix.coerceIn(0f, 1f) else 0f
        if (libraryMix != value) {
            libraryMix = value
            invalidate()
        }
    }
    private var allowGlass = true
    internal val glass = SharedGlassBackdrop()
    internal var onGlassChanged: (() -> Unit)? = null

    private fun activeBlurKey(): String = frozenBlendBlurKey ?: currentKey

    private fun syncGlass() {
        val expected = activeBlurKey()
        val hasExpected = allowGlass && blurredBackdropKey == expected
        val next = blurredBackdrop?.takeIf { hasExpected }
        val nextTones = if (next != null) {
            blurredBackdropTones ?: imageCache.getBlurTones(blurCacheKey(expected))
        } else null
        val old = if (frozenBlendBlurKey == null && allowGlass && previousKey.isNotEmpty()) {
            imageCache.get(blurCacheKey(previousKey))
        } else null
        glass.update(next, old, if (frozenBlendBlurKey != null) 1f else fadeAlpha, nextTones)
        onGlassChanged?.invoke()
    }
    private var blurredBackdrop: Bitmap? = null
    private var blurredBackdropKey: String? = null
    private var blurredBackdropTones: FloatArray? = null
    private var pendingBlurKey: String? = null
    private var failedBlurKey: String? = null

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val topScrimPaint = Paint()
    private val bottomScrimPaint = Paint()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private var lastW = 0
    private var lastH = 0

    var onBitmapChanged: ((Bitmap?) -> Unit)? = null
    var onCorruptCover: ((File) -> Unit)? = null

    fun currentHeroBitmap(): Bitmap? = currentBitmap

    fun currentBackdropBitmap(): Bitmap? {
        val blurred = blurredBackdrop
        val expected = activeBlurKey()
        return if (backdropBlurEnabled && blurredBackdropKey == expected && blurred != null && !blurred.isRecycled) {
            blurred
        } else currentBitmap
    }

    val isBackdropBlurEnabled: Boolean get() = backdropBlurEnabled
    val isBackdropFrozen: Boolean get() = backdropFrozen
    val isBackdropBlurReady: Boolean get() = !backdropBlurEnabled || currentBackdropBitmap() !== currentBitmap
    val isMemoryBlurDisabled: Boolean get() = imageCache.blurDisabledDueToMemory

    internal fun currentFadeAlphaForTest(): Float = fadeAlpha
    internal fun currentKeyForTest(): String = currentKey

    /**
     * Freezes or unfreezes the visible backdrop composition (M6.11a).
     * When frozen (e.g. entering Library S04 or overlays), cancels active fade without dropping
     * previousBitmap/fadeAlpha, cancels in-flight loads, and blurs the frozen composite.
     * When unfrozen, resumes any interrupted crossfade smoothly without restarting from zero.
     */
    fun setBackdropFrozen(
        frozen: Boolean,
        reduceMotion: Boolean = false,
        systemAnimatorScale: Float = 1f
    ) {
        if (backdropFrozen == frozen) return
        backdropFrozen = frozen
        if (frozen) {
            fadeAnimator?.cancel()
            fadeAnimator = null
            loadRequests.cancelPending()
            frozenBlendBlurKey = if (previousBitmap != null && fadeAlpha < 0.999f) {
                "frozen:$previousKey|$currentKey|${(fadeAlpha * 100f).toInt()}"
            } else {
                null
            }
            if (allowGlass) ensureBackdropBlur()
            syncGlass()
            invalidate()
        } else {
            val hadFrozenBlend = frozenBlendBlurKey != null
            frozenBlendBlurKey = null
            if (previousBitmap != null && fadeAlpha < 0.999f) {
                val startAlpha = fadeAlpha.coerceIn(0f, 1f)
                val remainingMs = (Motion.HERO_FADE_MS * (1f - startAlpha)).toLong().coerceAtLeast(1L)
                fadeAnimator?.cancel()
                fadeAnimator = Motion.animateOrSnap(
                    from = startAlpha,
                    to = 1f,
                    baseMs = remainingMs,
                    interpolator = Motion.linearInterpolator,
                    reduceMotion = reduceMotion,
                    systemAnimatorScale = systemAnimatorScale,
                    onUpdate = { v ->
                        fadeAlpha = v
                        syncGlass()
                        invalidate()
                    },
                    onEnd = {
                        previousBitmap = null
                        previousKey = ""
                        syncGlass()
                    }
                )
            }
            if (hadFrozenBlend && allowGlass) ensureBackdropBlur()
            syncGlass()
            invalidate()
        }
    }

    /** Enables the cached API 28 friendly blur used by the unified S04 library scene. */
    fun setBackdropBlurEnabled(enabled: Boolean, disableBlur: Boolean = false) {
        val allowed = !disableBlur && !imageCache.blurDisabledDueToMemory
        val next = enabled && allowed
        if (allowGlass != allowed) {
            allowGlass = allowed
            blurGeneration.incrementAndGet()
            pendingBlurKey = null
            failedBlurKey = null
            if (!allowed) {
                blurredBackdrop = null
                blurredBackdropKey = null
                blurredBackdropTones = null
            }
            syncGlass()
        }
        setLibraryMix(if (next) 1f else 0f)
        if (backdropBlurEnabled != next) {
            backdropBlurEnabled = next
            if (next) failedBlurKey = null
        }
        if (allowGlass) ensureBackdropBlur()
        invalidate()
    }

    /** Cancels stale decode/fade work while the launcher is backgrounded or being destroyed. */
    fun cancelPendingWallpaperLoad() {
        loadRequests.cancelPending()
        fadeAnimator?.cancel()
        fadeAnimator = null
        previousBitmap = null
        previousKey = ""
        fadeAlpha = 1f
        frozenBlendBlurKey = null
        blurGeneration.incrementAndGet()
        pendingBlurKey = null
        syncGlass()
        invalidate()
    }

    fun setWallpaper(
        wallpaperId: String,
        reduceMotion: Boolean,
        systemAnimatorScale: Float,
        forceImmediate: Boolean = false
    ) {
        setHeroSpec(
            spec = HeroSpec(
                cacheKey = wallpaperId,
                wallpaperId = wallpaperId,
                visualKind = HeroVisualKind.WALLPAPER
            ),
            reduceMotion = reduceMotion,
            systemAnimatorScale = systemAnimatorScale,
            forceImmediate = forceImmediate
        )
    }

    fun setHeroSpec(
        spec: HeroSpec,
        reduceMotion: Boolean,
        systemAnimatorScale: Float,
        forceImmediate: Boolean = false
    ) {
        if (backdropFrozen && currentBitmap != null && !forceImmediate) return
        val key = spec.cacheKey
        val gen = loadRequests.request(
            key = key,
            currentKey = currentKey,
            hasCurrentBitmap = currentBitmap != null,
            forceImmediate = forceImmediate
        ) ?: return

        val cacheKey = "hero:$key"
        val cached = imageCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            applyLoadedBitmap(key, cached, reduceMotion, systemAnimatorScale, forceImmediate, gen)
            return
        }

        MediaWorkPool.submit {
            if (!loadRequests.isCurrent(gen)) return@submit
            val coverModifiedAtStart = spec.localCoverFile?.lastModified()
            val decoded = HeroBackdropRenderer.render(appContext, spec, iconLoader) { file ->
                if (loadRequests.isCurrent(gen) && file.lastModified() == coverModifiedAtStart) onCorruptCover?.invoke(file)
            }
            // A different wallpaper may have won while decode was running. Never let stale work
            // enter the image cache or reach the main-thread apply callback.
            if (!loadRequests.isCurrent(gen)) {
                decoded?.takeUnless { it.isRecycled }?.recycle()
                return@submit
            }
            if (decoded != null) {
                if (!loadRequests.isCurrent(gen)) {
                    decoded.takeUnless { it.isRecycled }?.recycle()
                    return@submit
                }
                imageCache.put(cacheKey, decoded)
            }
            MediaWorkPool.postMain {
                if (!loadRequests.isCurrent(gen)) return@postMain
                applyLoadedBitmap(key, decoded, reduceMotion, systemAnimatorScale, forceImmediate, gen)
            }
        }
    }

    private fun applyLoadedBitmap(
        wallpaperId: String,
        next: Bitmap?,
        reduceMotion: Boolean,
        systemAnimatorScale: Float,
        forceImmediate: Boolean,
        requestGeneration: Long
    ) {
        loadRequests.complete(requestGeneration)
        if (backdropFrozen && currentBitmap != null && !forceImmediate) return
        if (next == null) {
            currentBitmap = null
            previousBitmap = null
            previousKey = ""
            currentKey = wallpaperId
            frozenBlendBlurKey = null
            syncGlass()
            onBitmapChanged?.invoke(null)
            invalidate()
            return
        }
        fadeAnimator?.cancel()
        previousBitmap = if (forceImmediate) null else currentBitmap
        previousKey = if (previousBitmap != null) currentKey else ""
        currentBitmap = next
        currentKey = wallpaperId
        frozenBlendBlurKey = null
        fadeAlpha = if (previousBitmap == null) 1f else 0f
        syncGlass()
        onBitmapChanged?.invoke(next)
        if (allowGlass) ensureBackdropBlur()

        if (previousBitmap == null || forceImmediate) {
            fadeAlpha = 1f
            invalidate()
        } else {
            fadeAnimator = Motion.animateOrSnap(
                from = 0f,
                to = 1f,
                baseMs = Motion.HERO_FADE_MS,
                interpolator = Motion.linearInterpolator,
                reduceMotion = reduceMotion,
                systemAnimatorScale = systemAnimatorScale,
                onUpdate = { v ->
                    fadeAlpha = v
                    syncGlass()
                    invalidate()
                },
                onEnd = {
                    previousBitmap = null
                    previousKey = ""
                    syncGlass()
                }
            )
        }
    }

    override fun onDetachedFromWindow() {
        cancelPendingWallpaperLoad()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != lastW || h != lastH) {
            lastW = w
            lastH = h
            topScrimPaint.shader = LinearGradient(
                0f, 0f, 0f, h * 0.22f,
                intArrayOf(0x30060B14, 0x10060B14, 0x00060B14),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            bottomScrimPaint.shader = LinearGradient(
                0f, h * 0.46f, 0f, h.toFloat(),
                intArrayOf(0x00060B14, 0x40060B14, 0xA6060B14.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Theme.WINDOW_BG)
        val sourcePrev = previousBitmap?.takeUnless { it.isRecycled }
        val sourceCurr = currentBitmap?.takeUnless { it.isRecycled }
        val expectedBlur = activeBlurKey()
        val texture = blurredBackdrop?.takeIf { allowGlass && blurredBackdropKey == expectedBlur && !it.isRecycled }

        if (texture != null && libraryMix >= 0.999f) {
            // Single-pass draw when fully blurred (fixes prior double-blending bug).
            bitmapPaint.alpha = 255
            drawCenterCrop(canvas, texture)
        } else {
            if (sourcePrev != null && fadeAlpha < 1f) {
                bitmapPaint.alpha = 255
                drawCenterCrop(canvas, sourcePrev)
            }
            if (sourceCurr != null) {
                bitmapPaint.alpha = (fadeAlpha.coerceIn(0f, 1f) * 255f).toInt()
                drawCenterCrop(canvas, sourceCurr)
            }
            if (texture != null && libraryMix > 0f) {
                bitmapPaint.alpha = (libraryMix.coerceIn(0f, 1f) * 255f).toInt()
                drawCenterCrop(canvas, texture)
            }
        }
        // z1 subtle top + bottom scrims preserving vivid wallpaper brightness like R0
        canvas.drawRect(0f, 0f, width.toFloat(), height * 0.22f, topScrimPaint)
        canvas.drawRect(0f, height * 0.46f, width.toFloat(), height.toFloat(), bottomScrimPaint)
        if (backdropBlurEnabled && currentBackdropBitmap() === currentBitmap) {
            // Until the worker finishes (or when memory pressure blocks caching), retain the same
            // wallpaper and soften contrast with a translucent tint instead of dropping the scene.
            fallbackBlurPaint.color = 0x38090F19
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackBlurPaint)
        }
    }

    private val fallbackBlurPaint = Paint()

    private fun ensureBackdropBlur() {
        val source = currentBitmap?.takeUnless { it.isRecycled } ?: return
        val blendTag = frozenBlendBlurKey
        val prevSnap = if (blendTag != null && fadeAlpha < 0.999f) previousBitmap?.takeUnless { it.isRecycled } else null
        val alphaSnap = fadeAlpha.coerceIn(0f, 1f)
        val key = if (prevSnap != null && blendTag != null) blendTag else currentKey
        val isTransientBlend = prevSnap != null && blendTag != null

        val blurred = blurredBackdrop
        if (blurredBackdropKey == key && blurred != null && !blurred.isRecycled) return
        val cacheKey = blurCacheKey(key)
        if (!isTransientBlend) {
            val cached = imageCache.get(cacheKey)
            if (cached != null && !cached.isRecycled) {
                blurredBackdrop = cached
                blurredBackdropKey = key
                blurredBackdropTones = imageCache.getBlurTones(cacheKey)
                syncGlass()
                invalidate()
                return
            }
        }
        if (pendingBlurKey == key || failedBlurKey == key) return

        pendingBlurKey = key
        val generation = blurGeneration.incrementAndGet()
        MediaWorkPool.submit {
            if (blurGeneration.get() != generation || source.isRecycled) return@submit
            val result = computeBlurredBackdrop(source, prevSnap, alphaSnap)
            if (blurGeneration.get() != generation || !allowGlass || activeBlurKey() != key) {
                result?.bitmap?.takeUnless { it.isRecycled }?.recycle()
                return@submit
            }
            if (!isTransientBlend && result != null) {
                imageCache.put(cacheKey, result.bitmap)
                imageCache.putBlurTones(cacheKey, result.tones)
            }
            MediaWorkPool.postMain {
                if (blurGeneration.get() == generation && allowGlass && activeBlurKey() == key) {
                    if (result != null && !result.bitmap.isRecycled) {
                        blurredBackdrop = result.bitmap
                        blurredBackdropKey = key
                        blurredBackdropTones = result.tones
                        failedBlurKey = null
                    } else {
                        failedBlurKey = key
                    }
                    pendingBlurKey = null
                    invalidate()
                    syncGlass()
                    onBitmapChanged?.invoke(currentBitmap)
                } else if (result != null && (isTransientBlend || imageCache.get(cacheKey) !== result.bitmap)) {
                    result.bitmap.takeUnless { it.isRecycled }?.recycle()
                }
            }
        }
    }

    private data class BlurredBackdropResult(val bitmap: Bitmap, val tones: FloatArray)

    private fun computeBlurredBackdrop(
        source: Bitmap,
        previous: Bitmap? = null,
        mixAlpha: Float = 1f
    ): BlurredBackdropResult? {
        return try {
            if (source.width <= 0 || source.height <= 0) return null
            val outW = BLUR_W
            val outH = BLUR_H
            val small = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(small)
            val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)

            fun drawFit(bmp: Bitmap, alpha: Int) {
                val sw = bmp.width.toFloat()
                val sh = bmp.height.toFloat()
                if (sw <= 0f || sh <= 0f) return
                val scale = maxOf(outW / sw, outH / sh)
                val drawW = sw * scale
                val drawH = sh * scale
                val left = (outW - drawW) / 2f
                val top = (outH - drawH) / 2f
                drawPaint.alpha = alpha
                canvas.drawBitmap(bmp, null, RectF(left, top, left + drawW, top + drawH), drawPaint)
            }

            if (previous != null && !previous.isRecycled && mixAlpha < 0.999f) {
                drawFit(previous, 255)
                drawFit(source, (mixAlpha.coerceIn(0f, 1f) * 255f).toInt())
            } else {
                drawFit(source, 255)
            }

            val size = outW * outH
            val borrowed = borrowBlurScratch(size)
            try {
                val pixels = borrowed.pixels
                val scratch = borrowed.scratch
                small.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                repeat(BLUR_PASSES) {
                    blurHorizontalFast(pixels, scratch, outW, outH, radius = BLUR_RADIUS)
                    blurVerticalFast(scratch, pixels, outW, outH, radius = BLUR_RADIUS)
                }
                val tones = SharedGlassBackdrop.computeTonesFromPixels(pixels, outW, outH)
                small.setPixels(pixels, 0, outW, 0, 0, outW, outH)
                BlurredBackdropResult(small, tones)
            } finally {
                releaseBlurScratch(borrowed)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun blurCacheKey(wallpaperId: String): String = "hero-blur:$wallpaperId"

    private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap) {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0 || width <= 0 || height <= 0) return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val vw = width.toFloat()
        val vh = height.toFloat()
        val scale = maxOf(vw / bw, vh / bh)
        val drawW = bw * scale
        val drawH = bh * scale
        val left = (vw - drawW) / 2f
        val top = (vh - drawH) / 2f
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(left, top, left + drawW, top + drawH)
        canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
    }

    companion object {
        private const val FALLBACK_W = 640
        private const val FALLBACK_H = 360
        internal const val BLUR_W = 480
        internal const val BLUR_H = 270
        internal const val BLUR_RADIUS = 5
        internal const val BLUR_PASSES = 2

        private class BlurScratch(val pixels: IntArray, val scratch: IntArray)

        private val blurScratchRef = AtomicReference<BlurScratch?>(null)

        private fun borrowBlurScratch(size: Int): BlurScratch {
            val cached = blurScratchRef.getAndSet(null)
            return if (cached != null && cached.pixels.size == size && cached.scratch.size == size) {
                cached
            } else {
                BlurScratch(IntArray(size), IntArray(size))
            }
        }

        private fun releaseBlurScratch(buf: BlurScratch) {
            if (buf.pixels.size == BLUR_W * BLUR_H) {
                blurScratchRef.compareAndSet(null, buf)
            }
        }

        fun trimBlurScratch() {
            blurScratchRef.set(null)
        }

        internal fun hasBlurScratchForTest(): Boolean = blurScratchRef.get() != null

        internal fun blurHorizontalFast(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
            if (w <= 0 || h <= 0) return
            if (radius <= 0) {
                System.arraycopy(src, 0, dst, 0, w * h)
                return
            }
            val diameter = radius * 2 + 1
            val maxX = w - 1
            for (y in 0 until h) {
                val rowOff = y * w
                var aSum = 0
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (offset in -radius..radius) {
                    val cx = offset.coerceIn(0, maxX)
                    val c = src[rowOff + cx]
                    aSum += (c ushr 24) and 0xFF
                    rSum += (c ushr 16) and 0xFF
                    gSum += (c ushr 8) and 0xFF
                    bSum += c and 0xFF
                }
                dst[rowOff] = ((aSum / diameter) shl 24) or ((rSum / diameter) shl 16) or
                    ((gSum / diameter) shl 8) or (bSum / diameter)
                for (x in 1 until w) {
                    val outX = (x - 1 - radius).coerceIn(0, maxX)
                    val inX = (x + radius).coerceIn(0, maxX)
                    val cOut = src[rowOff + outX]
                    val cIn = src[rowOff + inX]
                    aSum += ((cIn ushr 24) and 0xFF) - ((cOut ushr 24) and 0xFF)
                    rSum += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                    gSum += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                    bSum += (cIn and 0xFF) - (cOut and 0xFF)
                    dst[rowOff + x] = ((aSum / diameter) shl 24) or ((rSum / diameter) shl 16) or
                        ((gSum / diameter) shl 8) or (bSum / diameter)
                }
            }
        }

        internal fun blurVerticalFast(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
            if (w <= 0 || h <= 0) return
            if (radius <= 0) {
                System.arraycopy(src, 0, dst, 0, w * h)
                return
            }
            val diameter = radius * 2 + 1
            val maxY = h - 1
            for (x in 0 until w) {
                var aSum = 0
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (offset in -radius..radius) {
                    val cy = offset.coerceIn(0, maxY)
                    val c = src[cy * w + x]
                    aSum += (c ushr 24) and 0xFF
                    rSum += (c ushr 16) and 0xFF
                    gSum += (c ushr 8) and 0xFF
                    bSum += c and 0xFF
                }
                dst[x] = ((aSum / diameter) shl 24) or ((rSum / diameter) shl 16) or
                    ((gSum / diameter) shl 8) or (bSum / diameter)
                for (y in 1 until h) {
                    val outY = (y - 1 - radius).coerceIn(0, maxY)
                    val inY = (y + radius).coerceIn(0, maxY)
                    val cOut = src[outY * w + x]
                    val cIn = src[inY * w + x]
                    aSum += ((cIn ushr 24) and 0xFF) - ((cOut ushr 24) and 0xFF)
                    rSum += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                    gSum += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                    bSum += (cIn and 0xFF) - (cOut and 0xFF)
                    dst[y * w + x] = ((aSum / diameter) shl 24) or ((rSum / diameter) shl 16) or
                        ((gSum / diameter) shl 8) or (bSum / diameter)
                }
            }
        }

        fun wallpaperResId(id: String): Int = when (id) {
            "builtin:ocean" -> R.drawable.wp_ocean
            "builtin:dusk" -> R.drawable.wp_dusk
            "builtin:midnight" -> R.drawable.wp_midnight
            else -> R.drawable.wp_mountain
        }

        fun decodeOrFallback(context: Context, id: String): Bitmap? {
            val decoded = decodeResourceCapped(context, wallpaperResId(id))
            if (decoded != null) return decoded
            return generateFallbackGradient(id)
        }

        private fun decodeResourceCapped(context: Context, resId: Int): Bitmap? {
            return try {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                    inScaled = false
                }
                BitmapFactory.decodeResource(context.resources, resId, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

                var sampleSize = 1
                while (bounds.outWidth / (sampleSize * 2) >= ImageCache.MAX_HERO_WIDTH ||
                    bounds.outHeight / (sampleSize * 2) >= ImageCache.MAX_HERO_HEIGHT
                ) {
                    sampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = if (bounds.outWidth >= 1920) maxOf(2, sampleSize) else sampleSize
                    inScaled = false
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeResource(context.resources, resId, opts)
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Smooth atmospheric gradient fallback if bitmap decoding fails (SPEC §4).
         */
        fun generateFallbackGradient(id: String): Bitmap? {
            return try {
                val (c0, c1, c2, glow) = when (id) {
                    "builtin:ocean" -> FallbackPalette(0xFF041422.toInt(), 0xFF0F4C66.toInt(), 0xFF071B2A.toInt(), 0x4449B7C8)
                    "builtin:dusk" -> FallbackPalette(0xFF1A102B.toInt(), 0xFF6B3E5E.toInt(), 0xFF1B1028.toInt(), 0x4DF59E6C)
                    "builtin:midnight" -> FallbackPalette(0xFF050914.toInt(), 0xFF172C4C.toInt(), 0xFF0A0F1E.toInt(), 0x404CE0B3)
                    else -> FallbackPalette(0xFF081429.toInt(), 0xFF2E547A.toInt(), 0xFF0E1428.toInt(), 0x4488B8E8)
                }
                val bmp = Bitmap.createBitmap(FALLBACK_W, FALLBACK_H, Bitmap.Config.RGB_565)
                val canvas = Canvas(bmp)
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        0f, 0f, FALLBACK_W * 0.6f, FALLBACK_H.toFloat(),
                        intArrayOf(c0, c1, c2),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, FALLBACK_W.toFloat(), FALLBACK_H.toFloat(), bgPaint)
                val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        FALLBACK_W * 0.58f, FALLBACK_H * 0.36f, FALLBACK_W * 0.55f,
                        glow, 0x00000000, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, FALLBACK_W.toFloat(), FALLBACK_H.toFloat(), glowPaint)
                bmp
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: Exception) {
                null
            }
        }

        private data class FallbackPalette(val c0: Int, val c1: Int, val c2: Int, val glow: Int)
    }
}
