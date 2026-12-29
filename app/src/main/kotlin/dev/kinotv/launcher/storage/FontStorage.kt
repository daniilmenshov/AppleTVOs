package dev.kinotv.launcher.storage

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * Local zero-permission custom font loader (e.g., user-supplied SF Pro .otf/.ttf on Fire TV).
 * Proprietary font files live strictly on the device (`filesDir/fonts` or drop-in
 * `getExternalFilesDir("fonts")`) and are never committed to Git or bundled into the APK.
 */
object FontStorage {
    private const val DIR_NAME = "fonts"
    private const val META_FILE = "font_meta.txt"
    private const val MAX_FILE_BYTES = 16L * 1024L * 1024L
    private val ALLOWED_EXTENSIONS = setOf("ttf", "otf")
    private val SAFE_NAME = Regex("^[A-Za-z0-9._ -]{1,120}$")

    enum class FontWeightSlot(val slotFileStem: String, val weight: Int) {
        REGULAR("slot_regular", 400),
        MEDIUM("slot_medium", 500),
        SEMIBOLD("slot_semibold", 600),
        BOLD("slot_bold", 700),
        BASE("slot_base", 400)
    }

    data class FontSet(
        val displayName: String,
        val regular: Typeface,
        val medium: Typeface,
        val semibold: Typeface,
        val bold: Typeface
    )

    fun internalFontsDir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun dropInFontsDir(context: Context): File? = context.getExternalFilesDir(DIR_NAME)

    fun isAllowedFontFilename(name: String): Boolean {
        if (!SAFE_NAME.matches(name) || name.contains("..") || name.contains('/') || name.contains('\\')) {
            return false
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in ALLOWED_EXTENSIONS
    }

    fun classifyWeight(filename: String): FontWeightSlot {
        val lower = filename.substringBeforeLast('.').lowercase()
        return when {
            "semibold" in lower || "semi-bold" in lower || "semi_bold" in lower || "demibold" in lower || "demi-bold" in lower ->
                FontWeightSlot.SEMIBOLD
            "extrabold" in lower || "ultrabold" in lower || "black" in lower || "heavy" in lower ->
                FontWeightSlot.BOLD
            "bold" in lower -> FontWeightSlot.BOLD
            "medium" in lower -> FontWeightSlot.MEDIUM
            "regular" in lower || "normal" in lower || "book" in lower || "roman" in lower ->
                FontWeightSlot.REGULAR
            else -> FontWeightSlot.BASE
        }
    }

    fun deriveDisplayName(filename: String): String {
        val stem = filename.substringBeforeLast('.').trim()
        val compact = stem.lowercase().replace(Regex("[\\s_-]+"), "")
        if (compact.startsWith("sfpro")) return "SF Pro"
        if (compact.startsWith("sfcompact")) return "SF Compact"
        if (compact.startsWith("sanfrancisco")) return "San Francisco"
        val cleaned = stem
            .replace(Regex("(?i)[\\s_-]*(display|text|rounded|regular|medium|semibold|semi-bold|demibold|bold|normal|book|roman|variablefont.*|vf.*)$"), "")
            .replace(Regex("[_-]+"), " ")
            .trim()
        return cleaned.ifEmpty { stem }.take(32)
    }

    /**
     * Imports fonts placed in `Android/data/<pkg>/files/fonts/`.
     * Returns the display name if at least one valid TTF/OTF font was imported.
     */
    fun importFromDropIn(context: Context): String? {
        val dropIn = dropInFontsDir(context) ?: return null
        if (!dropIn.isDirectory) return null
        return importFromDirectory(context, dropIn)
    }

    fun importFromDirectory(context: Context, dir: File): String? {
        if (!dir.isDirectory) return null
        val candidates = dir.listFiles()
            ?.filter {
                it.isFile &&
                    it.length() in 1..MAX_FILE_BYTES &&
                    isAllowedFontFilename(it.name)
            }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
        if (candidates.isEmpty()) return null

        // Prefer matching family if both Display & Text sets are dropped in (e.g., SF-Pro-Text vs SF-Pro-Display)
        val selected = selectConsistentFamily(candidates)
        val destDir = internalFontsDir(context)
        if (!destDir.exists() && !destDir.mkdirs()) return null

        val staged = mutableListOf<Pair<FontWeightSlot, File>>()
        val createdTemps = mutableListOf<File>()
        try {
            var displayName: String? = null
            for (file in selected) {
                val slot = classifyWeight(file.name)
                if (staged.any { it.first == slot }) continue
                val ext = file.extension.lowercase()
                val tmp = File(destDir, "tmp_${slot.slotFileStem}.$ext")
                createdTemps.add(tmp)
                file.inputStream().use { input ->
                    copyBounded(input, tmp)
                }
                val tf = validateTypefaceFile(tmp)
                if (tf != null) {
                    staged.add(slot to tmp)
                    if (displayName == null) {
                        displayName = deriveDisplayName(file.name)
                    }
                } else {
                    tmp.delete()
                }
            }
            if (staged.isEmpty()) {
                createdTemps.forEach { it.delete() }
                return null
            }

            // Clear old slots before committing the new set (tmp_* files are preserved)
            clearFontFiles(destDir)
            for ((slot, tmp) in staged) {
                val ext = tmp.extension.lowercase()
                val target = File(destDir, "${slot.slotFileStem}.$ext")
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
            val finalName = displayName ?: "Custom"
            File(destDir, META_FILE).writeText(finalName, Charsets.UTF_8)
            return finalName
        } catch (_: Throwable) {
            createdTemps.forEach { it.delete() }
            return null
        }
    }

    fun importFromUri(context: Context, uri: Uri, displayNameHint: String? = null): String? {
        val resolver = context.contentResolver
        val resolvedName = displayNameHint?.takeIf { it.isNotBlank() }
            ?: queryDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "custom.ttf"
        return importFromStream(context, resolvedName) {
            try {
                resolver.openInputStream(uri)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun importFromStream(
        context: Context,
        fileName: String,
        openStream: () -> InputStream?
    ): String? {
        val safeName = fileName.trim().ifEmpty { "custom.ttf" }
        val ext = safeName.substringAfterLast('.', "").lowercase()
        if (ext !in ALLOWED_EXTENSIONS) return null
        if (safeName.contains("..") || safeName.contains('/') || safeName.contains('\\')) return null

        val destDir = internalFontsDir(context)
        if (!destDir.exists() && !destDir.mkdirs()) return null

        val slot = classifyWeight(safeName)
        val tmp = File(destDir, "tmp_${slot.slotFileStem}.$ext")
        return try {
            val copied = openStream()?.use { input ->
                copyBounded(input, tmp)
            } ?: false
            if (!copied || validateTypefaceFile(tmp) == null) {
                tmp.delete()
                return null
            }
            val displayName = deriveDisplayName(safeName)
            // Keep compatible slots from the same family; replace stale family if name differs
            val existingName = activeCustomFontName(context)
            if (existingName != null && !existingName.equals(displayName, ignoreCase = true)) {
                clearFontFiles(destDir)
            } else {
                // Remove previous file for the same slot regardless of extension
                destDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("${slot.slotFileStem}.") && f != tmp) f.delete()
                }
            }
            val target = File(destDir, "${slot.slotFileStem}.$ext")
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            File(destDir, META_FILE).writeText(displayName, Charsets.UTF_8)
            displayName
        } catch (_: Throwable) {
            tmp.delete()
            null
        }
    }

    fun activeCustomFontName(context: Context): String? {
        val dir = internalFontsDir(context)
        if (!dir.isDirectory) return null
        val hasSlot = dir.listFiles()?.any { f ->
            f.isFile && f.name.startsWith("slot_") && !f.name.endsWith(".tmp") &&
                f.extension.lowercase() in ALLOWED_EXTENSIONS
        } ?: false
        if (!hasSlot) return null
        val meta = File(dir, META_FILE)
        return if (meta.isFile) {
            try {
                meta.readText(Charsets.UTF_8).trim().ifEmpty { null }
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        } ?: "Custom"
    }

    fun loadCustomFontSet(context: Context): FontSet? {
        val dir = internalFontsDir(context)
        if (!dir.isDirectory) return null
        val files = dir.listFiles()
            ?.filter { f ->
                f.isFile &&
                    f.name.startsWith("slot_") &&
                    !f.name.endsWith(".tmp") &&
                    f.length() in 1..MAX_FILE_BYTES &&
                    f.extension.lowercase() in ALLOWED_EXTENSIONS
            }
            .orEmpty()
        if (files.isEmpty()) return null

        val loaded = HashMap<FontWeightSlot, Typeface>()
        for (f in files) {
            val slot = FontWeightSlot.entries.firstOrNull { f.name.startsWith("${it.slotFileStem}.") } ?: continue
            val tf = validateTypefaceFile(f) ?: continue
            loaded[slot] = tf
        }
        val base = loaded[FontWeightSlot.REGULAR]
            ?: loaded[FontWeightSlot.BASE]
            ?: loaded[FontWeightSlot.MEDIUM]
            ?: loaded[FontWeightSlot.SEMIBOLD]
            ?: loaded[FontWeightSlot.BOLD]
            ?: return null

        val regular = loaded[FontWeightSlot.REGULAR] ?: loaded[FontWeightSlot.BASE] ?: base
        val medium = loaded[FontWeightSlot.MEDIUM] ?: deriveWeight(regular, 500)
        val semibold = loaded[FontWeightSlot.SEMIBOLD] ?: deriveWeight(regular, 600)
        val bold = loaded[FontWeightSlot.BOLD] ?: deriveWeight(regular, 700)
        val name = activeCustomFontName(context) ?: "Custom"
        return FontSet(displayName = name, regular = regular, medium = medium, semibold = semibold, bold = bold)
    }

    fun resetToBuiltIn(context: Context) {
        val dir = internalFontsDir(context)
        if (!dir.isDirectory) return
        clearFontFiles(dir)
        File(dir, META_FILE).delete()
    }

    private fun selectConsistentFamily(files: List<File>): List<File> {
        val textFiles = files.filter { "text" in it.name.lowercase() }
        val displayFiles = files.filter { "display" in it.name.lowercase() }
        return when {
            textFiles.isNotEmpty() && displayFiles.isNotEmpty() -> {
                if (textFiles.size >= displayFiles.size) textFiles else displayFiles
            }
            displayFiles.isNotEmpty() -> displayFiles
            textFiles.isNotEmpty() -> textFiles
            else -> files
        }
    }

    private fun clearFontFiles(dir: File) {
        dir.listFiles()?.forEach { f ->
            if (f.isFile && !f.name.startsWith("tmp_") && (f.name.startsWith("slot_") || f.name == META_FILE)) {
                f.delete()
            }
        }
    }

    private fun copyBounded(input: InputStream, target: File): Boolean {
        var total = 0L
        val buf = ByteArray(8192)
        FileOutputStream(target).use { out ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_FILE_BYTES) return false
                out.write(buf, 0, read)
            }
            out.fd.sync()
        }
        return total > 0L
    }

    private fun hasValidFontHeader(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val header = ByteArray(4)
        val read = try {
            file.inputStream().use { it.read(header) }
        } catch (_: Throwable) {
            return false
        }
        if (read < 4) return false
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF
        val isTtf = b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00
        val isOtf = b0 == 0x4F && b1 == 0x54 && b2 == 0x54 && b3 == 0x4F // OTTO
        val isTrue = b0 == 0x74 && b1 == 0x72 && b2 == 0x75 && b3 == 0x65 // true
        val isTtc = b0 == 0x74 && b1 == 0x74 && b2 == 0x63 && b3 == 0x66 // ttcf
        return isTtf || isOtf || isTrue || isTtc
    }

    private fun validateTypefaceFile(file: File): Typeface? = try {
        if (!file.isFile || file.length() !in 1..MAX_FILE_BYTES || !hasValidFontHeader(file)) null
        else Typeface.createFromFile(file)
    } catch (_: Throwable) {
        null
    }

    private fun deriveWeight(base: Typeface, weight: Int): Typeface = try {
        Typeface.create(base, weight, false)
    } catch (_: Throwable) {
        if (weight >= 600) Typeface.create(base, Typeface.BOLD) else base
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Throwable) {
        null
    }
}
