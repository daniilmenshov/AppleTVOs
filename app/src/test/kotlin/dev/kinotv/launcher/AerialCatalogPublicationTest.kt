package dev.kinotv.launcher

import dev.kinotv.launcher.storage.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AerialCatalogPublicationTest {
    private fun catalog(modified: Long, subtitle: String = "Beach"): AerialCatalog {
        val clip = AerialClip(File("/aerial/beach.mp4"), AerialCategory.OCEAN, "Beach", subtitle, 100, modified)
        return AerialCatalog(AerialCatalogSummary(AerialCategory.OCEAN, 1, 1, 100, mapOf(AerialCategory.OCEAN to 1)), listOf(clip), listOf(clip), "ru")
    }

    @Test fun repeatResumeDoesNotPublishAndChangesWithSameCountsDo() {
        val publication = AerialCatalogPublication()
        val first = catalog(1)
        assertTrue(publication.accept(1, 1, first, null)!!.changed)
        assertNull(publication.accept(2, 2, first, null))
        val replacement = catalog(2)
        assertEquals(first.summary, replacement.summary)
        assertTrue(publication.accept(3, 3, replacement, null)!!.changed)
        assertTrue(publication.accept(4, 4, catalog(2, "Coast"), null)!!.changed)
    }

    @Test fun supersededImportKeepsToastAndLaterResumePublishesLatestSnapshot() {
        val publication = AerialCatalogPublication()
        val old = catalog(1)
        val current = catalog(2)
        assertTrue(publication.accept(1, 1, old, null)!!.changed)
        val toast = publication.accept(2, 3, current, "toast_aerial_imported")!!
        assertFalse(toast.changed)
        assertEquals("toast_aerial_imported", toast.toastKey)
        assertTrue(publication.accept(3, 3, current, null)!!.changed)
        assertNull(publication.accept(4, 4, current, null))
        assertNull(publication.accept(2, 4, old, null))
    }
}
