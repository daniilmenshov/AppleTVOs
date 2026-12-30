package dev.kinotv.launcher.ui.widgets

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.UiState
import dev.kinotv.launcher.R
import dev.kinotv.launcher.storage.AppIconLoader
import kotlin.math.roundToInt

/** Shared binding for the dock, its preview row, the library, folders and the menu. */
internal fun TileView.bindArtwork(
    item: Item,
    loader: AppIconLoader,
    resolve: (Item) -> Pair<Drawable?, Boolean>,
    targetW: Int,
    targetH: Int,
    state: UiState,
    items: Map<ItemId, Item>
) {
    val tag = iconBindTag
    iconBitmap = null
    iconDrawable = null
    bannerEdgeColor = null
    isBannerDrawable = false
    artworkColor = null
    folderPreview = null

    val key = loader.artworkKey(item)
    val resource = key?.let(loader::builtInIconRes)
    if (resource != null) {
        bindBuiltInArtwork(loader, key)
        artworkColor = colorFor(resource)
        if (item.id.isFolder) {
            val folder = state.activeLayout.currentProfile().folders.firstOrNull { it.itemId == item.id }
            val members = folder?.items.orEmpty().take(9).mapNotNull { items[it] }
            if (members.isNotEmpty()) folderPreview = FolderPreview(members, loader, { iconBindTag == tag }) { invalidate() }
        }
        return
    }

    val (custom, banner) = resolve(item)
    if (custom != null) {
        iconDrawable = custom
        isBannerDrawable = banner
        return
    }
    fun display(loaded: dev.kinotv.launcher.storage.LoadedTileIcon?) {
        if (loaded == null || tag != iconBindTag) return
        iconBitmap = loaded.bitmap
        isBannerDrawable = loaded.isBanner
        bannerEdgeColor = loaded.edgeColor
        if (!showTitleWithIcon) title = ""
    }
    val cached = loader.getOrLoadAsync(item, targetW, targetH, { iconBindTag == tag }, ::display)
    if (cached != null) display(cached)
    else if (!showTitleWithIcon) title = item.name
}

internal fun TileView.bindBuiltInArtwork(loader: AppIconLoader, key: String) {
    val tag = iconBindTag
    iconDrawable = null
    val cached = loader.getOrLoadBuiltInAsync(key, { iconBindTag == tag }) { drawable ->
        if (iconBindTag == tag) {
            val color = artworkColor
            val preview = folderPreview
            iconDrawable = drawable
            artworkColor = color
            folderPreview = preview
        }
    }
    if (cached != null && iconBindTag == tag) iconDrawable = cached
}

/** Exact base/edge colors matching the 1-to-1 tvOS 26 reference artwork. */
internal fun colorFor(id: Int): Int = when (id) {
    R.drawable.ic_tile_video -> 0xFFFFFFFF.toInt()       // Netflix white
    R.drawable.ic_tile_stream -> 0xFFFFFFFF.toInt()      // YouTube white
    R.drawable.ic_tile_music -> 0xFFFFFFFF.toInt()       // YouTube Music white
    R.drawable.ic_tile_internet -> 0xFFFFFFFF.toInt()    // Silk -> Apple Safari white
    R.drawable.ic_tile_photos -> 0xFFFAFAFC.toInt()      // Photos white
    R.drawable.ic_tile_airplay -> 0xFFFC8326.toInt()     // AirPlay orange
    R.drawable.ic_tile_store -> 0xFF0290FE.toInt()       // App Store electric blue
    R.drawable.ic_tile_settings -> 0xFF84848A.toInt()    // Settings metallic silver-gray
    R.drawable.ic_tile_search -> 0xFF85838A.toInt()      // Search metallic silver-gray
    R.drawable.ic_tile_games -> 0xFFFE222A.toInt()       // Games vivid red
    R.drawable.ic_tile_primevideo -> 0xFF0078FF.toInt()  // Prime Video blue
    R.drawable.ic_tile_spotify -> 0xFF191415.toInt()     // Spotify near-black
    R.drawable.ic_tile_vlc -> 0xFFEC780B.toInt()         // VLC orange
    R.drawable.ic_tile_folder -> 0xCC4C555C.toInt()      // Frosted translucent folder glass (image.png Entertainment)
    R.drawable.ic_tile_network -> 0xFF263B59.toInt()
    R.drawable.ic_tile_files, R.drawable.ic_tile_downloads -> 0xFF215D9C.toInt()
    else -> 0xFF354D68.toInt()
}

/**
 * 1-to-1 Apple tvOS App Folder preview matching `Entertainment` in image.png:
 * - Semi-transparent dark cool-gray frosted glass background (0xCC4C555C) with crisp thin border.
 * - Top-aligned 3-column grid of rounded 5:3 mini app tiles showing real full-bleed icons inside.
 */
internal class FolderPreview(
    items: List<Item>, loader: AppIconLoader,
    isStillValid: () -> Boolean = { true }, onChanged: () -> Unit = {}
) {
    private data class Symbol(var icon: Drawable?, val color: Int, val letter: String)
    private val symbols = items.map { item ->
        val key = loader.artworkKey(item)
        val color = key?.let(loader::builtInIconRes)?.let(::colorFor) ?: 0xFF425970.toInt()
        val symbol = Symbol(null, color, item.name.trim().take(1))
        if (key != null) {
            symbol.icon = loader.getOrLoadBuiltInAsync(key, isStillValid) { drawable ->
                if (isStillValid()) { symbol.icon = drawable; onChanged() }
            }
        }
        symbol
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x36000000 }
    private val box = RectF()
    private val clip = Path()

    fun draw(canvas: Canvas, width: Float, height: Float) {
        val padX = width * 0.085f
        val padTop = height * 0.125f
        val gapX = width * 0.052f
        val gapY = height * 0.075f
        val tileW = (width - padX * 2f - gapX * 2f) / 3f
        val tileH = tileW * 0.60f
        val rad = tileH * 0.19f
        paint.textSize = tileH * 0.52f

        for (i in symbols.indices) {
            val (icon, color, letter) = symbols[i]
            val col = i % 3
            val row = i / 3
            val x = padX + col * (tileW + gapX)
            val y = padTop + row * (tileH + gapY)
            if (y + tileH > height * 0.94f) break

            // Soft mini-tile shadow
            box.set(x, y + height * 0.012f, x + tileW, y + tileH + height * 0.012f)
            canvas.drawRoundRect(box, rad, rad, shadowPaint)

            box.set(x, y, x + tileW, y + tileH)
            val save = canvas.save()
            clip.reset()
            clip.addRoundRect(box, rad, rad, Path.Direction.CW)
            canvas.clipPath(clip)

            if (icon != null && icon.intrinsicWidth > icon.intrinsicHeight * 1.25f) {
                icon.clearColorFilter()
                icon.alpha = 255
                icon.setBounds(
                    box.left.roundToInt(),
                    box.top.roundToInt(),
                    box.right.roundToInt(),
                    box.bottom.roundToInt()
                )
                icon.draw(canvas)
            } else {
                paint.color = color
                canvas.drawRect(box, paint)
                if (icon == null) {
                    paint.color = Color.WHITE
                    canvas.drawText(letter, box.centerX(), box.centerY() + tileH * 0.18f, paint)
                } else {
                    val side = tileH * 0.64f
                    val half = side / 2f
                    icon.setBounds(
                        (box.centerX() - half).roundToInt(),
                        (box.centerY() - half).roundToInt(),
                        (box.centerX() + half).roundToInt(),
                        (box.centerY() + half).roundToInt()
                    )
                    icon.draw(canvas)
                }
            }
            canvas.restoreToCount(save)
        }
    }
}
