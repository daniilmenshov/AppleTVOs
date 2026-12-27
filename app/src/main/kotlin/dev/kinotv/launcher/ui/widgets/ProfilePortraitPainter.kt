package dev.kinotv.launcher.ui.widgets

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import dev.kinotv.launcher.ui.Theme

/** Small original vector portraits. Everything is local Canvas drawing; no images or network. */
internal class ProfilePortraitPainter {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val detail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val clipPath = Path()
    private val rect = RectF()

    fun draw(canvas: Canvas, cx: Float, cy: Float, radius: Float, profileId: String, profileIds: Collection<String>, highContrast: Boolean) {
        val variant = Theme.avatarVariant(profileId, profileIds)
        val save = canvas.save()
        canvas.translate(cx - radius, cy - radius)
        canvas.scale(radius * 2f / 100f, radius * 2f / 100f)
        clipPath.reset()
        clipPath.addCircle(50f, 50f, 50f, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // A light portrait backdrop with a softly painted highlight.
        val palette = Theme.avatarPalette(profileId, profileIds)
        fill.shader = LinearGradient(0f, 0f, 34f, 100f,
            intArrayOf(palette.top, palette.bottom),
            null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 100f, 100f, fill)
        fill.shader = null
        fill.color = 0x32FFFFFF
        canvas.drawOval(5f, 1f, 74f, 51f, fill)

        val skin = when (variant) {
            0 -> 0xFFF0C8AE.toInt()
            1 -> 0xFFE7B994.toInt()
            2 -> 0xFFF2D0B6.toInt()
            3 -> 0xFF9B694F.toInt()
            4 -> 0xFFF0C3AC.toInt()
            else -> 0xFFC98D70.toInt()
        }
        val skinShade = when (variant) {
            0 -> 0xFFD59D80.toInt()
            1 -> 0xFFC88763.toInt()
            2 -> 0xFFD9A98A.toInt()
            3 -> 0xFF704633.toInt()
            4 -> 0xFFD48F7B.toInt()
            else -> 0xFF9D5E4B.toInt()
        }
        val hair = when (variant) {
            0 -> 0xFF34251F.toInt()
            1 -> 0xFF77442E.toInt()
            2 -> 0xFF858D91.toInt()
            3 -> 0xFF211A22.toInt()
            4 -> 0xFF49281F.toInt()
            else -> 0xFF19191E.toInt()
        }
        val garment = when (variant) {
            0 -> 0xFF476A80.toInt()
            1 -> 0xFF9B526A.toInt()
            2 -> 0xFF647D72.toInt()
            3 -> 0xFF5C4B79.toInt()
            4 -> 0xFF477989.toInt()
            else -> 0xFF526477.toInt()
        }

        // Neck and shoulders, including a small bright collar to keep the crop dimensional.
        path.reset()
        path.moveTo(39f, 62f); path.lineTo(61f, 62f); path.lineTo(64f, 83f)
        path.cubicTo(72f, 85f, 84f, 89f, 91f, 100f); path.lineTo(9f, 100f)
        path.cubicTo(16f, 89f, 28f, 85f, 36f, 83f); path.close()
        fill.color = skinShade
        canvas.drawPath(path, fill)
        fill.color = garment
        path.reset()
        path.moveTo(7f, 100f); path.cubicTo(12f, 87f, 28f, 81f, 39f, 79f)
        path.lineTo(50f, 88f); path.lineTo(61f, 79f)
        path.cubicTo(75f, 82f, 89f, 89f, 94f, 100f); path.close()
        canvas.drawPath(path, fill)
        fill.color = 0x557FFFFF
        path.reset()
        path.moveTo(37f, 81f); path.lineTo(50f, 91f); path.lineTo(63f, 81f)
        path.lineTo(58f, 100f); path.lineTo(42f, 100f); path.close()
        canvas.drawPath(path, fill)

        // Ears and face. The jaw is softly tapered instead of a flat emoji circle.
        fill.color = skinShade
        canvas.drawOval(21f, 42f, 31f, 57f, fill)
        canvas.drawOval(69f, 42f, 79f, 57f, fill)
        fill.shader = LinearGradient(26f, 22f, 70f, 77f,
            intArrayOf(0xFFFFE2CF.toInt(), skin, skinShade),
            floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
        path.reset()
        path.moveTo(25f, 35f)
        path.cubicTo(26f, 21f, 37f, 15f, 50f, 15f)
        path.cubicTo(64f, 15f, 75f, 25f, 75f, 40f)
        path.lineTo(73f, 56f)
        path.cubicTo(70f, 68f, 60f, 77f, 50f, 78f)
        path.cubicTo(40f, 77f, 30f, 68f, 27f, 56f)
        path.close()
        canvas.drawPath(path, fill)
        fill.shader = null

        // Hair silhouette and fringe differ by portrait, and stay stable with profile ID.
        fill.color = hair
        when (variant) {
            0 -> drawShortSidePart(canvas)
            1 -> drawSoftWave(canvas)
            2 -> drawSilverCurls(canvas)
            3 -> drawCoils(canvas)
            4 -> drawLongFringe(canvas)
            else -> drawCloseCrop(canvas)
        }

        // Ear details, brows, friendly eyes, nose, cheeks and a small smile.
        detail.color = skinShade
        detail.strokeWidth = 1.5f
        canvas.drawLine(25f, 48f, 28f, 51f, detail)
        canvas.drawLine(75f, 48f, 72f, 51f, detail)
        detail.color = hair
        detail.strokeWidth = 2.2f
        canvas.drawArc(35f, 36f, 45f, 41f, 195f, 145f, false, detail)
        canvas.drawArc(55f, 36f, 65f, 41f, 200f, 145f, false, detail)

        fill.color = 0xFFFFF8F1.toInt()
        canvas.drawOval(35f, 42f, 45f, 50f, fill)
        canvas.drawOval(55f, 42f, 65f, 50f, fill)
        fill.color = if (variant == 3 || variant == 5) 0xFF30231F.toInt() else 0xFF382722.toInt()
        canvas.drawOval(38f, 43f, 43f, 49f, fill)
        canvas.drawOval(58f, 43f, 63f, 49f, fill)
        fill.color = 0xFFEAF6F8.toInt()
        canvas.drawCircle(40f, 44.5f, 1f, fill)
        canvas.drawCircle(60f, 44.5f, 1f, fill)

        fill.color = 0x2FCC6F78
        canvas.drawOval(30f, 53f, 42f, 59f, fill)
        canvas.drawOval(58f, 53f, 70f, 59f, fill)
        detail.color = skinShade
        detail.strokeWidth = 1.5f
        canvas.drawLine(50f, 47f, 48f, 55f, detail)
        canvas.drawLine(48f, 55f, 51f, 56f, detail)

        detail.color = when (variant) {
            3 -> 0xFF60372F.toInt()
            else -> 0xFF8A4D4A.toInt()
        }
        detail.strokeWidth = 2f
        canvas.drawArc(42f, 56f, 58f, 66f, 12f, 156f, false, detail)

        if (variant == 2 || variant == 5) drawBeard(canvas, hair, skinShade)
        if (variant == 3) drawGlasses(canvas)
        if (variant == 4) {
            fill.color = 0xFFEAC36C.toInt()
            canvas.drawCircle(23f, 59f, 2.5f, fill)
            canvas.drawCircle(77f, 59f, 2.5f, fill)
        }

        if (highContrast) {
            detail.color = 0xFFFFFFFF.toInt()
            detail.strokeWidth = 2f
            canvas.drawCircle(50f, 50f, 48f, detail)
        }
        canvas.restoreToCount(save)
    }

    private fun drawShortSidePart(canvas: Canvas) {
        path.reset()
        path.moveTo(24f, 43f); path.cubicTo(21f, 27f, 28f, 12f, 47f, 12f)
        path.cubicTo(62f, 9f, 77f, 19f, 77f, 39f); path.lineTo(72f, 35f)
        path.cubicTo(64f, 32f, 58f, 27f, 55f, 21f)
        path.cubicTo(48f, 30f, 38f, 34f, 27f, 34f); path.close()
        canvas.drawPath(path, fill)
        detail.color = 0xFF8A6854.toInt(); detail.strokeWidth = 1.2f
        canvas.drawArc(32f, 15f, 66f, 34f, 200f, 100f, false, detail)
    }

    private fun drawSoftWave(canvas: Canvas) {
        path.reset()
        path.moveTo(23f, 45f); path.cubicTo(17f, 28f, 26f, 12f, 43f, 12f)
        path.cubicTo(56f, 7f, 75f, 19f, 77f, 39f); path.lineTo(72f, 34f)
        path.cubicTo(62f, 36f, 55f, 30f, 51f, 24f)
        path.cubicTo(45f, 34f, 36f, 35f, 28f, 34f); path.close()
        canvas.drawPath(path, fill)
        detail.color = 0xFFB67A51.toInt(); detail.strokeWidth = 1.3f
        canvas.drawArc(29f, 14f, 57f, 36f, 190f, 105f, false, detail)
    }

    private fun drawSilverCurls(canvas: Canvas) {
        path.reset()
        path.moveTo(24f, 44f); path.cubicTo(20f, 31f, 23f, 17f, 33f, 16f)
        path.cubicTo(38f, 7f, 48f, 13f, 50f, 10f)
        path.cubicTo(57f, 7f, 63f, 13f, 66f, 15f)
        path.cubicTo(78f, 20f, 78f, 32f, 76f, 43f); path.lineTo(69f, 34f)
        path.cubicTo(57f, 32f, 45f, 32f, 29f, 37f); path.close()
        canvas.drawPath(path, fill)
        fill.color = 0xFFB8C0C2.toInt()
        for ((x, y) in listOf(31f to 21f, 40f to 16f, 52f to 15f, 63f to 20f, 70f to 27f)) {
            canvas.drawCircle(x, y, 3f, fill)
        }
    }

    private fun drawCoils(canvas: Canvas) {
        path.reset()
        path.moveTo(23f, 46f); path.cubicTo(19f, 31f, 21f, 15f, 34f, 13f)
        path.cubicTo(41f, 6f, 49f, 11f, 53f, 9f); path.cubicTo(70f, 9f, 80f, 24f, 77f, 44f)
        path.lineTo(70f, 36f); path.cubicTo(56f, 30f, 43f, 29f, 29f, 38f); path.close()
        canvas.drawPath(path, fill)
        detail.color = 0xFF57404F.toInt(); detail.strokeWidth = 1.4f
        canvas.drawArc(27f, 17f, 55f, 35f, 190f, 110f, false, detail)
    }

    private fun drawLongFringe(canvas: Canvas) {
        path.reset()
        path.moveTo(21f, 51f); path.cubicTo(17f, 31f, 21f, 11f, 46f, 10f)
        path.cubicTo(65f, 8f, 80f, 25f, 79f, 51f); path.lineTo(75f, 72f)
        path.cubicTo(70f, 70f, 69f, 52f, 70f, 38f)
        path.cubicTo(59f, 38f, 53f, 31f, 48f, 24f)
        path.cubicTo(44f, 34f, 35f, 38f, 27f, 37f); path.lineTo(28f, 72f)
        path.cubicTo(24f, 69f, 22f, 61f, 21f, 51f); path.close()
        canvas.drawPath(path, fill)
        detail.color = 0xFF9B6451.toInt(); detail.strokeWidth = 1.2f
        canvas.drawLine(71f, 43f, 73f, 65f, detail)
    }

    private fun drawCloseCrop(canvas: Canvas) {
        path.reset()
        path.moveTo(24f, 43f); path.cubicTo(21f, 25f, 29f, 12f, 47f, 11f)
        path.cubicTo(63f, 9f, 77f, 22f, 76f, 41f); path.lineTo(70f, 34f)
        path.cubicTo(58f, 30f, 45f, 31f, 29f, 38f); path.close()
        canvas.drawPath(path, fill)
        detail.color = 0xFF4A4A4D.toInt(); detail.strokeWidth = 1.4f
        canvas.drawArc(31f, 16f, 63f, 34f, 198f, 108f, false, detail)
    }

    private fun drawBeard(canvas: Canvas, color: Int, shade: Int) {
        fill.color = color
        path.reset()
        path.moveTo(30f, 58f); path.cubicTo(35f, 69f, 43f, 74f, 50f, 74f)
        path.cubicTo(60f, 73f, 68f, 66f, 70f, 57f)
        path.cubicTo(67f, 67f, 61f, 71f, 55f, 68f)
        path.cubicTo(50f, 73f, 43f, 70f, 40f, 68f)
        path.cubicTo(36f, 69f, 32f, 65f, 30f, 58f); path.close()
        canvas.drawPath(path, fill)
        fill.color = shade
        canvas.drawOval(41f, 62f, 59f, 69f, fill)
    }

    private fun drawGlasses(canvas: Canvas) {
        detail.color = 0xFF392B37.toInt(); detail.strokeWidth = 2.2f
        rect.set(32f, 40f, 47f, 52f); canvas.drawRoundRect(rect, 4f, 4f, detail)
        rect.set(53f, 40f, 68f, 52f); canvas.drawRoundRect(rect, 4f, 4f, detail)
        canvas.drawLine(47f, 45f, 53f, 45f, detail)
    }
}
