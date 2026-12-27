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
    private val tones = FloatArray(24 * 14)
    private var texture: Bitmap? = null
    private var previous: Bitmap? = null
    private var mix = 1f
    val isReady: Boolean get() = texture?.isRecycled == false

    fun update(bitmap: Bitmap?, old: Bitmap?, progress: Float) {
        previous = old
        mix = progress.coerceIn(0f, 1f)
        if (texture === bitmap) return
        texture = bitmap
        if (bitmap == null || bitmap.isRecycled) return
        // Build a small light map once per texture, not during drawing.
        for (row in 0 until 14) {
            for (col in 0 until 24) {
                val x = (2 * col + 1) * bitmap.width / 48
                val y = (2 * row + 1) * bitmap.height / 28
                val p = bitmap.getPixel(x, y)
                tones[row * 24 + col] = (Color.red(p) * .213f + Color.green(p) * .715f + Color.blue(p) * .072f) / 255f
            }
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
