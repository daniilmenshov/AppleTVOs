package dev.kinotv.launcher

import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.ports.Catalog

/**
 * Deterministic demo catalog for debug builds and geometry verification (SPEC S02/S04).
 */
class DemoCatalog(private val str: (String) -> String) : Catalog {
    override fun list(locale: String): List<Item> {
        val base = listOf(
            Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "night"),
            Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "white"),
            Item(ItemId.app("com.amazon.cloud9"), str("tile_internet"), "com.amazon.cloud9", true, "silk", ItemCategory.APP, "ocean"),
            Item(ItemId.LOCAL_RECEIVER, str("tile_airplay"), null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
            Item(ItemId.app("com.amazon.venezia"), str("tile_store"), "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
            Item(ItemId.LOCAL_SETTINGS, str("tile_settings"), null, true, "local:settings", ItemCategory.LOCAL, "gray"),
            Item(ItemId.LOCAL_SEARCH, str("tile_search"), null, true, "local:search", ItemCategory.LOCAL, "night"),
            Item(ItemId.app("com.example.photos"), if (locale == "de") "Fotos" else "Фото", "com.example.photos", true, "photos", ItemCategory.APP, "white"),
            Item(ItemId.app("local.tv.language"), if (locale == "de") "Sprache" else "Язык", "local.tv.language", true, "lang", ItemCategory.APP, "ocean"),
            Item(ItemId.app("com.example.files"), if (locale == "de") "Dateien" else "Файлы", "com.example.files", true, "files", ItemCategory.APP, "blue"),
            Item(ItemId.app("com.example.music"), if (locale == "de") "Musik" else "Музыка", "com.example.music", true, "music", ItemCategory.APP, "night"),
            Item(ItemId.app("com.example.network"), if (locale == "de") "Netzwerk" else "Сеть", "com.example.network", true, "net", ItemCategory.APP, "white"),
            Item(ItemId.app("com.example.games"), if (locale == "de") "Spiele" else "Игры", "com.example.games", true, "games", ItemCategory.APP, "ocean"),
            Item(ItemId.app("com.example.downloads"), if (locale == "de") "Downloads" else "Загрузки", "com.example.downloads", true, "dl", ItemCategory.APP, "blue"),
            Item(ItemId.LOCAL_RECOVERY, str("tile_recovery"), null, true, "local:recovery", ItemCategory.LOCAL, "gray"),
            Item(ItemId.app("com.spocky.projengmenu"), "Projectivy", "com.spocky.projengmenu", true, "projectivy", ItemCategory.APP, "purple")
        )
        return base
    }
}
