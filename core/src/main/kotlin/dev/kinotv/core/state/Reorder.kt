package dev.kinotv.core.state

import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutValidationResult
import dev.kinotv.core.model.LayoutValidator
import dev.kinotv.core.model.Profile

object Reorder {
    fun swapPins(layout: Layout, fromIndex: Int, toIndex: Int): Pair<Layout, Int> {
        val profile = layout.currentProfile()
        if (fromIndex !in profile.pins.indices || toIndex !in profile.pins.indices || fromIndex == toIndex) {
            return layout to fromIndex
        }
        val mutable = profile.pins.toMutableList()
        val tmp = mutable[fromIndex]
        mutable[fromIndex] = mutable[toIndex]
        mutable[toIndex] = tmp
        val updated = layout.updateCurrentProfile { it.copy(pins = mutable) }
        return updated to toIndex
    }

    fun movePin(layout: Layout, slotIndex: Int, dir: Direction): Pair<Layout, Int> {
        val target = when (dir) {
            Direction.LEFT -> (slotIndex - 1).coerceAtLeast(0)
            Direction.RIGHT -> (slotIndex + 1).coerceAtMost(Profile.PIN_COUNT - 1)
            else -> slotIndex
        }
        return swapPins(layout, slotIndex, target)
    }

    data class CrossZoneTransfer(
        val layout: Layout,
        val targetIndex: Int,
        val movedToDock: Boolean
    )

    /**
     * Reorders items in S04 All Apps grid by ItemId using profile.appOrder without touching dock pins (A3).
     */
    fun moveLibraryItem(
        layout: Layout,
        currentOrder: List<ItemId>,
        itemId: ItemId,
        columns: Int,
        dir: Direction
    ): Pair<Layout, Int> {
        if (currentOrder.isEmpty() || columns <= 0) return layout to 0
        val fromIdx = currentOrder.indexOf(itemId)
        if (fromIdx < 0) return layout to 0
        val moved = GridMath.move(fromIdx, fromIdx % columns, currentOrder.size, columns, dir)
        val targetIdx = moved.index
        if (targetIdx == fromIdx) return layout to fromIdx
        val mutable = currentOrder.toMutableList()
        val elem = mutable.removeAt(fromIdx)
        mutable.add(targetIdx, elem)
        val updated = layout.updateCurrentProfile { it.copy(appOrder = mutable) }
        return updated to targetIdx
    }

    /**
     * Promotes a Library item into the Dock at [targetSlot], displacing any previous occupant
     * to the front of profile.appOrder with no duplicates.
     */
    fun moveLibraryToPin(
        layout: Layout,
        unpinnedOrder: List<ItemId>,
        itemId: ItemId,
        targetSlot: Int
    ): CrossZoneTransfer {
        val profile = layout.currentProfile()
        val slot = targetSlot.coerceIn(0, Profile.PIN_COUNT - 1)
        val displaced = profile.pins.getOrNull(slot)?.takeIf { it != itemId }
        val newPins = profile.pins.toMutableList()
        for (i in newPins.indices) {
            if (newPins[i] == itemId) newPins[i] = null
        }
        newPins[slot] = itemId
        val remainingUnpinned = unpinnedOrder.filterNot { it == itemId || it == displaced }
        val newOrder = buildList {
            if (displaced != null) add(displaced)
            addAll(remainingUnpinned)
        }.distinct()
        val updated = layout.updateCurrentProfile { it.copy(pins = newPins, appOrder = newOrder) }
        return if (LayoutValidator.validate(updated) is LayoutValidationResult.Valid) {
            CrossZoneTransfer(updated, slot, movedToDock = true)
        } else {
            CrossZoneTransfer(layout, slot, movedToDock = true)
        }
    }

    /**
     * Demotes a non-empty Dock pin from [slotIndex] into Library row-0 at the matching column
     * (clamped to the unpinned list size), freeing the Dock slot to null.
     */
    fun movePinToLibrary(
        layout: Layout,
        slotIndex: Int,
        unpinnedOrder: List<ItemId>,
        columns: Int
    ): CrossZoneTransfer {
        val profile = layout.currentProfile()
        if (slotIndex !in profile.pins.indices) {
            return CrossZoneTransfer(layout, slotIndex.coerceIn(0, Profile.PIN_COUNT - 1), movedToDock = true)
        }
        val movedId = profile.pins[slotIndex]
            ?: return CrossZoneTransfer(layout, slotIndex, movedToDock = true)
        val newPins = profile.pins.toMutableList()
        newPins[slotIndex] = null
        val cleaned = unpinnedOrder.filterNot { it == movedId }
        val insertIdx = slotIndex.coerceIn(0, cleaned.size)
        val newOrder = cleaned.toMutableList().apply { add(insertIdx, movedId) }.distinct()
        val updated = layout.updateCurrentProfile { it.copy(pins = newPins, appOrder = newOrder) }
        return if (LayoutValidator.validate(updated) is LayoutValidationResult.Valid) {
            CrossZoneTransfer(updated, insertIdx, movedToDock = false)
        } else {
            CrossZoneTransfer(layout, slotIndex, movedToDock = true)
        }
    }

    fun swapFolderItems(layout: Layout, folderId: String, fromIndex: Int, toIndex: Int): Pair<Layout, Int> {
        val profile = layout.currentProfile()
        val folder = profile.folders.firstOrNull { it.id == folderId } ?: return layout to fromIndex
        if (fromIndex !in folder.items.indices || toIndex !in folder.items.indices || fromIndex == toIndex) {
            return layout to fromIndex
        }
        val mutable = folder.items.toMutableList()
        val tmp = mutable[fromIndex]
        mutable[fromIndex] = mutable[toIndex]
        mutable[toIndex] = tmp
        val updated = layout.updateCurrentProfile { p ->
            p.copy(folders = p.folders.map { if (it.id == folderId) it.copy(items = mutable) else it })
        }
        return updated to toIndex
    }

    fun assignPin(layout: Layout, slotIndex: Int, itemId: ItemId): Layout {
        if (slotIndex !in 0 until Profile.PIN_COUNT) return layout
        val updated = layout.updateCurrentProfile { profile ->
            val existingIdx = profile.pins.indexOf(itemId)
            val mutable = profile.pins.toMutableList()
            if (existingIdx >= 0 && existingIdx != slotIndex) {
                mutable[existingIdx] = null
            }
            mutable[slotIndex] = itemId
            profile.copy(pins = mutable, lastFocus = itemId)
        }
        return if (LayoutValidator.validate(updated) is LayoutValidationResult.Valid) updated else layout
    }

    fun removeFromFolder(layout: Layout, folderId: String, itemId: ItemId): Layout {
        return layout.updateCurrentProfile { profile ->
            val target = profile.folders.firstOrNull { it.id == folderId } ?: return@updateCurrentProfile profile
            val remaining = target.items.filterNot { it == itemId }
            if (remaining.isEmpty()) {
                // Remove empty folder only; app remains available in library (T13)
                val folderPinId = ItemId.folder(folderId)
                profile.copy(
                    folders = profile.folders.filterNot { it.id == folderId },
                    pins = profile.pins.map { if (it == folderPinId) null else it }
                )
            } else {
                profile.copy(
                    folders = profile.folders.map { if (it.id == folderId) it.copy(items = remaining) else it }
                )
            }
        }
    }

    fun validateDraft(draft: Layout): LayoutValidationResult = LayoutValidator.validate(draft)
}
