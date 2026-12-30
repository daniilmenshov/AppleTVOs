package dev.kinotv.launcher.storage

import android.content.Context
import android.graphics.BitmapFactory
import dev.kinotv.core.model.JsonCodec
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

enum class CoverAspect {
    WIDESCREEN_16_9,
    SQUARE_ALBUM
}

data class CachedCoverEntry(
    val id: String,
    val imageUrl: String,
    val fileName: String,
    val aspect: CoverAspect,
    val attribution: String,
    val width: Int = 0,
    val height: Int = 0
)

data class CachedFeed(
    val fetchedAtMs: Long,
    val items: List<CachedCoverEntry>
)

/**
 * Bounded 40 MiB atomic disk LRU cache for dynamic cover feeds and validated image files (M6.11b).
 * Uses BitmapFactory inJustDecodeBounds before atomic rename so corrupted or tiny payloads
 * never enter the cache. Evicts least-recently-touched `img_*.img` files when exceeding [maxBytes].
 */
class CoverDiskCache private constructor(
    private val rootProvider: () -> File,
    val maxBytes: Long
) {
    constructor(rootDir: File, maxBytes: Long = MAX_BYTES) : this({ rootDir }, maxBytes)

    val rootDir: File by lazy(rootProvider)
    private val lock = Any()
    @Volatile private var cachedImageBytes = 0L

    /** Run on a worker before reporting a pre-existing cache. */
    fun refreshImageBytes(): Long = synchronized(lock) {
        cachedImageBytes = imageBytesLocked()
        cachedImageBytes
    }

    private fun imageBytesLocked(): Long = rootDir.listFiles()
        ?.filter { it.isFile && it.name.startsWith("img_") && it.name.endsWith(".img") }
        ?.sumOf { it.length() } ?: 0L

    fun feedFileName(provider: String, profileId: String, locale: String, region: String): String =
        "feed_${sha256Prefix("$provider|$profileId|$locale|$region")}.json"

    fun imageFileName(imageUrl: String): String =
        "img_${sha256Prefix(imageUrl)}.img"

    fun newTempFile(tag: String): File {
        ensureDir()
        return File(rootDir, "tmp_${sha256Prefix("$tag|${System.nanoTime()}")}.tmp")
    }

    fun readFeed(feedKey: String): CachedFeed? = synchronized(lock) {
        val file = File(rootDir, sanitizeFileName(feedKey) ?: return null)
        if (!file.isFile || file.length() <= 0L || file.length() > MAX_FEED_BYTES) return null
        return try {
            val root = JsonCodec.parse(file.readText(StandardCharsets.UTF_8)) as? Map<*, *> ?: return null
            val fetchedAtMs = (root["fetchedAtMs"] as? Number)?.toLong() ?: return null
            val rawItems = root["items"] as? List<*> ?: return null
            val items = rawItems.mapNotNull { entry ->
                val map = entry as? Map<*, *> ?: return@mapNotNull null
                val id = map["id"] as? String ?: return@mapNotNull null
                val url = map["imageUrl"] as? String ?: return@mapNotNull null
                val fileName = sanitizeFileName(map["fileName"] as? String) ?: return@mapNotNull null
                val aspectRaw = map["aspect"] as? String ?: CoverAspect.WIDESCREEN_16_9.name
                val aspect = try {
                    CoverAspect.valueOf(aspectRaw)
                } catch (_: IllegalArgumentException) {
                    CoverAspect.WIDESCREEN_16_9
                }
                val attribution = (map["attribution"] as? String).orEmpty()
                val width = (map["width"] as? Number)?.toInt() ?: 0
                val height = (map["height"] as? Number)?.toInt() ?: 0
                CachedCoverEntry(id, url, fileName, aspect, attribution, width, height)
            }
            CachedFeed(fetchedAtMs, items)
        } catch (_: Throwable) {
            file.delete()
            null
        }
    }

    fun writeFeed(feedKey: String, feed: CachedFeed): Boolean = synchronized(lock) {
        val safeName = sanitizeFileName(feedKey) ?: return false
        return try {
            if (!ensureDir()) return false
            val payload = linkedMapOf<String, Any?>(
                "fetchedAtMs" to feed.fetchedAtMs,
                "items" to feed.items.map { item ->
                    linkedMapOf<String, Any?>(
                        "id" to item.id,
                        "imageUrl" to item.imageUrl,
                        "fileName" to item.fileName,
                        "aspect" to item.aspect.name,
                        "attribution" to item.attribution,
                        "width" to item.width,
                        "height" to item.height
                    )
                }
            )
            val bytes = JsonCodec.stringify(payload, pretty = false).toByteArray(StandardCharsets.UTF_8)
            if (bytes.size > MAX_FEED_BYTES) return false
            val target = File(rootDir, safeName)
            val tmp = File(rootDir, "$safeName.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Validates image dimensions & byte size, atomically promotes [tmpFile] to [targetFileName],
     * and enforces the LRU disk budget. Always cleans up [tmpFile] on rejection.
     */
    fun commitDownloadedImage(
        tmpFile: File,
        targetFileName: String,
        minWidth: Int = 320,
        minHeight: Int = 180
    ): File? = synchronized(lock) {
        val safeName = sanitizeFileName(targetFileName) ?: run {
            tmpFile.delete()
            return null
        }
        try {
            if (!tmpFile.isFile || tmpFile.length() !in 1L..MAX_IMAGE_BYTES) {
                tmpFile.delete()
                return null
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmpFile.absolutePath, bounds)
            if (bounds.outWidth < minWidth || bounds.outHeight < minHeight) {
                tmpFile.delete()
                return null
            }
            if (!ensureDir()) {
                tmpFile.delete()
                return null
            }
            val target = File(rootDir, safeName)
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
            target.setLastModified(System.currentTimeMillis())
            evictToBudgetLocked()
            return target.takeIf { it.isFile }
        } catch (_: Throwable) {
            tmpFile.delete()
            return null
        }
    }

    fun getValidImageFile(fileName: String): File? = synchronized(lock) {
        val safeName = sanitizeFileName(fileName) ?: return null
        val file = File(rootDir, safeName)
        if (!file.isFile || file.length() <= 0L) return null
        file.setLastModified(System.currentTimeMillis())
        return file
    }

    fun deleteCorruptFile(fileName: String) = synchronized(lock) {
        val safeName = sanitizeFileName(fileName) ?: return
        val file = File(rootDir, safeName)
        if (file.exists()) file.delete()
        cachedImageBytes = imageBytesLocked()
    }

    fun totalImageBytes(): Long = cachedImageBytes

    fun evictToBudget() = synchronized(lock) {
        evictToBudgetLocked()
    }

    private fun evictToBudgetLocked() {
        val images = rootDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("img_") && it.name.endsWith(".img") }
            ?.sortedBy { it.lastModified() }
            ?: return
        var total = images.sumOf { it.length() }
        for (file in images) {
            if (total <= maxBytes) break
            val len = file.length()
            if (file.delete()) {
                total -= len
            }
        }
        cachedImageBytes = total
    }

    fun clearAll() = synchronized(lock) {
        if (!rootDir.exists()) { cachedImageBytes = 0L; return@synchronized true }
        val files = rootDir.listFiles() ?: return@synchronized false
        val success = files.filter { it.isFile && (it.name.startsWith("img_") || it.name.startsWith("feed_") || it.name.startsWith("tmp_")) }
            .map { it.delete() }.all { it }
        cachedImageBytes = imageBytesLocked()
        success
    }

    private fun ensureDir(): Boolean = rootDir.exists() || rootDir.mkdirs()

    private fun sanitizeFileName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (!SAFE_FILENAME.matches(raw) || raw.contains("..")) return null
        return raw
    }

    companion object {
        const val MAX_BYTES = 40L * 1024L * 1024L
        const val MAX_IMAGE_BYTES = 4L * 1024L * 1024L
        private const val MAX_FEED_BYTES = 512 * 1024
        private val SAFE_FILENAME = Regex("^[A-Za-z0-9._-]{1,120}$")

        fun fromContext(context: Context): CoverDiskCache =
            CoverDiskCache({ File(context.cacheDir, "covers_lru") }, MAX_BYTES)

        internal fun sha256Prefix(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(24)
            for (i in 0 until 12) {
                val b = digest[i].toInt() and 0xFF
                sb.append(HEX[b ushr 4]).append(HEX[b and 0x0F])
            }
            return sb.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
