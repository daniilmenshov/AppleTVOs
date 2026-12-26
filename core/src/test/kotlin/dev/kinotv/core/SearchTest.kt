package dev.kinotv.core

import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.search.Normalizer
import dev.kinotv.core.search.SearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val index = SearchIndex()

    @Test
    fun t14_cyrillicYoAndGermanEszettAndAliases() {
        assertEquals("еж", Normalizer.normalize("ЁЖ"))
        assertEquals("strasse", Normalizer.normalize("Straße"))

        val items = listOf(
            Item(ItemId.app("com.example.hedgehog"), "Ёж ТВ", "com.example.hedgehog", true, "hh"),
            Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "yt"),
            Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "nf"),
            Item(ItemId.app("com.amazon.cloud9"), "Silk", "com.amazon.cloud9", true, "silk"),
            Item(ItemId.app("com.example.street"), "Strasse Guide", "com.example.street", true, "st")
        )

        assertEquals("Ёж ТВ", index.search(items, emptySet(), "еж", "ru").first().name)
        assertEquals("Ёж ТВ", index.search(items, emptySet(), "ЁЖ", "ru").first().name)
        assertEquals("Strasse Guide", index.search(items, emptySet(), "Straße", "de").first().name)
        assertEquals("YouTube", index.search(items, emptySet(), "ютуб", "ru").first().name)
        assertEquals("Netflix", index.search(items, emptySet(), "нетфликс", "ru").first().name)
        assertEquals("Silk", index.search(items, emptySet(), "браузер", "ru").first().name)
        assertEquals("Silk", index.search(items, emptySet(), "интернет", "ru").first().name)

        // Hidden item is excluded from search
        val hidden = setOf(ItemId.app("com.netflix.ninja"))
        assertTrue(index.search(items, hidden, "нетфликс", "ru").isEmpty())
    }

    @Test
    fun t15_sixtyFiveCodePointsTruncatedSafelyWithoutSplittingSurrogates() {
        val raw = "А".repeat(63) + "🎬🎥" // 65 code points, last 2 are surrogate pairs
        assertEquals(65, raw.codePointCount(0, raw.length))

        val truncated = Normalizer.truncateCodePoints(raw, 64)
        assertEquals(64, truncated.codePointCount(0, truncated.length))
        assertTrue(truncated.endsWith("🎬"))
        assertFalse(Character.isHighSurrogate(truncated.last()))

        // Deleting last codepoint removes the entire emoji pair cleanly
        val deleted = Normalizer.deleteLastCodePoint(truncated)
        assertEquals(63, deleted.codePointCount(0, deleted.length))
        assertEquals("А".repeat(63), deleted)
    }

    @Test
    fun graphemeTruncationForFolderRename() {
        val longName = "Видеофильмы и сериалы на вечер дома"
        val capped = Normalizer.truncateGraphemes(longName, Normalizer.MAX_FOLDER_NAME_GRAPHEMES)
        assertEquals(24, capped.length)
    }
}
