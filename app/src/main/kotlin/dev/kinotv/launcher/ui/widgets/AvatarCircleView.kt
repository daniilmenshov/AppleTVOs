package dev.kinotv.launcher.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.view.View
import dev.kinotv.launcher.ui.FocusShadowProvider
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.storage.AvatarStorage
import dev.kinotv.launcher.storage.MediaWorkPool
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reusable circular profile avatar used by ClockView (R0), Control Center header & Quick Profiles (R2),
 * and Full-screen Profile Picker S10 (R3).
 * - Automatically loads optional high-res 3D Memoji/Animoji drawables (`avatar_memoji_0..N` in drawable-nodpi)
 *   when bundled, falling back cleanly to local vector portraits (`ProfilePortraitPainter`) or initials.
 * - Supports both dark blurred Liquid Glass `+` button (R2) and light frosted glass `+` with dark plus (S10 R3).
 */
class AvatarCircleView(context: Context) : View(context), FocusShadowProvider {
    var initial: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var fallbackInitial: String = "K"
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

    /** When true (S10 R3), renders a light translucent Liquid Glass circle with dark slate `+`. */
    var lightGlassAddButton: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateShader = true
                invalidate()
            }
        }

    /** Optional shared blurred backdrop for R2 dark Liquid Glass `+` circle. */
    internal var sharedBackdrop: SharedGlassBackdrop? = null
    var virtualRectX: Int = 0
    var virtualRectY: Int = 0
    var virtualW: Int = 0
    var virtualH: Int = 0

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

    /** In S10 R3 Apple uses pure scale + shadow without a thick white ring (except HC/RM). */
    var showFocusRingInNormalMode: Boolean = true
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

    var reduceTransparency: Boolean = false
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
    var activeHeaderRing: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override val castsFocusShadow: Boolean
        get() = avatarFocused && !highContrast

    override val castsAmbientShadow: Boolean
        get() = !avatarFocused && !highContrast && width >= (64f * stageScale).toInt()

    override val ambientShadowAlphaMultiplier: Float
        get() = if (isAddButton && lightGlassAddButton) 0.24f else 0.36f

    override val shadowCornerRadiusVirtual: Float
        get() = 99f

    override val shadowCircular: Boolean
        get() = true

    override var focusShadowAlphaMultiplier: Float = 1f

    var profileId: String? = null
        set(value) {
            if (field != value) {
                field = value
                requestPhoto()
                invalidate()
            }
        }

    var profileIds: List<String> = emptyList()
        set(value) {
            if (field != value) {
                field = value.toList()
                invalidate()
            }
        }

    /** Optional spec: "memoji:<0..7>", "initials", "initials:<0..5>", or "photo:<filename>". */
    var avatarSpec: String? = null
        set(value) {
            if (field != value) {
                field = value
                requestPhoto()
                invalidateShader = true
                invalidate()
            }
        }

    /** 1-2 character monogram (e.g. "ДМ" or "Д") used in initials mode. */
    var monogram: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Renders a Liquid Glass photo-picker icon tile when no custom photo is available. */
    var isPhotoPickerTile: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateShader = true
                invalidate()
            }
        }

    var photoIcon: Drawable? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidate()
            }
        }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val monogramPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val badgeShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x44000000 }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFFFFFFF.toInt()
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFFFFFFFF.toInt()
    }
    private val checkPath = Path()
    private val clipPath = Path()
    private val rectF = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val srcRect = android.graphics.Rect()
    private val dstRect = RectF()
    private val portraitPainter = ProfilePortraitPainter()
    private var invalidateShader = true
    private var lastH = -1
    private var cachedGlassRim: Shader? = null
    private var monogramCx = Float.NaN
    private var monogramCy = Float.NaN
    private var monogramRadius = Float.NaN
    private var monogramTop = 0
    private var monogramBottom = 0
    private var memoVariant: Int? = null
    private var memoDrawable: Drawable? = null
    private var photo: Bitmap? = null
    private var photoGeneration = 0L
    private var hasBeenAttached = false
    private var avatarAttached = false
    internal var photoLoader: (Context, String) -> Bitmap? = { context, spec -> AvatarStorage.loadBitmap(context, spec) }

    private fun requestPhoto() {
        val generation = ++photoGeneration
        photo = null
        if (hasBeenAttached && !avatarAttached) return
        val spec = avatarSpec?.takeIf { it.startsWith("photo:") } ?: return
        val profile = profileId
        val appContext = context.applicationContext
        MediaWorkPool.submit {
            val bitmap = photoLoader(appContext, spec)
            MediaWorkPool.postMain {
                if (generation == photoGeneration && avatarSpec == spec && profileId == profile) {
                    photo = bitmap?.takeUnless { it.isRecycled }
                    invalidate()
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        hasBeenAttached = true
        avatarAttached = true
        if (photo == null && avatarSpec?.startsWith("photo:") == true) requestPhoto()
    }

    override fun onDetachedFromWindow() {
        avatarAttached = false
        photoGeneration++
        photo = null
        super.onDetachedFromWindow()
    }

    private fun ensureShaders(w: Float, h: Float) {
        if (!invalidateShader && lastH == h.toInt() && sheenPaint.shader != null) return
        invalidateShader = false
        lastH = h.toInt()
        if (w <= 0f || h <= 0f) return
        if (isAddButton || isPhotoPickerTile) {
            bgPaint.shader = null
            bgPaint.color = when {
                highContrast -> 0xE6283244.toInt()
                lightGlassAddButton -> if (reduceTransparency) 0xCC7098B5.toInt() else 0x46DCEEFB
                else -> if (reduceTransparency) 0xCC242D3C.toInt() else 0x56161E2B
            }
        } else {
            bgPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                gradientTop, gradientBottom,
                Shader.TileMode.CLAMP
            )
        }
        sheenPaint.shader = LinearGradient(
            0f, 0f, w * 0.6f, h * 0.65f,
            if (isAddButton && lightGlassAddButton) 0x36FFFFFF else 0x24FFFFFF,
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        cachedGlassRim = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(0x94FFFFFF.toInt(), 0x30FFFFFF, 0x1EFFFFFF, 0x40FFFFFF, 0x72FFFFFF),
            floatArrayOf(0f, 0.28f, 0.52f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun loadMemojiDrawable(variant: Int): Drawable? {
        if (memoVariant == variant) return memoDrawable
        memoVariant = variant
        val ids = resolveMemojiResIds(context)
        if (ids.isEmpty()) {
            memoDrawable = null
            return null
        }
        val resId = ids[variant.mod(ids.size)]
        memoDrawable = try {
            context.getDrawable(resId)?.mutate()
        } catch (_: Exception) {
            null
        }
        return memoDrawable
    }

    private fun drawGlassCircleBase(canvas: Canvas, cx: Float, cy: Float, circleR: Float) {
        val save = canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, circleR, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val backdrop = sharedBackdrop
        val useBlur = backdrop != null && !lightGlassAddButton && !highContrast && !reduceTransparency
        if (useBlur && virtualW > 0 && virtualH > 0) {
            rectF.set(cx - circleR, cy - circleR, cx + circleR, cy + circleR)
            val tint = backdrop.drawSlice(
                canvas,
                virtualRectX + translationX / stageScale,
                virtualRectY + translationY / stageScale,
                virtualW,
                virtualH,
                rectF,
                refractScale = 1.06f,
                clearGlass = true
            )
            bgPaint.shader = null
            bgPaint.color = tint ?: 0x48101824
            canvas.drawCircle(cx, cy, circleR, bgPaint)
        } else {
            canvas.drawCircle(cx, cy, circleR, bgPaint)
        }
        if (!highContrast) {
            canvas.drawCircle(cx, cy, circleR, sheenPaint)
        }
        canvas.restoreToCount(save)
    }

    private fun drawMonogram(canvas: Canvas, cx: Float, cy: Float, circleR: Float, paletteIdx: Int) {
        val pal = Theme.monogramPalette(paletteIdx)
        if (monogramCx != cx || monogramCy != cy || monogramRadius != circleR || monogramTop != pal.top || monogramBottom != pal.bottom) {
            monogramPaint.shader = LinearGradient(cx, cy - circleR, cx, cy + circleR, pal.top, pal.bottom, Shader.TileMode.CLAMP)
            monogramCx = cx
            monogramCy = cy
            monogramRadius = circleR
            monogramTop = pal.top
            monogramBottom = pal.bottom
        }
        canvas.drawCircle(cx, cy, circleR, monogramPaint)
        if (!highContrast) canvas.drawCircle(cx, cy, circleR, sheenPaint)
        val raw = monogram.trim().ifEmpty { initial.trim() }.ifEmpty { fallbackInitial }
        val label = raw.take(2)
        val scaleFactor = if (label.length > 1) 0.35f else 0.42f
        val virtualSize = (circleR * 2f * scaleFactor) / stageScale.coerceAtLeast(0.01f)
        Theme.configureTextPaint(textPaint, 600, virtualSize, stageScale, minPx = 10f)
        textPaint.color = 0xFFFFFFFF.toInt()
        textPaint.setShadowLayer(2f * stageScale, 0f, 1f * stageScale, 0x44000000)
        val ty = Theme.centeredBaseline(cy - circleR, circleR * 2f, textPaint)
        canvas.drawText(label, cx, ty, textPaint)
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
        ensureShaders(w, h)

        val spec = avatarSpec
        val customPhoto = photo?.takeUnless { it.isRecycled }

        when {
            isAddButton -> {
                drawGlassCircleBase(canvas, cx, cy, circleR)
                val plusColor = when {
                    lightGlassAddButton && !highContrast && !reduceTransparency -> 0xE01A3348.toInt()
                    else -> 0xF5FFFFFF.toInt()
                }
                val arm = circleR * if (lightGlassAddButton) 0.22f else 0.26f
                checkPaint.color = plusColor
                checkPaint.strokeWidth = (circleR * if (lightGlassAddButton) 0.056f else 0.074f).coerceAtLeast(2.2f)
                canvas.drawLine(cx - arm, cy, cx + arm, cy, checkPaint)
                canvas.drawLine(cx, cy - arm, cx, cy + arm, checkPaint)
            }
            customPhoto != null -> {
                val save = canvas.save()
                clipPath.reset()
                clipPath.addCircle(cx, cy, circleR, Path.Direction.CW)
                canvas.clipPath(clipPath)
                val side = min(customPhoto.width, customPhoto.height)
                val sx = (customPhoto.width - side) / 2
                val sy = (customPhoto.height - side) / 2
                srcRect.set(sx, sy, sx + side, sy + side)
                dstRect.set(cx - circleR, cy - circleR, cx + circleR, cy + circleR)
                canvas.drawBitmap(customPhoto, srcRect, dstRect, bitmapPaint)
                canvas.restoreToCount(save)
            }
            isPhotoPickerTile -> {
                drawGlassCircleBase(canvas, cx, cy, circleR)
                photoIcon?.let { dr ->
                    val side = (circleR * 0.92f).roundToInt().coerceAtLeast(16)
                    val l = (cx - side / 2f).roundToInt()
                    val t = (cy - side / 2f).roundToInt()
                    dr.setTint(0xF0FFFFFF.toInt())
                    dr.setBounds(l, t, l + side, t + side)
                    dr.draw(canvas)
                }
            }
            spec != null && spec.startsWith("initials") -> {
                val idx = spec.removePrefix("initials:").toIntOrNull()
                    ?: if (!profileId.isNullOrBlank()) {
                        Theme.avatarVariant(profileId!!, profileIds.ifEmpty { listOf(profileId!!) })
                    } else 0
                drawMonogram(canvas, cx, cy, circleR, idx)
            }
            spec != null && spec.startsWith("photo:") -> {
                // Missing custom photo file on disk falls back gracefully to monogram
                val idx = if (!profileId.isNullOrBlank()) {
                    Theme.avatarVariant(profileId!!, profileIds.ifEmpty { listOf(profileId!!) })
                } else 0
                drawMonogram(canvas, cx, cy, circleR, idx)
            }
            spec != null && spec.startsWith("memoji:") -> {
                val idx = spec.removePrefix("memoji:").toIntOrNull() ?: 0
                val memoji = loadMemojiDrawable(idx)
                if (memoji != null) {
                    val save = canvas.save()
                    clipPath.reset()
                    clipPath.addCircle(cx, cy, circleR, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                    memoji.setBounds(
                        (cx - circleR).roundToInt(),
                        (cy - circleR).roundToInt(),
                        (cx + circleR).roundToInt(),
                        (cy + circleR).roundToInt()
                    )
                    memoji.draw(canvas)
                    canvas.restoreToCount(save)
                } else {
                    drawMonogram(canvas, cx, cy, circleR, idx)
                }
            }
            !profileId.isNullOrBlank() -> {
                val ids = profileIds.ifEmpty { listOf(profileId!!) }
                val variant = Theme.avatarVariant(profileId!!, ids)
                val memoji = loadMemojiDrawable(variant)
                if (memoji != null) {
                    val save = canvas.save()
                    clipPath.reset()
                    clipPath.addCircle(cx, cy, circleR, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                    memoji.setBounds(
                        (cx - circleR).roundToInt(),
                        (cy - circleR).roundToInt(),
                        (cx + circleR).roundToInt(),
                        (cy + circleR).roundToInt()
                    )
                    memoji.draw(canvas)
                    canvas.restoreToCount(save)
                } else {
                    canvas.drawCircle(cx, cy, circleR, bgPaint)
                    if (!highContrast) canvas.drawCircle(cx, cy, circleR, sheenPaint)
                    portraitPainter.draw(canvas, cx, cy, circleR, profileId!!, ids, highContrast)
                }
            }
            else -> {
                drawMonogram(canvas, cx, cy, circleR, 0)
            }
        }

        // Border / focus ring
        val drawFocusRing = avatarFocused && (showFocusRingInNormalMode || highContrast || reduceMotion || isAddButton || isPhotoPickerTile)
        when {
            drawFocusRing -> {
                val sw = ((if (highContrast || reduceMotion) 4f else 2.4f) * stageScale).coerceAtLeast(1.5f)
                strokePaint.shader = null
                strokePaint.strokeWidth = sw
                strokePaint.color = Theme.FOCUS_STROKE
                canvas.drawCircle(cx, cy, (circleR - sw / 2f).coerceAtLeast(1f), strokePaint)
            }
            activeHeaderRing -> {
                val sw = (2.6f * stageScale).coerceAtLeast(1.8f)
                strokePaint.shader = null
                strokePaint.strokeWidth = sw
                strokePaint.color = 0xFFFFFFFF.toInt()
                canvas.drawCircle(cx, cy, (circleR - sw / 2f).coerceAtLeast(1f), strokePaint)
            }
            (isAddButton || isPhotoPickerTile) && !highContrast -> {
                val sw = (1.35f * stageScale).coerceAtLeast(1f)
                strokePaint.strokeWidth = sw
                strokePaint.shader = cachedGlassRim
                canvas.drawCircle(cx, cy, (circleR - sw / 2f).coerceAtLeast(1f), strokePaint)
                strokePaint.shader = null
            }
            drawSubtleBorder -> {
                val sw = (1.1f * stageScale).coerceAtLeast(1f)
                strokePaint.shader = null
                strokePaint.strokeWidth = sw
                strokePaint.color = if (highContrast) 0x99FFFFFF.toInt() else 0x36FFFFFF
                canvas.drawCircle(cx, cy, (circleR - sw / 2f).coerceAtLeast(1f), strokePaint)
            }
        }

        // Crisp borderless Apple green checkmark badge (#34C759) at top-right of active profile / avatar
        if (isActiveProfile && showActiveBadge && !isAddButton && circleR >= 36f * stageScale) {
            val badgeR = (circleR * 0.22f).coerceIn(14f * stageScale, 21f * stageScale)
            val bx = cx + circleR * 0.69f
            val by = cy - circleR * 0.69f
            canvas.drawCircle(bx, by + 2f * stageScale, badgeR + 1.5f * stageScale, badgeShadowPaint)
            badgePaint.color = 0xFF34C759.toInt()
            canvas.drawCircle(bx, by, badgeR, badgePaint)

            checkPaint.color = 0xFFFFFFFF.toInt()
            checkPaint.strokeWidth = (badgeR * 0.23f).coerceAtLeast(1.8f)
            checkPath.reset()
            checkPath.moveTo(bx - badgeR * 0.40f, by + badgeR * 0.03f)
            checkPath.lineTo(bx - badgeR * 0.10f, by + badgeR * 0.34f)
            checkPath.lineTo(bx + badgeR * 0.44f, by - badgeR * 0.28f)
            canvas.drawPath(checkPath, checkPaint)
        }
    }

    companion object {
        @Volatile
        private var memojiResIds: IntArray? = null

        private fun resolveMemojiResIds(context: Context): IntArray {
            memojiResIds?.takeIf { it.isNotEmpty() }?.let { return it }
            val pkg = context.packageName
            val res = context.resources
            val found = mutableListOf<Int>()
            for (i in 0..9) {
                val id = res.getIdentifier("avatar_memoji_$i", "drawable", pkg)
                if (id != 0) found.add(id)
            }
            return found.toIntArray().also { if (it.isNotEmpty()) memojiResIds = it }
        }
    }
}
