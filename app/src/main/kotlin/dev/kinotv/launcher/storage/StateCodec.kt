package dev.kinotv.launcher.storage

import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutJson
import dev.kinotv.core.model.LayoutValidationResult

object StateCodec {
    fun encode(layout: Layout): ByteArray =
        LayoutJson.encode(layout).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): LayoutValidationResult {
        if (bytes.size > Layout.MAX_JSON_BYTES) {
            return LayoutValidationResult.Invalid("File exceeds ${Layout.MAX_JSON_BYTES} bytes")
        }
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            return LayoutValidationResult.Invalid("Invalid UTF-8")
        }
        return LayoutJson.decodeAndValidate(text)
    }
}
