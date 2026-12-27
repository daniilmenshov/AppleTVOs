package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import kotlin.math.ceil

/**
 * Top-right clock pill matching M6.8 enlarged coordinates (right edge anchored at x=1870):
 * - Default ("21:41"): clock [1629, 46, 241, 72, r=36], time [1645, 52, 150, 60, T=32], avatar [1804, 52, 60, 60]
 * - Longer time strings (e.g. "9:41 AM") expand the pill leftward while keeping 6px avatar inset.
 */
class ClockView(context: Context, private val stage: StageLayout) {
    val plate = GlassPlate(context).apply { cornerRadiusVirtual = 36f }
    val timeText = LabelView(context).apply {
        textShadow = false
        tabularNums = true
    }
    val avatar = AvatarCircleView(context).apply {
        showActiveBadge = false
        drawSubtleBorder = true
    }

    private val measurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var attached = false
    private var lastPlateX = 1629
    private var lastPlateW = 241

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(plate, "clock", 1629, 46, 241, 72, zOrder = 3f)
        stage.addNode(timeText, "time", 1645, 52, 150, 60, zOrder = 4f)
        stage.addNode(avatar, "avatar", 1804, 52, 60, 60, zOrder = 4f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        plate.visibility = v
        timeText.visibility = v
        avatar.visibility = v
    }

    fun updateTimeWidth(timeString: String) {
        Theme.configureTextPaint(measurePaint, weight = 500, textSizeVirtual = 32f, stageScale = 1f, tabularNums = true)
        val measured = ceil(measurePaint.measureText(timeString)).toInt()
        val textW = measured.coerceAtLeast(150)
        val plateW = (textW + 91).coerceAtLeast(241)
        val plateX = 1870 - plateW
        if (plateX != lastPlateX || plateW != lastPlateW) {
            lastPlateX = plateX
            lastPlateW = plateW
            stage.updateNodeRect(plate, plateX, 46, plateW, 72)
            stage.updateNodeRect(timeText, plateX + 16, 52, textW, 60)
            stage.updateNodeRect(avatar, 1804, 52, 60, 60)
        }
    }

    fun bind(
        timeString: String,
        avatarInitial: String,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?,
        focused: Boolean = false,
        profileIndex: Int = 0,
        avatarProfileId: String? = null,
        profileIds: List<String> = emptyList(),
        avatarLabel: String? = null
    ) {
        updateTimeWidth(timeString)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.focused = focused
        plate.updateBackdrop(heroBitmap, lastPlateX, 46, lastPlateW, 72)

        timeText.text = timeString
        timeText.textSizeVirtual = 32f
        timeText.fontWeight = if (focused) 700 else 500
        timeText.centered = true
        timeText.stageScale = scale
        timeText.color = Theme.TEXT_PRIMARY

        val palette = avatarProfileId?.let { id -> Theme.avatarPalette(id, profileIds.ifEmpty { listOf(id) }) }
            ?: Theme.avatarPalette(profileIndex)
        avatar.initial = avatarInitial
        avatar.profileId = avatarProfileId
        avatar.profileIds = profileIds
        avatar.gradientTop = palette.top
        avatar.gradientBottom = palette.bottom
        avatar.stageScale = scale
        avatar.avatarFocused = focused
        avatar.highContrast = appearance.highContrast
        avatar.reduceMotion = appearance.reduceMotion
        avatar.contentDescription = "$timeString, ${avatarLabel?.takeIf { it.isNotBlank() } ?: avatarInitial}"
    }

    class LabelView(context: Context) : View(context) {
        var text: String = ""
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        var textSizeVirtual: Float = 32f
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        var fontWeight: Int = 400
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        var color: Int = Theme.TEXT_PRIMARY
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        var centered: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        var alignEnd: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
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
        var ellipsize: Boolean = true
        var textShadow: Boolean = true
        var multiline: Boolean = false
        var maxLines: Int = 1
        var tabularNums: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            if (text.isEmpty() || width <= 0 || height <= 0) return
            paint.color = color
            Theme.configureTextPaint(
                paint = paint,
                weight = fontWeight,
                textSizeVirtual = textSizeVirtual,
                stageScale = stageScale,
                tabularNums = tabularNums,
                minPx = 8f
            )
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val b = android.graphics.Color.blue(color)
            val isLight = (0.299f * r + 0.587f * g + 0.114f * b) > 140f
            if (textShadow && isLight) {
                // Soft cinematic shadow matching R0 (replaces harsh 0xCC000000 smear seen in R4)
                paint.setShadowLayer(
                    (8f * stageScale).coerceAtLeast(2f),
                    0f,
                    (2f * stageScale).coerceAtLeast(0.8f),
                    0x66000000
                )
            } else {
                paint.clearShadowLayer()
            }

            if (multiline && maxLines > 1) {
                paint.textAlign = Paint.Align.LEFT
                val align = when {
                    centered -> Layout.Alignment.ALIGN_CENTER
                    alignEnd -> Layout.Alignment.ALIGN_OPPOSITE
                    else -> Layout.Alignment.ALIGN_NORMAL
                }
                val layout = StaticLayout.Builder
                    .obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
                    .setAlignment(align)
                    .setLineSpacing(0f, Theme.LINE_HEIGHT_MULTIPLIER)
                    .setIncludePad(false)
                    .setMaxLines(maxLines)
                    .setEllipsize(if (ellipsize) android.text.TextUtils.TruncateAt.END else null)
                    .build()
                val dy = ((height - layout.height) / 2f).coerceAtLeast(0f)
                val save = canvas.save()
                canvas.translate(0f, dy)
                layout.draw(canvas)
                canvas.restoreToCount(save)
                return
            }

            val drawn = if (ellipsize) {
                Theme.ellipsizeText(text, paint, width.toFloat())
            } else text
            paint.textAlign = when {
                centered -> Paint.Align.CENTER
                alignEnd -> Paint.Align.RIGHT
                else -> Paint.Align.LEFT
            }
            val x = when {
                centered -> width / 2f
                alignEnd -> width.toFloat()
                else -> 0f
            }
            val y = Theme.centeredBaseline(0f, height.toFloat(), paint)
            canvas.drawText(drawn, x, y, paint)
        }
    }
}
