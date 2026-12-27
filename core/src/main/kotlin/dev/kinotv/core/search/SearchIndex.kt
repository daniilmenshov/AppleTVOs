package dev.kinotv.core.search

import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import java.text.Collator
import java.util.Locale

class SearchIndex {
    private val aliases: Map<String, List<String>> = mapOf(
        "ютуб" to listOf("youtube", "com.amazon.firetv.youtube"),
        "ютюб" to listOf("youtube", "com.amazon.firetv.youtube"),
        "нетфликс" to listOf("netflix", "com.netflix.ninja"),
        "браузер" to listOf("silk", "cloud9", "интернет", "internet", "browser", "com.amazon.cloud9"),
        "интернет" to listOf("silk", "cloud9", "internet", "browser", "com.amazon.cloud9"),
        "browser" to listOf("silk", "cloud9", "интернет", "internet", "com.amazon.cloud9"),
        "магазин" to listOf("store", "appstore", "venezia", "com.amazon.venezia"),
        "настройки" to listOf("settings", "einstellungen", "local:settings"),
        "einstellungen" to listOf("settings", "настройки", "local:settings"),
        "airplay" to listOf("airshow", "прием экрана", "bildschirm", "local:receiver"),
        "ютуб музыка" to listOf("youtube music", "yt music", "local:yt_music"),
        "youtube music" to listOf("yt music", "ютуб музыка", "local:yt_music"),
        "yt music" to listOf("youtube music", "ютуб музыка", "local:yt_music"),
        "музыка" to listOf("music", "musik", "youtube music", "local:yt_music"),
        "musik" to listOf("music", "музыка", "youtube music", "local:yt_music")
    )

    fun search(
        items: List<Item>,
        hiddenIds: Set<ItemId>,
        rawQuery: String,
        localeTag: String = "ru"
    ): List<Item> {
        val visible = items.filter { it.id !in hiddenIds }
        val locale = if (localeTag == "de") Locale.GERMAN else Locale("ru")
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        val normalizedQuery = Normalizer.normalize(Normalizer.truncateCodePoints(rawQuery))

        if (normalizedQuery.isEmpty()) {
            return visible.sortedWith { a, b ->
                val cmp = collator.compare(a.name, b.name)
                if (cmp != 0) cmp else (a.packageName ?: a.id.raw).compareTo(b.packageName ?: b.id.raw)
            }
        }

        val expandedTerms = linkedSetOf(normalizedQuery)
        aliases[normalizedQuery]?.let { expandedTerms.addAll(it.map(Normalizer::normalize)) }
        for ((aliasKey, targets) in aliases) {
            if (aliasKey.startsWith(normalizedQuery) && normalizedQuery.length >= 2) {
                expandedTerms.addAll(targets.map(Normalizer::normalize))
            }
        }

        data class Ranked(val item: Item, val rank: Int)

        val matches = mutableListOf<Ranked>()
        for (item in visible) {
            val normName = Normalizer.normalize(item.name)
            val normPkg = item.packageName?.let(Normalizer::normalize).orEmpty()
            val normId = Normalizer.normalize(item.id.raw)

            var bestRank = Int.MAX_VALUE
            for (term in expandedTerms) {
                val r = when {
                    normName == term -> 0
                    normName.startsWith(term) -> 1
                    normName.contains(term) -> 2
                    normPkg.contains(term) || normId.contains(term) -> 3
                    else -> Int.MAX_VALUE
                }
                if (r < bestRank) bestRank = r
            }
            if (bestRank < Int.MAX_VALUE) {
                matches.add(Ranked(item, bestRank))
            }
        }

        return matches.sortedWith { a, b ->
            val rankCmp = a.rank.compareTo(b.rank)
            if (rankCmp != 0) return@sortedWith rankCmp
            val nameCmp = collator.compare(a.item.name, b.item.name)
            if (nameCmp != 0) return@sortedWith nameCmp
            (a.item.packageName ?: a.item.id.raw).compareTo(b.item.packageName ?: b.item.id.raw)
        }.map { it.item }
    }
}
