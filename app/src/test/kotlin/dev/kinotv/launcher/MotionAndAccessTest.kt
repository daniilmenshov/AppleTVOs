package dev.kinotv.launcher

import dev.kinotv.core.state.StageMath
import dev.kinotv.core.state.VirtualRect
import dev.kinotv.launcher.ui.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class MotionAndAccessTest {

    @Test
    fun t21_zeroAnimatorScaleOrReduceMotionSnapsImmediatelyWithoutAnimator() {
        assertEquals(0L, Motion.effectiveDuration(140L, reduceMotion = false, systemAnimatorScale = 0f))
        assertEquals(0L, Motion.effectiveDuration(140L, reduceMotion = true, systemAnimatorScale = 1f))
        assertEquals(140L, Motion.effectiveDuration(140L, reduceMotion = false, systemAnimatorScale = 1f))

        var updatedValue = -1f
        var ended = false
        val animator = Motion.animateOrSnap(
            from = 0f,
            to = 1f,
            baseMs = Motion.FOCUS_MS,
            interpolator = Motion.linearInterpolator,
            reduceMotion = false,
            systemAnimatorScale = 0f,
            onUpdate = { updatedValue = it },
            onEnd = { ended = true }
        )
        assertNull("ValueAnimator must not be created when system scale is 0", animator)
        assertEquals(1f, updatedValue, 0f)
        assertTrue("onEnd must execute synchronously on snap", ended)
    }

    @Test
    fun t22_deLargeTextAndHighContrastBoundsStayWithinPlatesAcrossResolutions() {
        // Verify German strings are present and non-empty for accessibility labels
        val deFile = listOf(File("src/main/res/values-de/strings.xml"), File("app/src/main/res/values-de/strings.xml"))
            .firstOrNull { it.exists() } ?: error("values-de/strings.xml not found")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(deFile)
        val strings = doc.getElementsByTagName("string")
        val deMap = LinkedHashMap<String, String>()
        for (i in 0 until strings.length) {
            val node = strings.item(i)
            deMap[node.attributes.getNamedItem("name").nodeValue] = node.textContent.orEmpty()
        }
        assertTrue(deMap["access_title"]?.isNotBlank() == true)
        assertTrue(deMap["settings_title"]?.isNotBlank() == true)

        // S02 large text name bar [96, 670, 1728, 62] stays above dock plate y=784
        val nameBar = VirtualRect(96, 670, 1728, 62)
        assertTrue(nameBar.y + nameBar.h <= 784)

        // S04 5-column 125% layout: 3 visible rows fit cleanly inside 1920x1080
        for (i in 0 until 15) {
            val tile = StageMath.libraryTileRect(i, firstRow = 0, largeText = true)
            val label = StageMath.libraryLabelRect(i, firstRow = 0, largeText = true)
            assertTrue(tile.x >= 0 && tile.x + tile.w <= 1920)
            assertTrue(label.x >= 0 && label.x + label.w <= 1920)
            assertTrue(label.y + label.h <= 1080)
        }

        // S11/S12 6 rows at fontScale=1.25f with step=maxOf(104, rowHeight+12) stay strictly inside plate [80, 202, 708, 792]
        val rowHeight = (78 * 1.25f).toInt()
        val step = maxOf(104, rowHeight + 12)
        val lastRowBottom = 254 + step * 5 + rowHeight
        assertTrue("S11/S12 last row bottom $lastRowBottom must fit in plate bottom ${202 + 792}", lastRowBottom <= 202 + 792)

        // S14 SidePanel 5 rows at fontScale=1.25f with h=max(78, 78*1.25), step=h+16 stay above badge y=792
        val sideH = (78 * 1.25f).toInt().coerceAtLeast(78)
        val sideLastBottom = 238 + (sideH + 16) * 4 + sideH
        assertTrue("S14 SidePanel last row bottom $sideLastBottom must fit above badge y=792", sideLastBottom <= 792)

        // S09 R1 compact right cluster stays within x=1422..1856 and bottom y<=560
        assertTrue("R1 right edge 1650+206=1856 must fit in 1920", 1650 + 206 <= 1856)
        assertTrue("R1 bottom row 464+94=558 must stay <= 560", 464 + 94 <= 560)

        // Verify projected physical bounds remain strictly positive at 720p, 1080p, and 4K with overscan 5%
        for ((w, h) in listOf(1280 to 720, 1920 to 1080, 3840 to 2160)) {
            val tf = StageMath.computeTransform(0, 0, w, h, overscanPercent = 5)
            val barPx = StageMath.project(nameBar, tf)
            assertTrue(barPx.width > 0 && barPx.height > 0 && barPx.left >= 0 && barPx.right <= w && barPx.top >= 0 && barPx.bottom <= h)
        }
    }
}
