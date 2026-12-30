package dev.kinotv.launcher.ui.widgets

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import dev.kinotv.launcher.ui.Theme
import kotlin.math.roundToInt

/** Single cached, center-cropped wallpaper texture supplied by HeroView. */
internal class SharedGlassBackdrop {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val target = RectF()
    private val tones = FloatArray(TONES_SIZE)
    private var tonesFromPrecomputed = false
    internal var fallbackSampleCount = 0
        private set
    private var texture: Bitmap? = null
    private var previous: Bitmap? = null
    private var mix = 1f
    val isReady: Boolean get() = texture?.isRecycled == false

    fun update(
        bitmap: Bitmap?,
        old: Bitmap?,
        progress: Float,
        precomputedTones: FloatArray? = null
    ) {
        previous = old
        mix = progress.coerceIn(0f, 1f)
        val hasPrecomputed = precomputedTones != null && precomputedTones.size == TONES_SIZE
        if (texture === bitmap && (!hasPrecomputed || tonesFromPrecomputed)) return
        texture = bitmap
        if (bitmap == null || bitmap.isRecycled) {
            tonesFromPrecomputed = false
            return
        }
        if (hasPrecomputed) {
            System.arraycopy(precomputedTones!!, 0, tones, 0, TONES_SIZE)
            tonesFromPrecomputed = true
            return
        }
        // Fallback path when caller does not supply a background-computed luminance map.
        for (row in 0 until TONES_H) {
            for (col in 0 until TONES_W) {
                val x = (2 * col + 1) * bitmap.width / (TONES_W * 2)
                val y = (2 * row + 1) * bitmap.height / (TONES_H * 2)
                val p = bitmap.getPixel(x, y)
                fallbackSampleCount++
                tones[row * TONES_W + col] =
                    (Color.red(p) * .213f + Color.green(p) * .715f + Color.blue(p) * .072f) / 255f
            }
        }
        tonesFromPrecomputed = false
    }

    internal fun tonesSnapshotForTest(): FloatArray = tones.copyOf()

    companion object {
        const val TONES_W = 24
        const val TONES_H = 14
        const val TONES_SIZE = TONES_W * TONES_H

        fun computeTonesFromPixels(pixels: IntArray, width: Int, height: Int): FloatArray {
            val out = FloatArray(TONES_SIZE)
            if (width <= 0 || height <= 0 || pixels.size < width * height) return out
            for (row in 0 until TONES_H) {
                val y = (2 * row + 1) * height / (TONES_H * 2)
                val rowOff = y * width
                val outOff = row * TONES_W
                for (col in 0 until TONES_W) {
                    val x = (2 * col + 1) * width / (TONES_W * 2)
                    val p = pixels[rowOff + x]
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    out[outOff + col] = (r * .213f + g * .715f + b * .072f) / 255f
                }
            }
            return out
        }
    }

    fun drawSlice(
        canvas: Canvas,
        x: Float,
        y: Float,
        w: Int,
        h: Int,
        rect: RectF,
        refractScale: Float = 1.0f,
        clearGlass: Boolean = false
    ): Int? {
        val current = texture?.takeUnless { it.isRecycled }
        val old = previous?.takeUnless { it.isRecycled }
        if (current == null && old == null) return null
        val lens = refractScale.coerceIn(1.0f, 1.12f)
        val sx = (rect.width() / w.coerceAtLeast(1)) * lens
        val sy = (rect.height() / h.coerceAtLeast(1)) * lens
        val cxVirtual = x + w / 2f
        val cyVirtual = y + h / 2f
        val left = rect.centerX() - cxVirtual * sx
        val top = rect.centerY() - cyVirtual * sy
        target.set(left, top, left + 1920f * sx, top + 1080f * sy)
        if (old != null && mix < 1f) {
            paint.alpha = 255
            canvas.drawBitmap(old, null, target, paint)
        }
        if (current != null) {
            paint.alpha = if (old == null) 255 else (mix * 255).roundToInt()
            canvas.drawBitmap(current, null, target, paint)
        }
        var total = 0f
        var peak = 0f
        for (row in 0..2) {
            val ty = ((y + h * row / 2f) * 14 / 1080).toInt().coerceIn(0, 13)
            for (col in 0..2) {
                val tx = ((x + w * col / 2f) * 24 / 1920).toInt().coerceIn(0, 23)
                val value = tones[ty * 24 + tx]
                total += value
                peak = maxOf(peak, value)
            }
        }
        val lum = if (current == null) 0.5f else (total / 12f + peak * 0.25f).coerceIn(0f, 1f)
        if (clearGlass) {
            // Vivid Apple tvOS 26 clear Liquid Glass: lets underlying wallpaper color shine richly through
            val alphaFrac = (0.14f + lum * 0.16f + if (lum > 0.65f) (lum - 0.65f) * 0.24f else 0f).coerceIn(0.12f, 0.38f)
            return Color.argb((alphaFrac * 255f).roundToInt(), 0x0A, 0x12, 0x1B)
        }
        return Theme.glassTintForLuminance(lum)
    }
}
