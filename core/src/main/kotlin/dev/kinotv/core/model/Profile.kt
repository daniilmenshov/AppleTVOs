package dev.kinotv.core.model

data class Folder(
    val id: String,
    val title: String,
    val items: List<ItemId> = emptyList()
) {
    val itemId: ItemId get() = ItemId.folder(id)
}

data class Profile(
    val id: String,
    val title: String,
    val pins: List<ItemId?>,
    val folders: List<Folder> = emptyList(),
    val hidden: List<ItemId> = emptyList(),
    val recent: List<ItemId> = emptyList(),
    val wallpaper: String = DEFAULT_WALLPAPER,
    val lastFocus: ItemId? = null,
    val appOrder: List<ItemId> = emptyList()
) {
    val avatarInitial: String
        get() = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "K"

    companion object {
        const val DEFAULT_WALLPAPER = "builtin:mountain"
        const val PIN_COUNT = 6
        const val MAX_FOLDERS = 50
        const val MAX_FOLDER_ITEMS = 12
        const val MAX_RECENTS = 12
    }
}
