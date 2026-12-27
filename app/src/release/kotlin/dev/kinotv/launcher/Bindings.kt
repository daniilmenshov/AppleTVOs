package dev.kinotv.launcher

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.ports.Clock
import dev.kinotv.launcher.integration.AppLinks
import dev.kinotv.launcher.integration.ExternalReceiver
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.AtomicStateStore
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.system.FireCatalog
import dev.kinotv.launcher.system.LaunchResolver
import dev.kinotv.launcher.system.SettingsGateway
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Release dependency bindings (SPEC §1.1, T31).
 * Zero demo catalogs, fake receivers, fake clocks, or scenario pickers.
 * All PackageManager icon/banner loads execute asynchronously off the UI thread via AppIconLoader.
 */
object Bindings {
    fun createGraph(
        context: Context,
        imageCache: ImageCache,
        str: (String) -> String,
        pinnedProvider: () -> List<ItemId?>,
        localeProvider: () -> String
    ): AppGraph {
        val stateStore = AtomicStateStore(context.filesDir)
        val launchResolver = LaunchResolver(context)
        val settingsGateway = SettingsGateway(context)
        val receiverPort = ExternalReceiver(
            context = context,
            launchResolver = launchResolver,
            isFeatureEnabled = { false }
        )
        val catalog = FireCatalog(
            context = context,
            pinnedProvider = pinnedProvider,
            localizedLabel = str
        )
        val iconLoader = AppIconLoader(context, imageCache, queryPackageManager = true)
        val animatorScale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
        } catch (_: Exception) {
            1.0f
        }
        val sysFontScale = context.resources.configuration.fontScale.coerceAtLeast(1.0f)

        val capabilities = Capabilities(
            systemAnimatorScale = animatorScale,
            systemFontScale = sysFontScale,
            receiverIpcAvailable = false,
            isDebugBuild = false,
            canOpenSystemSettings = settingsGateway.canOpenSystemSettings(),
            projectivyInstalled = launchResolver.isPackageAvailable(AppLinks.PROJECTIVY_PACKAGE),
            silkInstalled = launchResolver.isPackageAvailable(AppLinks.SILK_PACKAGE),
            appstoreInstalled = launchResolver.isPackageAvailable(AppLinks.APPSTORE_PACKAGE),
            airshowInstalled = launchResolver.isPackageAvailable(ExternalReceiver.AIRSHOW_PACKAGE)
        )

        val timeFormat = SimpleDateFormat("HH:mm", Locale.ROOT)

        return AppGraph(
            context = context,
            stateStore = stateStore,
            catalog = catalog,
            appOpener = launchResolver,
            launchResolver = launchResolver,
            settingsGateway = settingsGateway,
            receiverPort = receiverPort,
            clock = Clock { SystemClock.elapsedRealtime() },
            imageCache = imageCache,
            iconLoader = iconLoader,
            capabilities = capabilities,
            timeStringProvider = { timeFormat.format(Date()) },
            dateStringProvider = {
                val loc = if (localeProvider() == "de") Locale.GERMAN else Locale("ru")
                SimpleDateFormat("EEEE, d MMMM", loc).format(Date())
            },
            resolveDrawable = { null to false }
        )
    }
}
