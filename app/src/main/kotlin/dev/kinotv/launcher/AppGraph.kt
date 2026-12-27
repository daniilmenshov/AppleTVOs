package dev.kinotv.launcher

import android.content.Context
import android.graphics.drawable.Drawable
import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.Item
import dev.kinotv.core.ports.AppOpener
import dev.kinotv.core.ports.Catalog
import dev.kinotv.core.ports.Clock
import dev.kinotv.core.ports.ReceiverPort
import dev.kinotv.core.ports.StateStore
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.system.LaunchResolver
import dev.kinotv.launcher.system.SettingsGateway

/**
 * Dependency graph wired differently by src/release/Bindings.kt, src/debug/Bindings.kt, and src/liveDebug/Bindings.kt.
 */
class AppGraph(
    val context: Context,
    val stateStore: StateStore,
    val catalog: Catalog,
    val appOpener: AppOpener,
    val launchResolver: LaunchResolver,
    val settingsGateway: SettingsGateway,
    val receiverPort: ReceiverPort,
    val clock: Clock,
    val imageCache: ImageCache,
    val iconLoader: AppIconLoader,
    val capabilities: Capabilities,
    val timeStringProvider: () -> String,
    val dateStringProvider: () -> String,
    val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>
)
