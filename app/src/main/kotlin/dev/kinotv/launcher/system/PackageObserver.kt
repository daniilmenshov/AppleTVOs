package dev.kinotv.launcher.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper

/**
 * Pure filter decision helper for package update events (T19).
 * EXTRA_REPLACING=true must NOT treat the package as deleted.
 */
object PackageEventFilter {
    fun shouldDropPinOnRemove(action: String?, isReplacing: Boolean): Boolean {
        return action == Intent.ACTION_PACKAGE_REMOVED && !isReplacing
    }
}

/**
 * Observes PACKAGE_ADDED/REMOVED/CHANGED/REPLACED with 250ms coalescing (SPEC §2.1).
 * Registered strictly in onStart and unregistered in onStop.
 */
class PackageObserver(
    private val context: Context,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val onPackagesChanged: (Set<String>) -> Unit,
    private val onPackageReplacing: ((String, Boolean) -> Unit)? = null
) : BroadcastReceiver() {

    private var registered = false
    private val pendingPackages = LinkedHashSet<String>()
    private val flushRunnable = Runnable {
        if (pendingPackages.isNotEmpty()) {
            val batch = HashSet(pendingPackages)
            pendingPackages.clear()
            onPackagesChanged(batch)
        }
    }

    fun register() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        context.registerReceiver(this, filter)
        registered = true
    }

    fun unregister() {
        if (!registered) return
        handler.removeCallbacks(flushRunnable)
        pendingPackages.clear()
        try {
            context.unregisterReceiver(this)
        } catch (_: IllegalArgumentException) {
            // Already unregistered
        }
        registered = false
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        val pkg = intent.data?.schemeSpecificPart ?: return
        val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        if (action == Intent.ACTION_PACKAGE_REMOVED && replacing) {
            // Package is updating in place; keep pin position intact and flag updating state (T19)
            onPackageReplacing?.invoke(pkg, true)
            return
        }
        if (action == Intent.ACTION_PACKAGE_REPLACED || action == Intent.ACTION_PACKAGE_ADDED) {
            onPackageReplacing?.invoke(pkg, false)
        }
        pendingPackages.add(pkg)
        handler.removeCallbacks(flushRunnable)
        handler.postDelayed(flushRunnable, COALESCE_MS)
    }

    companion object {
        const val COALESCE_MS = 250L
    }
}
