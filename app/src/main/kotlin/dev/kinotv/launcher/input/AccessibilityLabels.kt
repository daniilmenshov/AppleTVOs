package dev.kinotv.launcher.input

import dev.kinotv.core.model.ControlTab
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph

object AccessibilityLabels {
    fun screenTitleKey(routeId: String): String = when (routeId) {
        RouteId.S01 -> "setup_title"
        RouteId.S02 -> "app_name"
        RouteId.S03 -> "shelf_sub"
        RouteId.S04 -> "library_title"
        RouteId.S05 -> "menu_move"
        RouteId.S06a -> "reorder_title"
        RouteId.S06b -> "folder_default_title"
        RouteId.S07 -> "recents_title"
        RouteId.S08 -> "search_title"
        RouteId.S09 -> "control_title"
        RouteId.S10 -> "control_profiles"
        RouteId.S11 -> "settings_title"
        RouteId.S12 -> "access_title"
        RouteId.S13 -> "tile_internet"
        RouteId.S14 -> "receiver_title"
        RouteId.S15 -> "receiver_pair_title"
        RouteId.S16 -> "receiver_stream_surface"
        RouteId.S17 -> "receiver_error_title"
        RouteId.S25 -> "recovery_title"
        RouteId.S25b -> "confirm_switch_screen_title"
        else -> "app_name"
    }

    fun formatTileDescription(
        name: String,
        index: Int,
        total: Int,
        focused: Boolean,
        str: (String) -> String,
        strFmt: (String, Array<Any>) -> String
    ): String {
        val base = strFmt("a11y_tile_fmt", arrayOf(name, index + 1, total))
        return if (focused) "$base, ${str("a11y_focused")}" else base
    }

    fun activeDescription(state: UiState, str: (String) -> String): String = when {
        state.top.id == RouteId.S02 && state.top.focus.node == FocusGraph.CAPSULE_CONTROLS ->
            str("a11y_capsule_controls")
        state.top.id == RouteId.S02 && state.top.focus.node == FocusGraph.CAPSULE_AVATAR ->
            "${str("control_profiles")}, ${state.activeLayout.currentProfile().title}"
        state.top.id == RouteId.S09 && state.s09Tab == ControlTab.PROFILES ->
            "${str("control_profiles")}, ${state.activeLayout.currentProfile().title}"
        else -> str(screenTitleKey(state.top.id))
    }
}
