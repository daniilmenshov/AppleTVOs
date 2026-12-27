package dev.kinotv.launcher.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.kinotv.core.model.CatalogClassifier
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.ports.Catalog
import java.text.Collator
import java.util.Locale

data class RawAppEntry(
    val packageName: String,
    val label: String,
    val componentName: String,
    val isLeanback: Boolean,
    val enabled: Boolean,
    val exported: Boolean
)

/**
 * Pure testable catalog deduplication & sorting helper (T16, T19).
 * Priority: Leanback entry wins over regular MAIN/LAUNCHER for the same packageName.
 * Excludes own packageName and duplicate AirPlay receiver packages (keeping ItemId.LOCAL_RECEIVER).
 * Sorts by pinnedOrder -> localized Collator -> packageName.
 */
object CatalogMerger {
    fun merge(
        entries: List<RawAppEntry>,
        ownPackageName: String,
        pinnedOrder: List<ItemId?>,
        localeTag: String,
        localItems: List<Item> = emptyList()
    ): List<Item> {
        val byPackage = LinkedHashMap<String, RawAppEntry>()
        for (entry in entries) {
            if (entry.packageName == ownPackageName) continue
            if (CatalogClassifier.isSuppressedPackage(entry.packageName)) continue
            if (!entry.enabled || !entry.exported) continue
            val existing = byPackage[entry.packageName]
            if (existing == null || (entry.isLeanback && !existing.isLeanback)) {
                byPackage[entry.packageName] = entry
            }
        }

        val pinIndex = pinnedOrder.withIndex().mapNotNull { (idx, id) ->
            if (id != null) id to idx else null
        }.toMap()

        val locale = if (localeTag == "de") Locale.GERMAN else Locale("ru")
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }

        val appItems = byPackage.values.map { raw ->
            val id = ItemId.app(raw.packageName)
            Item(
                id = id,
                name = raw.label.ifBlank { raw.packageName },
                packageName = raw.packageName,
                available = raw.enabled,
                iconKey = raw.packageName,
                category = ItemCategory.APP,
                styleKey = styleForPackage(raw.packageName)
            )
        }

        return (appItems + localItems).sortedWith { a, b ->
            val pa = pinIndex[a.id] ?: Int.MAX_VALUE
            val pb = pinIndex[b.id] ?: Int.MAX_VALUE
            if (pa != pb) return@sortedWith pa.compareTo(pb)
            val cmp = collator.compare(a.name, b.name)
            if (cmp != 0) return@sortedWith cmp
            (a.packageName ?: a.id.raw).compareTo(b.packageName ?: b.id.raw)
        }
    }

    fun styleForPackage(pkg: String): String = when (pkg) {
        "com.netflix.ninja" -> "night"
        "com.amazon.firetv.youtube" -> "white"
        "com.amazon.cloud9" -> "ocean"
        "app.airshow.tv" -> "purple"
        "com.amazon.venezia" -> "blue"
        else -> {
            val palette = listOf("blue", "ocean", "purple", "gray", "night", "pink")
            palette[(pkg.hashCode() and 0x7FFFFFFF) % palette.size]
        }
    }
}

class FireCatalog(
    private val context: Context,
    private val pinnedProvider: () -> List<ItemId?>,
    private val localizedLabel: (String) -> String
) : Catalog {

    override fun list(locale: String): List<Item> {
        val pm = context.packageManager
        val entries = mutableListOf<RawAppEntry>()

        queryIntent(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, isLeanback = true, out = entries)
        queryIntent(pm, Intent.CATEGORY_LAUNCHER, isLeanback = false, out = entries)

        // LOCAL_RECOVERY lives under Settings (S11 -> Recovery / System Utilities) instead of Library
        val localItems = listOf(
            Item(ItemId.LOCAL_RECEIVER, localizedLabel("tile_airplay"), null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
            Item(ItemId.LOCAL_YT_MUSIC, localizedLabel("tile_yt_music"), null, true, "local:yt_music", ItemCategory.LOCAL, "white"),
            Item(ItemId.LOCAL_SETTINGS, localizedLabel("tile_settings"), null, true, "local:settings", ItemCategory.LOCAL, "gray"),
            Item(ItemId.LOCAL_SEARCH, localizedLabel("tile_search"), null, true, "local:search", ItemCategory.LOCAL, "night")
        )

        return CatalogMerger.merge(
            entries = entries,
            ownPackageName = context.packageName,
            pinnedOrder = pinnedProvider(),
            localeTag = locale,
            localItems = localItems
        )
    }

    private fun queryIntent(
        pm: PackageManager,
        category: String,
        isLeanback: Boolean,
        out: MutableList<RawAppEntry>
    ) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
        val resolved = try {
            pm.queryIntentActivities(intent, 0)
        } catch (_: Exception) {
            emptyList()
        }
        for (info in resolved) {
            val ai = info.activityInfo ?: continue
            val appInfo = ai.applicationInfo ?: continue
            val label = try {
                info.loadLabel(pm).toString()
            } catch (_: Exception) {
                ai.packageName
            }
            out.add(
                RawAppEntry(
                    packageName = ai.packageName,
                    label = label,
                    componentName = ai.name,
                    isLeanback = isLeanback,
                    enabled = appInfo.enabled && ai.enabled,
                    exported = ai.exported
                )
            )
        }
    }
}
