package dev.kinotv.core.search

import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import java.text.CollationKey
import java.text.Collator
import java.util.Locale

class SearchIndex {
    private val normalizedAliases: Map<String, List<String>>
    private val normalizedAliasEntries: List<Pair<String, List<String>>>

    private class Entry(
        val item: Item,
        val normName: String,
        val normPkg: String,
        val normId: String,
        val nameKey: CollationKey,
        val tieKey: String
    )

    private class IndexedCatalog(
        val itemsRef: List<Item>,
        val itemsSize: Int,
        val localeKey: String,
        val sortedEntries: List<Entry>,
        val allItemsSorted: List<Item>
    )

    @Volatile
    private var cachedCatalog: IndexedCatalog? = null

    init {
        val rawAliases: Map<String, List<String>> = mapOf(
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
        val map = LinkedHashMap<String, List<String>>(rawAliases.size)
        val list = ArrayList<Pair<String, List<String>>>(rawAliases.size)
        for ((k, targets) in rawAliases) {
            val normKey = Normalizer.normalize(k)
            val normTargets = targets.map(Normalizer::normalize)
            map[normKey] = normTargets
            list.add(normKey to normTargets)
        }
        normalizedAliases = map
        normalizedAliasEntries = list
    }

    private fun buildIndex(items: List<Item>, localeKey: String): IndexedCatalog {
        val locale = if (localeKey == "de") Locale.GERMAN else Locale("ru")
        // Collator is strictly local to this build call and never shared across threads.
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        val entries = ArrayList<Entry>(items.size)
        for (item in items) {
            entries.add(
                Entry(
                    item = item,
                    normName = Normalizer.normalize(item.name),
                    normPkg = item.packageName?.let(Normalizer::normalize).orEmpty(),
                    normId = Normalizer.normalize(item.id.raw),
                    nameKey = collator.getCollationKey(item.name),
                    tieKey = item.packageName ?: item.id.raw
                )
            )
        }
        entries.sortWith { a, b ->
            val cmp = a.nameKey.compareTo(b.nameKey)
            if (cmp != 0) cmp else a.tieKey.compareTo(b.tieKey)
        }
        val allSorted = entries.map { it.item }
        return IndexedCatalog(items, items.size, localeKey, entries, allSorted)
    }

    fun search(
        items: List<Item>,
        hiddenIds: Set<ItemId>,
        rawQuery: String,
        localeTag: String = "ru"
    ): List<Item> {
        val localeKey = if (localeTag == "de") "de" else "ru"
        val current = cachedCatalog
        val indexed = if (current != null &&
            current.itemsRef === items &&
            current.itemsSize == items.size &&
            current.localeKey == localeKey
        ) {
            current
        } else {
            buildIndex(items, localeKey).also { cachedCatalog = it }
        }

        val normalizedQuery = Normalizer.normalize(Normalizer.truncateCodePoints(rawQuery))
        if (normalizedQuery.isEmpty()) {
            if (hiddenIds.isEmpty()) return indexed.allItemsSorted
            val out = ArrayList<Item>(indexed.sortedEntries.size)
            for (entry in indexed.sortedEntries) {
                if (entry.item.id !in hiddenIds) out.add(entry.item)
            }
            return out
        }

        val expandedTerms = linkedSetOf(normalizedQuery)
        normalizedAliases[normalizedQuery]?.let { expandedTerms.addAll(it) }
        if (normalizedQuery.length >= 2) {
            for ((aliasKey, targets) in normalizedAliasEntries) {
                if (aliasKey.startsWith(normalizedQuery)) {
                    expandedTerms.addAll(targets)
                }
            }
        }

        val rank0 = ArrayList<Item>()
        val rank1 = ArrayList<Item>()
        val rank2 = ArrayList<Item>()
        val rank3 = ArrayList<Item>()

        for (entry in indexed.sortedEntries) {
            if (entry.item.id in hiddenIds) continue
            var bestRank = Int.MAX_VALUE
            for (term in expandedTerms) {
                val r = when {
                    entry.normName == term -> 0
                    entry.normName.startsWith(term) -> 1
                    entry.normName.contains(term) -> 2
                    entry.normPkg.contains(term) || entry.normId.contains(term) -> 3
                    else -> Int.MAX_VALUE
                }
                if (r < bestRank) {
                    bestRank = r
                    if (bestRank == 0) break
                }
            }
            when (bestRank) {
                0 -> rank0.add(entry.item)
                1 -> rank1.add(entry.item)
                2 -> rank2.add(entry.item)
                3 -> rank3.add(entry.item)
            }
        }

        val total = rank0.size + rank1.size + rank2.size + rank3.size
        if (total == 0) return emptyList()
        val result = ArrayList<Item>(total)
        result.addAll(rank0)
        result.addAll(rank1)
        result.addAll(rank2)
        result.addAll(rank3)
        return result
    }
}
