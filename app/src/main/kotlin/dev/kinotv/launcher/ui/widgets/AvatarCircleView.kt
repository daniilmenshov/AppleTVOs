package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.view.View
import dev.kinotv.launcher.ui.FocusShadowProvider
import dev.kinotv.launcher.ui.Theme
import kotlin.math.min

/**
 * Reusable circular profile avatar used by ClockView (R0/R4 fix), Control Center Profiles tab (R2),
 * and Full-screen Profile Picker S10 (R3). Portraits are vector drawn locally and keyed by stable ID.
 * A missing ID retains the initial fallback for non-profile uses and older call sites.
 */
class AvatarCircleView(context: Context) : View(context), FocusShadowProvider {
    var initial: String = "К"
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var gradientTop: Int = Theme.avatarPalette(0).top
        set(value) {
            if (field != value) {
                field = value
                invalidateShader = true
                invalidate()
            }
        }

    var gradientBottom: Int = Theme.avatarPalette(0).bottom
        set(value) {
            if (field != value) {
                field = value
                invalidateShader = true
                invalidate()
            }
        }

    var isAddButton: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateShader = true
                invalidate()
            }
        }

    var isActiveProfile: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var avatarFocused: Boolean = false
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

    var addIcon: Drawable? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    var drawSubtleBorder: Boolean = true
    var showActiveBadge: Boolean = true

    override val castsFocusShadow: Boolean
        get() = avatarFocused && !highContrast

    override val shadowCornerRadiusVirtual: Float
        get() = 99f

    override val shadowCircular: Boolean
        get() = true

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFFFFFFF.toInt()
    }

    override var focusShadowAlphaMultiplier: Float = 1f

    var profileId: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFFFFFFFF.toInt()
    }

    var profileIds: List<String> = emptyList()
        set(value) {
            if (field != value) {
                field = value.toList()
                invalidate()
            }
        }
    private val checkPath = Path()
    private val portraitPainter = ProfilePortraitPainter()
    private var invalidateShader = true
    private var lastH = -1

    private fun ensureShaders(h: Float) {
        if (!invalidateShader && lastH == h.toInt() && bgPaint.shader != null && sheenPaint.shader != null) return
        invalidateShader = false
        lastH = h.toInt()
        if (h <= 0f) return
        if (isAddButton) {
            bgPaint.shader = null
            bgPaint.color = if (highContrast) 0xE6283244.toInt() else 0x802A3446.toInt()
        } else {
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                gradientTop, gradientBottom,
                Shader.TileMode.CLAMP
            )
        }
        sheenPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.55f,
            0x2EFFFFFF, 0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) / 2f

        val badgeInset = if (isActiveProfile && showActiveBadge && r >= 48f * stageScale) 4f * stageScale else 0f
        val circleR = (r - badgeInset).coerceAtLeast(1f)
        ensureShaders(h)

        canvas.drawCircle(cx, cy, circleR, bgPaint)
        if (!highContrast) {
            canvas.drawCircle(cx, cy, circleR, sheenPaint)
        }

        if (isAddButton) {
            val icon = addIcon
            if (icon != null) {
                val side = (circleR * 0.92f).toInt().coerceAtLeast(12)
                icon.setTint(0xF5FFFFFF.toInt())
                icon.setBounds((cx - side / 2f).toInt(), (cy - side / 2f).toInt(), (cx + side / 2f).toInt(), (cy + side / 2f).toInt())
                icon.draw(canvas)
            } else {
                val arm = circleR * 0.34f
                checkPaint.color = 0xF5FFFFFF.toInt()
                checkPaint.strokeWidth = (circleR * 0.085f).coerceAtLeast(2f)
                canvas.drawLine(cx - arm, cy, cx + arm, cy, checkPaint)
                canvas.drawLine(cx, cy - arm, cx, cy + arm, checkPaint)
            }
        } else if (!profileId.isNullOrBlank()) {
            portraitPainter.draw(canvas, cx, cy, circleR, profileId!!, profileIds.ifEmpty { listOf(profileId!!) }, highContrast)
        } else {
            val label = initial.trim().take(2).ifEmpty { "К" }
            val scaleFactor = if (label.length > 1) 0.36f else 0.44f
            textPaint.typeface = Theme.typeface(600)
            textPaint.textSize = (circleR * 2f * scaleFactor).coerceAtLeast(10f)
            textPaint.color = 0xFFFFFFFF.toInt()
            textPaint.setShadowLayer(2f * stageScale, 0f, 1f * stageScale, 0x44000000)
            val ty = Theme.centeredBaseline(cy - circleR, circleR * 2f, textPaint)
            canvas.drawText(label, cx, ty, textPaint)
        }

        // Border / focus ring
        when {
            avatarFocused -> {
                val sw = ((if (highContrast || reduceMotion) 4f else 2.6f) * stageScale).coerceAtLeast(1.5f)
                strokePaint.strokeWidth = sw
                strokePaint.color = Theme.FOCUS_STROKE
                canvas.drawCircle(cx, cy, (circleR - sw / 2f).coerceAtLeast(1f), strokePaint)
            }
            drawSubtleBorder -> {
                val sw = (1.2f * stageScale).coerceAtLeast(1f)
                strokePaint.strokeWidth = sw
                strokePaint.color = if (highContrast) 0x99FFFFFF.toInt() else 0x40FFFFFF
                canvas.drawCircle(cx, cy, (circleR - sw / 2f).coerceAtLeast(1f), strokePaint)
            }
        }

        // Green active profile checkmark badge (#30D158) at top-right of large avatars (R2 & R3)
        if (isActiveProfile && showActiveBadge && !isAddButton && circleR >= 36f * stageScale) {
            val badgeR = (circleR * 0.24f).coerceIn(14f * stageScale, 24f * stageScale)
            val bx = cx + circleR * 0.68f
            val by = cy - circleR * 0.68f
            badgePaint.color = 0xFF30D158.toInt()
            canvas.drawCircle(bx, by, badgeR, badgePaint)
            strokePaint.strokeWidth = (2.2f * stageScale).coerceAtLeast(1.5f)
            strokePaint.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(bx, by, badgeR, strokePaint)

            checkPaint.color = 0xFFFFFFFF.toInt()
            checkPaint.strokeWidth = (badgeR * 0.22f).coerceAtLeast(1.8f)
            checkPath.reset()
            checkPath.moveTo(bx - badgeR * 0.42f, by + badgeR * 0.02f)
            checkPath.lineTo(bx - badgeR * 0.12f, by + badgeR * 0.34f)
            checkPath.lineTo(bx + badgeR * 0.46f, by - badgeR * 0.30f)
            canvas.drawPath(checkPath, checkPaint)
        }
    }
}
