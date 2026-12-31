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
 * YouTube covers provider (API v3 + direct keyless Atom RSS for UC... channels):
 * - Uses long-form `UULF...` playlists for channels (excludes Shorts & livestreams at source).
 * - On fallback to `UU...` or `chart=mostPopular`, requests `contentDetails` and rejects Shorts (`<= 180s` or `#shorts`).
 * - Strictly prefers clean 16:9 `maxresdefault.jpg` (1280×720) and rejects 4:3/vertical thumbnails.
 * - Interleaves candidates round-robin across configured channels up to 12 items.
 */
class YouTubeCoversProvider(
    private val transport: CoverHttpTransport
) {
    fun fetch(config: CoverConfig): ProviderFetchResult {
        val key = config.youtubeApiKey.trim()
        if (key.isEmpty()) {
            return fetchKeylessRss(config)
        }
        val encodedKey = urlEncode(key)

        val perChannelLists = ArrayList<List<RemoteCoverCandidate>>()
        if (config.youtubeChannels.isNotEmpty()) {
            for (rawChannel in config.youtubeChannels.take(MAX_CHANNELS_PER_FETCH)) {
                val uploadsId = resolveUploadsPlaylistId(rawChannel, encodedKey)
                when (uploadsId) {
                    is HttpResult.RateLimited -> return ProviderFetchResult.RateLimited(uploadsId.retryAfterSec)
                    is HttpResult.Ok -> {
                        val channelItems = fetchApiChannelLongForm(uploadsId.value, encodedKey)
                        when (channelItems) {
                            is ProviderFetchResult.RateLimited -> return channelItems
                            is ProviderFetchResult.Ok -> {
                                if (channelItems.candidates.isNotEmpty()) {
                                    perChannelLists.add(channelItems.candidates)
                                }
                            }
                            is ProviderFetchResult.Unavailable -> Unit
                        }
                    }
                    else -> Unit
                }
            }
        }

        val interleaved = interleaveCandidates(perChannelLists, MAX_ITEMS)
        if (interleaved.isNotEmpty()) {
            return ProviderFetchResult.Ok(interleaved)
        }

        val region = CoverConfig.sanitizeRegion(config.region)
        val popularUrl = "https://www.googleapis.com/youtube/v3/videos" +
            "?part=snippet,contentDetails&chart=mostPopular&maxResults=25&regionCode=$region&key=$encodedKey"
        return when (val res = transport.getText(popularUrl)) {
            is HttpResult.RateLimited -> ProviderFetchResult.RateLimited(res.retryAfterSec)
            is HttpResult.Ok -> {
                val seenIds = HashSet<String>()
                val items = parseDetailedVideos(res.value).filter { seenIds.add(it.id) }.take(MAX_ITEMS)
                if (items.isEmpty()) ProviderFetchResult.Unavailable else ProviderFetchResult.Ok(items)
            }
            else -> ProviderFetchResult.Unavailable
        }
    }

    private fun fetchKeylessRss(config: CoverConfig): ProviderFetchResult {
        val ucChannels = config.youtubeChannels
            .map { it.trim() }
            .filter { CoverConfig.isUcChannelId(it) }
            .take(MAX_CHANNELS_PER_FETCH)
        if (ucChannels.isEmpty()) return ProviderFetchResult.Unavailable

        val perChannelLists = ArrayList<List<RemoteCoverCandidate>>(ucChannels.size)
        for (ucId in ucChannels) {
            val longFormId = toLongFormPlaylistId(ucId) ?: continue
            val feedUrl = "https://www.youtube.com/feeds/videos.xml?playlist_id=${urlEncode(longFormId)}"
            when (val res = transport.getText(feedUrl)) {
                is HttpResult.RateLimited -> return ProviderFetchResult.RateLimited(res.retryAfterSec)
                is HttpResult.Ok -> {
                    val parsed = parseAtomFeed(res.value).take(PER_CHANNEL_LIMIT)
                    if (parsed.isNotEmpty()) perChannelLists.add(parsed)
                }
                else -> Unit
            }
        }
        val interleaved = interleaveCandidates(perChannelLists, MAX_ITEMS)
        return if (interleaved.isEmpty()) ProviderFetchResult.Unavailable else ProviderFetchResult.Ok(interleaved)
    }

    private fun fetchApiChannelLongForm(uploadsId: String, encodedKey: String): ProviderFetchResult {
        val longFormId = toLongFormPlaylistId(uploadsId)
        if (longFormId != null) {
            val uulfUrl = "https://www.googleapis.com/youtube/v3/playlistItems" +
                "?part=snippet&maxResults=$PER_CHANNEL_LIMIT&playlistId=${urlEncode(longFormId)}&key=$encodedKey"
            when (val res = transport.getText(uulfUrl)) {
                is HttpResult.RateLimited -> return ProviderFetchResult.RateLimited(res.retryAfterSec)
                is HttpResult.Ok -> {
                    val items = parsePlaylistItems(res.value)
                    if (items.isNotEmpty()) return ProviderFetchResult.Ok(items)
                }
                else -> Unit
            }
        }

        // Fallback to UU... uploads playlist with batch contentDetails verification (rejects Shorts <= 180s).
        if (uploadsId == longFormId) return ProviderFetchResult.Unavailable
        val uuUrl = "https://www.googleapis.com/youtube/v3/playlistItems" +
            "?part=snippet&maxResults=$FALLBACK_PLAYLIST_LIMIT&playlistId=${urlEncode(uploadsId)}&key=$encodedKey"
        val rawIds = when (val res = transport.getText(uuUrl)) {
            is HttpResult.RateLimited -> return ProviderFetchResult.RateLimited(res.retryAfterSec)
            is HttpResult.Ok -> extractPlaylistVideoIds(res.value)
            else -> return ProviderFetchResult.Unavailable
        }
        if (rawIds.isEmpty()) return ProviderFetchResult.Unavailable

        val detailsUrl = "https://www.googleapis.com/youtube/v3/videos" +
            "?part=snippet,contentDetails&id=${urlEncode(rawIds.joinToString(","))}&key=$encodedKey"
        return when (val res = transport.getText(detailsUrl)) {
            is HttpResult.RateLimited -> ProviderFetchResult.RateLimited(res.retryAfterSec)
            is HttpResult.Ok -> {
                val filtered = parseDetailedVideos(res.value).take(PER_CHANNEL_LIMIT)
                if (filtered.isEmpty()) ProviderFetchResult.Unavailable else ProviderFetchResult.Ok(filtered)
            }
            else -> ProviderFetchResult.Unavailable
        }
    }

    private fun resolveUploadsPlaylistId(rawChannel: String, encodedKey: String): HttpResult<String> {
        val clean = rawChannel.trim()
        if (CoverConfig.isUcChannelId(clean)) {
            return HttpResult.Ok("UU" + clean.drop(2))
        }
        if (clean.startsWith("UULF") && clean.length >= 22) {
            return HttpResult.Ok(clean)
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

    private fun extractPlaylistVideoIds(json: String): List<String> {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return emptyList()
            val items = root["items"] as? List<*> ?: return emptyList()
            items.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val snippet = map["snippet"] as? Map<*, *> ?: return@mapNotNull null
                val title = snippet["title"] as? String
                val description = snippet["description"] as? String
                if (isShortMetadata(title, description)) return@mapNotNull null
                val resourceId = snippet["resourceId"] as? Map<*, *> ?: return@mapNotNull null
                (resourceId["videoId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            }.distinct()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parsePlaylistItems(json: String): List<RemoteCoverCandidate> {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return emptyList()
            val items = root["items"] as? List<*> ?: return emptyList()
            items.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val snippet = map["snippet"] as? Map<*, *> ?: return@mapNotNull null
                val title = snippet["title"] as? String
                val description = snippet["description"] as? String
                if (isShortMetadata(title, description)) return@mapNotNull null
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

    private fun parseDetailedVideos(json: String): List<RemoteCoverCandidate> {
        return try {
            val root = JsonCodec.parse(json) as? Map<*, *> ?: return emptyList()
            val items = root["items"] as? List<*> ?: return emptyList()
            items.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val videoId = (map["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val snippet = map["snippet"] as? Map<*, *> ?: return@mapNotNull null
                val title = snippet["title"] as? String
                val description = snippet["description"] as? String
                if (isShortMetadata(title, description)) return@mapNotNull null
                val contentDetails = map["contentDetails"] as? Map<*, *>
                val durationSec = parseIso8601DurationSeconds(contentDetails?.get("duration") as? String)
                if (durationSec == null || durationSec < MIN_LONG_FORM_SECONDS) return@mapNotNull null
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

    private fun parseAtomFeed(xml: String): List<RemoteCoverCandidate> {
        if (xml.isBlank()) return emptyList()
        val out = ArrayList<RemoteCoverCandidate>()
        for (match in ATOM_ENTRY_REGEX.findAll(xml)) {
            val block = match.groupValues[1]
            val videoId = ATOM_VIDEO_ID_REGEX.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (videoId.isEmpty() || !VIDEO_ID_REGEX.matches(videoId)) continue
            val linkHref = ATOM_LINK_HREF_REGEX.find(block)?.groupValues?.getOrNull(1).orEmpty()
            if (linkHref.contains("/shorts/", ignoreCase = true)) continue
            val title = ATOM_TITLE_REGEX.find(block)?.groupValues?.getOrNull(1)
            val description = ATOM_DESCRIPTION_REGEX.find(block)?.groupValues?.getOrNull(1)
            if (isShortMetadata(title, description)) continue
            out.add(
                RemoteCoverCandidate(
                    id = "yt:$videoId",
                    imageUrl = "https://i.ytimg.com/vi/$videoId/maxresdefault.jpg",
                    aspect = CoverAspect.WIDESCREEN_16_9,
                    attribution = ATTRIBUTION,
                    width = 1280,
                    height = 720
                )
            )
        }
        return out
    }

    private fun interleaveCandidates(
        perChannel: List<List<RemoteCoverCandidate>>,
        limit: Int
    ): List<RemoteCoverCandidate> {
        if (perChannel.isEmpty()) return emptyList()
        val seenIds = HashSet<String>()
        val out = ArrayList<RemoteCoverCandidate>(limit)
        val maxDepth = perChannel.maxOf { it.size }
        for (depth in 0 until maxDepth) {
            for (list in perChannel) {
                val c = list.getOrNull(depth) ?: continue
                if (seenIds.add(c.id)) {
                    out.add(c)
                    if (out.size >= limit) return out
                }
            }
        }
        return out
    }

    companion object {
        const val ATTRIBUTION = "YouTube"
        private const val MAX_ITEMS = 12
        private const val MAX_CHANNELS_PER_FETCH = 12
        private const val PER_CHANNEL_LIMIT = 4
        private const val FALLBACK_PLAYLIST_LIMIT = 8
        internal const val MIN_LONG_FORM_SECONDS = 181
        private const val MIN_WIDESCREEN_WIDTH = 640
        private const val MIN_WIDESCREEN_HEIGHT = 360
        private const val MIN_WIDESCREEN_RATIO = 1.60f

        private val ISO_DURATION_REGEX = Regex("""^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$""")
        private val SHORT_HASHTAG_REGEX = Regex("""(?i)(?:^|\s)#shorts?(?:\b|$)""")
        private val ATOM_ENTRY_REGEX = Regex("""<entry\b[^>]*>(.*?)</entry>""", RegexOption.DOT_MATCHES_ALL)
        private val ATOM_VIDEO_ID_REGEX = Regex("""<yt:videoId>([^<]+)</yt:videoId>""")
        private val ATOM_TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL)
        private val ATOM_DESCRIPTION_REGEX = Regex("""<media:description[^>]*>(.*?)</media:description>""", RegexOption.DOT_MATCHES_ALL)
        private val ATOM_LINK_HREF_REGEX = Regex("""<link\b[^>]*\bhref="([^"]+)"""")
        private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{6,32}$""")

        internal fun toLongFormPlaylistId(channelOrUploadsId: String): String? {
            val clean = channelOrUploadsId.trim()
            return when {
                clean.startsWith("UULF") && clean.length >= 22 -> clean
                (clean.startsWith("UC") || clean.startsWith("UU")) && clean.length >= 20 ->
                    "UULF" + clean.drop(2)
                else -> null
            }
        }

        internal fun parseIso8601DurationSeconds(raw: String?): Int? {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty() || clean == "P" || clean == "PT") return null
            val m = ISO_DURATION_REGEX.matchEntire(clean) ?: return null
            val days = m.groupValues[1].toIntOrNull() ?: 0
            val hours = m.groupValues[2].toIntOrNull() ?: 0
            val minutes = m.groupValues[3].toIntOrNull() ?: 0
            val seconds = m.groupValues[4].toIntOrNull() ?: 0
            return days * 86_400 + hours * 3_600 + minutes * 60 + seconds
        }

        internal fun isShortMetadata(title: String?, description: String? = null): Boolean {
            val t = title.orEmpty()
            val d = description.orEmpty()
            return SHORT_HASHTAG_REGEX.containsMatchIn(t) ||
                SHORT_HASHTAG_REGEX.containsMatchIn(d) ||
                t.contains("/shorts/", ignoreCase = true) ||
                d.contains("/shorts/", ignoreCase = true)
        }

        /**
         * Strictly prefers clean 16:9 `maxres` (1280×720) and rejects 4:3 (`standard`/`high`) or vertical frames.
         */
        internal fun pickYouTubeThumbnail(thumbnails: Map<*, *>): Triple<String, Int, Int>? {
            val tiers = listOf("maxres", "standard", "high")
            for (tier in tiers) {
                val obj = thumbnails[tier] as? Map<*, *> ?: continue
                val url = (obj["url"] as? String)?.trim().orEmpty()
                if (!HttpsCoverTransport.isHttpsUrl(url)) continue
                val w = (obj["width"] as? Number)?.toInt() ?: 0
                val h = (obj["height"] as? Number)?.toInt() ?: 0
                if (w < MIN_WIDESCREEN_WIDTH || h < MIN_WIDESCREEN_HEIGHT) continue
                val ratio = w.toFloat() / h.toFloat()
                if (ratio < MIN_WIDESCREEN_RATIO) continue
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
