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
    val appOrder: List<ItemId> = emptyList(),
    val avatar: String? = null
) {
    val avatarInitial: String
        get() = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "K"

    val avatarMonogram: String
        get() {
            val words = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return when {
                words.size >= 2 -> "${words[0].first().uppercaseChar()}${words[1].first().uppercaseChar()}"
                words.size == 1 -> words[0].first().uppercaseChar().toString()
                else -> "K"
            }
        }

    companion object {
        const val DEFAULT_WALLPAPER = "builtin:mountain"
        const val PIN_COUNT = 6
        const val MAX_FOLDERS = 50
        const val MAX_FOLDER_ITEMS = 12
        const val MAX_RECENTS = 12
        const val MEMOJI_COUNT = 8
        const val INITIALS_PALETTE_COUNT = 6

        private val SAFE_PHOTO_FILENAME = Regex("^[A-Za-z0-9._-]{1,80}$")

        fun isValidAvatarSpec(spec: String): Boolean {
            return when {
                spec == "initials" -> true
                spec.startsWith("memoji:") -> {
                    val idx = spec.removePrefix("memoji:").toIntOrNull()
                    idx != null && idx in 0 until MEMOJI_COUNT
                }
                spec.startsWith("initials:") -> {
                    val idx = spec.removePrefix("initials:").toIntOrNull()
                    idx != null && idx in 0 until INITIALS_PALETTE_COUNT
                }
                spec.startsWith("photo:") -> {
                    val name = spec.removePrefix("photo:")
                    SAFE_PHOTO_FILENAME.matches(name) && !name.contains("..")
                }
                else -> false
            }
        }
    }
}
