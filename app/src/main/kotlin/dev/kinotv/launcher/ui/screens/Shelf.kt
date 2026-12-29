package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.UiState
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.TileView

/**
 * S03 Shelf matching SPEC §5 coordinates:
 * title [98,590,1650,84,T=60], sub [100,686,1250,66,T=38],
 * open [98,816,358,94,r=26,T=32], down [484,816,398,94,r=26,T=32]
 */
class Shelf(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String
) {
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val sub = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 38f }
    val openBtn = TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    val downBtn = TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    val clock = ClockView(context, stage)

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(title, "title", 98, 590, 1650, 84, zOrder = 3f)
        stage.addNode(sub, "sub", 100, 686, 1250, 66, zOrder = 3f)
        stage.addNode(openBtn, "open", 98, 816, 358, 94, zOrder = 4f)
        stage.addNode(downBtn, "down", 484, 816, 398, 94, zOrder = 4f)
        clock.attach()
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        title.visibility = v
        sub.visibility = v
        openBtn.visibility = v
        downBtn.visibility = v
        clock.setVisible(visible)
    }

    fun updateClockOnly(timeString: String) {
        if (clock.timeText.visibility == View.VISIBLE) {
            clock.timeText.text = timeString
        }
    }

    fun bind(state: UiState, timeString: String, appearance: Appearance, scale: Float, heroBitmap: Bitmap?) {
        setVisible(true)
        val wpId = Layout.BUILTIN_WALLPAPERS[state.shelfIndex % Layout.BUILTIN_WALLPAPERS.size]
        title.text = when (wpId) {
            Layout.BUILTIN_WALLPAPERS[1] -> str("shelf_title_ocean")
            Layout.BUILTIN_WALLPAPERS[2] -> str("shelf_title_dusk")
            Layout.BUILTIN_WALLPAPERS[3] -> str("shelf_title_midnight")
            else -> str("shelf_title_mountain")
        }
        title.stageScale = scale

        sub.text = str("shelf_sub")
        sub.stageScale = scale
        sub.color = Theme.TEXT_SECONDARY

        val focusNode = state.top.focus.node
        openBtn.title = str("shelf_open")
        openBtn.bgColor = Theme.BUTTON
        openBtn.tileFocused = focusNode == "open"
        openBtn.stageScale = scale
        openBtn.highContrast = appearance.highContrast
        openBtn.reduceTransparency = appearance.reduceTransparency
        openBtn.reduceMotion = appearance.reduceMotion

        downBtn.title = str("shelf_to_apps")
        downBtn.bgColor = Theme.BUTTON
        downBtn.tileFocused = focusNode == "down"
        downBtn.stageScale = scale
        downBtn.highContrast = appearance.highContrast
        downBtn.reduceTransparency = appearance.reduceTransparency
        downBtn.reduceMotion = appearance.reduceMotion

        val profile = state.activeLayout.currentProfile()
        clock.bind(
            timeString = timeString,
            avatarInitial = profile.avatarInitial,
            appearance = appearance,
            scale = scale,
            heroBitmap = heroBitmap,
            avatarProfileId = profile.id,
            profileIds = state.activeLayout.profiles.map { it.id },
            avatarLabel = profile.title,
            avatarSpec = profile.avatar,
            avatarMonogram = profile.avatarMonogram
        )
    }
}
