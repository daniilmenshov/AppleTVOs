package dev.kinotv.core

import dev.kinotv.core.ports.Clock
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.KeyInterpreter
import dev.kinotv.core.state.RemoteKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldTest {
    private var nowMs = 0L
    private val clock = Clock { nowMs }

    @Test
    fun t03_releaseOkAt549MsEmitsSingleSelect() {
        val ki = KeyInterpreter(clock)
        nowMs = 1000L
        assertTrue(ki.onKeyDown(RemoteKey.OK, 0, "pin0", supportsLongPress = true, isScreensaver = false).isEmpty())

        nowMs = 1549L
        assertTrue(ki.pollLongPress().isEmpty())
        val up = ki.onKeyUp(RemoteKey.OK, "pin0")
        assertEquals(listOf(Action.Select), up)
    }

    @Test
    fun t04_holdOk550MsEmitsSingleLongSelectAndSwallowsUp() {
        val ki = KeyInterpreter(clock)
        nowMs = 1000L
        ki.onKeyDown(RemoteKey.OK, 0, "pin0", supportsLongPress = true, isScreensaver = false)

        nowMs = 1550L
        assertEquals(listOf(Action.LongSelect), ki.pollLongPress())

        // UP after long-press must emit nothing
        nowMs = 1650L
        assertTrue(ki.onKeyUp(RemoteKey.OK, "pin0").isEmpty())
    }

    @Test
    fun t05_pauseBeforeUpCancelsPendingLaunch() {
        val ki = KeyInterpreter(clock)
        nowMs = 1000L
        ki.onKeyDown(RemoteKey.OK, 0, "pin0", supportsLongPress = true, isScreensaver = false)

        // Simulate onPause / ACTION_CANCEL
        ki.onCancel()
        nowMs = 1200L
        assertTrue(ki.onKeyUp(RemoteKey.OK, "pin0").isEmpty())
    }

    @Test
    fun directionRepeatUsesSingleSource360Then105Ms() {
        val ki = KeyInterpreter(clock)
        nowMs = 0L
        assertEquals(listOf(Action.Move(Direction.RIGHT)), ki.onKeyDown(RemoteKey.DPAD_RIGHT, 0, "pin0", false, false))
        // Hardware auto-repeat must be ignored
        nowMs = 200L
        assertTrue(ki.onKeyDown(RemoteKey.DPAD_RIGHT, 1, "pin0", false, false).isEmpty())
        assertTrue(ki.pollRepeat().isEmpty())

        nowMs = 360L
        assertEquals(listOf(Action.Move(Direction.RIGHT)), ki.pollRepeat())

        nowMs = 464L
        assertTrue(ki.pollRepeat().isEmpty())

        nowMs = 465L
        assertEquals(listOf(Action.Move(Direction.RIGHT)), ki.pollRepeat())

        ki.onKeyUp(RemoteKey.DPAD_RIGHT, "pin0")
        nowMs = 1000L
        assertTrue(ki.pollRepeat().isEmpty())
    }

    @Test
    fun wakeFromScreensaverSwallowsRelease() {
        val ki = KeyInterpreter(clock)
        nowMs = 100L
        val down = ki.onKeyDown(RemoteKey.OK, 0, "wake", supportsLongPress = false, isScreensaver = true)
        assertEquals(listOf(Action.Wake), down)
        val up = ki.onKeyUp(RemoteKey.OK, "pin0")
        assertTrue(up.isEmpty())
    }

    @Test
    fun heldOkFromParentCannotConfirmS25b() {
        val ki = KeyInterpreter(clock)
        nowMs = 100L
        ki.onKeyDown(RemoteKey.OK, 0, "row1", supportsLongPress = false, isScreensaver = false)
        ki.markConfirmOpened()
        nowMs = 250L
        assertTrue(ki.onKeyUp(RemoteKey.OK, "apply", isConfirmScreen = true).isEmpty())
    }
}
