package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.SearchMode
import dev.kinotv.core.model.UiState
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.KeyGrid
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop

/**
 * S08 tvOS 26 Search & Prompt screen (Choose a Name / New Folder / Rename Folder) matching IMG_2612.png.
 */
internal class Search(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    @Suppress("UNUSED_PARAMETER") private val strFmt: (String, Array<Any>) -> String,
    sharedBackdrop: SharedGlassBackdrop? = null
) {
    private val scrim = View(context).apply { setBackgroundColor(SEARCH_SCRIM) }
    private val title = ClockView.LabelView(context).apply {
        fontWeight = 600
        textSizeVirtual = 48f
        textShadow = false
    }
    val keyGrid = KeyGrid(context, stage, sharedBackdrop)
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(scrim, "", 0, 0, 1920, 1080, zOrder = 2.8f, fullBleed = true)
        stage.addNode(title, "title", 780, 326, 980, 72, zOrder = 3.5f)
        keyGrid.attach()
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        scrim.visibility = v
        title.visibility = v
        keyGrid.setVisible(visible)
    }

    fun bind(
        state: UiState,
        results: List<Item>,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap? = null
    ) {
        scrim.visibility = View.VISIBLE
        title.visibility = View.VISIBLE
        keyGrid.setBaseVisible()
        scrim.setBackgroundColor(if (appearance.highContrast) 0xF00A0F16.toInt() else SEARCH_SCRIM)

        val isSearch = state.searchMode == SearchMode.SEARCH
        val isNewProfile = state.searchMode == SearchMode.NEW_PROFILE

        if (isSearch) {
            stage.updateNodeRect(title, 740, 128, 1084, 64, zOrder = 3.5f)
            title.centered = false
            title.textSizeVirtual = 42f * appearance.effectiveFontScale
            title.text = str("search_title")
        } else {
            stage.updateNodeRect(title, 780, 326, 980, 72, zOrder = 3.5f)
            title.centered = true
            title.textSizeVirtual = 50f * appearance.effectiveFontScale
            title.text = if (isNewProfile) str("search_title_new_profile") else str("search_title_rename")
        }
        title.color = Theme.TEXT_PRIMARY
        title.stageScale = scale

        val placeholder = when {
            isSearch -> str("search_placeholder")
            isNewProfile -> str("search_placeholder_profile")
            else -> str("search_placeholder_folder")
        }
        val segLabels = listOf(str("key_switch_ru"), str("key_switch_abc"), str("key_switch_123"))
        val confirmLabel = if (isNewProfile) str("key_continue") else str("key_save")
        val resultLabels = if (isSearch) {
            results.take(6).map { it.name } + listOf(str("search_in_browser"))
        } else {
            emptyList()
        }

        keyGrid.bind(
            isPromptMode = !isSearch,
            queryText = state.searchQuery,
            placeholder = placeholder,
            keyboardLayout = state.searchKeyboard,
            segLabels = segLabels,
            spaceLabel = str("key_space"),
            backspaceLabel = str("key_backspace"),
            clearLabel = str("key_clear"),
            confirmLabel = confirmLabel,
            resultLabels = resultLabels,
            focusNode = state.top.focus.node,
            appearance = appearance,
            scale = scale,
            heroBitmap = heroBitmap
        )
    }

    companion object {
        private const val SEARCH_SCRIM = 0x620C1418
    }
}
