package dev.kinotv.launcher

import dev.kinotv.launcher.ui.SpringValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M65MotionTest {
    @Test
    fun frameRatesAndPauseAgreeAtSameElapsedTime() {
        val states = listOf(50, 60).map { hz ->
            val spring = SpringValue(0f)
            spring.retarget(1f, 32f, .82f)
            repeat(hz / 10) { spring.advance(1f / hz) }
            spring
        }
        val paused = SpringValue(0f)
        paused.retarget(1f, 32f, .82f)
        paused.advance(.1f)
        for (s in states) {
            assertEquals(paused.position, s.position, .00001f)
            assertEquals(paused.velocity, s.velocity, .0001f)
            assertTrue(s.position in .86f..1.02f)
            repeat(30) {
                s.advance(1f / 60)
                assertTrue(s.position <= 1.02f)
            }
            assertFalse(s.advance(1f / 60))
            assertEquals(1f, s.position, 0f)
        }
    }

    @Test
    fun reverseDuringMotionKeepsPositionAndVelocity() {
        val spring = SpringValue(250f)
        spring.retarget(306f, 32f, .82f)
        spring.advance(.05f)
        val oldPosition = spring.position
        val oldVelocity = spring.velocity
        spring.retarget(250f, 40f, 1f)
        assertEquals(oldPosition, spring.position, 0f)
        assertEquals(oldVelocity, spring.velocity, 0f)
        repeat(30) { spring.advance(1f / 60) }
        assertEquals(250f, spring.position, .001f)
        assertFalse(spring.advance(.016f))
    }
}
