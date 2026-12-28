package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.R
import dev.kinotv.launcher.ui.FocusShadowProvider
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Top-right clock capsule matching M6.8 outer geometry & M6.10.1 two-node focus:
 * - Default ("21:41"): clock [1629, 46, 241, 72, r=36]
 * - time [1641, 52, 92, 60, T=32] (never receives focus)
 * - capsule_controls [1740, 54, 56, 56] (opens S09 Controls)
 * - avatar [1804, 52, 60, 60] (opens S09 Profiles)
 * - Longer time strings expand the pill leftward while keeping controls and avatar anchored right.
 */
class ClockView(context: Context, private val stage: StageLayout) {
    val plate = GlassPlate(context).apply { cornerRadiusVirtual = 36f }
    val timeText = LabelView(context).apply {
        textShadow = false
        tabularNums = true
    }
    val controlsIcon = CapsuleControlsIconView(context).apply {
        icon = try {
            context.getDrawable(R.drawable.ic_panel_controls)?.mutate()
        } catch (_: Exception) {
            null
        }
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
        stage.addNode(timeText, "time", 1641, 52, 92, 60, zOrder = 4f)
        stage.addNode(controlsIcon, FocusGraph.CAPSULE_CONTROLS, 1740, 54, 56, 56, zOrder = 4f)
        stage.addNode(avatar, "avatar", 1804, 52, 60, 60, zOrder = 4f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        plate.visibility = v
        timeText.visibility = v
        controlsIcon.visibility = v
        avatar.visibility = v
    }

    fun updateTimeWidth(timeString: String) {
        Theme.configureTextPaint(measurePaint, weight = 500, textSizeVirtual = 32f, stageScale = 1f, tabularNums = true)
        val measured = ceil(measurePaint.measureText(timeString)).toInt()
        val textW = measured.coerceAtLeast(92)
        val plateW = (textW + 149).coerceAtLeast(241)
        val plateX = 1870 - plateW
        if (plateX != lastPlateX || plateW != lastPlateW) {
            lastPlateX = plateX
            lastPlateW = plateW
            stage.updateNodeRect(plate, plateX, 46, plateW, 72)
            stage.updateNodeRect(timeText, plateX + 12, 52, textW, 60)
            stage.updateNodeRect(controlsIcon, 1740, 54, 56, 56)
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
        controlsFocused: Boolean = focused,
        avatarFocused: Boolean = false,
        profileIndex: Int = 0,
        avatarProfileId: String? = null,
        profileIds: List<String> = emptyList(),
        avatarLabel: String? = null,
        controlsLabel: String? = null,
        profilesLabel: String? = null
    ) {
        updateTimeWidth(timeString)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        // Outer capsule never highlights as a single block; sub-nodes highlight independently.
        plate.focused = false
        plate.updateBackdrop(heroBitmap, lastPlateX, 46, lastPlateW, 72)

        timeText.text = timeString
        timeText.textSizeVirtual = 32f
        timeText.fontWeight = 500
        timeText.centered = true
        timeText.stageScale = scale
        timeText.color = Theme.TEXT_PRIMARY

        controlsIcon.controlFocused = controlsFocused
        controlsIcon.highContrast = appearance.highContrast
        controlsIcon.reduceMotion = appearance.reduceMotion
        controlsIcon.stageScale = scale
        val controlsScale = if (controlsFocused && !appearance.reduceMotion) 1.08f else 1f
        controlsIcon.scaleX = controlsScale
        controlsIcon.scaleY = controlsScale
        val controlsLp = controlsIcon.layoutParams as? StageLayout.LayoutParams
        val targetControlsZ = if (controlsFocused) 5f else 4f
        if (controlsLp != null && controlsLp.zOrder != targetControlsZ) {
            controlsLp.zOrder = targetControlsZ
            stage.invalidateDrawingOrder()
        }
        controlsIcon.contentDescription = controlsLabel ?: ""

        val palette = avatarProfileId?.let { id -> Theme.avatarPalette(id, profileIds.ifEmpty { listOf(id) }) }
            ?: Theme.avatarPalette(profileIndex)
        avatar.initial = avatarInitial
        avatar.profileId = avatarProfileId
        avatar.profileIds = profileIds
        avatar.gradientTop = palette.top
        avatar.gradientBottom = palette.bottom
        avatar.stageScale = scale
        avatar.avatarFocused = avatarFocused
        avatar.showFocusRingInNormalMode = true
        avatar.highContrast = appearance.highContrast
        avatar.reduceMotion = appearance.reduceMotion
        val avatarScale = if (avatarFocused && !appearance.reduceMotion) 1.08f else 1f
        avatar.scaleX = avatarScale
        avatar.scaleY = avatarScale
        val avatarLp = avatar.layoutParams as? StageLayout.LayoutParams
        val targetAvatarZ = if (avatarFocused) 5f else 4f
        if (avatarLp != null && avatarLp.zOrder != targetAvatarZ) {
            avatarLp.zOrder = targetAvatarZ
            stage.invalidateDrawingOrder()
        }
        avatar.contentDescription = profilesLabel?.takeIf { it.isNotBlank() }?.let { "$timeString, $it" }
            ?: "$timeString, ${avatarLabel?.takeIf { it.isNotBlank() } ?: avatarInitial}"
    }

    class CapsuleControlsIconView(context: Context) : View(context), FocusShadowProvider {
        var icon: Drawable? = null
            set(value) {
                field = value
                invalidate()
            }
        var controlFocused: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        var highContrast: Boolean = false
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

        override val castsFocusShadow: Boolean
            get() = controlFocused
        override val shadowCornerRadiusVirtual: Float = 28f
        override val shadowCircular: Boolean = true

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val boundsRect = RectF()

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f

            if (controlFocused) {
                fillPaint.color = if (highContrast) Theme.BUTTON_FOCUSED else 0xF5FFFFFF.toInt()
                canvas.drawCircle(cx, cy, r, fillPaint)
                if (highContrast || reduceMotion) {
                    val stroke = (if (highContrast) 4f else 2.5f) * stageScale
                    ringPaint.strokeWidth = stroke.coerceAtLeast(1.5f)
                    ringPaint.color = if (highContrast) Theme.TEXT_ON_LIGHT else 0xFFFFFFFF.toInt()
                    boundsRect.set(stroke / 2f, stroke / 2f, width - stroke / 2f, height - stroke / 2f)
                    canvas.drawOval(boundsRect, ringPaint)
                }
            }

            icon?.let { dr ->
                val iconSize = (min(width, height) * 0.56f).roundToInt().coerceAtLeast(10)
                val left = (width - iconSize) / 2
                val top = (height - iconSize) / 2
                dr.setBounds(left, top, left + iconSize, top + iconSize)
                dr.setTint(if (controlFocused) Theme.TEXT_ON_LIGHT else 0xD8F8FAFF.toInt())
                dr.draw(canvas)
            }
        }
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
