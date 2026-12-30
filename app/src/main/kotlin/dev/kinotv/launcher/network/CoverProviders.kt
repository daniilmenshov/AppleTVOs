package dev.kinotv.launcher.network

import dev.kinotv.core.model.JsonCodec
import dev.kinotv.launcher.storage.CoverAspect
import dev.kinotv.launcher.storage.CoverConfig
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class RemoteCoverCandidate(
    val id: String,
    val imageUrl: String,
    val aspect: CoverAspect,
    val attribution: String,
    val width: Int = 0,
    val height: Int = 0
)

sealed interface ProviderFetchResult {
    data class Ok(val candidates: List<RemoteCoverCandidate>) : ProviderFetchResult
    data class RateLimited(val retryAfterSec: Long) : ProviderFetchResult
    data object Unavailable : ProviderFetchResult
}

internal fun urlEncode(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name())

internal fun currentUtcDateIso(): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

/**
 * TMDB Discover movie/tv filtered by Netflix (watch provider 8) in the profile region.
 * Filters out future releases & duplicates, returns horizontal w1280 backdrops with TMDB · JustWatch attribution.
 */
class TmdbNetflixProvider(
    private val transport: CoverHttpTransport,
    private val todayIsoProvider: () -> String = ::currentUtcDateIso
) {
    fun fetch(config: CoverConfig, locale: String): ProviderFetchResult {
        val key = config.tmdbApiKey.trim()
        if (key.isEmpty()) return ProviderFetchResult.Unavailable
        val lang = if (locale == "de") "de-DE" else "ru-RU"
        val region = CoverConfig.sanitizeRegion(config.region)
        val today = todayIsoProvider()

        val isBearer = key.length > 60 || key.contains('.')
        val headers = if (isBearer) mapOf("Authorization" to "Bearer $key") else emptyMap()
        val keyParam = if (isBearer) "" else "&api_key=${urlEncode(key)}"

        val movieUrl = "https://api.themoviedb.org/3/discover/movie" +
            "?with_watch_providers=8&watch_region=$region&language=$lang" +
            "&sort_by=popularity.desc&include_adult=false&release_date.lte=$today$keyParam"
        val tvUrl = "https://api.themoviedb.org/3/discover/tv" +
            "?with_watch_providers=8&watch_region=$region&language=$lang" +
            "&sort_by=popularity.desc&include_adult=false&first_air_date.lte=$today$keyParam"

        val movieRes = transport.getText(movieUrl, headers)
        if (movieRes is HttpResult.RateLimited) return ProviderFetchResult.RateLimited(movieRes.retryAfterSec)
        val tvRes = transport.getText(tvUrl, headers)
        if (tvRes is HttpResult.RateLimited) return ProviderFetchResult.RateLimited(tvRes.retryAfterSec)

        val movies = (movieRes as? HttpResult.Ok)?.let { parseDiscover(it.value, "movie", "release_date", today) }.orEmpty()
        val tvShows = (tvRes as? HttpResult.Ok)?.let { parseDiscover(it.value, "tv", "first_air_date", today) }.orEmpty()
        if (movies.isEmpty() && tvShows.isEmpty()) return ProviderFetchResult.Unavailable

        // Interleave movies & TV shows and deduplicate by backdrop URL and id
        val seenIds = HashSet<String>()
        val seenUrls = HashSet<String>()
        val out = ArrayList<RemoteCoverCandidate>(MAX_ITEMS)
        val maxLen = maxOf(movies.size, tvShows.size)
        for (i in 0 until maxLen) {
            for (list in arrayOf(movies, tvShows)) {
                val c = list.getOrNull(i) ?: continue
                if (seenIds.add(c.id) && seenUrls.add(c.imageUrl)) {
                    out.add(c)
                    if (out.size >= MAX_ITEMS) return ProviderFetchResult.Ok(out)
                }
            }
        }
        return if (out.isEmpty()) ProviderFetchResult.Unavailable else ProviderFetchResult.Ok(out)
    }

    private fun parseDiscover(
        json: String,
        kind: String,
        dateField: String,
        todayIso: String
    ): List<RemoteCoverCandidate> {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return emptyList()
            val results = root["results"] as? List<*> ?: return emptyList()
            results.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val id = (map["id"] as? Number)?.toLong()?.toString() ?: return@mapNotNull null
                val backdrop = (map["backdrop_path"] as? String)?.trim() ?: return@mapNotNull null
                if (!backdrop.startsWith("/") || backdrop.length < 5) return@mapNotNull null
                val releaseDate = (map[dateField] as? String)?.trim().orEmpty()
                if (releaseDate.isEmpty() || releaseDate > todayIso) return@mapNotNull null
                RemoteCoverCandidate(
                    id = "tmdb:$kind:$id",
                    imageUrl = "https://image.tmdb.org/t/p/w1280$backdrop",
                    aspect = CoverAspect.WIDESCREEN_16_9,
                    attribution = ATTRIBUTION,
                    width = 1280,
                    height = 720
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    companion object {
        const val ATTRIBUTION = "TMDB · JustWatch"
        private const val MAX_ITEMS = 12
    }
}

/**
 * YouTube Data API v3 provider:
 * - Fetches latest uploads from configured YouTubers (`youtubeChannels`: UC... IDs or @handles).
 * - Falls back to regional `mostPopular` videos when no channels are configured or resolve.
 * - Strictly selects maxres -> standard (>=640w) -> high (>=480w); skips tiny previews.
 */
class YouTubeCoversProvider(
    private val transport: CoverHttpTransport
) {
    fun fetch(config: CoverConfig): ProviderFetchResult {
        val key = config.youtubeApiKey.trim()
        if (key.isEmpty()) return ProviderFetchResult.Unavailable
        val encodedKey = urlEncode(key)

        val seenIds = HashSet<String>()
        val candidates = ArrayList<RemoteCoverCandidate>(MAX_ITEMS)

        if (config.youtubeChannels.isNotEmpty()) {
            for (rawChannel in config.youtubeChannels.take(MAX_CHANNELS_PER_FETCH)) {
                val uploadsId = resolveUploadsPlaylistId(rawChannel, encodedKey)
                when (uploadsId) {
                    is HttpResult.RateLimited -> return ProviderFetchResult.RateLimited(uploadsId.retryAfterSec)
                    is HttpResult.Ok -> {
                        val playlistUrl = "https://www.googleapis.com/youtube/v3/playlistItems" +
                            "?part=snippet&maxResults=4&playlistId=${urlEncode(uploadsId.value)}&key=$encodedKey"
                        when (val res = transport.getText(playlistUrl)) {
                            is HttpResult.RateLimited -> return ProviderFetchResult.RateLimited(res.retryAfterSec)
                            is HttpResult.Ok -> {
                                parsePlaylistItems(res.value).forEach { c ->
                                    if (seenIds.add(c.id) && candidates.size < MAX_ITEMS) {
                                        candidates.add(c)
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                    else -> Unit
                }
            }
        }

        if (candidates.isEmpty()) {
            val region = CoverConfig.sanitizeRegion(config.region)
            val popularUrl = "https://www.googleapis.com/youtube/v3/videos" +
                "?part=snippet&chart=mostPopular&maxResults=12&regionCode=$region&key=$encodedKey"
            return when (val res = transport.getText(popularUrl)) {
                is HttpResult.RateLimited -> ProviderFetchResult.RateLimited(res.retryAfterSec)
                is HttpResult.Ok -> {
                    val items = parsePopularVideos(res.value).filter { seenIds.add(it.id) }.take(MAX_ITEMS)
                    if (items.isEmpty()) ProviderFetchResult.Unavailable else ProviderFetchResult.Ok(items)
                }
                else -> ProviderFetchResult.Unavailable
            }
        }

        return ProviderFetchResult.Ok(candidates)
    }

    private fun resolveUploadsPlaylistId(rawChannel: String, encodedKey: String): HttpResult<String> {
        val clean = rawChannel.trim()
        if (clean.startsWith("UC") && clean.length >= 20) {
            return HttpResult.Ok("UU" + clean.drop(2))
        }
        val handle = if (clean.startsWith("@")) clean else "@$clean"
        val url = "https://www.googleapis.com/youtube/v3/channels" +
            "?part=contentDetails&forHandle=${urlEncode(handle)}&key=$encodedKey"
        return when (val res = transport.getText(url)) {
            is HttpResult.RateLimited -> res
            is HttpResult.Ok -> {
                val uploads = parseUploadsPlaylistId(res.value)
                if (uploads != null) HttpResult.Ok(uploads) else HttpResult.NetworkError("missing_uploads")
            }
            is HttpResult.HttpError -> res
            is HttpResult.NetworkError -> res
        }
    }

    private fun parseUploadsPlaylistId(json: String): String? {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return null
            val items = root["items"] as? List<*> ?: return null
            val first = items.firstOrNull() as? Map<*, *> ?: return null
            val details = first["contentDetails"] as? Map<*, *> ?: return null
            val related = details["relatedPlaylists"] as? Map<*, *> ?: return null
            (related["uploads"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parsePlaylistItems(json: String): List<RemoteCoverCandidate> {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return emptyList()
            val items = root["items"] as? List<*> ?: return emptyList()
            items.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val snippet = map["snippet"] as? Map<*, *> ?: return@mapNotNull null
                val resourceId = snippet["resourceId"] as? Map<*, *> ?: return@mapNotNull null
                val videoId = (resourceId["videoId"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val thumbs = snippet["thumbnails"] as? Map<*, *> ?: return@mapNotNull null
                val picked = pickYouTubeThumbnail(thumbs) ?: return@mapNotNull null
                RemoteCoverCandidate(
                    id = "yt:$videoId",
                    imageUrl = picked.first,
                    aspect = CoverAspect.WIDESCREEN_16_9,
                    attribution = ATTRIBUTION,
                    width = picked.second,
                    height = picked.third
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parsePopularVideos(json: String): List<RemoteCoverCandidate> {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return emptyList()
            val items = root["items"] as? List<*> ?: return emptyList()
            items.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val videoId = (map["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val snippet = map["snippet"] as? Map<*, *> ?: return@mapNotNull null
                val thumbs = snippet["thumbnails"] as? Map<*, *> ?: return@mapNotNull null
                val picked = pickYouTubeThumbnail(thumbs) ?: return@mapNotNull null
                RemoteCoverCandidate(
                    id = "yt:$videoId",
                    imageUrl = picked.first,
                    aspect = CoverAspect.WIDESCREEN_16_9,
                    attribution = ATTRIBUTION,
                    width = picked.second,
                    height = picked.third
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    companion object {
        const val ATTRIBUTION = "YouTube"
        private const val MAX_ITEMS = 12
        private const val MAX_CHANNELS_PER_FETCH = 4

        /**
         * Picks strictly maxres -> standard (>=640w) -> high (>=480w); never stretches default/medium thumbnails.
         */
        internal fun pickYouTubeThumbnail(thumbnails: Map<*, *>): Triple<String, Int, Int>? {
            val tiers = listOf(
                "maxres" to 640,
                "standard" to 640,
                "high" to 480
            )
            for ((tier, minWidth) in tiers) {
                val obj = thumbnails[tier] as? Map<*, *> ?: continue
                val url = (obj["url"] as? String)?.trim().orEmpty()
                if (!HttpsCoverTransport.isHttpsUrl(url)) continue
                val w = (obj["width"] as? Number)?.toInt() ?: 0
                val h = (obj["height"] as? Number)?.toInt() ?: 0
                if (w > 0 && w < minWidth) continue
                return Triple(url, w, h)
            }
            return null
        }
    }
}

/**
 * Global album & artist covers for YouTube Music via official HTTPS iTunes Search API.
 * Deliberately omits any country/DE filter so artwork spans global releases with zero API key needed.
 */
class GlobalMusicCoversProvider(
    private val transport: CoverHttpTransport
) {
    fun fetch(config: CoverConfig): ProviderFetchResult {
        val queries = config.musicQueries.ifEmpty { CoverConfig.DEFAULT_MUSIC_QUERIES }
        val seenIds = HashSet<String>()
        val seenUrls = HashSet<String>()
        val out = ArrayList<RemoteCoverCandidate>(MAX_ITEMS)

        for (query in queries.take(MAX_QUERIES_PER_FETCH)) {
            val url = "https://itunes.apple.com/search?media=music&entity=album&limit=3&term=${urlEncode(query)}"
            when (val res = transport.getText(url)) {
                is HttpResult.RateLimited -> return ProviderFetchResult.RateLimited(res.retryAfterSec)
                is HttpResult.Ok -> {
                    parseSearchResults(res.value).forEach { c ->
                        if (seenIds.add(c.id) && seenUrls.add(c.imageUrl) && out.size < MAX_ITEMS) {
                            out.add(c)
                        }
                    }
                }
                else -> Unit
            }
            if (out.size >= MAX_ITEMS) break
        }
        return if (out.isEmpty()) ProviderFetchResult.Unavailable else ProviderFetchResult.Ok(out)
    }

    private fun parseSearchResults(json: String): List<RemoteCoverCandidate> {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return emptyList()
            val results = root["results"] as? List<*> ?: return emptyList()
            results.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val collectionId = (map["collectionId"] as? Number)?.toLong()?.toString() ?: return@mapNotNull null
                val rawArt = (map["artworkUrl100"] as? String)?.trim().orEmpty()
                if (!HttpsCoverTransport.isHttpsUrl(rawArt)) return@mapNotNull null
                val highRes = upgradeArtworkUrl(rawArt)
                RemoteCoverCandidate(
                    id = "music:$collectionId",
                    imageUrl = highRes,
                    aspect = CoverAspect.SQUARE_ALBUM,
                    attribution = ATTRIBUTION,
                    width = 800,
                    height = 800
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    companion object {
        const val ATTRIBUTION = "iTunes Search"
        private const val MAX_ITEMS = 12
        private const val MAX_QUERIES_PER_FETCH = 6

        internal fun upgradeArtworkUrl(artworkUrl100: String): String =
            artworkUrl100.replace(Regex("""\d+x\d+bb"""), "800x800bb")
    }
}
