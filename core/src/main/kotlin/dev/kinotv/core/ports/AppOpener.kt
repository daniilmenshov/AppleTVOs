package dev.kinotv.core.ports

import dev.kinotv.core.model.ItemId

interface AppOpener {
    fun open(id: ItemId): Result<Unit>
}
