package dev.kinotv.launcher.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.min

/**
 * Local bounded storage for custom user profile photos (256x256 JPEG center-crop).
 * Uses zero extra permissions: imports either from ACTION_OPEN_DOCUMENT Uri or from
 * app-scoped external drop-in folder (`getExternalFilesDir("avatars")`).
 */
object AvatarStorage {
    private const val DIR_NAME = "avatars"
    private const val TARGET_SIZE = 256
    private const val JPEG_QUALITY = 92
    private val SAFE_FILENAME = Regex("^[A-Za-z0-9._-]{1,80}$")
    private val SAFE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    private val cache = object : LruCache<String, Bitmap>(6) {}

    fun isSafeFilename(name: String): Boolean =
        SAFE_FILENAME.matches(name) && !name.contains("..")

    fun avatarDir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun loadBitmap(context: Context, avatarSpec: String?): Bitmap? {
        if (avatarSpec == null || !avatarSpec.startsWith("photo:")) return null
        val filename = avatarSpec.removePrefix("photo:")
        if (!isSafeFilename(filename)) return null
        synchronized(cache) {
            cache.get(filename)?.takeIf { !it.isRecycled }?.let { return it }
        }
        val file = File(avatarDir(context), filename)
        if (!file.isFile) return null
        val bmp = try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Throwable) {
            null
        } ?: return null
        synchronized(cache) {
            cache.put(filename, bmp)
        }
        return bmp
    }

    fun importFromUri(context: Context, profileId: String, uri: Uri): String? {
        val resolver = context.contentResolver
        return importFromStream(context, profileId) {
            try {
                resolver.openInputStream(uri)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun importLatestFromDropIn(context: Context, profileId: String): String? {
        val dir = context.getExternalFilesDir(DIR_NAME) ?: return null
        if (!dir.isDirectory) return null
        val candidate = dir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in SAFE_EXTENSIONS }
            ?.maxByOrNull { it.lastModified() }
            ?: return null
        return importFromStream(context, profileId) {
            try {
                candidate.inputStream()
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun importFromStream(
        context: Context,
        profileId: String,
        openStream: () -> InputStream?
    ): String? {
        // Pass 1: measure dimensions safely without allocating the full bitmap
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val pass1Ok = openStream()?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
            true
        } ?: false
        if (!pass1Ok || bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val minSide = min(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (minSide / (sample * 2) >= TARGET_SIZE) {
            sample *= 2
        }

        // Pass 2: decode downsampled bitmap
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = openStream()?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val square = centerCropAndScale(decoded, TARGET_SIZE)
        if (square !== decoded) {
            decoded.recycle()
        }

        val dir = avatarDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            return null
        }

        val safeId = profileId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24).ifEmpty { "p" }
        val filename = "custom_${safeId}_${System.currentTimeMillis()}.jpg"
        val tmpFile = File(dir, "$filename.tmp")
        val targetFile = File(dir, filename)
        return try {
            FileOutputStream(tmpFile).use { out ->
                if (!square.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    tmpFile.delete()
                    return null
                }
                out.fd.sync()
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            // Remove older photos for the same profile to keep storage bounded
            val prefix = "custom_${safeId}_"
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith(prefix) && f.name != filename) {
                    f.delete()
                    synchronized(cache) { cache.remove(f.name) }
                }
            }
            synchronized(cache) {
                cache.put(filename, square)
            }
            "photo:$filename"
        } catch (_: Throwable) {
            tmpFile.delete()
            null
        }
    }

    internal fun clearCacheForTest() {
        synchronized(cache) { cache.evictAll() }
    }

    private fun centerCropAndScale(src: Bitmap, size: Int): Bitmap {
        val w = src.width
        val h = src.height
        val side = min(w, h)
        val x = (w - side) / 2
        val y = (h - side) / 2
        val cropped = if (w == side && h == side) src else Bitmap.createBitmap(src, x, y, side, side)
        val scaled = if (cropped.width == size && cropped.height == size) {
            cropped
        } else {
            Bitmap.createScaledBitmap(cropped, size, size, true).also {
                if (cropped !== src) cropped.recycle()
            }
        }
        return scaled
    }
}
