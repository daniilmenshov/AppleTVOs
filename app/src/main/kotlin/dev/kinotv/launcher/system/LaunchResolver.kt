package dev.kinotv.launcher.system

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.ports.AppOpener
import dev.kinotv.launcher.integration.AppLinks
import kotlin.math.roundToInt

object LaunchTransitionOptions {
    fun fromView(view: View?): Bundle? {
        if (view == null || view.width <= 0 || view.height <= 0) return null
        val sw = (view.width * view.scaleX).roundToInt().coerceAtLeast(1)
        val sh = (view.height * view.scaleY).roundToInt().coerceAtLeast(1)
        val startX = ((view.width - sw) / 2f).roundToInt()
        val startY = ((view.height - sh) / 2f).roundToInt()
        return try {
            ActivityOptions.makeScaleUpAnimation(view, startX, startY, sw, sh).toBundle()
        } catch (_: Throwable) {
            null
        }
    }
}

class LaunchFailureException(val failure: Failure, cause: Throwable? = null) :
    RuntimeException(failure.userMessageKey, cause)

enum class LaunchTargetType {
    LEANBACK,
    LAUNCHER,
    EXPLICIT_EXPORTED,
    NONE
}

/**
 * Pure launch policy helper (T17, T18) testable without Android framework.
 */
object LaunchPolicy {
    fun chooseTarget(
        packageName: String,
        ownPackageName: String,
        enabled: Boolean,
        hasLeanback: Boolean,
        hasLauncher: Boolean,
        hasExportedActivity: Boolean
    ): Result<LaunchTargetType> {
        if (packageName == ownPackageName) {
            return Result.failure(LaunchFailureException(Failure.Denied(packageName)))
        }
        if (!enabled) {
            return Result.failure(LaunchFailureException(Failure.MissingApp(packageName)))
        }
        return when {
            hasLeanback -> Result.success(LaunchTargetType.LEANBACK)
            hasLauncher -> Result.success(LaunchTargetType.LAUNCHER)
            hasExportedActivity -> Result.success(LaunchTargetType.EXPLICIT_EXPORTED)
            else -> Result.failure(LaunchFailureException(Failure.NotExported(packageName)))
        }
    }
}

/**
 * Resolves explicit launch intents matching SPEC §3 order:
 * leanback -> launcher -> exported activity of the same package.
 * Never enables disabled packages, never launches own package, catches exceptions cleanly.
 */
class LaunchResolver(private val context: Context) : AppOpener {

    override fun open(id: ItemId): Result<Unit> = open(id, options = null, requestId = -1L)

    fun open(id: ItemId, options: Bundle?, requestId: Long = -1L): Result<Unit> {
        val pkg = id.packageNameOrNull
        if (pkg == null) {
            LaunchMetrics.markResolveDone(requestId)
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            return Result.failure(LaunchFailureException(Failure.MissingApp(id.raw)))
        }
        return openPackage(pkg, options, requestId)
    }

    fun openPackage(packageName: String, options: Bundle? = null, requestId: Long = -1L): Result<Unit> {
        if (packageName == context.packageName) {
            LaunchMetrics.markResolveDone(requestId)
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            return Result.failure(LaunchFailureException(Failure.Denied(packageName)))
        }
        val pm = context.packageManager
        val appInfo = try {
            pm.getApplicationInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            LaunchMetrics.markResolveDone(requestId)
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            return Result.failure(LaunchFailureException(Failure.MissingApp(packageName)))
        } catch (e: SecurityException) {
            LaunchMetrics.markResolveDone(requestId)
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            return Result.failure(LaunchFailureException(Failure.Denied(packageName), e))
        }

        val leanbackIntent = pm.getLeanbackLaunchIntentForPackage(packageName)
        val launcherIntent = pm.getLaunchIntentForPackage(packageName)
        val exportedIntent = if (leanbackIntent == null && launcherIntent == null) {
            findExportedMainIntent(pm, packageName)
        } else null

        val decision = LaunchPolicy.chooseTarget(
            packageName = packageName,
            ownPackageName = context.packageName,
            enabled = appInfo.enabled,
            hasLeanback = leanbackIntent != null,
            hasLauncher = launcherIntent != null,
            hasExportedActivity = exportedIntent != null
        )

        val chosen = decision.getOrElse {
            LaunchMetrics.markResolveDone(requestId)
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            return Result.failure(it)
        }
        val intent = when (chosen) {
            LaunchTargetType.LEANBACK -> leanbackIntent
            LaunchTargetType.LAUNCHER -> launcherIntent
            LaunchTargetType.EXPLICIT_EXPORTED -> exportedIntent
            LaunchTargetType.NONE -> null
        }
        if (intent == null) {
            LaunchMetrics.markResolveDone(requestId)
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            return Result.failure(LaunchFailureException(Failure.NotExported(packageName)))
        }

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        LaunchMetrics.markResolveDone(requestId)
        return startSafely(intent, packageName, options, requestId)
    }

    fun openAppInfo(packageName: String): Result<Unit> {
        if (packageName.isBlank()) {
            return Result.failure(LaunchFailureException(Failure.MissingApp()))
        }
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, packageName)
    }

    fun openBrowserQuery(rawQuery: String): Result<Unit> {
        val url = AppLinks.buildHttpsSearchUrl(rawQuery)
            ?: return Result.failure(LaunchFailureException(Failure.Offline("invalid_query")))
        if (!AppLinks.isAllowedHttpsUrl(url)) {
            return Result.failure(LaunchFailureException(Failure.Denied("disallowed_url")))
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            `package` = AppLinks.SILK_PACKAGE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(intent, AppLinks.SILK_PACKAGE)
    }

    fun openYouTubeMusic(
        strategy: YtMusicStrategy = YtMusicStrategy.AUTO,
        options: Bundle? = null,
        requestId: Long = -1L
    ): Result<Unit> {
        val pm = context.packageManager
        val tryAppDeepLink = {
            if (AppLinks.isAllowedYtMusicUrl(AppLinks.YT_MUSIC_APP_URL)) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppLinks.YT_MUSIC_APP_URL)).apply {
                    `package` = AppLinks.YOUTUBE_TV_PACKAGE
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val canResolve = try {
                    intent.resolveActivity(pm) != null
                } catch (_: Exception) {
                    false
                }
                if (canResolve) {
                    LaunchMetrics.markResolveDone(requestId)
                    startSafely(intent, AppLinks.YOUTUBE_TV_PACKAGE, options, requestId)
                } else null
            } else null
        }
        val trySilkWeb = {
            if (AppLinks.isAllowedYtMusicUrl(AppLinks.YT_MUSIC_WEB_URL)) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppLinks.YT_MUSIC_WEB_URL)).apply {
                    `package` = AppLinks.SILK_PACKAGE
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val canResolve = try {
                    intent.resolveActivity(pm) != null
                } catch (_: Exception) {
                    false
                }
                if (canResolve) {
                    LaunchMetrics.markResolveDone(requestId)
                    startSafely(intent, AppLinks.SILK_PACKAGE, options, requestId)
                } else null
            } else null
        }
        val steps: List<() -> Result<Unit>?> = when (strategy) {
            YtMusicStrategy.AUTO -> listOf(
                tryAppDeepLink,
                trySilkWeb,
                { openPackage(AppLinks.YOUTUBE_TV_PACKAGE, options, requestId) }
            )
            YtMusicStrategy.YOUTUBE -> listOf(
                tryAppDeepLink,
                { openPackage(AppLinks.YOUTUBE_TV_PACKAGE, options, requestId) }
            )
            YtMusicStrategy.SILK_WEB -> listOf(
                trySilkWeb
            )
        }
        var lastFailure: Result<Unit>? = null
        for (step in steps) {
            val res = step() ?: continue
            if (res.isSuccess) return res
            lastFailure = res
        }
        if (lastFailure == null) {
            LaunchMetrics.markResolveDone(requestId)
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
        }
        val fallbackPkg = if (strategy == YtMusicStrategy.SILK_WEB) AppLinks.SILK_PACKAGE else AppLinks.YOUTUBE_TV_PACKAGE
        return lastFailure ?: Result.failure(LaunchFailureException(Failure.MissingApp(fallbackPkg)))
    }

    fun isPackageAvailable(packageName: String): Boolean = try {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        info.enabled
    } catch (_: Exception) {
        false
    }

    private fun findExportedMainIntent(pm: PackageManager, packageName: String): Intent? {
        val query = Intent(Intent.ACTION_MAIN).setPackage(packageName)
        val activities = try {
            pm.queryIntentActivities(query, 0)
        } catch (_: Exception) {
            return null
        }
        val exported = activities.firstOrNull { it.activityInfo?.exported == true && it.activityInfo.enabled }
            ?: return null
        return Intent(Intent.ACTION_MAIN).setClassName(packageName, exported.activityInfo.name)
    }

    private fun startSafely(
        intent: Intent,
        pkg: String,
        options: Bundle? = null,
        requestId: Long = -1L
    ): Result<Unit> {
        return try {
            if (options != null) {
                context.startActivity(intent, options)
            } else {
                context.startActivity(intent)
            }
            LaunchMetrics.markStartActivityDone(requestId, succeeded = true)
            Result.success(Unit)
        } catch (e: ActivityNotFoundException) {
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            PrivacyLog.w("LaunchResolver", "Activity not found for $pkg")
            Result.failure(LaunchFailureException(Failure.MissingApp(pkg), e))
        } catch (e: SecurityException) {
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            PrivacyLog.w("LaunchResolver", "Launch denied for $pkg")
            Result.failure(LaunchFailureException(Failure.Denied(pkg), e))
        } catch (e: Exception) {
            LaunchMetrics.markStartActivityDone(requestId, succeeded = false)
            PrivacyLog.w("LaunchResolver", "Launch failed for $pkg")
            Result.failure(LaunchFailureException(Failure.NotExported(pkg), e))
        }
    }
}
