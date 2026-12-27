import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}

fun parseStringsXml(file: File): Map<String, String> {
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }
    val doc = factory.newDocumentBuilder().parse(file)
    val nodes = doc.getElementsByTagName("string")
    val map = LinkedHashMap<String, String>()
    for (i in 0 until nodes.length) {
        val el = nodes.item(i) as? Element ?: continue
        val name = el.getAttribute("name").trim()
        if (name.isEmpty()) continue
        if (map.containsKey(name)) {
            throw GradleException("Duplicate string key '$name' in ${file.path}")
        }
        map[name] = el.textContent
    }
    return map
}

fun extractFormatSpecifiers(value: String): List<String> {
    val unescaped = value.replace("%%", "")
    val specRegex = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]")
    return specRegex.findAll(unescaped).map { it.value }.sorted().toList()
}

fun stripKotlinComments(source: String): String {
    val sb = StringBuilder(source.length)
    var i = 0
    val n = source.length
    while (i < n) {
        when {
            i + 1 < n && source[i] == '/' && source[i + 1] == '/' -> {
                while (i < n && source[i] != '\n') i++
            }
            i + 1 < n && source[i] == '/' && source[i + 1] == '*' -> {
                i += 2
                while (i + 1 < n && !(source[i] == '*' && source[i + 1] == '/')) {
                    if (source[i] == '\n') sb.append('\n')
                    i++
                }
                i += 2
            }
            source.startsWith("\"\"\"", i) -> {
                val end = source.indexOf("\"\"\"", i + 3).let { if (it == -1) n else it + 3 }
                sb.append(source, i, end)
                i = end
            }
            source[i] == '"' -> {
                var j = i + 1
                while (j < n) {
                    if (source[j] == '\\') j += 2
                    else if (source[j] == '"') { j++; break }
                    else j++
                }
                sb.append(source, i, j.coerceAtMost(n))
                i = j
            }
            source[i] == '\'' -> {
                var j = i + 1
                while (j < n) {
                    if (source[j] == '\\') j += 2
                    else if (source[j] == '\'') { j++; break }
                    else j++
                }
                sb.append(source, i, j.coerceAtMost(n))
                i = j
            }
            else -> {
                sb.append(source[i])
                i++
            }
        }
    }
    return sb.toString()
}

tasks.register("syncI18nStrings") {
    group = "localization"
    description = "Copies unified i18n/{ru,de}/strings.xml into Android res/values* directories."
    val ruSrc = layout.projectDirectory.file("i18n/ru/strings.xml").asFile
    val deSrc = layout.projectDirectory.file("i18n/de/strings.xml").asFile
    val ruOut = layout.projectDirectory.file("app/src/main/res/values-ru/strings.xml").asFile
    val defaultOut = layout.projectDirectory.file("app/src/main/res/values/strings.xml").asFile
    val deOut = layout.projectDirectory.file("app/src/main/res/values-de/strings.xml").asFile
    inputs.files(ruSrc, deSrc)
    outputs.files(ruOut, defaultOut, deOut)
    doLast {
        require(ruSrc.isFile) { "Missing ${ruSrc.path}" }
        require(deSrc.isFile) { "Missing ${deSrc.path}" }
        ruOut.parentFile.mkdirs()
        defaultOut.parentFile.mkdirs()
        deOut.parentFile.mkdirs()
        ruSrc.copyTo(ruOut, overwrite = true)
        ruSrc.copyTo(defaultOut, overwrite = true)
        deSrc.copyTo(deOut, overwrite = true)
    }
}

tasks.register("verifyI18n") {
    group = "verification"
    description = "Verifies i18n key/placeholder parity, Android res sync, Layout constants, and no hardcoded UI locale literals."
    mustRunAfter(tasks.named("syncI18nStrings"))
    val rootDirFile = layout.projectDirectory.asFile
    val ruSrc = layout.projectDirectory.file("i18n/ru/strings.xml").asFile
    val deSrc = layout.projectDirectory.file("i18n/de/strings.xml").asFile
    val ruRes = layout.projectDirectory.file("app/src/main/res/values-ru/strings.xml").asFile
    val defaultRes = layout.projectDirectory.file("app/src/main/res/values/strings.xml").asFile
    val deRes = layout.projectDirectory.file("app/src/main/res/values-de/strings.xml").asFile
    val layoutKt = layout.projectDirectory.file("core/src/main/kotlin/dev/kinotv/core/model/Layout.kt").asFile

    inputs.files(ruSrc, deSrc, ruRes, defaultRes, deRes, layoutKt)
    inputs.dir(layout.projectDirectory.dir("core/src/main/kotlin"))
    inputs.dir(layout.projectDirectory.dir("app/src/main/kotlin"))

    doLast {
        val errors = mutableListOf<String>()

        if (!ruSrc.isFile || !deSrc.isFile) {
            throw GradleException("Missing i18n source files under i18n/ru and i18n/de.")
        }

        val ruMap = parseStringsXml(ruSrc)
        val deMap = parseStringsXml(deSrc)

        val missingInDe = ruMap.keys - deMap.keys
        val missingInRu = deMap.keys - ruMap.keys
        if (missingInDe.isNotEmpty()) errors += "Missing in i18n/de/strings.xml: $missingInDe"
        if (missingInRu.isNotEmpty()) errors += "Missing in i18n/ru/strings.xml: $missingInRu"

        for ((k, v) in ruMap) {
            if (v.isBlank()) errors += "Blank value for '$k' in i18n/ru/strings.xml"
        }
        for ((k, v) in deMap) {
            if (v.isBlank()) errors += "Blank value for '$k' in i18n/de/strings.xml"
        }

        for (k in ruMap.keys.intersect(deMap.keys)) {
            val ruFmt = extractFormatSpecifiers(ruMap.getValue(k))
            val deFmt = extractFormatSpecifiers(deMap.getValue(k))
            if (ruFmt != deFmt) {
                errors += "Format specifier mismatch for '$k': ru=$ruFmt de=$deFmt"
            }
        }

        // Exact byte parity with generated Android resources
        if (!ruRes.isFile || !ruRes.readBytes().contentEquals(ruSrc.readBytes())) {
            errors += "app/src/main/res/values-ru/strings.xml is out of sync with i18n/ru/strings.xml (run ./gradlew syncI18nStrings)"
        }
        if (!defaultRes.isFile || !defaultRes.readBytes().contentEquals(ruSrc.readBytes())) {
            errors += "app/src/main/res/values/strings.xml is out of sync with i18n/ru/strings.xml (run ./gradlew syncI18nStrings)"
        }
        if (!deRes.isFile || !deRes.readBytes().contentEquals(deSrc.readBytes())) {
            errors += "app/src/main/res/values-de/strings.xml is out of sync with i18n/de/strings.xml (run ./gradlew syncI18nStrings)"
        }

        // Sync check between Layout.kt default titles and i18n XML
        val layoutText = layoutKt.readText(Charsets.UTF_8)
        fun extractConst(name: String): String? =
            Regex("""const\s+val\s+$name\s*=\s*"([^"]*)"""").find(layoutText)?.groupValues?.get(1)

        val checks = listOf(
            Triple("DEFAULT_PROFILE_TITLE_RU", ruMap["profile_default_name"], "i18n/ru profile_default_name"),
            Triple("DEFAULT_PROFILE_TITLE_DE", deMap["profile_default_name"], "i18n/de profile_default_name"),
            Triple("PREVIEW_FOLDER_TITLE_RU", ruMap["debug_folder_movies"], "i18n/ru debug_folder_movies"),
            Triple("PREVIEW_FOLDER_TITLE_DE", deMap["debug_folder_movies"], "i18n/de debug_folder_movies")
        )
        for ((constName, xmlValue, desc) in checks) {
            val constValue = extractConst(constName)
            if (constValue == null || constValue != xmlValue) {
                errors += "Layout.$constName ('$constValue') does not match $desc ('$xmlValue')"
            }
        }

        // Scan Kotlin main sources for stray Cyrillic/German literals (outside strict allowlist)
        val allowlist = setOf(
            "core/src/main/kotlin/dev/kinotv/core/search/Normalizer.kt",
            "core/src/main/kotlin/dev/kinotv/core/search/SearchIndex.kt",
            "core/src/main/kotlin/dev/kinotv/core/model/CatalogClassifier.kt",
            "core/src/main/kotlin/dev/kinotv/core/model/Layout.kt",
            "core/src/main/kotlin/dev/kinotv/core/state/KeyboardMaps.kt",
            "app/src/main/kotlin/dev/kinotv/launcher/system/PrivacyLog.kt"
        )
        val localeCharRegex = Regex("[А-Яа-яЁёÄÖÜäöüß]")
        for (srcDirPath in listOf("core/src/main/kotlin", "app/src/main/kotlin")) {
            val srcDir = File(rootDirFile, srcDirPath)
            if (!srcDir.isDirectory) continue
            srcDir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val rel = file.relativeTo(rootDirFile).invariantSeparatorsPath
                    if (rel in allowlist) return@forEach
                    val stripped = stripKotlinComments(file.readText(Charsets.UTF_8))
                    stripped.lineSequence().forEachIndexed { idx, line ->
                        if (localeCharRegex.containsMatchIn(line)) {
                            errors += "Hardcoded locale literal in $rel:${idx + 1}: ${line.trim()}"
                        }
                    }
                }
        }

        if (errors.isNotEmpty()) {
            throw GradleException("verifyI18n failed (${errors.size} issue(s)):\n - " + errors.joinToString("\n - "))
        }
        logger.lifecycle("verifyI18n PASSED: ${ruMap.size} keys synced across i18n/{ru,de} and res/values*, 0 stray literals.")
    }
}
