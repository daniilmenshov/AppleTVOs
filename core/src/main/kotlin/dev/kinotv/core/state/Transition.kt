package dev.kinotv.core.state

import dev.kinotv.core.model.UiState

data class Transition(
    val next: UiState,
    val effects: List<Effect> = emptyList()
)
