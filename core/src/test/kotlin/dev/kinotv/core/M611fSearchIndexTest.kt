package dev.kinotv.core

import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.search.Normalizer
import dev.kinotv.core.search.SearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class M611fSearchIndexTest {

    private val rawAliases: Map<String, List<String>> = mapOf(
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

    private fun naiveSearch(
        items: List<Item>,
        hiddenIds: Set<ItemId>,
        rawQuery: String,
        localeTag: String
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
        rawAliases[normalizedQuery]?.let { expandedTerms.addAll(it.map(Normalizer::normalize)) }
        for ((aliasKey, targets) in rawAliases) {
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
            if (bestRank < Int.MAX_VALUE) matches.add(Ranked(item, bestRank))
        }
        return matches.sortedWith { a, b ->
            val rankCmp = a.rank.compareTo(b.rank)
            if (rankCmp != 0) return@sortedWith rankCmp
            val nameCmp = collator.compare(a.item.name, b.item.name)
            if (nameCmp != 0) return@sortedWith nameCmp
            (a.item.packageName ?: a.item.id.raw).compareTo(b.item.packageName ?: b.item.id.raw)
        }.map { it.item }
    }

    private fun catalog60(): List<Item> {
        val seed = listOf(
            Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "red"),
            Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "red"),
            Item(ItemId.LOCAL_YT_MUSIC, "YouTube Music", null, true, "music", ItemCategory.LOCAL, "red"),
            Item(ItemId.app("com.amazon.cloud9"), "Silk Browser", "com.amazon.cloud9", true, "silk", ItemCategory.APP, "blue"),
            Item(ItemId.LOCAL_RECEIVER, "AirPlay", null, true, "local:receiver", ItemCategory.LOCAL, "amber"),
            Item(ItemId.app("com.amazon.venezia"), "App Store", "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
            Item(ItemId.LOCAL_SETTINGS, "Настройки", null, true, "local:settings", ItemCategory.LOCAL, "slate"),
            Item(ItemId.app("com.spotify.tv.android"), "Spotify", "com.spotify.tv.android", true, "spotify", ItemCategory.APP, "green"),
            Item(ItemId.app("org.videolan.vlc"), "VLC", "org.videolan.vlc", true, "vlc", ItemCategory.APP, "amber"),
            Item(ItemId.app("de.ard.mediathek"), "ARD Mediathek", "de.ard.mediathek", true, "tv", ItemCategory.APP, "blue"),
            Item(ItemId.app("de.zdf.mediathek"), "ZDF Mediathek", "de.zdf.mediathek", true, "tv", ItemCategory.APP, "amber"),
            Item(ItemId.app("de.strasse.app"), "Große Straße", "de.strasse.app", true, "map", ItemCategory.APP, "slate"),
            Item(ItemId.app("de.strasse.alt"), "Grosse Strasse", "de.strasse.alt", true, "map", ItemCategory.APP, "slate"),
            Item(ItemId.app("de.ueber.tv"), "Über TV", "de.ueber.tv", true, "tv", ItemCategory.APP, "blue"),
            Item(ItemId.app("de.aerger.app"), "Ärgerfrei", "de.aerger.app", true, "app", ItemCategory.APP, "green"),
            Item(ItemId.app("de.oeffentlich.tv"), "Öffentlich Live", "de.oeffentlich.tv", true, "tv", ItemCategory.APP, "blue"),
            Item(ItemId.app("ru.yolka.tv"), "Ёлка ТВ", "ru.yolka.tv", true, "tv", ItemCategory.APP, "green"),
            Item(ItemId.app("ru.elka.tv"), "Елка ТВ", "ru.elka.tv", true, "tv", ItemCategory.APP, "green"),
            Item(ItemId.app("ru.kino.hd"), "Кинопоиск", "ru.kino.hd", true, "video", ItemCategory.APP, "amber"),
            Item(ItemId.app("ru.ivi.app"), "Иви Кино", "ru.ivi.app", true, "video", ItemCategory.APP, "red"),
            Item(ItemId.app("de.musik.radio"), "Musik Welle", "de.musik.radio", true, "music", ItemCategory.APP, "blue"),
            Item(ItemId.app("ru.music.box"), "Музыка Плюс", "ru.music.box", true, "music", ItemCategory.APP, "red"),
            Item(ItemId.app("com.airshow.helper"), "AirShow Companion", "com.airshow.helper", true, "air", ItemCategory.APP, "amber"),
            Item(ItemId.app("com.einstellungen.helper"), "Einstellungen Pro", "com.einstellungen.helper", true, "sys", ItemCategory.APP, "slate")
        )
        val extra = (seed.size until 60).map { i ->
            val pkg = "org.example.app$i"
            val name = when (i % 5) {
                0 -> "Канал $i"
                1 -> "Überraschung $i"
                2 -> "Café Stream $i"
                3 -> "App Alpha $i"
                else -> "Медиа Центр $i"
            }
            Item(ItemId.app(pkg), name, pkg, true, "app", ItemCategory.APP, "slate")
        }
        return seed + extra
    }

    @Test
    fun perf9_indexedSearchMatchesNaiveReferenceExactlyOn60ItemRuDeCatalog() {
        val index = SearchIndex()
        val items = catalog60()
        val hidden = setOf(ItemId.app("org.videolan.vlc"), ItemId.app("org.example.app30"))
        val queries = listOf(
            "", "   ", "n", "net", "ю", "ют", "ютуб", "ютюб", "браузер", "интернет",
            "настройки", "einstellungen", "музыка", "musik", "airplay", "com.amazon",
            "str", "strasse", "straße", "елка", "ёлка", "über", "ärger", "cafe", "café",
            "youtube music", "yt", "nonexistent_xyz"
        )
        for (locale in listOf("ru", "de")) {
            for (h in listOf(emptySet(), hidden)) {
                for (q in queries) {
                    val expected = naiveSearch(items, h, q, locale)
                    val actual = index.search(items, h, q, locale)
                    assertEquals("Mismatch for locale=$locale hidden=${h.size} q='$q'", expected, actual)
                }
            }
        }

        // Catalog replacement must rebuild the index cleanly.
        val smaller = items.take(10)
        assertEquals(naiveSearch(smaller, emptySet(), "you", "ru"), index.search(smaller, emptySet(), "you", "ru"))
        assertEquals(naiveSearch(smaller, emptySet(), "", "de"), index.search(smaller, emptySet(), "", "de"))
    }

    @Test
    fun perf9_sharedSearchIndexIsThreadSafeAcrossAlternatingLocales() {
        val index = SearchIndex()
        val items = catalog60()
        val queries = listOf("", "ютуб", "браузер", "musik", "strasse", "airplay", "ёлка", "com.amazon")
        val locales = listOf("ru", "de")
        val expected = mutableMapOf<Pair<String, String>, List<Item>>()
        for (l in locales) for (q in queries) {
            expected[l to q] = naiveSearch(items, emptySet(), q, l)
        }

        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 4).map { tid ->
                Callable {
                    repeat(200) { iter ->
                        val l = locales[(tid + iter) and 1]
                        val q = queries[(tid * 3 + iter) % queries.size]
                        val got = index.search(items, emptySet(), q, l)
                        assertEquals("Concurrent mismatch t=$tid l=$l q=$q", expected[l to q], got)
                    }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun perf9_benchmark500Keystrokes() {
        val index = SearchIndex()
        val items = catalog60()
        val keystrokes = listOf("", "n", "ne", "net", "netf", "ю", "ют", "юту", "ютуб", "м", "му", "муз", "музы", "музык", "музыка", "b", "br", "bro", "brow", "brows")

        // Warmup
        repeat(50) { i ->
            index.search(items, emptySet(), keystrokes[i % keystrokes.size], "ru")
            naiveSearch(items, emptySet(), keystrokes[i % keystrokes.size], "ru")
        }

        val naiveStart = System.nanoTime()
        repeat(500) { i ->
            naiveSearch(items, emptySet(), keystrokes[i % keystrokes.size], "ru")
        }
        val naiveMs = (System.nanoTime() - naiveStart) / 1_000_000.0

        val fastStart = System.nanoTime()
        repeat(500) { i ->
            index.search(items, emptySet(), keystrokes[i % keystrokes.size], "ru")
        }
        val fastMs = (System.nanoTime() - fastStart) / 1_000_000.0
        println("M611f PERF-9 500 keystrokes (60 items): naive=${"%.2f".format(naiveMs)}ms indexed=${"%.2f".format(fastMs)}ms speedup=${"%.2f".format(naiveMs / fastMs)}x")
        assertTrue("Expected indexed search to outperform naive (naive=$naiveMs indexed=$fastMs)", fastMs < naiveMs)
    }
}
