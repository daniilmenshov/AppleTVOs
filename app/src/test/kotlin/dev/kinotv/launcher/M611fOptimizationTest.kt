package dev.kinotv.launcher

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.widgets.HeroBackdropRenderer
import dev.kinotv.launcher.ui.widgets.HeroView
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1920dp-h1080dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611fOptimizationTest {

    private fun blurHorizontalRef(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val diameter = radius * 2 + 1
        for (y in 0 until h) for (x in 0 until w) {
            var a = 0; var r = 0; var g = 0; var b = 0
            for (offset in -radius..radius) {
                val color = src[y * w + (x + offset).coerceIn(0, w - 1)]
                a += (color ushr 24) and 0xFF; r += (color ushr 16) and 0xFF
                g += (color ushr 8) and 0xFF; b += color and 0xFF
            }
            dst[y * w + x] = ((a / diameter) shl 24) or ((r / diameter) shl 16) or
                ((g / diameter) shl 8) or (b / diameter)
        }
    }

    private fun blurVerticalRef(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val diameter = radius * 2 + 1
        for (y in 0 until h) for (x in 0 until w) {
            var a = 0; var r = 0; var g = 0; var b = 0
            for (offset in -radius..radius) {
                val color = src[(y + offset).coerceIn(0, h - 1) * w + x]
                a += (color ushr 24) and 0xFF; r += (color ushr 16) and 0xFF
                g += (color ushr 8) and 0xFF; b += color and 0xFF
            }
            dst[y * w + x] = ((a / diameter) shl 24) or ((r / diameter) shl 16) or
                ((g / diameter) shl 8) or (b / diameter)
        }
    }

    private fun randomArgb(w: Int, h: Int, seed: Long): IntArray {
        val rng = Random(seed)
        return IntArray(w * h) { rng.nextInt() }
    }

    @Test
    fun perf5_slidingWindowBlurIsBitExactAcrossEdgeSizesAndFullFrame() {
        val sizes = listOf(1 to 1, 7 to 5, 480 to 270)
        for ((w, h) in sizes) {
            val src = randomArgb(w, h, seed = (w * 1000 + h).toLong())
            val refPixels = src.copyOf()
            val refScratch = IntArray(src.size)
            val fastPixels = src.copyOf()
            val fastScratch = IntArray(src.size)

            repeat(HeroView.BLUR_PASSES) {
                blurHorizontalRef(refPixels, refScratch, w, h, HeroView.BLUR_RADIUS)
                blurVerticalRef(refScratch, refPixels, w, h, HeroView.BLUR_RADIUS)

                HeroView.blurHorizontalFast(fastPixels, fastScratch, w, h, HeroView.BLUR_RADIUS)
                HeroView.blurVerticalFast(fastScratch, fastPixels, w, h, HeroView.BLUR_RADIUS)
            }

            assertArrayEquals("Bit-exact ARGB mismatch for ${w}x$h", refPixels, fastPixels)
        }
    }

    @Test
    fun perf5_slidingWindowBlurBenchmarkAndScratchTrim() {
        val w = HeroView.BLUR_W
        val h = HeroView.BLUR_H
        val base = randomArgb(w, h, seed = 42L)
        val p1 = base.copyOf()
        val s1 = IntArray(base.size)
        val p2 = base.copyOf()
        val s2 = IntArray(base.size)

        // Warmup
        HeroView.blurHorizontalFast(p2, s2, w, h, HeroView.BLUR_RADIUS)
        HeroView.blurVerticalFast(s2, p2, w, h, HeroView.BLUR_RADIUS)

        val refStart = System.nanoTime()
        repeat(2) {
            System.arraycopy(base, 0, p1, 0, base.size)
            repeat(HeroView.BLUR_PASSES) {
                blurHorizontalRef(p1, s1, w, h, HeroView.BLUR_RADIUS)
                blurVerticalRef(s1, p1, w, h, HeroView.BLUR_RADIUS)
            }
        }
        val refMs = (System.nanoTime() - refStart) / 2.0 / 1_000_000.0

        val fastStart = System.nanoTime()
        repeat(10) {
            System.arraycopy(base, 0, p2, 0, base.size)
            repeat(HeroView.BLUR_PASSES) {
                HeroView.blurHorizontalFast(p2, s2, w, h, HeroView.BLUR_RADIUS)
                HeroView.blurVerticalFast(s2, p2, w, h, HeroView.BLUR_RADIUS)
            }
        }
        val fastMs = (System.nanoTime() - fastStart) / 10.0 / 1_000_000.0
        println("M611f PERF-5 blur 480x270 r=5 x2: ref=${"%.2f".format(refMs)}ms fast=${"%.2f".format(fastMs)}ms speedup=${"%.2f".format(refMs / fastMs)}x")
        assertTrue("Expected sliding-window blur to beat naive reference (ref=$refMs fast=$fastMs)", fastMs < refMs)

        // Verify bounded scratch is populated on blur and released on memory pressure.
        val ctx = RuntimeEnvironment.getApplication()
        val cache = ImageCache()
        val hero = HeroView(ctx, cache)
        val prevSync = MediaWorkPool.runSynchronously
        try {
            MediaWorkPool.runSynchronously = true
            hero.setBackdropBlurEnabled(true)
            hero.setWallpaper("builtin:ocean", reduceMotion = true, systemAnimatorScale = 0f, forceImmediate = true)
            assertTrue("Scratch buffer should be cached after blur", HeroView.hasBlurScratchForTest())
            assertNotNull("Blur tones should be cached in ImageCache", cache.getBlurTones("hero-blur:builtin:ocean"))

            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertFalse("Scratch buffer must be released on UI_HIDDEN", HeroView.hasBlurScratchForTest())

            hero.setWallpaper("builtin:dusk", reduceMotion = true, systemAnimatorScale = 0f, forceImmediate = true)
            assertTrue(HeroView.hasBlurScratchForTest())
            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertFalse("Scratch buffer must be released on RUNNING_CRITICAL", HeroView.hasBlurScratchForTest())
        } finally {
            MediaWorkPool.runSynchronously = prevSync
        }
    }

    @Test
    fun perf6_precomputedTonesMatchGetPixelWithin1e6() {
        val w = HeroView.BLUR_W
        val h = HeroView.BLUR_H
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            Color.argb(255, (x * 255) / w, (y * 255) / h, ((x + y) * 127) / (w + h))
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)

        val expected = SharedGlassBackdrop().apply { update(bmp, null, 1f) }.tonesSnapshotForTest()
        val fastTones = SharedGlassBackdrop.computeTonesFromPixels(pixels, w, h)
        val actual = SharedGlassBackdrop().apply { update(bmp, null, 1f, fastTones) }.tonesSnapshotForTest()

        assertEquals(SharedGlassBackdrop.TONES_SIZE, fastTones.size)
        for (i in expected.indices) {
            assertTrue("Tone mismatch at $i: ${expected[i]} vs ${actual[i]}", abs(expected[i] - actual[i]) < 1e-6f)
        }
    }

    private fun drawStudioBackdropRef(
        bmp: Bitmap,
        cx: Float,
        cy: Float,
        palette: Triple<Int, Int, Int>,
        scale: Float
    ): ShortArray {
        val bayer4x4 = floatArrayOf(
             0f / 16f - 0.5f,  8f / 16f - 0.5f,  2f / 16f - 0.5f, 10f / 16f - 0.5f,
            12f / 16f - 0.5f,  4f / 16f - 0.5f, 14f / 16f - 0.5f,  6f / 16f - 0.5f,
             3f / 16f - 0.5f, 11f / 16f - 0.5f,  1f / 16f - 0.5f,  9f / 16f - 0.5f,
            15f / 16f - 0.5f,  7f / 16f - 0.5f, 13f / 16f - 0.5f,  5f / 16f - 0.5f
        )
        val w = bmp.width
        val h = bmp.height
        val invRadius = 1f / (760f * scale).coerceAtLeast(1f)
        val c0r = Color.red(palette.first).toFloat()
        val c0g = Color.green(palette.first).toFloat()
        val c0b = Color.blue(palette.first).toFloat()
        val c1r = Color.red(palette.second).toFloat()
        val c1g = Color.green(palette.second).toFloat()
        val c1b = Color.blue(palette.second).toFloat()
        val c2r = Color.red(palette.third).toFloat()
        val c2g = Color.green(palette.third).toFloat()
        val c2b = Color.blue(palette.third).toFloat()
        val stepR = 255f / 31f
        val stepG = 255f / 63f
        val stepB = 255f / 31f
        val buf = ShortBuffer.allocate(w * h)
        val arr = buf.array()
        val invMid = 1f / 0.56f
        val invTail = 1f / 0.44f
        val anchorStart = h * 0.48f
        val invAnchorSpan = 1f / (h - anchorStart).coerceAtLeast(1f)
        var idx = 0
        for (y in 0 until h) {
            val dy = y - cy
            val dy2 = dy * dy
            val rowOff = (y and 3) shl 2
            val ay = ((y - anchorStart) * invAnchorSpan).coerceIn(0f, 1f)
            val anchorDim = 1f - 0.52f * (ay * ay * (3f - 2f * ay))
            for (x in 0 until w) {
                val dx = x - cx
                val t = (sqrt(dx * dx + dy2) * invRadius).coerceIn(0f, 1f)
                val r: Float; val g: Float; val b: Float
                if (t <= 0.56f) {
                    val u = t * invMid; val s = u * u * (3f - 2f * u)
                    r = c0r + (c1r - c0r) * s; g = c0g + (c1g - c0g) * s; b = c0b + (c1b - c0b) * s
                } else {
                    val u = (t - 0.56f) * invTail; val s = u * u * (3f - 2f * u)
                    r = c1r + (c2r - c1r) * s; g = c1g + (c2g - c1g) * s; b = c1b + (c2b - c1b) * s
                }
                val d = bayer4x4[rowOff + (x and 3)]
                val r5 = ((r * anchorDim + d * stepR) * (31f / 255f)).roundToInt().coerceIn(0, 31)
                val g6 = ((g * anchorDim + d * stepG) * (63f / 255f)).roundToInt().coerceIn(0, 63)
                val b5 = ((b * anchorDim + d * stepB) * (31f / 255f)).roundToInt().coerceIn(0, 31)
                arr[idx++] = ((r5 shl 11) or (g6 shl 5) or b5).toShort()
            }
        }
        buf.rewind()
        bmp.copyPixelsFromBuffer(buf)
        return arr
    }

    @Test
    fun perf4_studioBackdropLutMatchesReferenceBenchmarkAndTrims() {
        val w = HeroBackdropRenderer.HERO_W
        val h = HeroBackdropRenderer.HERO_H
        val palettes = listOf(
            "Settings" to Triple(0xFF282A30.toInt(), 0xFF16181C.toInt(), 0xFF0A0B0E.toInt()),
            "AirPlay" to Triple(0xFFC95B12.toInt(), 0xFF5E2408.toInt(), 0xFF120703.toInt()),
            "AppStore" to Triple(0xFF0C72E8.toInt(), 0xFF072B66.toInt(), 0xFF040D20.toInt())
        )
        val refBmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val lutBmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val lutBuf = ShortBuffer.allocate(w * h)

        for ((name, palette) in palettes) {
            val refArr = drawStudioBackdropRef(refBmp, 640f, 278f, palette, 1f)
            HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, palette, 1f)
            lutBuf.clear()
            lutBmp.copyPixelsToBuffer(lutBuf)
            val lutArr = lutBuf.array()

            var maxDiff = 0
            var totalDiff = 0L
            for (i in refArr.indices) {
                val p0 = refArr[i].toInt() and 0xFFFF
                val p1 = lutArr[i].toInt() and 0xFFFF
                val dr = abs(((p0 ushr 11) and 0x1F) - ((p1 ushr 11) and 0x1F))
                val dg = abs(((p0 ushr 5) and 0x3F) - ((p1 ushr 5) and 0x3F))
                val db = abs((p0 and 0x1F) - (p1 and 0x1F))
                val m = maxOf(dr, dg, db)
                if (m > maxDiff) maxDiff = m
                totalDiff += dr + dg + db
            }
            val meanDiff = totalDiff.toDouble() / (refArr.size * 3.0)
            println("M611f PERF-4 $name: maxDiff=$maxDiff meanDiff=${"%.5f".format(meanDiff)}")
            assertTrue("$name maxDiff=$maxDiff > 1", maxDiff <= 1)
            assertTrue("$name meanDiff=$meanDiff >= 0.05", meanDiff < 0.05)
        }

        // 5-iteration benchmark on 1280x720
        val airplay = palettes[1].second
        // Warmup
        HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, airplay, 1f)

        val refStart = System.nanoTime()
        repeat(5) {
            drawStudioBackdropRef(refBmp, 640f, 278f, airplay, 1f)
        }
        val refMs = (System.nanoTime() - refStart) / 5.0 / 1_000_000.0

        val fastStart = System.nanoTime()
        repeat(5) {
            HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, airplay, 1f)
        }
        val fastMs = (System.nanoTime() - fastStart) / 5.0 / 1_000_000.0
        println("M611f PERF-4 studio 1280x720: ref=${"%.2f".format(refMs)}ms lut=${"%.2f".format(fastMs)}ms speedup=${"%.2f".format(refMs / fastMs)}x")

        assertTrue("Expected LUT scratch pool to be populated", HeroBackdropRenderer.hasScratchForTest())
        val cache = ImageCache()
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertFalse("Expected LUT scratch pool to be cleared on UI_HIDDEN", HeroBackdropRenderer.hasScratchForTest())

        HeroBackdropRenderer.drawStudioBackdropForTest(lutBmp, 640f, 278f, airplay, 1f)
        assertTrue(HeroBackdropRenderer.hasScratchForTest())
        cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertFalse("Expected LUT scratch pool to be cleared on RUNNING_CRITICAL", HeroBackdropRenderer.hasScratchForTest())
    }
}
