package dev.kinotv.launcher.integration

import android.content.Context
import android.content.pm.PackageManager
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.ports.ReceiverPort
import dev.kinotv.launcher.system.LaunchResolver

/**
 * External AirShow integration in P0 disabled mode (SPEC §6.2, T25).
 * Without signed AIDL v1 IPC, status is strictly UNKNOWN/MISSING/OFF — NEVER "Connected".
 */
class ExternalReceiver(
    private val context: Context,
    private val launchResolver: LaunchResolver,
    private val isFeatureEnabled: () -> Boolean
) : ReceiverPort {

    override fun snapshot(): ReceiverSnapshot {
        val installed = isAirShowInstalled()
        val enabled = isFeatureEnabled()
        val state = when {
            !enabled -> ReceiverConnectionState.OFF
            !installed -> ReceiverConnectionState.MISSING
            else -> ReceiverConnectionState.UNKNOWN
        }
        return ReceiverSnapshot(
            version = 1,
            sequence = 0,
            state = state,
            installed = installed,
            advertisedName = null,
            pinRequired = true
        )
    }

    override fun openSettings(): Result<Unit> {
        if (!isFeatureEnabled()) {
            return Result.failure(IllegalStateException(Failure.ReceiverFailed().userMessageKey))
        }
        return launchResolver.openPackage(AIRSHOW_PACKAGE)
    }

    fun isAirShowInstalled(): Boolean = try {
        val info = context.packageManager.getApplicationInfo(AIRSHOW_PACKAGE, 0)
        info.enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        false
    }

    companion object {
        const val AIRSHOW_PACKAGE = "app.airshow.tv"
    }
}
