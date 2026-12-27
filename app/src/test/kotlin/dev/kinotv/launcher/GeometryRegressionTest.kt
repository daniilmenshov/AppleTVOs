package dev.kinotv.launcher

import dev.kinotv.core.model.JsonCodec
import dev.kinotv.core.state.StageMath
import dev.kinotv.core.state.VirtualRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class GeometryRegressionTest {

    @Suppress("UNCHECKED_CAST")
    private fun loadScreens(): List<Map<String, Any?>> {
        val raw = javaClass.classLoader!!.getResource("fixtures/screens.json")!!.readText(Charsets.UTF_8)
        val root = JsonCodec.parse(raw) as Map<String, Any?>
        return root["screens"] as List<Map<String, Any?>>
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun s02CentersAndSizesMatchSpecAndScaleAcrossThreeResolutions() {
        val s02 = loadScreens().first { it["id"] == "S02" }
        val nodes = s02["nodes"] as List<Map<String, Any?>>
        val expectedCenters = listOf(215, 513, 811, 1109, 1407, 1705)

        for (i in 0..5) {
            val node = nodes.first { it["id"] == "pin$i" }
            val r = (node["rect"] as List<Number>).map { it.toInt() }
            val center = r[0] + r[2] / 2
            assertEquals("Center mismatch for pin$i", expectedCenters[i], center)
            if (i == 0) {
                assertEquals(306, r[2])
                assertEquals(184, r[3])
            } else {
                assertEquals(250, r[2])
                assertEquals(150, r[3])
            }
        }

        val resolutions = listOf(1280 to 720, 1920 to 1080, 3840 to 2160)
        for ((w, h) in resolutions) {
            for (overscan in listOf(0, 3, 5)) {
                val tf = StageMath.computeTransform(0, 0, w, h, overscan)
                for (node in nodes) {
                    val rectList = (node["rect"] as List<Number>).map { it.toInt() }
                    val vr = VirtualRect(rectList[0], rectList[1], rectList[2], rectList[3])
                    val px = StageMath.project(vr, tf)
                    assertTrue("Width must be > 0 for ${node["id"]} @ ${w}x$h p=$overscan", px.width > 0)
                    assertTrue("Height must be > 0 for ${node["id"]} @ ${w}x$h p=$overscan", px.height > 0)
                    if (overscan == 0) {
                        val expectedW = (vr.w * tf.scale).roundToInt()
                        val expectedH = (vr.h * tf.scale).roundToInt()
                        assertTrue("Edge rounding tolerance <= 1px", abs(px.width - expectedW) <= 1)
                        assertTrue("Edge rounding tolerance <= 1px", abs(px.height - expectedH) <= 1)
                    }
                }
            }
        }
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun s04SixColumnMatchesDockAxesAndFiveColumnLargeTextFitsCanvas() {
        for (i in 0 until 18) {
            val actualCell = StageMath.libraryTileRect(i, firstRow = 0, largeText = false)
            assertEquals("cell$i x", 90 + 298 * (i % 6), actualCell.x)
            assertEquals("cell$i y", 280 + 255 * (i / 6), actualCell.y)
            assertEquals("cell$i w", 250, actualCell.w)
            assertEquals("cell$i h", 150, actualCell.h)

            val actualLabel = StageMath.libraryLabelRect(i, firstRow = 0, largeText = false)
            assertEquals("label$i x", actualCell.x - 14, actualLabel.x)
            assertEquals("label$i y", actualCell.y + 171, actualLabel.y)
            assertEquals("label$i w", 278, actualLabel.w)
            assertEquals("label$i h", 44, actualLabel.h)
        }

        // Keep the 125% accessibility layout on five columns while moving its grid below the dock.
        for (i in 0 until 15) {
            val tile = StageMath.libraryTileRect(i, firstRow = 0, largeText = true)
            val label = StageMath.libraryLabelRect(i, firstRow = 0, largeText = true)
            assertEquals(96 + 350 * (i % 5), tile.x)
            assertEquals(280 + 272 * (i / 5), tile.y)
            assertEquals(328, tile.w)
            assertEquals(174, tile.h)
            assertEquals(430, label.w)
            assertEquals(62, label.h)
            assertTrue(tile.x >= 0 && tile.x + tile.w <= 1920)
            assertTrue(label.x >= 0 && label.x + label.w <= 1920)
            assertTrue(label.y + label.h <= 1080)
        }
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun s08KeyboardGridAndResultsMatchSpecCoordinates() {
        val s08 = loadScreens().first { it["id"] == "S08" }
        val nodes = s08["nodes"] as List<Map<String, Any?>>
        for (i in 0 until 45) {
            val r = (nodes.first { it["id"] == "key$i" }["rect"] as List<Number>).map { it.toInt() }
            assertEquals(96 + 95 * (i % 9), r[0])
            assertEquals(339 + 94 * (i / 9), r[1])
            assertEquals(84, r[2])
            assertEquals(82, r[3])
        }
        for (i in 0 until 4) {
            val r = (nodes.first { it["id"] == "func$i" }["rect"] as List<Number>).map { it.toInt() }
            assertEquals(96 + 214 * i, r[0])
            assertEquals(824, r[1])
            assertEquals(202, r[2])
            assertEquals(86, r[3])
        }
        for (i in 0 until 7) {
            val r = (nodes.first { it["id"] == "result$i" }["rect"] as List<Number>).map { it.toInt() }
            assertEquals(1030, r[0])
            assertEquals(334 + 91 * i, r[1])
            assertEquals(794, r[2])
            assertEquals(77, r[3])
        }
    }
}
