package dev.kinotv.core.model

@JvmInline
value class ItemId(val raw: String) {
    val isApp: Boolean get() = raw.startsWith(PREFIX_APP) && raw.length > PREFIX_APP.length
    val isLocal: Boolean get() = raw.startsWith(PREFIX_LOCAL) && raw.length > PREFIX_LOCAL.length
    val isFolder: Boolean get() = raw.startsWith(PREFIX_FOLDER) && raw.length > PREFIX_FOLDER.length

    val packageNameOrNull: String? get() = if (isApp) raw.removePrefix(PREFIX_APP) else null
    val folderIdOrNull: String? get() = if (isFolder) raw.removePrefix(PREFIX_FOLDER) else null

    companion object {
        const val PREFIX_APP = "app:"
        const val PREFIX_LOCAL = "local:"
        const val PREFIX_FOLDER = "folder:"

        val LOCAL_RECEIVER = ItemId("local:receiver")
        val LOCAL_SETTINGS = ItemId("local:settings")
        val LOCAL_SEARCH = ItemId("local:search")
        val LOCAL_ALL_APPS = ItemId("local:all_apps")
        val LOCAL_RECOVERY = ItemId("local:recovery")
        val LOCAL_BROWSER = ItemId("local:browser")
        val LOCAL_STORE = ItemId("local:store")
        val LOCAL_YT_MUSIC = ItemId("local:yt_music")

        val ALLOWED_LOCAL_IDS: Set<ItemId> = setOf(
            LOCAL_RECEIVER,
            LOCAL_SETTINGS,
            LOCAL_SEARCH,
            LOCAL_ALL_APPS,
            LOCAL_RECOVERY,
            LOCAL_BROWSER,
            LOCAL_STORE,
            LOCAL_YT_MUSIC
        )

        private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        private val FOLDER_UUID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")

        fun app(pkg: String): ItemId = ItemId("$PREFIX_APP$pkg")
        fun folder(id: String): ItemId = ItemId("$PREFIX_FOLDER$id")

        fun isValidId(id: ItemId): Boolean {
            val raw = id.raw
            if (raw.isBlank() || raw.length > 160) return false
            return when {
                id in ALLOWED_LOCAL_IDS -> true
                id.isApp -> PACKAGE_REGEX.matches(raw.removePrefix(PREFIX_APP))
                id.isFolder -> FOLDER_UUID_REGEX.matches(raw.removePrefix(PREFIX_FOLDER))
                else -> false
            }
        }
    }
}

enum class ItemCategory {
    APP,
    LOCAL,
    FOLDER
}

data class Item(
    val id: ItemId,
    val name: String,
    val packageName: String?,
    val available: Boolean,
    val iconKey: String,
    val category: ItemCategory = when {
        id.isFolder -> ItemCategory.FOLDER
        id.isLocal -> ItemCategory.LOCAL
        else -> ItemCategory.APP
    },
    val styleKey: String = "gray"
)
