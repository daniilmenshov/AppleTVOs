package dev.kinotv.launcher.system

import android.os.SystemClock
import java.util.Locale

/**
 * Snapshot of monotonic launch timings for a single launch requestId.
 * Contains zero PII (no package names, activity names, or app titles).
 */
data class LaunchTrace(
    val requestId: Long,
    val keyUpNs: Long,
    val uiBindNs: Long,
    val launchBeginNs: Long,
    val resolveDoneNs: Long,
    val startActivityDoneNs: Long,
    val succeeded: Boolean
) {
    val uiBindMs: Double
        get() = if (uiBindNs > 0L) uiBindNs / 1_000_000.0 else 0.0

    val keyUpToBeginMs: Double
        get() = if (keyUpNs > 0L && launchBeginNs >= keyUpNs) (launchBeginNs - keyUpNs) / 1_000_000.0 else 0.0

    val resolveMs: Double
        get() = if (launchBeginNs > 0L && resolveDoneNs >= launchBeginNs) (resolveDoneNs - launchBeginNs) / 1_000_000.0 else 0.0

    val startActivityMs: Double
        get() = if (resolveDoneNs > 0L && startActivityDoneNs >= resolveDoneNs) (startActivityDoneNs - resolveDoneNs) / 1_000_000.0 else 0.0

    val keyUpToStartActivityMs: Double
        get() = if (keyUpNs > 0L && startActivityDoneNs >= keyUpNs) (startActivityDoneNs - keyUpNs) / 1_000_000.0 else 0.0
}

/**
 * Monotonic launch telemetry correlated by requestId (M6.10.2a).
 * Keeps a bounded ring buffer of the last 16 traces and logs a single privacy-safe summary line.
 */
object LaunchMetrics {
    private const val MAX_TRACES = 16

    private data class ActiveTrace(
        val keyUpNs: Long,
        val uiBindNs: Long,
        val launchBeginNs: Long,
        var resolveDoneNs: Long = 0L
    )

    private val lock = Any()
    private val completed = ArrayDeque<LaunchTrace>(MAX_TRACES)
    private val active = HashMap<Long, ActiveTrace>()
    private var lastKeyUpNs: Long = 0L
    private var lastUiBindNs: Long = 0L

    fun recordKeyUp(nowNs: Long = SystemClock.elapsedRealtimeNanos()) {
        synchronized(lock) {
            lastKeyUpNs = nowNs
        }
    }

    fun recordUiBind(durationNs: Long) {
        if (durationNs < 0L) return
        synchronized(lock) {
            lastUiBindNs = durationNs
        }
    }

    fun beginLaunch(requestId: Long, nowNs: Long = SystemClock.elapsedRealtimeNanos()) {
        if (requestId < 0L) return
        synchronized(lock) {
            active[requestId] = ActiveTrace(
                keyUpNs = lastKeyUpNs,
                uiBindNs = lastUiBindNs,
                launchBeginNs = nowNs
            )
            // Keep active map bounded in case of interrupted flows.
            if (active.size > MAX_TRACES) {
                val oldestKey = active.keys.minOrNull()
                if (oldestKey != null) active.remove(oldestKey)
            }
        }
    }

    fun markResolveDone(requestId: Long, nowNs: Long = SystemClock.elapsedRealtimeNanos()) {
        if (requestId < 0L) return
        synchronized(lock) {
            val entry = active[requestId] ?: return
            if (entry.resolveDoneNs == 0L) {
                entry.resolveDoneNs = nowNs
            }
        }
    }

    fun markStartActivityDone(
        requestId: Long,
        succeeded: Boolean,
        nowNs: Long = SystemClock.elapsedRealtimeNanos()
    ) {
        if (requestId < 0L) return
        val trace = synchronized(lock) {
            val entry = active.remove(requestId) ?: return
            val resolvedAt = if (entry.resolveDoneNs > 0L) entry.resolveDoneNs else nowNs
            val built = LaunchTrace(
                requestId = requestId,
                keyUpNs = entry.keyUpNs,
                uiBindNs = entry.uiBindNs,
                launchBeginNs = entry.launchBeginNs,
                resolveDoneNs = resolvedAt,
                startActivityDoneNs = nowNs,
                succeeded = succeeded
            )
            if (completed.size >= MAX_TRACES) {
                completed.removeFirst()
            }
            completed.addLast(built)
            built
        }
        PrivacyLog.i(
            "LaunchMetrics",
            String.format(
                Locale.US,
                "req=%d ok=%s bind=%.2fms keyToBegin=%.2fms resolve=%.2fms start=%.2fms total=%.2fms",
                trace.requestId,
                trace.succeeded,
                trace.uiBindMs,
                trace.keyUpToBeginMs,
                trace.resolveMs,
                trace.startActivityMs,
                trace.keyUpToStartActivityMs
            )
        )
    }

    fun lastTrace(): LaunchTrace? = synchronized(lock) { completed.lastOrNull() }

    fun traces(): List<LaunchTrace> = synchronized(lock) { completed.toList() }

    fun clear() {
        synchronized(lock) {
            completed.clear()
            active.clear()
            lastKeyUpNs = 0L
            lastUiBindNs = 0L
        }
    }
}
