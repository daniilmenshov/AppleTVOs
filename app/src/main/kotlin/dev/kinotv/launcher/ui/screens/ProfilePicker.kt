package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.R
import dev.kinotv.launcher.ui.Motion
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AvatarCircleView
import dev.kinotv.launcher.ui.widgets.ClockView
import kotlin.math.roundToInt

/**
 * S10 Full-screen Profile Picker (R3):
 * - Cached 480x270 RGB_565 (~259 KB) soft cool sky-blue blurred backdrop with warm peach corner top-left.
 * - Single horizontal row centered at Y=520 with no panel and no large header title.
 * - Step = 196px; unfocused d=172, focused d=198 (11px clearance, zero neighbor overlap); label at Y=630.
 * - For 4 profiles + Add (5 items): centers X = 566, 762, 958, 1154, 1350.
 * - Smaller counts auto-center around X=958; > 6 items scroll horizontally keeping focus visible.
 */
class ProfilePicker(
    private val context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String
) {
    private val backdrop = ProfileBackdropView(context)
    private val poolSize = Layout.MAX_PROFILES + 1 // up to MAX_PROFILES + Add
    private val avatars = List(poolSize) {
        AvatarCircleView(context).apply {
            showActiveBadge = false
            drawSubtleBorder = true
            addIcon = try { context.getDrawable(R.drawable.ic_tile_add)?.mutate() } catch (_: Exception) { null }
        }
    }
    private val labels = List(poolSize) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 28f
            color = Theme.TEXT_PRIMARY
        }
    }

    private var attached = false
    private var lastFocusedIndex = -1

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(backdrop, "", 0, 0, 1920, 1080, zOrder = 5.0f, fullBleed = true)
        for (i in 0 until poolSize) {
            stage.addNode(avatars[i], FocusGraph.profileNode(i), 958 - 86, CENTER_Y - 86, UNFOCUSED_D, UNFOCUSED_D, zOrder = 5.4f)
            stage.addNode(labels[i], "profileLabel$i", 958 - 92, LABEL_Y, 184, 44, zOrder = 5.4f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        backdrop.visibility = v
        avatars.forEach {
            it.visibility = v
            if (!visible) {
                it.animate().cancel()
                it.scaleX = 1f
                it.scaleY = 1f
            }
        }
        labels.forEach { it.visibility = v }
        if (!visible) {
            lastFocusedIndex = -1
        }
    }

    fun contentViews(): List<View> = buildList {
        addAll(avatars)
        addAll(labels)
    }

    fun bind(state: UiState, appearance: Appearance, scale: Float, snap: Boolean = false) {
        backdrop.visibility = View.VISIBLE
        backdrop.solidFallback = appearance.highContrast || appearance.reduceTransparency

        val profiles = state.activeLayout.profiles
        val profileIds = profiles.map { it.id }
        val activeId = state.activeLayout.activeProfile
        val showAdd = profiles.size < Layout.MAX_PROFILES
        val total = (profiles.size + if (showAdd) 1 else 0).coerceAtMost(poolSize)
        val focusNode = state.top.focus.node
        val focusIdx = when {
            focusNode == FocusGraph.PROFILE_ADD && showAdd -> profiles.size
            else -> (FocusGraph.profileIndex(focusNode) ?: 0).coerceIn(0, (total - 1).coerceAtLeast(0))
        }
        val focusChanged = lastFocusedIndex != focusIdx
        lastFocusedIndex = focusIdx

        // Horizontal centering for 1..6 items; scroll offset keeps focused avatar inside [220..1700] on overflow
        val baseFirstCenter = 958 - ((total - 1) * STEP_X) / 2
        val rawFocusCenter = baseFirstCenter + focusIdx * STEP_X
        val scrollShift = when {
            total * STEP_X <= 1600 -> 0
            rawFocusCenter < 260 -> 260 - rawFocusCenter
            rawFocusCenter > 1660 -> 1660 - rawFocusCenter
            else -> 0
        }

        val fontScale = appearance.effectiveFontScale
        val sysScale = state.capabilities.systemAnimatorScale

        for (i in 0 until poolSize) {
            val av = avatars[i]
            val lb = labels[i]
            if (i >= total) {
                av.visibility = View.GONE
                lb.visibility = View.GONE
                continue
            }
            val isAdd = showAdd && i == profiles.size
            val isFocused = i == focusIdx
            val cx = baseFirstCenter + i * STEP_X + scrollShift
            val nodeId = if (isAdd) FocusGraph.PROFILE_ADD else FocusGraph.profileNode(i)

            val offscreen = cx < -120 || cx > 2040
            av.visibility = if (offscreen) View.GONE else View.VISIBLE
            lb.visibility = if (offscreen) View.GONE else View.VISIBLE
            if (offscreen) continue

            val d = if (isFocused && !appearance.reduceMotion) FOCUSED_D else UNFOCUSED_D
            val targetX = cx - d / 2
            val targetY = CENTER_Y - d / 2
            (av.layoutParams as StageLayout.LayoutParams).nodeId = nodeId
            stage.updateNodeRect(av, targetX, targetY, d, d, zOrder = if (isFocused) 5.8f else 5.4f)
            stage.updateNodeRect(lb, cx - 92, LABEL_Y, 184, 52, zOrder = 5.4f)

            av.stageScale = scale
            av.highContrast = appearance.highContrast
            av.reduceMotion = appearance.reduceMotion
            av.avatarFocused = isFocused
            av.focusShadowAlphaMultiplier = 0.76f

            if (isAdd) {
                av.isAddButton = true
                av.isActiveProfile = false
                av.profileId = null
                av.contentDescription = str("profile_add")
                // The plus is self-explanatory visually; retain its spoken label on the avatar.
                lb.text = ""
            } else {
                val p = profiles[i]
                val palette = Theme.avatarPalette(p.id, profileIds)
                av.isAddButton = false
                av.initial = p.avatarInitial
                av.profileId = p.id
                av.profileIds = profileIds
                av.gradientTop = palette.top
                av.gradientBottom = palette.bottom
                av.isActiveProfile = p.id == activeId
                av.contentDescription = p.title
                lb.text = p.title
            }
            lb.stageScale = scale
            lb.textSizeVirtual = (28f * fontScale).coerceAtMost(35f)
            lb.fontWeight = if (isFocused) 700 else 500
            lb.color = if (isFocused) Theme.TEXT_PRIMARY else 0xE6FFFFFF.toInt()
            lb.ellipsize = true

            if (snap || appearance.reduceMotion || sysScale <= 0f || !focusChanged) {
                av.animate().cancel()
                av.scaleX = 1f
                av.scaleY = 1f
            } else {
                val startRatio = if (isFocused) UNFOCUSED_D.toFloat() / FOCUSED_D.toFloat() else FOCUSED_D.toFloat() / UNFOCUSED_D.toFloat()
                av.animate().cancel()
                av.scaleX = startRatio
                av.scaleY = startRatio
                av.animate().scaleX(1f).scaleY(1f)
                    .setDuration(if (isFocused) Motion.FOCUS_MS else Motion.BLUR_MS)
                    .setInterpolator(if (isFocused) Motion.focusInterpolator else Motion.blurInterpolator)
                    .start()
            }
        }
    }

    /**
     * Generates and caches a single 480x270 ARGB_8888 (~518 KB) dithered atmospheric backdrop matching R3:
     * serene slate/sky blues with a warm peach-cream top-left glow. Zero banding, zero per-frame blur cost.
     */
    private class ProfileBackdropView(context: Context) : View(context) {
        var solidFallback: Boolean = false
            set(value) { if (field != value) { field = value; invalidate() } }

        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private val srcRect = Rect()
        private val dstRect = RectF()
        private var cached: Bitmap? = null

        private fun ensureBitmap(): Bitmap? {
            cached?.takeIf { !it.isRecycled }?.let { return it }
            return try {
                val w = 480
                val h = 270
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                // Base cool slate-to-cerulean diagonal gradient
                val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = LinearGradient(
                        0f, 0f, w.toFloat(), h.toFloat(),
                        intArrayOf(0xFF9BB0C0.toInt(), 0xFF6D99BA.toInt(), 0xFF5C89AF.toInt()),
                        floatArrayOf(0f, 0.48f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), basePaint)
                // A broad peach light source rolls in from the left, as in the reference frame.
                val warmPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.06f, h * 0.08f, w * 0.35f,
                        intArrayOf(0xFFFFDDC5.toInt(), 0x93EBC8B3.toInt(), 0x00EAC7AE),
                        floatArrayOf(0f, 0.20f, 0.62f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), warmPaint)
                // Soft lighter sky bloom on upper-right
                val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.78f, h * 0.16f, w * 0.42f,
                        intArrayOf(0x9995B9DA.toInt(), 0x0095B9DA),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), skyPaint)
                // Lift the lower third so portraits sit over an open sky instead of a dark band.
                val bottomPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = LinearGradient(
                        0f, h * 0.55f, 0f, h.toFloat(),
                        intArrayOf(0x005B85A8, 0x6688B2C7),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bottomPaint)
                cached = bmp
                bmp
            } catch (_: OutOfMemoryError) {
                null
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (solidFallback) {
                canvas.drawColor(0xFF172334.toInt())
                return
            }
            val bmp = ensureBitmap()
            if (bmp != null) {
                srcRect.set(0, 0, bmp.width, bmp.height)
                dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
                canvas.drawBitmap(bmp, srcRect, dstRect, paint)
            } else {
                canvas.drawColor(0xFF3E6F9E.toInt())
            }
        }
    }

    companion object {
        const val CENTER_Y = 520
        const val LABEL_Y = 630
        const val STEP_X = 196
        const val UNFOCUSED_D = 172
        const val FOCUSED_D = 198
    }
}
