package dev.kinotv.launcher.storage

import android.content.Context
import dev.kinotv.core.model.JsonCodec
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Local secret-safe configuration for M6.11b dynamic covers.
 * API keys and channel lists live strictly on-device (`filesDir/covers/config.json`)
 * and may be imported from `Android/data/<pkg>/files/covers/covers.json`.
 * Never committed to Git, baked into BuildConfig/APK, or written to logs.
 */
data class CoverConfig(
    val tmdbEnabled: Boolean = true,
    val youtubeEnabled: Boolean = true,
    val musicEnabled: Boolean = true,
    val tmdbApiKey: String = "",
    val youtubeApiKey: String = "",
    val youtubeChannels: List<String> = DEFAULT_YOUTUBE_CHANNELS,
    val musicQueries: List<String> = DEFAULT_MUSIC_QUERIES,
    val region: String = DEFAULT_REGION,
    val refreshHours: Int = DEFAULT_REFRESH_HOURS
) {
    val sanitized: CoverConfig
        get() = copy(
            tmdbApiKey = tmdbApiKey.trim().take(MAX_KEY_LEN),
            youtubeApiKey = youtubeApiKey.trim().take(MAX_KEY_LEN),
            youtubeChannels = youtubeChannels.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_CHANNELS),
            musicQueries = musicQueries.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_MUSIC_QUERIES)
                .ifEmpty { DEFAULT_MUSIC_QUERIES },
            region = sanitizeRegion(region),
            refreshHours = refreshHours.coerceIn(MIN_REFRESH_HOURS, MAX_REFRESH_HOURS)
        )

    fun hasKeylessYouTubeChannels(): Boolean = youtubeChannels.any { isUcChannelId(it) }

    companion object {
        const val DEFAULT_REGION = "DE"
        const val DEFAULT_REFRESH_HOURS = 8
        const val MIN_REFRESH_HOURS = 6
        const val MAX_REFRESH_HOURS = 12
        const val MAX_CHANNELS = 12
        const val MAX_MUSIC_QUERIES = 20
        private const val MAX_KEY_LEN = 512

        val DEFAULT_YOUTUBE_CHANNELS = listOf(
            "UCUGfDbfRIx51kJGGHIFo8Rw", // Максим Кац (@Max_Katz)
            "UC101o-vQ2iOj9vr00JUlyKw", // Илья Варламов (@varlamov)
            "UCMCgOm8GZkHp8zJ6l7_hIuA", // вДудь (@vdud)
            "UCHnyfMqiRRG1u-2MsSQLbXA", // Veritasium (@veritasium)
            "UCDF_NIAEkcAUvzxe1DUzaQA", // Rozetked (@rozetked)
            "UCY03gpyR__MuJtBpoSyIGnw", // Droider (@DroiderMedia)
            "UCBJycsmduvYEL83R_U4JriQ"  // Marques Brownlee (@mkbhd)
        )

        val DEFAULT_MUSIC_QUERIES = listOf(
            "The Weeknd",
            "Daft Punk",
            "Billie Eilish",
            "Kendrick Lamar",
            "Taylor Swift",
            "Arctic Monkeys",
            "Dua Lipa",
            "Radiohead",
            "SZA",
            "Tame Impala"
        )

        fun isUcChannelId(raw: String?): Boolean {
            val clean = raw?.trim().orEmpty()
            return clean.startsWith("UC") && clean.length >= 20 &&
                clean.all { it.isLetterOrDigit() || it == '_' || it == '-' }
        }

        fun sanitizeRegion(raw: String?): String {
            val clean = raw?.trim()?.uppercase().orEmpty()
            return if (clean.length == 2 && clean.all { it in 'A'..'Z' }) clean else DEFAULT_REGION
        }
    }
}

class CoverConfigStorage private constructor(
    private val privateDirProvider: () -> File,
    private val dropInDirProvider: () -> File?
) {
    constructor(privateDir: File, dropInDir: File? = null) : this({ privateDir }, { dropInDir })

    private val privateDir: File by lazy(privateDirProvider)
    private val dropInDir: File? get() = runCatching { dropInDirProvider() }.getOrNull()
    data class ImportResult(
        val imported: Boolean,
        val hasTmdbKey: Boolean,
        val hasYoutubeKey: Boolean,
        val channelCount: Int,
        val musicQueryCount: Int,
        val invalidOrUnreadable: Boolean = false
    )

    private val configFile: File get() = File(privateDir, CONFIG_FILENAME)

    fun load(): CoverConfig {
        val file = configFile
        if (!file.isFile || file.length() <= 0L || file.length() > MAX_CONFIG_BYTES) {
            return CoverConfig()
        }
        return try {
            decode(file.readText(StandardCharsets.UTF_8)) ?: CoverConfig()
        } catch (_: Throwable) {
            CoverConfig()
        }
    }

    fun save(config: CoverConfig): Boolean {
        val clean = config.sanitized
        return try {
            if (!privateDir.exists() && !privateDir.mkdirs()) return false
            val encoded = encode(clean)
            val bytes = encoded.toByteArray(StandardCharsets.UTF_8)
            if (bytes.size > MAX_CONFIG_BYTES) return false
            val tmp = File(privateDir, "$CONFIG_FILENAME.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(configFile)) {
                tmp.copyTo(configFile, overwrite = true)
                tmp.delete()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun importFromDropIn(): ImportResult {
        val current = load()
        val dir = dropInDir ?: return ImportResult(
            imported = false,
            hasTmdbKey = current.tmdbApiKey.isNotBlank(),
            hasYoutubeKey = current.youtubeApiKey.isNotBlank(),
            channelCount = current.youtubeChannels.size,
            musicQueryCount = current.musicQueries.size
        )
        val candidate = File(dir, DROPIN_FILENAME)
        if (!candidate.isFile || candidate.length() <= 0L || candidate.length() > MAX_CONFIG_BYTES) {
            return ImportResult(
                imported = false,
                hasTmdbKey = current.tmdbApiKey.isNotBlank(),
                hasYoutubeKey = current.youtubeApiKey.isNotBlank(),
                channelCount = current.youtubeChannels.size,
                musicQueryCount = current.musicQueries.size,
                invalidOrUnreadable = candidate.exists()
            )
        }
        val parsed = try {
            decodePartial(candidate.readText(StandardCharsets.UTF_8), current)
        } catch (_: Throwable) {
            null
        } ?: return ImportResult(
            imported = false,
            hasTmdbKey = current.tmdbApiKey.isNotBlank(),
            hasYoutubeKey = current.youtubeApiKey.isNotBlank(),
            channelCount = current.youtubeChannels.size,
            musicQueryCount = current.musicQueries.size,
            invalidOrUnreadable = true
        )
        val saved = save(parsed)
        return ImportResult(
            imported = saved,
            hasTmdbKey = parsed.tmdbApiKey.isNotBlank(),
            hasYoutubeKey = parsed.youtubeApiKey.isNotBlank(),
            channelCount = parsed.youtubeChannels.size,
            musicQueryCount = parsed.musicQueries.size,
            invalidOrUnreadable = !saved
        )
    }

    fun ensureSampleTemplate() {
        val dir = dropInDir ?: return
        try {
            if (!dir.exists() && !dir.mkdirs()) return
            val dropIn = File(dir, DROPIN_FILENAME)
            val sample = File(dir, SAMPLE_FILENAME)
            if (dropIn.exists() || sample.exists()) return
            val template = linkedMapOf<String, Any?>(
                "tmdbEnabled" to true,
                "youtubeEnabled" to true,
                "musicEnabled" to true,
                "tmdbApiKey" to "",
                "youtubeApiKey" to "",
                "youtubeChannels" to CoverConfig.DEFAULT_YOUTUBE_CHANNELS,
                "musicQueries" to CoverConfig.DEFAULT_MUSIC_QUERIES,
                "region" to CoverConfig.DEFAULT_REGION,
                "refreshHours" to CoverConfig.DEFAULT_REFRESH_HOURS
            )
            sample.writeText(JsonCodec.stringify(template, pretty = true), StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            // Non-fatal template helper
        }
    }

    private fun encode(config: CoverConfig): String {
        val map = linkedMapOf<String, Any?>(
            "tmdbEnabled" to config.tmdbEnabled,
            "youtubeEnabled" to config.youtubeEnabled,
            "musicEnabled" to config.musicEnabled,
            "tmdbApiKey" to config.tmdbApiKey,
            "youtubeApiKey" to config.youtubeApiKey,
            "youtubeChannels" to config.youtubeChannels,
            "musicQueries" to config.musicQueries,
            "region" to config.region,
            "refreshHours" to config.refreshHours
        )
        return JsonCodec.stringify(map, pretty = true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun decode(raw: String): CoverConfig? = decodePartial(raw, CoverConfig())

    @Suppress("UNCHECKED_CAST")
    private fun decodePartial(raw: String, base: CoverConfig): CoverConfig? {
        val obj = JsonCodec.parse(raw) as? Map<String, Any?> ?: return null
        val tmdbKey = (obj["tmdbApiKey"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: base.tmdbApiKey
        val ytKey = (obj["youtubeApiKey"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: base.youtubeApiKey
        val channels = (obj["youtubeChannels"] as? List<Any?>)
            ?.mapNotNull { it as? String }
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?: base.youtubeChannels
        val musicQueries = (obj["musicQueries"] as? List<Any?>)
            ?.mapNotNull { it as? String }
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?: base.musicQueries
        return CoverConfig(
            tmdbEnabled = obj["tmdbEnabled"] as? Boolean ?: base.tmdbEnabled,
            youtubeEnabled = obj["youtubeEnabled"] as? Boolean ?: base.youtubeEnabled,
            musicEnabled = obj["musicEnabled"] as? Boolean ?: base.musicEnabled,
            tmdbApiKey = tmdbKey,
            youtubeApiKey = ytKey,
            youtubeChannels = channels,
            musicQueries = musicQueries,
            region = (obj["region"] as? String) ?: base.region,
            refreshHours = (obj["refreshHours"] as? Number)?.toInt() ?: base.refreshHours
        ).sanitized
    }

    companion object {
        private const val DIR_NAME = "covers"
        const val CONFIG_FILENAME = "config.json"
        const val DROPIN_FILENAME = "covers.json"
        const val SAMPLE_FILENAME = "covers.sample.json"
        private const val MAX_CONFIG_BYTES = 64 * 1024

        fun fromContext(context: Context): CoverConfigStorage = CoverConfigStorage(
            { File(context.filesDir, DIR_NAME) },
            { context.getExternalFilesDir(DIR_NAME) }
        )
    }
}
