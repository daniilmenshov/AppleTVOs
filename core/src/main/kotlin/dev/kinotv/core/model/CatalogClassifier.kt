package dev.kinotv.core.model

/**
 * Classifies receiver duplicates and Fire OS utility apps relocated from Library (S04)
 * into Settings (S11 -> "Системные утилиты" / "System-Hilfsprogramme").
 */
object CatalogClassifier {
    val SUPPRESSED_PACKAGES: Set<String> = setOf(
        "dev.kinotv.receiver",
        "dev.kinotv.receiver.lab",
        "dev.kinotv.receiver.debug",
        "dev.kinotv.receiverlab",
        "app.airshow.tv"
    )

    private val UTILITY_PACKAGES: Set<String> = setOf(
        "com.android.documentsui",
        "com.amazon.downloads",
        "com.amazon.tahoe",
        "com.amazon.tv.screensaver",
        "com.amazon.ftv.screensaver",
        "com.amazon.screensaver",
        "com.amazon.tv.profilepicker",
        "com.amazon.ssm",
        "com.amazon.tv.wsiw"
    )

    private val UTILITY_PACKAGE_PREFIXES: List<String> = listOf(
        "dev.kinotv.receiver",
        "com.amazon.tv.ime",
        "com.amazon.firetv.kids",
        "com.amazon.firetv.profiles",
        "com.amazon.tv.systemstatus",
        "com.amazon.firetv.wsiw",
        "com.amazon.firetv.recommendations",
        "com.amazon.tv.screensaver",
        "com.amazon.ftv.screensaver"
    )

    private val UTILITY_LABELS: Set<String> = setOf(
        "восстановление",
        "recovery",
        "wiederherstellung",
        "загрузки",
        "downloads",
        "переключатель языка",
        "language switcher",
        "sprachauswahl",
        "amazon kids",
        "bildschirmschoner",
        "screensaver",
        "fire tv profile ui",
        "system status",
        "what should i watch"
    )

    fun isSuppressedPackage(packageName: String?): Boolean {
        if (packageName == null) return false
        return packageName in SUPPRESSED_PACKAGES || packageName.startsWith("dev.kinotv.receiver")
    }

    fun isSuppressed(item: Item): Boolean = isSuppressedPackage(item.packageName)

    fun isUtilityPackageOrLabel(packageName: String?, label: String?): Boolean {
        if (packageName != null) {
            if (packageName in UTILITY_PACKAGES) return true
            if (UTILITY_PACKAGE_PREFIXES.any { it != "dev.kinotv.receiver" && packageName.startsWith(it) }) return true
        }
        val normalized = label?.trim()?.lowercase()?.replace(Regex("\\s+"), " ")
        return normalized != null && normalized in UTILITY_LABELS
    }

    fun isUtility(item: Item): Boolean {
        if (item.id == ItemId.LOCAL_RECOVERY) return true
        if (item.id.isLocal || item.id.isFolder) return false
        return isUtilityPackageOrLabel(item.packageName, item.name)
    }
}
