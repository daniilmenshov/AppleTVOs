package dev.kinotv.core.state

import dev.kinotv.core.ports.Clock

enum class RemoteKey {
    DPAD_LEFT,
    DPAD_RIGHT,
    DPAD_UP,
    DPAD_DOWN,
    OK,
    BACK,
    MENU,
    PASSTHROUGH
}

/**
 * Pure key state machine enforcing SPEC §4.1:
 * - Direction repeat: immediate on first DOWN, ignore OS auto-repeat, single timer at 360ms then 105ms.
 * - OK press: <550ms on UP -> 1 Select; >=550ms when context menu exists -> 1 LongSelect and swallow UP.
 * - S19 wake absorption: first key press waking screensaver is swallowed through UP.
 * - S25b held-OK guard: OK pressed before confirmation opened cannot confirm it on UP.
 * - onPause / CANCEL / focus loss clears all pending presses without emitting Select or Launch.
 */
class KeyInterpreter(private val clock: Clock) {
    private var activeDir: Direction? = null
    private var dirNextRepeatMs: Long = 0L

    private var okDown: Boolean = false
    private var okDownTimeMs: Long = 0L
    private var okToken: String? = null
    private var okSupportsLongPress: Boolean = false
    private var okLongFired: Boolean = false
    private var okSwallowUp: Boolean = false

    private var swallowWakeRelease: Boolean = false

    fun onKeyDown(
        key: RemoteKey,
        repeatCount: Int,
        token: String,
        supportsLongPress: Boolean,
        isScreensaver: Boolean,
        isConfirmButton: Boolean = false
    ): List<Action> {
        val now = clock.elapsedMs()
        if (isScreensaver && key != RemoteKey.PASSTHROUGH) {
            if (repeatCount == 0) {
                swallowWakeRelease = true
                return listOf(Action.Wake)
            }
            return emptyList()
        }
        if (swallowWakeRelease && key != RemoteKey.PASSTHROUGH) {
            return emptyList()
        }

        return when (key) {
            RemoteKey.DPAD_LEFT, RemoteKey.DPAD_RIGHT, RemoteKey.DPAD_UP, RemoteKey.DPAD_DOWN -> {
                val dir = key.toDirection()
                if (repeatCount > 0) {
                    // Ignore hardware auto-repeat; rely on single internal source (pollRepeat)
                    emptyList()
                } else {
                    activeDir = dir
                    dirNextRepeatMs = now + REPEAT_INITIAL_MS
                    listOf(Action.Move(dir))
                }
            }
            RemoteKey.OK -> {
                if (repeatCount > 0) {
                    return pollLongPress()
                }
                if (okDown) return emptyList()
                okDown = true
                okDownTimeMs = now
                okToken = token
                okSupportsLongPress = supportsLongPress && !isConfirmButton
                okLongFired = false
                okSwallowUp = false
                emptyList()
            }
            RemoteKey.BACK -> {
                if (repeatCount == 0) listOf(Action.Back) else emptyList()
            }
            RemoteKey.MENU -> {
                if (repeatCount == 0) listOf(Action.Menu) else emptyList()
            }
            RemoteKey.PASSTHROUGH -> emptyList()
        }
    }

    fun onKeyUp(
        key: RemoteKey,
        token: String,
        isConfirmScreen: Boolean = false
    ): List<Action> {
        val now = clock.elapsedMs()
        if (swallowWakeRelease && key != RemoteKey.PASSTHROUGH) {
            swallowWakeRelease = false
            clearOk()
            activeDir = null
            return emptyList()
        }

        return when (key) {
            RemoteKey.DPAD_LEFT, RemoteKey.DPAD_RIGHT, RemoteKey.DPAD_UP, RemoteKey.DPAD_DOWN -> {
                if (activeDir == key.toDirection()) {
                    activeDir = null
                    dirNextRepeatMs = 0L
                }
                emptyList()
            }
            RemoteKey.OK -> {
                if (!okDown) return emptyList()
                val elapsed = now - okDownTimeMs
                val sameTarget = okToken == token
                val alreadyLongFired = okLongFired
                val swallow = okSwallowUp
                val supportsLong = okSupportsLongPress
                clearOk()

                if (alreadyLongFired || swallow) {
                    emptyList()
                } else if (isConfirmScreen && !sameTarget) {
                    // Reject UP from an OK pressed before S25b opened (SPEC S25b acceptance / T04)
                    emptyList()
                } else if (elapsed >= HOLD_MS && supportsLong) {
                    listOf(Action.LongSelect)
                } else if (sameTarget) {
                    listOf(Action.Select)
                } else {
                    emptyList()
                }
            }
            else -> emptyList()
        }
    }

    /**
     * Called by a single UI timer tick to emit LongSelect at exactly 550ms without waiting for UP.
     */
    fun pollLongPress(): List<Action> {
        if (!okDown || okLongFired || !okSupportsLongPress) return emptyList()
        val now = clock.elapsedMs()
        if (now - okDownTimeMs >= HOLD_MS) {
            okLongFired = true
            okSwallowUp = true
            return listOf(Action.LongSelect)
        }
        return emptyList()
    }

    /**
     * Called by a single UI timer tick to emit directional auto-repeat after 360ms, then every 105ms.
     */
    fun pollRepeat(): List<Action> {
        val dir = activeDir ?: return emptyList()
        val now = clock.elapsedMs()
        if (now >= dirNextRepeatMs) {
            dirNextRepeatMs = now + REPEAT_INTERVAL_MS
            return listOf(Action.Move(dir))
        }
        return emptyList()
    }

    fun nextRepeatDelayMs(): Long? {
        if (activeDir == null) return null
        return (dirNextRepeatMs - clock.elapsedMs()).coerceAtLeast(0L)
    }

    fun nextLongPressDelayMs(): Long? {
        if (!okDown || okLongFired || !okSupportsLongPress) return null
        return (okDownTimeMs + HOLD_MS - clock.elapsedMs()).coerceAtLeast(0L)
    }

    fun onCancel() {
        activeDir = null
        dirNextRepeatMs = 0L
        clearOk()
        swallowWakeRelease = false
    }

    /**
     * When S25b confirmation opens while OK is still held, swallow its release.
     */
    fun markConfirmOpened() {
        if (okDown) {
            okSwallowUp = true
        }
    }

    private fun clearOk() {
        okDown = false
        okDownTimeMs = 0L
        okToken = null
        okSupportsLongPress = false
        okLongFired = false
        okSwallowUp = false
    }

    private fun RemoteKey.toDirection(): Direction = when (this) {
        RemoteKey.DPAD_LEFT -> Direction.LEFT
        RemoteKey.DPAD_RIGHT -> Direction.RIGHT
        RemoteKey.DPAD_UP -> Direction.UP
        RemoteKey.DPAD_DOWN -> Direction.DOWN
        else -> error("Not a directional key: $this")
    }

    companion object {
        const val HOLD_MS = 550L
        const val REPEAT_INITIAL_MS = 360L
        const val REPEAT_INTERVAL_MS = 105L
    }
}
