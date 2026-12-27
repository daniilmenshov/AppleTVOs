package dev.kinotv.launcher.system

import android.util.Log

/**
 * Privacy-safe logging wrapper stripping PIN codes, passwords, tokens, and personal file URIs/paths (T30).
 */
object PrivacyLog {
    private val PIN_PATTERN = Regex("(?i)(pin|code|код)\\s*[:=]?\\s*([0-9][0-9\\s]{2,7}[0-9])")
    private val SECRET_PATTERN = Regex("(?i)(password|passwd|secret|token|cookie|пароль)\\s*[:=]\\s*\\S+")
    private val URI_PATTERN = Regex("(?i)(file|content)://\\S+")
    private val PATH_PATTERN = Regex("(?:/[A-Za-z0-9._-]+){3,}")

    fun sanitize(message: String): String {
        var clean = message
        clean = PIN_PATTERN.replace(clean) { m -> "${m.groupValues[1]}=[REDACTED]" }
        clean = SECRET_PATTERN.replace(clean) { m -> "${m.groupValues[1]}=[REDACTED]" }
        clean = URI_PATTERN.replace(clean, "[URI_REDACTED]")
        clean = PATH_PATTERN.replace(clean, "[PATH_REDACTED]")
        return clean
    }

    fun i(tag: String, message: String) {
        safeLog { Log.i(tag, sanitize(message)) }
    }

    fun w(tag: String, message: String) {
        safeLog { Log.w(tag, sanitize(message)) }
    }

    fun e(tag: String, message: String) {
        safeLog { Log.e(tag, sanitize(message)) }
    }

    private inline fun safeLog(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
            // Ignored in pure JVM unit tests where android.util.Log is stubbed
        }
    }
}
