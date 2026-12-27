package dev.kinotv.launcher.system

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import dev.kinotv.launcher.HomeActivity
import dev.kinotv.launcher.R
import java.util.Locale

/** Local, opt-in setting for opening the launcher once after a full device boot. */
object BootLaunchPreference {
    private const val PREFS_NAME = "kino_boot_launch"
    private const val KEY_ENABLED = "start_launcher_after_boot"

    fun isEnabled(context: Context): Boolean = context
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    /** True only when this build declares the opt-in boot component. */
    fun isAvailable(context: Context): Boolean = try {
        context.packageManager.getReceiverInfo(ComponentName(context, BootCompletedReceiver::class.java), 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}

/** Small settings screen kept outside HomeActivity so launcher render/lifecycle stays isolated. */
class BootLaunchSettingsActivity : Activity() {
    private var selected = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = if (BootLaunchPreference.isEnabled(this)) 1 else 0

        val language = intent.getStringExtra(EXTRA_LOCALE)?.takeIf { it == "ru" || it == "de" }
        val dialogContext = if (language != null) {
            val config = android.content.res.Configuration(resources.configuration).apply {
                setLocale(Locale.forLanguageTag(language))
            }
            createConfigurationContext(config)
        } else this
        // Keep the Activity's window token; dialogContext is only used for strings/locale.
        val builder = AlertDialog.Builder(this)
            .setTitle(dialogContext.getString(R.string.settings_boot_launch_title))

        if (!BootLaunchPreference.isAvailable(this)) {
            builder
                .setMessage(dialogContext.getString(R.string.settings_boot_launch_unavailable))
                .setPositiveButton(dialogContext.getString(R.string.action_close)) { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
            return
        }

        val dialog = builder
            .setSingleChoiceItems(
                arrayOf(dialogContext.getString(R.string.state_off), dialogContext.getString(R.string.state_on)),
                selected
            ) { _, which -> selected = which.coerceIn(0, 1) }
            .setPositiveButton(dialogContext.getString(R.string.action_save)) { clickedDialog, _ ->
                val checked = (clickedDialog as? AlertDialog)?.listView?.checkedItemPosition
                BootLaunchPreference.setEnabled(this, (checked ?: selected) == 1)
                finish()
            }
            .setNegativeButton(dialogContext.getString(R.string.action_cancel)) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .create()
        dialog.setOnShowListener {
            // Focus the choice list first so DPAD/OK works predictably on TV remotes.
            dialog.listView.requestFocus()
        }
        dialog.show()
    }

    companion object {
        const val EXTRA_LOCALE = "dev.kinotv.launcher.extra.BOOT_LAUNCH_LOCALE"
    }
}

/** Launcher-only boot receiver. It never starts or signals the AirPlay receiver. */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED || !BootLaunchPreference.isEnabled(context)) return

        try {
            context.startActivity(
                Intent(context, HomeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (_: SecurityException) {
            PrivacyLog.w("BootCompletedReceiver", "Fire OS blocked launcher auto-start; open KinoTV from Apps")
        } catch (_: RuntimeException) {
            PrivacyLog.w("BootCompletedReceiver", "Launcher auto-start failed; open KinoTV from Apps")
        }
    }
}
