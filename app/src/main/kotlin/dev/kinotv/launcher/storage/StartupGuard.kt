package dev.kinotv.launcher.storage

import dev.kinotv.core.model.JsonCodec
import dev.kinotv.core.state.KinoReducer
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class StartupCheckResult(
    val failuresWithinWindowMs: List<Long>,
    val tripped: Boolean
)

/**
 * Persistent cross-process crash-loop detector (SPEC T29 / REVIEW-M31):
 * - Marks an in-flight startup on process launch before the first healthy drawn frame.
 * - Resets cleanly on first actual drawn healthy frame OR normal user Back exit.
 * - Offloads marker writes onto a dedicated ordered single-thread executor so UI thread never blocks.
 * - If 2 unfinished startups occur within 60 seconds across process restarts, trips Safe Mode (S25).
 */
class StartupGuard(
    private val backend: AtomicFileBackend,
    private val windowMs: Long = KinoReducer.STARTUP_LOOP_WINDOW_MS
) {
    constructor(filesDir: File, windowMs: Long = KinoReducer.STARTUP_LOOP_WINDOW_MS) : this(
        backend = AndroidAtomicFileBackend(File(File(filesDir, "kino"), "startup-guard.json")),
        windowMs = windowMs
    )

    private data class GuardRecord(
        val inFlightStartMs: Long?,
        val failuresMs: List<Long>
    )

    private var cachedRecord: GuardRecord? = null
    private val guardExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-guard").apply { isDaemon = true }
    }

    @Synchronized
    fun onProcessStart(nowMs: Long): StartupCheckResult {
        val previous = readRecordLocked()
        val updatedFailures = previous.failuresMs
            .filter { ts -> nowMs - ts in 0L..windowMs }
            .toMutableList()
        val prevInFlight = previous.inFlightStartMs
        if (prevInFlight != null && nowMs - prevInFlight in 0L..windowMs) {
            updatedFailures.add(prevInFlight)
        }
        val capped = updatedFailures.takeLast(4)
        val next = GuardRecord(inFlightStartMs = nowMs, failuresMs = capped)
        cachedRecord = next
        enqueueWrite(next)
        return StartupCheckResult(
            failuresWithinWindowMs = capped,
            tripped = capped.size >= 2
        )
    }

    @Synchronized
    fun onFirstHealthyFrame() {
        val next = GuardRecord(inFlightStartMs = null, failuresMs = emptyList())
        cachedRecord = next
        enqueueWrite(next)
    }

    @Synchronized
    fun onCleanExit() {
        val current = readRecordLocked()
        if (current.inFlightStartMs != null) {
            val next = current.copy(inFlightStartMs = null)
            cachedRecord = next
            enqueueWrite(next)
        }
    }

    /**
     * Waits for queued ordered marker writes to finish (for deterministic tests / clean shutdown).
     */
    fun awaitIdle(timeoutMs: Long = 2_000L): Boolean {
        val latch = CountDownLatch(1)
        return try {
            guardExecutor.execute { latch.countDown() }
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    private fun readRecordLocked(): GuardRecord {
        cachedRecord?.let { return it }
        val loaded = readRecordFromDisk()
        cachedRecord = loaded
        return loaded
    }

    private fun enqueueWrite(record: GuardRecord) {
        try {
            guardExecutor.execute { writeRecordSync(record) }
        } catch (_: Exception) {
            // Never crash launcher on guard write failure
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun readRecordFromDisk(): GuardRecord {
        if (!backend.exists()) return GuardRecord(null, emptyList())
        return try {
            val raw = String(backend.readFully(), StandardCharsets.UTF_8)
            val map = JsonCodec.parse(raw) as? Map<String, Any?> ?: return GuardRecord(null, emptyList())
            val inFlight = (map["inFlightStartMs"] as? Number)?.toLong()
            val failures = (map["failuresMs"] as? List<Any?>).orEmpty()
                .mapNotNull { (it as? Number)?.toLong() }
            GuardRecord(inFlight, failures)
        } catch (_: Exception) {
            GuardRecord(null, emptyList())
        }
    }

    private fun writeRecordSync(record: GuardRecord) {
        try {
            val root = linkedMapOf<String, Any?>(
                "inFlightStartMs" to record.inFlightStartMs,
                "failuresMs" to record.failuresMs
            )
            val bytes = JsonCodec.stringify(root, pretty = false).toByteArray(StandardCharsets.UTF_8)
            backend.writeAtomically(bytes)
        } catch (_: Exception) {
            // Never crash launcher on guard write failure
        }
    }
}
