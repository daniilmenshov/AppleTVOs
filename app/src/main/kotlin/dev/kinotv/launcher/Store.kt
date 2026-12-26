package dev.kinotv.launcher

import android.os.Handler
import android.os.Looper
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.Reducer
import java.util.ArrayDeque

/**
 * Single-threaded FIFO state store running strictly on the main Looper (SPEC §2).
 */
class Store(
    initialState: UiState,
    private val reducer: Reducer,
    private val onStateChanged: (UiState) -> Unit,
    private val onEffects: (List<Effect>) -> Unit,
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
) {
    var state: UiState = initialState
        private set

    private val queue = ArrayDeque<Action>()
    private var draining = false

    fun dispatch(action: Action) {
        if (Looper.myLooper() != mainHandler.looper) {
            mainHandler.post { dispatch(action) }
            return
        }
        queue.addLast(action)
        if (draining) return
        draining = true
        try {
            while (queue.isNotEmpty()) {
                val nextAction = queue.removeFirst()
                val previousState = state
                val transition = reducer.reduce(previousState, nextAction)
                state = transition.next
                if (state != previousState) {
                    onStateChanged(state)
                }
                if (transition.effects.isNotEmpty()) {
                    onEffects(transition.effects)
                }
            }
        } finally {
            draining = false
        }
    }
}
