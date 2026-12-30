package dev.kinotv.launcher.storage

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.kinotv.core.model.JsonCodec
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Local-only Aerial screensaver video catalog & validator (M6.11c).
 *
 * Videos live strictly in `filesDir/aerial/` (imported via picker) or
 * `getExternalFilesDir("aerial")` (drop-in on Fire TV Stick), completely separate from
 * the 40 MiB cover disk cache (`cacheDir/covers`). No bundled/unverified remote URLs.
 */
enum class AerialCategory(
    val key: String,
    val folderName: String,
    val labelKey: String
) {
    ALL("all", "", "aerial_cat_all"),
    CITIES("cities", "cities", "aerial_cat_cities"),
    OCEAN("ocean", "ocean", "aerial_cat_ocean"),
    MOUNTAINS("mountains", "mountains", "aerial_cat_mountains"),
    EARTH("earth", "earth", "aerial_cat_earth"),
    STATIC_ONLY("static", "", "aerial_cat_static");

    companion object {
        val CONTENT_CATEGORIES: List<AerialCategory> = listOf(CITIES, OCEAN, MOUNTAINS, EARTH)

        fun fromKey(key: String?): AerialCategory =
            entries.firstOrNull { it.key == key } ?: ALL

        fun fromFolderName(name: String?): AerialCategory? =
            CONTENT_CATEGORIES.firstOrNull { it.folderName.equals(name, ignoreCase = true) }

        fun next(current: AerialCategory): AerialCategory {
            val idx = entries.indexOf(current)
            return entries[(idx + 1) % entries.size]
        }
    }
}

data class AerialClip(
    val file: File,
    val category: AerialCategory,
    val title: String,
    val locationSubtitle: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long = 0L
)

data class AerialCatalog(val summary: AerialCatalogSummary, val clips: List<AerialClip>, val allClips: List<AerialClip>, val locale: String)

data class AerialCatalogSummary(
    val selectedCategory: AerialCategory = AerialCategory.ALL,
    val totalClipCount: Int = 0,
    val matchingClipCount: Int = 0,
    val totalBytes: Long = 0L,
    val countsByCategory: Map<AerialCategory, Int> = emptyMap()
)

object AerialVideoStorage {
    const val DIR_NAME = "aerial"
    const val CAPTIONS_FILE = "captions.json"
    private const val README_FILE = "README.txt"
    private const val PREFS_NAME = "kinotv_aerial_prefs"
    private const val KEY_CATEGORY = "aerial_category"
    private const val MAX_FILE_BYTES = 512L * 1024L * 1024L
    private const val COPY_BUFFER_BYTES = 64 * 1024

    private val ALLOWED_EXTENSIONS = setOf("mp4", "m4v", "mov")
    private val SAFE_FILENAME = Regex("^[A-Za-z0-9._ ()-]{1,128}$")

    private val CITY_TOKENS = listOf(
        "city", "cities", "dubai", "tokyo", "london", "ny", "nyc", "new_york", "newyork",
        "hk", "hongkong", "hong_kong", "sf", "san_francisco", "sanfrancisco", "paris",
        "la", "los_angeles", "losangeles", "seoul", "chicago", "berlin", "gorod"
    )
    private val OCEAN_TOKENS = listOf(
        "ocean", "sea", "underwater", "coral", "kelp", "whale", "dolphin", "coast",
        "beach", "wave", "reef", "jelly", "manta", "turtle", "shark", "palau", "tahiti",
        "hawaii", "okean", "more"
    )
    private val MOUNTAIN_TOKENS = listOf(
        "mountain", "mountains", "alps", "yosemite", "patagonia", "himalaya", "iceland",
        "canyon", "peak", "peaks", "valley", "glacier", "fjord", "desert", "dune",
        "scottish", "dolomites", "grand_canyon", "gory", "alpy"
    )
    private val EARTH_TOKENS = listOf(
        "earth", "space", "iss", "orbit", "aurora", "globe", "planet", "night",
        "horizon", "atmosphere", "earth_from_space", "zemlya", "orbita"
    )

    private data class CaptionOverride(
        val ru: String?,
        val de: String?,
        val category: AerialCategory?
    )

    fun internalDir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun dropInDir(context: Context): File? = context.getExternalFilesDir(DIR_NAME)

    fun getSelectedCategory(context: Context): AerialCategory {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AerialCategory.fromKey(prefs.getString(KEY_CATEGORY, AerialCategory.ALL.key))
    }

    fun setSelectedCategory(context: Context, category: AerialCategory) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CATEGORY, category.key).apply()
    }

    fun cycleCategory(context: Context): AerialCategory {
        val next = AerialCategory.next(getSelectedCategory(context))
        setSelectedCategory(context, next)
        return next
    }

    /**
     * Creates `aerial/{cities,ocean,mountains,earth}/` drop-in folders and a brief README.
     * Safe to invoke from a background thread; never throws.
     */
    fun ensureDropInStructure(context: Context) {
        try {
            val dropIn = dropInDir(context) ?: return
            ensureStructureIn(dropIn)
        } catch (_: Throwable) {
        }
    }

    fun ensureStructureIn(rootDir: File) {
        try {
            if (!rootDir.exists()) rootDir.mkdirs()
            for (cat in AerialCategory.CONTENT_CATEGORIES) {
                val sub = File(rootDir, cat.folderName)
                if (!sub.exists()) sub.mkdirs()
            }
            val readme = File(rootDir, README_FILE)
            if (!readme.exists()) {
                readme.writeText(
                    """
                    KinoTV Aerial Screensaver (H.264 1080p MP4, silent)
                    ---------------------------------------------------
                    Place your local permitted .mp4 / .m4v / .mov Aerial clips inside:
                      cities/     - Cityscapes
                      ocean/      - Ocean & underwater
                      mountains/  - Mountains & landscapes
                      earth/      - Earth from space

                    Optional captions.json in this folder:
                    {
                      "california_coast.mp4": {
                        "ru": "California Coast",
                        "de": "California Coast",
                        "category": "ocean"
                      }
                    }

                    These files are stored separately from the 40 MiB cover disk cache.
                    """.trimIndent() + "\n",
                    Charsets.UTF_8
                )
            }
        } catch (_: Throwable) {
        }
    }

    fun isAllowedVideoFilename(name: String): Boolean {
        if (name.isBlank() || name.startsWith(".") || name.startsWith("tmp_")) return false
        if (name.contains("..") || name.contains('/') || name.contains('\\')) return false
        if (!SAFE_FILENAME.matches(name)) return false
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in ALLOWED_EXTENSIONS
    }

    /**
     * Lightweight container sanity check: verifies the file is >= 16 bytes and contains
     * an ISO BMFF / QuickTime `ftyp` box header within the first 24 bytes.
     */
    fun isValidMp4Container(file: File): Boolean {
        if (!file.isFile) return false
        val len = file.length()
        if (len < 16L || len > MAX_FILE_BYTES) return false
        return try {
            val header = ByteArray(32)
            val read = RandomAccessFile(file, "r").use { raf ->
                raf.read(header)
            }
            if (read < 12) return false
            // Standard MP4/M4V/MOV places "ftyp" at offset 4..7; tolerate up to offset 20.
            var offset = 4
            while (offset + 4 <= read && offset <= 20) {
                if (header[offset] == 'f'.code.toByte() &&
                    header[offset + 1] == 't'.code.toByte() &&
                    header[offset + 2] == 'y'.code.toByte() &&
                    header[offset + 3] == 'p'.code.toByte()
                ) {
                    return true
                }
                offset++
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    fun classifyCategory(filename: String, parentFolderName: String? = null): AerialCategory {
        AerialCategory.fromFolderName(parentFolderName)?.let { return it }
        val lower = filename.substringBeforeLast('.').lowercase(Locale.ROOT)
        val parts = lower.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
        fun matches(tokens: List<String>): Boolean =
            tokens.any { t -> if (t.contains('_')) lower.contains(t) else t in parts || (t.length >= 4 && lower.contains(t)) }
        return when {
            matches(CITY_TOKENS) -> AerialCategory.CITIES
            matches(OCEAN_TOKENS) -> AerialCategory.OCEAN
            matches(MOUNTAIN_TOKENS) -> AerialCategory.MOUNTAINS
            matches(EARTH_TOKENS) -> AerialCategory.EARTH
            else -> AerialCategory.EARTH
        }
    }

    fun formatDisplayTitle(filename: String): String {
        val rawStem = filename.substringBeforeLast('.')
            .replace(Regex("[_-]+"), " ")
            .trim()
        val stripped = rawStem
            .replace(Regex("^\\d+[\\s.-]*"), "")
            .replace(Regex("^(?i)(cities|city|ocean|mountains|mountain|earth|aerial)\\s+"), "")
            .trim()
            .ifEmpty { rawStem }
        val titled = stripped
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                if (word.length <= 2 && word.all { it.isLetter() && it.isUpperCase() }) word
                else word.replaceFirstChar { ch -> ch.titlecase(Locale.getDefault()) }
            }
        return titled.take(44)
    }

    fun scanAllClips(context: Context, locale: String): List<AerialClip> =
        scanClips(
            internalDir = internalDir(context),
            dropInDir = dropInDir(context),
            selectedCategory = AerialCategory.ALL,
            locale = locale
        )

    fun scanClips(context: Context, selectedCategory: AerialCategory, locale: String): List<AerialClip> =
        scanClips(
            internalDir = internalDir(context),
            dropInDir = dropInDir(context),
            selectedCategory = selectedCategory,
            locale = locale
        )

    fun scanClips(
        internalDir: File,
        dropInDir: File?,
        selectedCategory: AerialCategory,
        locale: String
    ): List<AerialClip> {
        if (selectedCategory == AerialCategory.STATIC_ONLY) return emptyList()
        val all = collectValidClips(internalDir, dropInDir, locale)
        return when (selectedCategory) {
            AerialCategory.ALL -> all
            AerialCategory.STATIC_ONLY -> emptyList()
            else -> all.filter { it.category == selectedCategory }
        }
    }

    fun summary(context: Context, locale: String): AerialCatalogSummary =
        summaryFromDirs(
            internalDir = internalDir(context),
            dropInDir = dropInDir(context),
            selectedCategory = getSelectedCategory(context),
            locale = locale
        )

    fun summaryFromDirs(
        internalDir: File,
        dropInDir: File?,
        selectedCategory: AerialCategory,
        locale: String
    ): AerialCatalogSummary = catalogFromDirs(internalDir, dropInDir, selectedCategory, locale).summary

    fun catalogFromDirs(internalDir: File, dropInDir: File?, selectedCategory: AerialCategory, locale: String): AerialCatalog {
        val all = collectValidClips(internalDir, dropInDir, locale)
        val counts = LinkedHashMap<AerialCategory, Int>()
        var totalBytes = 0L
        for (clip in all) {
            counts[clip.category] = (counts[clip.category] ?: 0) + 1
            totalBytes += clip.sizeBytes
        }
        val matching = when (selectedCategory) {
            AerialCategory.ALL -> all.size
            AerialCategory.STATIC_ONLY -> 0
            else -> counts[selectedCategory] ?: 0
        }
        val summary = AerialCatalogSummary(
            selectedCategory = selectedCategory,
            totalClipCount = all.size,
            matchingClipCount = matching,
            totalBytes = totalBytes,
            countsByCategory = counts
        )
        val clips = when (selectedCategory) {
            AerialCategory.ALL -> all
            AerialCategory.STATIC_ONLY -> emptyList()
            else -> all.filter { it.category == selectedCategory }
        }
        return AerialCatalog(summary, clips, all, locale)
    }

    /**
     * Copies a user-picked video URI into `filesDir/aerial/<category>/` atomically with
     * size cap and `ftyp` MP4 container validation. Returns the imported file or null.
     */
    fun importFromUri(
        context: Context,
        uri: Uri,
        targetCategory: AerialCategory? = null,
        displayNameHint: String? = null
    ): File? {
        val rawName = displayNameHint?.takeIf { it.isNotBlank() }
            ?: queryDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "aerial_clip.mp4"
        return importFromStream(
            destRoot = internalDir(context),
            rawFilename = rawName,
            targetCategory = targetCategory
        ) {
            try {
                context.contentResolver.openInputStream(uri)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun importFromStream(
        destRoot: File,
        rawFilename: String,
        targetCategory: AerialCategory? = null,
        openStream: () -> InputStream?
    ): File? {
        val sanitized = sanitizeImportFilename(rawFilename)
        if (!isAllowedVideoFilename(sanitized)) return null
        val category = targetCategory?.takeIf { it in AerialCategory.CONTENT_CATEGORIES }
            ?: classifyCategory(sanitized)
        val destDir = File(destRoot, category.folderName)
        if (!destDir.exists() && !destDir.mkdirs()) return null
        val tmp = File(destDir, "tmp_${System.nanoTime()}_$sanitized")
        return try {
            val stream = openStream() ?: return null
            stream.use { input ->
                copyBounded(input, tmp)
            }
            if (!isValidMp4Container(tmp)) {
                tmp.delete()
                return null
            }
            val target = uniqueTargetFile(destDir, sanitized)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target
        } catch (_: Throwable) {
            tmp.delete()
            null
        }
    }

    fun importFromDropInCheck(context: Context, locale: String): Int =
        scanAllClips(context, locale).size

    private fun collectValidClips(
        internalDir: File,
        dropInDir: File?,
        locale: String
    ): List<AerialClip> {
        val captions = LinkedHashMap<String, CaptionOverride>()
        dropInDir?.let { captions.putAll(readCaptions(File(it, CAPTIONS_FILE))) }
        captions.putAll(readCaptions(File(internalDir, CAPTIONS_FILE)))

        val dedup = LinkedHashMap<String, AerialClip>()
        val roots = listOfNotNull(internalDir, dropInDir)
        for (root in roots) {
            if (!root.isDirectory) continue
            val candidates = ArrayList<Pair<File, String?>>()
            root.listFiles()?.forEach { child ->
                if (child.isFile) {
                    candidates.add(child to null)
                } else if (child.isDirectory && AerialCategory.fromFolderName(child.name) != null) {
                    child.listFiles()?.forEach { nested ->
                        if (nested.isFile) candidates.add(nested to child.name)
                    }
                }
            }
            for ((file, folderName) in candidates) {
                if (!isAllowedVideoFilename(file.name)) continue
                if (!isValidMp4Container(file)) continue
                val size = file.length()
                val dedupKey = "${file.name.lowercase(Locale.ROOT)}:$size"
                if (dedup.containsKey(dedupKey)) continue
                val override = captions[file.name] ?: captions[file.name.lowercase(Locale.ROOT)]
                val category = override?.category ?: classifyCategory(file.name, folderName)
                val defaultTitle = formatDisplayTitle(file.name)
                val localizedCaption = when (locale.lowercase(Locale.ROOT)) {
                    "de" -> override?.de?.takeIf { it.isNotBlank() } ?: override?.ru?.takeIf { it.isNotBlank() }
                    else -> override?.ru?.takeIf { it.isNotBlank() } ?: override?.de?.takeIf { it.isNotBlank() }
                }
                dedup[dedupKey] = AerialClip(
                    file = file,
                    category = category,
                    title = defaultTitle,
                    locationSubtitle = localizedCaption,
                    sizeBytes = size,
                    lastModifiedMs = file.lastModified()
                )
            }
        }
        return dedup.values.sortedBy { it.file.name.lowercase(Locale.ROOT) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun readCaptions(file: File): Map<String, CaptionOverride> {
        if (!file.isFile || file.length() <= 0L || file.length() > 256L * 1024L) return emptyMap()
        return try {
            val parsed = JsonCodec.parse(file.readText(Charsets.UTF_8)) as? Map<String, Any?> ?: return emptyMap()
            val out = LinkedHashMap<String, CaptionOverride>()
            for ((key, value) in parsed) {
                val entry = value as? Map<String, Any?> ?: continue
                val ru = (entry["ru"] as? String)?.trim()?.take(80)
                val de = (entry["de"] as? String)?.trim()?.take(80)
                val catKey = (entry["category"] as? String)?.trim()?.lowercase(Locale.ROOT)
                val cat = AerialCategory.fromFolderName(catKey)
                val ov = CaptionOverride(ru, de, cat)
                out[key] = ov
                out[key.lowercase(Locale.ROOT)] = ov
            }
            out
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun sanitizeImportFilename(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val ext = base.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val stem = if (ext in ALLOWED_EXTENSIONS) base.substringBeforeLast('.') else base
        val cleanStem = stem.replace(Regex("[^A-Za-z0-9._ ()-]+"), "_")
            .replace("..", "_")
            .trim('_', ' ', '.')
            .ifEmpty { "aerial_clip" }
            .take(100)
        val finalExt = if (ext in ALLOWED_EXTENSIONS) ext else "mp4"
        return "$cleanStem.$finalExt"
    }

    private fun uniqueTargetFile(dir: File, filename: String): File {
        val direct = File(dir, filename)
        if (!direct.exists()) return direct
        val stem = filename.substringBeforeLast('.')
        val ext = filename.substringAfterLast('.')
        for (idx in 1..99) {
            val candidate = File(dir, "${stem}_$idx.$ext")
            if (!candidate.exists()) return candidate
        }
        return File(dir, "${stem}_${System.currentTimeMillis()}.$ext")
    }

    private fun copyBounded(input: InputStream, dest: File) {
        var total = 0L
        val buf = ByteArray(COPY_BUFFER_BYTES)
        FileOutputStream(dest).use { out ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_FILE_BYTES) {
                    throw IllegalArgumentException("aerial_file_too_large")
                }
                out.write(buf, 0, read)
            }
            out.flush()
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }
}
