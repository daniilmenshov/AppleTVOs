package dev.kinotv.core.search

import java.text.BreakIterator
import java.text.Normalizer as JvmNormalizer
import java.util.Locale

object Normalizer {
    const val MAX_QUERY_CODEPOINTS = 64
    const val MAX_FOLDER_NAME_GRAPHEMES = 24

    fun normalize(input: String): String {
        if (input.isEmpty()) return ""
        val nfkc = JvmNormalizer.normalize(input, JvmNormalizer.Form.NFKC)
        val lowered = nfkc.lowercase(Locale.ROOT)
        val sb = StringBuilder(lowered.length)
        var i = 0
        while (i < lowered.length) {
            val cp = lowered.codePointAt(i)
            val charCount = Character.charCount(cp)
            when (cp) {
                'ё'.code -> sb.append('е')
                'ß'.code -> sb.append("ss")
                else -> sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString().trim()
    }

    /**
     * Truncates to at most [maxCodePoints] Unicode code points without splitting surrogate pairs.
     */
    fun truncateCodePoints(input: String, maxCodePoints: Int = MAX_QUERY_CODEPOINTS): String {
        if (maxCodePoints <= 0 || input.isEmpty()) return ""
        val count = input.codePointCount(0, input.length)
        if (count <= maxCodePoints) return input
        val endIndex = input.offsetByCodePoints(0, maxCodePoints)
        return input.substring(0, endIndex)
    }

    /**
     * Appends [addition] safely while keeping total length <= [maxCodePoints] code points.
     */
    fun appendCodePoints(current: String, addition: String, maxCodePoints: Int = MAX_QUERY_CODEPOINTS): String {
        return truncateCodePoints(current + addition, maxCodePoints)
    }

    /**
     * Deletes the last Unicode code point safely (handles surrogate pairs).
     */
    fun deleteLastCodePoint(input: String): String {
        if (input.isEmpty()) return ""
        val lastCodePointStart = input.offsetByCodePoints(input.length, -1)
        return input.substring(0, lastCodePointStart)
    }

    /**
     * Truncates to at most [maxGraphemes] user-perceived grapheme clusters (for folder renaming).
     */
    fun truncateGraphemes(input: String, maxGraphemes: Int = MAX_FOLDER_NAME_GRAPHEMES): String {
        if (maxGraphemes <= 0 || input.isEmpty()) return ""
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(input)
        var count = 0
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            count++
            if (count == maxGraphemes) {
                return input.substring(0, end)
            }
            end = iterator.next()
        }
        return input
    }

    fun deleteLastGrapheme(input: String): String {
        if (input.isEmpty()) return ""
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(input)
        val last = iterator.last()
        val prev = iterator.previous()
        return if (prev == BreakIterator.DONE) "" else input.substring(0, prev)
    }
}
