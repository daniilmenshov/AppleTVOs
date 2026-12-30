package dev.kinotv.launcher.ui.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.view.View
import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.UiState
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.ui.Motion
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** Content-only key for dock binding. Focus position intentionally does not invalidate tile content. */
internal class DockContentKey(
    private val profileId: String,
    private val pins: List<ItemId?>,
    private val itemsById: Map<ItemId, Item>,
    private val libraryItems: List<Item>,
    private val appearance: Appearance,
    private val scale: Float,
    private val reorderMode: Boolean,
    private val replacingPackages: Set<String>,
    private val catalogLoaded: Boolean,
    private val catalogQueryFailed: Boolean,
    private val emptyLabel: String,
    private val libraryMode: Boolean = false
) {
    fun sameContent(other: DockContentKey): Boolean =
        profileId == other.profileId && pins == other.pins && itemsById === other.itemsById &&
            libraryItems === other.libraryItems && appearance == other.appearance && scale == other.scale &&
            reorderMode == other.reorderMode && replacingPackages == other.replacingPackages &&
            catalogLoaded == other.catalogLoaded && catalogQueryFailed == other.catalogQueryFailed &&
            emptyLabel == other.emptyLabel && libraryMode == other.libraryMode
}

/**
 * Helper resolving friendly localized titles, styles, and icons for pinned items that are
 * currently unavailable, updating (EXTRA_REPLACING), or pending catalog load (REVIEW.md).
 * Never exposes raw package tails like "ninja", "cloud9", or "venezia".
 */
object FriendlyAppLabels {
    data class ResolvedFallback(
        val title: String,
        val subtitle: String?,
        val styleKey: String,
        val iconKey: String,
        val unavailableStyle: Boolean
    )

    fun resolveMissing(
        itemId: ItemId,
        state: UiState,
        str: (String) -> String
    ): ResolvedFallback {
        val pkg = itemId.packageNameOrNull
        val isUpdating = pkg != null && pkg in state.replacingPackages
        val statusText = when {
            isUpdating -> str("tile_updating")
            state.catalogQueryFailed -> str("tile_catalog_error")
            state.catalogLoaded -> str("tile_not_installed")
            else -> null
        }
        val iconKeyOverride = if (isUpdating) "updating" else null
        return when (itemId) {
            ItemId.app("com.netflix.ninja") -> ResolvedFallback(
                title = "Netflix",
                subtitle = statusText,
                styleKey = "night",
                iconKey = iconKeyOverride ?: "netflix",
                unavailableStyle = state.catalogLoaded || isUpdating
            )
            ItemId.app("com.amazon.firetv.youtube") -> ResolvedFallback(
                title = "YouTube",
                subtitle = statusText,
                styleKey = "white",
                iconKey = iconKeyOverride ?: "youtube",
                unavailableStyle = state.catalogLoaded || isUpdating
            )
            ItemId.app("com.amazon.cloud9"), ItemId.LOCAL_BROWSER -> ResolvedFallback(
                title = str("tile_internet"),
                subtitle = statusText,
                styleKey = "ocean",
                iconKey = iconKeyOverride ?: "silk",
                unavailableStyle = isUpdating
            )
            ItemId.app("com.amazon.venezia"), ItemId.LOCAL_STORE -> ResolvedFallback(
                title = str("tile_store"),
                subtitle = statusText,
                styleKey = "blue",
                iconKey = iconKeyOverride ?: "store",
                unavailableStyle = isUpdating
            )
            ItemId.LOCAL_RECEIVER -> ResolvedFallback(
                title = str("tile_airplay"),
                subtitle = null,
                styleKey = "purple",
                iconKey = "local:receiver",
                unavailableStyle = false
            )
            ItemId.LOCAL_SETTINGS -> ResolvedFallback(
                title = str("tile_settings"),
                subtitle = null,
                styleKey = "gray",
                iconKey = "local:settings",
                unavailableStyle = false
            )
            ItemId.LOCAL_SEARCH -> ResolvedFallback(
                title = str("tile_search"),
                subtitle = null,
                styleKey = "night",
                iconKey = "local:search",
                unavailableStyle = false
            )
            ItemId.LOCAL_RECOVERY -> ResolvedFallback(
                title = str("tile_recovery"),
                subtitle = null,
                styleKey = "gray",
                iconKey = "local:recovery",
                unavailableStyle = false
            )
            ItemId.LOCAL_YT_MUSIC -> ResolvedFallback(
                title = str("tile_yt_music"),
                subtitle = null,
                styleKey = "white",
                iconKey = "local:yt_music",
                unavailableStyle = false
            )
            else -> {
                val friendly = pkg?.substringAfterLast('.')?.replaceFirstChar { it.uppercaseChar() } ?: str("tile_empty")
                ResolvedFallback(
                    title = if (isUpdating || state.catalogLoaded) friendly else str("tile_empty"),
                    subtitle = statusText ?: str("tile_unavailable_action"),
                    styleKey = "gray",
                    iconKey = iconKeyOverride ?: "unavailable",
                    unavailableStyle = true
                )
            }
        }
    }
}

/**
 * Manages the 6-slot Liquid Glass dock on S02/S06a matching SPEC §5 and DESIGN.md M6.0 exactly:
 * - plate: [39, 784, 1832, 230, r=64]
 * - centers: [215, 513, 811, 1109, 1407, 1705], center Y = 899
 * - unfocused: 250x150 r=33 (y=824)
 * - focused: 306x184 r=39 (y=807) (disabled when reduceMotion=true; keeps 4px high-contrast ring)
 * - up chevron: [934, 745, 52, 16] (thin subtle stroke, hidden when no up action)
 * - peek0..peek5: [91 + 298*i, 1054, 248, 148, r=30] bound to actual libraryItems (hidden when empty).
 */
class DockView(
    context: Context,
    private val stage: StageLayout,
    private val str: (String) -> String,
    private val iconLoader: AppIconLoader,
    private val resolveDrawable: (Item) -> Pair<Drawable?, Boolean>
) {
    val plate = GlassPlate(context).apply {
        cornerRadiusVirtual = 64f
        clearGlassMode = false
        castsPlateShadow = false
    }
    val chevron = ChevronView(context)
    val tiles: List<TileView> = List(Profile.PIN_COUNT) { TileView(context) }
    val peeks: List<TileView> = List(Profile.PIN_COUNT) { TileView(context) }

    private val focusProgress = FloatArray(Profile.PIN_COUNT) { 0f }
    private val slotLayoutW = FloatArray(Profile.PIN_COUNT) { 250f }
    private var contentKey: DockContentKey? = null
    private var geometryInitialized = false
    private var libraryMode = false
    private var attached = false
    private var lastFocusedSlot = -1
    private var lastReorderMode = false
    private var lastReorderPins: List<ItemId?>? = null
    private var slideAnimator: ValueAnimator? = null
    private val slideStartX = FloatArray(Profile.PIN_COUNT)
    private val bindSeq = AtomicLong(1L)
    private var lastScale = 1f

    fun attach() {
        if (attached) return
        attached = true
        stage.addNode(plate, "plate", 39, 784, 1832, 230, zOrder = 3f)
        stage.addNode(chevron, "up", 934, 745, 52, 16, zOrder = 3f)
        for (i in 0 until Profile.PIN_COUNT) {
            val cx = CENTERS_X[i]
            stage.addNode(tiles[i], "pin$i", cx - 125, 824, 250, 150, zOrder = 4f)
            stage.addNode(peeks[i], "peek$i", 91 + 298 * i, 1054, 248, 148, zOrder = 2f)
        }
    }

    private val peekActive = BooleanArray(6)

    fun setVisible(visible: Boolean, showPeeks: Boolean = visible) {
        val v = if (visible) View.VISIBLE else View.GONE
        plate.visibility = v
        chevron.visibility = v
        tiles.forEach { it.visibility = v }
        val peekVis = if (visible && showPeeks && !libraryMode) View.VISIBLE else View.GONE
        peeks.forEach { it.visibility = peekVis }
    }

    /** Restores base dock and active peeks without flickering chevron or empty peek slots. */
    fun setBaseVisible(reorderMode: Boolean = false) {
        plate.visibility = View.VISIBLE
        tiles.forEach { it.visibility = View.VISIBLE }
        for (i in peeks.indices) {
            val want = !libraryMode && !reorderMode && peekActive[i]
            val target = if (want) View.VISIBLE else View.GONE
            if (peeks[i].visibility != target) peeks[i].visibility = target
        }
    }

    fun allViews(): List<View> = buildList {
        add(plate)
        add(chevron)
        addAll(tiles)
        addAll(peeks)
    }

    fun focusedTile(slot: Int): TileView? = tiles.getOrNull(slot)

    fun bind(
        state: UiState,
        pins: List<ItemId?>,
        itemsById: Map<ItemId, Item>,
        libraryItems: List<Item>,
        focusedSlot: Int,
        appearance: Appearance,
        systemAnimatorScale: Float,
        reorderMode: Boolean,
        emptyLabel: String,
        scale: Float,
        heroBitmap: Bitmap?,
        snap: Boolean = false,
        suppressVisualFocus: Boolean = false,
        showUpChevron: Boolean = true,
        libraryMode: Boolean = false
    ) {
        val positionModeChanged = this.libraryMode != libraryMode
        this.libraryMode = libraryMode
        this.lastScale = scale
        if (positionModeChanged) {
            if (libraryMode) {
                stage.updateNodeRect(plate, 39, 20, 1832, 200, zOrder = 3f)
            } else {
                stage.updateNodeRect(plate, 39, 784, 1832, 230, zOrder = 3f)
                plate.translationY = 0f
                tiles.forEach { it.translationY = 0f }
            }
        }
        plate.stageScale = scale
        plate.reduceTransparency = appearance.reduceTransparency
        plate.highContrast = appearance.highContrast
        val plateY = if (libraryMode) 20 else 784
        val plateH = if (libraryMode) 200 else 230
        plate.updateBackdrop(heroBitmap, 39, plateY, 1832, plateH)

        chevron.stageScale = scale
        chevron.visibility = if (reorderMode || !showUpChevron) View.GONE else View.VISIBLE

        val nextKey = DockContentKey(
            profileId = state.activeLayout.currentProfile().id,
            pins = pins,
            itemsById = itemsById,
            libraryItems = libraryItems,
            appearance = appearance,
            scale = scale,
            reorderMode = reorderMode,
            replacingPackages = state.replacingPackages,
            catalogLoaded = state.catalogLoaded,
            catalogQueryFailed = state.catalogQueryFailed,
            emptyLabel = emptyLabel,
            libraryMode = libraryMode
        )
        val rebind = contentKey?.sameContent(nextKey) != true
        contentKey = nextKey

        // Bind peek0..peek5 directly to the actual next (unpinned) library items; hide empty slots (DESIGN.md M6.0)
        if (rebind) {
            val pinSet = pins.filterNotNull().toSet()
            val peekItems = libraryItems.filterNot { it.id in pinSet }
            peeks.forEachIndexed { i, peek ->
                val libItem = peekItems.getOrNull(i)
                if (libraryMode || reorderMode || libItem == null) {
                    peekActive[i] = false
                    peek.iconBindTag = bindSeq.incrementAndGet()
                    peek.visibility = View.GONE
                    peek.iconBitmap = null
                    peek.iconDrawable = null
                } else {
                    peekActive[i] = true
                    peek.visibility = View.VISIBLE
                    peek.stageScale = scale
                    peek.cornerRadiusVirtual = 30f
                    peek.showTitleWithIcon = false
                    peek.drawStrokeWhenUnfocused = true
                    peek.isUnavailableTile = !libItem.available
                    peek.subtitle = null
                    peek.bgColor = Theme.styleColor(libItem.styleKey)
                    peek.bannerEdgeColor = null
                    peek.title = ""
                    peek.contentDescription = libItem.name

                    val peekTag = bindSeq.incrementAndGet()
                    peek.iconBindTag = peekTag
                    peek.bindArtwork(libItem, iconLoader, resolveDrawable, 248, 148, state, itemsById)
                }
            }
        } else if (libraryMode || reorderMode) {
            peeks.forEach { if (it.visibility != View.GONE) it.visibility = View.GONE }
        }

        val effectiveFocusedSlot = if (suppressVisualFocus) -1 else focusedSlot
        val oldSlot = lastFocusedSlot
        val slotChanged = oldSlot != effectiveFocusedSlot
        val reorderModeChanged = lastReorderMode != reorderMode
        val prevReorderPins = lastReorderPins
        lastFocusedSlot = effectiveFocusedSlot
        lastReorderMode = reorderMode
        lastReorderPins = if (reorderMode) pins.toList() else null

        var anySlideMoved = false
        for (i in 0 until Profile.PIN_COUNT) slideStartX[i] = 0f
        if (reorderMode && prevReorderPins != null && prevReorderPins != pins) {
            for (i in 0 until Profile.PIN_COUNT) {
                if (i == effectiveFocusedSlot) continue
                val itemId = pins.getOrNull(i) ?: continue
                val oldIdx = prevReorderPins.indexOf(itemId)
                if (oldIdx >= 0 && oldIdx != i) {
                    slideStartX[i] = (CENTERS_X[oldIdx] - CENTERS_X[i]) * scale + tiles[i].translationX
                    anySlideMoved = true
                }
            }
        }

        for (i in 0 until Profile.PIN_COUNT) {
            val itemId = pins.getOrNull(i)
            val item = if (itemId != null) itemsById[itemId] else null
            val tile = tiles[i]
            val isFocused = i == effectiveFocusedSlot

            tile.stageScale = scale
            tile.tileFocused = isFocused
            tile.highContrast = appearance.highContrast
            tile.reduceMotion = appearance.reduceMotion
            tile.reorderActive = reorderMode && isFocused
            tile.isEmptySlot = itemId == null

            if (rebind) {
                val reqTag = bindSeq.incrementAndGet()
                tile.iconBindTag = reqTag

                if (item != null) {
                    val isReplacing = item.packageName != null && item.packageName in state.replacingPackages
                    val unavailable = isReplacing || !item.available
                    tile.title = item.name
                    tile.subtitle = if (isReplacing) str("tile_updating") else null
                    tile.isUnavailableTile = unavailable
                    // Hide internal text caption on recognizable dock icons in standard mode (DESIGN.md M6.0)
                    tile.showTitleWithIcon = unavailable
                    tile.bgColor = Theme.styleColor(item.styleKey)
                    tile.bannerEdgeColor = null
                    tile.contentDescription = item.name

                    tile.bindArtwork(item, iconLoader, resolveDrawable, 306, 184, state, itemsById)
                } else if (itemId != null) {
                    val resolved = FriendlyAppLabels.resolveMissing(itemId, state, str)
                    tile.title = resolved.title
                    tile.subtitle = resolved.subtitle
                    tile.isUnavailableTile = resolved.unavailableStyle
                    tile.showTitleWithIcon = resolved.unavailableStyle || resolved.subtitle != null
                    tile.bgColor = Theme.styleColor(resolved.styleKey)
                    tile.bannerEdgeColor = null
                    tile.iconBitmap = null
                    tile.isBannerDrawable = false
                    tile.iconDrawable = iconLoader.loadBuiltInDrawable(resolved.iconKey)
                    tile.contentDescription = if (resolved.subtitle != null) {
                        "${resolved.title}, ${resolved.subtitle}"
                    } else resolved.title
                } else {
                    tile.title = emptyLabel
                    tile.subtitle = null
                    tile.isUnavailableTile = false
                    tile.showTitleWithIcon = true
                    tile.bgColor = Theme.GRAY
                    tile.bannerEdgeColor = null
                    tile.iconBitmap = null
                    tile.isBannerDrawable = false
                    tile.iconDrawable = iconLoader.loadBuiltInDrawable("add")
                    tile.contentDescription = emptyLabel
                }
            }

            // On reduceMotion, remove scale zoom while keeping crisp 4px FocusRing highlight
            val target = if (isFocused && !appearance.reduceMotion) 1f else 0f
            val previous = focusProgress[i]
            val immediate = snap || appearance.reduceMotion || systemAnimatorScale <= 0f || !geometryInitialized
            if (immediate || previous != target || positionModeChanged || reorderModeChanged) {
                if (!geometryInitialized || previous != target || positionModeChanged) {
                    applySlotGeometry(i, target, libraryMode)
                }
                focusProgress[i] = target
                val direction = if (isFocused && oldSlot >= 0) (i - oldSlot).toFloat() else 0f
                val width = slotLayoutW[i]
                val visualTarget = if (reorderMode && isFocused && !appearance.reduceMotion && systemAnimatorScale > 0f) {
                    width * Motion.REORDER_GRAB_SCALE_BOOST
                } else {
                    width
                }
                tile.moveFocus(width, visualTarget, direction, immediate || !slotChanged || positionModeChanged || !tile.isHardwareAccelerated, systemAnimatorScale)
            }
        }
        geometryInitialized = true

        if (!reorderMode) {
            slideAnimator?.cancel()
            slideAnimator = null
            tiles.forEach { it.translationX = 0f }
        } else if (anySlideMoved && !snap && !appearance.reduceMotion && systemAnimatorScale > 0f) {
            slideAnimator?.cancel()
            val starts = slideStartX.copyOf()
            for (i in 0 until Profile.PIN_COUNT) {
                if (starts[i] != 0f) tiles[i].translationX = starts[i]
            }
            slideAnimator = Motion.animateOrSnap(
                from = 1f,
                to = 0f,
                baseMs = Motion.REORDER_SLIDE_MS,
                interpolator = Motion.reorderSlideInterpolator,
                reduceMotion = false,
                systemAnimatorScale = systemAnimatorScale,
                onUpdate = { rem ->
                    for (i in 0 until Profile.PIN_COUNT) {
                        if (starts[i] != 0f) tiles[i].translationX = starts[i] * rem
                    }
                    stage.invalidate()
                },
                onEnd = {
                    slideAnimator = null
                    tiles.forEach { it.translationX = 0f }
                    stage.invalidate()
                }
            )
        } else if (snap || appearance.reduceMotion || systemAnimatorScale <= 0f) {
            slideAnimator?.cancel()
            slideAnimator = null
            tiles.forEach { it.translationX = 0f }
        }
    }

    private fun applySlotGeometry(slot: Int, t: Float, libraryMode: Boolean) {
        val w = (250f + (306f - 250f) * t).roundToInt()
        val h = (150f + (184f - 150f) * t).roundToInt()
        val r = 33f + (39f - 33f) * t
        val textPx = 32f + (39f - 32f) * t
        val cx = CENTERS_X[slot]
        val cy = if (libraryMode) LIBRARY_CENTER_Y else CENTER_Y
        val x = cx - w / 2
        val y = cy - h / 2
        slotLayoutW[slot] = w.toFloat()
        val tile = tiles[slot]
        tile.cornerRadiusVirtual = r
        tile.textSizeVirtual = textPx
        stage.updateNodeRect(tile, x, y, w, h, zOrder = if (t > 0.05f) 5f else 4f)
    }

    /** Translates the docked top row smoothly upward as Library scrolls row-by-row. */
    fun applyLibraryScrollY(offsetPx: Float) {
        if (!libraryMode) return
        val hiddenOffscreen = offsetPx <= -245f * lastScale
        val vis = if (hiddenOffscreen) View.GONE else View.VISIBLE
        if (plate.visibility != vis) plate.visibility = vis
        plate.translationY = offsetPx
        for (tile in tiles) {
            if (tile.visibility != vis) tile.visibility = vis
            tile.translationY = offsetPx
        }
    }

    fun cancelAnimations() {
        slideAnimator?.cancel()
        slideAnimator = null
        lastReorderPins = null
        contentKey = null
        plate.translationY = 0f
        tiles.forEach {
            it.animate().cancel()
            it.translationX = 0f
            it.translationY = 0f
            it.resetPressImmediate()
        }
        geometryInitialized = false
    }

    class ChevronView(context: Context) : View(context) {
        var stageScale: Float = 1f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xB8F8FAFF.toInt()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            paint.strokeWidth = (3.2f * stageScale).coerceAtLeast(1.8f)
            val pad = paint.strokeWidth / 2f
            path.reset()
            path.moveTo(pad, h - pad)
            path.lineTo(w / 2f, pad)
            path.lineTo(w - pad, h - pad)
            canvas.drawPath(path, paint)
        }
    }

    companion object {
        val CENTERS_X = intArrayOf(215, 513, 811, 1109, 1407, 1705)
        const val CENTER_Y = 899
        const val LIBRARY_CENTER_Y = 120
    }
}
