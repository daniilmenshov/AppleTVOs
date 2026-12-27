package dev.kinotv.core.model

data class FocusId(
    val route: String,
    val node: String,
    val item: ItemId? = null
)
