package dev.kinotv.launcher.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings

data class NetworkStatus(
    val connected: Boolean,
    val transport: String? = null
)

class SettingsGateway(private val context: Context) {
    fun isBootLaunchEnabled(): Boolean = BootLaunchPreference.isEnabled(context)
    fun openBootLaunchSettings(locale: String): Result<Unit> {
        return try {
            val intent = Intent(context, BootLaunchSettingsActivity::class.java)
                .putExtra(BootLaunchSettingsActivity.EXTRA_LOCALE, locale)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Result.success(Unit)
        } catch (e: Exception) {
            PrivacyLog.w("SettingsGateway", "Unable to open launcher boot settings")
            Result.failure(e)
        }
    }

    fun canOpenSystemSettings(): Boolean {
        val intent = Intent(Settings.ACTION_SETTINGS)
        return try {
            intent.resolveActivity(context.packageManager) != null
        } catch (_: Exception) {
            false
        }
    }

    fun openSystemSettings(): Result<Unit> {
        return try {
            val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Result.success(Unit)
        } catch (e: Exception) {
            PrivacyLog.w("SettingsGateway", "Unable to open system settings")
            Result.failure(e)
        }
    }

    fun openWifiSettings(): Result<Unit> = startFirstResolvable(wifiSettingCandidates(), "Wi-Fi")

    fun openBluetoothSettings(): Result<Unit> = startFirstResolvable(bluetoothSettingCandidates(), "Bluetooth")

    internal fun wifiSettingCandidates(): List<Intent> = listOf(
        // 1. Verified AFTKA Fire OS Settings v2 component
        Intent().setComponent(ComponentName(AMAZON_SETTINGS_V2_PKG, AMAZON_WIFI_V2_ACTIVITY)),
        // 2. Fire OS / Android network actions
        Intent(Settings.ACTION_WIFI_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(ACTION_ETHERNET_SETTINGS),
        // 3. Legacy Fire TV Settings v1 component
        Intent().setComponent(ComponentName(AMAZON_SETTINGS_V1_PKG, AMAZON_WIFI_V1_ACTIVITY)),
        // 4. Generic system settings fallback
        Intent(Settings.ACTION_SETTINGS)
    )

    internal fun bluetoothSettingCandidates(): List<Intent> = listOf(
        // 1. Verified AFTKA Fire OS Settings v2 component
        Intent().setComponent(ComponentName(AMAZON_SETTINGS_V2_PKG, AMAZON_BLUETOOTH_V2_ACTIVITY)),
        // 2. Fire OS controller / Bluetooth actions
        Intent(ACTION_AMAZON_CONTROLLERS),
        Intent(ACTION_CONTROLLERS_SETTINGS),
        // 3. Legacy Fire TV Settings v1 component
        Intent().setComponent(ComponentName(AMAZON_SETTINGS_V1_PKG, AMAZON_BLUETOOTH_V1_ACTIVITY)),
        // 4. Standard Android Bluetooth settings
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
        // 5. Generic system settings fallback
        Intent(Settings.ACTION_SETTINGS)
    )

    internal fun resolveFirstCandidate(candidates: List<Intent>): Intent? {
        val pm = context.packageManager
        for (raw in candidates) {
            val intent = Intent(raw).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = try {
                pm.resolveActivity(intent, 0)
            } catch (_: Exception) {
                null
            }
            if (resolved != null) return intent
        }
        return null
    }

    private fun startFirstResolvable(candidates: List<Intent>, label: String): Result<Unit> {
        val pm = context.packageManager
        var lastError: Exception? = null
        for (raw in candidates) {
            val intent = Intent(raw).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val canResolve = try {
                pm.resolveActivity(intent, 0) != null
            } catch (_: Exception) {
                false
            }
            if (!canResolve) continue
            try {
                context.startActivity(intent)
                return Result.success(Unit)
            } catch (e: SecurityException) {
                lastError = e
                PrivacyLog.w("SettingsGateway", "$label candidate denied by system")
            } catch (e: Exception) {
                lastError = e
                PrivacyLog.w("SettingsGateway", "$label candidate failed to launch")
            }
        }
        PrivacyLog.w("SettingsGateway", "Unable to open $label settings")
        return Result.failure(lastError ?: IllegalStateException("No resolvable $label settings activity"))
    }

    fun readNetworkStatus(): NetworkStatus {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return NetworkStatus(connected = false, transport = null)
            val network = cm.activeNetwork ?: return NetworkStatus(connected = false, transport = null)
            val caps = cm.getNetworkCapabilities(network) ?: return NetworkStatus(connected = false, transport = null)
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkStatus(connected = true, transport = TRANSPORT_ETHERNET)
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkStatus(connected = true, transport = TRANSPORT_WIFI)
                hasInternet -> NetworkStatus(connected = true, transport = TRANSPORT_OTHER)
                else -> NetworkStatus(connected = false, transport = null)
            }
        } catch (_: SecurityException) {
            NetworkStatus(connected = false, transport = null)
        } catch (_: Exception) {
            NetworkStatus(connected = false, transport = null)
        }
    }

    fun isHomeAliasEnabled(): Boolean = try {
        val comp = ComponentName(context, "${context.packageName}.HomeLauncherAlias")
        context.packageManager.getComponentEnabledSetting(comp) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    } catch (_: Exception) {
        false
    }

    fun isDefaultHome(): Boolean = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        resolved?.activityInfo?.packageName == context.packageName
    } catch (_: Exception) {
        false
    }

    companion object {
        const val AMAZON_SETTINGS_V2_PKG = "com.amazon.tv.settings.v2"
        const val AMAZON_WIFI_V2_ACTIVITY = "com.amazon.tv.settings.v2.tv.network.NetworkActivity"
        const val AMAZON_BLUETOOTH_V2_ACTIVITY =
            "com.amazon.tv.settings.v2.tv.controllers_bluetooth_devices.ControllersAndBluetoothActivity"

        const val AMAZON_SETTINGS_V1_PKG = "com.amazon.tv.settings"
        const val AMAZON_WIFI_V1_ACTIVITY = "com.amazon.tv.settings.tv.network.NetworkActivity"
        const val AMAZON_BLUETOOTH_V1_ACTIVITY = "com.amazon.tv.settings.tv.bluetooth.BluetoothActivity"

        const val ACTION_ETHERNET_SETTINGS = "android.settings.ETHERNET_SETTINGS"
        const val ACTION_AMAZON_CONTROLLERS = "com.amazon.device.settings.action.CONTROLLERS"
        const val ACTION_CONTROLLERS_SETTINGS = "android.settings.CONTROLLERS_SETTINGS"

        const val TRANSPORT_WIFI = "wifi"
        const val TRANSPORT_ETHERNET = "ethernet"
        const val TRANSPORT_OTHER = "other"
    }
}
