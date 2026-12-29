package dev.kinotv.launcher.input

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.KeyInterpreter
import dev.kinotv.core.state.RemoteKey

/**
 * Translates Android TV remote KeyEvents into KeyInterpreter actions.
 * Passes HOME, VOICE, POWER, VOLUME, CEC, and media keys untouched to Fire OS (SPEC §4.1).
 */
class RemoteAdapter(
    private val interpreter: KeyInterpreter,
    private val stateProvider: () -> UiState,
    private val dispatch: (Action) -> Unit,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val onOkPressStateChanged: ((Boolean) -> Unit)? = null,
    private val onOkKeyUp: (() -> Unit)? = null
) {
    private val repeatRunnable = Runnable {
        val actions = interpreter.pollRepeat()
        actions.forEach { action ->
            val mapped = if (action is Action.Move) action.copy(isRepeat = true) else action
            dispatch(mapped)
        }
        scheduleTimers()
    }

    private val longPressRunnable = Runnable {
        val actions = interpreter.pollLongPress()
        if (actions.isNotEmpty()) {
            onOkPressStateChanged?.invoke(false)
        }
        actions.forEach(dispatch)
        scheduleTimers()
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val key = mapKeyCode(event.keyCode)
        if (key == RemoteKey.PASSTHROUGH) return false

        // Always inspect cancel flags BEFORE processing DOWN or UP so canceled OK UP never triggers Select/Launch (REVIEW.md #1)
        val isCanceled = event.isCanceled ||
            (event.flags and (KeyEvent.FLAG_CANCELED or KeyEvent.FLAG_CANCELED_LONG_PRESS)) != 0
        if (isCanceled) {
            cancelAll()
            return true
        }

        val state = stateProvider()
        val top = state.top
        val token = "${top.id}:${top.focus.node}"
        val isSaver = top.id == RouteId.S19
        val supportsLong = (top.id == RouteId.S02 &&
            !dev.kinotv.core.state.FocusGraph.isCapsuleNode(top.focus.node) &&
            top.focus.node != dev.kinotv.core.state.FocusGraph.TILE_EDIT_ACTIONS) ||
            (top.id == RouteId.S04 &&
                state.pinAssignSlot == null &&
                state.folderAssignId == null &&
                top.focus.node != dev.kinotv.core.state.FocusGraph.TILE_EDIT_ACTIONS) ||
            top.id == RouteId.S06b
        val isConfirm = top.id == RouteId.S25b

        val actions = when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (key == RemoteKey.OK && event.repeatCount == 0 && !isSaver) {
                    onOkPressStateChanged?.invoke(true)
                }
                interpreter.onKeyDown(
                    key = key,
                    repeatCount = event.repeatCount,
                    token = token,
                    supportsLongPress = supportsLong,
                    isScreensaver = isSaver,
                    isConfirmButton = isConfirm
                )
            }
            KeyEvent.ACTION_UP -> {
                if (key == RemoteKey.OK) {
                    onOkKeyUp?.invoke()
                    onOkPressStateChanged?.invoke(false)
                }
                interpreter.onKeyUp(
                    key = key,
                    token = token,
                    isConfirmScreen = isConfirm
                )
            }
            else -> emptyList()
        }

        actions.forEach { action ->
            dispatch(action)
            if (stateProvider().top.id == RouteId.S25b && !isConfirm) {
                interpreter.markConfirmOpened()
            }
        }
        scheduleTimers()
        return true
    }

    fun cancelAll() {
        handler.removeCallbacks(repeatRunnable)
        handler.removeCallbacks(longPressRunnable)
        onOkPressStateChanged?.invoke(false)
        interpreter.onCancel()
    }

    private fun scheduleTimers() {
        handler.removeCallbacks(repeatRunnable)
        handler.removeCallbacks(longPressRunnable)
        interpreter.nextRepeatDelayMs()?.let { delay ->
            handler.postDelayed(repeatRunnable, delay)
        }
        interpreter.nextLongPressDelayMs()?.let { delay ->
            handler.postDelayed(longPressRunnable, delay)
        }
    }

    private fun mapKeyCode(keyCode: Int): RemoteKey = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> RemoteKey.DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteKey.DPAD_RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> RemoteKey.DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> RemoteKey.DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER -> RemoteKey.OK
        KeyEvent.KEYCODE_BACK -> RemoteKey.BACK
        KeyEvent.KEYCODE_MENU -> RemoteKey.MENU
        // System and media keys remain strictly unhandled
        else -> RemoteKey.PASSTHROUGH
    }
}
