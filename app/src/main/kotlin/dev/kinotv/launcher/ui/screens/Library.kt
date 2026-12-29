package dev.kinotv.launcher.ui.screens

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.StageMath
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.ui.Motion
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.DockView
import dev.kinotv.launcher.ui.widgets.TileView
import dev.kinotv.launcher.ui.widgets.bindArtwork
import java.util.concurrent.atomic.AtomicLong

private class LibraryContentKey(
    val profileId: String,
    val libItems: List<Item>,
    val firstRow: Int,
    val largeText: Boolean,
    val scale: Float,
    val isReorder: Boolean,
    val folderAssignId: String?,
    val pinAssignSlot: Int?,
    val tileEditMode: Boolean
) {
    fun sameContent(other: LibraryContentKey): Boolean =
        profileId == other.profileId && libItems == other.libItems &&
            firstRow == other.firstRow && largeText == other.largeText &&
            scale == other.scale && isReorder == other.isReorder &&
            folderAssignId == other.folderAssignId && pinAssignSlot == other.pinAssignSlot &&
            tileEditMode == other.tileEditMode
}

/**
 * S04 shares Home's six pinned tiles as its top row, with the remaining app grid below.
 * Normal browsing keeps six columns aligned to the dock; 125% text keeps the larger five-column
 * accessibility layout. Assignment and reorder retain the complete item list.
 * Uses GPU scaleX/scaleY focus animation (zero per-frame requestLayout), LibraryContentKey memoization,
 * icon-only tiles, async AppIconLoader, and suppressVisualFocus when behind modals.
 */
class Library(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val iconLoader: AppIconLoader,
    private val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>,
    private val dock: DockView
) {
    private val title = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val emptyText = ClockView.LabelView(context).apply { fontWeight = 500; textSizeVirtual = 40f; centered = true }
    val emptyBtn = TileView(context).apply { isButton = true; cornerRadiusVirtual = 26f; textSizeVirtual = 32f }
    val actionsBtn = TileView(context).apply {
        isButton = true
        cornerRadiusVirtual = 24f
        textSizeVirtual = 24f
        bgColor = Theme.BUTTON
    }

    private val maxPool = 30
    private val cells: List<TileView> = List(maxPool) { TileView(context) }
    private val labels: List<ClockView.LabelView> = List(maxPool) { ClockView.LabelView(context).apply { centered = true } }
    private val bindSeq = AtomicLong(1L)
    private var contentKey: LibraryContentKey? = null
    private var lastFocusedSlot = -1
    private var lastFocusedItemIdx = -1
    private var lastFirstRow = -1
    private var lastRowStepPx = 255f
    private var lastShowPinnedDock = true
    private var lastWindowStartRow = 0
    private var lastReorderCenters: Map<ItemId, Pair<Float, Float>>? = null
    private var slideAnimator: ValueAnimator? = null
    private val slideStartX = FloatArray(maxPool)
    private val slideStartY = FloatArray(maxPool)
    private val scrollSpring = dev.kinotv.launcher.ui.SpringValue(0f)
    private val scrollFrames = dev.kinotv.launcher.ui.SpringFrames(
        maxDurationMs = 650L,
        finish = {
            scrollSpring.reset(0f)
            applyScrollOffsets()
            stage.invalidate()
        },
        update = { dt ->
            val active = scrollSpring.advance(dt)
            applyScrollOffsets()
            stage.invalidate()
            active
        }
    )
    private var attached = false

    private fun applyScrollOffsets() {
        val scrollOffset = scrollSpring.position
        for (slot in 0 until maxPool) {
            val cell = cells[slot]
            val label = labels[slot]
            if (cell.visibility == View.VISIBLE) {
                cell.translationY = slideStartY[slot] * currentSlideRem + scrollOffset
            }
            if (label.visibility == View.VISIBLE) {
                label.translationY = scrollOffset
            }
        }
        if (lastShowPinnedDock) {
            dock.applyLibraryScrollY((-lastFirstRow.coerceAtLeast(0) * lastRowStepPx) + scrollOffset)
        }
    }

    private var currentSlideRem = 0f

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(title, "title", 96, 226, 1650, 48, zOrder = 2f)
        stage.addNode(actionsBtn, FocusGraph.TILE_EDIT_ACTIONS, 1574, 224, 296, 48, zOrder = 4f)
        stage.addNode(emptyText, "emptyText", 360, 440, 1200, 72, zOrder = 3f)
        stage.addNode(emptyBtn, "settings", 760, 540, 400, 88, zOrder = 4f)
        for (i in 0 until maxPool) {
            stage.addNode(cells[i], "cell$i", 90, 280, 250, 150, zOrder = 4f)
            stage.addNode(labels[i], "label$i", 76, 451, 278, 44, zOrder = 3f)
        }
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        title.visibility = v
        actionsBtn.visibility = v
        emptyText.visibility = v
        emptyBtn.visibility = v
        cells.forEach { it.visibility = v }
        labels.forEach { it.visibility = v }
        dock.setVisible(visible, showPeeks = false)
        if (!visible) {
            cancelAnimations()
            contentKey = null
            lastFocusedSlot = -1
            lastFocusedItemIdx = -1
            lastFirstRow = -1
            lastWindowStartRow = 0
            lastReorderCenters = null
        }
    }

    fun allViews(): List<View> = buildList {
        add(title)
        add(actionsBtn)
        add(emptyText)
        add(emptyBtn)
        addAll(dock.allViews())
        addAll(cells)
        addAll(labels)
    }

    fun focusedTile(state: UiState): TileView? {
        if (state.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS) return actionsBtn
        FocusGraph.dockIndex(state.top.focus.node)?.let { return dock.focusedTile(it) }
        if (state.top.focus.node == "settings") return emptyBtn
        val cols = state.libraryColumns()
        val windowStartIdx = lastWindowStartRow.coerceAtLeast(0) * cols
        val focusedIdx = FocusGraph.cellIndex(state.top.focus.node) ?: return null
        val slot = focusedIdx - windowStartIdx
        return cells.getOrNull(slot)
    }

    fun allCells(): List<TileView> = cells

    fun cancelAnimations() {
        slideAnimator?.cancel()
        slideAnimator = null
        scrollFrames.stop()
        scrollSpring.reset(0f)
        currentSlideRem = 0f
        lastFirstRow = -1
        lastReorderCenters = null
        for (s in 0 until maxPool) {
            slideStartX[s] = 0f
            slideStartY[s] = 0f
            val cell = cells[s]
            cell.animate().cancel()
            cell.translationX = 0f
            cell.translationY = 0f
            cell.resetPressImmediate()
            val label = labels[s]
            label.animate().cancel()
            label.translationY = 0f
            label.alpha = 1f
        }
        dock.cancelAnimations()
        actionsBtn.resetPressImmediate()
        emptyBtn.resetPressImmediate()
    }

    fun bind(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        libItems: List<Item>,
        appearance: Appearance,
        scale: Float,
        heroBitmap: android.graphics.Bitmap?,
        snap: Boolean = false,
        suppressVisualFocus: Boolean = false
    ) {
        val isReorder = state.top.id == RouteId.S06a && (state.reorderOrigin == RouteId.S04 || state.reorderUnifiedView)
        val displayedItems = state.libraryGridItems(libItems)
        val assignmentMode = state.pinAssignSlot != null || state.folderAssignId != null
        val showPinnedDock = !assignmentMode
        val showEditActions = state.tileEditMode && !isReorder && !assignmentMode && !suppressVisualFocus
        val actionsFocused = showEditActions && state.top.focus.node == FocusGraph.TILE_EDIT_ACTIONS
        val showModeTitle = isReorder || assignmentMode || state.tileEditMode
        title.visibility = if (showModeTitle) View.VISIBLE else View.GONE
        if (isReorder) {
            actionsBtn.visibility = View.GONE
            stage.updateNodeRect(title, 96, 224, 1650, 38, zOrder = 2f)
            title.text = str("reorder_hint_unified")
            title.textSizeVirtual = 24f
            title.fontWeight = 500
            title.color = Theme.TEXT_PRIMARY
        } else if (showEditActions) {
            stage.updateNodeRect(title, 96, 228, 1440, 40, zOrder = 2f)
            title.text = str("tile_edit_mode_hint")
            title.textSizeVirtual = 25f
            title.fontWeight = 500
            title.color = Theme.TEXT_PRIMARY
            actionsBtn.visibility = View.VISIBLE
            actionsBtn.title = str("folder_actions_btn")
            actionsBtn.bgColor = Theme.BUTTON
            actionsBtn.tileFocused = actionsFocused
            actionsBtn.stageScale = scale
            actionsBtn.highContrast = appearance.highContrast
            actionsBtn.reduceTransparency = appearance.reduceTransparency
            actionsBtn.reduceMotion = appearance.reduceMotion
            actionsBtn.contentDescription = str("folder_actions_btn")
        } else {
            actionsBtn.visibility = View.GONE
            stage.updateNodeRect(title, 96, 226, 1650, 48, zOrder = 2f)
            title.text = when {
                state.folderAssignId != null -> str("library_title_add_to_folder")
                state.pinAssignSlot != null -> str("library_title_assign")
                state.tileEditMode -> "${str("library_title")} · ${str("control_manage_tiles")}"
                else -> str("library_title")
            }
            title.textSizeVirtual = 60f
            title.fontWeight = 700
            title.color = Theme.TEXT_PRIMARY
        }
        title.stageScale = scale

        if (showPinnedDock) {
            val dockFocusSlot = if (isReorder) FocusGraph.dockIndex(state.top.focus.node) ?: -1 else -1
            dock.setVisible(true, showPeeks = false)
            dock.bind(
                state = state,
                pins = state.activeLayout.currentProfile().pins,
                itemsById = itemsById,
                libraryItems = libItems,
                focusedSlot = dockFocusSlot,
                appearance = appearance,
                systemAnimatorScale = state.capabilities.systemAnimatorScale,
                reorderMode = isReorder,
                emptyLabel = str("tile_add"),
                scale = scale,
                heroBitmap = heroBitmap,
                snap = snap,
                suppressVisualFocus = suppressVisualFocus || dockFocusSlot < 0,
                showUpChevron = false,
                libraryMode = true
            )
        } else {
            // Full-catalog assignment flows keep their original item list without
            // repeating pinned apps in a second row under the shared dock.
            dock.setVisible(false)
        }

        if (displayedItems.isEmpty()) {
            contentKey = null
            slideAnimator?.cancel()
            slideAnimator = null
            lastReorderCenters = null
            cells.forEach { it.visibility = View.GONE }
            labels.forEach { it.visibility = View.GONE }
            emptyText.visibility = View.VISIBLE
            emptyText.text = str(if (!assignmentMode) "library_all_pinned" else "library_empty")
            emptyText.stageScale = scale
            emptyBtn.visibility = if (assignmentMode) View.VISIBLE else View.GONE
            if (emptyBtn.visibility != View.VISIBLE) return
            emptyBtn.title = str("tile_settings")
            emptyBtn.bgColor = Theme.BUTTON
            emptyBtn.tileFocused = !suppressVisualFocus
            emptyBtn.stageScale = scale
            emptyBtn.highContrast = appearance.highContrast
            emptyBtn.reduceTransparency = appearance.reduceTransparency
            emptyBtn.reduceMotion = appearance.reduceMotion
            return
        }

        emptyText.visibility = View.GONE
        emptyBtn.visibility = View.GONE

        val largeText = state.isLargeText()
        val cols = state.libraryColumns()
        val rowStep = if (largeText) 272f else 255f
        val firstRow = state.top.firstRow.coerceAtLeast(0)
        val prevFirstRow = lastFirstRow
        val windowStartRow = (firstRow - 1).coerceAtLeast(0)
        val windowStartIdx = windowStartRow * cols
        val focusedIdx = FocusGraph.cellIndex(state.top.focus.node)
        val effectiveFocusedSlot = if (suppressVisualFocus || actionsFocused || focusedIdx == null) -1 else (focusedIdx - windowStartIdx)
        val oldSlot = lastFocusedSlot
        val oldItemIdx = lastFocusedItemIdx
        val itemIdxChanged = oldItemIdx != (if (suppressVisualFocus || actionsFocused) -1 else (focusedIdx ?: -1))
        val slotChanged = oldSlot != effectiveFocusedSlot || itemIdxChanged
        lastFocusedSlot = effectiveFocusedSlot
        lastFocusedItemIdx = if (suppressVisualFocus || actionsFocused) -1 else (focusedIdx ?: -1)
        lastWindowStartRow = windowStartRow
        lastRowStepPx = rowStep * scale
        lastShowPinnedDock = showPinnedDock
        val sysScale = state.capabilities.systemAnimatorScale

        if (prevFirstRow >= 0 && firstRow != prevFirstRow) {
            if (!snap && !appearance.reduceMotion && sysScale > 0f) {
                val deltaPx = (firstRow - prevFirstRow) * rowStep * scale
                scrollSpring.reset(scrollSpring.position + deltaPx)
                scrollSpring.retarget(0f, Motion.LIBRARY_SCROLL_OMEGA, Motion.LIBRARY_SCROLL_DAMPING)
                scrollFrames.start(sysScale)
            } else {
                scrollFrames.stop()
                scrollSpring.reset(0f)
            }
        } else if (snap || appearance.reduceMotion || sysScale <= 0f) {
            scrollFrames.stop()
            scrollSpring.reset(0f)
        }
        lastFirstRow = firstRow
        val isScrolling = scrollSpring.position != 0f || scrollSpring.velocity != 0f

        val nextKey = LibraryContentKey(
            profileId = state.activeLayout.currentProfile().id,
            libItems = displayedItems,
            firstRow = firstRow,
            largeText = largeText,
            scale = scale,
            isReorder = isReorder,
            folderAssignId = state.folderAssignId,
            pinAssignSlot = state.pinAssignSlot,
            tileEditMode = state.tileEditMode
        )
        val rebindContent = contentKey?.sameContent(nextKey) != true
        contentKey = nextKey

        val prevCenters = lastReorderCenters
        val currentCenters = if (isReorder) HashMap<ItemId, Pair<Float, Float>>(maxPool + 6) else null
        if (currentCenters != null && showPinnedDock) {
            val pins = state.activeLayout.currentProfile().pins
            for (p in pins.indices) {
                val pinId = pins[p] ?: continue
                currentCenters[pinId] = DockView.CENTERS_X[p].toFloat() to DockView.LIBRARY_CENTER_Y.toFloat()
            }
        }
        var anySlideMoved = false
        for (s in 0 until maxPool) {
            slideStartX[s] = 0f
            slideStartY[s] = 0f
        }

        val visibleMaxRow = firstRow + if (isScrolling) 3 else 2
        val visibleMinRow = windowStartRow

        for (slot in 0 until maxPool) {
            val itemIdx = windowStartIdx + slot
            val itemRow = itemIdx / cols
            val cell = cells[slot]
            val label = labels[slot]
            if (itemIdx < 0 || itemIdx >= displayedItems.size || itemRow < visibleMinRow || itemRow > visibleMaxRow) {
                cell.moveFocus(1f, 1f, 0f, true, sysScale)
                cell.translationX = 0f
                cell.translationY = 0f
                cell.visibility = View.GONE
                label.animate().cancel()
                label.visibility = View.GONE
                continue
            }
            val item = displayedItems[itemIdx]
            val isFocused = slot == effectiveFocusedSlot
            val baseRect = StageMath.libraryTileRect(itemIdx, firstRow, largeText)
            val labelRect = StageMath.libraryLabelRect(itemIdx, firstRow, largeText)

            val newCx = baseRect.x + baseRect.w / 2f
            val newCy = baseRect.y + baseRect.h / 2f
            currentCenters?.put(item.id, newCx to newCy)

            if (isReorder && !isFocused && prevCenters != null) {
                val prev = prevCenters[item.id]
                if (prev != null) {
                    val dx = (prev.first - newCx) * scale
                    val dy = (prev.second - newCy) * scale
                    if (kotlin.math.abs(dx) > 1f || kotlin.math.abs(dy) > 1f) {
                        slideStartX[slot] = dx + cell.translationX
                        slideStartY[slot] = dy + (cell.translationY - scrollSpring.position)
                        anySlideMoved = true
                    }
                }
            }

            cell.visibility = View.VISIBLE
            (cell.layoutParams as StageLayout.LayoutParams).nodeId = "cell$itemIdx"
            cell.stageScale = scale
            cell.tileFocused = isFocused
            cell.reorderActive = isReorder && isFocused
            cell.highContrast = appearance.highContrast
            cell.reduceMotion = appearance.reduceMotion

            if (rebindContent) {
                cell.cornerRadiusVirtual = 32f
                cell.textSizeVirtual = 44f
                cell.bgColor = Theme.styleColor(item.styleKey)
                cell.bannerEdgeColor = null
                cell.subtitle = null
                cell.isUnavailableTile = !item.available
                cell.showTitleWithIcon = false
                cell.contentDescription = item.name

                val reqTag = bindSeq.incrementAndGet()
                cell.iconBindTag = reqTag
                cell.title = ""
                cell.bindArtwork(item, iconLoader, resolveDrawable, baseRect.w, baseRect.h, state, itemsById)

                stage.updateNodeRect(cell, baseRect.x, baseRect.y, baseRect.w, baseRect.h, zOrder = if (isFocused) 5f else 4f)
                (label.layoutParams as StageLayout.LayoutParams).nodeId = "label$itemIdx"
                stage.updateNodeRect(label, labelRect.x, labelRect.y, labelRect.w, labelRect.h, zOrder = 3f)
                label.text = item.name
                label.textSizeVirtual = if (largeText) 35f else 28f
                label.stageScale = scale
            } else {
                // Only update z-order flag without triggering StageLayout.requestLayout() on focus move
                val lp = cell.layoutParams as? StageLayout.LayoutParams
                val targetZ = if (isFocused) 5f else 4f
                if (lp != null && lp.zOrder != targetZ) {
                    lp.zOrder = targetZ
                    stage.invalidateDrawingOrder()
                    stage.invalidate()
                }
            }

            label.textShadow = !appearance.highContrast
            label.fontWeight = if (isFocused) 500 else 400
            label.color = if (isFocused) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY
            if (isFocused) {
                val wasHidden = label.visibility != View.VISIBLE
                label.visibility = View.VISIBLE
                if ((wasHidden || slotChanged) && !snap && !appearance.reduceMotion && sysScale > 0f) {
                    label.animate().cancel()
                    label.alpha = 0f
                    label.animate().alpha(1f).setDuration(Motion.LABEL_FADE_MS).setInterpolator(Motion.focusInterpolator).start()
                } else {
                    label.animate().cancel()
                    label.alpha = 1f
                }
            } else {
                label.animate().cancel()
                label.alpha = 1f
                label.visibility = View.GONE
            }

            val targetScale = when {
                !isFocused || appearance.reduceMotion || sysScale <= 0f -> 1.0f
                isReorder -> 1.08f * Motion.REORDER_GRAB_SCALE_BOOST
                else -> 1.08f
            }
            val immediate = snap || appearance.reduceMotion || sysScale <= 0f || (rebindContent && prevFirstRow == firstRow)
            if (immediate || slotChanged) {
                val direction = if (isFocused && oldSlot >= 0) (slot % cols - oldSlot % cols).toFloat() else 0f
                cell.moveFocus(1f, targetScale, direction, immediate, sysScale)
            }
        }

        lastReorderCenters = currentCenters
        if (!isReorder) {
            slideAnimator?.cancel()
            slideAnimator = null
            currentSlideRem = 0f
            for (s in 0 until maxPool) {
                cells[s].translationX = 0f
            }
        } else if (anySlideMoved && !snap && !appearance.reduceMotion && sysScale > 0f) {
            slideAnimator?.cancel()
            val startsX = slideStartX.copyOf()
            currentSlideRem = 1f
            for (s in 0 until maxPool) {
                if (startsX[s] != 0f) {
                    cells[s].translationX = startsX[s]
                }
            }
            slideAnimator = Motion.animateOrSnap(
                from = 1f,
                to = 0f,
                baseMs = Motion.REORDER_SLIDE_MS,
                interpolator = Motion.reorderSlideInterpolator,
                reduceMotion = false,
                systemAnimatorScale = sysScale,
                onUpdate = { rem ->
                    currentSlideRem = rem
                    for (s in 0 until maxPool) {
                        if (startsX[s] != 0f) {
                            cells[s].translationX = startsX[s] * rem
                        }
                    }
                    applyScrollOffsets()
                    stage.invalidate()
                },
                onEnd = {
                    slideAnimator = null
                    currentSlideRem = 0f
                    for (s in 0 until maxPool) {
                        cells[s].translationX = 0f
                        slideStartY[s] = 0f
                    }
                    applyScrollOffsets()
                    stage.invalidate()
                }
            )
        } else if (snap || appearance.reduceMotion || sysScale <= 0f) {
            slideAnimator?.cancel()
            slideAnimator = null
            currentSlideRem = 0f
            for (s in 0 until maxPool) {
                cells[s].translationX = 0f
            }
        }
        applyScrollOffsets()
    }
}
