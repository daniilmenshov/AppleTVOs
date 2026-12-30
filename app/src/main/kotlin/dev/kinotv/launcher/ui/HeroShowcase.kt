package dev.kinotv.launcher.ui

import dev.kinotv.core.model.Layout
import dev.kinotv.launcher.storage.CoverAspect
import java.io.File

/**
 * Request identity capturing every dimension that determines a hero showcase frame (M6.11a/M6.11b).
 */
data class HeroRequestKey(
    val profileId: String,
    val appKey: String,
    val locale: String,
    val region: String,
    val revision: Long
) {
    val raw: String get() = "$profileId|$appKey|$locale|$region|$revision"
}

enum class HeroVisualKind {
    WALLPAPER,
    LOCAL_SHOWCASE,
    APP_EMBLEM,
    DYNAMIC_COVER
}

data class ResolvedDiskCover(
    val file: File,
    val aspect: CoverAspect,
    val attribution: String,
    val entryId: String,
    val contentVersion: String = ""
)

/**
 * Local 16:9 showcase pools and built-in emblem classification (zero network, zero keys).
 * Serves as the plug-in point for M6.11b TMDB/YouTube disk-cached posters.
 */
object LocalHeroShowcase {
    const val DEFAULT_REGION = "DE"

    private val localPools: Map<String, List<String>> = mapOf(
        "app:com.netflix.ninja" to listOf("builtin:dusk", "builtin:midnight"),
        "app:com.amazon.firetv.youtube" to listOf("builtin:ocean", "builtin:mountain")
    )

    private val knownEmblemPackages: Set<String> = setOf(
        "com.amazon.cloud9",
        "com.amazon.venezia",
        "com.amazon.avod",
        "com.amazon.firebat",
        "com.amazon.avod.thirdpartyclient",
        "com.spotify.tv.android",
        "org.videolan.vlc",
        "com.google.android.apps.youtube.music",
        "com.amazon.firetv.youtube.music",
        "app.airshow.tv"
    )

    fun hasLocalShowcase(appKey: String): Boolean = appKey in localPools

    fun resolveLocalWallpaper(appKey: String, index: Int = 0): String? {
        val pool = localPools[appKey] ?: return null
        if (pool.isEmpty()) return null
        val safeIdx = ((index % pool.size) + pool.size) % pool.size
        return pool[safeIdx]
    }

    fun isKnownEmblemKey(appKey: String): Boolean {
        if (appKey.startsWith("local:") || appKey.startsWith("folder:")) return true
        val pkg = if (appKey.startsWith("app:")) appKey.removePrefix("app:") else appKey
        return pkg in knownEmblemPackages
    }

    fun fallbackWallpaperForEmblem(appKey: String, profileWallpaper: String): String = when (appKey) {
        "app:com.amazon.cloud9", "local:browser" -> Layout.BUILTIN_WALLPAPERS[1] // builtin:ocean
        "local:receiver" -> Layout.BUILTIN_WALLPAPERS[3] // builtin:midnight
        "app:com.amazon.venezia", "local:store" -> Layout.BUILTIN_WALLPAPERS[2] // builtin:dusk
        else -> profileWallpaper
    }
}
