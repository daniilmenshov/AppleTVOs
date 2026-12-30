package dev.kinotv.launcher

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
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
import kotlin.math.abs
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
}
