package dev.kinotv.launcher

import android.content.Intent
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.ItemId
import dev.kinotv.launcher.system.CatalogMerger
import dev.kinotv.launcher.system.LaunchFailureException
import dev.kinotv.launcher.system.LaunchPolicy
import dev.kinotv.launcher.system.LaunchTargetType
import dev.kinotv.launcher.system.PackageEventFilter
import dev.kinotv.launcher.system.RawAppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogAndLaunchTest {

    @Test
    fun t16_deduplicatesMainAndLeanbackPreferringLeanback() {
        val entries = listOf(
            RawAppEntry("com.example.video", "Video Mobile", "MobileActivity", isLeanback = false, enabled = true, exported = true),
            RawAppEntry("com.example.video", "Video TV", "TvActivity", isLeanback = true, enabled = true, exported = true),
            RawAppEntry("dev.kinotv.launcher", "Kino", "HomeActivity", isLeanback = true, enabled = true, exported = true),
            RawAppEntry("com.example.hidden", "Disabled", "Main", isLeanback = true, enabled = false, exported = true)
        )
        val merged = CatalogMerger.merge(
            entries = entries,
            ownPackageName = "dev.kinotv.launcher",
            pinnedOrder = emptyList(),
            localeTag = "ru"
        )
        assertEquals(1, merged.size)
        assertEquals("com.example.video", merged.first().packageName)
        assertEquals("Video TV", merged.first().name)
    }

    @Test
    fun t18_disabledOrOwnPackageLaunchRefusedWithoutEnabling() {
        val disabled = LaunchPolicy.chooseTarget(
            packageName = "com.example.disabled",
            ownPackageName = "dev.kinotv.launcher",
            enabled = false,
            hasLeanback = true,
            hasLauncher = true,
            hasExportedActivity = true
        )
        assertTrue(disabled.isFailure)
        val failure = (disabled.exceptionOrNull() as LaunchFailureException).failure
        assertTrue(failure is Failure.MissingApp)

        val self = LaunchPolicy.chooseTarget(
            packageName = "dev.kinotv.launcher",
            ownPackageName = "dev.kinotv.launcher",
            enabled = true,
            hasLeanback = true,
            hasLauncher = true,
            hasExportedActivity = true
        )
        assertTrue(self.isFailure)
        assertTrue((self.exceptionOrNull() as LaunchFailureException).failure is Failure.Denied)

        val okLeanback = LaunchPolicy.chooseTarget(
            packageName = "com.netflix.ninja",
            ownPackageName = "dev.kinotv.launcher",
            enabled = true,
            hasLeanback = true,
            hasLauncher = true,
            hasExportedActivity = false
        )
        assertEquals(LaunchTargetType.LEANBACK, okLeanback.getOrNull())

        val okLauncherFallback = LaunchPolicy.chooseTarget(
            packageName = "com.example.phone",
            ownPackageName = "dev.kinotv.launcher",
            enabled = true,
            hasLeanback = false,
            hasLauncher = true,
            hasExportedActivity = false
        )
        assertEquals(LaunchTargetType.LAUNCHER, okLauncherFallback.getOrNull())

        val notExported = LaunchPolicy.chooseTarget(
            packageName = "com.example.private",
            ownPackageName = "dev.kinotv.launcher",
            enabled = true,
            hasLeanback = false,
            hasLauncher = false,
            hasExportedActivity = false
        )
        assertTrue((notExported.exceptionOrNull() as LaunchFailureException).failure is Failure.NotExported)
    }

    @Test
    fun t19_extraReplacingDoesNotDropPinPosition() {
        assertFalse(PackageEventFilter.shouldDropPinOnRemove(Intent.ACTION_PACKAGE_REMOVED, isReplacing = true))
        assertTrue(PackageEventFilter.shouldDropPinOnRemove(Intent.ACTION_PACKAGE_REMOVED, isReplacing = false))
        assertFalse(PackageEventFilter.shouldDropPinOnRemove(Intent.ACTION_PACKAGE_ADDED, isReplacing = false))
    }

    @Test
    fun pinnedOrderTakesPrecedenceBeforeCollator() {
        val entries = listOf(
            RawAppEntry("com.example.a", "Alpha", "A", true, true, true),
            RawAppEntry("com.example.z", "Zeta", "Z", true, true, true)
        )
        val merged = CatalogMerger.merge(
            entries = entries,
            ownPackageName = "dev.kinotv.launcher",
            pinnedOrder = listOf(ItemId.app("com.example.z")),
            localeTag = "ru"
        )
        assertEquals("Zeta", merged[0].name)
        assertEquals("Alpha", merged[1].name)
    }

    @Test
    fun suppressesDuplicateAirPlayReceivers() {
        val entries = listOf(
            RawAppEntry("app.airshow.tv", "AirPlay", "Main", true, true, true),
            RawAppEntry("dev.kinotv.receiver.receiverlab", "Kino Receiver", "Main", true, true, true),
            RawAppEntry("com.netflix.ninja", "Netflix", "Main", true, true, true)
        )
        val merged = CatalogMerger.merge(
            entries = entries,
            ownPackageName = "dev.kinotv.launcher",
            pinnedOrder = emptyList(),
            localeTag = "ru"
        )
        assertEquals(listOf("com.netflix.ninja"), merged.map { it.packageName })
    }
}
