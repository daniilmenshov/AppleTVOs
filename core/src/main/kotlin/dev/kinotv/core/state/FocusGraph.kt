package dev.kinotv.core.state

import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.RouteId

object FocusGraph {
    fun dockNode(slot: Int): String = "pin${slot.coerceIn(0, 5)}"
    fun dockIndex(node: String): Int? = node.removePrefix("pin").toIntOrNull()?.takeIf { node.startsWith("pin") && it in 0..5 }

    fun cellNode(index: Int): String = "cell$index"
    fun cellIndex(node: String): Int? = node.removePrefix("cell").toIntOrNull()?.takeIf { node.startsWith("cell") && it >= 0 }

    fun tileNode(index: Int): String = "tile$index"
    fun tileIndex(node: String): Int? = node.removePrefix("tile").toIntOrNull()?.takeIf { node.startsWith("tile") && it >= 0 }

    fun keyNode(index: Int): String = "key$index"
    fun keyIndex(node: String): Int? = node.removePrefix("key").toIntOrNull()?.takeIf { node.startsWith("key") && it in 0..44 }

    fun funcNode(index: Int): String = "func$index"
    fun funcIndex(node: String): Int? = node.removePrefix("func").toIntOrNull()?.takeIf { node.startsWith("func") && it in 0..3 }

    fun segNode(index: Int): String = "seg$index"
    fun segIndex(node: String): Int? = node.removePrefix("seg").toIntOrNull()?.takeIf { node.startsWith("seg") && it in 0..2 }

    const val KEY_CLEAR = "func_clear"

    fun resultNode(index: Int): String = "result$index"
    fun resultIndex(node: String): Int? = node.removePrefix("result").toIntOrNull()?.takeIf { node.startsWith("result") && it in 0..6 }

    fun rowNode(index: Int): String = "row$index"
    fun rowIndex(node: String): Int? = node.removePrefix("row").toIntOrNull()?.takeIf { node.startsWith("row") && it >= 0 }

    fun valueNode(index: Int): String = "value$index"
    fun valueIndex(node: String): Int? = node.removePrefix("value").toIntOrNull()?.takeIf { node.startsWith("value") && it >= 0 }

    const val CAPSULE_CONTROLS = "capsule_controls"
    const val CAPSULE_AVATAR = "capsule_avatar"
    const val TILE_EDIT_ACTIONS = "tile_edit_actions"
    fun isCapsuleNode(node: String): Boolean = node == CAPSULE_CONTROLS || node == CAPSULE_AVATAR

    const val S09_TAB_CONTROLS = "tab_controls"
    const val S09_TAB_PROFILES = "tab_profiles"
    const val S09_ALL_APPS = "ctrl_all_apps"
    const val S09_RECEIVER = "ctrl_receiver"
    const val S09_WIFI = "ctrl_wifi"
    const val S09_BLUETOOTH = "ctrl_bluetooth"
    const val S09_RECENTS = "ctrl_recents"
    const val S09_SETTINGS = "ctrl_settings"
    const val S09_MANAGE_TILES = "ctrl_manage_tiles"
    const val S09_SAVER = "ctrl_saver"
    const val S09_SEARCH = "ctrl_search"
    const val S09_ACCESS = "ctrl_access"
    const val S09_RECOVERY = "ctrl_recovery"
    const val S09_PROFILES = "ctrl_profiles"
    const val PROFILE_ADD = "profile_add"
    const val AVATAR_BTN_COLOR = "avatar_btn_color"
    const val AVATAR_BTN_PHOTO = "avatar_btn_photo"

    fun profileNode(index: Int): String = "profile$index"
    fun profileIndex(node: String): Int? = node.removePrefix("profile").toIntOrNull()?.takeIf { node.startsWith("profile") && it >= 0 }

    fun moveVerticalList(currentIndex: Int, count: Int, dir: Direction): Int {
        if (count <= 0) return 0
        return when (dir) {
            Direction.UP -> (currentIndex - 1).coerceAtLeast(0)
            Direction.DOWN -> (currentIndex + 1).coerceAtMost(count - 1)
            else -> currentIndex.coerceIn(0, count - 1)
        }
    }

    /**
     * Recovers focus to the last valid item (existing profile), or for a new profile (lastFocus == null)
     * chooses pin0 if available (Netflix), else first available pin, else settings, else nearest surviving slot.
     */
    fun recoverDockFocus(
        pins: List<ItemId?>,
        lastFocus: ItemId?,
        preferredIndex: Int = 0,
        availableIds: Set<ItemId>? = null
    ): FocusId {
        if (lastFocus != null) {
            val idx = pins.indexOf(lastFocus)
            if (idx >= 0) return FocusId(RouteId.S02, dockNode(idx), lastFocus)
        }
        if (availableIds != null && pins.isNotEmpty()) {
            val firstPin = pins.getOrNull(0)
            if (firstPin != null && firstPin in availableIds) {
                return FocusId(RouteId.S02, dockNode(0), firstPin)
            }
            for (i in pins.indices) {
                val p = pins[i]
                if (p != null && p != ItemId.LOCAL_SETTINGS && p in availableIds) {
                    return FocusId(RouteId.S02, dockNode(i), p)
                }
            }
            val settingsIdx = pins.indexOf(ItemId.LOCAL_SETTINGS)
            if (settingsIdx >= 0) return FocusId(RouteId.S02, dockNode(settingsIdx), ItemId.LOCAL_SETTINGS)
        }
        val clamped = preferredIndex.coerceIn(0, (pins.size - 1).coerceAtLeast(0))
        if (pins.isNotEmpty()) {
            // Search outward, checking left before right on equal distance
            for (dist in 0 until pins.size) {
                val left = clamped - dist
                if (left >= 0 && pins[left] != null) {
                    return FocusId(RouteId.S02, dockNode(left), pins[left])
                }
                val right = clamped + dist
                if (right < pins.size && pins[right] != null) {
                    return FocusId(RouteId.S02, dockNode(right), pins[right])
                }
            }
            val settingsIdx = pins.indexOf(ItemId.LOCAL_SETTINGS)
            if (settingsIdx >= 0) return FocusId(RouteId.S02, dockNode(settingsIdx), ItemId.LOCAL_SETTINGS)
            return FocusId(RouteId.S02, dockNode(clamped), null)
        }
        return FocusId(RouteId.S02, "pin5", ItemId.LOCAL_SETTINGS)
    }

    fun recoverLibraryFocus(
        items: List<Item>,
        lastItem: ItemId?,
        preferredIndex: Int
    ): FocusId {
        if (items.isEmpty()) return FocusId(RouteId.S04, "settings", ItemId.LOCAL_SETTINGS)
        if (lastItem != null) {
            val idx = items.indexOfFirst { it.id == lastItem }
            if (idx >= 0) return FocusId(RouteId.S04, cellNode(idx), lastItem)
        }
        val idx = GridMath.nearestIndex(preferredIndex, items.size)
        return FocusId(RouteId.S04, cellNode(idx), items[idx].id)
    }

    /**
     * Returns whether S05 tile menu plate should open to the left of the focused tile.
     */
    fun shouldFlipMenuLeft(slotIndex: Int, columns: Int): Boolean {
        if (columns <= 0) return false
        val col = slotIndex % columns
        return col >= columns - 2
    }
}
