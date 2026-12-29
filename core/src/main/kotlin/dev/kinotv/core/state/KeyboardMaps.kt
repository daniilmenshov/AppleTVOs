package dev.kinotv.core.state

import dev.kinotv.core.model.KeyboardLayout

/**
 * Character grids for the on-screen search keyboard (data table, separated from reducer logic).
 */
object KeyboardMaps {
    const val COLUMNS = 6

    val RU_KEYS: List<String> = listOf(
        "а", "б", "в", "г", "д", "е",
        "ё", "ж", "з", "и", "й", "к",
        "л", "м", "н", "о", "п", "р",
        "с", "т", "у", "ф", "х", "ц",
        "ч", "ш", "щ", "ъ", "ы", "ь",
        "э", "ю", "я"
    )

    val DE_KEYS: List<String> = listOf(
        "a", "b", "c", "d", "e", "f",
        "g", "h", "i", "j", "k", "l",
        "m", "n", "o", "p", "q", "r",
        "s", "t", "u", "v", "w", "x",
        "y", "z", "ä", "ö", "ü", "ß"
    )

    val NUM_KEYS: List<String> = listOf(
        "1", "2", "3", "4", "5", "6",
        "7", "8", "9", "0", "-", "_",
        ".", ",", "!", "?", "@", "#",
        "/", ":", "+", "&", "(", ")"
    )

    fun keysFor(layout: KeyboardLayout): List<String> = when (layout) {
        KeyboardLayout.DE -> DE_KEYS
        KeyboardLayout.NUM -> NUM_KEYS
        KeyboardLayout.RU -> RU_KEYS
    }
}
