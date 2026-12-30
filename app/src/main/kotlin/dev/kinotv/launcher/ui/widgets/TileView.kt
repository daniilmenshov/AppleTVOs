package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.kinotv.launcher.ui.FocusRing
import dev.kinotv.launcher.ui.FocusShadowProvider
import dev.kinotv.launcher.ui.Motion
import dev.kinotv.launcher.ui.SpringValue
import dev.kinotv.launcher.ui.SpringFrames
import android.graphics.Matrix
import dev.kinotv.launcher.ui.Theme
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tile / Button view rendering app, local, folder, and Liquid Glass action cards (SPEC §4):
 * - Rich vertical card gradients + subtle top glass sheen (shaders cached outside onDraw).
 * - Banner bitmap: fitCenter on edge-colored card background.
 * - Square app icon bitmap: seamless sampled edge-color card with centered crisp icon (108px / 132px focused).
 * - Built-in vector icon: crisp tinted glyph (96px on 250x150 when icon-only) with optional label below.
 * - Optional localized status subtitle for uninstalled/updating apps.
 * - OK press feedback: scale 0.972 (70ms down / 100ms up via Motion.animateOrSnap).
 */
class TileView(context: Context) : View(context), FocusShadowProvider {
    var title: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var subtitle: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var bgColor: Int = Theme.GRAY
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var bannerEdgeColor: Int? = null
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var cornerRadiusVirtual: Float = 33f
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

    var stageScale: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var tileFocused: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
                (parent as? View)?.invalidate()
            }
        }

    var highContrast: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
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

    var reorderActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isEmptySlot: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var isUnavailableTile: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var isButton: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var alignStart: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var showTitleWithIcon: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var badgeText: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    internal var artworkColor: Int? = null
        set(value) {
            if (field == value) return
            field = value
            invalidateCardShader = true
            invalidate()
        }
    internal var folderPreview: FolderPreview? = null
        set(value) {
            field = value
            invalidate()
        }
    private val symbolShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x18000000 }
    private val symbolBounds = RectF()
    private var lightDirection = 0f

    var iconDrawable: Drawable? = null
        set(value) {
            artworkColor = null
            folderPreview = null
            invalidateCardShader = true
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    var iconBitmap: Bitmap? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    var isBannerDrawable: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var customTextColor: Int? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var drawStrokeWhenUnfocused: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    internal var glassBackdrop: SharedGlassBackdrop? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    var reduceTransparency: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isGlassToast: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isPopoverRow: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var isBorderlessKey: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var isRecessedInput: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var isDestructive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var trailingChevron: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var leadingIcon: Drawable? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    var segmentSelected: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var isSettingsRow: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateCardShader = true
                invalidate()
            }
        }

    var glassVirtualX: Int = 0
    var glassVirtualY: Int = 0
    var glassVirtualW: Int = 0
    var glassVirtualH: Int = 0

    /**
     * Monotonic generation tag used by callers to discard stale async icon loads after rebind.
     */
    var iconBindTag: Long = 0L

    override val castsFocusShadow: Boolean
        get() = tileFocused && !highContrast && !isEmptySlot &&
            !isPopoverRow && !isBorderlessKey && !isRecessedInput

    override val castsAmbientShadow: Boolean
        get() = !tileFocused && !highContrast && !isPopoverRow && !isBorderlessKey && !isRecessedInput && !isSettingsRow &&
            (isGlassToast || (isButton && glassBackdrop != null))

    override val ambientShadowAlphaMultiplier: Float
        get() = 0.40f

    override val shadowCornerRadiusVirtual: Float
        get() = cornerRadiusVirtual

    override val shadowElevationScale: Float
        get() = when {
            isSettingsRow && tileFocused -> 0.58f
            reorderActive && tileFocused -> 1.35f
            else -> 1f
        }

    private val focus = SpringValue(1f)
    private val press = SpringValue(1f)
    private val tilt = SpringValue(0f)
    private val lightMatrix = Matrix()
    private var layoutWidth = 1f
    private val frames = SpringFrames(finish = {
        focus.reset(focus.target)
        press.reset(press.target)
        tilt.reset(0f)
        applyMotion()
    }) { seconds ->
        val focusing = focus.advance(seconds)
        val pressing = press.advance(seconds)
        val tilting = tilt.advance(seconds)
        applyMotion()
        focusing || pressing || tilting
    }
    private var isPressActive: Boolean = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val iconLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val rectF = RectF()
    private val srcRect = Rect()
    private val dstRectF = RectF()
    private val focusRing = FocusRing()

    private var invalidateCardShader = true
    private var lastShaderH = -1
    private var lastIconLightW = -1
    private var lastIconLightH = -1
    private var lastIconLightFocused: Boolean? = null
    private var lastIconLightContrast: Boolean? = null

    private fun applyMotion() {
        val visualScale = focus.position / layoutWidth * press.position
        scaleX = visualScale
        scaleY = visualScale
        val direction = tilt.position.coerceIn(-1f, 1f)
        rotationY = direction * 2.4f
        lightDirection = direction * 4f
        invalidate()
        if (castsFocusShadow || castsAmbientShadow) {
            (parent as? View)?.invalidate()
        }
    }

    /** Focus is measured in virtual pixels, separately from the transient OK scale. */
    internal fun moveFocus(width: Float, target: Float, direction: Float, immediate: Boolean, systemScale: Float) {
        layoutWidth = width
        if (immediate || systemScale <= 0f) {
            frames.stop()
            focus.reset(target)
            tilt.reset(0f)
            press.reset(1f)
            isPressActive = false
        } else {
            focus.retarget(
                target,
                if (tileFocused) Motion.TILE_FOCUS_IN_OMEGA else Motion.TILE_FOCUS_OUT_OMEGA,
                if (tileFocused) Motion.TILE_FOCUS_IN_DAMPING else Motion.TILE_FOCUS_OUT_DAMPING
            )
            if (tileFocused && direction != 0f && !highContrast) {
                tilt.impulse(direction.coerceIn(-1f, 1f) * 48f)
                tilt.retarget(0f, Motion.TILE_TILT_OMEGA, Motion.TILE_TILT_DAMPING)
            } else if (!tileFocused) {
                tilt.reset(0f)
                if (isPressActive) {
                    isPressActive = false
                    press.retarget(1f, 38f, .82f)
                }
            }
            frames.start(systemScale)
        }
        applyMotion()
    }

    fun applyWiggleRotation(degrees: Float) {
        if (rotation != degrees) {
            rotation = degrees
        }
    }

    fun resolveMorphFillColor(): Int = resolveEffectiveBaseBg()

    fun setPressedVisual(pressed: Boolean, reduceMotion: Boolean, systemAnimatorScale: Float) {
        if (pressed == isPressActive) return
        isPressActive = pressed
        if (reduceMotion || systemAnimatorScale <= 0f) {
            frames.stop()
            focus.reset(focus.target)
            tilt.reset(0f)
            press.reset(1f)
        } else {
            press.retarget(if (pressed) Motion.PRESS_SCALE else 1f, if (pressed) 55f else 38f,
                if (pressed) 1f else .82f)
            frames.start(systemAnimatorScale)
        }
        applyMotion()
    }

    fun resetPressImmediate() {
        frames.stop()
        isPressActive = false
        press.reset(1f)
        focus.reset(focus.target)
        tilt.reset(0f)
        applyMotion()
    }

    override fun onDetachedFromWindow() {
        resetPressImmediate()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cameraDistance = maxOf(800f, w * 9f)
        if (h != lastShaderH) {
            lastShaderH = h
            invalidateCardShader = true
            sheenPaint.shader = if (h > 0) {
                LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(0x22FFFFFF, 0x08FFFFFF, 0x00FFFFFF),
                    floatArrayOf(0f, 0.28f, 0.55f),
                    Shader.TileMode.CLAMP
                )
            } else null
        }
    }

    private var lastGlassRimW = -1
    private var lastGlassRimH = -1
    private var glassRimShader: Shader? = null

    private fun ensureGlassRim(w: Float, h: Float) {
        val wi = w.roundToInt()
        val hi = h.roundToInt()
        if (wi <= 0 || hi <= 0 || (wi == lastGlassRimW && hi == lastGlassRimH && glassRimShader != null)) return
        lastGlassRimW = wi
        lastGlassRimH = hi
        glassRimShader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(0x9EFFFFFF.toInt(), 0x2EFFFFFF, 0x1AFFFFFF, 0x38FFFFFF, 0x7EFFFFFF),
            floatArrayOf(0f, 0.25f, 0.50f, 0.77f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun hasSeamlessBitmapColor(): Boolean =
        iconBitmap != null && !isButton && bannerEdgeColor != null

    private val chevronPath = Path()
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private fun resolveEffectiveBaseBg(): Int = when {
        isSettingsRow -> when {
            tileFocused -> 0xFFFFFFFF.toInt()
            highContrast -> 0xFFFFFFFF.toInt()
            reduceTransparency -> 0xFFE9ECF1.toInt()
            else -> 0xC4FFFFFF.toInt()
        }
        isPopoverRow -> if (tileFocused) {
            if (highContrast) Theme.BUTTON_FOCUSED else 0xFFFFFFFF.toInt()
        } else {
            Color.TRANSPARENT
        }
        isBorderlessKey -> when {
            tileFocused -> if (highContrast) Theme.BUTTON_FOCUSED else 0xFFFFFFFF.toInt()
            segmentSelected -> 0x42FFFFFF
            else -> Color.TRANSPARENT
        }
        isRecessedInput -> if (tileFocused) 0x7A101A26 else 0x5E070C13
        isButton && tileFocused -> if (highContrast || reduceTransparency) Theme.BUTTON_FOCUSED else 0xF0FFFFFF.toInt()
        isGlassToast -> if (highContrast) Theme.GLASS_HIGH_CONTRAST else if (reduceTransparency) Theme.GLASS_SOLID else 0x52101B29
        isButton -> if (highContrast) Theme.BUTTON else if (reduceTransparency) 0xCC283244.toInt() else 0x26FFFFFF
        isEmptySlot -> 0x44192233
        isUnavailableTile -> 0xCC242C3D.toInt()
        hasSeamlessBitmapColor() -> bannerEdgeColor!!
        else -> artworkColor ?: bgColor
    }

    private fun ensureCardShader(h: Float, effectiveBg: Int) {
        if (!invalidateCardShader && bgPaint.shader != null && h.roundToInt() == lastShaderH) return
        invalidateCardShader = false
        lastShaderH = h.roundToInt()
        if (h <= 0f || isButton || isPopoverRow || isBorderlessKey || isRecessedInput || isSettingsRow || isEmptySlot ||
            hasSeamlessBitmapColor() || Color.alpha(effectiveBg) < 200
        ) {
            bgPaint.shader = null
            bgPaint.color = effectiveBg
        } else {
            val topCol = shiftBrightness(effectiveBg, if (Theme.isLightColor(effectiveBg)) 1.03f else 1.24f)
            val botCol = shiftBrightness(effectiveBg, if (Theme.isLightColor(effectiveBg)) 0.90f else 0.78f)
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(topCol, effectiveBg, botCol),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun updateIconLighting(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        if (lastIconLightW == w.roundToInt() && lastIconLightH == h.roundToInt() && lastIconLightFocused == tileFocused &&
            lastIconLightContrast == highContrast
        ) return
        lastIconLightW = w.roundToInt()
        lastIconLightH = h.roundToInt()
        lastIconLightFocused = tileFocused
        lastIconLightContrast = highContrast
        iconLightPaint.shader = if (highContrast) null else {
            val focusAlpha = if (tileFocused) 0x24 else 0x16
            RadialGradient(
                w / 2f,
                h * 0.34f,
                (h * 0.94f).coerceAtLeast(1f),
                intArrayOf((focusAlpha shl 24) or 0xFFFFFF, 0x09FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun isFullBleedDrawable(icon: Drawable?): Boolean =
        icon != null && icon.intrinsicWidth > icon.intrinsicHeight * 1.25f

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = (cornerRadiusVirtual * stageScale).coerceAtMost(min(w, h) / 2f)
        rectF.set(0f, 0f, w, h)

        val effectiveBg = resolveEffectiveBaseBg()
        ensureCardShader(h, effectiveBg)

        val bmp = iconBitmap?.takeIf { !it.isRecycled }
        val icon = iconDrawable
        val fullBleed = !isButton && !isPopoverRow && !isBorderlessKey && !isRecessedInput && !isSettingsRow &&
            bmp == null && isFullBleedDrawable(icon)
        val preview = folderPreview
        val isFolderGlass = preview != null && !isUnavailableTile && !isButton && !showTitleWithIcon

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rectF, r, r, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val flatSpecial = isPopoverRow || isBorderlessKey || isRecessedInput || isSettingsRow
        if (flatSpecial) {
            if (Color.alpha(effectiveBg) > 0) {
                bgPaint.shader = null
                bgPaint.color = effectiveBg
                canvas.drawRect(rectF, bgPaint)
            }
        } else if (!fullBleed || isUnavailableTile || isFolderGlass) {
            val useGlassSlice = (isButton || isGlassToast) && !tileFocused &&
                !highContrast && !reduceTransparency && glassBackdrop != null &&
                glassVirtualW > 0 && glassVirtualH > 0
            if (useGlassSlice) {
                val sliceTint = glassBackdrop!!.drawSlice(
                    canvas = canvas,
                    x = glassVirtualX + translationX / stageScale,
                    y = glassVirtualY + translationY / stageScale,
                    w = glassVirtualW,
                    h = glassVirtualH,
                    rect = rectF,
                    refractScale = 1.06f,
                    clearGlass = true
                )
                bgPaint.shader = null
                bgPaint.color = sliceTint ?: effectiveBg
                canvas.drawRect(rectF, bgPaint)
                if (isGlassToast) {
                    bgPaint.color = 0x2E0A121C
                    canvas.drawRect(rectF, bgPaint)
                }
                canvas.drawRect(rectF, sheenPaint)
            } else {
                canvas.drawRect(rectF, bgPaint)
                if ((isButton || isGlassToast) && !tileFocused && !highContrast && !reduceTransparency) {
                    canvas.drawRect(rectF, sheenPaint)
                } else if (!isEmptySlot && !isButton && !isGlassToast && !hasSeamlessBitmapColor() && !isFolderGlass && Color.alpha(effectiveBg) >= 200) {
                    canvas.drawRect(rectF, sheenPaint)
                }
            }
        }

        val fg = customTextColor ?: when {
            isSettingsRow -> if (tileFocused) 0xFF111216.toInt() else 0xFF22242A.toInt()
            isPopoverRow && isDestructive -> if (tileFocused) 0xFFD92B20.toInt() else 0xFFFF453A.toInt()
            isPopoverRow -> if (tileFocused) 0xFF111114.toInt() else 0xF0FFFFFF.toInt()
            isBorderlessKey -> when {
                tileFocused -> 0xFF111114.toInt()
                segmentSelected -> 0xFFFFFFFF.toInt()
                else -> 0xD8F2F6FC.toInt()
            }
            isRecessedInput -> 0xF2FFFFFF.toInt()
            isGlassToast -> Theme.TEXT_PRIMARY
            isButton && !tileFocused && !highContrast -> Theme.TEXT_PRIMARY
            else -> Theme.textColorForBackground(effectiveBg)
        }

        if (isSettingsRow) {
            drawSettingsRow(canvas, fg, w, h)
        } else if (isPopoverRow) {
            drawPopoverRow(canvas, fg, w, h)
        } else if (isBorderlessKey) {
            drawBorderlessKey(canvas, fg, w, h)
        } else if (preview != null && isFolderGlass) {
            preview.draw(canvas, w, h)
        } else if (!isButton && !isGlassToast && !isRecessedInput && bmp != null) {
            drawBitmapIcon(canvas, bmp, w, h)
        } else if (!isButton && !isGlassToast && !isRecessedInput && icon != null) {
            drawDrawableIcon(canvas, icon, fg, w, h)
        } else if (title.isNotEmpty()) {
            drawTextOnly(canvas, fg, w, h)
        }

        // Dynamic focus specular light sweep (skip on pure white full-bleed cards so whites stay pure #FFFFFF)
        if (!flatSpecial && !isEmptySlot && !isButton && !isGlassToast && !isUnavailableTile && !hasSeamlessBitmapColor() &&
            (!fullBleed || (tileFocused && !Theme.isLightColor(effectiveBg)))
        ) {
            updateIconLighting(w, h)
            iconLightPaint.shader?.let {
                lightMatrix.setTranslate(-lightDirection * stageScale * 2f, 0f)
                it.setLocalMatrix(lightMatrix)
                canvas.drawRect(rectF, iconLightPaint)
            }
        }

        // Optional right-side badge (e.g., checkmark / toggle value)
        val badge = badgeText
        if (badge != null && isButton && !flatSpecial) {
            textPaint.color = fg
            Theme.configureTextPaint(textPaint, 500, textSizeVirtual * 0.85f, stageScale, minPx = 10f)
            textPaint.textAlign = Paint.Align.RIGHT
            val padH = 22f * stageScale
            val ty = Theme.centeredBaseline(0f, h, textPaint)
            canvas.drawText(badge, w - padH, ty, textPaint)
        }

        canvas.restoreToCount(save)

        // Borders / focus ring
        when {
            reorderActive && tileFocused -> {
                focusRing.drawInsetRing(
                    canvas, 0f, 0f, w, h, r, stageScale,
                    highContrast = true, reduceMotion = true,
                    color = Theme.GOLD
                )
            }
            isSettingsRow -> {
                if (tileFocused && highContrast) {
                    focusRing.drawInsetRing(
                        canvas, 0f, 0f, w, h, r, stageScale,
                        highContrast = true, reduceMotion = true,
                        color = 0xFF000000.toInt()
                    )
                } else {
                    val sw = (if (highContrast) 1.6f else 1.1f) * stageScale.coerceAtLeast(1f)
                    val half = sw / 2f
                    borderPaint.shader = null
                    borderPaint.strokeWidth = sw
                    borderPaint.color = when {
                        highContrast -> 0x66000000
                        tileFocused -> 0x1A000000
                        else -> 0x14000000
                    }
                    rectF.set(half, half, w - half, h - half)
                    canvas.drawRoundRect(rectF, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), borderPaint)
                }
            }
            isRecessedInput -> {
                val sw = (if (tileFocused) 2.2f else 1.25f) * stageScale
                val half = sw / 2f
                borderPaint.shader = null
                borderPaint.strokeWidth = sw
                borderPaint.color = if (tileFocused) 0xCCFFFFFF.toInt() else 0x28FFFFFF
                rectF.set(half, half, w - half, h - half)
                canvas.drawRoundRect(rectF, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), borderPaint)
            }
            (isPopoverRow || isBorderlessKey) -> {
                if (tileFocused && highContrast) {
                    focusRing.drawInsetRing(
                        canvas, 0f, 0f, w, h, r, stageScale,
                        highContrast = true, reduceMotion = true
                    )
                }
            }
            tileFocused -> {
                focusRing.drawInsetRing(
                    canvas, 0f, 0f, w, h, r, stageScale,
                    highContrast = highContrast, reduceMotion = reduceMotion
                )
            }
            (isButton || isGlassToast) && !highContrast -> {
                val sw = (1.25f * stageScale).coerceAtLeast(1f)
                val half = sw / 2f
                borderPaint.strokeWidth = sw
                ensureGlassRim(w, h)
                borderPaint.shader = glassRimShader
                rectF.set(half, half, w - half, h - half)
                canvas.drawRoundRect(rectF, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), borderPaint)
                borderPaint.shader = null
            }
            drawStrokeWhenUnfocused -> {
                val sw = (if (isFolderGlass) 1.5f else 1f) * stageScale.coerceAtLeast(1f)
                val half = sw / 2f
                borderPaint.shader = null
                borderPaint.strokeWidth = sw
                borderPaint.color = when {
                    isFolderGlass -> 0x66FFFFFF
                    isEmptySlot -> 0x48FFFFFF
                    isButton -> if (highContrast) 0x80FFFFFF.toInt() else 0x44FFFFFF
                    else -> if (highContrast) 0x66FFFFFF else 0x22FFFFFF
                }
                rectF.set(half, half, w - half, h - half)
                canvas.drawRoundRect(rectF, (r - half).coerceAtLeast(0f), (r - half).coerceAtLeast(0f), borderPaint)
            }
        }
    }

    private fun drawSettingsRow(canvas: Canvas, fg: Int, w: Float, h: Float) {
        val padL = 26f * stageScale
        val chevronReserve = if (trailingChevron) 44f * stageScale else 26f * stageScale
        var badgeW = 0f
        val badge = badgeText
        if (!badge.isNullOrEmpty()) {
            val badgeCol = when {
                tileFocused && highContrast -> 0xFF000000.toInt()
                tileFocused -> 0xFF454954.toInt()
                highContrast -> 0xFF2B2F38.toInt()
                else -> 0xFF6B707B.toInt()
            }
            subPaint.color = badgeCol
            Theme.configureTextPaint(subPaint, 500, textSizeVirtual * 0.90f, stageScale, minPx = 10f)
            subPaint.textAlign = Paint.Align.RIGHT
            val badgeRight = w - chevronReserve
            val maxBadgeW = (w * 0.36f).coerceAtLeast(1f)
            val displayBadge = TextUtils.ellipsize(badge, subPaint, maxBadgeW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(displayBadge, badgeRight, Theme.centeredBaseline(0f, h, subPaint), subPaint)
            badgeW = subPaint.measureText(displayBadge) + 18f * stageScale
        }
        val availW = (w - padL - chevronReserve - badgeW).coerceAtLeast(1f)
        if (title.isNotEmpty()) {
            textPaint.color = fg
            Theme.configureTextPaint(textPaint, if (tileFocused) 600 else 500, textSizeVirtual, stageScale, minPx = 10f)
            val measured = textPaint.measureText(title)
            if (measured > availW) {
                textPaint.textSize = (textPaint.textSize * (availW / measured)).coerceAtLeast(textPaint.textSize * 0.78f)
            }
            val displayTitle = TextUtils.ellipsize(title, textPaint, availW, TextUtils.TruncateAt.END).toString()
            textPaint.textAlign = if (alignStart) Paint.Align.LEFT else Paint.Align.CENTER
            val tx = if (alignStart) padL else w / 2f
            canvas.drawText(displayTitle, tx, Theme.centeredBaseline(0f, h, textPaint), textPaint)
        }
        if (trailingChevron) {
            val cw = 7.5f * stageScale
            val ch = 13f * stageScale
            val cx = w - 26f * stageScale
            val cy = h / 2f
            chevronPaint.color = when {
                tileFocused && highContrast -> 0xFF000000.toInt()
                tileFocused -> 0xFF3C404A.toInt()
                else -> 0xFF8C919C.toInt()
            }
            chevronPaint.strokeWidth = (2.4f * stageScale).coerceAtLeast(1.5f)
            chevronPath.reset()
            chevronPath.moveTo(cx - cw * 0.5f, cy - ch * 0.5f)
            chevronPath.lineTo(cx + cw * 0.5f, cy)
            chevronPath.lineTo(cx - cw * 0.5f, cy + ch * 0.5f)
            canvas.drawPath(chevronPath, chevronPaint)
        }
    }

    private fun drawPopoverRow(canvas: Canvas, fg: Int, w: Float, h: Float) {
        val lead = leadingIcon
        if (lead != null) {
            val side = (28f * stageScale).coerceAtMost(h * 0.56f)
            val ix = 22f * stageScale
            val iy = (h - side) / 2f
            lead.setTint(fg)
            lead.setBounds(ix.roundToInt(), iy.roundToInt(), (ix + side).roundToInt(), (iy + side).roundToInt())
            lead.draw(canvas)
        }
        val textX = 64f * stageScale
        val rightPad = if (trailingChevron) 48f * stageScale else 22f * stageScale
        val availW = (w - textX - rightPad).coerceAtLeast(1f)
        if (title.isNotEmpty()) {
            textPaint.color = fg
            Theme.configureTextPaint(textPaint, if (tileFocused) 600 else 500, textSizeVirtual, stageScale, minPx = 10f)
            val measured = textPaint.measureText(title)
            if (measured > availW) {
                textPaint.textSize = (textPaint.textSize * (availW / measured)).coerceAtLeast(textPaint.textSize * 0.80f)
            }
            val displayText = TextUtils.ellipsize(title, textPaint, availW, TextUtils.TruncateAt.END).toString()
            textPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(displayText, textX, Theme.centeredBaseline(0f, h, textPaint), textPaint)
        }
        if (trailingChevron) {
            val cw = 8f * stageScale
            val ch = 14f * stageScale
            val cx = w - 26f * stageScale
            val cy = h / 2f
            chevronPaint.color = if (tileFocused) 0xAA111114.toInt() else 0xB8FFFFFF.toInt()
            chevronPaint.strokeWidth = (2.6f * stageScale).coerceAtLeast(1.6f)
            chevronPath.reset()
            chevronPath.moveTo(cx - cw * 0.5f, cy - ch * 0.5f)
            chevronPath.lineTo(cx + cw * 0.5f, cy)
            chevronPath.lineTo(cx - cw * 0.5f, cy + ch * 0.5f)
            canvas.drawPath(chevronPath, chevronPaint)
        }
    }

    private fun drawBorderlessKey(canvas: Canvas, fg: Int, w: Float, h: Float) {
        val lead = leadingIcon
        if (lead != null) {
            val side = (32f * stageScale).coerceAtMost(min(w, h) * 0.56f)
            val ix = (w - side) / 2f
            val iy = (h - side) / 2f
            lead.setTint(fg)
            lead.setBounds(ix.roundToInt(), iy.roundToInt(), (ix + side).roundToInt(), (iy + side).roundToInt())
            lead.draw(canvas)
            return
        }
        if (title.isNotEmpty()) {
            textPaint.color = fg
            val weight = when {
                tileFocused -> 600
                segmentSelected -> 600
                else -> 400
            }
            Theme.configureTextPaint(textPaint, weight, textSizeVirtual, stageScale, minPx = 10f)
            val padH = 8f * stageScale
            val availW = (w - padH * 2f).coerceAtLeast(1f)
            val measured = textPaint.measureText(title)
            if (measured > availW) {
                textPaint.textSize = (textPaint.textSize * (availW / measured)).coerceAtLeast(textPaint.textSize * 0.72f)
            }
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(title, w / 2f, Theme.centeredBaseline(0f, h, textPaint), textPaint)
        }
    }

    private fun drawBitmapIcon(canvas: Canvas, bmp: Bitmap, w: Float, h: Float) {
        if (isBannerDrawable) {
            val scale = min(w / bmp.width.toFloat(), h / bmp.height.toFloat())
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val left = (w - dw) / 2f
            val top = (h - dh) / 2f
            srcRect.set(0, 0, bmp.width, bmp.height)
            dstRectF.set(left, top, left + dw, top + dh)
            canvas.drawBitmap(bmp, srcRect, dstRectF, bitmapPaint)
        } else {
            val target = (if (tileFocused) 132f else 108f) * stageScale
            val side = target.coerceAtMost(min(w, h) * 0.72f)
            val left = (w - side) / 2f
            val top = (h - side) / 2f
            srcRect.set(0, 0, bmp.width, bmp.height)
            dstRectF.set(left, top, left + side, top + side)
            canvas.drawBitmap(bmp, srcRect, dstRectF, bitmapPaint)
        }
    }

    private fun drawDrawableIcon(canvas: Canvas, icon: Drawable, fg: Int, w: Float, h: Float) {
        val fullBleed = isFullBleedDrawable(icon)
        val hasLabel = showTitleWithIcon && title.isNotEmpty()
        val hasSub = hasLabel && !subtitle.isNullOrBlank()

        if (fullBleed) {
            icon.clearColorFilter()
            icon.alpha = if (isUnavailableTile) 128 else 255
            val iw = icon.intrinsicWidth.coerceAtLeast(1).toFloat()
            val ih = icon.intrinsicHeight.coerceAtLeast(1).toFloat()
            val scale = maxOf(w / iw, h / ih)
            val dw = iw * scale
            val dh = ih * scale
            val il = ((w - dw) / 2f).roundToInt()
            val it = ((h - dh) / 2f).roundToInt()
            icon.setBounds(il, it, (il + dw).roundToInt(), (it + dh).roundToInt())
            icon.draw(canvas)

            if (hasLabel) {
                // Readable bottom scrim pill when large-text captions or unavailable/updating subtitles are requested
                val scrimTop = if (hasSub) h * 0.42f else h * 0.58f
                symbolBounds.set(0f, scrimTop, w, h)
                symbolShadow.color = 0xC80C121D.toInt()
                canvas.drawRect(symbolBounds, symbolShadow)
                symbolShadow.color = 0x18000000

                val padH = 14f * stageScale
                val availW = (w - padH * 2f).coerceAtLeast(1f)
                textPaint.color = Theme.TEXT_PRIMARY
                Theme.configureTextPaint(textPaint, 600, textSizeVirtual * (if (hasSub) 0.70f else 0.74f), stageScale, minPx = 10f)
                textPaint.textAlign = Paint.Align.CENTER
                val titleDisplay = Theme.ellipsizeText(title, textPaint, availW)
                if (hasSub) {
                    canvas.drawText(titleDisplay, w / 2f, Theme.centeredBaseline(h * 0.46f, h * 0.25f, textPaint), textPaint)
                    subPaint.color = 0xE6D4DCEF.toInt()
                    Theme.configureTextPaint(subPaint, 400, textSizeVirtual * 0.54f, stageScale, minPx = 9f)
                    subPaint.textAlign = Paint.Align.CENTER
                    val subDisplay = Theme.ellipsizeText(subtitle.orEmpty(), subPaint, availW)
                    canvas.drawText(subDisplay, w / 2f, Theme.centeredBaseline(h * 0.72f, h * 0.22f, subPaint), subPaint)
                } else {
                    canvas.drawText(titleDisplay, w / 2f, Theme.centeredBaseline(h * 0.60f, h * 0.36f, textPaint), textPaint)
                }
            }
            return
        }

        if (isBannerDrawable) {
            val iw = icon.intrinsicWidth.coerceAtLeast(1).toFloat()
            val ih = icon.intrinsicHeight.coerceAtLeast(1).toFloat()
            val scale = min(w / iw, h / ih)
            val dw = iw * scale
            val dh = ih * scale
            val il = ((w - dw) / 2f).toInt()
            val it = ((h - dh) / 2f).toInt()
            icon.setBounds(il, it, (il + dw).toInt(), (it + dh).toInt())
            icon.draw(canvas)
            return
        }

        val useArtwork = artworkColor != null && !isUnavailableTile
        if (artworkColor == null) icon.setTint(if (isUnavailableTile) 0xB8D4DCEF.toInt() else fg)
        if (artworkColor != null) icon.alpha = if (isUnavailableTile) 140 else 255

        if (!hasLabel) {
            // Larger centered emblems keep their optical weight at TV viewing distance.
            val side = (min(w, h) * if (useArtwork) 0.74f else 0.64f).coerceAtLeast(22f)
            val il = ((w - side) / 2f).toInt()
            val it = ((h - side) / 2f).toInt()
            icon.setBounds(il, it, (il + side).toInt(), (it + side).toInt())
            if (useArtwork && !highContrast) {
                val depth = h * .023f
                val shift = lightDirection * stageScale
                val save = canvas.save()
                canvas.translate(shift, 0f)
                symbolBounds.set(w * .32f, h * .78f, w * .68f, h * .86f)
                canvas.drawOval(symbolBounds, symbolShadow)
                canvas.translate(0f, depth)
                icon.alpha = 48
                icon.draw(canvas)
                canvas.translate(0f, -depth)
                icon.alpha = 255
                icon.draw(canvas)
                canvas.restoreToCount(save)
            } else {
                icon.draw(canvas)
            }
            return
        }

        if (hasSub) {
            // Unavailable / Updating card: icon + title + localized status subtitle
            val iconSide = (h * 0.30f).coerceAtLeast(16f)
            val il = ((w - iconSide) / 2f).toInt()
            val it = (h * 0.14f).toInt()
            icon.setBounds(il, it, (il + iconSide).toInt(), (it + iconSide).toInt())
            icon.draw(canvas)

            val padH = 14f * stageScale
            val availW = (w - padH * 2f).coerceAtLeast(1f)
            textPaint.color = fg
            Theme.configureTextPaint(textPaint, 500, textSizeVirtual * 0.72f, stageScale, minPx = 10f)
            textPaint.textAlign = Paint.Align.CENTER
            val titleDisplay = TextUtils.ellipsize(title, textPaint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(titleDisplay, w / 2f, Theme.centeredBaseline(h * 0.48f, h * 0.24f, textPaint), textPaint)

            subPaint.color = 0xCCD4DCEF.toInt()
            Theme.configureTextPaint(subPaint, 400, textSizeVirtual * 0.56f, stageScale, minPx = 9f)
            subPaint.textAlign = Paint.Align.CENTER
            val subDisplay = TextUtils.ellipsize(subtitle.orEmpty(), subPaint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(subDisplay, w / 2f, Theme.centeredBaseline(h * 0.72f, h * 0.22f, subPaint), subPaint)
        } else {
            // Folder / Empty / Large-text card: crisp centered icon + clean label underneath
            val iconSide = (h * 0.42f).coerceAtLeast(18f)
            val il = ((w - iconSide) / 2f).toInt()
            val it = (h * 0.16f).toInt()
            icon.setBounds(il, it, (il + iconSide).toInt(), (it + iconSide).toInt())
            icon.draw(canvas)

            val padH = 16f * stageScale
            val availW = (w - padH * 2f).coerceAtLeast(1f)
            textPaint.color = fg
            Theme.configureTextPaint(textPaint, 500, textSizeVirtual * 0.76f, stageScale, minPx = 10f)
            textPaint.textAlign = Paint.Align.CENTER
            val displayText = TextUtils.ellipsize(title, textPaint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(displayText, w / 2f, Theme.centeredBaseline(h * 0.62f, h * 0.30f, textPaint), textPaint)
        }
    }

    private fun drawTextOnly(canvas: Canvas, fg: Int, w: Float, h: Float) {
        textPaint.color = fg
        val weight = when {
            isRecessedInput -> 400
            isButton && tileFocused -> 700
            else -> 500
        }
        Theme.configureTextPaint(textPaint, weight, textSizeVirtual, stageScale, minPx = 10f)
        val baseSize = textPaint.textSize
        val padH = (if (isRecessedInput) 28f else if (isButton) 26f else 18f) * stageScale
        val rightReserve = if (!badgeText.isNullOrEmpty() && isButton && !isRecessedInput) 110f * stageScale else 0f
        val availW = (w - padH * 2f - rightReserve).coerceAtLeast(1f)
        if (!isButton && !isRecessedInput && textPaint.measureText(title) > availW && h >= 80f * stageScale) {
            // Readable 2-line fallback tile when no app icon is available
            textPaint.textSize = (baseSize * 0.82f).coerceAtLeast(14f * stageScale)
            textPaint.textAlign = Paint.Align.LEFT
            val layout = StaticLayout.Builder
                .obtain(title, 0, title.length, textPaint, availW.toInt().coerceAtLeast(1))
                .setAlignment(if (alignStart) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, Theme.LINE_HEIGHT_MULTIPLIER)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            val dy = ((h - layout.height) / 2f).coerceAtLeast(0f)
            val save = canvas.save()
            canvas.translate(padH, dy)
            layout.draw(canvas)
            canvas.restoreToCount(save)
            return
        }
        if (isButton && title.isNotEmpty()) {
            val measured = textPaint.measureText(title)
            if (measured > availW) {
                val fitted = (baseSize * (availW / measured)).coerceAtLeast(baseSize * 0.78f)
                textPaint.textSize = fitted
            }
        }
        val displayText = TextUtils.ellipsize(title, textPaint, availW, TextUtils.TruncateAt.END).toString()
        textPaint.textAlign = if (alignStart) Paint.Align.LEFT else Paint.Align.CENTER
        val tx = if (alignStart) padH else w / 2f
        val ty = Theme.centeredBaseline(0f, h, textPaint)
        canvas.drawText(displayText, tx, ty, textPaint)
    }

    private fun shiftBrightness(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).roundToInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).roundToInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }
}
