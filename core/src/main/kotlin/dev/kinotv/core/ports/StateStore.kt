package dev.kinotv.core.ports

import dev.kinotv.core.model.Layout

interface StateStore {
    fun read(): Layout
    fun commit(next: Layout): Result<Unit>
}
