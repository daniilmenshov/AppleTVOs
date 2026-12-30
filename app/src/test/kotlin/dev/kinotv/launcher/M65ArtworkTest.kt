package dev.kinotv.launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.ui.widgets.SharedGlassBackdrop
import dev.kinotv.launcher.ui.widgets.TileView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ru-rRU-w1920dp-h1080dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class M65ArtworkTest {
    @Test
    fun packageAndAliasResolveBeforeBanner() {
        val ctx = RuntimeEnvironment.getApplication()
        for (enabled in listOf(false, true)) {
            val loader = AppIconLoader(ctx, ImageCache(), queryPackageManager = enabled)
            val identities = mapOf(
                "com.netflix.ninja" to "netflix",
                "com.amazon.firetv.youtube" to "youtube",
                "com.amazon.cloud9" to "silk",
                "com.amazon.venezia" to "store",
                "com.amazon.avod" to "primevideo",
                "com.spotify.tv.android" to "spotify",
                "org.videolan.vlc" to "vlc",
                "com.google.android.apps.youtube.music" to "music",
                "app.airshow.tv" to "local:receiver",
                "local:settings" to "local:settings"
            )
            for ((target, key) in identities) {
                val pkg = target.takeUnless { it.startsWith("local:") }
                val id = if (pkg == null) ItemId(target) else ItemId.app(pkg)
                val item = Item(id, "App", pkg, true, "unknown")
                val actual = loader.artworkKey(item)!!
                assertEquals(loader.builtInIconRes(key), loader.builtInIconRes(actual))
                val previous = dev.kinotv.launcher.storage.MediaWorkPool.runSynchronously
                try {
                    dev.kinotv.launcher.storage.MediaWorkPool.runSynchronously = true
                    assertNotNull(loader.getOrLoadBuiltInAsync(actual, { true }) { })
                } finally { dev.kinotv.launcher.storage.MediaWorkPool.runSynchronously = previous }
                assertNull(loader.getOrLoadAsync(item, 250, 150, { true }) { fail("Unexpected banner") })
            }
            assertNull(loader.artworkKey(Item(ItemId.app("com.other.app"), "Netflix", "com.other.app", true, "netflix")))
            assertEquals("local:browser", loader.artworkKey(Item(ItemId.LOCAL_BROWSER, "Web", null, true, "silk")))
            assertEquals("local:store", loader.artworkKey(Item(ItemId.LOCAL_STORE, "Shop", null, true, "store")))
        }
    }

    @Test
    fun glassSamplesLocalColorsAndTracksMovement() {
        val texture = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint()
        val src = Canvas(texture)
        for ((i, color) in listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW).withIndex()) {
            paint.color = color
            val left = (i % 2) * 240f
            val top = (i / 2) * 135f
            src.drawRect(left, top, left + 240f, top + 135f, paint)
        }
        val glass = SharedGlassBackdrop()
        glass.update(texture, null, 1f)
        val output = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val rect = RectF(0f, 0f, 100f, 100f)
        fun sample(x: Float, y: Float): Int {
            glass.drawSlice(canvas, x, y, 400, 400, rect)
            return output.getPixel(50, 50)
        }
        assertEquals(Color.RED, sample(0f, 0f))
        assertEquals(Color.GREEN, sample(1000f, 0f))
        assertEquals(Color.BLUE, sample(0f, 650f))
        assertEquals(Color.YELLOW, sample(1000f, 650f))
        glass.update(null, null, 1f)
        assertNull(glass.drawSlice(canvas, 0f, 0f, 400, 400, rect))
    }

    @Test
    fun renderAllSymbolsAndStates() {
        val ctx = RuntimeEnvironment.getApplication()
        val loader = AppIconLoader(ctx, ImageCache(), false)
        val keys = listOf(
            "netflix", "youtube", "silk", "local:receiver", "store", "local:settings",
            "local:search", "music", "primevideo", "spotify", "vlc", "photos", "games",
            "folder", "local:all_apps", "lang", "files", "net", "dl", "local:recovery",
            "add", "unavailable", "updating"
        )
        val ids = keys.map { loader.builtInIconRes(it)!! } + listOf(
            R.drawable.ic_tile_controls, R.drawable.ic_tile_profiles,
            R.drawable.ic_tile_access, R.drawable.ic_tile_edit, R.drawable.ic_tile_saver
        )
        assertEquals(28, ids.distinct().size)
        val dir = File("build/m65_probes").apply { mkdirs() }
        val cols = 5
        val rows = (ids.size + cols - 1) / cols
        val bitmap = Bitmap.createBitmap(1300, rows * 210 + 40, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF0D1522.toInt())
        val spec = { n: Int -> View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY) }
        for ((i, id) in ids.withIndex()) {
            val tile = TileView(ctx)
            tile.iconDrawable = ctx.getDrawable(id)!!.mutate()
            tile.artworkColor = dev.kinotv.launcher.ui.widgets.colorFor(id)
            tile.showTitleWithIcon = false
            tile.tileFocused = true
            tile.cornerRadiusVirtual = 33f
            tile.measure(spec(230), spec(138))
            tile.layout(0, 0, 230, 138)
            val save = canvas.save()
            canvas.translate(i % cols * 260f + 15f, i / cols * 210f + 30f)
            tile.draw(canvas)
            canvas.restoreToCount(save)
        }
        File(dir, "symbols.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        // Render 1-to-1 Entertainment-style closed folder preview with 3 real apps inside
        val folderTile = TileView(ctx)
        val members = listOf(
            Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix"),
            Item(ItemId.app("com.amazon.avod"), "Prime Video", "com.amazon.avod", true, "primevideo"),
            Item(ItemId.app("com.spotify.tv.android"), "Spotify", "com.spotify.tv.android", true, "spotify")
        )
        folderTile.artworkColor = dev.kinotv.launcher.ui.widgets.colorFor(R.drawable.ic_tile_folder)
        folderTile.folderPreview = dev.kinotv.launcher.ui.widgets.FolderPreview(members, loader)
        folderTile.showTitleWithIcon = false
        folderTile.tileFocused = false
        folderTile.cornerRadiusVirtual = 33f
        folderTile.measure(spec(250), spec(150))
        folderTile.layout(0, 0, 250, 150)
        val fBmp = Bitmap.createBitmap(320, 220, Bitmap.Config.ARGB_8888)
        val fc = Canvas(fBmp)
        fc.drawColor(0xFF0A1420.toInt())
        fc.translate(35f, 35f)
        folderTile.draw(fc)
        File(dir, "folder_preview.png").outputStream().use { fBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
