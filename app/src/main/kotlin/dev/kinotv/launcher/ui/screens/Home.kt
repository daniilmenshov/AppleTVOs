package dev.kinotv.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.ClockView
import dev.kinotv.launcher.ui.widgets.DockView
import dev.kinotv.launcher.ui.widgets.FriendlyAppLabels
import dev.kinotv.launcher.ui.widgets.TileView

/**
 * S02 Home and S06a Dock Reorder overlay matching SPEC §5 exact coordinates.
 */
class Home(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    iconLoader: AppIconLoader,
    resolveDrawable: (Item) -> Pair<Drawable?, Boolean>
) {
    private val heroTitle = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 86f }
    private val reorderTitle = ClockView.LabelView(context).apply { fontWeight = 700; textSizeVirtual = 60f }
    private val reorderHint = ClockView.LabelView(context).apply { fontWeight = 400; textSizeVirtual = 36f }
    private val largeNameBar = ClockView.LabelView(context).apply { fontWeight = 500; textSizeVirtual = 38f; centered = true }
    val dock = DockView(context, stage, str, iconLoader, resolveDrawable)
    val clock = ClockView(context, stage)

    private var attached = false

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(heroTitle, "heroTitle", 76, 58, 1080, 110, zOrder = 2f)
        stage.addNode(reorderTitle, "title", 96, 76, 1650, 84, zOrder = 2f)
        stage.addNode(reorderHint, "hint", 96, 634, 1700, 78, zOrder = 2f)
        stage.addNode(largeNameBar, "largeName", 96, 670, 1728, 62, zOrder = 3f)
        clock.attach()
        dock.attach()
    }

    fun setVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        heroTitle.visibility = v
        reorderTitle.visibility = v
        reorderHint.visibility = v
        largeNameBar.visibility = v
        clock.setVisible(visible)
        dock.setVisible(visible)
    }

    fun allViews(): List<View> = buildList {
        add(heroTitle)
        add(reorderTitle)
        add(reorderHint)
        add(largeNameBar)
        add(clock.plate)
        add(clock.timeText)
        add(clock.avatar)
        addAll(dock.allViews())
    }

    fun focusedTile(state: UiState): TileView? {
        val slot = FocusGraph.dockIndex(state.top.focus.node) ?: return null
        return dock.focusedTile(slot)
    }

    fun updateClockOnly(timeString: String) {
        if (clock.timeText.visibility == View.VISIBLE) {
            clock.updateTimeWidth(timeString)
            clock.timeText.text = timeString
        }
    }

    fun bind(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        libraryItems: List<Item>,
        heroTitleText: String,
        timeString: String,
        appearance: Appearance,
        scale: Float,
        heroBitmap: Bitmap?,
        snap: Boolean = false,
        suppressVisualFocus: Boolean = false,
        hideClock: Boolean = false
    ) {
        val isReorder = state.top.id == RouteId.S06a && state.reorderOrigin != RouteId.S04
        val profile = state.activeLayout.currentProfile()
        val profileIndex = state.activeLayout.profiles.indexOfFirst { it.id == profile.id }.coerceAtLeast(0)
        val focusedSlot = FocusGraph.dockIndex(state.top.focus.node) ?: 0

        dock.setVisible(true)
        dock.bind(
            state = state,
            pins = profile.pins,
            itemsById = itemsById,
            libraryItems = libraryItems,
            focusedSlot = focusedSlot,
            appearance = appearance,
            systemAnimatorScale = state.capabilities.systemAnimatorScale,
            reorderMode = isReorder,
            emptyLabel = str("tile_add"),
            scale = scale,
            heroBitmap = heroBitmap,
            snap = snap,
            suppressVisualFocus = suppressVisualFocus,
            showUpChevron = !isReorder
        )

        if (isReorder) {
            heroTitle.visibility = View.GONE
            clock.setVisible(false)
            largeNameBar.visibility = View.GONE
            reorderTitle.visibility = View.VISIBLE
            reorderTitle.text = str("reorder_title")
            reorderTitle.stageScale = scale
            reorderHint.visibility = View.VISIBLE
            reorderHint.text = str("reorder_hint")
            reorderHint.stageScale = scale
            reorderHint.color = Theme.TEXT_PRIMARY
        } else {
            reorderTitle.visibility = View.GONE
            if (state.tileEditMode && !suppressVisualFocus) {
                reorderHint.visibility = View.VISIBLE
                reorderHint.text = str("tile_edit_mode_hint")
                reorderHint.stageScale = scale
                reorderHint.color = Theme.TEXT_PRIMARY
            } else {
                reorderHint.visibility = View.GONE
            }
            if (heroTitleText.isNotBlank()) {
                heroTitle.visibility = View.VISIBLE
                heroTitle.text = heroTitleText
                heroTitle.stageScale = scale
            } else {
                heroTitle.visibility = View.GONE
            }
            if (hideClock) {
                clock.setVisible(false)
            } else {
                clock.setVisible(true)
                clock.bind(
                    timeString = timeString,
                    avatarInitial = profile.avatarInitial,
                    appearance = appearance,
                    scale = scale,
                    heroBitmap = heroBitmap,
                    focused = !suppressVisualFocus && state.top.focus.node == "clock",
                    profileIndex = profileIndex,
                    avatarProfileId = profile.id,
                    profileIds = state.activeLayout.profiles.map { it.id },
                    avatarLabel = profile.title
                )
            }

            // Large text 125% dedicated full-name bar [96, 670, 1728, 62] (SPEC §4)
            if (appearance.effectiveFontScale > 1.0f && !suppressVisualFocus) {
                val activeId = profile.pins.getOrNull(focusedSlot)
                val activeName = when {
                    state.top.focus.node == "clock" -> str("control_title")
                    activeId == null -> str("tile_add")
                    itemsById[activeId] != null -> itemsById[activeId]!!.name
                    else -> FriendlyAppLabels.resolveMissing(activeId, state, str).title
                }
                largeNameBar.visibility = View.VISIBLE
                largeNameBar.text = activeName
                largeNameBar.stageScale = scale
                largeNameBar.textSizeVirtual = 36f * appearance.effectiveFontScale
            } else {
                largeNameBar.visibility = View.GONE
            }
        }
    }
}
