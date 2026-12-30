package dev.kinotv.core.state

import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot

enum class Direction {
    LEFT,
    RIGHT,
    UP,
    DOWN
}

sealed interface Action {
    data class Boot(val elapsedMs: Long = 0L) : Action
    data class Resume(val elapsedMs: Long = 0L) : Action
    data class Pause(val elapsedMs: Long = 0L) : Action
    data class NewIntentHome(val elapsedMs: Long = 0L) : Action
    data class PackageChanged(val packages: Set<String> = emptySet()) : Action

    data class StateReady(val layout: Layout, val safeModeReason: String? = null) : Action
    data class StateCorrupt(val failure: Failure, val fallback: Layout) : Action
    data class CatalogReady(val items: List<Item>) : Action
    data class CatalogFailed(val failure: Failure) : Action
    data class PackageReplacing(val packageName: String, val replacing: Boolean) : Action

    data class Move(val dir: Direction, val isRepeat: Boolean = false) : Action
    data object Select : Action
    data object LongSelect : Action
    data object Back : Action
    data object Menu : Action

    data class LaunchStarted(val requestId: Long) : Action
    data class LaunchFailed(val requestId: Long, val failure: Failure) : Action
    data class LaunchTimeout(val requestId: Long) : Action

    data class CommitDraft(val elapsedMs: Long = 0L) : Action
    data class Saved(val requestId: Long, val committed: Layout) : Action
    data class SaveFailed(val requestId: Long, val failure: Failure) : Action

    data class HeroReady(val revision: Long, val key: String) : Action

    data class IdleTick(val elapsedMs: Long) : Action
    data object IdleTimeout : Action
    data object Wake : Action
    data object WallpaperCycle : Action
    data class Visibility(val visible: Boolean) : Action

    data class ReceiverChanged(val snapshot: ReceiverSnapshot) : Action
    data object ReceiverRetry : Action
    data class SessionEnded(val sessionId: String) : Action
    data class IncomingSession(val sessionId: String, val senderName: String, val pinDisplay: String?) : Action
    data class SessionAccepted(val sessionId: String) : Action
    data class SessionRejected(val sessionId: String) : Action
    data class FirstFrameRendered(
        val sessionId: String,
        val mediaType: ReceiverMediaType = ReceiverMediaType.MIRROR
    ) : Action
    data class SetReceiverMode(val mode: ReceiverMode) : Action
    data class ReceiverDisconnected(val instanceId: String) : Action
    data class ReceiverError(
        val errorCode: ReceiverErrorCode,
        val errorStage: String? = null,
        val sessionId: String? = null
    ) : Action
    data class PairingTimeout(val sessionId: String) : Action
    data class ConnectTimeout(val sessionId: String) : Action
    data object StartTimeout : Action
    data class ReceiverOperationTimeout(val requestId: Long) : Action
    data class SessionReturnGraceTimeout(val requestId: Long) : Action
    data object HideStreamBar : Action
    data object ShowStreamBar : Action

    data object ConfirmAction : Action
    data object CancelConfirm : Action
    data object DismissToast : Action
    data object SettingsOpenFailed : Action

    data class NetworkStatusChanged(val connected: Boolean, val transport: String? = null) : Action
    data class HomeStatusChanged(val active: Boolean, val bootLaunchEnabled: Boolean = false) : Action
    data class YtMusicStrategyChanged(val strategy: String) : Action
    data class RemoveRecent(val itemId: ItemId) : Action
    data class ProfileAvatarSelected(val profileId: String, val avatarSpec: String) : Action
    data object ProfilePhotoPickerUnavailable : Action
    data class CustomFontChanged(val fontName: String?, val showToast: Boolean = false) : Action
    data object CustomFontNotFound : Action
    data class CoverStatusUpdated(val revision: Long, val toastKey: String? = null, val cacheEpoch: Long? = null) : Action
    data class CoverPoolUpdated(val snapshot: dev.kinotv.core.model.CoverPoolSnapshot, val nowMs: Long = 0L) : Action
    data class CoverFrameVisible(
        val generation: Long,
        val entryId: String,
        val contentVersion: String,
        val nowMs: Long
    ) : Action
    data class CoverRotationTick(val generation: Long, val nowMs: Long) : Action
    data class AerialCatalogUpdated(val revision: Long, val toastKey: String? = null) : Action

    data class StartupFailure(val elapsedMs: Long, val reason: String) : Action
    data class DebugOpenScenario(val screenId: String) : Action
}
