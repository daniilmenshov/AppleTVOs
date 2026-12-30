package dev.kinotv.launcher

import dev.kinotv.launcher.storage.AerialCatalog

/** Called on the main thread. Obsolete scans may deliver their notification but cannot replace the catalog. */
internal class AerialCatalogPublication {
    private var published: AerialCatalog? = null

    data class Result(val changed: Boolean, val toastKey: String?)

    fun accept(generation: Long, latestGeneration: Long, catalog: AerialCatalog, toastKey: String?): Result? {
        val changed = generation == latestGeneration && catalog != published
        if (changed) published = catalog
        return if (changed || toastKey != null) Result(changed, toastKey) else null
    }
}
