package dev.kinotv.launcher.system

import android.content.Context
import android.content.Intent
import android.provider.Settings

class SettingsGateway(private val context: Context) {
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
}
