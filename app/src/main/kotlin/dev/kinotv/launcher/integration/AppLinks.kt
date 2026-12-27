package dev.kinotv.launcher.integration

import android.net.Uri
import dev.kinotv.core.search.Normalizer

/**
 * Safe HTTPS-only URL builder using Uri.Builder.appendQueryParameter (SPEC §3).
 */
object AppLinks {
    private val ALLOWED_HOSTS = setOf("duckduckgo.com", "www.google.com")
    private val ALLOWED_YT_MUSIC_HOSTS = setOf("music.youtube.com", "www.youtube.com")
    const val SILK_PACKAGE = "com.amazon.cloud9"
    const val APPSTORE_PACKAGE = "com.amazon.venezia"
    const val PROJECTIVY_PACKAGE = "com.spocky.projengmenu"
    const val YOUTUBE_TV_PACKAGE = "com.amazon.firetv.youtube"
    const val YT_MUSIC_APP_URL = "https://www.youtube.com/music"
    const val YT_MUSIC_WEB_URL = "https://music.youtube.com"

    fun buildHttpsSearchUrl(rawQuery: String, host: String = "duckduckgo.com"): String? {
        if (host !in ALLOWED_HOSTS) return null
        val sanitized = Normalizer.truncateCodePoints(rawQuery.trim(), Normalizer.MAX_QUERY_CODEPOINTS)
        if (sanitized.isEmpty()) return null
        val builder = Uri.Builder()
            .scheme("https")
            .authority(host)
        if (host == "www.google.com") {
            builder.appendPath("search").appendQueryParameter("q", sanitized)
        } else {
            builder.appendQueryParameter("q", sanitized)
        }
        return builder.build().toString()
    }

    fun isAllowedHttpsUrl(url: String): Boolean {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        return uri.scheme.equals("https", ignoreCase = true) && uri.host in ALLOWED_HOSTS
    }

    fun isAllowedYtMusicUrl(url: String): Boolean {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        return uri.scheme.equals("https", ignoreCase = true) && uri.host in ALLOWED_YT_MUSIC_HOSTS
    }
}
