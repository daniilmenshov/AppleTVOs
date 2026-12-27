package dev.kinotv.launcher

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.ports.Clock
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.AtomicStateStore
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.system.LaunchResolver
import dev.kinotv.launcher.system.SettingsGateway

/**
 * Debug dependency bindings wiring DemoCatalog, FakeClock (display time only), and FakeReceiver (isolated in src/debug).
 * Input timing uses monotonic SystemClock.elapsedRealtime() so 550ms long-press and 360/105ms repeat work accurately (fixes A1).
 */
object Bindings {
    fun createGraph(
        context: Context,
        imageCache: ImageCache,
        str: (String) -> String,
        @Suppress("UNUSED_PARAMETER") pinnedProvider: () -> List<ItemId?>,
        localeProvider: () -> String
    ): AppGraph {
        val stateStore = AtomicStateStore(context.filesDir)
        val launchResolver = LaunchResolver(context)
        val settingsGateway = SettingsGateway(context)
        val fakeClock = FakeClock()
        val fakeReceiver = FakeReceiver()
        val demoCatalog = DemoCatalog(str)
        val iconLoader = AppIconLoader(context, imageCache, queryPackageManager = false)

        val animatorScale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
        } catch (_: Exception) {
            1.0f
        }

        val capabilities = Capabilities(
            systemAnimatorScale = animatorScale,
            systemFontScale = context.resources.configuration.fontScale.coerceAtLeast(1.0f),
            receiverIpcAvailable = false,
            isDebugBuild = true,
            canOpenSystemSettings = settingsGateway.canOpenSystemSettings(),
            projectivyInstalled = true,
            silkInstalled = true,
            appstoreInstalled = true,
            airshowInstalled = false
        )

        return AppGraph(
            context = context,
            stateStore = stateStore,
            catalog = demoCatalog,
            appOpener = launchResolver,
            launchResolver = launchResolver,
            settingsGateway = settingsGateway,
            receiverPort = fakeReceiver,
            clock = Clock { SystemClock.elapsedRealtime() },
            imageCache = imageCache,
            iconLoader = iconLoader,
            capabilities = capabilities,
            timeStringProvider = { fakeClock.fixedTimeText },
            dateStringProvider = {
                if (localeProvider() == "de") "Donnerstag, 24. Dezember" else fakeClock.fixedDateText
            },
            resolveDrawable = { null to false }
        )
    }
}
