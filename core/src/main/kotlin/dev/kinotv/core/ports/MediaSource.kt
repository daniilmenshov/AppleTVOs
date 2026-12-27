package dev.kinotv.core.ports

data class WallpaperEntry(
    val id: String,
    val titleKey: String,
    val subtitleKey: String,
    val primaryColor: Int,
    val midColor: Int,
    val endColor: Int,
    val linkedItemId: String? = null
)

interface MediaSource {
    fun wallpapers(): List<WallpaperEntry>
}
