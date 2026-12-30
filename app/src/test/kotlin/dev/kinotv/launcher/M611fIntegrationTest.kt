package dev.kinotv.launcher

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.widgets.FolderPreview
import dev.kinotv.launcher.ui.widgets.HeroView
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.ui.widgets.bindBuiltInArtwork
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M611fIntegrationTest {
    @Test fun blurTonesStayWithTheirBitmapAcrossManyEntriesAndTrim() {
        val cache = ImageCache()
        val hero = HeroView(RuntimeEnvironment.getApplication(), cache)
        val previous = MediaWorkPool.runSynchronously
        try {
            MediaWorkPool.runSynchronously = true
            hero.setBackdropBlurEnabled(true)
            hero.setWallpaper("builtin:ocean", reduceMotion = true, systemAnimatorScale = 0f, forceImmediate = true)
            val original = cache.getBlur("hero-blur:builtin:ocean")
            assertNotNull(original)
            repeat(12) { index ->
                val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                cache.putBlur("extra:$index", bitmap, FloatArray(24 * 14) { index.toFloat() })
            }
            assertSame(original!!.bitmap, cache.getBlur("hero-blur:builtin:ocean")?.bitmap)
            assertNotNull(cache.getBlurTones("hero-blur:builtin:ocean"))
            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNotNull("A retained bitmap must retain its luminance map", cache.getBlur("hero-blur:builtin:ocean"))
            hero.setWallpaper("builtin:dusk", reduceMotion = true, systemAnimatorScale = 0f, forceImmediate = true)
            hero.setWallpaper("builtin:ocean", reduceMotion = true, systemAnimatorScale = 0f, forceImmediate = true)
            assertEquals("HeroView must never perform fallback pixel sampling", 0, hero.glass.fallbackSampleCount)
        } finally { MediaWorkPool.runSynchronously = previous }
    }

    @Test fun duplicateRequestsShareDecodeAndTrimDoesNotRepopulateCache() {
        val cache = ImageCache()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        val delivered = mutableListOf<Bitmap?>()
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.RGB_565)
        val previous = MediaWorkPool.runSynchronously
        MediaWorkPool.runSynchronously = false
        try {
            val decode = { decodes.incrementAndGet(); entered.countDown(); release.await(5, TimeUnit.SECONDS); bitmap }
            assertNull(cache.requestBuiltInTile(700, decode) { delivered.add(it) })
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertNull(cache.requestBuiltInTile(700, decode) { delivered.add(it) })
            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            release.countDown()
            assertTrue(ImageCache.awaitBuiltInTiles(5000))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, decodes.get())
            assertEquals(listOf(bitmap, bitmap), delivered)
            assertNull("A pre-trim task must not refill the cache", cache.getBuiltInTile(700))
            assertFalse(bitmap.isRecycled)
        } finally { release.countDown(); MediaWorkPool.runSynchronously = previous }
    }

    @Test fun asyncRasterNeverAppliesToReusedTileAndFolderPreviewUpdates() {
        val context = RuntimeEnvironment.getApplication()
        val cache = ImageCache()
        val loader = AppIconLoader(context, cache, queryPackageManager = false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val previous = MediaWorkPool.runSynchronously
        MediaWorkPool.runSynchronously = false
        try {
            cache.requestBuiltInTile(-1, {
                entered.countDown(); release.await(5, TimeUnit.SECONDS)
                Bitmap.createBitmap(2, 2, Bitmap.Config.RGB_565)
            }) { }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val tile = TileView(context)
            tile.iconBindTag = 10
            tile.bindBuiltInArtwork(loader, "netflix")
            assertNull("Raster cache miss must return without decoding on UI", tile.iconDrawable)
            tile.iconBindTag = 11
            tile.bindBuiltInArtwork(loader, "youtube")
            tile.artworkColor = 0xFF123456.toInt()
            val changes = AtomicInteger()
            val item = Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix")
            val preview = FolderPreview(listOf(item), loader, { true }) { changes.incrementAndGet() }
            var staleValid = true
            val staleChanges = AtomicInteger()
            val stalePreview = FolderPreview(listOf(item), loader, { staleValid }) { staleChanges.incrementAndGet() }
            staleValid = false
            release.countDown()
            assertTrue(ImageCache.awaitBuiltInTiles(10000))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val displayed = tile.iconDrawable as? BitmapDrawable
            assertNotNull(displayed)
            assertSame(cache.getBuiltInTile(R.drawable.ic_tile_stream), displayed!!.bitmap)
            assertEquals(0xFF123456.toInt(), tile.artworkColor)
            assertNotSame(cache.getBuiltInTile(R.drawable.ic_tile_video), displayed.bitmap)
            assertEquals("Folder preview should invalidate when its artwork arrives", 1, changes.get())
            fun firstSymbolIcon(folder: FolderPreview): Any? {
                val symbols = FolderPreview::class.java.getDeclaredField("symbols").apply { isAccessible = true }.get(folder) as List<*>
                val symbol = symbols.first()!!
                return symbol.javaClass.getDeclaredField("icon").apply { isAccessible = true }.get(symbol)
            }
            assertNotNull("The loaded icon must be retained by the active preview", firstSymbolIcon(preview))
            assertNull("A stale preview must not receive the old icon", firstSymbolIcon(stalePreview))
            assertEquals(0, staleChanges.get())
        } finally { release.countDown(); MediaWorkPool.runSynchronously = previous }
    }
}
