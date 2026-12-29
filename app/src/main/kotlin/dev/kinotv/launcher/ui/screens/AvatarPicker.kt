package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.R
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AvatarCircleView
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.GlassPlate
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop
import dev.kinotv.launcher.ui.widgets.TileView

/**
 * S10b Avatar Picker modal overlay:
 * - Floating Liquid Glass v2 plate [260, 130, 1400, 820, r=52]
 * - 2x5 grid: memoji:0..7 (2 personal Memojis + 6 Animoji animals), initials monogram (cell8), custom photo (cell9)
 * - Bottom action row: "Цвет инициалов" (AVATAR_BTN_COLOR) & "Выбрать своё фото" (AVATAR_BTN_PHOTO)
 */
internal class AvatarPicker(
    private val context: Context,
    private val stage: StageLayout,
    private val sharedBackdrop: SharedGlassBackdrop,
    private val str: (String) -> String,
    private val strFmt: (String, Array<Any>) -> String
) {
    private val scrim = View(context).apply { setBackgroundColor(Theme.MODAL_SCRIM) }
    private val plate = GlassPlate(context).apply {
        cornerRadiusVirtual = 52f
        clearGlassMode = true
        castsPlateShadow = true
    }
    private val title = ClockView.LabelView(context).apply {
        fontWeight = 700
        textSizeVirtual = 48f
        centered = true
        textShadow = false
    }
    private val hint = ClockView.LabelView(context).apply {
        fontWeight = 400
        textSizeVirtual = 26f
        centered = true
        textShadow = false
        color = Theme.TEXT_SECONDARY
    }
    private val cells: List<AvatarCircleView> = List(10) {
        AvatarCircleView(context).apply {
            showActiveBadge = true
            drawSubtleBorder = true
            showFocusRingInNormalMode = true
            sharedBackdrop = this@AvatarPicker.sharedBackdrop
            photoIcon = try { context.getDrawable(R.drawable.ic_panel_photo)?.mutate() } catch (_: Exception) { null }
        }
    }
    private val cellLabels: List<ClockView.LabelView> = List(10) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 22f
            textShadow = false
        }
    }
    private val colorBtn = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 38f
        textSizeVirtual = 26f
        bgColor = Theme.BUTTON
    }
    private val photoBtn = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 38f
        textSizeVirtual = 26f
        bgColor = Theme.BUTTON
    }

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 8.0f, fullBleed = true)
        stage.addNode(plate, "plate", PLATE_X, PLATE_Y, PLATE_W, PLATE_H, zOrder = 8.1f)
        stage.addNode(title, "title", PLATE_X + 60, PLATE_Y + 40, PLATE_W - 120, 62, zOrder = 8.2f)
        stage.addNode(hint, "hint", PLATE_X + 60, PLATE_Y + 106, PLATE_W - 120, 40, zOrder = 8.2f)

        val startX = 386
        val startY = 304
        val stepX = 250
        val stepY = 214
        val d = 148
        for (i in 0 until 10) {
            val row = i / 5
            val col = i % 5
            val x = startX + col * stepX
            val y = startY + row * stepY
            val av = cells[i]
            av.virtualRectX = x; av.virtualRectY = y; av.virtualW = d; av.virtualH = d
            stage.addNode(av, FocusGraph.cellNode(i), x, y, d, d, zOrder = 8.3f)
            stage.addNode(cellLabels[i], "avatarLabel$i", x - 36, y + d + 10, d + 72, 34, zOrder = 8.3f)
        }
        stage.addNode(colorBtn, FocusGraph.AVATAR_BTN_COLOR, 480, 816, 440, 76, zOrder = 8.3f)
        stage.addNode(photoBtn, FocusGraph.AVATAR_BTN_PHOTO, 1000, 816, 440, 76, zOrder = 8.3f)
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        plate.visibility = v
        title.visibility = v
        hint.visibility = v
        cells.forEach { it.visibility = v }
        cellLabels.forEach { it.visibility = v }
        colorBtn.visibility = v
        photoBtn.visibility = v
    }

    fun modalViews(): List<View> = buildList {
        add(plate)
        add(title)
        add(hint)
        addAll(cells)
        addAll(cellLabels)
        add(colorBtn)
        add(photoBtn)
    }

    fun bind(state: UiState, appearance: Appearance, scale: Float, heroBitmap: Bitmap?) {
        setVisible(true)
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        plate.updateBackdrop(heroBitmap, PLATE_X, PLATE_Y, PLATE_W, PLATE_H)

        val targetId = state.top.argument?.takeIf { it.isNotBlank() } ?: state.activeLayout.activeProfile
        val profile = state.activeLayout.profiles.firstOrNull { it.id == targetId }
            ?: state.activeLayout.currentProfile()
        val profileIds = state.activeLayout.profiles.map { it.id }
        val activeSpec = profile.avatar ?: "memoji:${Theme.avatarVariant(profile.id, profileIds)}"
        val focusNode = state.top.focus.node

        title.text = strFmt("avatar_picker_title", arrayOf(profile.title))
        title.stageScale = scale
        title.color = Theme.TEXT_PRIMARY

        hint.text = str("avatar_picker_hint")
        hint.stageScale = scale
        hint.color = Theme.TEXT_SECONDARY

        val labels = listOf(
            str("avatar_memoji_1"),
            str("avatar_memoji_2"),
            str("avatar_animal_cat"),
            str("avatar_animal_dog"),
            str("avatar_animal_mouse"),
            str("avatar_animal_frog"),
            str("avatar_animal_fox"),
            str("avatar_animal_panda"),
            str("avatar_initials"),
            str("avatar_custom_photo")
        )

        val initialsIdx = when {
            activeSpec.startsWith("initials:") -> activeSpec.removePrefix("initials:").toIntOrNull() ?: 0
            else -> Theme.avatarVariant(profile.id, profileIds)
        }

        for (i in 0 until 10) {
            val av = cells[i]
            val lb = cellLabels[i]
            val isFocused = focusNode == FocusGraph.cellNode(i)
            av.stageScale = scale
            av.highContrast = appearance.highContrast
            av.reduceTransparency = appearance.reduceTransparency
            av.reduceMotion = appearance.reduceMotion
            av.avatarFocused = isFocused
            av.profileId = profile.id
            av.profileIds = profileIds
            av.initial = profile.avatarInitial
            av.monogram = profile.avatarMonogram
            av.isAddButton = false

            when {
                i < Profile.MEMOJI_COUNT -> {
                    av.isPhotoPickerTile = false
                    av.avatarSpec = "memoji:$i"
                    av.isActiveProfile = activeSpec == "memoji:$i"
                }
                i == 8 -> {
                    av.isPhotoPickerTile = false
                    av.avatarSpec = "initials:$initialsIdx"
                    av.isActiveProfile = activeSpec == "initials" || activeSpec.startsWith("initials:")
                }
                else -> {
                    val hasPhoto = activeSpec.startsWith("photo:")
                    av.isPhotoPickerTile = true
                    av.avatarSpec = if (hasPhoto) activeSpec else null
                    av.isActiveProfile = hasPhoto
                }
            }
            val sc = if (isFocused && !appearance.reduceMotion) 1.10f else 1f
            av.scaleX = sc
            av.scaleY = sc
            (av.layoutParams as StageLayout.LayoutParams).zOrder = if (isFocused) 8.5f else 8.3f
            av.contentDescription = labels[i]

            lb.text = labels[i]
            lb.stageScale = scale
            lb.fontWeight = if (isFocused) 600 else 400
            lb.color = if (isFocused) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY
        }
        stage.invalidateDrawingOrder()

        colorBtn.title = str("avatar_btn_initials_color")
        colorBtn.tileFocused = focusNode == FocusGraph.AVATAR_BTN_COLOR
        colorBtn.stageScale = scale
        colorBtn.highContrast = appearance.highContrast
        colorBtn.reduceTransparency = appearance.reduceTransparency
        colorBtn.reduceMotion = appearance.reduceMotion
        colorBtn.bgColor = Theme.BUTTON
        colorBtn.contentDescription = colorBtn.title

        photoBtn.title = str("avatar_btn_pick_photo")
        photoBtn.tileFocused = focusNode == FocusGraph.AVATAR_BTN_PHOTO
        photoBtn.stageScale = scale
        photoBtn.highContrast = appearance.highContrast
        photoBtn.reduceTransparency = appearance.reduceTransparency
        photoBtn.reduceMotion = appearance.reduceMotion
        photoBtn.bgColor = Theme.BUTTON
        photoBtn.contentDescription = photoBtn.title
    }

    companion object {
        private const val PLATE_X = 260
        private const val PLATE_Y = 130
        private const val PLATE_W = 1400
        private const val PLATE_H = 820
    }
}
