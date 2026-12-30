package dev.kinotv.core.model

enum class ReceiverConnectionState {
    OFF,
    MISSING,
    UNKNOWN,
    STARTING,
    ADVERTISED,
    PAIRING,
    CONNECTING,
    STREAMING,
    STOPPING,
    ERROR
}

enum class ReceiverMode {
    OFF,
    VISIBLE,
    ALWAYS
}

enum class ReceiverMediaType {
    NONE,
    MIRROR,
    VIDEO,
    AUDIO,
    PHOTO
}

enum class ReceiverErrorCode {
    OFFLINE,
    NOT_FOUND,
    REJECTED,
    TIMEOUT,
    CRASH,
    VIDEO_UNAVAILABLE,
    AUDIO_FOCUS_DENIED,
    BUSY,
    INCOMPATIBLE_VERSION,
    UNAUTHORIZED_SIGNATURE,
    REGISTER_FAILED,
    DECODER_FAILED
}

data class ReceiverSnapshot(
    val version: Int = 1,
    val sequence: Long = 0,
    val state: ReceiverConnectionState = ReceiverConnectionState.UNKNOWN,
    val sessionId: String? = null,
    val lastErrorCode: ReceiverErrorCode? = null,
    val advertisedName: String? = null,
    val pinRequired: Boolean = true,
    val pinDisplay: String? = null,
    val senderName: String? = null,
    val installed: Boolean = false,
    val retryCount: Int = 0,
    val instanceId: String = "",
    val mode: ReceiverMode = ReceiverMode.OFF,
    val supportedModes: Set<ReceiverMode> = setOf(ReceiverMode.OFF),
    val registered: Boolean = (state == ReceiverConnectionState.ADVERTISED),
    val mediaType: ReceiverMediaType = ReceiverMediaType.NONE,
    val errorStage: String? = null,
    val isInitialSnapshot: Boolean = false,
    val localStopConfirmed: Boolean = false
) {
    companion object {
        const val ERROR_STAGE_USER_STOPPED = "user_stopped_notification"
    }
}

enum class KeyboardLayout {
    RU,
    DE,
    NUM
}

enum class SearchMode {
    SEARCH,
    RENAME_FOLDER,
    NEW_FOLDER,
    NEW_PROFILE
}

enum class ControlTab {
    CONTROLS,
    PROFILES
}

enum class ConfirmKind {
    HIDE_ITEM,
    OPEN_PROJECTIVY,
    RESET_ACCESSIBILITY,
    OPEN_BROWSER_SEARCH,
    REMOVE_FROM_FOLDER,
    AMAZON_ROLLBACK_INFO,
    ENABLE_ALWAYS_RECEIVER
}

data class ConfirmRequest(
    val kind: ConfirmKind,
    val targetId: String? = null,
    val titleKey: String,
    val hintKey: String,
    val applyKey: String
)

data class ToastMessage(
    val key: String,
    val arg: String? = null,
    val id: Long = 0
)

data class UiState(
    val stack: List<Frame>,
    val layout: Layout,
    val items: List<Item>,
    val pending: Long? = null,
    val heroRevision: Long = 0,
    val error: Failure? = null,
    val nextRequestId: Long = 1,
    val draftLayout: Layout? = null,
    val pendingOrigin: FocusId? = null,
    val heroKey: String? = null,
    val searchQuery: String = "",
    val searchKeyboard: KeyboardLayout = KeyboardLayout.RU,
    val searchMode: SearchMode = SearchMode.SEARCH,
    val searchTargetFolderId: String? = null,
    val searchTargetItemId: ItemId? = null,
    val setupStep: Int = 0,
    val setupSelectedLocale: String = layout.locale,
    val reorderSlotIndex: Int? = null,
    val reorderOrigin: String? = null,
    val reorderItemId: ItemId? = null,
    val reorderUnifiedView: Boolean = false,
    val pinAssignSlot: Int? = null,
    val folderAssignId: String? = null,
    val shelfIndex: Int = 0,
    val receiverStatus: ReceiverSnapshot = ReceiverSnapshot(),
    val toast: ToastMessage? = null,
    val startupFailuresMs: List<Long> = emptyList(),
    val safeMode: Boolean = false,
    val safeModeReason: String? = null,
    val retryUsed: Boolean = false,
    val activeWallpaperIndex: Int = 0,
    val confirmRequest: ConfirmRequest? = null,
    val sheetTitleKey: String? = null,
    val sheetProviderKey: String? = null,
    val sheetTargetId: ItemId? = null,
    val settingsDetailRow: Int = 0,
    val capabilities: Capabilities = Capabilities(),
    val lastElapsedMs: Long = 0L,
    val isVisible: Boolean = true,
    val isResumed: Boolean = false,
    val awaitingResumeAfterLaunch: Boolean = false,
    val saveInFlightRequestId: Long? = null,
    val latestPersistRequestId: Long = 0L,
    val stateLoaded: Boolean = true,
    val catalogLoaded: Boolean = false,
    val catalogQueryFailed: Boolean = false,
    val replacingPackages: Set<String> = emptySet(),
    val pendingDebugScenario: String? = null,
    val setupSaveFailed: Boolean = false,
    val userMovedHomeFocus: Boolean = false,
    val tileEditMode: Boolean = false,
    val folderRemoveMode: Boolean = false,
    val s14ModePickerOpen: Boolean = false,
    val s16ControlsVisible: Boolean = true,
    val desiredReceiverMode: ReceiverMode = ReceiverMode.OFF,
    val cancelledSessionIds: Set<String> = emptySet(),
    val receiverLastActiveEpoch: String = "",
    val receiverIpcRebindAttempted: Boolean = false,
    val retiredReceiverEpochs: Set<String> = emptySet(),
    val receiverCommandInFlight: ReceiverMode? = null,
    val receiverCommandRequestId: Long? = null,
    val receiverCapabilitiesFetched: Boolean = false,
    val receiverPausedForHiddenVisible: Boolean = false,
    val receiverStopRequestedByUser: Boolean = false,
    val receiverAwaitingVisibleReturn: Boolean = false,
    val receiverReturnGraceRequestId: Long? = null,
    val s09Tab: ControlTab = ControlTab.CONTROLS,
    val networkConnected: Boolean? = null,
    val networkTransport: String? = null,
    val homeActive: Boolean? = null,
    val bootLaunchEnabled: Boolean = false,
    val ytMusicStrategy: String = "auto",
    val pendingLaunchItemId: ItemId? = null,
    val originDockItemAvailable: Boolean = false,
    val customFontName: String? = null,
    val pendingProfileName: String? = null,
    val pendingProfileId: String? = null,
    val coverRevision: Long = 0L,
    val aerialRevision: Long = 0L,
    val heroSettling: Boolean = false,
    val coverRotation: CoverRotationState = CoverRotationState()
) {
    val top: Frame
        get() = stack.lastOrNull() ?: Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))

    val activeLayout: Layout
        get() = draftLayout ?: layout

    /**
     * Single source of truth for effective font scale across layout, navigation, focus recovery, and rendering (A4).
     */
    fun effectiveFontScale(): Float =
        maxOf(activeLayout.appearance.fontScale, capabilities.systemFontScale).coerceIn(1.0f, 1.25f)

    fun isLargeText(): Boolean = effectiveFontScale() > 1.0f

    /** Keep the readable five-column accessibility layout when text is enlarged. */
    fun libraryColumns(): Int = if (isLargeText()) 5 else 6

    /** Items rendered and navigated below the pinned dock in the unified library scene. */
    fun libraryGridItems(allItems: List<Item>): List<Item> {
        // Assignment flows operate on the full catalog. Normal browsing and unified S06a reorder
        // keep pinned items in the Dock row above, so they never appear twice in the grid.
        if (pinAssignSlot != null || folderAssignId != null) return allItems
        val pinned = activeLayout.currentProfile().pins.filterNotNull().toHashSet()
        return allItems.filterNot { it.id in pinned }
    }

    companion object {
        fun initial(
            layout: Layout = Layout.safeDefault(),
            capabilities: Capabilities = Capabilities()
        ): UiState {
            val startRoute = if (layout.onboarded) RouteId.S02 else RouteId.S01
            val startNode = if (layout.onboarded) "pin0" else "row0"
            return UiState(
                stack = listOf(Frame(startRoute, FocusId(startRoute, startNode))),
                layout = layout,
                items = emptyList(),
                setupSelectedLocale = layout.locale,
                searchKeyboard = if (layout.locale == "de") KeyboardLayout.DE else KeyboardLayout.RU,
                capabilities = capabilities
            )
        }
    }
}
