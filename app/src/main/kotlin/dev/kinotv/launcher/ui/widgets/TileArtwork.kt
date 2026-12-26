package dev.kinotv.launcher.ui.widgets

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.UiState
import dev.kinotv.launcher.R
import dev.kinotv.launcher.storage.AppIconLoader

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
        iconDrawable = loader.loadBuiltInDrawable(key)
        artworkColor = colorFor(resource)
        if (item.id.isFolder) {
            val folder = state.activeLayout.currentProfile().folders.firstOrNull { it.itemId == item.id }
            val members = folder?.items.orEmpty().take(9).mapNotNull { items[it] }
            if (members.isNotEmpty()) folderPreview = FolderPreview(members, loader)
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

internal fun colorFor(id: Int): Int = when (id) {
    R.drawable.ic_tile_video -> 0xFF11141B.toInt()
    R.drawable.ic_tile_stream -> 0xFFF9F9FB.toInt()
    R.drawable.ic_tile_internet -> 0xFF16496C.toInt()
    R.drawable.ic_tile_airplay -> 0xFF304589.toInt()
    R.drawable.ic_tile_store -> 0xFF126893.toInt()
    R.drawable.ic_tile_settings -> 0xFF53677E.toInt()
    R.drawable.ic_tile_music -> 0xFFAD3152.toInt()
    R.drawable.ic_tile_photos -> 0xFF346B78.toInt()
    R.drawable.ic_tile_games -> 0xFF66429A.toInt()
    R.drawable.ic_tile_search, R.drawable.ic_tile_network -> 0xFF263B59.toInt()
    R.drawable.ic_tile_files, R.drawable.ic_tile_downloads -> 0xFF215D9C.toInt()
    R.drawable.ic_tile_folder -> 0xFF284863.toInt()
    else -> 0xFF354D68.toInt()
}

/** Small, locally rendered previews. No synchronous package queries on the UI thread. */
internal class FolderPreview(items: List<Item>, loader: AppIconLoader) {
    private val symbols = items.map { item ->
        val key = loader.artworkKey(item)
        val icon = key?.let(loader::loadBuiltInDrawable)
        val color = key?.let(loader::builtInIconRes)?.let(::colorFor) ?: 0xFF425970.toInt()
        Triple(icon, color, item.name.trim().take(1))
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val box = RectF()

    fun draw(canvas: Canvas, width: Float, height: Float) {
        val unit = height / 3.65f
        val count = symbols.size.coerceAtMost(3)
        val rows = (symbols.size + 2) / 3
        val left = (width - count * unit * 1.3f) / 2f
        val top = (height - rows * unit) / 2f
        paint.textSize = unit * .55f
        for (i in symbols.indices) {
            val (icon, color, letter) = symbols[i]
            val x = left + i % 3 * unit * 1.3f
            val y = top + i / 3 * unit
            box.set(x, y, x + unit * 1.18f, y + unit * .9f)
            paint.color = color
            canvas.drawRoundRect(box, unit * .2f, unit * .2f, paint)
            if (icon == null) {
                paint.color = Color.WHITE
                canvas.drawText(letter, box.centerX(), box.centerY() + unit * .18f, paint)
            } else {
                val half = unit * .35f
                icon.setBounds((box.centerX() - half).toInt(), (box.centerY() - half).toInt(),
                    (box.centerX() + half).toInt(), (box.centerY() + half).toInt())
                icon.draw(canvas)
            }
        }
    }
}
