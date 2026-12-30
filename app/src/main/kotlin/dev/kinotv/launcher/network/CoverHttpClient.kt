package dev.kinotv.launcher.network

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

sealed interface HttpResult<out T> {
    data class Ok<T>(val value: T) : HttpResult<T>
    data class RateLimited(val retryAfterSec: Long) : HttpResult<Nothing>
    data class HttpError(val code: Int) : HttpResult<Nothing>
    data class NetworkError(val reason: String) : HttpResult<Nothing>
}

interface CoverHttpTransport {
    fun getText(url: String, headers: Map<String, String> = emptyMap()): HttpResult<String>
    fun downloadToFile(
        url: String,
        headers: Map<String, String> = emptyMap(),
        destTmp: File,
        maxBytes: Long
    ): HttpResult<Long>
}

/**
 * Minimal HTTPS-only HttpURLConnection client with strict timeouts, byte caps,
 * manual HTTPS redirect validation (up to 2 hops), and zero secret/URL logging.
 */
class HttpsCoverTransport(
    private val connectTimeoutMs: Int = 6_000,
    private val readTimeoutMs: Int = 8_000
) : CoverHttpTransport {

    override fun getText(url: String, headers: Map<String, String>): HttpResult<String> {
        return executeWithRedirects(url, headers) { conn ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            var total = 0
            conn.inputStream.use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_TEXT_BYTES) {
                        return@executeWithRedirects HttpResult.NetworkError("response_too_large")
                    }
                    out.write(buf, 0, read)
                }
            }
            HttpResult.Ok(String(out.toByteArray(), StandardCharsets.UTF_8))
        }
    }

    override fun downloadToFile(
        url: String,
        headers: Map<String, String>,
        destTmp: File,
        maxBytes: Long
    ): HttpResult<Long> {
        val result = executeWithRedirects(url, headers) { conn ->
            var total = 0L
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(destTmp).use { output ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            return@executeWithRedirects HttpResult.NetworkError("image_too_large")
                        }
                        output.write(buf, 0, read)
                    }
                }
            }
            if (total <= 0L) {
                HttpResult.NetworkError("empty_body")
            } else {
                HttpResult.Ok(total)
            }
        }
        if (result !is HttpResult.Ok && destTmp.exists()) {
            destTmp.delete()
        }
        return result
    }

    private fun <T> executeWithRedirects(
        initialUrl: String,
        headers: Map<String, String>,
        reader: (HttpURLConnection) -> HttpResult<T>
    ): HttpResult<T> {
        var currentUrl = initialUrl
        var hops = 0
        while (hops <= MAX_REDIRECTS) {
            if (!isHttpsUrl(currentUrl)) {
                return HttpResult.NetworkError("cleartext_blocked")
            }
            var conn: HttpURLConnection? = null
            try {
                val parsed = URL(currentUrl)
                conn = (parsed.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    useCaches = false
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("User-Agent", "KinoTV/5.6 (FireTV)")
                    for ((k, v) in headers) {
                        setRequestProperty(k, v)
                    }
                }
                val code = conn.responseCode
                when (code) {
                    in 200..299 -> return reader(conn)
                    301, 302, 303, 307, 308 -> {
                        val loc = conn.getHeaderField("Location")?.trim()
                        if (loc.isNullOrEmpty()) return HttpResult.HttpError(code)
                        val resolved = URL(parsed, loc).toString()
                        if (!isHttpsUrl(resolved)) {
                            return HttpResult.NetworkError("cleartext_blocked")
                        }
                        currentUrl = resolved
                        hops++
                    }
                    429 -> {
                        val retryAfter = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                        return HttpResult.RateLimited((retryAfter ?: DEFAULT_RETRY_AFTER_SEC).coerceIn(60L, 86_400L))
                    }
                    else -> return HttpResult.HttpError(code)
                }
            } catch (_: Throwable) {
                return HttpResult.NetworkError("io_error")
            } finally {
                conn?.disconnect()
            }
        }
        return HttpResult.NetworkError("too_many_redirects")
    }

    companion object {
        const val MAX_TEXT_BYTES = 512 * 1024
        private const val MAX_REDIRECTS = 2
        private const val DEFAULT_RETRY_AFTER_SEC = 900L

        fun isHttpsUrl(url: String): Boolean {
            if (!url.startsWith("https://", ignoreCase = true)) return false
            return try {
                val u = URL(url)
                u.protocol.equals("https", ignoreCase = true) && !u.host.isNullOrBlank()
            } catch (_: Throwable) {
                false
            }
        }
    }
}
