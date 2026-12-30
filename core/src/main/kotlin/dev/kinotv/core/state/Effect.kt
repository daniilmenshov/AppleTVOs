package dev.kinotv.core.state

import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverMode

sealed interface Effect {
    data object LoadState : Effect
    data class QueryApps(val locale: String, val coalesceMs: Long = 0L) : Effect
    data class ScheduleHero(val itemId: ItemId?, val revision: Long, val delayMs: Long = 300L) : Effect
    data class Launch(val itemId: ItemId, val requestId: Long) : Effect
    data class LaunchPackage(val packageName: String, val requestId: Long) : Effect
    data object OpenSystemSettings : Effect
    data object OpenWifiSettings : Effect
    data object OpenBluetoothSettings : Effect
    data object RefreshNetworkStatus : Effect
    data class OpenYouTubeMusic(val requestId: Long) : Effect
    data object CycleYtMusicStrategy : Effect
    data class OpenBootLaunchSettings(val locale: String) : Effect
    data class OpenAppInfo(val packageName: String) : Effect
    data class OpenBrowserQuery(val query: String) : Effect
    data object OpenExternalReceiver : Effect
    data class Persist(val next: Layout, val requestId: Long) : Effect
    data class StartIdleTimer(val delayMs: Long) : Effect
    data class StartWallpaperCycle(val intervalMs: Long = 60_000L) : Effect
    data object CancelWork : Effect
    data class ApplyLocale(val locale: String) : Effect
    data class ScheduleLaunchTimeout(val requestId: Long, val delayMs: Long = 2500L) : Effect
    data object FinishActivity : Effect
    data class ShowToast(val key: String, val durationMs: Long = 3000L) : Effect
    data object RefreshReceiver : Effect
    data object ProbeReceiver : Effect
    data object DisconnectReceiver : Effect
    data class SyncReceiverLocale(val locale: String) : Effect
    data class SetReceiverMode(val mode: ReceiverMode, val requestId: Long) : Effect
    data class RejectReceiverSession(
        val sessionId: String,
        val requestId: Long,
        val reason: String = "rejected"
    ) : Effect
    data class StopReceiverSession(val sessionId: String, val requestId: Long) : Effect
    data object OpenReceiverSessionUi : Effect
    data class ScheduleStartTimeout(val delayMs: Long = 10_000L, val requestId: Long = 0L) : Effect
    data class SchedulePairingTimeout(val sessionId: String, val delayMs: Long = 60_000L) : Effect
    data class ScheduleConnectTimeout(val sessionId: String, val delayMs: Long = 10_000L) : Effect
    data class ScheduleStreamBarHide(val delayMs: Long = 3_000L) : Effect
    data class ScheduleSessionReturnGrace(val delayMs: Long = 1_500L, val requestId: Long) : Effect
    data object CancelReceiverTimers : Effect
    data class PickProfilePhoto(val profileId: String) : Effect
    data object ImportCustomFontFromFolder : Effect
    data object PickCustomFontFile : Effect
    data object ResetCustomFont : Effect
    data class ToggleCoverSource(val source: String) : Effect
    data object ImportCoverConfig : Effect
    data object RefreshDynamicCovers : Effect
    data object ClearCoverCache : Effect
    data class ScheduleCoverRotation(val generation: Long, val delayMs: Long = 9_000L) : Effect
    data object CancelCoverRotation : Effect
    data object CycleAerialCategory : Effect
    data object PickAerialVideoFile : Effect
}
