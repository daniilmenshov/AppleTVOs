package dev.kinotv.core.state

import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.CatalogClassifier
import dev.kinotv.core.model.ConfirmKind
import dev.kinotv.core.model.ConfirmRequest
import dev.kinotv.core.model.ControlTab
import dev.kinotv.core.model.CoverCursor
import dev.kinotv.core.model.CoverCursorKey
import dev.kinotv.core.model.CoverPoolSnapshot
import dev.kinotv.core.model.CoverProviderKind
import dev.kinotv.core.model.CoverRotationState
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.KeyboardLayout
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutValidationResult
import dev.kinotv.core.model.LayoutValidator
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.SearchMode
import dev.kinotv.core.model.ToastMessage
import dev.kinotv.core.model.UiState
import dev.kinotv.core.search.Normalizer
import dev.kinotv.core.search.SearchIndex

fun interface Reducer {
    fun reduce(s: UiState, a: Action): Transition
}

class KinoReducer(
    private val searchIndex: SearchIndex = SearchIndex()
) : Reducer {

    override fun reduce(s: UiState, a: Action): Transition {
        val raw = reduceInternal(s, a)
        val rotated = finalizeCoverRotation(s, a, raw)
        return finalizeIdleTimer(s, a, rotated)
    }

    private fun reduceInternal(s: UiState, a: Action): Transition {
        return when (a) {
            is Action.Boot -> onBoot(s, a)
            is Action.Resume -> onResume(s, a)
            is Action.Pause -> onPause(s, a)
            is Action.NewIntentHome -> onNewIntentHome(s, a)
            is Action.PackageChanged -> {
                val effects = mutableListOf<Effect>(
                    Effect.QueryApps(s.activeLayout.locale, coalesceMs = PACKAGE_COALESCE_MS)
                )
                if (s.capabilities.receiverIpcAvailable &&
                    (a.packages.isEmpty() || "dev.kinotv.receiver.lab" in a.packages)
                ) {
                    effects.add(Effect.ProbeReceiver)
                }
                Transition(
                    s.copy(replacingPackages = s.replacingPackages - a.packages),
                    effects
                )
            }
            is Action.PackageReplacing -> Transition(
                s.copy(
                    replacingPackages = if (a.replacing) {
                        s.replacingPackages + a.packageName
                    } else {
                        s.replacingPackages - a.packageName
                    }
                )
            )
            is Action.StateReady -> onStateReady(s, a)
            is Action.StateCorrupt -> onStateCorrupt(s, a)
            is Action.CatalogReady -> onCatalogReady(s, a)
            is Action.CatalogFailed -> onCatalogFailed(s, a)
            is Action.Move -> onMove(s, a.dir, a.isRepeat)
            is Action.Select -> onSelect(s)
            is Action.LongSelect -> onLongSelect(s)
            is Action.Back -> onBack(s)
            is Action.Menu -> onMenu(s)
            is Action.LaunchStarted -> onLaunchStarted(s, a.requestId)
            is Action.LaunchFailed -> onLaunchFailed(s, a.requestId, a.failure)
            is Action.LaunchTimeout -> onLaunchTimeout(s, a.requestId)
            is Action.CommitDraft -> onCommitDraft(s)
            is Action.Saved -> onSaved(s, a.requestId, a.committed)
            is Action.SaveFailed -> onSaveFailed(s, a.requestId, a.failure)
            is Action.HeroReady -> onHeroReady(s, a.revision, a.key)
            is Action.IdleTick -> onIdleTick(s, a.elapsedMs)
            is Action.IdleTimeout -> onIdleTimeout(s)
            is Action.Wake -> onWake(s)
            is Action.WallpaperCycle -> onWallpaperCycle(s)
            is Action.Visibility -> onVisibility(s, a.visible)
            is Action.ReceiverChanged -> onReceiverChanged(s, a.snapshot)
            is Action.ReceiverRetry -> onReceiverRetry(s)
            is Action.SessionEnded -> onSessionEnded(s, a.sessionId)
            is Action.IncomingSession -> onIncomingSession(s, a)
            is Action.SessionAccepted -> onSessionAccepted(s, a.sessionId)
            is Action.SessionRejected -> onSessionRejected(s, a.sessionId)
            is Action.FirstFrameRendered -> onFirstFrameRendered(s, a.sessionId, a.mediaType)
            is Action.SetReceiverMode -> applyReceiverMode(s, a.mode)
            is Action.ReceiverDisconnected -> onReceiverDisconnected(s, a.instanceId)
            is Action.ReceiverError -> onReceiverError(s, a.errorCode, a.errorStage, a.sessionId)
            is Action.PairingTimeout -> onPairingTimeout(s, a.sessionId)
            is Action.ConnectTimeout -> onConnectTimeout(s, a.sessionId)
            is Action.StartTimeout -> onStartTimeout(s, null)
            is Action.ReceiverOperationTimeout -> onStartTimeout(s, a.requestId)
            is Action.SessionReturnGraceTimeout -> onSessionReturnGraceTimeout(s, a.requestId)
            is Action.HideStreamBar -> if (s.top.id == RouteId.S16) Transition(s.copy(s16ControlsVisible = false)) else Transition(s)
            is Action.ShowStreamBar -> if (s.top.id == RouteId.S16) Transition(s.copy(s16ControlsVisible = true), listOf(Effect.ScheduleStreamBarHide(STREAM_BAR_HIDE_MS))) else Transition(s)
            is Action.ConfirmAction -> onConfirmAction(s)
            is Action.CancelConfirm -> onCancelConfirm(s)
            is Action.DismissToast -> Transition(s.copy(toast = null))
            is Action.SettingsOpenFailed -> {
                val reqId = s.nextRequestId
                Transition(
                    s.copy(
                        toast = ToastMessage("settings_manual_path", id = reqId),
                        nextRequestId = reqId + 1
                    ),
                    listOf(Effect.ShowToast("settings_manual_path", 4000L))
                )
            }
            is Action.NetworkStatusChanged -> Transition(
                s.copy(networkConnected = a.connected, networkTransport = a.transport)
            )
            is Action.HomeStatusChanged -> Transition(s.copy(homeActive = a.active, bootLaunchEnabled = a.bootLaunchEnabled))
            is Action.YtMusicStrategyChanged -> Transition(
                s.copy(ytMusicStrategy = a.strategy)
            )
            is Action.RemoveRecent -> onRemoveRecent(s, a.itemId)
            is Action.ProfileAvatarSelected -> onProfileAvatarSelected(s, a.profileId, a.avatarSpec)
            is Action.ProfilePhotoPickerUnavailable -> {
                val reqId = s.nextRequestId
                Transition(
                    s.copy(
                        toast = ToastMessage("avatar_photo_picker_hint", id = reqId),
                        nextRequestId = reqId + 1
                    ),
                    listOf(Effect.ShowToast("avatar_photo_picker_hint", 4000L))
                )
            }
            is Action.CustomFontChanged -> {
                if (a.showToast) {
                    val reqId = s.nextRequestId
                    val key = if (a.fontName != null) "font_updated" else "font_reset"
                    Transition(
                        s.copy(
                            customFontName = a.fontName,
                            toast = ToastMessage(key, id = reqId),
                            nextRequestId = reqId + 1
                        ),
                        listOf(Effect.ShowToast(key))
                    )
                } else {
                    Transition(s.copy(customFontName = a.fontName))
                }
            }
            Action.CustomFontNotFound -> {
                val reqId = s.nextRequestId
                Transition(
                    s.copy(
                        toast = ToastMessage("font_not_found", id = reqId),
                        nextRequestId = reqId + 1
                    ),
                    listOf(Effect.ShowToast("font_not_found", 4000L))
                )
            }
            is Action.CoverStatusUpdated -> {
                val rot = s.coverRotation
                val nextRot = if (a.cacheEpoch != null && a.cacheEpoch > rot.activeCacheEpoch) {
                    val keptPools = rot.pools.filterValues { it.cacheEpoch >= a.cacheEpoch }
                    rot.copy(
                        pools = keptPools,
                        activeCacheEpoch = a.cacheEpoch,
                        shownEntryId = null,
                        shownContentVersion = null,
                        shownAtMs = null,
                        stepDue = false,
                        timerArmedGeneration = 0L,
                        timerArmedEntryId = null,
                        timerArmedDueAtMs = null,
                        generation = rot.generation + 1L
                    )
                } else {
                    rot
                }
                if (a.toastKey == null) Transition(s.copy(coverRevision = a.revision, coverRotation = nextRot))
                else Transition(
                    s.copy(
                        coverRevision = a.revision,
                        coverRotation = nextRot,
                        toast = ToastMessage(a.toastKey, id = s.nextRequestId),
                        nextRequestId = s.nextRequestId + 1
                    ),
                    listOf(Effect.ShowToast(a.toastKey))
                )
            }
            is Action.CoverPoolUpdated -> onCoverPoolUpdated(s, a.snapshot, a.nowMs)
            is Action.CoverFrameVisible -> onCoverFrameVisible(s, a.generation, a.entryId, a.contentVersion, a.nowMs)
            is Action.CoverRotationTick -> onCoverRotationTick(s, a.generation, a.nowMs)
            is Action.AerialCatalogUpdated -> {
                if (a.toastKey != null) {
                    val reqId = s.nextRequestId
                    Transition(
                        s.copy(
                            aerialRevision = a.revision,
                            toast = ToastMessage(a.toastKey, id = reqId),
                            nextRequestId = reqId + 1
                        ),
                        listOf(Effect.ShowToast(a.toastKey))
                    )
                } else {
                    Transition(s.copy(aerialRevision = a.revision))
                }
            }
            is Action.StartupFailure -> onStartupFailure(s, a.elapsedMs, a.reason)
            is Action.DebugOpenScenario -> onDebugOpenScenario(s, a.screenId)
        }
    }

    /**
     * Single centralized source of idle-timer arming (fixes A5 & A8):
     * arms exactly one StartIdleTimer whenever entering active S02/S04 or after user/lifecycle activity.
     */
    private fun finalizeIdleTimer(prev: UiState, action: Action, transition: Transition): Transition {
        if (action is Action.Pause) return transition
        if (transition.effects.any { it is Effect.FinishActivity }) return transition
        val next = transition.next
        val eligibleNow = isIdleEligible(next)
        if (!eligibleNow) return transition

        val becameEligible = !isIdleEligible(prev)
        val userOrLifecycleTrigger = when (action) {
            is Action.Move,
            is Action.Select,
            is Action.LongSelect,
            is Action.Back,
            is Action.Menu,
            is Action.Wake,
            is Action.Resume,
            is Action.Visibility,
            is Action.NewIntentHome,
            is Action.Saved,
            is Action.StateReady,
            is Action.SessionEnded,
            is Action.SessionRejected,
            is Action.PairingTimeout,
            is Action.ConnectTimeout,
            is Action.CancelConfirm,
            is Action.ConfirmAction -> true
            else -> false
        }
        if (!becameEligible && !userOrLifecycleTrigger) return transition

        val idleEffect = Effect.StartIdleTimer(next.activeLayout.appearance.idleSeconds * 1000L)
        val deduped = transition.effects.filterNot { it is Effect.StartIdleTimer } + idleEffect
        return transition.copy(effects = deduped)
    }

    private fun onBoot(s: UiState, a: Action.Boot): Transition {
        val effects = listOf(
            Effect.LoadState,
            Effect.QueryApps(s.activeLayout.locale),
            Effect.ProbeReceiver
        )
        return Transition(
            s.copy(
                lastElapsedMs = a.elapsedMs,
                stateLoaded = false,
                catalogLoaded = false,
                catalogQueryFailed = false
            ),
            effects
        )
    }

    private fun onResume(s: UiState, a: Action.Resume): Transition {
        val base = s.copy(
            isResumed = true,
            isVisible = true,
            pending = if (s.awaitingResumeAfterLaunch) null else s.pending,
            awaitingResumeAfterLaunch = false,
            lastElapsedMs = a.elapsedMs,
            receiverAwaitingVisibleReturn = false,
            receiverReturnGraceRequestId = null
        )
        val effects = mutableListOf<Effect>(
            Effect.QueryApps(base.activeLayout.locale)
        )
        val next = if (!base.stateLoaded ||
            base.desiredReceiverMode == ReceiverMode.OFF ||
            base.receiverStatus.state == ReceiverConnectionState.MISSING ||
            (base.receiverStatus.state == ReceiverConnectionState.ERROR &&
                base.receiverStatus.lastErrorCode == ReceiverErrorCode.UNAUTHORIZED_SIGNATURE)
        ) {
            effects.add(Effect.ProbeReceiver)
            base
        } else {
            reconcileReceiver(base, effects)
        }
        return Transition(next, effects)
    }

    private fun onPause(s: UiState, a: Action.Pause): Transition {
        val cleared = s.copy(
            isResumed = false,
            pending = null,
            pendingOrigin = null,
            pendingLaunchItemId = null,
            awaitingResumeAfterLaunch = s.pending != null,
            lastElapsedMs = a.elapsedMs
        )
        return Transition(cleared, listOf(Effect.CancelWork))
    }

    private fun onNewIntentHome(s: UiState, a: Action.NewIntentHome): Transition {
        // Return to S02 preserving unsaved draft in memory only (SPEC §2.1)
        val profile = s.activeLayout.currentProfile()
        val homeFocus = FocusGraph.recoverDockFocus(
            pins = profile.pins,
            lastFocus = profile.lastFocus,
            availableIds = availableItemIdsOrNull(s)
        )
        val next = s.copy(
            stack = listOf(Frame(RouteId.S02, homeFocus)),
            pending = null,
            pendingLaunchItemId = null,
            pinAssignSlot = null,
            folderAssignId = null,
            lastElapsedMs = a.elapsedMs
        )
        return Transition(next)
    }

    private fun onStateReady(s: UiState, a: Action.StateReady): Transition {
        val safeMode = a.safeModeReason != null || s.safeMode
        val effectiveReason = a.safeModeReason ?: s.safeModeReason
        val startRoute = when {
            safeMode -> RouteId.S25
            !a.layout.onboarded -> RouteId.S01
            else -> RouteId.S02
        }
        val profile = a.layout.currentProfile()
        val focus = when (startRoute) {
            RouteId.S25 -> FocusId(RouteId.S25, "row0")
            RouteId.S01 -> FocusId(RouteId.S01, "row0")
            else -> FocusGraph.recoverDockFocus(
                pins = profile.pins,
                lastFocus = profile.lastFocus,
                availableIds = availableItemIdsOrNull(s)
            )
        }
        val nextStack = if (safeMode) {
            listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin5", ItemId.LOCAL_SETTINGS)), Frame(RouteId.S25, focus))
        } else {
            listOf(Frame(startRoute, focus))
        }
        val nextRev = if (startRoute == RouteId.S02) s.heroRevision + 1 else s.heroRevision
        val pendingScenario = if (safeMode) null else s.pendingDebugScenario
        val baseNext = s.copy(
            layout = a.layout,
            draftLayout = null,
            stack = nextStack,
            setupSelectedLocale = a.layout.locale,
            setupSaveFailed = false,
            searchKeyboard = if (a.layout.locale == "de") KeyboardLayout.DE else KeyboardLayout.RU,
            safeMode = safeMode,
            safeModeReason = effectiveReason,
            desiredReceiverMode = parseReceiverMode(a.layout.features),
            stateLoaded = true,
            pendingDebugScenario = null,
            heroRevision = nextRev,
            error = if (safeMode) Failure.BadLayout(effectiveReason ?: "safe_mode") else null,
            receiverPausedForHiddenVisible = false,
            receiverStopRequestedByUser = false,
            receiverAwaitingVisibleReturn = false,
            receiverReturnGraceRequestId = null
        )
        val effects = mutableListOf<Effect>(
            Effect.ApplyLocale(a.layout.locale),
            Effect.QueryApps(a.layout.locale)
        )
        if (baseNext.capabilities.receiverIpcAvailable) {
            effects.add(Effect.SyncReceiverLocale(a.layout.locale))
        }
        val reconciled = reconcileReceiver(baseNext, effects)
        if (pendingScenario != null && reconciled.capabilities.isDebugBuild) {
            val scenarioTransition = applyDebugScenario(reconciled, pendingScenario)
            return Transition(scenarioTransition.next, effects + scenarioTransition.effects)
        }
        if (startRoute == RouteId.S02) {
            effects.add(Effect.ScheduleHero(focus.item, nextRev))
        }
        return Transition(reconciled, effects)
    }

    private fun onStateCorrupt(s: UiState, a: Action.StateCorrupt): Transition {
        val isFuture = (a.failure as? Failure.BadLayout)?.isFutureSchema == true
        val reason = if (isFuture) "future_schema" else "corrupt_layout"
        val safeStack = listOf(
            Frame(RouteId.S02, FocusId(RouteId.S02, "pin5", ItemId.LOCAL_SETTINGS)),
            Frame(RouteId.S25, FocusId(RouteId.S25, "row0"))
        )
        val next = s.copy(
            layout = a.fallback,
            draftLayout = null,
            stack = safeStack,
            safeMode = true,
            safeModeReason = reason,
            stateLoaded = true,
            pendingDebugScenario = null,
            error = a.failure,
            toast = ToastMessage(a.failure.userMessageKey, id = s.nextRequestId),
            nextRequestId = s.nextRequestId + 1
        )
        return Transition(next, listOf(Effect.ShowToast(a.failure.userMessageKey)))
    }

    private fun onCatalogReady(s: UiState, a: Action.CatalogReady): Transition {
        val availablePkgs = a.items.mapNotNull { if (it.available) it.packageName else null }.toSet()
        val next = s.copy(
            items = a.items,
            catalogLoaded = true,
            catalogQueryFailed = false,
            replacingPackages = s.replacingPackages - availablePkgs
        )
        val top = next.top
        if (top.id == RouteId.S07) {
            val recents = recentItems(next)
            val previousIndex = FocusGraph.rowIndex(top.focus.node) ?: 0
            val selectedIndex = recents.indexOfFirst { it.id == top.focus.item }
            val index = if (selectedIndex >= 0) selectedIndex else previousIndex.coerceIn(0, (recents.size - 1).coerceAtLeast(0))
            return Transition(replaceTop(next, top.copy(focus = FocusId(RouteId.S07, FocusGraph.rowNode(index), recents.getOrNull(index)?.id))))
        }
        if (top.id == RouteId.S04) {
            val libItems = next.libraryGridItems(libraryItems(next))
            if (top.focus.node == FocusGraph.TILE_EDIT_ACTIONS && libItems.isNotEmpty()) {
                val savedIdx = (top.argument?.removePrefix("editcell:")?.toIntOrNull() ?: 0)
                    .coerceIn(0, libItems.lastIndex)
                return Transition(
                    replaceTop(
                        next,
                        top.copy(
                            focus = FocusId(RouteId.S04, FocusGraph.TILE_EDIT_ACTIONS, libItems[savedIdx].id),
                            argument = "editcell:$savedIdx"
                        )
                    )
                )
            }
            val idx = FocusGraph.cellIndex(top.focus.node) ?: 0
            val recovered = FocusGraph.recoverLibraryFocus(libItems, top.focus.item, idx)
            val cols = next.libraryColumns()
            val newIdx = FocusGraph.cellIndex(recovered.node) ?: 0
            val firstRow = GridMath.libraryFirstRowForFocus(newIdx, libItems.size, cols)
            return Transition(replaceTop(next, top.copy(focus = recovered, firstRow = firstRow)))
        }
        if (top.id == RouteId.S06a) {
            val grabbed = next.reorderItemId
            val grabbedPkg = grabbed?.packageNameOrNull
            val grabbedDisappeared = grabbed != null && grabbed.isApp &&
                (grabbedPkg == null || grabbedPkg !in next.replacingPackages) &&
                s.items.any { it.id == grabbed && it.available } &&
                a.items.none { it.id == grabbed && it.available }
            if (grabbedDisappeared) {
                val popped = next.stack.dropLast(1)
                val cleaned = next.copy(
                    stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped,
                    draftLayout = null,
                    reorderSlotIndex = null,
                    reorderOrigin = null,
                    reorderItemId = null,
                    reorderUnifiedView = false
                )
                val under = cleaned.top
                val recoveredState = when (under.id) {
                    RouteId.S04 -> {
                        val libItems = cleaned.libraryGridItems(libraryItems(cleaned))
                        val idx = FocusGraph.cellIndex(under.focus.node) ?: 0
                        val rec = FocusGraph.recoverLibraryFocus(libItems, under.focus.item, idx)
                        val cols = cleaned.libraryColumns()
                        val newIdx = FocusGraph.cellIndex(rec.node) ?: 0
                        replaceTop(
                            cleaned,
                            under.copy(focus = rec, firstRow = GridMath.libraryFirstRowForFocus(newIdx, libItems.size, cols))
                        )
                    }
                    RouteId.S02 -> {
                        val pins = cleaned.activeLayout.currentProfile().pins
                        val col = FocusGraph.dockIndex(under.focus.node) ?: under.preferredCol
                        val rec = FocusGraph.recoverDockFocus(pins, null, col, availableItemIdsOrNull(cleaned))
                        val recCol = FocusGraph.dockIndex(rec.node) ?: col
                        replaceTop(cleaned, under.copy(focus = rec, preferredCol = recCol))
                    }
                    else -> cleaned
                }
                return Transition(recoveredState)
            }
        }
        if (top.id == RouteId.S06a && (next.reorderOrigin == RouteId.S04 || next.reorderUnifiedView)) {
            val dockSlot = FocusGraph.dockIndex(top.focus.node)
            if (dockSlot != null) {
                val safeSlot = dockSlot.coerceIn(0, Profile.PIN_COUNT - 1)
                val pinItem = next.activeLayout.currentProfile().pins.getOrNull(safeSlot)
                return Transition(
                    replaceTop(
                        next.copy(reorderSlotIndex = safeSlot, reorderItemId = pinItem),
                        top.copy(focus = FocusId(RouteId.S06a, FocusGraph.dockNode(safeSlot), pinItem), firstRow = 0, preferredCol = safeSlot)
                    )
                )
            }
            val libItems = next.libraryGridItems(libraryItems(next))
            val targetId = next.reorderItemId ?: top.focus.item
            val idx = targetId?.let { id -> libItems.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
                ?: (next.reorderSlotIndex ?: 0).coerceIn(0, (libItems.size - 1).coerceAtLeast(0))
            val cols = next.libraryColumns()
            val item = libItems.getOrNull(idx)
            val firstRow = GridMath.libraryFirstRowForFocus(idx, libItems.size, cols)
            return Transition(
                replaceTop(
                    next.copy(reorderSlotIndex = idx, reorderItemId = item?.id),
                    top.copy(focus = FocusId(RouteId.S06a, FocusGraph.cellNode(idx), item?.id), firstRow = firstRow, preferredCol = idx % cols)
                )
            )
        }
        if (top.id == RouteId.S05b) {
            val targetId = top.argument?.takeIf { it.isNotEmpty() }?.let(::ItemId)
            val targetStillExists = targetId != null && (
                targetId.isLocal ||
                    next.items.any { it.id == targetId } ||
                    next.activeLayout.currentProfile().pins.contains(targetId)
                )
            if (!targetStillExists) {
                val popped = next.stack.dropLast(1)
                return Transition(next.copy(stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped))
            }
            val totalRows = 1 + next.activeLayout.currentProfile().folders.size
            val curRow = (FocusGraph.rowIndex(top.focus.node) ?: 0).coerceIn(0, (totalRows - 1).coerceAtLeast(0))
            val firstRow = curRow.coerceAtMost((totalRows - S05B_VISIBLE_ROWS).coerceAtLeast(0)).let {
                top.firstRow.coerceIn(0, it.coerceAtLeast(0))
            }
            return Transition(replaceTop(next, top.copy(focus = FocusId(RouteId.S05b, FocusGraph.rowNode(curRow)), firstRow = firstRow)))
        }
        if (top.id == RouteId.S02 && !next.userMovedHomeFocus && next.activeLayout.currentProfile().lastFocus == null) {
            val profile = next.activeLayout.currentProfile()
            val recovered = FocusGraph.recoverDockFocus(
                pins = profile.pins,
                lastFocus = null,
                preferredIndex = 0,
                availableIds = availableItemIdsOrNull(next)
            )
            if (recovered != top.focus) {
                val slot = FocusGraph.dockIndex(recovered.node) ?: 0
                val nextRev = next.heroRevision + 1
                val updated = replaceTop(
                    next,
                    top.copy(focus = recovered, preferredCol = slot)
                ).copy(heroRevision = nextRev)
                return Transition(updated, listOf(Effect.ScheduleHero(recovered.item, nextRev, HERO_SETTLE_MS)))
            }
        }
        return Transition(next)
    }

    private fun onCatalogFailed(s: UiState, a: Action.CatalogFailed): Transition {
        // Keep existing pins and items intact on catalog query failure (REVIEW.md)
        return Transition(
            s.copy(
                catalogLoaded = true,
                catalogQueryFailed = true,
                error = a.failure
            )
        )
    }

    private fun onMove(s: UiState, dir: Direction, isRepeat: Boolean = false): Transition {
        val top = s.top
        return when (top.id) {
            RouteId.S01 -> moveS01(s, dir)
            RouteId.S02 -> moveS02(s, dir, isRepeat)
            RouteId.S03 -> moveS03(s, dir)
            RouteId.S04 -> moveS04(s, dir, isRepeat)
            RouteId.S05 -> moveVerticalMenu(s, menuOptionsForS05(s).size, dir)
            RouteId.S05b -> moveS05b(s, dir)
            RouteId.S05c -> moveVerticalMenu(s, S05C_ROW_COUNT, dir)
            RouteId.S06a -> moveS06a(s, dir)
            RouteId.S06b -> moveS06b(s, dir)
            RouteId.S07 -> moveS07(s, dir)
            RouteId.S08 -> moveS08(s, dir)
            RouteId.S09 -> moveS09(s, dir)
            RouteId.S10 -> moveS10(s, dir)
            RouteId.S10b -> moveS10b(s, dir)
            RouteId.S11 -> moveS11(s, dir)
            RouteId.S12 -> moveVerticalMenu(s, S12_ROW_COUNT, dir)
            RouteId.S13 -> moveTwoButtons(s, "open", "cancel", dir)
            RouteId.S14 -> moveVerticalMenu(s, if (s.s14ModePickerOpen) 3 else S14_ROW_COUNT, dir)
            RouteId.S15 -> Transition(s)
            RouteId.S16 -> Transition(s)
            RouteId.S17 -> moveTwoButtons(s, "retry", "close", dir)
            RouteId.S19 -> onWake(s)
            RouteId.S25 -> moveVerticalMenu(s, S25_ROW_COUNT, dir)
            RouteId.S25b -> moveTwoButtons(s, "cancel", "apply", dir)
            else -> Transition(s)
        }
    }

    private fun moveS01(s: UiState, dir: Direction): Transition {
        if (s.setupStep != 0 && !s.setupSaveFailed) return Transition(s)
        val idx = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val nextIdx = FocusGraph.moveVerticalList(idx, 2, dir)
        return Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S01, FocusGraph.rowNode(nextIdx)))))
    }

    private fun moveS02(s: UiState, dir: Direction, isRepeat: Boolean = false): Transition {
        val pins = s.activeLayout.currentProfile().pins
        val node = s.top.focus.node
        if (FocusGraph.isCapsuleNode(node)) {
            return when (dir) {
                Direction.LEFT, Direction.RIGHT, Direction.UP -> Transition(s)
                Direction.DOWN -> if (isRepeat) Transition(s) else restoreDockFromCapsule(s)
            }
        }
        if (node == FocusGraph.TILE_EDIT_ACTIONS) {
            val col = s.top.preferredCol.coerceIn(0, Profile.PIN_COUNT - 1)
            return when (dir) {
                Direction.DOWN -> {
                    val item = pins.getOrNull(col)
                    Transition(
                        replaceTop(
                            s,
                            s.top.copy(
                                focus = FocusId(RouteId.S02, FocusGraph.dockNode(col), item),
                                preferredCol = col
                            )
                        )
                    )
                }
                Direction.UP -> {
                    if (isRepeat) return Transition(s)
                    val curItem = pins.getOrNull(col)
                    val avail = availableItemIdsOrNull(s)
                    val wasAvail = avail != null && curItem != null && (curItem.isLocal || curItem in avail)
                    Transition(
                        replaceTop(
                            s,
                            s.top.copy(
                                focus = FocusId(RouteId.S02, FocusGraph.CAPSULE_CONTROLS, null),
                                preferredCol = col
                            )
                        ).copy(userMovedHomeFocus = true, originDockItemAvailable = wasAvail)
                    )
                }
                Direction.LEFT, Direction.RIGHT -> Transition(s)
            }
        }
        val currentIdx = FocusGraph.dockIndex(node) ?: 0
        return when (dir) {
            Direction.LEFT, Direction.RIGHT -> {
                val res = GridMath.move(currentIdx, currentIdx, Profile.PIN_COUNT, Profile.PIN_COUNT, dir)
                if (res.index == currentIdx) return Transition(s)
                val targetItem = pins.getOrNull(res.index)
                val nextRev = s.heroRevision + 1
                val updated = replaceTop(
                    s,
                    s.top.copy(
                        focus = FocusId(RouteId.S02, FocusGraph.dockNode(res.index), targetItem),
                        preferredCol = res.preferredCol
                    )
                ).copy(heroRevision = nextRev, userMovedHomeFocus = true)
                Transition(updated, listOf(Effect.ScheduleHero(targetItem, nextRev, HERO_SETTLE_MS)))
            }
            Direction.UP -> {
                if (isRepeat) return Transition(s)
                val safeCol = currentIdx.coerceIn(0, Profile.PIN_COUNT - 1)
                val curItem = pins.getOrNull(safeCol)
                if (s.tileEditMode) {
                    return Transition(
                        replaceTop(
                            s,
                            s.top.copy(
                                focus = FocusId(RouteId.S02, FocusGraph.TILE_EDIT_ACTIONS, curItem),
                                preferredCol = safeCol
                            )
                        )
                    )
                }
                val avail = availableItemIdsOrNull(s)
                val wasAvail = avail != null && curItem != null && (curItem.isLocal || curItem in avail)
                val updated = replaceTop(
                    s,
                    s.top.copy(
                        focus = FocusId(RouteId.S02, FocusGraph.CAPSULE_CONTROLS, null),
                        preferredCol = safeCol
                    )
                ).copy(userMovedHomeFocus = true, originDockItemAvailable = wasAvail)
                Transition(updated)
            }
            Direction.DOWN -> {
                val libItems = s.libraryGridItems(libraryItems(s))
                val cols = s.libraryColumns()
                // Clamp entry column into the six shared dock/grid axes.
                val entryCol = currentIdx.coerceIn(0, cols - 1)
                val targetIdx = entryCol.coerceAtMost((libItems.size - 1).coerceAtLeast(0))
                val targetFocus = if (libItems.isEmpty()) {
                    FocusId(RouteId.S04, "settings", ItemId.LOCAL_SETTINGS)
                } else {
                    FocusId(RouteId.S04, FocusGraph.cellNode(targetIdx), libItems[targetIdx].id)
                }
                val frame = Frame(
                    id = RouteId.S04,
                    focus = targetFocus,
                    firstRow = GridMath.libraryFirstRowForFocus(targetIdx, libItems.size, cols),
                    preferredCol = currentIdx
                )
                Transition(s.copy(stack = s.stack + frame, heroRevision = s.heroRevision + 1))
            }
        }
    }

    private fun restoreDockFromCapsule(s: UiState): Transition {
        val pins = s.activeLayout.currentProfile().pins
        val col = s.top.preferredCol.coerceIn(0, Profile.PIN_COUNT - 1)
        val itemAtCol = pins.getOrNull(col)
        val availableIds = availableItemIdsOrNull(s)
        val itemMissing = s.originDockItemAvailable && availableIds != null && itemAtCol != null && !itemAtCol.isLocal && itemAtCol !in availableIds
        return if (itemMissing) {
            val recovered = FocusGraph.recoverDockFocus(pins, null, col, availableIds)
            val recCol = FocusGraph.dockIndex(recovered.node) ?: col
            val updated = replaceTop(
                s,
                s.top.copy(focus = recovered, preferredCol = recCol)
            ).copy(userMovedHomeFocus = true, originDockItemAvailable = false)
            if (recovered.item != itemAtCol) {
                val nextRev = s.heroRevision + 1
                Transition(
                    updated.copy(heroRevision = nextRev),
                    listOf(Effect.ScheduleHero(recovered.item, nextRev, HERO_SETTLE_MS))
                )
            } else {
                Transition(updated)
            }
        } else {
            val updated = replaceTop(
                s,
                s.top.copy(
                    focus = FocusId(RouteId.S02, FocusGraph.dockNode(col), itemAtCol),
                    preferredCol = col
                )
            ).copy(userMovedHomeFocus = true, originDockItemAvailable = false)
            Transition(updated)
        }
    }

    private fun moveS03(s: UiState, dir: Direction): Transition {
        val node = s.top.focus.node
        return when (dir) {
            Direction.DOWN -> onBack(s)
            Direction.LEFT -> {
                if (node == "down") {
                    Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S03, "open"))))
                } else {
                    val count = Layout.BUILTIN_WALLPAPERS.size
                    val nextIdx = (s.shelfIndex - 1 + count) % count
                    val nextRev = s.heroRevision + 1
                    Transition(
                        s.copy(shelfIndex = nextIdx, heroRevision = nextRev),
                        listOf(Effect.ScheduleHero(null, nextRev, HERO_SETTLE_MS))
                    )
                }
            }
            Direction.RIGHT -> {
                if (node == "open") {
                    Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S03, "down"))))
                } else {
                    val count = Layout.BUILTIN_WALLPAPERS.size
                    val nextIdx = (s.shelfIndex + 1) % count
                    val nextRev = s.heroRevision + 1
                    Transition(
                        s.copy(shelfIndex = nextIdx, heroRevision = nextRev),
                        listOf(Effect.ScheduleHero(null, nextRev, HERO_SETTLE_MS))
                    )
                }
            }
            Direction.UP -> Transition(s)
        }
    }

    private fun moveS04(s: UiState, dir: Direction, isRepeat: Boolean = false): Transition {
        val libItems = s.libraryGridItems(libraryItems(s))
        if (libItems.isEmpty()) return Transition(s)
        val cols = s.libraryColumns()
        val isPicker = s.pinAssignSlot != null || s.folderAssignId != null
        if (s.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) {
            val savedIdx = (s.top.argument?.removePrefix("editcell:")?.toIntOrNull() ?: 0)
                .coerceIn(0, libItems.lastIndex)
            return when (dir) {
                Direction.DOWN -> Transition(
                    replaceTop(
                        s,
                        s.top.copy(
                            focus = FocusId(RouteId.S04, FocusGraph.cellNode(savedIdx), libItems[savedIdx].id),
                            firstRow = GridMath.libraryFirstRowForFocus(savedIdx, libItems.size, cols),
                            preferredCol = savedIdx % cols,
                            argument = null
                        )
                    )
                )
                Direction.UP -> {
                    if (isRepeat) return Transition(s)
                    if (!isPicker && s.stack.size > 1 && s.stack[s.stack.lastIndex - 1].id == RouteId.S02) {
                        val parent = s.stack[s.stack.lastIndex - 1]
                        val targetSlot = s.top.preferredCol.coerceIn(0, Profile.PIN_COUNT - 1)
                        val pinItem = s.activeLayout.currentProfile().pins.getOrNull(targetSlot)
                        val newParent = parent.copy(
                            focus = FocusId(RouteId.S02, FocusGraph.dockNode(targetSlot), pinItem),
                            preferredCol = targetSlot
                        )
                        val popped = s.stack.dropLast(2) + newParent
                        val targetKey = pinItem?.raw ?: "default"
                        if (s.heroKey == targetKey) {
                            Transition(s.copy(stack = popped, pinAssignSlot = null, folderAssignId = null))
                        } else {
                            val nextRev = s.heroRevision + 1
                            Transition(
                                s.copy(stack = popped, pinAssignSlot = null, folderAssignId = null, heroRevision = nextRev),
                                listOf(Effect.ScheduleHero(pinItem, nextRev, HERO_SETTLE_MS))
                            )
                        }
                    } else {
                        Transition(s)
                    }
                }
                Direction.LEFT, Direction.RIGHT -> Transition(s)
            }
        }
        val currentIdx = FocusGraph.cellIndex(s.top.focus.node) ?: 0
        val currentRow = currentIdx / cols
        if (dir == Direction.UP && currentRow == 0) {
            if (isRepeat) return Transition(s)
            if (!isPicker && s.tileEditMode) {
                return Transition(
                    replaceTop(
                        s,
                        s.top.copy(
                            focus = FocusId(RouteId.S04, FocusGraph.TILE_EDIT_ACTIONS, libItems[currentIdx].id),
                            preferredCol = currentIdx % cols,
                            argument = "editcell:$currentIdx"
                        )
                    )
                )
            }
            return if (!isPicker && s.stack.size > 1 && s.stack[s.stack.lastIndex - 1].id == RouteId.S02) {
                // Return to S02 in same column (SPEC S04)
                val parent = s.stack[s.stack.lastIndex - 1]
                val targetSlot = s.top.preferredCol.coerceIn(0, Profile.PIN_COUNT - 1)
                val pinItem = s.activeLayout.currentProfile().pins.getOrNull(targetSlot)
                val newParent = parent.copy(
                    focus = FocusId(RouteId.S02, FocusGraph.dockNode(targetSlot), pinItem),
                    preferredCol = targetSlot
                )
                val popped = s.stack.dropLast(2) + newParent
                val targetKey = pinItem?.raw ?: "default"
                if (s.heroKey == targetKey) {
                    Transition(s.copy(stack = popped, pinAssignSlot = null, folderAssignId = null))
                } else {
                    val nextRev = s.heroRevision + 1
                    Transition(
                        s.copy(stack = popped, pinAssignSlot = null, folderAssignId = null, heroRevision = nextRev),
                        listOf(Effect.ScheduleHero(pinItem, nextRev, HERO_SETTLE_MS))
                    )
                }
            } else {
                Transition(s)
            }
        }
        val moved = GridMath.move(currentIdx, s.top.preferredCol, libItems.size, cols, dir)
        val firstRow = GridMath.libraryFirstRowForFocus(moved.index, libItems.size, cols)
        val nextItem = libItems[moved.index]
        val nextFrame = s.top.copy(
            focus = FocusId(RouteId.S04, FocusGraph.cellNode(moved.index), nextItem.id),
            firstRow = firstRow,
            preferredCol = moved.preferredCol
        )
        return Transition(replaceTop(s, nextFrame))
    }

    private fun moveS06a(s: UiState, dir: Direction): Transition {
        val draftBase = s.draftLayout ?: s.layout
        val dockSlot = FocusGraph.dockIndex(s.top.focus.node)
        val cellIdx = FocusGraph.cellIndex(s.top.focus.node)
        if (dockSlot != null) {
            return when (dir) {
                Direction.LEFT, Direction.RIGHT -> {
                    val (swapped, newIdx) = Reorder.movePin(draftBase, dockSlot, dir)
                    val movedItem = swapped.currentProfile().pins.getOrNull(newIdx)
                    val next = s.copy(
                        draftLayout = swapped,
                        reorderSlotIndex = newIdx,
                        reorderItemId = movedItem,
                        reorderUnifiedView = s.reorderUnifiedView
                    )
                    Transition(
                        replaceTop(
                            next,
                            next.top.copy(
                                focus = FocusId(RouteId.S06a, FocusGraph.dockNode(newIdx), movedItem),
                                preferredCol = newIdx
                            )
                        )
                    )
                }
                Direction.DOWN -> {
                    val cols = s.libraryColumns()
                    val unpinnedOrder = s.libraryGridItems(libraryItems(s)).map { it.id }
                    val movedId = draftBase.currentProfile().pins.getOrNull(dockSlot) ?: return Transition(s)
                    val transfer = Reorder.movePinToLibrary(draftBase, dockSlot, unpinnedOrder, cols)
                    if (transfer.movedToDock) return Transition(s)
                    val next = s.copy(
                        draftLayout = transfer.layout,
                        reorderSlotIndex = transfer.targetIndex,
                        reorderItemId = movedId,
                        reorderUnifiedView = true
                    )
                    Transition(
                        replaceTop(
                            next,
                            next.top.copy(
                                focus = FocusId(RouteId.S06a, FocusGraph.cellNode(transfer.targetIndex), movedId),
                                firstRow = 0,
                                preferredCol = transfer.targetIndex % cols
                            )
                        )
                    )
                }
                Direction.UP -> Transition(s)
            }
        }
        val activeCellIdx = cellIdx ?: 0
        val cols = s.libraryColumns()
        val unpinnedOrder = s.libraryGridItems(libraryItems(s)).map { it.id }
        val movedId = s.reorderItemId ?: s.top.focus.item ?: unpinnedOrder.getOrNull(activeCellIdx) ?: return Transition(s)
        if (dir == Direction.UP && activeCellIdx < cols) {
            val targetSlot = (activeCellIdx % cols).coerceIn(0, Profile.PIN_COUNT - 1)
            val transfer = Reorder.moveLibraryToPin(draftBase, unpinnedOrder, movedId, targetSlot)
            val next = s.copy(
                draftLayout = transfer.layout,
                reorderSlotIndex = transfer.targetIndex,
                reorderItemId = movedId,
                reorderUnifiedView = true
            )
            return Transition(
                replaceTop(
                    next,
                    next.top.copy(
                        focus = FocusId(RouteId.S06a, FocusGraph.dockNode(transfer.targetIndex), movedId),
                        firstRow = 0,
                        preferredCol = transfer.targetIndex
                    )
                )
            )
        }
        val (updated, newIdx) = Reorder.moveLibraryItem(draftBase, unpinnedOrder, movedId, cols, dir)
        val firstRow = GridMath.libraryFirstRowForFocus(newIdx, unpinnedOrder.size, cols)
        val next = s.copy(
            draftLayout = updated,
            reorderSlotIndex = newIdx,
            reorderItemId = movedId,
            reorderUnifiedView = true
        )
        return Transition(
            replaceTop(
                next,
                next.top.copy(
                    focus = FocusId(RouteId.S06a, FocusGraph.cellNode(newIdx), movedId),
                    firstRow = firstRow,
                    preferredCol = newIdx % cols
                )
            )
        )
    }

    private fun moveS06b(s: UiState, dir: Direction): Transition {
        val folderId = s.top.argument ?: return Transition(s)
        val folder = s.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId } ?: return Transition(s)
        val total = if (folder.items.size < Profile.MAX_FOLDER_ITEMS) {
            folder.items.size + 1
        } else {
            Profile.MAX_FOLDER_ITEMS
        }
        if (s.top.focus.node == "actions") {
            return if (dir == Direction.DOWN) {
                val targetIdx = s.top.preferredCol.coerceIn(0, (total - 1).coerceAtLeast(0))
                val firstRow = GridMath.firstRowForFocus(targetIdx, 3, s.top.firstRow, 3)
                val item = folder.items.getOrNull(targetIdx)
                Transition(
                    replaceTop(
                        s,
                        s.top.copy(
                            focus = FocusId(RouteId.S06b, FocusGraph.tileNode(targetIdx), item),
                            firstRow = firstRow,
                            preferredCol = targetIdx % 3
                        )
                    )
                )
            } else {
                Transition(s)
            }
        }
        val currentIdx = FocusGraph.tileIndex(s.top.focus.node) ?: 0
        if (dir == Direction.UP && currentIdx < 3) {
            return Transition(
                replaceTop(
                    s,
                    s.top.copy(
                        focus = FocusId(RouteId.S06b, "actions"),
                        preferredCol = currentIdx % 3
                    )
                )
            )
        }
        val moved = GridMath.move(currentIdx, s.top.preferredCol, total, 3, dir)
        val firstRow = GridMath.firstRowForFocus(moved.index, 3, s.top.firstRow, 3)
        val item = folder.items.getOrNull(moved.index)
        return Transition(
            replaceTop(
                s,
                s.top.copy(
                    focus = FocusId(RouteId.S06b, FocusGraph.tileNode(moved.index), item),
                    firstRow = firstRow,
                    preferredCol = moved.preferredCol
                )
            )
        )
    }

    private fun moveS08(s: UiState, dir: Direction): Transition {
        val node = s.top.focus.node
        val isSearch = s.searchMode == SearchMode.SEARCH
        val resultsCount = if (isSearch) searchResultsCount(s) else 0
        val keys = KeyboardMaps.keysFor(s.searchKeyboard)
        val cols = KeyboardMaps.COLUMNS
        val lastRow = ((keys.size - 1).coerceAtLeast(0)) / cols
        val rightDefaultNode: String? = when {
            isSearch && resultsCount > 0 -> FocusGraph.resultNode(0)
            !isSearch -> FocusGraph.funcNode(3)
            else -> "query"
        }
        return when {
            node.startsWith("seg") -> {
                val segIdx = FocusGraph.segIndex(node) ?: 0
                when (dir) {
                    Direction.LEFT -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.segNode((segIdx - 1).coerceAtLeast(0))))))
                    Direction.RIGHT -> if (segIdx < 2) {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.segNode(segIdx + 1)))))
                    } else {
                        val target = if (isSearch) "query" else FocusGraph.funcNode(3)
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, target))))
                    }
                    Direction.DOWN -> {
                        val targetKey = (segIdx * 2).coerceIn(0, (keys.size - 1).coerceAtLeast(0))
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(targetKey)))))
                    }
                    Direction.UP -> Transition(s)
                }
            }
            node == "query" -> when (dir) {
                Direction.LEFT -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, if (isSearch) FocusGraph.segNode(2) else FocusGraph.keyNode((cols - 1).coerceAtMost(keys.lastIndex))))))
                Direction.DOWN -> {
                    val target = when {
                        !isSearch -> FocusGraph.funcNode(3)
                        resultsCount > 0 -> FocusGraph.resultNode(0)
                        else -> FocusGraph.keyNode(0)
                    }
                    Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, target))))
                }
                else -> Transition(s)
            }
            node.startsWith("key") -> {
                val idx = (FocusGraph.keyIndex(node) ?: 0).coerceIn(0, (keys.size - 1).coerceAtLeast(0))
                val row = idx / cols
                val col = idx % cols
                when (dir) {
                    Direction.UP -> if (row == 0) {
                        val segIdx = (col / 2).coerceIn(0, 2)
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.segNode(segIdx)))))
                    } else {
                        val target = (row - 1) * cols + col
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(target)))))
                    }
                    Direction.DOWN -> if (row < lastRow) {
                        val candidate = (row + 1) * cols + col
                        val target = candidate.coerceAtMost(keys.lastIndex)
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(target)))))
                    } else {
                        val bottomNode = when (col) {
                            0, 1 -> FocusGraph.funcNode(1)
                            2, 3 -> FocusGraph.funcNode(2)
                            else -> FocusGraph.KEY_CLEAR
                        }
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, bottomNode))))
                    }
                    Direction.RIGHT -> if (col == cols - 1 || idx == keys.lastIndex) {
                        val target = if (isSearch) {
                            if (resultsCount > 0) FocusGraph.resultNode(row.coerceIn(0, resultsCount - 1)) else "query"
                        } else {
                            FocusGraph.funcNode(3)
                        }
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, target))))
                    } else {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(idx + 1)))))
                    }
                    Direction.LEFT -> if (col > 0) {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(idx - 1)))))
                    } else Transition(s)
                }
            }
            node == FocusGraph.KEY_CLEAR -> when (dir) {
                Direction.LEFT -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.funcNode(2)))))
                Direction.RIGHT -> {
                    val target = if (isSearch) {
                        if (resultsCount > 0) FocusGraph.resultNode((resultsCount - 1).coerceAtMost(6)) else "query"
                    } else {
                        FocusGraph.funcNode(3)
                    }
                    Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, target))))
                }
                Direction.UP -> {
                    val target = (lastRow * cols + 4).coerceAtMost(keys.lastIndex)
                    Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(target)))))
                }
                Direction.DOWN -> Transition(s)
            }
            node.startsWith("func") -> {
                val idx = FocusGraph.funcIndex(node) ?: 0
                if (idx == 3 && !isSearch) {
                    // Right-side Continue/Save pill in prompt modes
                    when (dir) {
                        Direction.UP -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, "query"))))
                        Direction.LEFT -> {
                            val target = (2 * cols + (cols - 1)).coerceAtMost(keys.lastIndex)
                            Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(target)))))
                        }
                        else -> Transition(s)
                    }
                } else {
                    when (dir) {
                        Direction.LEFT -> when (idx) {
                            1 -> Transition(s)
                            2 -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.funcNode(1)))))
                            0 -> Transition(s)
                            else -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.funcNode((idx - 1).coerceAtLeast(0))))))
                        }
                        Direction.RIGHT -> when (idx) {
                            0 -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.funcNode(1)))))
                            1 -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.funcNode(2)))))
                            2 -> Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.KEY_CLEAR))))
                            else -> if (rightDefaultNode != null) {
                                Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, rightDefaultNode))))
                            } else Transition(s)
                        }
                        Direction.UP -> {
                            val mappedCol = when (idx) {
                                0 -> 0
                                1 -> 1
                                2 -> 3
                                else -> 5
                            }
                            val target = (lastRow * cols + mappedCol).coerceAtMost(keys.lastIndex)
                            Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(target)))))
                        }
                        Direction.DOWN -> Transition(s)
                    }
                }
            }
            node.startsWith("result") -> {
                val idx = FocusGraph.resultIndex(node) ?: 0
                when (dir) {
                    Direction.UP -> if (idx > 0) {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.resultNode(idx - 1)))))
                    } else {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, "query"))))
                    }
                    Direction.DOWN -> if (idx < resultsCount - 1) {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.resultNode(idx + 1)))))
                    } else Transition(s)
                    Direction.LEFT -> {
                        val row = idx.coerceIn(0, lastRow)
                        val target = (row * cols + (cols - 1)).coerceAtMost(keys.lastIndex)
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, FocusGraph.keyNode(target)))))
                    }
                    Direction.RIGHT -> Transition(s)
                }
            }
            else -> Transition(s)
        }
    }

    private fun moveS11(s: UiState, dir: Direction): Transition {
        val node = s.top.focus.node
        val valuesCount = s11ValuesCount(s)
        return when {
            node.startsWith("row") -> {
                val idx = FocusGraph.rowIndex(node) ?: 0
                when (dir) {
                    Direction.UP, Direction.DOWN -> {
                        val nextIdx = FocusGraph.moveVerticalList(idx, S11_ROW_COUNT, dir)
                        val maxFirst = (S11_ROW_COUNT - S11_VISIBLE_ROWS).coerceAtLeast(0)
                        val curFirst = s.top.firstRow.coerceIn(0, maxFirst)
                        val nextFirst = when {
                            nextIdx < curFirst -> nextIdx
                            nextIdx >= curFirst + S11_VISIBLE_ROWS -> nextIdx - S11_VISIBLE_ROWS + 1
                            else -> curFirst
                        }
                        val updated = s.copy(settingsDetailRow = nextIdx)
                        Transition(replaceTop(updated, updated.top.copy(focus = FocusId(RouteId.S11, FocusGraph.rowNode(nextIdx)), firstRow = nextFirst)))
                    }
                    Direction.RIGHT -> if (valuesCount > 0) {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S11, FocusGraph.valueNode(0)))))
                    } else Transition(s)
                    Direction.LEFT -> Transition(s)
                }
            }
            node.startsWith("value") -> {
                val idx = FocusGraph.valueIndex(node) ?: 0
                when (dir) {
                    Direction.UP, Direction.DOWN -> {
                        val nextIdx = FocusGraph.moveVerticalList(idx, valuesCount, dir)
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S11, FocusGraph.valueNode(nextIdx)))))
                    }
                    Direction.LEFT -> {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S11, FocusGraph.rowNode(s.settingsDetailRow)))))
                    }
                    Direction.RIGHT -> Transition(s)
                }
            }
            else -> Transition(s)
        }
    }

    private fun moveVerticalMenu(s: UiState, count: Int, dir: Direction): Transition {
        if (dir != Direction.UP && dir != Direction.DOWN) return Transition(s)
        val idx = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val nextIdx = FocusGraph.moveVerticalList(idx, count, dir)
        return Transition(replaceTop(s, s.top.copy(focus = FocusId(s.top.id, FocusGraph.rowNode(nextIdx)))))
    }

    private fun moveS05b(s: UiState, dir: Direction): Transition {
        if (dir != Direction.UP && dir != Direction.DOWN) return Transition(s)
        val total = 1 + s.activeLayout.currentProfile().folders.size
        val idx = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val nextIdx = FocusGraph.moveVerticalList(idx, total, dir)
        val maxFirst = (total - S05B_VISIBLE_ROWS).coerceAtLeast(0)
        val curFirst = s.top.firstRow.coerceIn(0, maxFirst)
        val firstRow = when {
            nextIdx < curFirst -> nextIdx
            nextIdx >= curFirst + S05B_VISIBLE_ROWS -> nextIdx - S05B_VISIBLE_ROWS + 1
            else -> curFirst
        }
        return Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S05b, FocusGraph.rowNode(nextIdx)), firstRow = firstRow)))
    }

    private fun moveS09(s: UiState, dir: Direction): Transition {
        val node = s.top.focus.node
        val activeIdx = s.activeLayout.profiles.indexOfFirst { it.id == s.activeLayout.activeProfile }.coerceAtLeast(0)
        if (s.s09Tab == ControlTab.PROFILES) {
            val profilesCount = s.activeLayout.profiles.size
            val hasAdd = profilesCount < Layout.MAX_PROFILES
            val totalCells = profilesCount + if (hasAdd) 1 else 0
            fun cellNodeAt(idx: Int): String =
                if (idx < profilesCount) FocusGraph.profileNode(idx) else FocusGraph.PROFILE_ADD
            fun cellIndexOf(n: String): Int =
                if (n == FocusGraph.PROFILE_ADD) profilesCount else (FocusGraph.profileIndex(n) ?: 0).coerceIn(0, (profilesCount - 1).coerceAtLeast(0))

            if (node == FocusGraph.S09_TAB_CONTROLS) {
                return when (dir) {
                    Direction.RIGHT -> {
                        val nextArg = if (s.top.argument == "root:controls") "sub:${FocusGraph.S09_TAB_CONTROLS}" else s.top.argument
                        Transition(replaceTop(s.copy(s09Tab = ControlTab.PROFILES), s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.S09_TAB_PROFILES), argument = nextArg)))
                    }
                    Direction.DOWN -> Transition(replaceTop(s.copy(s09Tab = ControlTab.CONTROLS), s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls")))
                    else -> Transition(s)
                }
            }
            if (node == FocusGraph.S09_TAB_PROFILES) {
                return when (dir) {
                    Direction.LEFT -> Transition(replaceTop(s.copy(s09Tab = ControlTab.CONTROLS), s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.S09_TAB_CONTROLS), argument = "root:controls")))
                    Direction.DOWN -> if (totalCells > 0) {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S09, cellNodeAt(0)))))
                    } else Transition(s)
                    else -> Transition(s)
                }
            }
            if (totalCells <= 0) return Transition(s)
            val cur = cellIndexOf(node).coerceIn(0, totalCells - 1)
            val col = cur % 2
            val row = cur / 2
            val next = when (dir) {
                Direction.LEFT -> if (col == 1) cur - 1 else cur
                Direction.RIGHT -> if (col == 0 && cur + 1 < totalCells) cur + 1 else cur
                Direction.UP -> if (row == 0) {
                    return Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.S09_TAB_PROFILES))))
                } else {
                    (cur - 2).coerceAtLeast(0)
                }
                Direction.DOWN -> {
                    val target = cur + 2
                    if (target < totalCells) target
                    else if (row * 2 + 2 < totalCells) totalCells - 1
                    else cur
                }
            }
            return Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S09, cellNodeAt(next)))))
        }

        val nextTarget: Pair<ControlTab, String> = when (node) {
            FocusGraph.S09_TAB_CONTROLS -> when (dir) {
                Direction.RIGHT -> {
                    val nextArg = if (s.top.argument == "root:controls") "sub:${FocusGraph.S09_TAB_CONTROLS}" else s.top.argument
                    return Transition(replaceTop(s.copy(s09Tab = ControlTab.PROFILES), s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.S09_TAB_PROFILES), argument = nextArg)))
                }
                Direction.DOWN -> ControlTab.CONTROLS to FocusGraph.S09_WIFI
                else -> return Transition(s)
            }
            FocusGraph.S09_TAB_PROFILES -> when (dir) {
                Direction.LEFT -> return Transition(replaceTop(s.copy(s09Tab = ControlTab.CONTROLS), s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.S09_TAB_CONTROLS), argument = "root:controls")))
                Direction.DOWN -> ControlTab.CONTROLS to FocusGraph.S09_WIFI
                else -> return Transition(s)
            }
            FocusGraph.S09_RECEIVER -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_TAB_CONTROLS
                Direction.RIGHT -> ControlTab.CONTROLS to FocusGraph.S09_WIFI
                Direction.DOWN -> ControlTab.CONTROLS to FocusGraph.S09_RECENTS
                else -> return Transition(s)
            }
            FocusGraph.S09_WIFI -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_TAB_PROFILES
                Direction.LEFT -> ControlTab.CONTROLS to FocusGraph.S09_RECEIVER
                Direction.DOWN -> ControlTab.CONTROLS to FocusGraph.S09_BLUETOOTH
                else -> return Transition(s)
            }
            FocusGraph.S09_BLUETOOTH -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_WIFI
                Direction.LEFT -> ControlTab.CONTROLS to FocusGraph.S09_RECEIVER
                Direction.DOWN -> ControlTab.CONTROLS to FocusGraph.S09_SETTINGS
                else -> return Transition(s)
            }
            FocusGraph.S09_RECENTS -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_RECEIVER
                Direction.RIGHT -> ControlTab.CONTROLS to FocusGraph.S09_SETTINGS
                Direction.DOWN -> ControlTab.CONTROLS to FocusGraph.S09_PROFILES
                else -> return Transition(s)
            }
            FocusGraph.S09_SETTINGS -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_BLUETOOTH
                Direction.LEFT -> ControlTab.CONTROLS to FocusGraph.S09_RECENTS
                Direction.DOWN -> ControlTab.CONTROLS to FocusGraph.S09_SAVER
                else -> return Transition(s)
            }
            FocusGraph.S09_PROFILES -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_RECENTS
                Direction.RIGHT -> ControlTab.CONTROLS to FocusGraph.S09_SEARCH
                else -> return Transition(s)
            }
            FocusGraph.S09_SEARCH -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_RECENTS
                Direction.LEFT -> ControlTab.CONTROLS to FocusGraph.S09_PROFILES
                Direction.RIGHT -> ControlTab.CONTROLS to FocusGraph.S09_SAVER
                else -> return Transition(s)
            }
            FocusGraph.S09_SAVER -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_SETTINGS
                Direction.LEFT -> ControlTab.CONTROLS to FocusGraph.S09_SEARCH
                Direction.RIGHT -> ControlTab.CONTROLS to FocusGraph.S09_MANAGE_TILES
                else -> return Transition(s)
            }
            FocusGraph.S09_MANAGE_TILES -> when (dir) {
                Direction.UP -> ControlTab.CONTROLS to FocusGraph.S09_SETTINGS
                Direction.LEFT -> ControlTab.CONTROLS to FocusGraph.S09_SAVER
                else -> return Transition(s)
            }
            else -> ControlTab.CONTROLS to FocusGraph.S09_WIFI.also { _ -> activeIdx }
        }
        return Transition(replaceTop(s.copy(s09Tab = nextTarget.first), s.top.copy(focus = FocusId(RouteId.S09, nextTarget.second))))
    }

    private fun moveTwoButtons(s: UiState, leftId: String, rightId: String, dir: Direction): Transition {
        return when (dir) {
            Direction.LEFT -> Transition(replaceTop(s, s.top.copy(focus = FocusId(s.top.id, leftId))))
            Direction.RIGHT -> Transition(replaceTop(s, s.top.copy(focus = FocusId(s.top.id, rightId))))
            else -> Transition(s)
        }
    }

    private fun onSelect(s: UiState): Transition {
        return when (s.top.id) {
            RouteId.S01 -> selectS01(s)
            RouteId.S02 -> selectS02(s)
            RouteId.S03 -> selectS03(s)
            RouteId.S04 -> selectS04(s)
            RouteId.S05 -> selectS05(s)
            RouteId.S05b -> selectS05b(s)
            RouteId.S05c -> selectS05c(s)
            RouteId.S06a -> onCommitDraft(s)
            RouteId.S06b -> selectS06b(s)
            RouteId.S07 -> selectS07(s)
            RouteId.S08 -> selectS08(s)
            RouteId.S09 -> selectS09(s)
            RouteId.S10 -> selectS10(s)
            RouteId.S10b -> selectS10b(s)
            RouteId.S11 -> selectS11(s)
            RouteId.S12 -> selectS12(s)
            RouteId.S13 -> selectS13(s)
            RouteId.S14 -> selectS14(s)
            RouteId.S15 -> cancelPairingSession(s, s.receiverStatus.sessionId ?: s.top.argument)
            RouteId.S16 -> if (!s.s16ControlsVisible) {
                Transition(s.copy(s16ControlsVisible = true), listOf(Effect.ScheduleStreamBarHide(STREAM_BAR_HIDE_MS)))
            } else {
                stopCurrentSession(s)
            }
            RouteId.S17 -> selectS17(s)
            RouteId.S19 -> onWake(s)
            RouteId.S25 -> selectS25(s)
            RouteId.S25b -> selectS25b(s)
            else -> Transition(s)
        }
    }

    private fun selectS01(s: UiState): Transition {
        if (s.setupSaveFailed) {
            val draft = s.draftLayout ?: buildCompletedSetupLayout(s)
            return if (s.top.focus.node == "row1") {
                // "Continue without saving" -> open S02 keeping draft in memory, committed layout unchanged (SPEC S01)
                val profile = draft.currentProfile()
                val homeFocus = FocusGraph.recoverDockFocus(
                    pins = profile.pins,
                    lastFocus = profile.lastFocus,
                    availableIds = availableItemIdsOrNull(s)
                )
                val nextRev = s.heroRevision + 1
                Transition(
                    s.copy(
                        stack = listOf(Frame(RouteId.S02, homeFocus)),
                        draftLayout = draft,
                        setupStep = 0,
                        setupSaveFailed = false,
                        error = null,
                        heroRevision = nextRev
                    ),
                    listOf(
                        Effect.ApplyLocale(draft.locale),
                        Effect.ScheduleHero(homeFocus.item, nextRev)
                    )
                )
            } else {
                // "Retry" -> re-attempt atomic persist without mutating committed layout
                val (nextState, reqId) = beginPersist(s.copy(setupSaveFailed = false, error = null), draft)
                Transition(
                    nextState,
                    listOf(Effect.Persist(draft, reqId), Effect.ApplyLocale(draft.locale))
                )
            }
        }
        return when (s.setupStep) {
            0 -> {
                val chosenLocale = if (s.top.focus.node == "row1") "de" else "ru"
                val next = s.copy(
                    setupSelectedLocale = chosenLocale,
                    setupStep = 1,
                    searchKeyboard = if (chosenLocale == "de") KeyboardLayout.DE else KeyboardLayout.RU
                )
                val effects = mutableListOf<Effect>(Effect.ApplyLocale(chosenLocale))
                if (next.capabilities.receiverIpcAvailable) effects.add(Effect.SyncReceiverLocale(chosenLocale))
                Transition(
                    replaceTop(next, next.top.copy(focus = FocusId(RouteId.S01, "row1"))),
                    effects
                )
            }
            1 -> {
                val next = s.copy(setupStep = 2, setupSaveFailed = false)
                Transition(replaceTop(next, next.top.copy(focus = FocusId(RouteId.S01, "row1"))))
            }
            else -> {
                // Save only on Done (SPEC S01); keep committed layout untouched until Saved arrives
                val completed = buildCompletedSetupLayout(s)
                val (nextState, reqId) = beginPersist(s.copy(setupSaveFailed = false), completed)
                val effects = mutableListOf<Effect>(Effect.Persist(completed, reqId), Effect.ApplyLocale(completed.locale))
                if (nextState.capabilities.receiverIpcAvailable) effects.add(Effect.SyncReceiverLocale(completed.locale))
                Transition(nextState, effects)
            }
        }
    }

    private fun buildCompletedSetupLayout(s: UiState): Layout {
        val locale = s.setupSelectedLocale
        val title = Layout.defaultProfileTitle(locale)
        return s.layout.copy(
            onboarded = true,
            locale = locale
        ).updateCurrentProfile { p ->
            if (p.id == Layout.DEFAULT_PROFILE_ID &&
                (p.title == Layout.DEFAULT_PROFILE_TITLE_RU || p.title == Layout.DEFAULT_PROFILE_TITLE_DE)
            ) {
                p.copy(title = title)
            } else p
        }
    }

    private fun selectS02(s: UiState): Transition {
        if (s.top.focus.node == FocusGraph.CAPSULE_CONTROLS) {
            return openControlCenter(s, ControlTab.CONTROLS)
        }
        if (s.top.focus.node == FocusGraph.CAPSULE_AVATAR) {
            return openControlCenter(s, ControlTab.PROFILES)
        }
        if (s.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) {
            val slot = s.top.preferredCol.coerceIn(0, Profile.PIN_COUNT - 1)
            val itemId = s.activeLayout.currentProfile().pins.getOrNull(slot)
            val restored = replaceTop(
                s,
                s.top.copy(
                    focus = FocusId(RouteId.S02, FocusGraph.dockNode(slot), itemId),
                    preferredCol = slot
                )
            )
            val frame = Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "${itemId?.raw.orEmpty()}|$slot")
            return Transition(restored.copy(stack = restored.stack + frame))
        }
        val slot = FocusGraph.dockIndex(s.top.focus.node) ?: 0
        val itemId = s.activeLayout.currentProfile().pins.getOrNull(slot)
        if (s.tileEditMode && itemId != null) {
            return startReorder(s, s.stack, s.top, RouteId.S02, slot, itemId)
        }
        if (itemId == null) {
            // Empty slot -> S04 in assignment mode
            val libItems = libraryItems(s)
            val focus = FocusGraph.recoverLibraryFocus(libItems, null, 0)
            return Transition(
                s.copy(
                    stack = s.stack + Frame(RouteId.S04, focus, 0, 0, argument = "assign:$slot"),
                    pinAssignSlot = slot,
                    folderAssignId = null
                )
            )
        }
        return activateItem(s, itemId)
    }

    private fun selectS03(s: UiState): Transition {
        if (s.top.focus.node == "down") return onBack(s)
        val wallpaper = Layout.BUILTIN_WALLPAPERS[s.shelfIndex % Layout.BUILTIN_WALLPAPERS.size]
        val updated = s.activeLayout.updateCurrentProfile { it.copy(wallpaper = wallpaper) }
        val (persisting, reqId) = beginPersist(s, updated)
        val next = persisting.copy(
            heroKey = null,
            toast = ToastMessage("wallpaper_saved", id = reqId)
        )
        return Transition(
            next,
            listOf(Effect.Persist(updated, reqId), Effect.ShowToast("wallpaper_saved"))
        )
    }

    private fun selectS04(s: UiState): Transition {
        if (s.top.focus.node == "settings") {
            return openRoute(s, RouteId.S11, "row0")
        }
        val libItems = s.libraryGridItems(libraryItems(s))
        if (s.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) {
            val savedIdx = (s.top.argument?.removePrefix("editcell:")?.toIntOrNull() ?: 0)
                .coerceIn(0, (libItems.size - 1).coerceAtLeast(0))
            val item = libItems.getOrNull(savedIdx) ?: return Transition(s)
            val cols = s.libraryColumns()
            val restored = replaceTop(
                s,
                s.top.copy(
                    focus = FocusId(RouteId.S04, FocusGraph.cellNode(savedIdx), item.id),
                    preferredCol = savedIdx % cols,
                    argument = null
                )
            )
            val frame = Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "${item.id.raw}|$savedIdx")
            return Transition(restored.copy(stack = restored.stack + frame))
        }
        val idx = FocusGraph.cellIndex(s.top.focus.node) ?: return Transition(s)
        val item = libItems.getOrNull(idx) ?: return Transition(s)

        // Explicit folder add mode (fixes A2: never launches, validates nesting/duplicates/max 12)
        val targetFolderId = s.folderAssignId
        if (targetFolderId != null) {
            if (item.id.isFolder) {
                return Transition(
                    s.copy(
                        toast = ToastMessage("folder_nested_forbidden", id = s.nextRequestId),
                        nextRequestId = s.nextRequestId + 1
                    ),
                    listOf(Effect.ShowToast("folder_nested_forbidden"))
                )
            }
            val folder = s.activeLayout.currentProfile().folders.firstOrNull { it.id == targetFolderId }
            if (folder == null) {
                val popped = if (s.stack.size > 1) s.stack.dropLast(1) else listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")))
                return Transition(s.copy(stack = popped, folderAssignId = null))
            }
            if (folder.items.size >= Profile.MAX_FOLDER_ITEMS) {
                return Transition(
                    s.copy(
                        toast = ToastMessage("folder_full", id = s.nextRequestId),
                        nextRequestId = s.nextRequestId + 1
                    ),
                    listOf(Effect.ShowToast("folder_full"))
                )
            }
            if (item.id in folder.items) {
                return Transition(
                    s.copy(
                        toast = ToastMessage("folder_duplicate_item", id = s.nextRequestId),
                        nextRequestId = s.nextRequestId + 1
                    ),
                    listOf(Effect.ShowToast("folder_duplicate_item"))
                )
            }
            val newMemberIdx = folder.items.size
            val updated = s.activeLayout.updateCurrentProfile { p ->
                p.copy(folders = p.folders.map { f ->
                    if (f.id == targetFolderId) f.copy(items = f.items + item.id) else f
                })
            }
            val baseStack = if (s.stack.size > 1) s.stack.dropLast(1) else listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S06b, FocusId(RouteId.S06b, "tile0"), argument = targetFolderId)
            )
            val updatedStack = baseStack.mapIndexed { i, frame ->
                if (i == baseStack.lastIndex && frame.id == RouteId.S06b && frame.argument == targetFolderId) {
                    frame.copy(
                        focus = FocusId(RouteId.S06b, FocusGraph.tileNode(newMemberIdx), item.id),
                        firstRow = GridMath.firstRowForFocus(newMemberIdx, 3, frame.firstRow, 2),
                        preferredCol = newMemberIdx % 3
                    )
                } else frame
            }
            val (persisting, reqId) = beginPersist(
                s.copy(stack = updatedStack, folderAssignId = null),
                updated
            )
            return Transition(persisting, listOf(Effect.Persist(updated, reqId)))
        }

        val assignSlot = s.pinAssignSlot
        if (assignSlot != null) {
            // Assign without launching; avoid duplicate pins (SPEC S04)
            val alreadyPinned = s.activeLayout.currentProfile().pins.indexOf(item.id)
            if (alreadyPinned >= 0 && alreadyPinned != assignSlot) {
                return Transition(
                    s.copy(toast = ToastMessage("toast_already_pinned", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                    listOf(Effect.ShowToast("toast_already_pinned"))
                )
            }
            val updated = Reorder.assignPin(s.activeLayout, assignSlot, item.id)
            val popped = if (s.stack.size > 1) s.stack.dropLast(1) else listOf(Frame(RouteId.S02, FocusId(RouteId.S02, FocusGraph.dockNode(assignSlot), item.id)))
            val (persisting, reqId) = beginPersist(
                s.copy(stack = popped, pinAssignSlot = null),
                updated
            )
            return Transition(persisting, listOf(Effect.Persist(updated, reqId)))
        }
        if (s.tileEditMode) {
            return startReorder(s, s.stack, s.top, RouteId.S04, idx, item.id)
        }
        return activateItem(s, item.id)
    }

    private fun startReorder(
        s: UiState,
        baseStack: List<Frame>,
        parentFrame: Frame?,
        parentRoute: String,
        slotOrIndex: Int,
        targetItemId: ItemId?
    ): Transition {
        val unpinnedItems = if (parentRoute == RouteId.S04) s.libraryGridItems(libraryItems(s)) else emptyList()
        val sourceIndex = if (parentRoute == RouteId.S04) {
            if (targetItemId != null) {
                unpinnedItems.indexOfFirst { it.id == targetItemId }.takeIf { it >= 0 }
                    ?: slotOrIndex.coerceIn(0, (unpinnedItems.size - 1).coerceAtLeast(0))
            } else {
                slotOrIndex.coerceIn(0, (unpinnedItems.size - 1).coerceAtLeast(0))
            }
        } else {
            slotOrIndex.coerceIn(0, Profile.PIN_COUNT - 1)
        }
        val isUnified = parentRoute == RouteId.S04
        val node = if (parentRoute == RouteId.S02) FocusGraph.dockNode(sourceIndex) else FocusGraph.cellNode(sourceIndex)
        val cols = s.libraryColumns()
        val firstRow = if (isUnified) {
            GridMath.libraryFirstRowForFocus(sourceIndex, unpinnedItems.size, cols)
        } else 0
        val preferredCol = if (isUnified) sourceIndex % cols else sourceIndex
        val frame = Frame(
            id = RouteId.S06a,
            focus = FocusId(RouteId.S06a, node, targetItemId),
            firstRow = firstRow,
            preferredCol = preferredCol,
            argument = "$parentRoute|$sourceIndex"
        )
        return Transition(
            s.copy(
                stack = baseStack + frame,
                draftLayout = s.activeLayout,
                reorderSlotIndex = sourceIndex,
                reorderOrigin = parentRoute,
                reorderItemId = targetItemId,
                reorderUnifiedView = isUnified
            )
        )
    }

    private fun selectS05(s: UiState): Transition {
        val options = menuOptionsForS05(s)
        val rowIdx = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val choice = options.getOrNull(rowIdx) ?: return Transition(s)
        val arg = s.top.argument.orEmpty()
        val targetItemId = arg.substringBefore('|').takeIf { it.isNotEmpty() }?.let(::ItemId)
        val slotOrIndex = arg.substringAfter('|', "0").toIntOrNull() ?: 0
        val parentFrame = if (s.stack.size >= 2) s.stack[s.stack.lastIndex - 1] else null
        val parentRoute = parentFrame?.id ?: RouteId.S02

        return when (choice) {
            S05Option.ADD -> {
                val baseStack = s.stack.dropLast(1)
                val libItems = libraryItems(s)
                val focus = FocusGraph.recoverLibraryFocus(libItems, null, 0)
                Transition(
                    s.copy(
                        stack = baseStack + Frame(RouteId.S04, focus, 0, 0, argument = "assign:$slotOrIndex"),
                        pinAssignSlot = slotOrIndex,
                        folderAssignId = null
                    )
                )
            }
            S05Option.MOVE -> {
                startReorder(s.copy(tileEditMode = true), s.stack.dropLast(1), parentFrame, parentRoute, slotOrIndex, targetItemId)
            }
            S05Option.TO_FOLDER -> {
                if (targetItemId == null) return onBack(s)
                if (targetItemId.isFolder) {
                    return Transition(
                        s.copy(
                            toast = ToastMessage("folder_nested_forbidden", id = s.nextRequestId),
                            nextRequestId = s.nextRequestId + 1
                        ),
                        listOf(Effect.ShowToast("folder_nested_forbidden"))
                    )
                }
                val existingFolders = s.activeLayout.currentProfile().folders
                if (existingFolders.isNotEmpty()) {
                    // Explicit destination picker (fixes B1): never auto-pick or persist before user confirms
                    return Transition(
                        s.copy(
                            stack = s.stack.dropLast(1) + Frame(
                                RouteId.S05b,
                                FocusId(RouteId.S05b, "row0"),
                                firstRow = 0,
                                argument = targetItemId.raw
                            )
                        )
                    )
                }
                // Open S08 in NEW_FOLDER mode when no folders exist yet
                Transition(
                    s.copy(
                        stack = s.stack.dropLast(1) + Frame(RouteId.S08, FocusId(RouteId.S08, "key0"), argument = "new_folder"),
                        searchQuery = "",
                        searchMode = SearchMode.NEW_FOLDER,
                        searchTargetItemId = targetItemId
                    )
                )
            }
            S05Option.HIDE -> {
                if (targetItemId == null || targetItemId == ItemId.LOCAL_SETTINGS) return Transition(s)
                val confirm = ConfirmRequest(
                    kind = ConfirmKind.HIDE_ITEM,
                    targetId = targetItemId.raw,
                    titleKey = "confirm_hide_title",
                    hintKey = "confirm_hide_hint",
                    applyKey = "action_hide"
                )
                openConfirm(s, confirm)
            }
            S05Option.REPLACE -> {
                val baseStack = s.stack.dropLast(1)
                val libItems = libraryItems(s)
                val focus = FocusGraph.recoverLibraryFocus(libItems, null, 0)
                Transition(
                    s.copy(
                        stack = baseStack + Frame(RouteId.S04, focus, 0, 0, argument = "assign:$slotOrIndex"),
                        pinAssignSlot = slotOrIndex,
                        folderAssignId = null
                    )
                )
            }
            S05Option.APP_INFO -> {
                val pkg = targetItemId?.packageNameOrNull
                val effects = if (pkg != null) listOf(Effect.OpenAppInfo(pkg)) else listOf(Effect.ShowToast("toast_local_item"))
                Transition(s.copy(stack = s.stack.dropLast(1)), effects)
            }
            S05Option.YT_MUSIC_MODE -> {
                Transition(s, listOf(Effect.CycleYtMusicStrategy))
            }
        }
    }

    private fun selectS05b(s: UiState): Transition {
        val targetItemId = s.top.argument?.takeIf { it.isNotEmpty() }?.let(::ItemId) ?: return onBack(s)
        val row = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        if (row == 0) {
            return Transition(
                s.copy(
                    stack = s.stack.dropLast(1) + Frame(RouteId.S08, FocusId(RouteId.S08, "key0"), argument = "new_folder"),
                    searchQuery = "",
                    searchMode = SearchMode.NEW_FOLDER,
                    searchTargetItemId = targetItemId
                )
            )
        }
        val folder = s.activeLayout.currentProfile().folders.getOrNull(row - 1) ?: return Transition(s)
        if (targetItemId in folder.items) {
            return Transition(
                s.copy(toast = ToastMessage("folder_duplicate_item", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                listOf(Effect.ShowToast("folder_duplicate_item"))
            )
        }
        if (folder.items.size >= Profile.MAX_FOLDER_ITEMS) {
            return Transition(
                s.copy(toast = ToastMessage("folder_full", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                listOf(Effect.ShowToast("folder_full"))
            )
        }
        val updated = s.activeLayout.updateCurrentProfile { p ->
            p.copy(folders = p.folders.map { f ->
                if (f.id == folder.id) f.copy(items = f.items + targetItemId) else f
            })
        }
        val newIdx = folder.items.size
        val (persisting, reqId) = beginPersist(
            s.copy(
                stack = s.stack.dropLast(1) + Frame(
                    RouteId.S06b,
                    FocusId(RouteId.S06b, FocusGraph.tileNode(newIdx), targetItemId),
                    firstRow = GridMath.firstRowForFocus(newIdx, 3, 0, 3),
                    preferredCol = newIdx % 3,
                    argument = folder.id
                )
            ),
            updated
        )
        return Transition(persisting, listOf(Effect.Persist(updated, reqId)))
    }

    private fun selectS05c(s: UiState): Transition {
        val folderId = s.top.argument ?: return onBack(s)
        val folder = s.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId } ?: return onBack(s)
        val row = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val baseStack = s.stack.dropLast(1)
        return if (row == 0) {
            Transition(
                s.copy(
                    stack = baseStack + Frame(RouteId.S08, FocusId(RouteId.S08, "key0")),
                    searchMode = SearchMode.RENAME_FOLDER,
                    searchQuery = folder.title,
                    searchTargetFolderId = folder.id,
                    folderRemoveMode = false
                )
            )
        } else {
            val nextStack = baseStack.mapIndexed { i, f ->
                if (i == baseStack.lastIndex && f.id == RouteId.S06b && f.argument == folderId) {
                    f.copy(focus = FocusId(RouteId.S06b, FocusGraph.tileNode(0), folder.items.firstOrNull()), firstRow = 0, preferredCol = 0)
                } else f
            }
            val reqId = s.nextRequestId
            Transition(
                s.copy(
                    stack = nextStack,
                    folderRemoveMode = true,
                    toast = ToastMessage("folder_remove_hint", id = reqId),
                    nextRequestId = reqId + 1
                ),
                listOf(Effect.ShowToast("folder_remove_hint"))
            )
        }
    }

    private fun selectS06b(s: UiState): Transition {
        val folderId = s.top.argument ?: return onBack(s)
        val folder = s.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId } ?: return onBack(s)
        if (s.top.focus.node == "actions") {
            return Transition(
                s.copy(
                    stack = s.stack + Frame(RouteId.S05c, FocusId(RouteId.S05c, "row0"), argument = folderId),
                    folderRemoveMode = false
                )
            )
        }
        val idx = FocusGraph.tileIndex(s.top.focus.node) ?: 0
        val member = folder.items.getOrNull(idx)
        return if (member != null) {
            if (s.folderRemoveMode) {
                openConfirm(
                    s,
                    ConfirmRequest(
                        kind = ConfirmKind.REMOVE_FROM_FOLDER,
                        targetId = "$folderId|${member.raw}",
                        titleKey = "confirm_hide_title",
                        hintKey = "confirm_hide_hint",
                        applyKey = "action_continue"
                    )
                )
            } else {
                activateItem(s, member)
            }
        } else {
            if (folder.items.size >= Profile.MAX_FOLDER_ITEMS) {
                return Transition(
                    s.copy(
                        toast = ToastMessage("folder_full", id = s.nextRequestId),
                        nextRequestId = s.nextRequestId + 1
                    ),
                    listOf(Effect.ShowToast("folder_full"))
                )
            }
            // "+" slot -> enter explicit folder picker mode on S04 carrying folderId (fixes A2)
            val libItems = libraryItems(s)
            val focus = FocusGraph.recoverLibraryFocus(libItems, null, 0)
            Transition(
                s.copy(
                    stack = s.stack + Frame(RouteId.S04, focus, 0, 0, argument = "folder:$folderId"),
                    folderAssignId = folderId,
                    pinAssignSlot = null
                )
            )
        }
    }

    private fun selectS08(s: UiState): Transition {
        val node = s.top.focus.node
        val keys = KeyboardMaps.keysFor(s.searchKeyboard)
        return when {
            node.startsWith("seg") -> {
                val segIdx = FocusGraph.segIndex(node) ?: 0
                val nextLayout = when (segIdx) {
                    1 -> KeyboardLayout.DE
                    2 -> KeyboardLayout.NUM
                    else -> KeyboardLayout.RU
                }
                Transition(s.copy(searchKeyboard = nextLayout))
            }
            node.startsWith("key") -> {
                val idx = FocusGraph.keyIndex(node) ?: 0
                val rawCh = keys.getOrNull(idx) ?: return Transition(s)
                val nextQuery = if (s.searchMode == SearchMode.SEARCH) {
                    Normalizer.appendCodePoints(s.searchQuery, rawCh, Normalizer.MAX_QUERY_CODEPOINTS)
                } else {
                    val ch = if (s.searchQuery.isEmpty() || s.searchQuery.endsWith(' ')) rawCh.uppercase() else rawCh
                    Normalizer.truncateGraphemes(s.searchQuery + ch, Normalizer.MAX_FOLDER_NAME_GRAPHEMES)
                }
                Transition(s.copy(searchQuery = nextQuery))
            }
            node == FocusGraph.KEY_CLEAR -> {
                Transition(s.copy(searchQuery = ""))
            }
            node == "func0" -> {
                val nextLayout = when (s.searchKeyboard) {
                    KeyboardLayout.RU -> KeyboardLayout.DE
                    KeyboardLayout.DE -> KeyboardLayout.NUM
                    KeyboardLayout.NUM -> KeyboardLayout.RU
                }
                Transition(s.copy(searchKeyboard = nextLayout))
            }
            node == "func1" -> {
                val nextQuery = if (s.searchMode == SearchMode.SEARCH) {
                    Normalizer.appendCodePoints(s.searchQuery, " ", Normalizer.MAX_QUERY_CODEPOINTS)
                } else {
                    Normalizer.truncateGraphemes(s.searchQuery + " ", Normalizer.MAX_FOLDER_NAME_GRAPHEMES)
                }
                Transition(s.copy(searchQuery = nextQuery))
            }
            node == "func2" -> {
                val nextQuery = if (s.searchMode == SearchMode.SEARCH) {
                    Normalizer.deleteLastCodePoint(s.searchQuery)
                } else {
                    Normalizer.deleteLastGrapheme(s.searchQuery)
                }
                Transition(s.copy(searchQuery = nextQuery))
            }
            node == "func3" -> {
                if (s.searchMode == SearchMode.SEARCH) {
                    val results = searchResults(s)
                    if (results.isNotEmpty()) {
                        Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S08, "result0", results.first().id))))
                    } else {
                        Transition(s)
                    }
                } else {
                    saveFolderName(s)
                }
            }
            node.startsWith("result") -> {
                val idx = FocusGraph.resultIndex(node) ?: 0
                if (s.searchMode != SearchMode.SEARCH) {
                    return saveFolderName(s)
                }
                val results = searchResults(s)
                val target = results.getOrNull(idx)
                if (target != null) {
                    activateItem(s, target.id)
                } else {
                    // Last row is "В браузере..." — requires explicit confirmation (SPEC S08)
                    val confirm = ConfirmRequest(
                        kind = ConfirmKind.OPEN_BROWSER_SEARCH,
                        targetId = s.searchQuery,
                        titleKey = "confirm_browser_title",
                        hintKey = "confirm_browser_hint",
                        applyKey = "action_open"
                    )
                    openConfirm(s, confirm)
                }
            }
            else -> Transition(s)
        }
    }

    private fun saveFolderName(s: UiState): Transition {
        val cleanName = Normalizer.truncateGraphemes(s.searchQuery.trim(), Normalizer.MAX_FOLDER_NAME_GRAPHEMES)
        if (s.searchMode == SearchMode.NEW_PROFILE) {
            if (cleanName.isEmpty()) {
                return Transition(
                    s.copy(toast = ToastMessage("profile_name_empty", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                    listOf(Effect.ShowToast("profile_name_empty"))
                )
            }
            val exists = s.activeLayout.profiles.any { Normalizer.normalize(it.title) == Normalizer.normalize(cleanName) }
            if (exists) {
                return Transition(
                    s.copy(toast = ToastMessage("profile_name_conflict", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                    listOf(Effect.ShowToast("profile_name_conflict"))
                )
            }
            if (s.activeLayout.profiles.size >= Layout.MAX_PROFILES) {
                return onBack(s)
            }
            val newId = "p_${s.nextRequestId}"
            return Transition(
                s.copy(
                    stack = s.stack + Frame(
                        RouteId.S10b,
                        FocusId(RouteId.S10b, FocusGraph.cellNode(0)),
                        firstRow = 0,
                        argument = "new:$cleanName"
                    ),
                    pendingProfileName = cleanName,
                    pendingProfileId = newId,
                    nextRequestId = s.nextRequestId + 1
                )
            )
        }
        if (cleanName.isEmpty()) {
            return Transition(
                s.copy(toast = ToastMessage("folder_name_empty", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                listOf(Effect.ShowToast("folder_name_empty"))
            )
        }
        val profile = s.activeLayout.currentProfile()
        val conflict = profile.folders.any {
            Normalizer.normalize(it.title) == Normalizer.normalize(cleanName) && it.id != s.searchTargetFolderId
        }
        if (conflict) {
            return Transition(
                s.copy(toast = ToastMessage("folder_name_conflict", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                listOf(Effect.ShowToast("folder_name_conflict"))
            )
        }
        val newFolderReqId = s.nextRequestId
        val updated = when (s.searchMode) {
            SearchMode.RENAME_FOLDER -> {
                val fid = s.searchTargetFolderId ?: return onBack(s)
                s.activeLayout.updateCurrentProfile { p ->
                    p.copy(folders = p.folders.map { if (it.id == fid) it.copy(title = cleanName) else it })
                }
            }
            SearchMode.NEW_FOLDER -> {
                val newId = "f_${newFolderReqId}"
                val sourceItemId = s.searchTargetItemId
                val members = listOfNotNull(sourceItemId)
                val folder = Folder(id = newId, title = cleanName, items = members)
                s.activeLayout.updateCurrentProfile { p ->
                    val updatedPins = if (sourceItemId != null) {
                        p.pins.map { pin -> if (pin == sourceItemId) folder.itemId else pin }
                    } else p.pins
                    p.copy(folders = p.folders + folder, pins = updatedPins)
                }
            }
            SearchMode.SEARCH, SearchMode.NEW_PROFILE -> return Transition(s)
        }
        val nextStack = s.stack.dropLast(1)
        val (persisting, reqId) = beginPersist(
            s.copy(
                stack = if (nextStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else nextStack,
                searchMode = SearchMode.SEARCH,
                searchQuery = "",
                searchTargetFolderId = null,
                searchTargetItemId = null
            ),
            updated
        )
        return Transition(persisting, listOf(Effect.Persist(updated, reqId)))
    }

    private fun selectS09(s: UiState): Transition {
        val node = s.top.focus.node
        val base = s.stack.dropLast(1)
        val withoutPanel = s.copy(
            stack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base,
            s09Tab = ControlTab.CONTROLS
        )
        return when (node) {
            FocusGraph.S09_TAB_CONTROLS -> Transition(
                replaceTop(s.copy(s09Tab = ControlTab.CONTROLS), s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls"))
            )
            FocusGraph.S09_TAB_PROFILES -> {
                val activeIdx = s.activeLayout.profiles.indexOfFirst { it.id == s.activeLayout.activeProfile }.coerceAtLeast(0)
                val nextArg = if (s.top.argument == "root:controls") "sub:${FocusGraph.S09_TAB_CONTROLS}" else s.top.argument
                Transition(
                    replaceTop(s.copy(s09Tab = ControlTab.PROFILES), s.top.copy(focus = FocusId(RouteId.S09, FocusGraph.profileNode(activeIdx)), argument = nextArg))
                )
            }
            FocusGraph.S09_ALL_APPS -> openRoute(withoutPanel, RouteId.S04, "cell0")
            FocusGraph.S09_WIFI -> Transition(withoutPanel, listOf(Effect.OpenWifiSettings))
            FocusGraph.S09_BLUETOOTH -> Transition(withoutPanel, listOf(Effect.OpenBluetoothSettings))
            FocusGraph.S09_RECENTS -> {
                val firstRecent = recentItems(withoutPanel).firstOrNull()?.id
                Transition(withoutPanel.copy(stack = withoutPanel.stack + Frame(RouteId.S07, FocusId(RouteId.S07, FocusGraph.rowNode(0), firstRecent))))
            }
            FocusGraph.S09_SEARCH -> Transition(
                withoutPanel.copy(
                    stack = withoutPanel.stack + Frame(RouteId.S08, FocusId(RouteId.S08, "key0")),
                    searchMode = SearchMode.SEARCH,
                    searchQuery = ""
                )
            )
            FocusGraph.S09_RECEIVER -> openRoute(withoutPanel, RouteId.S14, "row0")
            FocusGraph.S09_SETTINGS -> openRoute(withoutPanel.copy(settingsDetailRow = 0), RouteId.S11, "row0")
            FocusGraph.S09_ACCESS -> openRoute(withoutPanel, RouteId.S12, "row0")
            FocusGraph.S09_SAVER -> {
                val opened = openRoute(withoutPanel, RouteId.S19, "wake")
                opened.copy(effects = opened.effects + Effect.StartWallpaperCycle(WALLPAPER_CYCLE_MS))
            }
            FocusGraph.S09_RECOVERY -> openRoute(withoutPanel, RouteId.S25, "row0")
            FocusGraph.S09_PROFILES -> {
                val activeIdx = s.activeLayout.profiles.indexOfFirst { it.id == s.activeLayout.activeProfile }.coerceAtLeast(0)
                Transition(
                    replaceTop(
                        s.copy(s09Tab = ControlTab.PROFILES),
                        s.top.copy(
                            focus = FocusId(RouteId.S09, FocusGraph.profileNode(activeIdx)),
                            argument = "sub:${FocusGraph.S09_PROFILES}"
                        )
                    )
                )
            }
            FocusGraph.S09_MANAGE_TILES -> {
                val enabled = !withoutPanel.tileEditMode
                val fixedStack = if (enabled && withoutPanel.top.id == RouteId.S02 && FocusGraph.isCapsuleNode(withoutPanel.top.focus.node)) {
                    val col = withoutPanel.top.preferredCol.coerceIn(0, Profile.PIN_COUNT - 1)
                    val pinItem = withoutPanel.activeLayout.currentProfile().pins.getOrNull(col)
                    withoutPanel.stack.dropLast(1) + withoutPanel.top.copy(focus = FocusId(RouteId.S02, FocusGraph.dockNode(col), pinItem), preferredCol = col)
                } else withoutPanel.stack
                val reqId = withoutPanel.nextRequestId
                val toastKey = if (enabled) "tile_edit_mode_on" else "tile_edit_mode_off"
                Transition(
                    withoutPanel.copy(
                        stack = fixedStack,
                        tileEditMode = enabled,
                        toast = ToastMessage(toastKey, id = reqId),
                        nextRequestId = reqId + 1
                    ),
                    listOf(Effect.ShowToast(toastKey))
                )
            }
            FocusGraph.PROFILE_ADD -> {
                if (s.activeLayout.profiles.size >= Layout.MAX_PROFILES) {
                    Transition(s)
                } else {
                    Transition(
                        s.copy(
                            stack = s.stack + Frame(RouteId.S08, FocusId(RouteId.S08, "key0")),
                            searchMode = SearchMode.NEW_PROFILE,
                            searchQuery = ""
                        )
                    )
                }
            }
            else -> {
                val idx = FocusGraph.profileIndex(node)
                val target = idx?.let { s.activeLayout.profiles.getOrNull(it) }
                if (target != null) {
                    applySelectedProfile(s, target.id)
                } else {
                    Transition(withoutPanel)
                }
            }
        }
    }

    private fun applySelectedProfile(s: UiState, targetProfileId: String): Transition {
        val target = s.activeLayout.profiles.firstOrNull { it.id == targetProfileId } ?: return onBack(s)
        if (target.id == s.activeLayout.activeProfile) {
            return if (s.top.id == RouteId.S09) {
                closeControlCenter(s)
            } else {
                val popped = s.stack.dropLast(1)
                Transition(
                    s.copy(
                        stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusGraph.recoverDockFocus(target.pins, target.lastFocus, availableIds = availableItemIdsOrNull(s)))) else popped,
                        s09Tab = ControlTab.CONTROLS
                    )
                )
            }
        }
        val availableIds = availableItemIdsOrNull(s)
        val recovered = FocusGraph.recoverDockFocus(target.pins, target.lastFocus, availableIds = availableIds)
        val col = FocusGraph.dockIndex(recovered.node) ?: 0
        val nextStack = listOf(Frame(RouteId.S02, recovered, preferredCol = col))
        val nextRev = s.heroRevision + 1
        val reqToastId = s.nextRequestId
        val updated = s.activeLayout.copy(activeProfile = target.id)
        val (persisting, reqId) = beginPersist(
            s.copy(
                stack = nextStack,
                heroKey = null,
                heroRevision = nextRev,
                s09Tab = ControlTab.CONTROLS,
                tileEditMode = false,
                toast = ToastMessage("profile_switched", arg = target.title, id = reqToastId),
                nextRequestId = reqToastId + 1
            ),
            updated
        )
        return Transition(
            persisting,
            listOf(
                Effect.Persist(updated, reqId),
                Effect.ScheduleHero(recovered.item, nextRev, HERO_SETTLE_MS),
                Effect.ShowToast("profile_switched")
            )
        )
    }

    private fun moveS10(s: UiState, dir: Direction): Transition {
        if (dir != Direction.LEFT && dir != Direction.RIGHT) return Transition(s)
        val profilesCount = s.activeLayout.profiles.size
        val hasAdd = profilesCount < Layout.MAX_PROFILES
        val total = profilesCount + if (hasAdd) 1 else 0
        if (total <= 0) return Transition(s)
        val node = s.top.focus.node
        val cur = if (node == FocusGraph.PROFILE_ADD && hasAdd) {
            profilesCount
        } else {
            (FocusGraph.profileIndex(node) ?: 0).coerceIn(0, (profilesCount - 1).coerceAtLeast(0))
        }
        val next = when (dir) {
            Direction.LEFT -> (cur - 1).coerceAtLeast(0)
            Direction.RIGHT -> (cur + 1).coerceAtMost(total - 1)
            else -> cur
        }
        val nextNode = if (hasAdd && next == profilesCount) FocusGraph.PROFILE_ADD else FocusGraph.profileNode(next)
        // Moving focus in S10 NEVER changes activeProfile
        return Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S10, nextNode))))
    }

    private fun selectS10(s: UiState): Transition {
        val node = s.top.focus.node
        if (node == FocusGraph.PROFILE_ADD) {
            return if (s.activeLayout.profiles.size >= Layout.MAX_PROFILES) {
                Transition(s)
            } else {
                Transition(
                    s.copy(
                        stack = s.stack + Frame(RouteId.S08, FocusId(RouteId.S08, "key0")),
                        searchMode = SearchMode.NEW_PROFILE,
                        searchQuery = ""
                    )
                )
            }
        }
        val idx = FocusGraph.profileIndex(node)
        val target = idx?.let { s.activeLayout.profiles.getOrNull(it) }
        return if (target != null) applySelectedProfile(s, target.id) else onBack(s)
    }

    private fun moveS10b(s: UiState, dir: Direction): Transition {
        val rows = S10B_ROWS
        val node = s.top.focus.node
        val (curRow, curCol) = when {
            node == FocusGraph.AVATAR_BTN_COLOR -> return if (dir == Direction.UP) {
                Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S10b, FocusGraph.cellNode(8)), firstRow = 0)))
            } else if (dir == Direction.RIGHT) {
                Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S10b, FocusGraph.AVATAR_BTN_PHOTO))))
            } else Transition(s)
            node == FocusGraph.AVATAR_BTN_PHOTO -> return if (dir == Direction.UP) {
                Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S10b, FocusGraph.cellNode(9)), firstRow = 0)))
            } else if (dir == Direction.LEFT) {
                Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S10b, FocusGraph.AVATAR_BTN_COLOR))))
            } else Transition(s)
            node.startsWith("cell") -> {
                val cellIdx = FocusGraph.cellIndex(node) ?: 0
                var foundRow = 0
                var foundCol = 0
                for (r in rows.indices) {
                    val c = rows[r].indexOf(cellIdx)
                    if (c >= 0) {
                        foundRow = r
                        foundCol = c
                        break
                    }
                }
                foundRow to foundCol
            }
            else -> 0 to 0
        }
        val (nextRow, nextCol) = when (dir) {
            Direction.LEFT -> curRow to (curCol - 1).coerceAtLeast(0)
            Direction.RIGHT -> curRow to (curCol + 1).coerceAtMost(rows[curRow].lastIndex)
            Direction.UP -> {
                val r = (curRow - 1).coerceAtLeast(0)
                r to curCol.coerceAtMost(rows[r].lastIndex)
            }
            Direction.DOWN -> {
                val r = (curRow + 1).coerceAtMost(rows.lastIndex)
                r to curCol.coerceAtMost(rows[r].lastIndex)
            }
        }
        val nextCell = rows[nextRow][nextCol]
        val nextNode = FocusGraph.cellNode(nextCell)
        val nextFirstRow = if (nextRow >= 2) 1 else 0
        return if (nextNode == node && nextFirstRow == s.top.firstRow) {
            Transition(s)
        } else {
            Transition(
                replaceTop(
                    s,
                    s.top.copy(
                        focus = FocusId(RouteId.S10b, nextNode),
                        firstRow = nextFirstRow
                    )
                )
            )
        }
    }

    private fun nextInitialsAvatarSpec(currentAvatar: String?, profileId: String, profileIds: Collection<String>): String {
        val currentIdx = when {
            currentAvatar?.startsWith("initials:") == true -> currentAvatar.removePrefix("initials:").toIntOrNull()
            currentAvatar == "initials" -> 0
            else -> null
        }
        val nextIdx = if (currentIdx != null) {
            (currentIdx + 1) % Profile.INITIALS_PALETTE_COUNT
        } else {
            val base = (profileId.hashCode() and Int.MAX_VALUE) % Profile.INITIALS_PALETTE_COUNT
            if (profileIds.isEmpty()) 0 else base
        }
        return "initials:$nextIdx"
    }

    private fun selectS10b(s: UiState): Transition {
        val isNewProfile = s.pendingProfileName != null && s.top.argument?.startsWith("new:") == true
        val targetId = if (isNewProfile) {
            s.pendingProfileId ?: "p_${s.nextRequestId}"
        } else {
            s.top.argument?.takeIf { it.isNotBlank() } ?: s.activeLayout.activeProfile
        }
        val existingProfile = if (isNewProfile) null else {
            s.activeLayout.profiles.firstOrNull { it.id == targetId } ?: return onBack(s)
        }
        val node = s.top.focus.node
        return when {
            node == FocusGraph.AVATAR_BTN_PHOTO || node == FocusGraph.cellNode(9) -> {
                Transition(s, listOf(Effect.PickProfilePhoto(targetId)))
            }
            node == FocusGraph.AVATAR_BTN_COLOR || node == FocusGraph.cellNode(8) -> {
                val spec = if (isNewProfile) {
                    "initials:${s.activeLayout.profiles.size % Profile.INITIALS_PALETTE_COUNT}"
                } else {
                    nextInitialsAvatarSpec(existingProfile!!.avatar, targetId, s.activeLayout.profiles.map { it.id })
                }
                onProfileAvatarSelected(s, targetId, spec)
            }
            node.startsWith("cell") -> {
                val idx = FocusGraph.cellIndex(node) ?: 0
                when (idx) {
                    in 0 until Profile.MEMOJI_COUNT -> onProfileAvatarSelected(s, targetId, "memoji:$idx")
                    in 10 until (10 + Profile.INITIALS_PALETTE_COUNT) -> onProfileAvatarSelected(s, targetId, "initials:${idx - 10}")
                    else -> Transition(s)
                }
            }
            else -> Transition(s)
        }
    }

    private fun onProfileAvatarSelected(s: UiState, profileId: String, avatarSpec: String): Transition {
        if (!Profile.isValidAvatarSpec(avatarSpec)) return Transition(s)
        val pendingName = s.pendingProfileName
        val isNewProfile = pendingName != null && (profileId == s.pendingProfileId || s.top.argument?.startsWith("new:") == true)
        if (isNewProfile) {
            val cleanName = pendingName!!
            if (s.activeLayout.profiles.size >= Layout.MAX_PROFILES) {
                return onBack(s)
            }
            val req = s.nextRequestId
            val finalId = s.pendingProfileId ?: profileId
            val wp = Layout.BUILTIN_WALLPAPERS[s.activeLayout.profiles.size % Layout.BUILTIN_WALLPAPERS.size]
            val newProfile = Profile(id = finalId, title = cleanName, pins = Layout.defaultPins(), wallpaper = wp, avatar = avatarSpec)
            val updatedLayout = s.activeLayout.copy(
                profiles = s.activeLayout.profiles + newProfile,
                activeProfile = finalId
            )
            val baseFrames = s.stack.filterNot {
                it.id == RouteId.S10b || it.id == RouteId.S08 || it.id == RouteId.S09 || it.id == RouteId.S10
            }
            val nextStack = if (baseFrames.isEmpty()) {
                listOf(Frame(RouteId.S02, FocusGraph.recoverDockFocus(newProfile.pins, null)))
            } else {
                baseFrames.map { f ->
                    if (f.id == RouteId.S02) f.copy(focus = FocusGraph.recoverDockFocus(newProfile.pins, null), preferredCol = 0)
                    else f
                }
            }
            val (persisting, reqId) = beginPersist(
                s.copy(
                    stack = nextStack,
                    heroKey = null,
                    searchMode = SearchMode.SEARCH,
                    searchQuery = "",
                    searchTargetFolderId = null,
                    searchTargetItemId = null,
                    pendingProfileName = null,
                    pendingProfileId = null,
                    s09Tab = ControlTab.CONTROLS,
                    toast = ToastMessage("profile_switched", arg = cleanName, id = req),
                    nextRequestId = req + 1
                ),
                updatedLayout
            )
            return Transition(persisting, listOf(Effect.Persist(updatedLayout, reqId), Effect.ShowToast("profile_switched")))
        }
        if (s.activeLayout.profiles.none { it.id == profileId }) return Transition(s)
        val updated = s.activeLayout.copy(
            profiles = s.activeLayout.profiles.map { p ->
                if (p.id == profileId) p.copy(avatar = avatarSpec) else p
            }
        )
        val (persisting, reqId) = beginPersist(s, updated)
        val next = persisting.copy(
            toast = ToastMessage("avatar_updated", id = reqId)
        )
        return Transition(next, listOf(Effect.Persist(updated, reqId), Effect.ShowToast("avatar_updated")))
    }

    private fun selectS11(s: UiState): Transition {
        val node = s.top.focus.node
        if (node.startsWith("row")) {
            val row = FocusGraph.rowIndex(node) ?: 0
            return when (row) {
                3 -> openRoute(s, RouteId.S12, "row0")
                4 -> {
                    if (s.capabilities.canOpenSystemSettings) {
                        Transition(s, listOf(Effect.OpenSystemSettings))
                    } else {
                        Transition(
                            s.copy(toast = ToastMessage("settings_manual_path", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                            listOf(Effect.ShowToast("settings_manual_path"))
                        )
                    }
                }
                5 -> openRoute(s, RouteId.S25, "row0")
                6 -> Transition(
                    s.copy(settingsDetailRow = 6),
                    listOf(Effect.OpenBootLaunchSettings(s.activeLayout.locale))
                )
                8 -> {
                    val activeId = s.activeLayout.activeProfile
                    Transition(
                        s.copy(
                            settingsDetailRow = 8,
                            stack = s.stack + Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(0)), argument = activeId)
                        )
                    )
                }
                10 -> {
                    val next = s.copy(settingsDetailRow = 10)
                    Transition(
                        replaceTop(next, next.top.copy(focus = FocusId(RouteId.S11, "value0"))),
                        listOf(Effect.RefreshNetworkStatus)
                    )
                }
                12 -> {
                    val next = s.copy(settingsDetailRow = 12)
                    Transition(
                        replaceTop(next, next.top.copy(focus = FocusId(RouteId.S11, "value0"))),
                        listOf(Effect.RefreshReceiver)
                    )
                }
                else -> {
                    val valuesCount = s11ValuesCount(s.copy(settingsDetailRow = row))
                    val targetFocus = if (valuesCount > 0) FocusId(RouteId.S11, "value0") else FocusId(RouteId.S11, FocusGraph.rowNode(row))
                    val next = s.copy(settingsDetailRow = row)
                    Transition(replaceTop(next, next.top.copy(focus = targetFocus)))
                }
            }
        }
        val valIdx = FocusGraph.valueIndex(node) ?: return Transition(s)
        return when (s.settingsDetailRow) {
            0 -> { // Language RU / DE
                val targetLocale = if (valIdx == 1) "de" else "ru"
                val updated = s.activeLayout.copy(locale = targetLocale)
                val (persisting, reqId) = beginPersist(
                    s.copy(searchKeyboard = if (targetLocale == "de") KeyboardLayout.DE else KeyboardLayout.RU),
                    updated
                )
                val effects = mutableListOf<Effect>(
                    Effect.Persist(updated, reqId),
                    Effect.ApplyLocale(targetLocale),
                    Effect.QueryApps(targetLocale)
                )
                if (s.capabilities.receiverIpcAvailable) {
                    effects.add(Effect.SyncReceiverLocale(targetLocale))
                }
                Transition(persisting, effects)
            }
            1 -> { // Wallpaper & Aerial Screensaver
                when (valIdx) {
                    Layout.BUILTIN_WALLPAPERS.size -> {
                        val opened = openRoute(s, RouteId.S19, "wake")
                        return opened.copy(effects = opened.effects + Effect.StartWallpaperCycle(WALLPAPER_CYCLE_MS))
                    }
                    Layout.BUILTIN_WALLPAPERS.size + 1 -> {
                        return Transition(s, listOf(Effect.CycleAerialCategory))
                    }
                    Layout.BUILTIN_WALLPAPERS.size + 2 -> {
                        val options = IDLE_SECONDS_OPTIONS
                        val cur = s.activeLayout.appearance.idleSeconds
                        val curIdx = options.indexOf(cur)
                        val nextIdle = options[(curIdx + 1) % options.size]
                        val updated = s.activeLayout.copy(
                            appearance = s.activeLayout.appearance.copy(idleSeconds = nextIdle)
                        )
                        val (persisting, reqId) = beginPersist(s, updated)
                        return Transition(persisting, listOf(Effect.Persist(updated, reqId)))
                    }
                    Layout.BUILTIN_WALLPAPERS.size + 3 -> {
                        return Transition(s, listOf(Effect.PickAerialVideoFile))
                    }
                    else -> {
                        val wp = Layout.BUILTIN_WALLPAPERS.getOrNull(valIdx) ?: return Transition(s)
                        val updated = s.activeLayout.updateCurrentProfile { it.copy(wallpaper = wp) }
                        val (persisting, reqId) = beginPersist(
                            s.copy(activeWallpaperIndex = valIdx, heroKey = null),
                            updated
                        )
                        Transition(persisting, listOf(Effect.Persist(updated, reqId)))
                    }
                }
            }
            2 -> { // Hidden apps restore
                val hiddenId = s.activeLayout.currentProfile().hidden.getOrNull(valIdx) ?: return Transition(s)
                val updated = s.activeLayout.updateCurrentProfile { p -> p.copy(hidden = p.hidden - hiddenId) }
                val remaining = updated.currentProfile().hidden.size
                val nextFocus = if (remaining == 0) {
                    FocusId(RouteId.S11, "row2")
                } else {
                    FocusId(RouteId.S11, FocusGraph.valueNode(valIdx.coerceAtMost(remaining - 1)))
                }
                val (persisting, reqId) = beginPersist(s, updated)
                val next = persisting.copy(toast = ToastMessage("toast_restored", id = reqId))
                Transition(
                    replaceTop(next, next.top.copy(focus = nextFocus)),
                    listOf(Effect.Persist(updated, reqId), Effect.ShowToast("toast_restored"))
                )
            }
            7 -> { // System utilities (0 = Recovery S25, 1..N = relocated Fire OS utilities)
                if (valIdx == 0) {
                    openRoute(s, RouteId.S25, "row0")
                } else {
                    val util = utilityItems(s).getOrNull(valIdx - 1) ?: return Transition(s)
                    launchItem(s, util.id)
                }
            }
            8 -> { // Profile Avatar picker
                val activeId = s.activeLayout.activeProfile
                Transition(
                    s.copy(
                        stack = s.stack + Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(0)), argument = activeId)
                    )
                )
            }
            9 -> { // Custom Interface Font
                when (valIdx) {
                    0 -> Transition(s, listOf(Effect.ResetCustomFont))
                    1 -> Transition(s, listOf(Effect.ImportCustomFontFromFolder))
                    2 -> Transition(s, listOf(Effect.PickCustomFontFile))
                    else -> Transition(s)
                }
            }
            10 -> { // Network & Wi-Fi
                when (valIdx) {
                    0 -> Transition(s, listOf(Effect.RefreshNetworkStatus))
                    1 -> Transition(s, listOf(Effect.OpenWifiSettings))
                    else -> Transition(s)
                }
            }
            11 -> { // Remotes & Bluetooth
                if (valIdx == 0) Transition(s, listOf(Effect.OpenBluetoothSettings)) else Transition(s)
            }
            12 -> { // AirPlay Receiver
                when (valIdx) {
                    0 -> openRoute(s, RouteId.S14, "row0")
                    1 -> Transition(s, listOf(Effect.RefreshReceiver))
                    else -> Transition(s)
                }
            }
            13 -> { // Dynamic Covers & Sources
                when (valIdx) {
                    0 -> Transition(s, listOf(Effect.ToggleCoverSource("tmdb")))
                    1 -> Transition(s, listOf(Effect.ToggleCoverSource("youtube")))
                    2 -> Transition(s, listOf(Effect.ToggleCoverSource("music")))
                    3 -> Transition(s, listOf(Effect.ImportCoverConfig))
                    4 -> Transition(s, listOf(Effect.RefreshDynamicCovers))
                    5 -> Transition(s, listOf(Effect.ClearCoverCache))
                    else -> Transition(s)
                }
            }
            else -> Transition(s)
        }
    }

    private fun selectS12(s: UiState): Transition {
        val row = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val app = s.activeLayout.appearance
        if (row == 5) {
            return openConfirm(
                s,
                ConfirmRequest(
                    kind = ConfirmKind.RESET_ACCESSIBILITY,
                    titleKey = "confirm_reset_title",
                    hintKey = "confirm_reset_hint",
                    applyKey = "action_reset"
                )
            )
        }
        val nextApp = when (row) {
            0 -> app.copy(fontScale = if (app.fontScale >= 1.25f) 1.0f else 1.25f)
            1 -> app.copy(highContrast = !app.highContrast)
            2 -> app.copy(reduceMotion = !app.reduceMotion)
            3 -> app.copy(reduceTransparency = !app.reduceTransparency)
            4 -> app.copy(overscan = when (app.overscan) { 0 -> 3; 3 -> 5; else -> 0 })
            else -> app
        }
        val updated = s.activeLayout.copy(appearance = nextApp)
        val (persisting, reqId) = beginPersist(s, updated)
        return Transition(persisting, listOf(Effect.Persist(updated, reqId)))
    }

    private fun selectS13(s: UiState): Transition {
        if (s.top.focus.node == "cancel") return onBack(s)
        val target = s.sheetTargetId ?: return onBack(s)
        val popped = s.copy(stack = s.stack.dropLast(1))
        return activateItem(popped, target, allowFallbackSheet = false)
    }

    private fun selectS14(s: UiState): Transition {
        val row = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        if (s.s14ModePickerOpen) {
            return when (row) {
                0 -> applyReceiverMode(s.copy(s14ModePickerOpen = false), ReceiverMode.OFF)
                1 -> {
                    if (!s.capabilities.receiverIpcAvailable) {
                        val reqId = s.nextRequestId
                        Transition(
                            replaceTop(
                                s.copy(s14ModePickerOpen = false, toast = ToastMessage("receiver_ipc_unavailable", id = reqId), nextRequestId = reqId + 1),
                                s.top.copy(focus = FocusId(RouteId.S14, "row0"))
                            ),
                            listOf(Effect.ShowToast("receiver_ipc_unavailable", 4000L))
                        )
                    } else {
                        applyReceiverMode(s.copy(s14ModePickerOpen = false), ReceiverMode.VISIBLE)
                    }
                }
                2 -> {
                    val alwaysSupported = s.capabilities.receiverIpcAvailable &&
                        s.receiverStatus.state != ReceiverConnectionState.MISSING &&
                        s.receiverStatus.lastErrorCode != ReceiverErrorCode.UNAUTHORIZED_SIGNATURE &&
                        (!s.receiverCapabilitiesFetched || ReceiverMode.ALWAYS in s.receiverStatus.supportedModes)
                    if (!alwaysSupported) {
                        val reqId = s.nextRequestId
                        Transition(
                            replaceTop(
                                s.copy(s14ModePickerOpen = false, toast = ToastMessage("receiver_always_unavailable", id = reqId), nextRequestId = reqId + 1),
                                s.top.copy(focus = FocusId(RouteId.S14, "row0"))
                            ),
                            listOf(Effect.ShowToast("receiver_always_unavailable", 4000L))
                        )
                    } else {
                        openConfirm(
                            s.copy(s14ModePickerOpen = false),
                            ConfirmRequest(
                                kind = ConfirmKind.ENABLE_ALWAYS_RECEIVER,
                                titleKey = "receiver_confirm_always_title",
                                hintKey = "receiver_confirm_always_hint",
                                applyKey = "action_continue"
                            )
                        )
                    }
                }
                else -> Transition(s)
            }
        }
        return when (row) {
            0 -> {
                val curIdx = when (s.desiredReceiverMode) {
                    ReceiverMode.OFF -> 0
                    ReceiverMode.VISIBLE -> 1
                    ReceiverMode.ALWAYS -> 2
                }
                Transition(
                    replaceTop(
                        s.copy(s14ModePickerOpen = true),
                        s.top.copy(focus = FocusId(RouteId.S14, FocusGraph.rowNode(curIdx)))
                    )
                )
            }
            1 -> Transition(
                s.copy(toast = ToastMessage("receiver_howto_hint", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                listOf(Effect.ShowToast("receiver_howto_hint", 4000L))
            )
            2 -> {
                val checkEffect = if (s.desiredReceiverMode == ReceiverMode.OFF) {
                    Effect.ProbeReceiver
                } else {
                    Effect.RefreshReceiver
                }
                Transition(s, listOf(checkEffect))
            }
            else -> Transition(s)
        }
    }

    private fun selectS17(s: UiState): Transition {
        return if (s.top.focus.node == "close") {
            onBack(s)
        } else {
            onReceiverRetry(s)
        }
    }

    private fun selectS25(s: UiState): Transition {
        val row = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        return when (row) {
            0 -> {
                if (s.retryUsed) {
                    Transition(
                        s.copy(toast = ToastMessage("recovery_retry_exhausted", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                        listOf(Effect.ShowToast("recovery_retry_exhausted"))
                    )
                } else {
                    val next = s.copy(retryUsed = true, error = null, safeMode = false, safeModeReason = null)
                    Transition(next, listOf(Effect.LoadState, Effect.QueryApps(s.activeLayout.locale)))
                }
            }
            1 -> openConfirm(
                s,
                ConfirmRequest(
                    kind = ConfirmKind.OPEN_PROJECTIVY,
                    titleKey = "confirm_switch_screen_title",
                    hintKey = "confirm_projectivy_hint",
                    applyKey = "action_continue"
                )
            )
            2 -> openConfirm(
                s,
                ConfirmRequest(
                    kind = ConfirmKind.AMAZON_ROLLBACK_INFO,
                    titleKey = "recovery_amazon_title",
                    hintKey = "recovery_amazon_manual_hint",
                    applyKey = "action_close"
                )
            )
            else -> Transition(s)
        }
    }

    private fun selectS25b(s: UiState): Transition {
        return if (s.top.focus.node == "apply") onConfirmAction(s) else onCancelConfirm(s)
    }

    private fun onConfirmAction(s: UiState): Transition {
        val req = s.confirmRequest ?: return onCancelConfirm(s)
        if (s.pending != null) return Transition(s)
        val withoutConfirm = s.copy(stack = s.stack.dropLast(1), confirmRequest = null)

        return when (req.kind) {
            ConfirmKind.HIDE_ITEM -> {
                val itemId = req.targetId?.let(::ItemId) ?: return Transition(withoutConfirm)
                if (itemId == ItemId.LOCAL_SETTINGS) return Transition(withoutConfirm)
                val updated = withoutConfirm.activeLayout.updateCurrentProfile { p ->
                    p.copy(
                        hidden = (p.hidden + itemId).distinct(),
                        pins = p.pins.map { if (it == itemId) null else it }
                    )
                }
                // Pop S05 if present beneath confirm
                val cleanStack = if (withoutConfirm.top.id == RouteId.S05) withoutConfirm.stack.dropLast(1) else withoutConfirm.stack
                val (persisting, reqId) = beginPersist(withoutConfirm.copy(stack = cleanStack), updated)
                Transition(persisting, listOf(Effect.Persist(updated, reqId)))
            }
            ConfirmKind.OPEN_PROJECTIVY -> {
                val reqId = withoutConfirm.nextRequestId
                Transition(
                    withoutConfirm.copy(pending = reqId, nextRequestId = reqId + 1),
                    listOf(
                        Effect.LaunchPackage(PROJECTIVY_PACKAGE, reqId),
                        Effect.ScheduleLaunchTimeout(reqId, LAUNCH_TIMEOUT_MS)
                    )
                )
            }
            ConfirmKind.RESET_ACCESSIBILITY -> {
                val updated = withoutConfirm.activeLayout.copy(appearance = Appearance())
                val (persisting, reqId) = beginPersist(withoutConfirm, updated)
                Transition(persisting, listOf(Effect.Persist(updated, reqId)))
            }
            ConfirmKind.OPEN_BROWSER_SEARCH -> {
                val q = req.targetId.orEmpty()
                Transition(withoutConfirm, listOf(Effect.OpenBrowserQuery(q)))
            }
            ConfirmKind.REMOVE_FROM_FOLDER -> {
                val raw = req.targetId ?: return Transition(withoutConfirm)
                val fid = raw.substringBefore('|')
                val itemId = ItemId(raw.substringAfter('|'))
                val updated = Reorder.removeFromFolder(withoutConfirm.activeLayout, fid, itemId)
                val folderStillExists = updated.currentProfile().folders.any { it.id == fid }
                val cleanStack = if (!folderStillExists && withoutConfirm.top.id == RouteId.S06b) {
                    withoutConfirm.stack.dropLast(1)
                } else withoutConfirm.stack
                val (persisting, reqId) = beginPersist(withoutConfirm.copy(stack = cleanStack, folderRemoveMode = false), updated)
                Transition(persisting, listOf(Effect.Persist(updated, reqId)))
            }
            ConfirmKind.ENABLE_ALWAYS_RECEIVER -> applyReceiverMode(withoutConfirm, ReceiverMode.ALWAYS)
            ConfirmKind.AMAZON_ROLLBACK_INFO -> Transition(withoutConfirm)
        }
    }

    private fun onCancelConfirm(s: UiState): Transition {
        if (s.top.id != RouteId.S25b) return Transition(s)
        val popped = s.stack.dropLast(1)
        return Transition(
            s.copy(
                stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped,
                confirmRequest = null
            )
        )
    }

    private fun onLongSelect(s: UiState): Transition {
        return when (s.top.id) {
            RouteId.S02 -> {
                if (FocusGraph.isCapsuleNode(s.top.focus.node) || s.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) {
                    return Transition(s)
                }
                val slot = FocusGraph.dockIndex(s.top.focus.node) ?: 0
                val itemId = s.activeLayout.currentProfile().pins.getOrNull(slot)
                val frame = Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "${itemId?.raw.orEmpty()}|$slot")
                Transition(s.copy(stack = s.stack + frame))
            }
            RouteId.S04 -> {
                if (s.pinAssignSlot != null || s.folderAssignId != null || s.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) {
                    return Transition(s)
                }
                val visibleItems = s.libraryGridItems(libraryItems(s))
                val idx = FocusGraph.cellIndex(s.top.focus.node) ?: return Transition(s)
                val item = visibleItems.getOrNull(idx) ?: return Transition(s)
                val frame = Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "${item.id.raw}|$idx")
                Transition(s.copy(stack = s.stack + frame))
            }
            RouteId.S06b -> {
                val folderId = s.top.argument ?: return Transition(s)
                val folder = s.activeLayout.currentProfile().folders.firstOrNull { it.id == folderId } ?: return Transition(s)
                val idx = FocusGraph.tileIndex(s.top.focus.node) ?: return Transition(s)
                val member = folder.items.getOrNull(idx) ?: return Transition(s)
                openConfirm(
                    s,
                    ConfirmRequest(
                        kind = ConfirmKind.REMOVE_FROM_FOLDER,
                        targetId = "$folderId|${member.raw}",
                        titleKey = "confirm_hide_title",
                        hintKey = "confirm_hide_hint",
                        applyKey = "action_continue"
                    )
                )
            }
            RouteId.S09 -> {
                if (s.s09Tab == ControlTab.PROFILES) {
                    val idx = FocusGraph.profileIndex(s.top.focus.node) ?: return Transition(s)
                    val profile = s.activeLayout.profiles.getOrNull(idx) ?: return Transition(s)
                    return Transition(
                        s.copy(
                            stack = s.stack + Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(0)), argument = profile.id)
                        )
                    )
                }
                val baseStack = s.stack.dropLast(1).ifEmpty { listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) }
                when (s.top.focus.node) {
                    FocusGraph.S09_WIFI -> Transition(
                        s.copy(
                            settingsDetailRow = 10,
                            s09Tab = ControlTab.CONTROLS,
                            stack = baseStack + Frame(RouteId.S11, FocusId(RouteId.S11, "value0"), firstRow = 5)
                        ),
                        listOf(Effect.RefreshNetworkStatus)
                    )
                    FocusGraph.S09_BLUETOOTH -> Transition(
                        s.copy(
                            settingsDetailRow = 11,
                            s09Tab = ControlTab.CONTROLS,
                            stack = baseStack + Frame(RouteId.S11, FocusId(RouteId.S11, "value0"), firstRow = 5)
                        )
                    )
                    FocusGraph.S09_RECEIVER -> Transition(
                        s.copy(
                            settingsDetailRow = 12,
                            s09Tab = ControlTab.CONTROLS,
                            stack = baseStack + Frame(RouteId.S11, FocusId(RouteId.S11, "value0"), firstRow = 5)
                        ),
                        listOf(Effect.RefreshReceiver)
                    )
                    FocusGraph.S09_SAVER -> Transition(
                        s.copy(
                            settingsDetailRow = 1,
                            s09Tab = ControlTab.CONTROLS,
                            stack = baseStack + Frame(RouteId.S11, FocusId(RouteId.S11, "value0"), firstRow = 0)
                        )
                    )
                    else -> Transition(s)
                }
            }
            RouteId.S10 -> {
                val idx = FocusGraph.profileIndex(s.top.focus.node) ?: return Transition(s)
                val profile = s.activeLayout.profiles.getOrNull(idx) ?: return Transition(s)
                Transition(
                    s.copy(
                        stack = s.stack + Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(0)), argument = profile.id)
                    )
                )
            }
            else -> Transition(s)
        }
    }

    private fun onMenu(s: UiState): Transition {
        return when (s.top.id) {
            RouteId.S09 -> closeControlCenter(s)
            RouteId.S02,
            RouteId.S04,
            RouteId.S06b,
            RouteId.S07,
            RouteId.S11,
            RouteId.S12,
            RouteId.S14 -> openControlCenter(s, ControlTab.CONTROLS)
            RouteId.S08 -> if (s.searchMode == SearchMode.SEARCH) {
                openControlCenter(s, ControlTab.CONTROLS)
            } else {
                Transition(s)
            }
            // Explicitly blocked: S01, S05/S05b/S05c, S06a (draft preserved), S08 non-search, S10, S13, S15-S17, S19, S25/S25b
            else -> Transition(s)
        }
    }

    private fun onBack(s: UiState): Transition {
        return when (s.top.id) {
            RouteId.S01 -> {
                if (s.setupSaveFailed) {
                    val next = s.copy(setupSaveFailed = false, error = null)
                    return Transition(replaceTop(next, next.top.copy(focus = FocusId(RouteId.S01, "row1"))))
                }
                if (s.setupStep > 0) {
                    val prevStep = s.setupStep - 1
                    val next = s.copy(setupStep = prevStep, setupSaveFailed = false)
                    val node = if (prevStep == 0) {
                        if (s.setupSelectedLocale == "de") "row1" else "row0"
                    } else "row1"
                    Transition(replaceTop(next, next.top.copy(focus = FocusId(RouteId.S01, node))))
                } else {
                    Transition(s, listOf(Effect.FinishActivity))
                }
            }
            RouteId.S02 -> {
                if (FocusGraph.isCapsuleNode(s.top.focus.node)) {
                    restoreDockFromCapsule(s)
                } else if (s.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) {
                    val col = s.top.preferredCol.coerceIn(0, Profile.PIN_COUNT - 1)
                    val item = s.activeLayout.currentProfile().pins.getOrNull(col)
                    Transition(
                        replaceTop(
                            s.copy(tileEditMode = false),
                            s.top.copy(focus = FocusId(RouteId.S02, FocusGraph.dockNode(col), item), preferredCol = col)
                        )
                    )
                } else if (s.tileEditMode) {
                    Transition(s.copy(tileEditMode = false))
                } else {
                    // In manual build on root, FinishActivity; Home routing mode would absorb Back
                    Transition(s, listOf(Effect.FinishActivity))
                }
            }
            RouteId.S04 -> {
                if (s.tileEditMode && s.pinAssignSlot == null && s.folderAssignId == null) {
                    if (s.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) {
                        val libItems = s.libraryGridItems(libraryItems(s))
                        if (libItems.isNotEmpty()) {
                            val savedIdx = (s.top.argument?.removePrefix("editcell:")?.toIntOrNull() ?: 0)
                                .coerceIn(0, libItems.lastIndex)
                            val cols = s.libraryColumns()
                            return Transition(
                                replaceTop(
                                    s.copy(tileEditMode = false),
                                    s.top.copy(
                                        focus = FocusId(RouteId.S04, FocusGraph.cellNode(savedIdx), libItems[savedIdx].id),
                                        firstRow = GridMath.libraryFirstRowForFocus(savedIdx, libItems.size, cols),
                                        preferredCol = savedIdx % cols,
                                        argument = null
                                    )
                                )
                            )
                        }
                    }
                    Transition(s.copy(tileEditMode = false))
                } else {
                    val popped = s.stack.dropLast(1)
                    val targetStack = if (popped.isEmpty()) {
                        listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")))
                    } else popped
                    Transition(s.copy(stack = targetStack, pinAssignSlot = null, folderAssignId = null))
                }
            }
            RouteId.S09 -> {
                val arg = s.top.argument
                if (s.s09Tab == ControlTab.PROFILES && arg?.startsWith("sub:") == true) {
                    val returnNode = arg.removePrefix("sub:").ifBlank { FocusGraph.S09_PROFILES }
                    Transition(
                        replaceTop(
                            s.copy(s09Tab = ControlTab.CONTROLS),
                            s.top.copy(
                                focus = FocusId(RouteId.S09, returnNode),
                                argument = "root:controls"
                            )
                        )
                    )
                } else {
                    closeControlCenter(s)
                }
            }
            RouteId.S06a -> {
                // Cancel reorder draft without saving
                val popped = s.stack.dropLast(1)
                Transition(
                    s.copy(
                        stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped,
                        draftLayout = null,
                        reorderSlotIndex = null,
                        reorderOrigin = null,
                        reorderItemId = null,
                        reorderUnifiedView = false
                    )
                )
            }
            RouteId.S08 -> {
                val nextStack = s.stack.dropLast(1)
                Transition(
                    s.copy(
                        stack = if (nextStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else nextStack,
                        searchQuery = "",
                        searchMode = SearchMode.SEARCH,
                        searchTargetFolderId = null,
                        searchTargetItemId = null
                    )
                )
            }
            RouteId.S06b -> {
                if (s.folderRemoveMode) {
                    Transition(s.copy(folderRemoveMode = false))
                } else {
                    val popped = s.stack.dropLast(1)
                    val targetStack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped
                    Transition(s.copy(stack = targetStack, folderRemoveMode = false))
                }
            }
            RouteId.S10b -> {
                val popped = s.stack.dropLast(1)
                val targetStack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped
                Transition(
                    s.copy(
                        stack = targetStack,
                        pendingProfileName = null,
                        pendingProfileId = null
                    )
                )
            }
            RouteId.S11 -> {
                if (s.top.focus.node.startsWith("value")) {
                    val row = s.settingsDetailRow.coerceIn(0, S11_ROW_COUNT - 1)
                    val maxFirst = (S11_ROW_COUNT - S11_VISIBLE_ROWS).coerceAtLeast(0)
                    val curFirst = s.top.firstRow.coerceIn(0, maxFirst)
                    val nextFirst = when {
                        row < curFirst -> row
                        row >= curFirst + S11_VISIBLE_ROWS -> row - S11_VISIBLE_ROWS + 1
                        else -> curFirst
                    }
                    Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S11, FocusGraph.rowNode(row)), firstRow = nextFirst)))
                } else {
                    val popped = s.stack.dropLast(1)
                    val targetStack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped
                    Transition(s.copy(stack = targetStack))
                }
            }
            RouteId.S14 -> {
                if (s.s14ModePickerOpen) {
                    Transition(replaceTop(s.copy(s14ModePickerOpen = false), s.top.copy(focus = FocusId(RouteId.S14, "row0"))))
                } else {
                    val popped = s.stack.dropLast(1)
                    val targetStack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped
                    Transition(s.copy(stack = targetStack))
                }
            }
            RouteId.S15 -> cancelPairingSession(s, s.receiverStatus.sessionId ?: s.top.argument)
            RouteId.S16 -> stopCurrentSession(s)
            RouteId.S19 -> onWake(s)
            RouteId.S25b -> onCancelConfirm(s)
            RouteId.S25 -> {
                if (s.safeMode && s.stack.size <= 1) {
                    Transition(s, listOf(Effect.FinishActivity))
                } else {
                    val popped = s.stack.dropLast(1)
                    Transition(s.copy(stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped))
                }
            }
            else -> {
                val popped = s.stack.dropLast(1)
                val targetStack = if (popped.isEmpty()) {
                    listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")))
                } else popped
                Transition(s.copy(stack = targetStack, pinAssignSlot = null, folderAssignId = null))
            }
        }
    }

    private fun onCommitDraft(s: UiState): Transition {
        val candidate = s.draftLayout ?: return onBack(s)
        if (s.saveInFlightRequestId != null) return Transition(s)
        return when (val v = LayoutValidator.validate(candidate)) {
            is LayoutValidationResult.Valid -> {
                val (persisting, reqId) = beginPersist(s, v.layout)
                Transition(persisting, listOf(Effect.Persist(v.layout, reqId)))
            }
            is LayoutValidationResult.FutureSchema -> {
                Transition(
                    s.copy(error = Failure.BadLayout("future_schema", isFutureSchema = true)),
                    listOf(Effect.ShowToast("error_future_schema"))
                )
            }
            is LayoutValidationResult.Invalid -> {
                Transition(
                    s.copy(error = Failure.BadLayout(v.reason)),
                    listOf(Effect.ShowToast("error_bad_layout"))
                )
            }
        }
    }

    private fun onSaved(s: UiState, requestId: Long, committed: Layout): Transition {
        // Strictly ignore stale save confirmations so older responses never overwrite newer state
        if (requestId < s.latestPersistRequestId) return Transition(s)
        if (s.saveInFlightRequestId != null && s.saveInFlightRequestId != requestId) {
            return Transition(s)
        }
        val base = s.copy(
            layout = committed,
            draftLayout = null,
            saveInFlightRequestId = null,
            setupSaveFailed = false,
            error = null
        )
        return when (base.top.id) {
            RouteId.S01 -> {
                val profile = committed.currentProfile()
                val homeFocus = FocusGraph.recoverDockFocus(
                    pins = profile.pins,
                    lastFocus = profile.lastFocus,
                    availableIds = availableItemIdsOrNull(base)
                )
                val nextRev = base.heroRevision + 1
                Transition(
                    base.copy(
                        stack = listOf(Frame(RouteId.S02, homeFocus)),
                        setupStep = 0,
                        heroRevision = nextRev
                    ),
                    listOf(
                        Effect.ApplyLocale(committed.locale),
                        Effect.ScheduleHero(homeFocus.item, nextRev)
                    )
                )
            }
            RouteId.S06a -> {
                val dockSlot = FocusGraph.dockIndex(base.top.focus.node)
                if (dockSlot != null) {
                    val slot = dockSlot.coerceIn(0, Profile.PIN_COUNT - 1)
                    val node = FocusGraph.dockNode(slot)
                    val item = committed.currentProfile().pins.getOrNull(slot)
                    val homeFrame = Frame(RouteId.S02, FocusId(RouteId.S02, node, item), preferredCol = slot)
                    val withoutS06AndS04 = base.stack.dropLast(1).dropLastWhile { it.id == RouteId.S04 }
                    val nextStack = if (withoutS06AndS04.isNotEmpty() && withoutS06AndS04.last().id == RouteId.S02) {
                        withoutS06AndS04.dropLast(1) + homeFrame
                    } else {
                        listOf(homeFrame)
                    }
                    Transition(
                        base.copy(
                            stack = nextStack,
                            reorderSlotIndex = null,
                            reorderOrigin = null,
                            reorderItemId = null,
                            reorderUnifiedView = false
                        )
                    )
                } else {
                    val normalItems = base.copy(
                        stack = listOf(Frame(RouteId.S04, FocusId(RouteId.S04, "cell0"))),
                        reorderOrigin = null,
                        reorderItemId = null,
                        reorderUnifiedView = false
                    ).libraryGridItems(libraryItems(base))
                    val targetId = base.reorderItemId ?: base.top.focus.item
                    val idx = targetId?.let { id -> normalItems.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
                        ?: (base.reorderSlotIndex ?: 0).coerceIn(0, (normalItems.size - 1).coerceAtLeast(0))
                    val cols = base.libraryColumns()
                    val selectedId = normalItems.getOrNull(idx)?.id
                    val node = FocusGraph.cellNode(idx)
                    val firstRow = GridMath.libraryFirstRowForFocus(idx, normalItems.size, cols)
                    val libFrame = Frame(RouteId.S04, FocusId(RouteId.S04, node, selectedId), firstRow, idx % cols)
                    val below = base.stack.dropLast(1)
                    val nextStack = when {
                        below.isNotEmpty() && below.last().id == RouteId.S04 -> below.dropLast(1) + libFrame
                        below.isNotEmpty() && below.last().id == RouteId.S02 -> below + libFrame
                        else -> listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", committed.currentProfile().pins.firstOrNull())), libFrame)
                    }
                    Transition(
                        base.copy(
                            stack = nextStack,
                            reorderSlotIndex = null,
                            reorderOrigin = null,
                            reorderItemId = null,
                            reorderUnifiedView = false
                        )
                    )
                }
            }
            else -> Transition(base)
        }
    }

    private fun onSaveFailed(s: UiState, requestId: Long, failure: Failure): Transition {
        if (requestId < s.latestPersistRequestId) return Transition(s)
        if (s.saveInFlightRequestId != null && s.saveInFlightRequestId != requestId) {
            return Transition(s)
        }
        // Keep committed layout untouched and preserve draftLayout for Retry / Continue without saving (SPEC §2 & S01)
        val isSetup = s.top.id == RouteId.S01
        val nextBase = s.copy(
            saveInFlightRequestId = null,
            setupSaveFailed = if (isSetup) true else s.setupSaveFailed,
            error = failure,
            toast = ToastMessage(failure.userMessageKey, id = s.nextRequestId),
            nextRequestId = s.nextRequestId + 1
        )
        val next = if (isSetup) {
            replaceTop(nextBase, nextBase.top.copy(focus = FocusId(RouteId.S01, "row0")))
        } else nextBase
        return Transition(next, listOf(Effect.ShowToast(failure.userMessageKey)))
    }

    private fun onLaunchStarted(s: UiState, requestId: Long): Transition {
        if (s.pending != requestId) return Transition(s)
        val launchedId = s.pendingLaunchItemId
        val returnedStack = if (s.pendingOrigin?.route == RouteId.S07 && s.top.id == RouteId.S07) {
            s.stack.dropLast(1).ifEmpty { listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) }
        } else s.stack
        val base = s.copy(stack = returnedStack, awaitingResumeAfterLaunch = true, pendingLaunchItemId = null)
        if (launchedId != null && (launchedId.isApp || launchedId == ItemId.LOCAL_YT_MUSIC)) {
            val updatedLayout = base.activeLayout.updateCurrentProfile { p ->
                val nextRecents = (listOf(launchedId) + p.recent.filterNot { it == launchedId }).take(Profile.MAX_RECENTS)
                p.copy(recent = nextRecents, lastFocus = launchedId)
            }
            return if (base.draftLayout == null && base.saveInFlightRequestId == null) {
                val (persisting, persistReqId) = beginPersist(base, updatedLayout)
                Transition(persisting.copy(layout = updatedLayout), listOf(Effect.Persist(updatedLayout, persistReqId)))
            } else {
                Transition(base.copy(layout = updatedLayout))
            }
        }
        return Transition(base)
    }

    private fun onLaunchFailed(s: UiState, requestId: Long, failure: Failure): Transition {
        if (s.pending != requestId && !(requestId == -1L && s.pending == null)) return Transition(s)
        val origin = s.pendingOrigin
        val nextId = s.nextRequestId
        val cleared = s.copy(
            pending = null,
            pendingOrigin = null,
            pendingLaunchItemId = null,
            awaitingResumeAfterLaunch = false,
            error = failure,
            toast = ToastMessage(failure.userMessageKey, id = nextId),
            nextRequestId = nextId + 1
        )
        val next = if (origin != null && cleared.top.id == origin.route && cleared.top.focus != origin) {
            replaceTop(cleared, cleared.top.copy(focus = origin))
        } else {
            cleared
        }
        // Refresh catalog when app missing or disabled (T17, T18)
        val effects = listOf(
            Effect.ShowToast(failure.userMessageKey),
            Effect.QueryApps(s.activeLayout.locale)
        )
        return Transition(next, effects)
    }

    private fun onLaunchTimeout(s: UiState, requestId: Long): Transition {
        if (s.pending != requestId) return Transition(s)
        val nextId = s.nextRequestId
        return Transition(
            s.copy(
                pending = null,
                pendingOrigin = null,
                pendingLaunchItemId = null,
                awaitingResumeAfterLaunch = false,
                toast = ToastMessage("error_launch_timeout", id = nextId),
                nextRequestId = nextId + 1
            ),
            listOf(Effect.ShowToast("error_launch_timeout"))
        )
    }

    private fun onHeroReady(s: UiState, revision: Long, key: String): Transition {
        // Stale hero responses and late arrivals after leaving S02/S03 are strictly dropped (SPEC §2, T20, M6.11a)
        if (revision != s.heroRevision) return Transition(s)
        if (s.top.id != RouteId.S02 && s.top.id != RouteId.S03) return Transition(s)
        if (s.top.id != RouteId.S02) {
            return Transition(s.copy(heroKey = key, heroSettling = false))
        }

        val profileId = s.activeLayout.activeProfile
        val locale = s.activeLayout.locale
        val itemId = ItemId(key)
        val provider = CoverProviderKind.forAppKey(key)
        val prevRot = s.coverRotation
        val cameFromOtherSettledTile = prevRot.lastSettledProfileId == profileId &&
            prevRot.lastSettledItemId != null &&
            prevRot.lastSettledItemId != itemId

        var nextCursors = prevRot.cursors
        var nextStepDue = false
        if (provider != null) {
            val cursorKey = CoverCursorKey(profileId, provider)
            val currentCursor = prevRot.cursors[cursorKey]
            val pool = prevRot.pools[cursorKey]?.takeIf {
                it.locale == locale && it.cacheEpoch == prevRot.activeCacheEpoch
            }
            val readyIndices = pool?.entries?.indices?.filter { pool.entries[it].ready }.orEmpty()
            if (cameFromOtherSettledTile && currentCursor?.selectedId != null) {
                if (pool != null && readyIndices.size >= 2) {
                    val curIdx = pool.entries.indexOfFirst { it.id == currentCursor.selectedId }
                        .takeIf { it >= 0 }
                        ?: currentCursor.lastIndex.coerceIn(0, pool.entries.lastIndex)
                    val nextIdx = nextReadyIndexCyclic(pool.entries.size, curIdx, readyIndices)
                    nextCursors = prevRot.cursors + (cursorKey to CoverCursor(pool.entries[nextIdx].id, nextIdx))
                } else if (pool == null || pool.entries.size >= 2) {
                    nextStepDue = true
                    if (pool != null && readyIndices.size == 1) {
                        val onlyIdx = readyIndices.first()
                        if (pool.entries.none { it.id == currentCursor.selectedId && it.ready }) {
                            nextCursors = prevRot.cursors + (cursorKey to CoverCursor(pool.entries[onlyIdx].id, onlyIdx))
                        }
                    }
                }
            } else if (currentCursor?.selectedId == null && pool != null && readyIndices.isNotEmpty()) {
                val firstIdx = readyIndices.first()
                nextCursors = prevRot.cursors + (cursorKey to CoverCursor(pool.entries[firstIdx].id, firstIdx))
            }
        }

        val nextRot = prevRot.copy(
            cursors = nextCursors,
            lastSettledProfileId = profileId,
            lastSettledItemId = itemId,
            activeProfileId = profileId,
            activeItemId = itemId,
            activeProvider = provider,
            activeLocale = locale,
            shownEntryId = null,
            shownContentVersion = null,
            shownAtMs = null,
            stepDue = nextStepDue,
            pausedOnSameTile = false,
            generation = prevRot.generation + 1L,
            timerArmedGeneration = 0L,
            timerArmedEntryId = null,
            timerArmedDueAtMs = null
        )
        return Transition(s.copy(heroKey = key, heroSettling = false, coverRotation = nextRot))
    }

    private fun onIdleTick(s: UiState, elapsedMs: Long): Transition {
        val thresholdMs = s.activeLayout.appearance.idleSeconds * 1000L
        if (thresholdMs <= 0L) return Transition(s.copy(lastElapsedMs = elapsedMs))
        val updated = s.copy(lastElapsedMs = elapsedMs)
        return if (elapsedMs >= thresholdMs) onIdleTimeout(updated) else Transition(updated)
    }

    private fun onIdleTimeout(s: UiState): Transition {
        if (!isIdleEligible(s)) return Transition(s)
        val saverFrame = Frame(RouteId.S19, FocusId(RouteId.S19, "wake"))
        return Transition(
            s.copy(stack = s.stack + saverFrame),
            listOf(Effect.StartWallpaperCycle(WALLPAPER_CYCLE_MS))
        )
    }

    private fun onWake(s: UiState): Transition {
        if (s.top.id != RouteId.S19) return Transition(s)
        val restoredStack = s.stack.dropLast(1)
        val next = s.copy(
            stack = if (restoredStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else restoredStack
        )
        return Transition(next, listOf(Effect.CancelWork))
    }

    private fun onWallpaperCycle(s: UiState): Transition {
        val count = Layout.BUILTIN_WALLPAPERS.size
        val next = s.copy(activeWallpaperIndex = (s.activeWallpaperIndex + 1) % count)
        val effects = if (next.top.id == RouteId.S19) listOf(Effect.StartWallpaperCycle(WALLPAPER_CYCLE_MS)) else emptyList()
        return Transition(next, effects)
    }

    private fun onVisibility(s: UiState, visible: Boolean): Transition {
        val next = s.copy(
            isVisible = visible,
            receiverAwaitingVisibleReturn = if (visible) false else s.receiverAwaitingVisibleReturn,
            receiverReturnGraceRequestId = if (visible) null else s.receiverReturnGraceRequestId
        )
        val effects = mutableListOf<Effect>()
        if (!visible) {
            effects.add(Effect.CancelWork)
        } else {
            effects.add(Effect.QueryApps(s.activeLayout.locale))
        }
        val reconciled = reconcileReceiver(next, effects)
        return Transition(reconciled, effects)
    }

    private fun onSessionReturnGraceTimeout(s: UiState, requestId: Long): Transition {
        if (!s.receiverAwaitingVisibleReturn || s.receiverReturnGraceRequestId != requestId) {
            return Transition(s)
        }
        val cleared = s.copy(
            receiverAwaitingVisibleReturn = false,
            receiverReturnGraceRequestId = null
        )
        val effects = mutableListOf<Effect>()
        val reconciled = reconcileReceiver(cleared, effects)
        return Transition(reconciled, effects)
    }

    private fun reconcileReceiver(s: UiState, effects: MutableList<Effect>): UiState {
        if (!s.capabilities.receiverIpcAvailable || !s.stateLoaded) return s

        val sessionActive = s.receiverStatus.state in RECEIVER_SESSION_STATES
        val targetMode = when (s.desiredReceiverMode) {
            ReceiverMode.OFF -> ReceiverMode.OFF
            ReceiverMode.VISIBLE -> when {
                s.isVisible -> ReceiverMode.VISIBLE
                sessionActive -> ReceiverMode.VISIBLE // Preserve active session while Launcher hides
                s.receiverAwaitingVisibleReturn -> ReceiverMode.VISIBLE // Avoid teardown on session->launcher bounce
                else -> ReceiverMode.OFF
            }
            ReceiverMode.ALWAYS -> ReceiverMode.ALWAYS
        }

        if (targetMode != ReceiverMode.OFF) {
            if (s.receiverStopRequestedByUser) return s
            if (s.receiverStatus.state == ReceiverConnectionState.MISSING) return s
            if (s.receiverCapabilitiesFetched && !s.receiverStatus.installed) return s
            if (s.receiverStatus.state == ReceiverConnectionState.ERROR) return s

            if (s.receiverStatus.state == ReceiverConnectionState.UNKNOWN) {
                if (effects.none { it is Effect.RefreshReceiver }) {
                    effects.add(Effect.RefreshReceiver)
                }
                return s
            }
            if (s.receiverStatus.state == ReceiverConnectionState.OFF) {
                if (!s.receiverStatus.installed) return s
                if (!s.receiverCapabilitiesFetched) {
                    // Only wait for RefreshReceiver when no start command is already in flight
                    if (s.receiverCommandInFlight == null && effects.none { it is Effect.RefreshReceiver }) {
                        effects.add(Effect.RefreshReceiver)
                    }
                    return s
                }
                if (targetMode !in s.receiverStatus.supportedModes) {
                    val reqId = s.nextRequestId
                    val offLayout = s.activeLayout.copy(
                        features = s.activeLayout.features.copy(receiver = false, receiverMode = "off")
                    )
                    val (persisting, persistReqId) = beginPersist(
                        s.copy(
                            desiredReceiverMode = ReceiverMode.OFF,
                            receiverCommandInFlight = null,
                            receiverCommandRequestId = null,
                            receiverPausedForHiddenVisible = false,
                            toast = ToastMessage("receiver_always_unavailable", id = reqId),
                            nextRequestId = reqId + 1
                        ),
                        offLayout
                    )
                    effects.add(Effect.Persist(offLayout, persistReqId))
                    effects.add(Effect.ShowToast("receiver_always_unavailable", 4000L))
                    effects.add(Effect.CancelReceiverTimers)
                    if (effects.none { it is Effect.DisconnectReceiver }) {
                        effects.add(Effect.DisconnectReceiver)
                    }
                    return persisting
                }
                if (s.receiverCommandInFlight != targetMode) {
                    val reqId = s.nextRequestId
                    effects.add(Effect.CancelReceiverTimers)
                    effects.add(Effect.SetReceiverMode(targetMode, reqId))
                    effects.add(Effect.ScheduleStartTimeout(START_TIMEOUT_MS, reqId))
                    return s.copy(
                        nextRequestId = reqId + 1,
                        receiverCommandInFlight = targetMode,
                        receiverCommandRequestId = reqId,
                        receiverPausedForHiddenVisible = false,
                        receiverStatus = s.receiverStatus.copy(
                            state = ReceiverConnectionState.STARTING,
                            mode = targetMode,
                            registered = false,
                            lastErrorCode = null,
                            errorStage = null
                        )
                    )
                }
            }
            // STOPPING can originate from the notification. Wait for the final
            // snapshot to distinguish a user stop from a temporary VISIBLE pause.
            return s
        }

        // targetMode == OFF
        val shouldStopActive = s.receiverStatus.state in setOf(
            ReceiverConnectionState.STARTING,
            ReceiverConnectionState.ADVERTISED
        ) || (s.desiredReceiverMode == ReceiverMode.OFF && sessionActive)
        if (shouldStopActive) {
            if (s.receiverCommandInFlight != ReceiverMode.OFF) {
                val reqId = s.nextRequestId
                effects.add(Effect.CancelReceiverTimers)
                effects.add(Effect.SetReceiverMode(ReceiverMode.OFF, reqId))
                effects.add(Effect.ScheduleStartTimeout(START_TIMEOUT_MS, reqId))
                return s.copy(
                    nextRequestId = reqId + 1,
                    receiverPausedForHiddenVisible = s.desiredReceiverMode == ReceiverMode.VISIBLE && !s.isVisible,
                    receiverCommandInFlight = ReceiverMode.OFF,
                    receiverCommandRequestId = reqId,
                    receiverStatus = s.receiverStatus.copy(
                        state = ReceiverConnectionState.STOPPING,
                        registered = false
                    )
                )
            }
            return s
        }
        if (s.receiverStatus.state == ReceiverConnectionState.OFF &&
            s.receiverCommandInFlight == null &&
            s.receiverCapabilitiesFetched
        ) {
            if (effects.none { it is Effect.CancelReceiverTimers }) {
                effects.add(Effect.CancelReceiverTimers)
            }
            if (effects.none { it is Effect.DisconnectReceiver }) {
                effects.add(Effect.DisconnectReceiver)
            }
        }
        return s
    }

    private fun applyReceiverMode(s: UiState, mode: ReceiverMode): Transition {
        val modeStr = when (mode) {
            ReceiverMode.OFF -> "off"
            ReceiverMode.VISIBLE -> "visible"
            ReceiverMode.ALWAYS -> "always"
        }
        val updated = s.activeLayout.copy(
            features = s.activeLayout.features.copy(
                receiver = mode != ReceiverMode.OFF,
                receiverMode = modeStr
            )
        )
        val (persisting, persistReqId) = beginPersist(s, updated)
        val cmdReqId = persisting.nextRequestId
        val effects = mutableListOf<Effect>(Effect.Persist(updated, persistReqId))
        val mayBeActive = s.receiverStatus.state in setOf(
            ReceiverConnectionState.STARTING,
            ReceiverConnectionState.ADVERTISED,
            ReceiverConnectionState.PAIRING,
            ReceiverConnectionState.CONNECTING,
            ReceiverConnectionState.STREAMING,
            ReceiverConnectionState.STOPPING
        ) || s.receiverCommandInFlight != null ||
            (s.receiverStatus.state == ReceiverConnectionState.ERROR && s.receiverStatus.errorStage == "stop")
        val nextSnap: ReceiverSnapshot
        val cmdInFlight: ReceiverMode?
        val cmdId: Long?

        if (mode == ReceiverMode.OFF) {
            effects.add(Effect.CancelReceiverTimers)
            if (persisting.capabilities.receiverIpcAvailable && mayBeActive) {
                effects.add(Effect.SetReceiverMode(ReceiverMode.OFF, cmdReqId))
                effects.add(Effect.ScheduleStartTimeout(START_TIMEOUT_MS, cmdReqId))
                nextSnap = persisting.receiverStatus.copy(
                    state = ReceiverConnectionState.STOPPING,
                    mode = ReceiverMode.OFF,
                    registered = false,
                    sessionId = null,
                    pinDisplay = null,
                    senderName = null,
                    mediaType = ReceiverMediaType.NONE,
                    lastErrorCode = null,
                    errorStage = null
                )
                cmdInFlight = ReceiverMode.OFF
                cmdId = cmdReqId
            } else {
                val keepMissing = persisting.receiverStatus.state == ReceiverConnectionState.MISSING
                nextSnap = persisting.receiverStatus.copy(
                    state = if (keepMissing) ReceiverConnectionState.MISSING else ReceiverConnectionState.OFF,
                    mode = ReceiverMode.OFF,
                    registered = false,
                    sessionId = null,
                    pinDisplay = null,
                    senderName = null,
                    mediaType = ReceiverMediaType.NONE,
                    lastErrorCode = null,
                    errorStage = null,
                    retryCount = 0
                )
                cmdInFlight = null
                cmdId = null
            }
        } else {
            if (persisting.capabilities.receiverIpcAvailable) {
                effects.add(Effect.CancelReceiverTimers)
                effects.add(Effect.SetReceiverMode(mode, cmdReqId))
                effects.add(Effect.ScheduleStartTimeout(START_TIMEOUT_MS, cmdReqId))
                nextSnap = persisting.receiverStatus.copy(
                    state = ReceiverConnectionState.STARTING,
                    mode = mode,
                    registered = false,
                    lastErrorCode = null,
                    errorStage = null,
                    retryCount = 0
                )
                cmdInFlight = mode
                cmdId = cmdReqId
            } else {
                nextSnap = persisting.receiverStatus.copy(mode = mode, registered = false)
                cmdInFlight = null
                cmdId = null
            }
        }
        val baseStack = if (mode == ReceiverMode.OFF) {
            persisting.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
        } else persisting.stack
        val finalStack = if (baseStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else baseStack
        val fixedStack = finalStack.mapIndexed { i, f ->
            if (i == finalStack.lastIndex && f.id == RouteId.S14) f.copy(focus = FocusId(RouteId.S14, "row0")) else f
        }
        val cancelled = if (mode == ReceiverMode.OFF && persisting.receiverStatus.sessionId != null) {
            recordCancelled(
                persisting.cancelledSessionIds,
                sessionCancelKey(persisting.receiverStatus.instanceId, persisting.receiverStatus.sessionId!!)
            )
        } else persisting.cancelledSessionIds
        return Transition(
            persisting.copy(
                stack = fixedStack,
                desiredReceiverMode = mode,
                receiverStatus = nextSnap,
                cancelledSessionIds = cancelled,
                nextRequestId = cmdReqId + 1,
                receiverIpcRebindAttempted = false,
                receiverCommandInFlight = cmdInFlight,
                receiverCommandRequestId = cmdId,
                receiverPausedForHiddenVisible = false,
                receiverStopRequestedByUser = false,
                receiverAwaitingVisibleReturn = false,
                receiverReturnGraceRequestId = null
            ),
            effects
        )
    }

    private fun onReceiverChanged(s: UiState, rawSnapshot: ReceiverSnapshot): Transition {
        val current = s.receiverStatus
        val isLocalEnvelope = rawSnapshot.instanceId.isEmpty() && rawSnapshot.sequence == 0L

        // 1. Local MISSING probe handled separately from remote service sequence/epoch (M4.5 / M4.6)
        if (rawSnapshot.state == ReceiverConnectionState.MISSING && !rawSnapshot.installed) {
            val allowMissing = current.state == ReceiverConnectionState.UNKNOWN ||
                current.sequence == 0L ||
                rawSnapshot.instanceId.isEmpty() ||
                rawSnapshot.sequence > current.sequence
            if (!allowMissing) return Transition(s)
            val retired = if (current.instanceId.isNotEmpty()) {
                recordRetiredEpoch(s.retiredReceiverEpochs, current.instanceId)
            } else s.retiredReceiverEpochs
            val baseStack = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
            val nextStack = if (baseStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else baseStack
            return Transition(
                s.copy(
                    stack = nextStack,
                    receiverStatus = rawSnapshot.copy(
                        installed = false,
                        registered = false,
                        sessionId = null,
                        pinDisplay = null,
                        senderName = null,
                        mediaType = ReceiverMediaType.NONE,
                        isInitialSnapshot = false,
                        localStopConfirmed = false
                    ),
                    retiredReceiverEpochs = retired,
                    receiverCommandInFlight = null,
                    receiverCommandRequestId = null,
                    receiverCapabilitiesFetched = false,
                    receiverAwaitingVisibleReturn = false,
                    receiverReturnGraceRequestId = null
                ),
                listOf(Effect.CancelReceiverTimers, Effect.DisconnectReceiver)
            )
        }

        // 2. Local stop confirmation (when no remote service was active/bound)
        if (rawSnapshot.localStopConfirmed && rawSnapshot.state == ReceiverConnectionState.OFF) {
            if (current.state == ReceiverConnectionState.STOPPING && s.receiverCommandInFlight == ReceiverMode.OFF) {
                val baseStack = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
                val safeStack = if (baseStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else baseStack
                return Transition(
                    s.copy(
                        stack = safeStack,
                        receiverStatus = rawSnapshot.copy(
                            state = ReceiverConnectionState.OFF,
                            mode = ReceiverMode.OFF,
                            registered = false,
                            sessionId = null,
                            pinDisplay = null,
                            senderName = null,
                            mediaType = ReceiverMediaType.NONE,
                            lastErrorCode = null,
                            errorStage = null,
                            isInitialSnapshot = false,
                            localStopConfirmed = false
                        ),
                        receiverCommandInFlight = null,
                        receiverCommandRequestId = null,
                        receiverCapabilitiesFetched = false,
                        receiverAwaitingVisibleReturn = false,
                        receiverReturnGraceRequestId = null
                    ),
                    listOf(Effect.CancelReceiverTimers, Effect.DisconnectReceiver)
                )
            }
            return Transition(s)
        }

        // 3. Local UNAUTHORIZED_SIGNATURE probe (never overwrites an active remote session)
        if (isLocalEnvelope &&
            rawSnapshot.state == ReceiverConnectionState.ERROR &&
            rawSnapshot.lastErrorCode == ReceiverErrorCode.UNAUTHORIZED_SIGNATURE
        ) {
            val liveRemote = current.state in setOf(
                ReceiverConnectionState.ADVERTISED,
                ReceiverConnectionState.PAIRING,
                ReceiverConnectionState.CONNECTING,
                ReceiverConnectionState.STREAMING
            ) || (current.instanceId.isNotEmpty() && current.state in setOf(
                ReceiverConnectionState.STARTING,
                ReceiverConnectionState.STOPPING
            ))
            if (liveRemote) return Transition(s)
            return Transition(
                s.copy(
                    receiverStatus = rawSnapshot.copy(
                        registered = false,
                        sessionId = null,
                        pinDisplay = null,
                        senderName = null,
                        mediaType = ReceiverMediaType.NONE,
                        isInitialSnapshot = false,
                        localStopConfirmed = false
                    ),
                    receiverCommandInFlight = null,
                    receiverCommandRequestId = null,
                    receiverCapabilitiesFetched = false,
                    receiverAwaitingVisibleReturn = false,
                    receiverReturnGraceRequestId = null
                ),
                listOf(Effect.CancelReceiverTimers)
            )
        }

        // 4. Local passive OFF(installed=true) re-detection (never overwrites live remote state or fakes stop confirm)
        if (isLocalEnvelope && rawSnapshot.state == ReceiverConnectionState.OFF && rawSnapshot.installed) {
            val allowRedetect = current.state in setOf(ReceiverConnectionState.UNKNOWN, ReceiverConnectionState.MISSING) ||
                (current.state == ReceiverConnectionState.ERROR &&
                    current.lastErrorCode in setOf(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, ReceiverErrorCode.NOT_FOUND))
            if (!allowRedetect) {
                return Transition(s)
            }
            val effects = mutableListOf<Effect>()
            val updated = s.copy(
                receiverStatus = rawSnapshot.copy(
                    mode = ReceiverMode.OFF,
                    registered = false,
                    sessionId = null,
                    pinDisplay = null,
                    senderName = null,
                    mediaType = ReceiverMediaType.NONE,
                    lastErrorCode = null,
                    errorStage = null,
                    isInitialSnapshot = false,
                    localStopConfirmed = false
                ),
                receiverCapabilitiesFetched = false
            )
            val reconciled = reconcileReceiver(updated, effects)
            return Transition(reconciled, effects)
        }

        // Retired epoch can never be re-accepted even with a higher sequence (M4.5)
        if (rawSnapshot.instanceId.isNotEmpty() && rawSnapshot.instanceId in s.retiredReceiverEpochs) {
            return Transition(s)
        }

        val sameEpoch = rawSnapshot.instanceId == current.instanceId

        // Strict monotonic sequence within the same service instance (preserves R5: zero after positive rejected)
        if (sameEpoch && rawSnapshot.sequence <= current.sequence) {
            return Transition(s)
        }
        // New epoch accepted only when confirmed (not UNKNOWN); initial seq=0 allowed for new epoch
        if (!sameEpoch && rawSnapshot.instanceId.isNotEmpty() && rawSnapshot.state == ReceiverConnectionState.UNKNOWN) {
            return Transition(s)
        }

        val retiredEpochs = if (!sameEpoch && current.instanceId.isNotEmpty() && rawSnapshot.instanceId.isNotEmpty()) {
            recordRetiredEpoch(s.retiredReceiverEpochs, current.instanceId)
        } else s.retiredReceiverEpochs

        // Initial pre-command snapshot of a connecting/old binding must NOT confirm an in-flight STOP
        if (current.state == ReceiverConnectionState.STOPPING &&
            s.receiverCommandInFlight == ReceiverMode.OFF &&
            rawSnapshot.isInitialSnapshot &&
            rawSnapshot.state == ReceiverConnectionState.OFF
        ) {
            return Transition(
                s.copy(
                    receiverStatus = current.copy(
                        instanceId = rawSnapshot.instanceId,
                        sequence = rawSnapshot.sequence,
                        supportedModes = rawSnapshot.supportedModes
                    ),
                    retiredReceiverEpochs = retiredEpochs,
                    receiverCapabilitiesFetched = rawSnapshot.instanceId.isNotEmpty(),
                    receiverLastActiveEpoch = rawSnapshot.instanceId.ifEmpty { s.receiverLastActiveEpoch }
                )
            )
        }

        // Explicit OFF wins over ANY delayed STARTING / ADVERTISED / PAIRING / CONNECTING / STREAMING event (M4.5 / M4.6)
        if (s.desiredReceiverMode == ReceiverMode.OFF &&
            !s.activeLayout.features.receiver &&
            rawSnapshot.state in RECEIVER_ACTIVE_STATES
        ) {
            val baseStack = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
            val safeStack = if (baseStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else baseStack
            if (current.state == ReceiverConnectionState.STOPPING) {
                // Stay STOPPING and keep watchdog alive until stop is actually confirmed!
                val nextSeq = if (sameEpoch) maxOf(current.sequence, rawSnapshot.sequence) else rawSnapshot.sequence
                return Transition(
                    s.copy(
                        stack = safeStack,
                        receiverStatus = current.copy(
                            instanceId = rawSnapshot.instanceId.ifEmpty { current.instanceId },
                            sequence = nextSeq,
                            state = ReceiverConnectionState.STOPPING,
                            registered = false,
                            sessionId = null,
                            pinDisplay = null,
                            senderName = null,
                            mediaType = ReceiverMediaType.NONE
                        ),
                        retiredReceiverEpochs = retiredEpochs
                    )
                )
            }
            return Transition(
                s.copy(
                    stack = safeStack,
                    receiverStatus = current.copy(
                        state = ReceiverConnectionState.OFF,
                        registered = false,
                        sessionId = null,
                        pinDisplay = null,
                        senderName = null,
                        mediaType = ReceiverMediaType.NONE
                    ),
                    retiredReceiverEpochs = retiredEpochs
                ),
                listOf(Effect.CancelReceiverTimers)
            )
        }

        // User-initiated stop from the receiver notification persists OFF so returning to KinoTV does not restart it
        if (rawSnapshot.state == ReceiverConnectionState.OFF &&
            rawSnapshot.errorStage == ReceiverSnapshot.ERROR_STAGE_USER_STOPPED &&
            (sameEpoch || s.receiverCommandInFlight == null || s.receiverCommandInFlight == ReceiverMode.OFF)
        ) {
            val offLayout = s.activeLayout.copy(
                features = s.activeLayout.features.copy(receiver = false, receiverMode = "off")
            )
            val (persisting, persistReqId) = beginPersist(s, offLayout)
            val baseStack = persisting.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
            val safeStack = if (baseStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else baseStack
            return Transition(
                persisting.copy(
                    stack = safeStack,
                    desiredReceiverMode = ReceiverMode.OFF,
                    receiverStatus = rawSnapshot.copy(
                        mode = ReceiverMode.OFF,
                        registered = false,
                        sessionId = null,
                        pinDisplay = null,
                        senderName = null,
                        mediaType = ReceiverMediaType.NONE,
                        isInitialSnapshot = false,
                        localStopConfirmed = false
                    ),
                    retiredReceiverEpochs = retiredEpochs,
                    receiverCommandInFlight = null,
                    receiverCommandRequestId = null,
                    receiverCapabilitiesFetched = rawSnapshot.instanceId.isNotEmpty(),
                    receiverPausedForHiddenVisible = false,
                    receiverStopRequestedByUser = true,
                    receiverAwaitingVisibleReturn = false,
                    receiverReturnGraceRequestId = null,
                    receiverLastActiveEpoch = rawSnapshot.instanceId.ifEmpty { s.receiverLastActiveEpoch },
                    receiverIpcRebindAttempted = false
                ),
                listOf(
                    Effect.Persist(offLayout, persistReqId),
                    Effect.CancelReceiverTimers,
                    Effect.DisconnectReceiver
                )
            )
        }

        // Never treat ADVERTISED as live unless engine confirms registration
        var snapshot = if (rawSnapshot.state == ReceiverConnectionState.ADVERTISED && !rawSnapshot.registered) {
            rawSnapshot.copy(state = ReceiverConnectionState.STARTING)
        } else rawSnapshot
        snapshot = snapshot.copy(isInitialSnapshot = false, localStopConfirmed = false)

        // Keep retry count across non-error transitions unless fresh instance or recovered
        if (snapshot.state == ReceiverConnectionState.ADVERTISED) {
            snapshot = snapshot.copy(retryCount = 0, lastErrorCode = null, errorStage = null)
        } else if (sameEpoch && snapshot.retryCount < current.retryCount) {
            snapshot = snapshot.copy(retryCount = current.retryCount)
        }

        // Cancelled session (scoped by instanceId:sessionId) can never resurrect PAIRING/CONNECTING/STREAMING
        if (snapshot.sessionId != null && isSessionCancelled(s.cancelledSessionIds, snapshot.instanceId, snapshot.sessionId!!)) {
            val safeState = if (snapshot.registered && s.activeLayout.features.receiver) {
                ReceiverConnectionState.ADVERTISED
            } else ReceiverConnectionState.STOPPING
            snapshot = snapshot.copy(
                state = safeState,
                sessionId = null,
                pinDisplay = null,
                senderName = null,
                mediaType = ReceiverMediaType.NONE
            )
        }

        val effects = mutableListOf<Effect>()
        var nextStack = s.stack
        var controlsVisible = s.s16ControlsVisible
        var nextRequestId = s.nextRequestId
        var awaitingReturn = s.receiverAwaitingVisibleReturn
        var returnGraceId = s.receiverReturnGraceRequestId

        when (snapshot.state) {
            ReceiverConnectionState.PAIRING -> {
                awaitingReturn = false
                returnGraceId = null
                if (!s.activeLayout.features.receiver || (!snapshot.registered && s.capabilities.receiverIpcAvailable && current.state == ReceiverConnectionState.OFF)) {
                    return Transition(s)
                }
                nextStack = nextStack.filterNot { it.id == RouteId.S19 }
                val sid = snapshot.sessionId
                if (sid != null) {
                    if (nextStack.none { it.id == RouteId.S15 }) {
                        nextStack = nextStack + Frame(RouteId.S15, FocusId(RouteId.S15, "cancel"), argument = sid)
                        effects.add(Effect.SchedulePairingTimeout(sid, PAIRING_TIMEOUT_MS))
                        if (s.capabilities.receiverIpcAvailable && s.isVisible && snapshot.pinDisplay == null) {
                            effects.add(Effect.OpenReceiverSessionUi)
                        }
                    }
                }
            }
            ReceiverConnectionState.CONNECTING -> {
                awaitingReturn = false
                returnGraceId = null
                nextStack = nextStack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S19 }
                val sid = snapshot.sessionId
                if (sid != null) {
                    effects.add(Effect.ScheduleConnectTimeout(sid, connectWatchdogMs(s)))
                    if (s.capabilities.receiverIpcAvailable && s.isVisible && snapshot.pinDisplay == null &&
                        current.state !in setOf(ReceiverConnectionState.PAIRING, ReceiverConnectionState.CONNECTING)
                    ) {
                        effects.add(Effect.OpenReceiverSessionUi)
                    }
                }
            }
            ReceiverConnectionState.STREAMING -> {
                awaitingReturn = false
                returnGraceId = null
                nextStack = nextStack.filterNot { it.id == RouteId.S19 }
                val sid = snapshot.sessionId
                if (sid != null) {
                    nextStack = nextStack.filterNot { it.id == RouteId.S15 }
                    if (nextStack.none { it.id == RouteId.S16 }) {
                        nextStack = nextStack + Frame(RouteId.S16, FocusId(RouteId.S16, "stop"), argument = sid)
                        controlsVisible = true
                        effects.add(Effect.CancelReceiverTimers)
                        effects.add(Effect.ScheduleStreamBarHide(STREAM_BAR_HIDE_MS))
                        if (s.capabilities.receiverIpcAvailable && s.isVisible && snapshot.pinDisplay == null &&
                            current.state !in setOf(ReceiverConnectionState.PAIRING, ReceiverConnectionState.CONNECTING, ReceiverConnectionState.STREAMING)
                        ) {
                            effects.add(Effect.OpenReceiverSessionUi)
                        }
                    }
                }
            }
            ReceiverConnectionState.ERROR -> {
                awaitingReturn = false
                returnGraceId = null
                effects.add(Effect.CancelReceiverTimers)
                val hadReceiverUi = current.state == ReceiverConnectionState.CONNECTING ||
                    nextStack.any { it.id == RouteId.S14 || it.id == RouteId.S15 || it.id == RouteId.S16 }
                nextStack = nextStack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
                if (hadReceiverUi && nextStack.none { it.id == RouteId.S17 }) {
                    nextStack = nextStack + Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
                }
            }
            ReceiverConnectionState.STOPPING -> {
                awaitingReturn = false
                returnGraceId = null
                // Keep stop watchdog timer alive until confirmed OFF or timeout
                nextStack = nextStack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
            }
            ReceiverConnectionState.OFF -> {
                awaitingReturn = false
                returnGraceId = null
                effects.add(Effect.CancelReceiverTimers)
                nextStack = nextStack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
            }
            ReceiverConnectionState.ADVERTISED -> {
                effects.add(Effect.CancelReceiverTimers)
                nextStack = nextStack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
                if (current.state in RECEIVER_SESSION_STATES &&
                    s.desiredReceiverMode == ReceiverMode.VISIBLE &&
                    !s.isVisible &&
                    s.capabilities.receiverIpcAvailable
                ) {
                    val graceReqId = nextRequestId++
                    awaitingReturn = true
                    returnGraceId = graceReqId
                    effects.add(Effect.ScheduleSessionReturnGrace(SESSION_RETURN_GRACE_MS, graceReqId))
                }
            }
            else -> Unit
        }
        if (nextStack.isEmpty()) nextStack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")))

        val fetchedCapabilities = s.receiverCapabilitiesFetched || snapshot.instanceId.isNotEmpty()
        val clearInFlight = when {
            s.receiverCommandInFlight == null -> true
            snapshot.state == ReceiverConnectionState.ERROR || snapshot.state == ReceiverConnectionState.MISSING -> true
            snapshot.state == ReceiverConnectionState.ADVERTISED && snapshot.mode == s.receiverCommandInFlight -> true
            snapshot.state == ReceiverConnectionState.OFF && s.receiverCommandInFlight == ReceiverMode.OFF -> true
            snapshot.state == ReceiverConnectionState.OFF &&
                s.receiverCommandInFlight != ReceiverMode.OFF &&
                s.receiverCommandInFlight !in snapshot.supportedModes &&
                snapshot.instanceId.isNotEmpty() -> true
            else -> false
        }
        val nextInFlight = if (clearInFlight) null else s.receiverCommandInFlight
        val nextInFlightId = if (clearInFlight) null else s.receiverCommandRequestId

        val updated = s.copy(
            stack = nextStack,
            receiverStatus = snapshot,
            s16ControlsVisible = controlsVisible,
            nextRequestId = nextRequestId,
            receiverLastActiveEpoch = snapshot.instanceId.ifEmpty { s.receiverLastActiveEpoch },
            retiredReceiverEpochs = retiredEpochs,
            receiverCapabilitiesFetched = fetchedCapabilities,
            receiverCommandInFlight = nextInFlight,
            receiverCommandRequestId = nextInFlightId,
            receiverIpcRebindAttempted = if (snapshot.state != ReceiverConnectionState.UNKNOWN) false else s.receiverIpcRebindAttempted,
            receiverAwaitingVisibleReturn = awaitingReturn,
            receiverReturnGraceRequestId = returnGraceId
        )
        val reconciled = reconcileReceiver(updated, effects)
        return Transition(reconciled, effects)
    }

    private fun onReceiverRetry(s: UiState): Transition {
        if (s.receiverStatus.retryCount >= 1) {
            // Maximum one retry per error (T28 / V07)
            return Transition(
                s.copy(toast = ToastMessage("receiver_retry_exhausted", id = s.nextRequestId), nextRequestId = s.nextRequestId + 1),
                listOf(Effect.ShowToast("receiver_retry_exhausted"))
            )
        }
        val retryStop = s.receiverStatus.errorStage == "stop" ||
            s.desiredReceiverMode == ReceiverMode.OFF ||
            s.receiverPausedForHiddenVisible
        val popped = if (s.top.id == RouteId.S17) s.stack.dropLast(1) else s.stack
        val reqId = s.nextRequestId
        if (retryStop && s.capabilities.receiverIpcAvailable) {
            val nextSnap = s.receiverStatus.copy(
                state = ReceiverConnectionState.STOPPING,
                retryCount = s.receiverStatus.retryCount + 1,
                lastErrorCode = null,
                errorStage = null
            )
            return Transition(
                s.copy(
                    stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped,
                    receiverStatus = nextSnap,
                    nextRequestId = reqId + 1,
                    receiverIpcRebindAttempted = false,
                    receiverCommandInFlight = ReceiverMode.OFF,
                    receiverCommandRequestId = reqId
                ),
                listOf(
                    Effect.CancelReceiverTimers,
                    Effect.SetReceiverMode(ReceiverMode.OFF, reqId),
                    Effect.ScheduleStartTimeout(START_TIMEOUT_MS, reqId)
                )
            )
        }
        val nextSnap = s.receiverStatus.copy(
            state = ReceiverConnectionState.STARTING,
            retryCount = s.receiverStatus.retryCount + 1,
            lastErrorCode = null,
            errorStage = null
        )
        val effects = if (s.capabilities.receiverIpcAvailable && s.desiredReceiverMode != ReceiverMode.OFF) {
            listOf(
                Effect.CancelReceiverTimers,
                Effect.RefreshReceiver,
                Effect.SetReceiverMode(s.desiredReceiverMode, reqId),
                Effect.ScheduleStartTimeout(START_TIMEOUT_MS, reqId)
            )
        } else {
            listOf(Effect.RefreshReceiver)
        }
        return Transition(
            s.copy(
                stack = if (popped.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else popped,
                receiverStatus = nextSnap,
                nextRequestId = reqId + 1,
                receiverIpcRebindAttempted = false,
                receiverCommandInFlight = if (s.capabilities.receiverIpcAvailable && s.desiredReceiverMode != ReceiverMode.OFF) s.desiredReceiverMode else null,
                receiverCommandRequestId = if (s.capabilities.receiverIpcAvailable && s.desiredReceiverMode != ReceiverMode.OFF) reqId else null,
                receiverStopRequestedByUser = false
            ),
            effects
        )
    }

    private fun onIncomingSession(s: UiState, a: Action.IncomingSession): Transition {
        // R1: Ignore incoming events when disabled or not actively advertised/registered
        if (!s.activeLayout.features.receiver) return Transition(s)
        val cur = s.receiverStatus
        if (cur.state in RECEIVER_SESSION_STATES) {
            // Duplicate event for current session must not add a second S15
            if (cur.sessionId == a.sessionId) return Transition(s)
            // R2 / T27: Second sender gets BUSY without replacing current session
            val reqId = s.nextRequestId
            return Transition(
                s.copy(nextRequestId = reqId + 1),
                listOf(Effect.RejectReceiverSession(a.sessionId, reqId, "busy"))
            )
        }
        if (cur.state != ReceiverConnectionState.ADVERTISED || !cur.registered || cur.sessionId != null) {
            return Transition(s)
        }
        if (isSessionCancelled(s.cancelledSessionIds, cur.instanceId, a.sessionId)) return Transition(s)
        val nextSnap = cur.copy(
            state = ReceiverConnectionState.PAIRING,
            sessionId = a.sessionId,
            senderName = a.senderName,
            pinDisplay = a.pinDisplay
        )
        val base = s.stack.filterNot { it.id == RouteId.S19 || it.id == RouteId.S15 }
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                stack = base + Frame(RouteId.S15, FocusId(RouteId.S15, "cancel"), argument = a.sessionId)
            ),
            listOf(Effect.SchedulePairingTimeout(a.sessionId, PAIRING_TIMEOUT_MS))
        )
    }

    private fun onSessionAccepted(s: UiState, sessionId: String): Transition {
        // R3 / T26: Reject cancelled, stale, or mismatched sessionId
        if (isSessionCancelled(s.cancelledSessionIds, s.receiverStatus.instanceId, sessionId)) return Transition(s)
        if (s.receiverStatus.state != ReceiverConnectionState.PAIRING || s.receiverStatus.sessionId != sessionId) {
            return Transition(s)
        }
        // R6: Authorization transitions strictly to CONNECTING until FirstFrameRendered arrives!
        val nextSnap = s.receiverStatus.copy(
            state = ReceiverConnectionState.CONNECTING,
            pinDisplay = null
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S19 }
        val safeStack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                stack = safeStack
            ),
            listOf(Effect.ScheduleConnectTimeout(sessionId, connectWatchdogMs(s)))
        )
    }

    private fun onFirstFrameRendered(s: UiState, sessionId: String, mediaType: ReceiverMediaType): Transition {
        if (isSessionCancelled(s.cancelledSessionIds, s.receiverStatus.instanceId, sessionId)) return Transition(s)
        if (s.receiverStatus.sessionId != sessionId) return Transition(s)
        if (s.receiverStatus.state !in setOf(ReceiverConnectionState.CONNECTING, ReceiverConnectionState.STREAMING)) {
            return Transition(s)
        }
        val nextSnap = s.receiverStatus.copy(
            state = ReceiverConnectionState.STREAMING,
            mediaType = mediaType,
            pinDisplay = null
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S19 || it.id == RouteId.S16 }
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                s16ControlsVisible = true,
                stack = base + Frame(RouteId.S16, FocusId(RouteId.S16, "stop"), argument = sessionId)
            ),
            listOf(Effect.CancelReceiverTimers, Effect.ScheduleStreamBarHide(STREAM_BAR_HIDE_MS))
        )
    }

    private fun cancelPairingSession(s: UiState, sessionId: String?): Transition {
        val sid = sessionId?.takeIf { it.isNotEmpty() } ?: s.receiverStatus.sessionId
        val nextCancelled = if (sid != null) {
            recordCancelled(s.cancelledSessionIds, sessionCancelKey(s.receiverStatus.instanceId, sid))
        } else s.cancelledSessionIds
        val nextState = when {
            s.capabilities.receiverIpcAvailable -> ReceiverConnectionState.STOPPING
            s.activeLayout.features.receiver && s.receiverStatus.registered -> ReceiverConnectionState.ADVERTISED
            else -> ReceiverConnectionState.OFF
        }
        val nextSnap = s.receiverStatus.copy(
            state = nextState,
            sessionId = null,
            pinDisplay = null,
            senderName = null,
            mediaType = ReceiverMediaType.NONE
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 }
        val reqId = s.nextRequestId
        val effects = mutableListOf<Effect>(Effect.CancelReceiverTimers)
        if (sid != null) {
            effects.add(Effect.RejectReceiverSession(sid, reqId, "user_rejected"))
        }
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                cancelledSessionIds = nextCancelled,
                nextRequestId = reqId + 1,
                stack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base
            ),
            effects
        )
    }

    private fun stopCurrentSession(s: UiState): Transition {
        val sid = s.receiverStatus.sessionId ?: s.top.argument
        val nextCancelled = if (sid != null) {
            recordCancelled(s.cancelledSessionIds, sessionCancelKey(s.receiverStatus.instanceId, sid))
        } else s.cancelledSessionIds
        val nextState = when {
            s.capabilities.receiverIpcAvailable -> ReceiverConnectionState.STOPPING
            s.activeLayout.features.receiver && s.receiverStatus.registered -> ReceiverConnectionState.ADVERTISED
            else -> ReceiverConnectionState.OFF
        }
        val nextSnap = s.receiverStatus.copy(
            state = nextState,
            sessionId = null,
            pinDisplay = null,
            senderName = null,
            mediaType = ReceiverMediaType.NONE
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
        val reqId = s.nextRequestId
        val effects = mutableListOf<Effect>(Effect.CancelReceiverTimers)
        if (sid != null) {
            effects.add(Effect.StopReceiverSession(sid, reqId))
        }
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                cancelledSessionIds = nextCancelled,
                s16ControlsVisible = true,
                nextRequestId = reqId + 1,
                stack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base
            ),
            effects
        )
    }

    private fun onSessionRejected(s: UiState, sessionId: String): Transition {
        if (s.receiverStatus.sessionId != sessionId) return Transition(s)
        val nextState = if (s.activeLayout.features.receiver && s.receiverStatus.registered) {
            ReceiverConnectionState.ADVERTISED
        } else {
            ReceiverConnectionState.OFF
        }
        val nextSnap = s.receiverStatus.copy(
            state = nextState,
            sessionId = null,
            pinDisplay = null,
            senderName = null,
            mediaType = ReceiverMediaType.NONE
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 }
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                cancelledSessionIds = recordCancelled(
                    s.cancelledSessionIds,
                    sessionCancelKey(s.receiverStatus.instanceId, sessionId)
                ),
                stack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base
            ),
            listOf(Effect.CancelReceiverTimers)
        )
    }

    private fun onSessionEnded(s: UiState, sessionId: String): Transition {
        // R4: Accept SessionEnded strictly for the active sessionId; never flip ERROR/OFF/UNKNOWN to ADVERTISED
        val activeSessionId = s.receiverStatus.sessionId
        if (activeSessionId == null || activeSessionId != sessionId) {
            return Transition(s)
        }
        val nextState = when {
            s.receiverStatus.state == ReceiverConnectionState.ERROR -> ReceiverConnectionState.ERROR
            s.capabilities.receiverIpcAvailable -> ReceiverConnectionState.STOPPING
            s.activeLayout.features.receiver && s.receiverStatus.registered -> ReceiverConnectionState.ADVERTISED
            else -> ReceiverConnectionState.OFF
        }
        val nextSnap = s.receiverStatus.copy(
            state = nextState,
            sessionId = null,
            pinDisplay = null,
            senderName = null,
            mediaType = ReceiverMediaType.NONE
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                s16ControlsVisible = true,
                stack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base
            ),
            listOf(Effect.CancelReceiverTimers)
        )
    }

    private fun onPairingTimeout(s: UiState, sessionId: String): Transition {
        if (s.receiverStatus.state != ReceiverConnectionState.PAIRING || s.receiverStatus.sessionId != sessionId) {
            return Transition(s)
        }
        return cancelPairingSession(s, sessionId)
    }

    private fun onConnectTimeout(s: UiState, sessionId: String): Transition {
        if (s.receiverStatus.state != ReceiverConnectionState.CONNECTING || s.receiverStatus.sessionId != sessionId) {
            return Transition(s)
        }
        val reqId = s.nextRequestId
        val nextSnap = s.receiverStatus.copy(
            state = ReceiverConnectionState.ERROR,
            lastErrorCode = ReceiverErrorCode.VIDEO_UNAVAILABLE,
            errorStage = "first_frame",
            sessionId = null,
            pinDisplay = null,
            senderName = null,
            mediaType = ReceiverMediaType.NONE
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
        val nextStack = if (base.none { it.id == RouteId.S17 }) {
            base + Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
        } else base
        return Transition(
            s.copy(
                receiverStatus = nextSnap,
                cancelledSessionIds = recordCancelled(
                    s.cancelledSessionIds,
                    sessionCancelKey(s.receiverStatus.instanceId, sessionId)
                ),
                nextRequestId = reqId + 1,
                stack = nextStack
            ),
            listOf(Effect.CancelReceiverTimers, Effect.StopReceiverSession(sessionId, reqId))
        )
    }

    private fun onStartTimeout(s: UiState, requestId: Long?): Transition {
        if (requestId != null && s.receiverCommandRequestId != requestId) {
            return Transition(s)
        }
        if (s.receiverStatus.state == ReceiverConnectionState.STOPPING) {
            val errSnap = s.receiverStatus.copy(
                state = ReceiverConnectionState.ERROR,
                lastErrorCode = ReceiverErrorCode.TIMEOUT,
                errorStage = "stop",
                registered = false
            )
            val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
            val nextStack = if (base.any { it.id == RouteId.S14 } && base.none { it.id == RouteId.S17 }) {
                base + Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
            } else base
            return Transition(
                s.copy(
                    stack = nextStack,
                    receiverStatus = errSnap,
                    receiverCommandInFlight = null,
                    receiverCommandRequestId = null
                ),
                listOf(Effect.CancelReceiverTimers)
            )
        }
        if (s.receiverStatus.state != ReceiverConnectionState.STARTING) return Transition(s)
        val nextSnap = s.receiverStatus.copy(
            state = ReceiverConnectionState.ERROR,
            lastErrorCode = ReceiverErrorCode.REGISTER_FAILED,
            errorStage = "registration",
            registered = false
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
        val nextStack = if (base.any { it.id == RouteId.S14 } && base.none { it.id == RouteId.S17 }) {
            base + Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
        } else base
        return Transition(
            s.copy(
                stack = nextStack,
                receiverStatus = nextSnap,
                receiverCommandInFlight = null,
                receiverCommandRequestId = null
            ),
            listOf(Effect.CancelReceiverTimers)
        )
    }

    private fun onReceiverError(
        s: UiState,
        code: ReceiverErrorCode,
        stage: String?,
        sessionId: String?
    ): Transition {
        if (sessionId != null && s.receiverStatus.sessionId != null && s.receiverStatus.sessionId != sessionId) {
            return Transition(s)
        }
        val activeSid = s.receiverStatus.sessionId
        val nextSnap = s.receiverStatus.copy(
            state = ReceiverConnectionState.ERROR,
            lastErrorCode = code,
            errorStage = stage,
            registered = if (code == ReceiverErrorCode.OFFLINE || code == ReceiverErrorCode.REGISTER_FAILED) false else s.receiverStatus.registered,
            sessionId = null,
            pinDisplay = null,
            senderName = null,
            mediaType = ReceiverMediaType.NONE
        )
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
        val showSheet = s.receiverStatus.state == ReceiverConnectionState.CONNECTING ||
            s.stack.any { it.id in setOf(RouteId.S14, RouteId.S15, RouteId.S16) }
        val nextStack = if (showSheet && base.none { it.id == RouteId.S17 }) {
            base + Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
        } else base
        return Transition(
            s.copy(
                stack = if (nextStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else nextStack,
                receiverStatus = nextSnap,
                cancelledSessionIds = if (activeSid != null) {
                    recordCancelled(
                        s.cancelledSessionIds,
                        sessionCancelKey(s.receiverStatus.instanceId, activeSid)
                    )
                } else s.cancelledSessionIds,
                receiverCommandInFlight = null,
                receiverCommandRequestId = null
            ),
            listOf(Effect.CancelReceiverTimers)
        )
    }

    private fun onReceiverDisconnected(s: UiState, instanceId: String): Transition {
        if (instanceId.isNotEmpty() && s.receiverStatus.instanceId.isNotEmpty() && instanceId != s.receiverStatus.instanceId) {
            return Transition(s)
        }
        val base = s.stack.filterNot { it.id == RouteId.S15 || it.id == RouteId.S16 }
        val activeSid = s.receiverStatus.sessionId
        val cancelled = if (activeSid != null) {
            recordCancelled(
                s.cancelledSessionIds,
                sessionCancelKey(s.receiverStatus.instanceId, activeSid)
            )
        } else s.cancelledSessionIds
        val retired = if (instanceId.isNotEmpty()) {
            recordRetiredEpoch(s.retiredReceiverEpochs, instanceId)
        } else s.retiredReceiverEpochs

        // Clean disconnect when OFF or paused in hidden VISIBLE mode: never rebind or escalate
        if (s.desiredReceiverMode == ReceiverMode.OFF || s.receiverPausedForHiddenVisible) {
            return Transition(
                s.copy(
                    stack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base,
                    receiverStatus = s.receiverStatus.copy(
                        state = ReceiverConnectionState.OFF,
                        registered = false,
                        sessionId = null,
                        pinDisplay = null,
                        senderName = null,
                        mediaType = ReceiverMediaType.NONE
                    ),
                    cancelledSessionIds = cancelled,
                    retiredReceiverEpochs = retired,
                    receiverCommandInFlight = null,
                    receiverCommandRequestId = null,
                    receiverCapabilitiesFetched = false
                ),
                listOf(Effect.CancelReceiverTimers, Effect.DisconnectReceiver)
            )
        }

        // One controlled automatic rebind; second disconnect escalates to S17 ERROR(CRASH)
        return if (!s.receiverIpcRebindAttempted && s.desiredReceiverMode != ReceiverMode.OFF) {
            Transition(
                s.copy(
                    stack = if (base.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else base,
                    receiverStatus = s.receiverStatus.copy(
                        state = ReceiverConnectionState.UNKNOWN,
                        registered = false,
                        sessionId = null,
                        pinDisplay = null,
                        senderName = null,
                        mediaType = ReceiverMediaType.NONE
                    ),
                    cancelledSessionIds = cancelled,
                    retiredReceiverEpochs = retired,
                    receiverCommandInFlight = null,
                    receiverCommandRequestId = null,
                    receiverCapabilitiesFetched = false,
                    receiverIpcRebindAttempted = true
                ),
                listOf(Effect.CancelReceiverTimers, Effect.RefreshReceiver)
            )
        } else {
            val errSnap = s.receiverStatus.copy(
                state = ReceiverConnectionState.ERROR,
                lastErrorCode = ReceiverErrorCode.CRASH,
                errorStage = "ipc_binder",
                registered = false,
                sessionId = null,
                pinDisplay = null,
                senderName = null,
                mediaType = ReceiverMediaType.NONE
            )
            val nextStack = if (base.any { it.id == RouteId.S14 } && base.none { it.id == RouteId.S17 }) {
                base + Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
            } else base
            Transition(
                s.copy(
                    stack = if (nextStack.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else nextStack,
                    receiverStatus = errSnap,
                    cancelledSessionIds = cancelled,
                    retiredReceiverEpochs = retired,
                    receiverCommandInFlight = null,
                    receiverCommandRequestId = null,
                    receiverCapabilitiesFetched = false
                ),
                listOf(Effect.CancelReceiverTimers)
            )
        }
    }

    private fun sessionCancelKey(instanceId: String, sessionId: String): String =
        if (instanceId.isEmpty()) sessionId else "$instanceId:$sessionId"

    private fun isSessionCancelled(cancelled: Set<String>, instanceId: String, sessionId: String): Boolean =
        sessionCancelKey(instanceId, sessionId) in cancelled || (instanceId.isEmpty() && sessionId in cancelled)

    private fun recordRetiredEpoch(existing: Set<String>, epoch: String): Set<String> {
        if (epoch.isEmpty()) return existing
        val next = LinkedHashSet<String>(existing)
        next.remove(epoch)
        next.add(epoch)
        while (next.size > 16) {
            val it = next.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }
        return next
    }

    private fun recordCancelled(existing: Set<String>, sessionKey: String): Set<String> {
        val next = LinkedHashSet<String>(existing)
        next.remove(sessionKey)
        next.add(sessionKey)
        while (next.size > 16) {
            val it = next.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }
        return next
    }

    private fun parseReceiverMode(features: dev.kinotv.core.model.Features): ReceiverMode = when (features.receiverMode) {
        "always" -> ReceiverMode.ALWAYS
        "visible" -> ReceiverMode.VISIBLE
        "off" -> if (features.receiver) ReceiverMode.VISIBLE else ReceiverMode.OFF
        else -> if (features.receiver) ReceiverMode.VISIBLE else ReceiverMode.OFF
    }

    private fun onStartupFailure(s: UiState, elapsedMs: Long, reason: String): Transition {
        val recentFailures = (s.startupFailuresMs + elapsedMs).filter { elapsedMs - it <= STARTUP_LOOP_WINDOW_MS }
        val tripped = recentFailures.size >= 2
        if (!tripped) {
            return Transition(s.copy(startupFailuresMs = recentFailures))
        }
        // 2 failures within 60s -> disable auto-redirect & open S25 (T29); recovery takes priority over debug scenario
        val safeStack = listOf(
            Frame(RouteId.S02, FocusId(RouteId.S02, "pin5", ItemId.LOCAL_SETTINGS)),
            Frame(RouteId.S25, FocusId(RouteId.S25, "row0"))
        )
        return Transition(
            s.copy(
                startupFailuresMs = recentFailures,
                safeMode = true,
                safeModeReason = reason,
                pendingDebugScenario = null,
                stack = safeStack,
                error = Failure.BadLayout(reason)
            )
        )
    }

    private fun onDebugOpenScenario(s: UiState, screenId: String): Transition {
        if (!s.capabilities.isDebugBuild) return Transition(s)
        // Recovery / safe mode always takes precedence over debug scenario requests (A7)
        if (s.safeMode) return Transition(s.copy(pendingDebugScenario = null))
        if (!s.stateLoaded) {
            return Transition(s.copy(pendingDebugScenario = screenId))
        }
        return applyDebugScenario(s.copy(pendingDebugScenario = null), screenId)
    }

    private fun applyDebugScenario(s: UiState, screenId: String): Transition {
        val activePins = s.activeLayout.currentProfile().pins
        var nextLayoutDraft: Layout? = s.draftLayout
        var folderArg: String? = null
        if (screenId == RouteId.S06b) {
            val existing = s.activeLayout.currentProfile().folders.firstOrNull()
            if (existing != null) {
                folderArg = existing.id
            } else {
                val previewMembers = listOfNotNull(
                    activePins.getOrNull(0),
                    activePins.getOrNull(1),
                    activePins.getOrNull(2),
                    activePins.getOrNull(4)
                ).filterNot { it.isFolder }.take(4)
                val previewFolder = Folder(
                    id = "preview_folder",
                    title = Layout.defaultPreviewFolderTitle(s.activeLayout.locale),
                    items = previewMembers
                )
                nextLayoutDraft = s.activeLayout.updateCurrentProfile { p ->
                    p.copy(folders = p.folders + previewFolder)
                }
                folderArg = previewFolder.id
            }
        }
        val frame = when (screenId) {
            RouteId.S01 -> return Transition(s.copy(stack = listOf(Frame(RouteId.S01, FocusId(RouteId.S01, "row0"))), setupStep = 0, setupSaveFailed = false))
            RouteId.S02 -> return Transition(s.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", activePins.firstOrNull())))))
            RouteId.S03 -> Frame(RouteId.S03, FocusId(RouteId.S03, "open"))
            RouteId.S04 -> Frame(RouteId.S04, FocusId(RouteId.S04, "cell0", s.libraryGridItems(libraryItems(s)).firstOrNull()?.id))
            RouteId.S05 -> Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "${activePins.firstOrNull()?.raw.orEmpty()}|0")
            RouteId.S06a -> Frame(RouteId.S06a, FocusId(RouteId.S06a, "pin0", activePins.firstOrNull()), argument = "S02|0")
            RouteId.S06b -> Frame(RouteId.S06b, FocusId(RouteId.S06b, "tile0"), argument = folderArg)
            RouteId.S07 -> Frame(RouteId.S07, FocusId(RouteId.S07, FocusGraph.rowNode(0), recentItems(s).firstOrNull()?.id))
            RouteId.S08 -> Frame(RouteId.S08, FocusId(RouteId.S08, "key0"))
            RouteId.S09 -> Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.S09_WIFI), argument = "root:controls")
            "S09-Profiles" -> {
                val activeIdx = s.activeLayout.profiles.indexOfFirst { it.id == s.activeLayout.activeProfile }.coerceAtLeast(0)
                Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.profileNode(activeIdx)), argument = "root:profiles")
            }
            RouteId.S10 -> {
                val activeIdx = s.activeLayout.profiles.indexOfFirst { it.id == s.activeLayout.activeProfile }.coerceAtLeast(0)
                Frame(RouteId.S10, FocusId(RouteId.S10, FocusGraph.profileNode(activeIdx)))
            }
            RouteId.S10b -> Frame(RouteId.S10b, FocusId(RouteId.S10b, FocusGraph.cellNode(0)), argument = s.activeLayout.activeProfile)
            RouteId.S11 -> Frame(RouteId.S11, FocusId(RouteId.S11, "row0"))
            RouteId.S12 -> Frame(RouteId.S12, FocusId(RouteId.S12, "row0"))
            RouteId.S13 -> Frame(RouteId.S13, FocusId(RouteId.S13, "open"))
            RouteId.S14 -> Frame(RouteId.S14, FocusId(RouteId.S14, "row0"))
            RouteId.S15 -> Frame(RouteId.S15, FocusId(RouteId.S15, "cancel"), argument = "debug-session")
            RouteId.S16 -> Frame(RouteId.S16, FocusId(RouteId.S16, "stop"), argument = "debug-session")
            RouteId.S17 -> Frame(RouteId.S17, FocusId(RouteId.S17, "retry"))
            RouteId.S19 -> Frame(RouteId.S19, FocusId(RouteId.S19, "wake"))
            RouteId.S25 -> Frame(RouteId.S25, FocusId(RouteId.S25, "row0"))
            RouteId.S25b -> Frame(RouteId.S25b, FocusId(RouteId.S25b, "cancel"))
            else -> return Transition(s)
        }
        val nextReceiver = when (screenId) {
            RouteId.S15 -> s.receiverStatus.copy(
                state = ReceiverConnectionState.PAIRING,
                sessionId = "debug-session",
                senderName = "MacBook Pro",
                pinDisplay = "• • • •"
            )
            RouteId.S16 -> s.receiverStatus.copy(
                state = ReceiverConnectionState.STREAMING,
                sessionId = "debug-session",
                senderName = "MacBook Pro",
                pinDisplay = null
            )
            RouteId.S17 -> s.receiverStatus.copy(
                state = ReceiverConnectionState.ERROR,
                lastErrorCode = ReceiverErrorCode.OFFLINE
            )
            else -> s.receiverStatus
        }
        return Transition(
            s.copy(
                stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", activePins.firstOrNull())), frame),
                draftLayout = if (screenId == RouteId.S06a) s.activeLayout else nextLayoutDraft,
                reorderSlotIndex = if (screenId == RouteId.S06a) 0 else null,
                reorderOrigin = if (screenId == RouteId.S06a) RouteId.S02 else null,
                reorderItemId = if (screenId == RouteId.S06a) activePins.firstOrNull() else null,
                reorderUnifiedView = false,
                receiverStatus = nextReceiver,
                confirmRequest = if (screenId == RouteId.S25b) {
                    ConfirmRequest(ConfirmKind.OPEN_PROJECTIVY, null, "confirm_switch_screen_title", "confirm_projectivy_hint", "action_continue")
                } else s.confirmRequest,
                sheetTitleKey = if (screenId == RouteId.S13) "tile_internet" else s.sheetTitleKey,
                sheetProviderKey = if (screenId == RouteId.S13) "sheet_silk_provider" else s.sheetProviderKey,
                sheetTargetId = if (screenId == RouteId.S13) ItemId.app("com.amazon.cloud9") else s.sheetTargetId,
                s09Tab = when (screenId) {
                    "S09-Profiles" -> ControlTab.PROFILES
                    RouteId.S09 -> ControlTab.CONTROLS
                    else -> s.s09Tab
                }
            )
        )
    }

    private fun activateItem(s: UiState, itemId: ItemId, allowFallbackSheet: Boolean = true): Transition {
        if (s.pending != null) return Transition(s)
        return when {
            itemId == ItemId.LOCAL_SETTINGS -> openRoute(s.copy(settingsDetailRow = 0), RouteId.S11, "row0")
            itemId == ItemId.LOCAL_SEARCH -> Transition(
                s.copy(
                    stack = s.stack + Frame(RouteId.S08, FocusId(RouteId.S08, "key0")),
                    searchMode = SearchMode.SEARCH,
                    searchQuery = ""
                )
            )
            itemId == ItemId.LOCAL_ALL_APPS -> openRoute(s, RouteId.S04, "cell0")
            itemId == ItemId.LOCAL_RECOVERY -> openRoute(s, RouteId.S25, "row0")
            itemId == ItemId.LOCAL_RECEIVER -> openRoute(s, RouteId.S14, "row0")
            itemId == ItemId.LOCAL_YT_MUSIC -> launchYouTubeMusic(s)
            itemId == ItemId.LOCAL_BROWSER || itemId == ItemId.app("com.amazon.cloud9") -> {
                val silk = ItemId.app("com.amazon.cloud9")
                if (allowFallbackSheet && !s.capabilities.silkInstalled) {
                    openSheet(s, "tile_internet", "sheet_silk_provider", silk)
                } else {
                    launchItem(s, silk)
                }
            }
            itemId == ItemId.LOCAL_STORE || itemId == ItemId.app("com.amazon.venezia") -> {
                val store = ItemId.app("com.amazon.venezia")
                if (allowFallbackSheet && !s.capabilities.appstoreInstalled) {
                    openSheet(s, "tile_store", "sheet_store_provider", store)
                } else {
                    launchItem(s, store)
                }
            }
            itemId.isFolder -> {
                val fid = itemId.folderIdOrNull ?: return Transition(s)
                val folder = s.activeLayout.currentProfile().folders.firstOrNull { it.id == fid }
                if (folder == null) return Transition(s)
                Transition(
                    s.copy(stack = s.stack + Frame(RouteId.S06b, FocusId(RouteId.S06b, "tile0", folder.items.firstOrNull()), argument = fid))
                )
            }
            else -> {
                val item = s.items.firstOrNull { it.id == itemId }
                if (item != null && !item.available) {
                    val reqId = s.nextRequestId
                    return Transition(
                        s.copy(
                            error = Failure.MissingApp(item.packageName),
                            toast = ToastMessage(Failure.MissingApp(item.packageName).userMessageKey, id = reqId),
                            nextRequestId = reqId + 1
                        ),
                        listOf(Effect.ShowToast(Failure.MissingApp(item.packageName).userMessageKey))
                    )
                }
                launchItem(s, itemId)
            }
        }
    }

    private fun launchItem(s: UiState, itemId: ItemId): Transition {
        val reqId = s.nextRequestId
        val updatedLayout = s.activeLayout.updateCurrentProfile { it.copy(lastFocus = itemId) }
        val next = s.copy(
            layout = if (s.draftLayout == null) updatedLayout else s.layout,
            draftLayout = if (s.draftLayout != null) updatedLayout else null,
            pending = reqId,
            pendingOrigin = s.top.focus,
            pendingLaunchItemId = itemId,
            nextRequestId = reqId + 1
        )
        return Transition(
            next,
            listOf(
                Effect.Launch(itemId, reqId),
                Effect.ScheduleLaunchTimeout(reqId, LAUNCH_TIMEOUT_MS)
            )
        )
    }

    private fun launchYouTubeMusic(s: UiState): Transition {
        val reqId = s.nextRequestId
        val updatedLayout = s.activeLayout.updateCurrentProfile { it.copy(lastFocus = ItemId.LOCAL_YT_MUSIC) }
        val next = s.copy(
            layout = if (s.draftLayout == null) updatedLayout else s.layout,
            draftLayout = if (s.draftLayout != null) updatedLayout else null,
            pending = reqId,
            pendingOrigin = s.top.focus,
            pendingLaunchItemId = ItemId.LOCAL_YT_MUSIC,
            nextRequestId = reqId + 1
        )
        return Transition(
            next,
            listOf(
                Effect.OpenYouTubeMusic(reqId),
                Effect.ScheduleLaunchTimeout(reqId, LAUNCH_TIMEOUT_MS)
            )
        )
    }

    private fun openControlCenter(s: UiState, initialTab: ControlTab = ControlTab.CONTROLS): Transition {
        val activeIdx = s.activeLayout.profiles.indexOfFirst { it.id == s.activeLayout.activeProfile }.coerceAtLeast(0)
        val focusNode = if (initialTab == ControlTab.PROFILES) FocusGraph.profileNode(activeIdx) else FocusGraph.S09_WIFI
        val arg = if (initialTab == ControlTab.PROFILES) "root:profiles" else "root:controls"
        val originAvail = when {
            s.top.id == RouteId.S02 && FocusGraph.isCapsuleNode(s.top.focus.node) -> s.originDockItemAvailable
            s.top.id == RouteId.S02 -> {
                val slot = FocusGraph.dockIndex(s.top.focus.node)
                val avail = availableItemIdsOrNull(s)
                val item = slot?.let { s.activeLayout.currentProfile().pins.getOrNull(it) }
                avail != null && item != null && (item.isLocal || item in avail)
            }
            else -> false
        }
        return Transition(
            s.copy(
                s09Tab = initialTab,
                originDockItemAvailable = originAvail,
                stack = s.stack + Frame(RouteId.S09, FocusId(RouteId.S09, focusNode), argument = arg)
            ),
            listOf(Effect.RefreshNetworkStatus)
        )
    }

    private fun closeControlCenter(s: UiState): Transition {
        val popped = s.stack.dropLast(1)
        val baseStack = if (popped.isEmpty()) {
            listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")))
        } else popped
        val revealedTop = baseStack.last()
        val keepOriginFlag = revealedTop.id == RouteId.S02 && FocusGraph.isCapsuleNode(revealedTop.focus.node)
        val baseState = s.copy(
            stack = baseStack,
            s09Tab = ControlTab.CONTROLS,
            originDockItemAvailable = if (keepOriginFlag) s.originDockItemAvailable else false
        )
        val revealed = baseState.top
        val availableIds = availableItemIdsOrNull(baseState)
        val recoveredState = when (revealed.id) {
            RouteId.S02 -> {
                val slot = FocusGraph.dockIndex(revealed.focus.node)
                if (slot != null && availableIds != null && s.originDockItemAvailable) {
                    val slotItem = baseState.activeLayout.currentProfile().pins.getOrNull(slot)
                    val missing = slotItem != null && !slotItem.isLocal && slotItem !in availableIds
                    if (missing) {
                        val recovered = FocusGraph.recoverDockFocus(baseState.activeLayout.currentProfile().pins, null, slot, availableIds)
                        val recCol = FocusGraph.dockIndex(recovered.node) ?: slot
                        replaceTop(baseState, revealed.copy(focus = recovered, preferredCol = recCol))
                    } else baseState
                } else baseState
            }
            RouteId.S04 -> {
                val libItems = baseState.libraryGridItems(libraryItems(baseState))
                val idx = FocusGraph.cellIndex(revealed.focus.node) ?: 0
                val currentItem = revealed.focus.item
                val stillValid = currentItem != null && libItems.any { it.id == currentItem } && idx in libItems.indices
                if (!stillValid) {
                    val recovered = FocusGraph.recoverLibraryFocus(libItems, currentItem, idx)
                    val cols = baseState.libraryColumns()
                    val newIdx = FocusGraph.cellIndex(recovered.node) ?: 0
                    val firstRow = GridMath.libraryFirstRowForFocus(newIdx, libItems.size, cols)
                    replaceTop(baseState, revealed.copy(focus = recovered, firstRow = firstRow))
                } else baseState
            }
            RouteId.S06b -> {
                val folder = revealed.argument?.let { fid -> baseState.activeLayout.currentProfile().folders.firstOrNull { it.id == fid } }
                if (folder == null) {
                    val withoutFolder = baseState.stack.dropLast(1)
                    baseState.copy(stack = if (withoutFolder.isEmpty()) listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0"))) else withoutFolder)
                } else if (revealed.focus.node == "actions") {
                    baseState
                } else {
                    val total = if (folder.items.size < Profile.MAX_FOLDER_ITEMS) folder.items.size + 1 else Profile.MAX_FOLDER_ITEMS
                    val curIdx = FocusGraph.tileIndex(revealed.focus.node) ?: 0
                    val safeIdx = curIdx.coerceIn(0, (total - 1).coerceAtLeast(0))
                    val safeItem = folder.items.getOrNull(safeIdx)
                    if (safeIdx != curIdx || safeItem != revealed.focus.item) {
                        val firstRow = GridMath.firstRowForFocus(safeIdx, 3, revealed.firstRow, 3)
                        replaceTop(baseState, revealed.copy(focus = FocusId(RouteId.S06b, FocusGraph.tileNode(safeIdx), safeItem), firstRow = firstRow))
                    } else baseState
                }
            }
            RouteId.S07 -> {
                val recents = recentItems(baseState)
                val curIdx = FocusGraph.rowIndex(revealed.focus.node) ?: 0
                val safeIdx = curIdx.coerceIn(0, (recents.size - 1).coerceAtLeast(0))
                val safeItem = recents.getOrNull(safeIdx)?.id
                if (safeIdx != curIdx || safeItem != revealed.focus.item) {
                    replaceTop(baseState, revealed.copy(focus = FocusId(RouteId.S07, FocusGraph.rowNode(safeIdx), safeItem)))
                } else baseState
            }
            else -> baseState
        }
        return Transition(recoveredState)
    }

    private fun moveS07(s: UiState, dir: Direction): Transition {
        val recents = recentItems(s)
        if (recents.isEmpty()) return Transition(s)
        val idx = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val nextIdx = when (dir) {
            Direction.LEFT, Direction.UP -> (idx - 1).coerceAtLeast(0)
            Direction.RIGHT, Direction.DOWN -> (idx + 1).coerceAtMost(recents.lastIndex)
        }
        return Transition(replaceTop(s, s.top.copy(focus = FocusId(RouteId.S07, FocusGraph.rowNode(nextIdx), recents[nextIdx].id))))
    }

    private fun selectS07(s: UiState): Transition {
        val recents = recentItems(s)
        val idx = FocusGraph.rowIndex(s.top.focus.node) ?: 0
        val target = recents.getOrNull(idx) ?: return Transition(s)
        return activateItem(s, target.id)
    }

    private fun onRemoveRecent(s: UiState, itemId: ItemId): Transition {
        val profile = s.activeLayout.currentProfile()
        if (itemId !in profile.recent) return Transition(s)
        val updated = s.activeLayout.updateCurrentProfile { p ->
            p.copy(recent = p.recent.filterNot { it == itemId })
        }
        val nextRecents = updated.currentProfile().recent.mapNotNull { id -> s.items.firstOrNull { it.id == id } }
        val nextStack = if (s.top.id == RouteId.S07) {
            val curIdx = FocusGraph.rowIndex(s.top.focus.node) ?: 0
            val retainedIdx = nextRecents.indexOfFirst { it.id == s.top.focus.item }
            val clampedIdx = if (retainedIdx >= 0) retainedIdx else curIdx.coerceIn(0, (nextRecents.size - 1).coerceAtLeast(0))
            val nextItem = nextRecents.getOrNull(clampedIdx)?.id
            s.stack.dropLast(1) + s.top.copy(focus = FocusId(RouteId.S07, FocusGraph.rowNode(clampedIdx), nextItem))
        } else s.stack
        val base = s.copy(stack = nextStack, layout = if (s.draftLayout == null) updated else s.layout)
        val (persisting, reqId) = beginPersist(base, updated)
        return Transition(persisting, listOf(Effect.Persist(updated, reqId)))
    }

    fun recentItems(s: UiState): List<Item> {
        val byId = s.items.associateBy { it.id }
        return s.activeLayout.currentProfile().recent.mapNotNull { byId[it] }
    }

    private fun beginPersist(s: UiState, updated: Layout): Pair<UiState, Long> {
        val reqId = s.nextRequestId
        return s.copy(
            draftLayout = updated,
            saveInFlightRequestId = reqId,
            latestPersistRequestId = reqId,
            nextRequestId = reqId + 1
        ) to reqId
    }

    private fun availableItemIdsOrNull(s: UiState): Set<ItemId>? {
        if (!s.catalogLoaded && s.items.isEmpty()) return null
        val ids = LinkedHashSet<ItemId>()
        for (item in s.items) {
            if (item.available) ids.add(item.id)
        }
        for (folder in s.activeLayout.currentProfile().folders) {
            ids.add(folder.itemId)
        }
        return ids
    }

    private fun openRoute(s: UiState, routeId: String, focusNode: String): Transition =
        Transition(s.copy(stack = s.stack + Frame(routeId, FocusId(routeId, focusNode))))

    private fun openSheet(s: UiState, titleKey: String, providerKey: String, targetId: ItemId): Transition =
        Transition(
            s.copy(
                stack = s.stack + Frame(RouteId.S13, FocusId(RouteId.S13, "open")),
                sheetTitleKey = titleKey,
                sheetProviderKey = providerKey,
                sheetTargetId = targetId
            )
        )

    private fun openConfirm(s: UiState, req: ConfirmRequest): Transition =
        Transition(
            s.copy(
                stack = s.stack + Frame(RouteId.S25b, FocusId(RouteId.S25b, "cancel")),
                confirmRequest = req
            )
        )

    private fun replaceTop(s: UiState, frame: Frame): UiState {
        if (s.stack.isEmpty()) return s.copy(stack = listOf(frame))
        return s.copy(stack = s.stack.dropLast(1) + frame)
    }

    private fun onCoverPoolUpdated(s: UiState, snapshot: CoverPoolSnapshot, nowMs: Long): Transition {
        val rot = s.coverRotation
        val profileId = s.activeLayout.activeProfile
        val locale = s.activeLayout.locale
        if (snapshot.cacheEpoch < rot.activeCacheEpoch) return Transition(s)
        if (snapshot.profileId != profileId) return Transition(s)
        if (snapshot.locale != locale) return Transition(s)

        val epochAdvanced = snapshot.cacheEpoch > rot.activeCacheEpoch
        val basePools = if (epochAdvanced) {
            rot.pools.filterValues { it.cacheEpoch >= snapshot.cacheEpoch }
        } else {
            rot.pools
        }
        val key = CoverCursorKey(snapshot.profileId, snapshot.provider)
        val nextPools = basePools + (key to snapshot)

        val entries = snapshot.entries
        val readyIndices = entries.indices.filter { entries[it].ready }
        val existingCursor = rot.cursors[key]
        val nextCursor = when {
            entries.isEmpty() || readyIndices.isEmpty() -> existingCursor
            existingCursor?.selectedId != null -> {
                val matchingIdx = entries.indexOfFirst { it.id == existingCursor.selectedId }
                if (matchingIdx >= 0 && entries[matchingIdx].ready) {
                    CoverCursor(existingCursor.selectedId, matchingIdx)
                } else {
                    val anchor = if (matchingIdx >= 0) matchingIdx else existingCursor.lastIndex
                    val fallbackIdx = nearestReadyIndex(readyIndices, anchor)
                    CoverCursor(entries[fallbackIdx].id, fallbackIdx)
                }
            }
            else -> {
                val firstIdx = readyIndices.first()
                CoverCursor(entries[firstIdx].id, firstIdx)
            }
        }
        val nextCursors = if (nextCursor != null) rot.cursors + (key to nextCursor) else rot.cursors

        val activeProvider = rot.activeProvider ?: s.heroKey?.let { CoverProviderKind.forAppKey(it) }
        val isActivePool = snapshot.provider == activeProvider
        val regionChanged = isActivePool && snapshot.region != rot.activeRegion

        var updatedRot = rot.copy(
            cursors = nextCursors,
            pools = nextPools,
            activeCacheEpoch = if (epochAdvanced) snapshot.cacheEpoch else rot.activeCacheEpoch,
            activeRegion = if (isActivePool) snapshot.region else rot.activeRegion,
            shownEntryId = if (epochAdvanced || regionChanged) null else rot.shownEntryId,
            shownContentVersion = if (epochAdvanced || regionChanged) null else rot.shownContentVersion,
            shownAtMs = if (epochAdvanced || regionChanged) null else rot.shownAtMs,
            stepDue = if (epochAdvanced || regionChanged) false else rot.stepDue,
            timerArmedGeneration = if (epochAdvanced || regionChanged) 0L else rot.timerArmedGeneration,
            timerArmedEntryId = if (epochAdvanced || regionChanged) null else rot.timerArmedEntryId,
            timerArmedDueAtMs = if (epochAdvanced || regionChanged) null else rot.timerArmedDueAtMs,
            generation = if (epochAdvanced || regionChanged) rot.generation + 1L else rot.generation
        )

        if (!isActivePool || !isCoverRotationEligible(s)) {
            return Transition(s.copy(coverRotation = updatedRot))
        }

        val selectedEntry = nextCursor?.selectedId?.let { id ->
            entries.firstOrNull { it.id == id && it.ready }
        }
        if (entries.size <= 1 || selectedEntry == null) {
            updatedRot = updatedRot.copy(
                stepDue = false,
                generation = if (updatedRot.timerArmedGeneration != 0L) updatedRot.generation + 1L else updatedRot.generation,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null
            )
            return Transition(s.copy(coverRotation = updatedRot))
        }

        if (readyIndices.size == 1) {
            updatedRot = updatedRot.copy(
                generation = if (updatedRot.timerArmedGeneration != 0L) updatedRot.generation + 1L else updatedRot.generation,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null
            )
            return Transition(s.copy(coverRotation = updatedRot))
        }

        // entries.size >= 2 && readyIndices.size >= 2 && selectedEntry != null
        val effects = mutableListOf<Effect>()
        val curIdx = entries.indexOfFirst { it.id == selectedEntry.id }
        if (updatedRot.stepDue) {
            val nextIdx = nextReadyIndexCyclic(entries.size, curIdx, readyIndices)
            val advancedCursor = CoverCursor(entries[nextIdx].id, nextIdx)
            updatedRot = updatedRot.copy(
                cursors = updatedRot.cursors + (key to advancedCursor),
                shownEntryId = null,
                shownContentVersion = null,
                shownAtMs = null,
                stepDue = false,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null,
                generation = updatedRot.generation + 1L
            )
        } else if (updatedRot.shownAtMs != null &&
            updatedRot.shownEntryId == selectedEntry.id &&
            updatedRot.shownContentVersion == selectedEntry.contentVersion
        ) {
            val shownAt = updatedRot.shownAtMs!!
            val elapsed = (nowMs - shownAt).coerceAtLeast(0L)
            if (elapsed >= COVER_ROTATION_MS) {
                val nextIdx = nextReadyIndexCyclic(entries.size, curIdx, readyIndices)
                val advancedCursor = CoverCursor(entries[nextIdx].id, nextIdx)
                updatedRot = updatedRot.copy(
                    cursors = updatedRot.cursors + (key to advancedCursor),
                    shownEntryId = null,
                    shownContentVersion = null,
                    shownAtMs = null,
                    stepDue = false,
                    timerArmedGeneration = 0L,
                    timerArmedEntryId = null,
                    timerArmedDueAtMs = null,
                    generation = updatedRot.generation + 1L
                )
            } else {
                val alreadyArmedForSame = updatedRot.timerArmedGeneration == updatedRot.generation &&
                    updatedRot.timerArmedEntryId == selectedEntry.id
                if (!alreadyArmedForSame) {
                    val remaining = COVER_ROTATION_MS - elapsed
                    updatedRot = updatedRot.copy(
                        timerArmedGeneration = updatedRot.generation,
                        timerArmedEntryId = selectedEntry.id,
                        timerArmedDueAtMs = nowMs + remaining
                    )
                    effects.add(Effect.ScheduleCoverRotation(updatedRot.generation, remaining))
                }
            }
        } else if (updatedRot.shownEntryId != null &&
            (updatedRot.shownEntryId != selectedEntry.id || updatedRot.shownContentVersion != selectedEntry.contentVersion)
        ) {
            updatedRot = updatedRot.copy(
                shownAtMs = null,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null,
                generation = updatedRot.generation + 1L
            )
        }

        return Transition(s.copy(coverRotation = updatedRot), effects)
    }

    private fun onCoverFrameVisible(
        s: UiState,
        generation: Long,
        entryId: String,
        contentVersion: String,
        nowMs: Long
    ): Transition {
        if (!isCoverRotationEligible(s)) return Transition(s)
        val rot = s.coverRotation
        if (generation != rot.generation) return Transition(s)
        val profileId = s.activeLayout.activeProfile
        val provider = rot.activeProvider ?: s.heroKey?.let { CoverProviderKind.forAppKey(it) } ?: return Transition(s)
        val cursor = rot.cursorFor(profileId, provider) ?: return Transition(s)
        if (cursor.selectedId != entryId) return Transition(s)

        val pool = rot.poolFor(profileId, provider)?.takeIf {
            it.locale == s.activeLayout.locale && it.cacheEpoch == rot.activeCacheEpoch
        } ?: return Transition(s)
        val entry = pool.entries.firstOrNull { it.id == entryId && it.ready } ?: return Transition(s)
        if (entry.contentVersion != contentVersion) return Transition(s)

        if (rot.shownEntryId == entryId && rot.shownContentVersion == contentVersion && rot.shownAtMs != null) {
            return Transition(s)
        }

        val readyCount = pool.entries.count { it.ready }
        if (readyCount >= 2) {
            val updatedRot = rot.copy(
                shownEntryId = entryId,
                shownContentVersion = contentVersion,
                shownAtMs = nowMs,
                timerArmedGeneration = generation,
                timerArmedEntryId = entryId,
                timerArmedDueAtMs = nowMs + COVER_ROTATION_MS
            )
            return Transition(
                s.copy(coverRotation = updatedRot),
                listOf(Effect.ScheduleCoverRotation(generation, COVER_ROTATION_MS))
            )
        }

        val updatedRot = rot.copy(
            shownEntryId = entryId,
            shownContentVersion = contentVersion,
            shownAtMs = nowMs,
            timerArmedGeneration = 0L,
            timerArmedEntryId = null,
            timerArmedDueAtMs = null
        )
        return Transition(s.copy(coverRotation = updatedRot))
    }

    private fun onCoverRotationTick(s: UiState, generation: Long, nowMs: Long): Transition {
        if (!isCoverRotationEligible(s)) return Transition(s)
        val rot = s.coverRotation
        if (generation != rot.generation || rot.timerArmedGeneration != generation) return Transition(s)
        val profileId = s.activeLayout.activeProfile
        val provider = rot.activeProvider ?: s.heroKey?.let { CoverProviderKind.forAppKey(it) } ?: return Transition(s)
        val cursorKey = CoverCursorKey(profileId, provider)
        val cursor = rot.cursors[cursorKey]
        val pool = rot.pools[cursorKey]?.takeIf {
            it.locale == s.activeLayout.locale && it.cacheEpoch == rot.activeCacheEpoch
        }

        if (pool != null && pool.entries.size >= 2) {
            val readyIndices = pool.entries.indices.filter { pool.entries[it].ready }
            if (readyIndices.size >= 2 && cursor?.selectedId != null) {
                val curIdx = pool.entries.indexOfFirst { it.id == cursor.selectedId }
                    .takeIf { it >= 0 }
                    ?: cursor.lastIndex.coerceIn(0, pool.entries.lastIndex)
                val nextIdx = nextReadyIndexCyclic(pool.entries.size, curIdx, readyIndices)
                val updatedRot = rot.copy(
                    cursors = rot.cursors + (cursorKey to CoverCursor(pool.entries[nextIdx].id, nextIdx)),
                    shownEntryId = null,
                    shownContentVersion = null,
                    shownAtMs = null,
                    stepDue = false,
                    timerArmedGeneration = 0L,
                    timerArmedEntryId = null,
                    timerArmedDueAtMs = null,
                    generation = rot.generation + 1L
                )
                return Transition(s.copy(coverRotation = updatedRot))
            }
            val updatedRot = rot.copy(
                stepDue = true,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null
            )
            return Transition(s.copy(coverRotation = updatedRot))
        }

        val updatedRot = rot.copy(
            stepDue = false,
            timerArmedGeneration = 0L,
            timerArmedEntryId = null,
            timerArmedDueAtMs = null
        )
        return Transition(s.copy(coverRotation = updatedRot))
    }

    private fun isCoverRotationEligible(s: UiState): Boolean {
        if (s.top.id != RouteId.S02) return false
        if (!s.isResumed || !s.isVisible) return false
        if (s.pending != null) return false
        if (s.heroSettling) return false
        if (s.tileEditMode) return false
        if (s.receiverStatus.state in RECEIVER_SESSION_STATES) return false
        val dockIdx = FocusGraph.dockIndex(s.top.focus.node) ?: return false
        val heroKey = s.heroKey ?: return false
        if (s.activeLayout.currentProfile().pins.getOrNull(dockIdx)?.raw != heroKey) return false
        return CoverProviderKind.forAppKey(heroKey) != null
    }

    private fun finalizeCoverRotation(prev: UiState, action: Action, transition: Transition): Transition {
        val rawNext = transition.next
        val nextHeroSettling = when {
            transition.effects.any { it is Effect.ScheduleHero } -> true
            action is Action.HeroReady &&
                action.revision == prev.heroRevision &&
                (prev.top.id == RouteId.S02 || prev.top.id == RouteId.S03) -> false
            transition.effects.any { it is Effect.CancelWork } -> false
            rawNext.top.id != RouteId.S02 && rawNext.top.id != RouteId.S03 -> false
            rawNext.heroRevision != prev.heroRevision -> false
            else -> rawNext.heroSettling
        }
        val stateWithSettling = if (nextHeroSettling != rawNext.heroSettling) {
            rawNext.copy(heroSettling = nextHeroSettling)
        } else {
            rawNext
        }

        val prevProfile = prev.activeLayout.activeProfile
        val nextProfile = stateWithSettling.activeLayout.activeProfile
        val profileChanged = nextProfile != prevProfile

        val prevLocale = prev.activeLayout.locale
        val nextLocale = stateWithSettling.activeLayout.locale
        val localeChanged = nextLocale != prevLocale

        var rot = stateWithSettling.coverRotation
        val prevRot = prev.coverRotation

        if (profileChanged) {
            rot = rot.copy(
                lastSettledProfileId = null,
                lastSettledItemId = null,
                activeProfileId = nextProfile,
                activeLocale = nextLocale,
                shownEntryId = null,
                shownContentVersion = null,
                shownAtMs = null,
                stepDue = false,
                pausedOnSameTile = false,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null,
                generation = if (rot.generation == prevRot.generation) rot.generation + 1L else rot.generation
            )
        }

        if (localeChanged) {
            rot = rot.copy(
                pools = rot.pools.filterValues { it.locale == nextLocale },
                activeLocale = nextLocale,
                shownEntryId = null,
                shownContentVersion = null,
                shownAtMs = null,
                stepDue = false,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null,
                generation = if (rot.generation == prevRot.generation) rot.generation + 1L else rot.generation
            )
        }

        val prevEligible = isCoverRotationEligible(prev)
        val nextEligible = isCoverRotationEligible(stateWithSettling)
        val nextProvider = stateWithSettling.heroKey?.let { CoverProviderKind.forAppKey(it) }

        if (prevEligible && !nextEligible) {
            val sameTilePause = !profileChanged &&
                !localeChanged &&
                !nextHeroSettling &&
                nextProvider == prevRot.activeProvider &&
                stateWithSettling.heroKey == prev.heroKey
            rot = rot.copy(
                shownAtMs = null,
                stepDue = false,
                pausedOnSameTile = sameTilePause,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null,
                generation = if (rot.generation == prevRot.generation) rot.generation + 1L else rot.generation
            )
        } else if (!prevEligible && nextEligible) {
            rot = rot.copy(
                activeProfileId = nextProfile,
                activeItemId = stateWithSettling.heroKey?.let(::ItemId),
                activeProvider = nextProvider,
                activeLocale = nextLocale,
                shownEntryId = null,
                shownContentVersion = null,
                shownAtMs = null,
                pausedOnSameTile = false,
                timerArmedGeneration = 0L,
                timerArmedEntryId = null,
                timerArmedDueAtMs = null,
                generation = if (rot.generation == prevRot.generation) rot.generation + 1L else rot.generation
            )
        }

        val finalState = if (rot != stateWithSettling.coverRotation) {
            stateWithSettling.copy(coverRotation = rot)
        } else {
            stateWithSettling
        }

        val hadArmedTimer = prevRot.timerArmedGeneration != 0L
        val hasCancelWork = transition.effects.any { it is Effect.CancelWork }
        val hasSchedule = transition.effects.any { it is Effect.ScheduleCoverRotation }
        val hasCancelRotation = transition.effects.any { it is Effect.CancelCoverRotation }
        val nextDisarmed = finalState.coverRotation.timerArmedGeneration == 0L
        val effects = if (hadArmedTimer && !hasCancelWork && !hasSchedule && !hasCancelRotation && (nextDisarmed || !nextEligible)) {
            transition.effects + Effect.CancelCoverRotation
        } else {
            transition.effects
        }

        return if (finalState === transition.next && effects === transition.effects) {
            transition
        } else {
            Transition(finalState, effects)
        }
    }

    private fun nextReadyIndexCyclic(size: Int, curIdx: Int, readyIndices: List<Int>): Int {
        val readySet = readyIndices.toSet()
        for (offset in 1..size) {
            val candidate = (curIdx + offset) % size
            if (candidate in readySet) return candidate
        }
        return readyIndices.first()
    }

    private fun nearestReadyIndex(readyIndices: List<Int>, anchor: Int): Int =
        readyIndices.minWithOrNull(compareBy<Int> { kotlin.math.abs(it - anchor) }.thenBy { it }) ?: readyIndices.first()

    private fun isIdleEligible(s: UiState): Boolean {
        val topId = s.top.id
        if (topId != RouteId.S02 && topId != RouteId.S04) return false
        if (!s.isResumed || !s.isVisible) return false
        if (s.receiverStatus.state == ReceiverConnectionState.STREAMING) return false
        if (s.receiverStatus.state == ReceiverConnectionState.CONNECTING) return false
        if (s.receiverStatus.state == ReceiverConnectionState.PAIRING) return false
        if (s.activeLayout.appearance.idleSeconds <= 0) return false
        return true
    }

    private fun s11ValuesCount(s: UiState): Int = when (s.settingsDetailRow) {
        0 -> 2 // RU, DE
        1 -> Layout.BUILTIN_WALLPAPERS.size + 4 // 4 wallpapers + Start + Aerial category + Idle timer + Import
        2 -> s.activeLayout.currentProfile().hidden.size
        7 -> 1 + utilityItems(s).size
        8 -> 1 // Avatar picker button
        9 -> 3 // Built-in Inter / Load from fonts folder / Pick file
        10 -> 2 // Refresh network status / Open Fire TV Network Settings
        11 -> 1 // Open Fire TV Controllers & Bluetooth
        12 -> 2 // Open AirPlay Receiver S14 / Refresh receiver status
        13 -> 6 // TMDB, YouTube, Music toggles / Import / Refresh / Clear Cache
        else -> 0
    }

    fun utilityItems(s: UiState): List<Item> =
        s.items.filter { CatalogClassifier.isUtility(it) && it.id != ItemId.LOCAL_RECOVERY }

    fun libraryItems(s: UiState): List<Item> {
        val profile = s.activeLayout.currentProfile()
        val hidden = profile.hidden.toSet()
        val folderItems = profile.folders.map { f ->
            Item(
                id = f.itemId,
                name = f.title,
                packageName = null,
                available = true,
                iconKey = "folder",
                category = ItemCategory.FOLDER,
                styleKey = "purple"
            )
        }
        val base = s.items.filter {
            it.id !in hidden && !CatalogClassifier.isSuppressed(it) && !CatalogClassifier.isUtility(it)
        }
        val existingIds = base.map { it.id }.toSet()
        val combined = base + folderItems.filter { it.id !in hidden && it.id !in existingIds }
        val order = profile.appOrder
        if (order.isEmpty()) return combined
        val byId = combined.associateBy { it.id }
        val ordered = ArrayList<Item>(combined.size)
        val placed = HashSet<ItemId>(combined.size)
        for (id in order) {
            val item = byId[id]
            if (item != null && placed.add(id)) {
                ordered.add(item)
            }
        }
        for (item in combined) {
            if (placed.add(item.id)) {
                ordered.add(item)
            }
        }
        return ordered
    }

    fun searchResults(s: UiState): List<Item> {
        val hidden = s.activeLayout.currentProfile().hidden.toSet()
        return searchIndex.search(s.items, hidden, s.searchQuery, s.activeLayout.locale).take(6)
    }

    private fun searchResultsCount(s: UiState): Int {
        return if (s.searchMode == SearchMode.SEARCH) {
            (searchResults(s).size + 1).coerceAtMost(7) // +1 for "В браузере..."
        } else {
            1 // Save preview row
        }
    }

    fun menuOptionsForS05(s: UiState): List<S05Option> {
        val arg = s.top.argument.orEmpty()
        val rawItem = arg.substringBefore('|')
        if (rawItem.isEmpty()) return listOf(S05Option.ADD)
        val itemId = ItemId(rawItem)
        return when (itemId) {
            ItemId.LOCAL_SETTINGS -> listOf(S05Option.MOVE, S05Option.TO_FOLDER, S05Option.REPLACE, S05Option.APP_INFO)
            ItemId.LOCAL_YT_MUSIC -> listOf(S05Option.MOVE, S05Option.TO_FOLDER, S05Option.HIDE, S05Option.YT_MUSIC_MODE)
            else -> listOf(S05Option.MOVE, S05Option.TO_FOLDER, S05Option.HIDE, S05Option.APP_INFO)
        }
    }

    enum class S05Option {
        ADD,
        MOVE,
        TO_FOLDER,
        HIDE,
        REPLACE,
        APP_INFO,
        YT_MUSIC_MODE
    }

    private fun connectWatchdogMs(s: UiState): Long =
        if (s.capabilities.receiverIpcAvailable) LIVE_IPC_CONNECT_WATCHDOG_MS else CONNECT_TIMEOUT_MS

    companion object {
        const val HERO_SETTLE_MS = 300L
        const val COVER_ROTATION_MS = 9_000L
        const val LAUNCH_TIMEOUT_MS = 2500L
        const val PACKAGE_COALESCE_MS = 250L
        const val WALLPAPER_CYCLE_MS = 60_000L
        val IDLE_SECONDS_OPTIONS = listOf(120, 180, 300, 600, 0)
        const val STARTUP_LOOP_WINDOW_MS = 60_000L
        const val PROJECTIVY_PACKAGE = "com.spocky.projengmenu"

        const val START_TIMEOUT_MS = 10_000L
        const val PAIRING_TIMEOUT_MS = 60_000L
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val LIVE_IPC_CONNECT_WATCHDOG_MS = 50_000L
        const val STREAM_BAR_HIDE_MS = 3_000L
        const val SESSION_RETURN_GRACE_MS = 1_500L

        private const val S05B_VISIBLE_ROWS = 4
        private const val S05C_ROW_COUNT = 2
        private const val S09_ROW_COUNT = 6
        private const val S09_VISIBLE_ROWS = 5
        private const val S11_ROW_COUNT = 14
        private val S10B_ROWS = arrayOf(
            intArrayOf(0, 1, 8, 9),
            intArrayOf(2, 3, 4, 5, 6, 7),
            intArrayOf(10, 11, 12, 13, 14, 15)
        )
        private const val S11_VISIBLE_ROWS = 8
        private const val S12_ROW_COUNT = 6
        private const val S14_ROW_COUNT = 3
        private const val S25_ROW_COUNT = 3

        private val RECEIVER_SESSION_STATES = setOf(
            ReceiverConnectionState.PAIRING,
            ReceiverConnectionState.CONNECTING,
            ReceiverConnectionState.STREAMING
        )
        private val RECEIVER_ACTIVE_STATES = setOf(
            ReceiverConnectionState.STARTING,
            ReceiverConnectionState.ADVERTISED,
            ReceiverConnectionState.PAIRING,
            ReceiverConnectionState.CONNECTING,
            ReceiverConnectionState.STREAMING
        )
    }
}
