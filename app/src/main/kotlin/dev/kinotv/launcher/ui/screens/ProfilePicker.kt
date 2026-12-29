package dev.kinotv.launcher.ui.screens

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

/**
 * S10 Full-screen Profile Picker (R3) matching Apple tvOS 26 (IMG_2595.png):
 * - Optional bundled sunset horizon backdrop (`bg_profile_picker` in drawable-nodpi), with a wide horizontal
 *   warm peach-to-cerulean sky fallback (~518 KB ARGB_8888 cached once, zero per-frame blur).
 * - Single horizontal row centered at Y=520 with no panel and no large header title.
 * - Step = 196px; unfocused d=172, focused d=198 (clean scale + soft elevation shadow without thick white ring).
 * - Light frosted Liquid Glass `+` circle with dark slate `+` icon matching IMG_2595.png.
 * - Clean subtle dark-slate labels on the bright sky backdrop (white on highContrast/reduceTransparency).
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
            drawSubtleBorder = false
            showFocusRingInNormalMode = false
            lightGlassAddButton = true
            addIcon = try { context.getDrawable(R.drawable.ic_tile_add)?.mutate() } catch (_: Exception) { null }
        }
    }
    private val labels = List(poolSize) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 23f
            textShadow = false
            color = 0xFF1B3145.toInt()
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
            stage.addNode(labels[i], "profileLabel$i", 958 - 92, LABEL_Y, 184, 52, zOrder = 5.4f)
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
        val darkSolid = appearance.highContrast || appearance.reduceTransparency
        backdrop.visibility = View.VISIBLE
        backdrop.solidFallback = darkSolid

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
            av.reduceTransparency = appearance.reduceTransparency
            av.reduceMotion = appearance.reduceMotion
            av.avatarFocused = isFocused
            av.focusShadowAlphaMultiplier = 0.72f

            if (isAdd) {
                av.isAddButton = true
                av.lightGlassAddButton = true
                av.isActiveProfile = false
                av.profileId = null
                av.contentDescription = str("profile_add")
                lb.text = ""
            } else {
                val p = profiles[i]
                val palette = Theme.avatarPalette(p.id, profileIds)
                av.isAddButton = false
                av.initial = p.avatarInitial
                av.monogram = p.avatarMonogram
                av.avatarSpec = p.avatar
                av.profileId = p.id
                av.profileIds = profileIds
                av.gradientTop = palette.top
                av.gradientBottom = palette.bottom
                av.isActiveProfile = p.id == activeId
                av.contentDescription = p.title
                lb.text = p.title
            }
            lb.stageScale = scale
            lb.textSizeVirtual = (24.5f * fontScale).coerceAtMost(32f)
            lb.fontWeight = if (isFocused) 600 else 500
            lb.textShadow = darkSolid
            lb.color = when {
                darkSolid -> if (isFocused) Theme.TEXT_PRIMARY else 0xE0D4DCEF.toInt()
                isFocused -> 0xF0152B3E.toInt()
                else -> 0xB8213A50.toInt()
            }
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
     * Loads optional bundled `bg_profile_picker` drawable (generated sunset sky), or builds a cached 480x270
     * ARGB_8888 (~518 KB) atmospheric sunset-peach & cerulean horizon gradient matching Apple IMG_2595.png.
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
            // Check for bundled Nano Banana sunset sky backdrop first
            val resId = context.resources.getIdentifier("bg_profile_picker", "drawable", context.packageName)
            if (resId != 0) {
                val decoded = try {
                    BitmapFactory.decodeResource(context.resources, resId)
                } catch (_: Throwable) {
                    null
                }
                if (decoded != null) {
                    cached = decoded
                    return decoded
                }
            }
            return try {
                val w = 480
                val h = 270
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                // Base atmospheric sky: soft light cyan-blue top-right to deeper ocean slate bottom
                val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = LinearGradient(
                        w * 0.25f, 0f, w * 0.78f, h.toFloat(),
                        intArrayOf(0xFF9EB5C4.toInt(), 0xFF69A5CC.toInt(), 0xFF4A83AE.toInt(), 0xFF3E6F98.toInt()),
                        floatArrayOf(0f, 0.34f, 0.70f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), basePaint)
                // Wide horizontal warm peach-gold sunset band rolling across top-left (matching IMG_2595.png)
                c.save()
                c.scale(1.95f, 0.74f)
                val warmBand = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.13f, h * 0.16f, w * 0.32f,
                        intArrayOf(0xFFF8C6A6.toInt(), 0xE2F4C0A2.toInt(), 0x6ADABAA9, 0x00C0B2B0),
                        floatArrayOf(0f, 0.34f, 0.68f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h * 1.4f, warmBand)
                c.restore()
                // Bright clean sky-cyan glow on right side
                val skyBloom = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.84f, h * 0.34f, w * 0.45f,
                        intArrayOf(0xAA78BCE0.toInt(), 0x3365A8CF, 0x0065A8CF),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), skyBloom)
                // Soft mist lift on lower-left horizon matching IMG_2595.png
                val mistPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = RadialGradient(
                        w * 0.18f, h * 0.86f, w * 0.48f,
                        intArrayOf(0x5588A5BA, 0x0088A5BA),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), mistPaint)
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
                canvas.drawColor(0xFF4A83AE.toInt())
            }
        }
    }

    companion object {
        const val CENTER_Y = 520
        const val LABEL_Y = 620
        const val STEP_X = 196
        const val UNFOCUSED_D = 172
        const val FOCUSED_D = 198
    }
}
