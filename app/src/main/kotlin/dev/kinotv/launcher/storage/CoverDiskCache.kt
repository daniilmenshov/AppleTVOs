package dev.kinotv.launcher.storage

import android.content.Context
import android.graphics.Bitmap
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
    val height: Int = 0,
    val contentVersion: String = ""
)

data class CachedFeed(
    val fetchedAtMs: Long,
    val items: List<CachedCoverEntry>
)

data class ValidatedCoverFile(
    val file: File,
    val contentVersion: String
)

/**
 * Bounded 40 MiB atomic disk LRU cache for dynamic cover feeds and validated image files (M6.11b/M6.11g).
 * Uses BitmapFactory inJustDecodeBounds and streaming SHA-256 content versioning before atomic rename
 * so corrupted or tiny payloads never enter the cache. Evicts least-recently-touched unprotected
 * `img_*.img` files when exceeding [maxBytes] without deleting displayed/transitioning files.
 */
class CoverDiskCache private constructor(
    private val rootProvider: () -> File,
    val maxBytes: Long
) {
    constructor(rootDir: File, maxBytes: Long = MAX_BYTES) : this({ rootDir }, maxBytes)

    val rootDir: File by lazy(rootProvider)
    private val lock = Any()
    private val fileVersions = HashMap<String, Pair<Long, String>>()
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
                val contentVersion = (map["contentVersion"] as? String).orEmpty()
                CachedCoverEntry(id, url, fileName, aspect, attribution, width, height, contentVersion)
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
                        "height" to item.height,
                        "contentVersion" to item.contentVersion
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
     * Validates image dimensions & byte size, computes streaming SHA-256 content version,
     * protects displayed/transitioning files during LRU eviction, and atomically promotes [tmpFile].
     * Returns null and deletes [tmpFile] if validation fails or protected files prevent fitting within [maxBytes].
     */
    fun commitDownloadedImageDetailed(
        tmpFile: File,
        targetFileName: String,
        minWidth: Int = 320,
        minHeight: Int = 180,
        protectedFileNames: Set<String> = emptySet(),
        requireWidescreen16x9: Boolean = false
    ): ValidatedCoverFile? = synchronized(lock) {
        val safeName = sanitizeFileName(targetFileName) ?: run {
            tmpFile.delete()
            return null
        }
        try {
            val newLen = tmpFile.length()
            if (!tmpFile.isFile || newLen !in 1L..MAX_IMAGE_BYTES) {
                tmpFile.delete()
                return null
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmpFile.absolutePath, bounds)
            if (bounds.outWidth < minWidth || bounds.outHeight < minHeight) {
                tmpFile.delete()
                return null
            }
            if (requireWidescreen16x9 && !isCleanWidescreen16x9(tmpFile, bounds.outWidth, bounds.outHeight)) {
                tmpFile.delete()
                return null
            }
            val version = sha256FilePrefix(tmpFile) ?: run {
                tmpFile.delete()
                return null
            }
            if (!ensureDir()) {
                tmpFile.delete()
                return null
            }

            val images = rootDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("img_") && it.name.endsWith(".img") }
                ?.sortedBy { it.lastModified() }
                .orEmpty()
            val protectedTotal = images
                .filter { it.name in protectedFileNames && it.name != safeName }
                .sumOf { it.length() } + newLen
            if (protectedTotal > maxBytes) {
                tmpFile.delete()
                return null
            }

            val existingTarget = images.firstOrNull { it.name == safeName }
            var totalAfterReplace = images.sumOf { it.length() } - (existingTarget?.length() ?: 0L) + newLen
            for (file in images) {
                if (totalAfterReplace <= maxBytes) break
                if (file.name == safeName || file.name in protectedFileNames) continue
                val len = file.length()
                if (file.delete()) {
                    fileVersions.remove(file.name)
                    totalAfterReplace -= len
                }
            }
            if (totalAfterReplace > maxBytes) {
                tmpFile.delete()
                cachedImageBytes = imageBytesLocked()
                return null
            }

            val target = File(rootDir, safeName)
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
            if (!target.isFile) {
                cachedImageBytes = imageBytesLocked()
                return null
            }
            target.setLastModified(System.currentTimeMillis())
            fileVersions[safeName] = target.length() to version
            cachedImageBytes = totalAfterReplace
            return ValidatedCoverFile(target, version)
        } catch (_: Throwable) {
            tmpFile.delete()
            cachedImageBytes = imageBytesLocked()
            return null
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
    ): File? = commitDownloadedImageDetailed(tmpFile, targetFileName, minWidth, minHeight)?.file

    fun getValidImageFile(fileName: String): File? = synchronized(lock) {
        val safeName = sanitizeFileName(fileName) ?: return null
        val file = File(rootDir, safeName)
        if (!file.isFile || file.length() <= 0L) {
            fileVersions.remove(safeName)
            return null
        }
        file.setLastModified(System.currentTimeMillis())
        return file
    }

    fun getValidImageWithVersion(
        fileName: String,
        touchLru: Boolean = false,
        verifyBytes: Boolean = false
    ): ValidatedCoverFile? = synchronized(lock) {
        val safeName = sanitizeFileName(fileName) ?: return null
        val file = File(rootDir, safeName)
        val len = file.length()
        if (!file.isFile || len <= 0L) {
            fileVersions.remove(safeName)
            return null
        }
        val cached = fileVersions[safeName]
        val version = if (!verifyBytes && cached != null && cached.first == len) {
            cached.second
        } else {
            sha256FilePrefix(file)?.also { fileVersions[safeName] = len to it } ?: return null
        }
        if (touchLru) {
            file.setLastModified(System.currentTimeMillis())
        }
        return ValidatedCoverFile(file, version)
    }

    fun canFitAnotherImage(protectedFileNames: Set<String>, minHeadroomBytes: Long = 1L): Boolean = synchronized(lock) {
        val images = rootDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("img_") && it.name.endsWith(".img") }
            .orEmpty()
        val protectedSum = images
            .filter { it.name in protectedFileNames }
            .sumOf { it.length() }
        protectedSum + minHeadroomBytes <= maxBytes
    }

    fun deleteCorruptFile(fileName: String) = synchronized(lock) {
        val safeName = sanitizeFileName(fileName) ?: return
        val file = File(rootDir, safeName)
        if (file.exists()) file.delete()
        fileVersions.remove(safeName)
        cachedImageBytes = imageBytesLocked()
    }

    fun totalImageBytes(): Long = cachedImageBytes

    fun evictToBudget(protectedFileNames: Set<String> = emptySet()) = synchronized(lock) {
        evictToBudgetLocked(protectedFileNames)
    }

    private fun evictToBudgetLocked(protectedFileNames: Set<String>) {
        val images = rootDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("img_") && it.name.endsWith(".img") }
            ?.sortedBy { it.lastModified() }
            ?: return
        var total = images.sumOf { it.length() }
        for (file in images) {
            if (total <= maxBytes) break
            if (file.name in protectedFileNames) continue
            val len = file.length()
            if (file.delete()) {
                fileVersions.remove(file.name)
                total -= len
            }
        }
        cachedImageBytes = total
    }

    fun clearAll() = synchronized(lock) {
        fileVersions.clear()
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
            return formatPrefix(digest)
        }

        internal fun sha256FilePrefix(file: File): String? {
            if (!file.isFile || file.length() <= 0L) return null
            return try {
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(8 * 1024)
                file.inputStream().use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        md.update(buf, 0, read)
                    }
                }
                formatPrefix(md.digest())
            } catch (_: Throwable) {
                null
            }
        }

        private fun formatPrefix(digest: ByteArray): String {
            val sb = StringBuilder(24)
            for (i in 0 until 12) {
                val b = digest[i].toInt() and 0xFF
                sb.append(HEX[b ushr 4]).append(HEX[b and 0x0F])
            }
            return sb.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()

        private const val MIN_WIDESCREEN_RATIO = 1.58f
        private const val MAX_WIDESCREEN_RATIO = 1.95f

        /**
         * Validates that a downloaded WIDESCREEN_16_9 cover has true landscape 16:9 geometry
         * and does not contain vertical Shorts black pillarboxes or 4:3 black letterbox bars.
         * Decodes a tiny downsampled RGB_565 bitmap (~160×90) off-UI and recycles immediately.
         */
        internal fun isCleanWidescreen16x9(file: File, outWidth: Int, outHeight: Int): Boolean {
            if (outWidth <= 0 || outHeight <= 0) return false
            val ratio = outWidth.toFloat() / outHeight.toFloat()
            if (ratio < MIN_WIDESCREEN_RATIO || ratio > MAX_WIDESCREEN_RATIO) return false

            var sample = 1
            while (outWidth / (sample * 2) >= 160 && outHeight / (sample * 2) >= 90) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = try {
                BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (_: Throwable) {
                null
            } ?: return false
            return try {
                !hasBlackPillarboxOrLetterbox(bmp)
            } finally {
                bmp.recycle()
            }
        }

        private data class StripStats(
            val nearBlackFrac: Float,
            val brightFrac: Float,
            val meanLuma: Float,
            val mad: Float
        )

        private fun measureStrip(bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): StripStats {
            val sx0 = x0.coerceIn(0, bmp.width - 1)
            val sy0 = y0.coerceIn(0, bmp.height - 1)
            val sx1 = x1.coerceIn(sx0 + 1, bmp.width)
            val sy1 = y1.coerceIn(sy0 + 1, bmp.height)
            val stepX = ((sx1 - sx0) / 24).coerceAtLeast(1)
            val stepY = ((sy1 - sy0) / 24).coerceAtLeast(1)

            var count = 0
            var nearBlack = 0
            var bright = 0
            var sumLuma = 0L
            val lumas = IntArray((((sx1 - sx0 + stepX - 1) / stepX) * ((sy1 - sy0 + stepY - 1) / stepY)).coerceAtLeast(1))

            var y = sy0
            while (y < sy1) {
                var x = sx0
                while (x < sx1) {
                    val c = bmp.getPixel(x, y)
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    val maxC = maxOf(r, maxOf(g, b))
                    val luma = (r * 77 + g * 150 + b * 29) ushr 8
                    if (maxC <= 18) nearBlack++
                    if (luma >= 40) bright++
                    sumLuma += luma
                    if (count < lumas.size) lumas[count] = luma
                    count++
                    x += stepX
                }
                y += stepY
            }
            if (count == 0) return StripStats(0f, 0f, 0f, 0f)
            val mean = sumLuma.toFloat() / count.toFloat()
            val sampleCount = minOf(count, lumas.size)
            var madSum = 0f
            for (i in 0 until sampleCount) {
                madSum += kotlin.math.abs(lumas[i] - mean)
            }
            return StripStats(
                nearBlackFrac = nearBlack.toFloat() / count.toFloat(),
                brightFrac = bright.toFloat() / count.toFloat(),
                meanLuma = mean,
                mad = madSum / sampleCount.toFloat()
            )
        }

        internal fun hasBlackPillarboxOrLetterbox(bmp: Bitmap): Boolean {
            val w = bmp.width
            val h = bmp.height
            if (w < 64 || h < 36) return false

            val marginX = 2.coerceAtMost(w / 20)
            val marginY = 2.coerceAtMost(h / 20)
            val yTop = (h * 0.10f).toInt().coerceAtLeast(marginY)
            val yBot = (h * 0.90f).toInt().coerceAtMost(h - marginY)

            // 1. Vertical black pillarbox bars on left & right (e.g., 9:16 YouTube Short inside 16:9 frame).
            val leftW = (w * 0.16f).toInt().coerceAtLeast(marginX + 2)
            val rightStart = (w * 0.84f).toInt().coerceAtMost(w - marginX - 2)
            val left = measureStrip(bmp, marginX, yTop, leftW, yBot)
            val right = measureStrip(bmp, rightStart, yTop, w - marginX, yBot)
            if (left.nearBlackFrac >= 0.95f && right.nearBlackFrac >= 0.95f && left.mad <= 5.0f && right.mad <= 5.0f) {
                val center = measureStrip(bmp, (w * 0.34f).toInt(), yTop, (w * 0.66f).toInt(), yBot)
                if (center.meanLuma >= 24f || center.brightFrac >= 0.12f) {
                    return true
                }
            }

            // 2. Horizontal black letterbox bars on top & bottom (e.g., 4:3 thumbnail with baked black bars).
            val xLeft = (w * 0.10f).toInt().coerceAtLeast(marginX)
            val xRight = (w * 0.90f).toInt().coerceAtMost(w - marginX)
            val topH = (h * 0.11f).toInt().coerceAtLeast(marginY + 2)
            val botStart = (h * 0.89f).toInt().coerceAtMost(h - marginY - 2)
            val top = measureStrip(bmp, xLeft, marginY, xRight, topH)
            val bottom = measureStrip(bmp, xLeft, botStart, xRight, h - marginY)
            if (top.nearBlackFrac >= 0.95f && bottom.nearBlackFrac >= 0.95f && top.mad <= 5.0f && bottom.mad <= 5.0f) {
                val middle = measureStrip(bmp, xLeft, (h * 0.22f).toInt(), xRight, (h * 0.78f).toInt())
                if (middle.meanLuma >= 24f || middle.brightFrac >= 0.12f) {
                    return true
                }
            }
            return false
        }
    }
}
