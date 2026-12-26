package dev.kinotv.core.ports

import dev.kinotv.core.model.Item

interface Catalog {
    fun list(locale: String): List<Item>
}
