package dev.kinotv.core.model

import java.nio.charset.StandardCharsets

data class Appearance(
    val highContrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val reduceTransparency: Boolean = false,
    val fontScale: Float = 1.0f,
    val overscan: Int = 0,
    val idleSeconds: Int = DEFAULT_IDLE_SECONDS
) {
    val effectiveFontScale: Float get() = fontScale.coerceIn(1.0f, 1.25f)

    companion object {
        const val DEFAULT_IDLE_SECONDS = 180
        val ALLOWED_OVERSCAN = setOf(0, 3, 5)
    }
}

data class Features(
    val receiver: Boolean = false,
    val photoSync: Boolean = false,
    val profiles: Boolean = false,
    val recents: Boolean = false,
    val receiverMode: String = if (receiver) "visible" else "off"
)

data class Layout(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val onboarded: Boolean = false,
    val locale: String = DEFAULT_LOCALE,
    val activeProfile: String = DEFAULT_PROFILE_ID,
    val profiles: List<Profile>,
    val appearance: Appearance = Appearance(),
    val features: Features = Features()
) {
    fun currentProfile(): Profile =
        profiles.firstOrNull { it.id == activeProfile } ?: profiles.first()

    fun updateCurrentProfile(transform: (Profile) -> Profile): Layout {
        val targetId = currentProfile().id
        return copy(
            profiles = profiles.map { p -> if (p.id == targetId) transform(p) else p }
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_JSON_BYTES = 256 * 1024
        const val MAX_PROFILES = 6
        const val DEFAULT_LOCALE = "ru"
        const val DEFAULT_PROFILE_ID = "home"
        const val DEFAULT_PROFILE_TITLE_RU = "Дом"
        const val DEFAULT_PROFILE_TITLE_DE = "Zuhause"
        const val PREVIEW_FOLDER_TITLE_RU = "Кино и видео"
        const val PREVIEW_FOLDER_TITLE_DE = "Kino & Video"
        val ALLOWED_LOCALES = setOf("ru", "de")

        fun defaultProfileTitle(locale: String): String =
            if (locale == "de") DEFAULT_PROFILE_TITLE_DE else DEFAULT_PROFILE_TITLE_RU

        fun defaultPreviewFolderTitle(locale: String): String =
            if (locale == "de") PREVIEW_FOLDER_TITLE_DE else PREVIEW_FOLDER_TITLE_RU

        val BUILTIN_WALLPAPERS = listOf(
            "builtin:mountain",
            "builtin:ocean",
            "builtin:dusk",
            "builtin:midnight"
        )

        fun defaultPins(): List<ItemId?> = listOf(
            ItemId.app("com.netflix.ninja"),
            ItemId.app("com.amazon.firetv.youtube"),
            ItemId.app("com.amazon.cloud9"),
            ItemId.LOCAL_RECEIVER,
            ItemId.app("com.amazon.venezia"),
            ItemId.LOCAL_SETTINGS
        )

        fun safeDefault(locale: String = DEFAULT_LOCALE, onboarded: Boolean = false): Layout {
            val safeLocale = if (locale in ALLOWED_LOCALES) locale else DEFAULT_LOCALE
            val title = defaultProfileTitle(safeLocale)
            return Layout(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                onboarded = onboarded,
                locale = safeLocale,
                activeProfile = DEFAULT_PROFILE_ID,
                profiles = listOf(
                    Profile(
                        id = DEFAULT_PROFILE_ID,
                        title = title,
                        pins = defaultPins(),
                        folders = emptyList(),
                        hidden = emptyList(),
                        recent = emptyList(),
                        wallpaper = Profile.DEFAULT_WALLPAPER,
                        lastFocus = null
                    )
                ),
                appearance = Appearance(),
                features = Features()
            )
        }
    }
}

sealed interface LayoutValidationResult {
    data class Valid(val layout: Layout) : LayoutValidationResult
    data class FutureSchema(val schemaVersion: Int) : LayoutValidationResult
    data class Invalid(val reason: String) : LayoutValidationResult
}

object LayoutValidator {
    fun validate(layout: Layout): LayoutValidationResult {
        if (layout.schemaVersion > Layout.CURRENT_SCHEMA_VERSION) {
            return LayoutValidationResult.FutureSchema(layout.schemaVersion)
        }
        if (layout.schemaVersion < 1) {
            return LayoutValidationResult.Invalid("schemaVersion must be >= 1")
        }
        if (layout.locale !in Layout.ALLOWED_LOCALES) {
            return LayoutValidationResult.Invalid("unsupported locale: ${layout.locale}")
        }
        if (layout.profiles.isEmpty() || layout.profiles.size > Layout.MAX_PROFILES) {
            return LayoutValidationResult.Invalid("profiles count must be 1..${Layout.MAX_PROFILES}")
        }
        val profileIds = mutableSetOf<String>()
        for (profile in layout.profiles) {
            if (profile.id.isBlank() || profile.id.length > 64) {
                return LayoutValidationResult.Invalid("invalid profile id")
            }
            if (!profileIds.add(profile.id)) {
                return LayoutValidationResult.Invalid("duplicate profile id: ${profile.id}")
            }
            if (profile.pins.size != Profile.PIN_COUNT) {
                return LayoutValidationResult.Invalid("pins must have exactly ${Profile.PIN_COUNT} slots")
            }
            val seenPins = mutableSetOf<ItemId>()
            for (pin in profile.pins) {
                if (pin != null) {
                    if (!ItemId.isValidId(pin)) {
                        return LayoutValidationResult.Invalid("invalid pin id: ${pin.raw}")
                    }
                    if (!seenPins.add(pin)) {
                        return LayoutValidationResult.Invalid("duplicate pin id: ${pin.raw}")
                    }
                }
            }
            if (profile.folders.size > Profile.MAX_FOLDERS) {
                return LayoutValidationResult.Invalid("too many folders: ${profile.folders.size}")
            }
            val seenFolderIds = mutableSetOf<String>()
            for (folder in profile.folders) {
                if (folder.id.isBlank() || folder.id.length > 64) {
                    return LayoutValidationResult.Invalid("invalid folder id")
                }
                if (!seenFolderIds.add(folder.id)) {
                    return LayoutValidationResult.Invalid("duplicate folder id: ${folder.id}")
                }
                if (folder.items.size > Profile.MAX_FOLDER_ITEMS) {
                    return LayoutValidationResult.Invalid("folder too large: ${folder.id}")
                }
                val seenInFolder = mutableSetOf<ItemId>()
                for (member in folder.items) {
                    if (!ItemId.isValidId(member)) {
                        return LayoutValidationResult.Invalid("invalid folder item id: ${member.raw}")
                    }
                    if (member.isFolder) {
                        return LayoutValidationResult.Invalid("nested folders are forbidden: ${member.raw}")
                    }
                    if (!seenInFolder.add(member)) {
                        return LayoutValidationResult.Invalid("duplicate folder item: ${member.raw}")
                    }
                }
            }
            // Verify every folder pin actually refers to an existing folder
            for (pin in profile.pins) {
                val fid = pin?.folderIdOrNull
                if (fid != null && fid !in seenFolderIds) {
                    return LayoutValidationResult.Invalid("dangling folder pin: $fid")
                }
            }
            if (profile.recent.size > Profile.MAX_RECENTS) {
                return LayoutValidationResult.Invalid("too many recents: ${profile.recent.size}")
            }
            val seenRecent = mutableSetOf<ItemId>()
            for (rec in profile.recent) {
                if (!ItemId.isValidId(rec) || !seenRecent.add(rec)) {
                    return LayoutValidationResult.Invalid("invalid or duplicate recent: ${rec.raw}")
                }
            }
            val seenHidden = mutableSetOf<ItemId>()
            for (h in profile.hidden) {
                if (!ItemId.isValidId(h) || h == ItemId.LOCAL_SETTINGS || !seenHidden.add(h)) {
                    return LayoutValidationResult.Invalid("invalid hidden item: ${h.raw}")
                }
            }
            if (profile.lastFocus != null && !ItemId.isValidId(profile.lastFocus)) {
                return LayoutValidationResult.Invalid("invalid lastFocus: ${profile.lastFocus.raw}")
            }
            val seenAppOrder = mutableSetOf<ItemId>()
            for (ordered in profile.appOrder) {
                if (!ItemId.isValidId(ordered) || !seenAppOrder.add(ordered)) {
                    return LayoutValidationResult.Invalid("invalid or duplicate appOrder: ${ordered.raw}")
                }
            }
            if (profile.avatar != null && !Profile.isValidAvatarSpec(profile.avatar)) {
                return LayoutValidationResult.Invalid("invalid avatar: ${profile.avatar}")
            }
        }
        if (layout.activeProfile !in profileIds) {
            return LayoutValidationResult.Invalid("activeProfile not found: ${layout.activeProfile}")
        }
        if (layout.appearance.overscan !in Appearance.ALLOWED_OVERSCAN) {
            return LayoutValidationResult.Invalid("invalid overscan: ${layout.appearance.overscan}")
        }
        if (layout.appearance.fontScale.isNaN() || layout.appearance.fontScale < 1.0f || layout.appearance.fontScale > 1.25f) {
            return LayoutValidationResult.Invalid("invalid fontScale: ${layout.appearance.fontScale}")
        }
        if (layout.appearance.idleSeconds < 0 || layout.appearance.idleSeconds > 86400) {
            return LayoutValidationResult.Invalid("invalid idleSeconds: ${layout.appearance.idleSeconds}")
        }
        return LayoutValidationResult.Valid(layout)
    }
}

/**
 * Pure-Kotlin RFC 8259 JSON parser/writer with zero Android or third-party dependencies.
 * Ensures identical behavior on Android runtime and pure JVM unit tests.
 */
object JsonCodec {
    fun parse(json: String): Any? {
        val parser = Parser(json)
        parser.skipWhitespace()
        val value = parser.parseValue(0)
        parser.skipWhitespace()
        if (!parser.isEnd()) {
            throw IllegalArgumentException("Unexpected trailing JSON content at index ${parser.pos}")
        }
        return value
    }

    fun stringify(value: Any?, pretty: Boolean = true): String {
        val sb = StringBuilder()
        writeValue(sb, value, if (pretty) 0 else -1)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, value: Any?, indent: Int) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(value)
            is Number -> {
                if (value is Double && (value.isNaN() || value.isInfinite())) {
                    throw IllegalArgumentException("Non-finite double in JSON")
                }
                if (value is Float && (value.isNaN() || value.isInfinite())) {
                    throw IllegalArgumentException("Non-finite float in JSON")
                }
                sb.append(value.toString())
            }
            is String -> writeString(sb, value)
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append('{')
                val nextIndent = if (indent >= 0) indent + 2 else -1
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    if (nextIndent >= 0) {
                        sb.append('\n')
                        repeat(nextIndent) { sb.append(' ') }
                    }
                    writeString(sb, k.toString())
                    sb.append(if (nextIndent >= 0) ": " else ":")
                    writeValue(sb, v, nextIndent)
                }
                if (indent >= 0) {
                    sb.append('\n')
                    repeat(indent) { sb.append(' ') }
                }
                sb.append('}')
            }
            is List<*> -> {
                if (value.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append('[')
                val nextIndent = if (indent >= 0) indent + 2 else -1
                for (i in value.indices) {
                    if (i > 0) sb.append(',')
                    if (nextIndent >= 0) {
                        sb.append('\n')
                        repeat(nextIndent) { sb.append(' ') }
                    }
                    writeValue(sb, value[i], nextIndent)
                }
                if (indent >= 0) {
                    sb.append('\n')
                    repeat(indent) { sb.append(' ') }
                }
                sb.append(']')
            }
            else -> throw IllegalArgumentException("Unsupported JSON type: ${value::class.java.name}")
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        var pos: Int = 0
        private val maxDepth = 32

        fun isEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        fun parseValue(depth: Int): Any? {
            if (depth > maxDepth) throw IllegalArgumentException("JSON nesting too deep")
            skipWhitespace()
            if (isEnd()) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val c = src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '$c' at $pos")
            }
        }

        private fun parseLiteral(expected: String, result: Any?): Any? {
            if (!src.startsWith(expected, pos)) {
                throw IllegalArgumentException("Expected $expected at $pos")
            }
            pos += expected.length
            return result
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!isEnd() && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (isEnd() || src[pos] != '"') {
                    throw IllegalArgumentException("Expected string key at $pos")
                }
                val key = parseString()
                skipWhitespace()
                if (isEnd() || src[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' at $pos")
                }
                pos++
                val value = parseValue(depth)
                map[key] = value
                skipWhitespace()
                if (isEnd()) throw IllegalArgumentException("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (!isEnd() && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue(depth))
                skipWhitespace()
                if (isEnd()) throw IllegalArgumentException("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (isEnd()) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                        }
                    }
                    c.code < 0x20 -> throw IllegalArgumentException("Unescaped control char in JSON string")
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            if (isEnd()) throw IllegalArgumentException("Invalid number at $start")
            if (src[pos] == '0') {
                pos++
            } else if (src[pos] in '1'..'9') {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            } else {
                throw IllegalArgumentException("Invalid number at $pos")
            }
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                if (isEnd() || src[pos] !in '0'..'9') throw IllegalArgumentException("Invalid fraction at $pos")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (isEnd() || src[pos] !in '0'..'9') throw IllegalArgumentException("Invalid exponent at $pos")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }
    }
}

object LayoutJson {
    fun encode(layout: Layout): String {
        val root = linkedMapOf<String, Any?>(
            "schemaVersion" to layout.schemaVersion,
            "onboarded" to layout.onboarded,
            "locale" to layout.locale,
            "activeProfile" to layout.activeProfile,
            "profiles" to layout.profiles.map { profile ->
                linkedMapOf<String, Any?>(
                    "id" to profile.id,
                    "title" to profile.title,
                    "pins" to profile.pins.map { it?.raw },
                    "folders" to profile.folders.map { folder ->
                        linkedMapOf<String, Any?>(
                            "id" to folder.id,
                            "title" to folder.title,
                            "items" to folder.items.map { it.raw }
                        )
                    },
                    "hidden" to profile.hidden.map { it.raw },
                    "recent" to profile.recent.map { it.raw },
                    "wallpaper" to profile.wallpaper,
                    "lastFocus" to profile.lastFocus?.raw
                ).apply {
                    if (profile.appOrder.isNotEmpty()) {
                        put("appOrder", profile.appOrder.map { it.raw })
                    }
                    if (profile.avatar != null) {
                        put("avatar", profile.avatar)
                    }
                }
            },
            "appearance" to linkedMapOf<String, Any?>(
                "highContrast" to layout.appearance.highContrast,
                "reduceMotion" to layout.appearance.reduceMotion,
                "reduceTransparency" to layout.appearance.reduceTransparency,
                "fontScale" to layout.appearance.fontScale.toDouble(),
                "overscan" to layout.appearance.overscan,
                "idleSeconds" to layout.appearance.idleSeconds
            ),
            "features" to linkedMapOf<String, Any?>(
                "receiver" to layout.features.receiver,
                "photoSync" to layout.features.photoSync,
                "profiles" to layout.features.profiles,
                "recents" to layout.features.recents
            ).apply {
                if (layout.features.receiverMode != "off") {
                    put("receiverMode", layout.features.receiverMode)
                }
            }
        )
        val encoded = JsonCodec.stringify(root, pretty = true)
        val bytes = encoded.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > Layout.MAX_JSON_BYTES) {
            throw IllegalArgumentException("Layout JSON exceeds ${Layout.MAX_JSON_BYTES} bytes")
        }
        return encoded
    }

    @Suppress("UNCHECKED_CAST")
    fun decodeAndValidate(rawJson: String): LayoutValidationResult {
        val bytes = rawJson.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > Layout.MAX_JSON_BYTES) {
            return LayoutValidationResult.Invalid("JSON exceeds ${Layout.MAX_JSON_BYTES} bytes")
        }
        val root = try {
            JsonCodec.parse(rawJson) as? Map<String, Any?>
                ?: return LayoutValidationResult.Invalid("Root JSON must be an object")
        } catch (e: Exception) {
            return LayoutValidationResult.Invalid("Malformed JSON")
        }
        val schemaVersion = (root["schemaVersion"] as? Number)?.toInt()
            ?: return LayoutValidationResult.Invalid("Missing schemaVersion")
        if (schemaVersion > Layout.CURRENT_SCHEMA_VERSION) {
            return LayoutValidationResult.FutureSchema(schemaVersion)
        }
        if (schemaVersion < 1) {
            return LayoutValidationResult.Invalid("Unsupported schemaVersion: $schemaVersion")
        }
        return try {
            val onboarded = root["onboarded"] as? Boolean ?: false
            val locale = root["locale"] as? String ?: return LayoutValidationResult.Invalid("Missing locale")
            val activeProfile = root["activeProfile"] as? String
                ?: return LayoutValidationResult.Invalid("Missing activeProfile")
            val rawProfiles = root["profiles"] as? List<Any?>
                ?: return LayoutValidationResult.Invalid("Missing profiles")
            val profiles = rawProfiles.map { entry ->
                val map = entry as? Map<String, Any?>
                    ?: return LayoutValidationResult.Invalid("Profile must be an object")
                val id = map["id"] as? String ?: return LayoutValidationResult.Invalid("Missing profile id")
                val title = map["title"] as? String ?: id
                val rawPins = map["pins"] as? List<Any?>
                    ?: return LayoutValidationResult.Invalid("Missing pins")
                val pins = rawPins.map { p ->
                    when (p) {
                        null -> null
                        is String -> ItemId(p)
                        else -> return LayoutValidationResult.Invalid("Pin must be string or null")
                    }
                }
                val rawFolders = (map["folders"] as? List<Any?>).orEmpty()
                val folders = rawFolders.map { f ->
                    val fm = f as? Map<String, Any?>
                        ?: return LayoutValidationResult.Invalid("Folder must be an object")
                    val fId = fm["id"] as? String ?: return LayoutValidationResult.Invalid("Missing folder id")
                    val fTitle = fm["title"] as? String ?: fId
                    val fItems = (fm["items"] as? List<Any?>).orEmpty().map { item ->
                        ItemId(item as? String ?: return LayoutValidationResult.Invalid("Folder item must be string"))
                    }
                    Folder(fId, fTitle, fItems)
                }
                val hidden = (map["hidden"] as? List<Any?>).orEmpty().map { h ->
                    ItemId(h as? String ?: return LayoutValidationResult.Invalid("Hidden item must be string"))
                }
                val recent = (map["recent"] as? List<Any?>).orEmpty().map { r ->
                    ItemId(r as? String ?: return LayoutValidationResult.Invalid("Recent item must be string"))
                }
                val wallpaper = map["wallpaper"] as? String ?: Profile.DEFAULT_WALLPAPER
                val lastFocus = when (val lf = map["lastFocus"]) {
                    null -> null
                    is String -> ItemId(lf)
                    else -> return LayoutValidationResult.Invalid("lastFocus must be string or null")
                }
                val appOrder = (map["appOrder"] as? List<Any?>).orEmpty().map { o ->
                    ItemId(o as? String ?: return LayoutValidationResult.Invalid("appOrder item must be string"))
                }
                val avatar = when (val av = map["avatar"]) {
                    null -> null
                    is String -> av
                    else -> return LayoutValidationResult.Invalid("avatar must be string or null")
                }
                Profile(id, title, pins, folders, hidden, recent, wallpaper, lastFocus, appOrder, avatar)
            }
            val appMap = root["appearance"] as? Map<String, Any?> ?: emptyMap()
            val appearance = Appearance(
                highContrast = appMap["highContrast"] as? Boolean ?: false,
                reduceMotion = appMap["reduceMotion"] as? Boolean ?: false,
                reduceTransparency = appMap["reduceTransparency"] as? Boolean ?: false,
                fontScale = ((appMap["fontScale"] as? Number)?.toFloat() ?: 1.0f),
                overscan = ((appMap["overscan"] as? Number)?.toInt() ?: 0),
                idleSeconds = ((appMap["idleSeconds"] as? Number)?.toInt() ?: Appearance.DEFAULT_IDLE_SECONDS)
            )
            val featMap = root["features"] as? Map<String, Any?> ?: emptyMap()
            val rawReceiver = featMap["receiver"] as? Boolean ?: false
            val rawMode = (featMap["receiverMode"] as? String)?.lowercase()
            val resolvedMode = when (rawMode) {
                "off", "visible", "always" -> rawMode
                else -> if (rawReceiver) "visible" else "off"
            }
            val features = Features(
                receiver = resolvedMode != "off",
                photoSync = featMap["photoSync"] as? Boolean ?: false,
                profiles = featMap["profiles"] as? Boolean ?: false,
                recents = featMap["recents"] as? Boolean ?: false,
                receiverMode = resolvedMode
            )
            LayoutValidator.validate(
                Layout(
                    schemaVersion = schemaVersion,
                    onboarded = onboarded,
                    locale = locale,
                    activeProfile = activeProfile,
                    profiles = profiles,
                    appearance = appearance,
                    features = features
                )
            )
        } catch (e: Exception) {
            LayoutValidationResult.Invalid("Invalid layout structure")
        }
    }
}
