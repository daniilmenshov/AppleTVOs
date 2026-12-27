package dev.kinotv.core.ports

import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot

interface ReceiverPort {
    fun snapshot(): ReceiverSnapshot
    fun probeLocalStatus(): ReceiverSnapshot = snapshot()
    fun setLocale(locale: String) {}
    fun updateIntent(mode: ReceiverMode, requestId: Long) {}
    fun openSettings(): Result<Unit>
    fun setMode(mode: ReceiverMode, requestId: Long): Result<Unit> =
        Result.failure(UnsupportedOperationException("IPC unavailable"))
    fun reject(sessionId: String, requestId: Long, reason: String = "user_rejected"): Result<Unit> =
        Result.success(Unit)
    fun stop(sessionId: String, requestId: Long): Result<Unit> =
        Result.success(Unit)
    fun startObserving(onSnapshot: (ReceiverSnapshot) -> Unit, onDisconnected: (String) -> Unit) {}
    fun stopObserving() {}
    fun openSessionUi(): Result<Unit> = openSettings()
}
