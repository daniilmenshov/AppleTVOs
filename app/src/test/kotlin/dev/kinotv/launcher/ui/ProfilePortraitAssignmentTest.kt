package dev.kinotv.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProfilePortraitAssignmentTest {
    @Test
    fun portraitAndPastelPaletteFollowIdsAcrossProfileOrder() {
        // "a" and "g" have the same raw hash slot; assignment resolves the collision by ID order.
        val ids = listOf("p3", "g", "p1", "a", "p0", "p2")
        val forward = ids.associateWith { Theme.avatarVariant(it, ids) }
        val reversed = ids.reversed().associateWith { Theme.avatarVariant(it, ids.reversed()) }

        assertEquals(forward, reversed)
        assertEquals("six profiles receive six portraits", 6, forward.values.toSet().size)
        assertNotEquals(forward["a"], forward["g"])
        assertEquals(6, ids.map { Theme.avatarPalette(it, ids).top }.toSet().size)
        assertTrue("portrait variants stay in the local catalog", forward.values.all { it in 0..5 })
    }
}
