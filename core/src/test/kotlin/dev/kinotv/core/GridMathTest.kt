package dev.kinotv.core

import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.GridMath
import dev.kinotv.core.state.PerfStats
import dev.kinotv.core.state.StageMath
import dev.kinotv.core.state.VirtualRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GridMathTest {

    @Test
    fun t06_sevenItemsColumn5DownUp() {
        // 6 columns, 7 items -> row 0: [0..5], row 1: [6]
        val down = GridMath.move(index = 5, preferredCol = 5, count = 7, columns = 6, dir = Direction.DOWN)
        assertEquals(6, down.index)
        assertEquals(5, down.preferredCol) // Short row must not overwrite preferredCol

        val up = GridMath.move(index = down.index, preferredCol = down.preferredCol, count = 7, columns = 6, dir = Direction.UP)
        assertEquals(5, up.index)
        assertEquals(5, up.preferredCol)
    }

    @Test
    fun t07_fiveColumnsElevenItemsNineDownUp() {
        // 5 columns, 11 items -> row 0: [0..4], row 1: [5..9], row 2: [10]
        val down = GridMath.move(index = 9, preferredCol = 4, count = 11, columns = 5, dir = Direction.DOWN)
        assertEquals(10, down.index)
        assertEquals(4, down.preferredCol)

        val up = GridMath.move(index = down.index, preferredCol = down.preferredCol, count = 11, columns = 5, dir = Direction.UP)
        assertEquals(9, up.index)
        assertEquals(4, up.preferredCol)
    }

    @Test
    fun t08_sixtyOneItemsTraverseDownAndBack() {
        val count = 61
        val cols = 6
        var idx = 0
        var pref = 0
        val visited = mutableSetOf(idx)
        for (step in 0 until 20) {
            val res = GridMath.move(idx, pref, count, cols, Direction.DOWN)
            idx = res.index
            pref = res.preferredCol
            visited.add(idx)
        }
        assertEquals(60, idx) // Last row has only item 60
        for (step in 0 until 20) {
            val res = GridMath.move(idx, pref, count, cols, Direction.UP)
            idx = res.index
            pref = res.preferredCol
            visited.add(idx)
        }
        assertEquals(0, idx)
        assertEquals(11, visited.size) // Rows 0..10 inclusive

        // Edge cases: 0, 1, 5, 6, 7 items never throw or go out of bounds
        for (n in listOf(0, 1, 5, 6, 7)) {
            val r = GridMath.move(0, 0, n, cols, Direction.RIGHT)
            if (n == 0) assertEquals(0, r.index) else assertTrue(r.index in 0 until n)
        }
    }

    @Test
    fun noWrapAroundAtEdges() {
        assertEquals(0, GridMath.move(0, 0, 6, 6, Direction.LEFT).index)
        assertEquals(5, GridMath.move(5, 5, 6, 6, Direction.RIGHT).index)
        assertEquals(0, GridMath.move(0, 0, 6, 6, Direction.UP).index)
        assertEquals(5, GridMath.move(5, 5, 6, 6, Direction.DOWN).index)
    }

    @Test
    fun stageMathResolutionsAndOverscan() {
        // 1920x1080 exact 1:1
        val t1080 = StageMath.computeTransform(0, 0, 1920, 1080, overscanPercent = 0)
        val p1080 = StageMath.project(VirtualRect(388, 824, 250, 150), t1080)
        assertEquals(388, p1080.left)
        assertEquals(824, p1080.top)
        assertEquals(250, p1080.width)
        assertEquals(150, p1080.height)

        // 1280x720 scale 2/3 -> 250x150 becomes 166..167 x 100
        val t720 = StageMath.computeTransform(0, 0, 1280, 720, overscanPercent = 0)
        val p720 = StageMath.project(VirtualRect(388, 824, 250, 150), t720)
        assertTrue(p720.width in 166..167)
        assertEquals(100, p720.height)

        // 3840x2160 scale 2 -> exact double
        val t4k = StageMath.computeTransform(0, 0, 3840, 2160, overscanPercent = 0)
        val p4k = StageMath.project(VirtualRect(388, 824, 250, 150), t4k)
        assertEquals(776, p4k.left)
        assertEquals(1648, p4k.top)
        assertEquals(500, p4k.width)
        assertEquals(300, p4k.height)

        // Overscan 5% shrinks scale by 0.90 and centers
        val tOv5 = StageMath.computeTransform(0, 0, 1920, 1080, overscanPercent = 5)
        assertEquals(0.90, tOv5.scale, 1e-6)
        assertEquals(96.0, tOv5.offsetX, 1e-6)
        assertEquals(54.0, tOv5.offsetY, 1e-6)

        // Non-16:9 fitCenter keeps uniform scale without distortion
        val tUltra = StageMath.computeTransform(0, 0, 2560, 1080, overscanPercent = 0)
        assertEquals(1.0, tUltra.scale, 1e-6)
        assertEquals(320.0, tUltra.offsetX, 1e-6)
        assertEquals(0.0, tUltra.offsetY, 1e-6)
    }

    @Test
    fun t32_perfStatsMedianAndP95() {
        val sample = (1..20).map { it.toDouble() }
        assertEquals(10.5, PerfStats.median(sample), 1e-9)
        assertEquals(19.0, PerfStats.p95(sample), 1e-9)
    }
}
