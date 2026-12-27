package dev.kinotv.core.state

import dev.kinotv.core.model.KeyboardLayout

/**
 * Character grids for the on-screen search keyboard (data table, separated from reducer logic).
 */
object KeyboardMaps {
    val RU_KEYS: List<String> = listOf(
        "А", "Б", "В", "Г", "Д", "Е", "Ё", "Ж", "З",
        "И", "Й", "К", "Л", "М", "Н", "О", "П", "Р",
        "С", "Т", "У", "Ф", "Х", "Ц", "Ч", "Ш", "Щ",
        "Ъ", "Ы", "Ь", "Э", "Ю", "Я", "1", "2", "3",
        "4", "5", "6", "7", "8", "9", "0", ".", "-"
    )

    val DE_KEYS: List<String> = listOf(
        "A", "B", "C", "D", "E", "F", "G", "H", "I",
        "J", "K", "L", "M", "N", "O", "P", "Q", "R",
        "S", "T", "U", "V", "W", "X", "Y", "Z", "Ä",
        "Ö", "Ü", "ß", "1", "2", "3", "4", "5", "6",
        "7", "8", "9", "0", ".", "-", "_", "/", ":"
    )

    fun keysFor(layout: KeyboardLayout): List<String> =
        if (layout == KeyboardLayout.DE) DE_KEYS else RU_KEYS
}
