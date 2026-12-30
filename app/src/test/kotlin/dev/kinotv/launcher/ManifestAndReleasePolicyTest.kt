package dev.kinotv.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ManifestAndReleasePolicyTest {

    @Test
    fun t31_mainManifestHasZeroForbiddenPermissionsOrCategoryHome() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() } ?: error("AndroidManifest.xml not found")
        val content = manifestFile.readText(Charsets.UTF_8)

        val permMatches = Regex("""<uses-permission[^>]*android:name="([^"]+)"""").findAll(content)
            .map { it.groupValues[1] }
            .toList()
        assertEquals("Only ACCESS_NETWORK_STATE may be declared in main manifest", listOf("android.permission.ACCESS_NETWORK_STATE"), permMatches)
        assertFalse("Must not declare INTERNET", content.contains("android.permission.INTERNET"))
        assertFalse("Must not declare QUERY_ALL_PACKAGES", content.contains("QUERY_ALL_PACKAGES"))
        assertFalse("Must not declare DUMP", content.contains("android.permission.DUMP"))
        assertFalse("Must not declare WRITE_SECURE_SETTINGS", content.contains("WRITE_SECURE_SETTINGS"))
        assertFalse("Must not declare RECORD_AUDIO", content.contains("RECORD_AUDIO"))
        assertFalse("Must not declare CAMERA", content.contains("android.permission.CAMERA"))
        assertFalse("Must not declare BOOT_COMPLETED", content.contains("BOOT_COMPLETED"))
        // M6.9: HomeLauncherAlias is allowed ONLY when strictly disabled by default (opt-in via SwitchHome/ADB)
        if (content.contains("CATEGORY_HOME")) {
            val aliasRegex = Regex("""<activity-alias[\s\S]*?CATEGORY_HOME[\s\S]*?</activity-alias>""")
            val aliasBlock = aliasRegex.find(content)?.value
            assertTrue("CATEGORY_HOME must live inside a disabled activity-alias only", aliasBlock != null && aliasBlock.contains("""android:enabled="false""""))
            assertFalse("HomeActivity itself must not declare CATEGORY_HOME", content.substringBefore("<activity-alias").contains("CATEGORY_HOME"))
        }
        assertTrue("allowBackup must be false", content.contains("""android:allowBackup="false""""))
        assertTrue("usesCleartextTraffic must be false", content.contains("""android:usesCleartextTraffic="false""""))
    }

    @Test
    fun releaseBindingsDoNotReferenceDebugClasses() {
        val releaseBindings = listOf(
            File("src/release/kotlin/dev/kinotv/launcher/Bindings.kt"),
            File("app/src/release/kotlin/dev/kinotv/launcher/Bindings.kt")
        ).firstOrNull { it.exists() } ?: error("Release Bindings.kt not found")
        val text = releaseBindings.readText(Charsets.UTF_8)

        assertFalse(text.contains("DemoCatalog"))
        assertFalse(text.contains("FakeClock"))
        assertFalse(text.contains("FakeReceiver"))
        assertFalse(text.contains("ScenarioPicker"))
        assertTrue(text.contains("isDebugBuild = false"))
        assertEquals(false, text.contains("S23") || text.contains("S24"))
    }

    @Test
    fun liveDebugBindingsUseRealReleaseSourcesAndNoDemoFakes() {
        val liveBindings = listOf(
            File("src/liveDebug/kotlin/dev/kinotv/launcher/Bindings.kt"),
            File("app/src/liveDebug/kotlin/dev/kinotv/launcher/Bindings.kt")
        ).firstOrNull { it.exists() } ?: error("liveDebug Bindings.kt not found")
        val text = liveBindings.readText(Charsets.UTF_8)

        assertTrue("liveDebug must wire FireCatalog", text.contains("FireCatalog("))
        assertTrue("liveDebug must wire LaunchResolver", text.contains("LaunchResolver("))
        assertTrue("liveDebug must wire ExternalReceiver disabled in P0", text.contains("isFeatureEnabled = { false }"))
        assertTrue("liveDebug must set isDebugBuild = false", text.contains("isDebugBuild = false"))
        assertFalse("liveDebug must not reference DemoCatalog", text.contains("DemoCatalog"))
        assertFalse("liveDebug must not reference FakeClock", text.contains("FakeClock"))
        assertFalse("liveDebug must not reference FakeReceiver", text.contains("FakeReceiver"))
        assertFalse("liveDebug must not reference ScenarioPicker", text.contains("ScenarioPicker"))
    }

    @Test
    fun receiverLabBindingsAndManifestPolicy() {
        val labBindings = listOf(
            File("src/receiverLab/kotlin/dev/kinotv/launcher/Bindings.kt"),
            File("app/src/receiverLab/kotlin/dev/kinotv/launcher/Bindings.kt")
        ).firstOrNull { it.exists() } ?: error("receiverLab Bindings.kt not found")
        val text = labBindings.readText(Charsets.UTF_8)

        assertTrue("receiverLab must wire FireCatalog", text.contains("FireCatalog("))
        assertTrue("receiverLab must wire LaunchResolver", text.contains("LaunchResolver("))
        assertTrue("receiverLab must wire ReceiverIpcClient", text.contains("ReceiverIpcClient("))
        assertTrue("receiverLab must set receiverIpcAvailable = true", text.contains("receiverIpcAvailable = true"))
        assertTrue("receiverLab must set isDebugBuild = false", text.contains("isDebugBuild = false"))
        assertFalse("receiverLab must not reference DemoCatalog", text.contains("DemoCatalog"))
        assertFalse("receiverLab must not reference FakeClock", text.contains("FakeClock"))
        assertFalse("receiverLab must not reference FakeReceiver", text.contains("FakeReceiver"))
        assertFalse("receiverLab must not reference ScenarioPicker", text.contains("ScenarioPicker"))

        val labManifest = listOf(
            File("src/receiverLab/AndroidManifest.xml"),
            File("app/src/receiverLab/AndroidManifest.xml")
        ).firstOrNull { it.exists() } ?: error("receiverLab AndroidManifest.xml not found")
        val mf = labManifest.readText(Charsets.UTF_8)
        assertTrue("receiverLab must declare RECEIVER_IPC_V1", mf.contains("dev.kinotv.permission.RECEIVER_IPC_V1"))
        assertTrue("receiverLab alone opts into boot broadcasts", mf.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertTrue("receiverLab must register the launcher boot receiver", mf.contains(".system.BootCompletedReceiver"))
        assertTrue("boot receiver is private to the package", mf.contains("android:exported=\"false\""))
        assertTrue("boot receiver listens only for full boot", mf.contains("android.intent.action.BOOT_COMPLETED"))
        assertTrue("receiverLab opts into HTTPS-only INTERNET for M6.11b dynamic covers", mf.contains("android.permission.INTERNET"))
        assertFalse("receiverLab must not declare CATEGORY_HOME", mf.contains("CATEGORY_HOME"))
        assertFalse("receiverLab must not declare SYSTEM_ALERT_WINDOW", mf.contains("SYSTEM_ALERT_WINDOW"))
    }

    @Test
    fun m560_launcherVersionIs560AndBootPermissionStaysFlavorScoped() {
        val gradleFile = listOf(File("build.gradle.kts"), File("app/build.gradle.kts"))
            .firstOrNull { it.exists() } ?: error("app/build.gradle.kts not found")
        val gradle = gradleFile.readText(Charsets.UTF_8)
        assertTrue(gradle.contains("versionCode = 560"))
        assertTrue(gradle.contains("versionName = \"5.6.0\""))

        val mainManifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .firstOrNull { it.exists() } ?: error("main AndroidManifest.xml not found")
        val main = mainManifest.readText(Charsets.UTF_8)
        assertFalse("Only receiverLab can auto-start after boot", main.contains("RECEIVE_BOOT_COMPLETED"))
        assertFalse("Only receiverLab can register the boot receiver", main.contains("BootCompletedReceiver"))
    }
}
