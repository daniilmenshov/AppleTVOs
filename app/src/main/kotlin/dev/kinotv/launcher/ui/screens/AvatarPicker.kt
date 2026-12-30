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
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop

/**
 * S10b Full-screen categorized "Choose an Image" avatar picker matching tvOS 26 reference IMG_2613.png:
 * - Soft dark atmospheric scrim over blurred wallpaper (no box plate!).
 * - Centered bold header + subtle subtitle.
 * - 3 categorized horizontal rows (16 circles total, 220px diameter, 276px horizontal step):
 *   - Row 0 (Personal): cell0, cell1 (Memojis), cell8 (Initials preview), cell9 (Custom Photo)
 *   - Row 1 (Animals): cell2..cell7 (6 Animoji animals)
 *   - Row 2 (Monograms): cell10..cell15 (6 live initials color gradients)
 * - Row 2 peeks cleanly at the bottom on firstRow=0; scrolls smoothly when navigating down.
 * - Caption shows cleanly underneath the focused circle only.
 */
internal class AvatarPicker(
    private val context: Context,
    private val stage: StageLayout,
    private val sharedBackdrop: SharedGlassBackdrop,
    private val str: (String) -> String,
    @Suppress("UNUSED_PARAMETER") private val strFmt: (String, Array<Any>) -> String
) {
    private val scrim = View(context).apply { setBackgroundColor(PICKER_SCRIM) }
    private val title = ClockView.LabelView(context).apply {
        fontWeight = 700
        textSizeVirtual = 50f
        centered = true
        textShadow = false
    }
    private val subtitle = ClockView.LabelView(context).apply {
        fontWeight = 400
        textSizeVirtual = 26f
        centered = true
        textShadow = false
        color = 0x99FFFFFF.toInt()
    }
    private val rowHeadings: List<ClockView.LabelView> = List(3) {
        ClockView.LabelView(context).apply {
            fontWeight = 600
            textSizeVirtual = 30f
            centered = false
            textShadow = false
            color = Theme.TEXT_PRIMARY
        }
    }
    private val cells: List<AvatarCircleView> = List(16) {
        AvatarCircleView(context).apply {
            showActiveBadge = true
            drawSubtleBorder = true
            showFocusRingInNormalMode = true
            sharedBackdrop = this@AvatarPicker.sharedBackdrop
            photoIcon = try { context.getDrawable(R.drawable.ic_panel_photo)?.mutate() } catch (_: Exception) { null }
        }
    }
    private val cellLabels: List<ClockView.LabelView> = List(16) {
        ClockView.LabelView(context).apply {
            centered = true
            fontWeight = 500
            textSizeVirtual = 24f
            textShadow = false
            color = Theme.TEXT_PRIMARY
        }
    }

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 2.0f, fullBleed = true)
        stage.addNode(title, "title", 260, 72, 1400, 66, zOrder = 3.2f)
        stage.addNode(subtitle, "subtitle", 260, 142, 1400, 42, zOrder = 3.2f)
        rowHeadings.forEachIndexed { r, h ->
            stage.addNode(h, "avatarRowHeading$r", START_X, HEADING_BASE_Y + r * ROW_STEP_Y, 1200, 42, zOrder = 3.2f)
        }
        for (i in 0 until 16) {
            stage.addNode(cells[i], FocusGraph.cellNode(i), START_X, CIRCLE_BASE_Y, CIRCLE_D, CIRCLE_D, zOrder = 3.3f)
            stage.addNode(cellLabels[i], "avatarLabel$i", START_X - 30, CIRCLE_BASE_Y + CIRCLE_D + 16, CIRCLE_D + 60, 36, zOrder = 3.4f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        title.visibility = v
        subtitle.visibility = v
        rowHeadings.forEach { it.visibility = v }
        cells.forEach { it.visibility = v }
        cellLabels.forEach { it.visibility = v }
    }

    fun modalViews(): List<View> = buildList {
        add(title)
        add(subtitle)
        addAll(rowHeadings)
        addAll(cells)
        addAll(cellLabels)
    }

    fun bind(
        state: UiState,
        appearance: Appearance,
        scale: Float,
        @Suppress("UNUSED_PARAMETER") heroBitmap: Bitmap?
    ) {
        scrim.visibility = View.VISIBLE
        title.visibility = View.VISIBLE
        subtitle.visibility = View.VISIBLE
        scrim.setBackgroundColor(if (appearance.highContrast) 0xF00A0F16.toInt() else PICKER_SCRIM)

        val isNewProfile = state.pendingProfileName != null && state.top.argument?.startsWith("new:") == true
        val profile = if (isNewProfile) {
            Profile(
                id = state.pendingProfileId ?: "preview",
                title = state.pendingProfileName!!,
                pins = emptyList(),
                avatar = null
            )
        } else {
            val targetId = state.top.argument?.takeIf { it.isNotBlank() } ?: state.activeLayout.activeProfile
            state.activeLayout.profiles.firstOrNull { it.id == targetId } ?: state.activeLayout.currentProfile()
        }
        val profileIds = state.activeLayout.profiles.map { it.id }
        val activeSpec = if (isNewProfile) null else (profile.avatar ?: "memoji:${Theme.avatarVariant(profile.id, profileIds)}")
        val focusNode = state.top.focus.node

        title.text = str("avatar_picker_choose_image")
        title.stageScale = scale
        title.color = Theme.TEXT_PRIMARY

        subtitle.text = if (isNewProfile) {
            "${profile.title} · ${str("avatar_picker_subtitle")}"
        } else {
            str("avatar_picker_subtitle")
        }
        subtitle.stageScale = scale
        subtitle.color = if (appearance.highContrast) Theme.TEXT_PRIMARY else 0x99FFFFFF.toInt()

        val headingKeys = listOf("avatar_cat_personal", "avatar_cat_animals", "avatar_cat_monograms")
        val rowOffsetY = if (state.top.firstRow >= 1) -ROW_STEP_Y else 0

        val labels = arrayOfNulls<String>(16)
        labels[0] = str("avatar_memoji_1")
        labels[1] = str("avatar_memoji_2")
        labels[2] = str("avatar_animal_cat")
        labels[3] = str("avatar_animal_dog")
        labels[4] = str("avatar_animal_mouse")
        labels[5] = str("avatar_animal_frog")
        labels[6] = str("avatar_animal_fox")
        labels[7] = str("avatar_animal_panda")
        labels[8] = str("avatar_initials")
        labels[9] = str("avatar_custom_photo")
        for (c in 0 until Profile.INITIALS_PALETTE_COUNT) {
            labels[10 + c] = str("avatar_color_$c")
        }

        val defaultInitialsIdx = when {
            activeSpec?.startsWith("initials:") == true -> activeSpec.removePrefix("initials:").toIntOrNull() ?: 0
            else -> Theme.avatarVariant(profile.id, profileIds) % Profile.INITIALS_PALETTE_COUNT
        }

        for (r in ROWS.indices) {
            val headingY = HEADING_BASE_Y + r * ROW_STEP_Y + rowOffsetY
            val circleY = CIRCLE_BASE_Y + r * ROW_STEP_Y + rowOffsetY
            val rowVisible = headingY >= 198 && headingY <= 1060
            val heading = rowHeadings[r]
            if (!rowVisible) {
                heading.visibility = View.GONE
            } else {
                heading.visibility = View.VISIBLE
                stage.updateNodeRect(heading, START_X, headingY, 1200, 42, zOrder = 3.2f)
                heading.text = str(headingKeys[r])
                heading.stageScale = scale
            }

            val rowCells = ROWS[r]
            for (col in rowCells.indices) {
                val cellIdx = rowCells[col]
                val av = cells[cellIdx]
                val lb = cellLabels[cellIdx]
                if (!rowVisible) {
                    av.visibility = View.GONE
                    lb.visibility = View.GONE
                    continue
                }
                val x = START_X + col * STEP_X
                val isFocused = focusNode == FocusGraph.cellNode(cellIdx)
                av.visibility = View.VISIBLE
                av.virtualRectX = x
                av.virtualRectY = circleY
                av.virtualW = CIRCLE_D
                av.virtualH = CIRCLE_D
                stage.updateNodeRect(av, x, circleY, CIRCLE_D, CIRCLE_D, zOrder = if (isFocused) 3.6f else 3.3f)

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

                when (cellIdx) {
                    in 0 until Profile.MEMOJI_COUNT -> {
                        av.isPhotoPickerTile = false
                        av.avatarSpec = "memoji:$cellIdx"
                        av.isActiveProfile = activeSpec == "memoji:$cellIdx"
                    }
                    8 -> {
                        av.isPhotoPickerTile = false
                        av.avatarSpec = "initials:$defaultInitialsIdx"
                        av.isActiveProfile = activeSpec == "initials" || activeSpec?.startsWith("initials:") == true
                    }
                    9 -> {
                        val hasPhoto = activeSpec?.startsWith("photo:") == true
                        av.isPhotoPickerTile = true
                        av.avatarSpec = if (hasPhoto) activeSpec else null
                        av.isActiveProfile = hasPhoto
                    }
                    in 10 until (10 + Profile.INITIALS_PALETTE_COUNT) -> {
                        val pIdx = cellIdx - 10
                        av.isPhotoPickerTile = false
                        av.avatarSpec = "initials:$pIdx"
                        av.isActiveProfile = activeSpec == "initials:$pIdx"
                    }
                }
                val sc = if (isFocused && !appearance.reduceMotion) 1.09f else 1f
                av.scaleX = sc
                av.scaleY = sc
                val cellText = labels[cellIdx].orEmpty()
                av.contentDescription = cellText

                if (isFocused && circleY + CIRCLE_D + 16 <= 1040) {
                    lb.visibility = View.VISIBLE
                    stage.updateNodeRect(lb, x - 30, circleY + CIRCLE_D + 16, CIRCLE_D + 60, 36, zOrder = 3.5f)
                    lb.text = cellText
                    lb.stageScale = scale
                } else {
                    lb.visibility = View.GONE
                }
            }
        }
    }

    companion object {
        private const val PICKER_SCRIM = 0x6C0C131B
        private const val START_X = 160
        private const val STEP_X = 276
        private const val CIRCLE_D = 220
        private const val HEADING_BASE_Y = 246
        private const val CIRCLE_BASE_Y = 302
        private const val ROW_STEP_Y = 364
        private val ROWS = arrayOf(
            intArrayOf(0, 1, 8, 9),
            intArrayOf(2, 3, 4, 5, 6, 7),
            intArrayOf(10, 11, 12, 13, 14, 15)
        )
    }
}
