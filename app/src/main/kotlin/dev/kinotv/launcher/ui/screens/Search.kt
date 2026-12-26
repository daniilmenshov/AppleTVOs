package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.KeyboardLayout
import dev.kinotv.core.model.SearchMode
import dev.kinotv.core.model.UiState
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.KeyGrid

/**
 * S08 Search & RU/DE Keyboard (and folder rename mode) matching SPEC §5.
 */
class Search(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val strFmt: (String, Array<Any>) -> String
) {
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    val keyGrid = KeyGrid(context, stage)
    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(title, "title", 96, 76, 1650, 84, zOrder = 3f)
        keyGrid.attach()
    }

    fun setVisible(visible: Boolean) {
        title.visibility = if (visible) View.VISIBLE else View.GONE
        keyGrid.setVisible(visible)
    }

    fun bind(state: UiState, results: List<Item>, appearance: Appearance, scale: Float) {
        setVisible(true)
        val isSearch = state.searchMode == SearchMode.SEARCH
        val isNewProfile = state.searchMode == SearchMode.NEW_PROFILE
        title.text = when {
            isSearch -> str("search_title")
            isNewProfile -> str("search_title_new_profile")
            else -> str("search_title_rename")
        }
        title.stageScale = scale

        val placeholder = when {
            isSearch -> str("search_placeholder")
            isNewProfile -> str("search_placeholder_profile")
            else -> str("search_placeholder_folder")
        }
        val switchLabel = if (state.searchKeyboard == KeyboardLayout.RU) str("key_switch_abc") else str("key_switch_ru")
        val confirmLabel = if (isSearch) str("key_find") else str("key_save")
        val funcLabels = listOf(switchLabel, str("key_space"), str("key_backspace"), confirmLabel)

        val resultLabels = if (isSearch) {
            results.take(6).map { it.name } + listOf(str("search_in_browser"))
        } else if (isNewProfile) {
            val preview = state.searchQuery.trim().ifEmpty { str("profile_add") }
            listOf(strFmt("profile_default_save_preview", arrayOf(preview)))
        } else {
            val preview = state.searchQuery.trim().ifEmpty { str("folder_default_title") }
            listOf(strFmt("search_save_preview", arrayOf(preview)))
        }

        keyGrid.bind(
            queryText = state.searchQuery,
            placeholder = placeholder,
            keyboardLayout = state.searchKeyboard,
            funcLabels = funcLabels,
            resultLabels = resultLabels,
            focusNode = state.top.focus.node,
            appearance = appearance,
            scale = scale
        )
    }
}
