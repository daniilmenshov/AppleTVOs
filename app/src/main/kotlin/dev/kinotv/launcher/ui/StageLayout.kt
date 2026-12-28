package dev.kinotv.launcher.ui

import android.content.Context
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import dev.kinotv.core.state.StageMath
import dev.kinotv.core.state.StageTransform
import dev.kinotv.core.state.VirtualRect

/**
 * Custom ViewGroup projecting virtual 1920x1080 coordinates onto physical pixels with overscan.
 * System insets are consumed exactly once. Full-bleed background children bypass overscan.
 * Peek tiles extending beyond y=1080 are intentionally preserved and clipped by the stage bounds.
 */
class StageLayout(context: Context) : ViewGroup(context) {

    class LayoutParams : ViewGroup.LayoutParams {
        var nodeId: String = ""
        var virtualRect: VirtualRect = VirtualRect(0, 0, 1920, 1080)
        var fullBleed: Boolean = false
        var zOrder: Float = 0f
        var isBackgroundLayer: Boolean = false
        var clipBottomStagePx: Float = Float.POSITIVE_INFINITY

        constructor(width: Int = MATCH_PARENT, height: Int = MATCH_PARENT) : super(width, height)
        constructor(
            nodeId: String,
            x: Int,
            y: Int,
            w: Int,
            h: Int,
            zOrder: Float = 0f,
            fullBleed: Boolean = false
        ) : super(MATCH_PARENT, MATCH_PARENT) {
            this.nodeId = nodeId
            this.virtualRect = VirtualRect(x, y, w, h)
            this.zOrder = zOrder
            this.fullBleed = fullBleed
        }
    }

    var overscanPercent: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var currentTransform: StageTransform = StageMath.computeTransform(0, 0, 1920, 1080, 0)
        private set

    var onTransformChanged: ((StageTransform) -> Unit)? = null
    var onFirstFrameDrawn: (() -> Unit)? = null

    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0

    // Cached drawing order (O(1) lookup per child; rebuilt only when hierarchy or zOrder changes)
    private var drawingOrder: IntArray = IntArray(0)
    private var drawingKeys: FloatArray = FloatArray(0)
    private var drawingOrderDirty: Boolean = true

    init {
        clipChildren = true
        clipToPadding = true
        isChildrenDrawingOrderEnabled = true
        setOnApplyWindowInsetsListener { _, insets ->
            val l: Int
            val t: Int
            val r: Int
            val b: Int
            val consumed: WindowInsets
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars())
                l = sys.left
                t = sys.top
                r = sys.right
                b = sys.bottom
                consumed = WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                run {
                    l = insets.systemWindowInsetLeft
                    t = insets.systemWindowInsetTop
                    r = insets.systemWindowInsetRight
                    b = insets.systemWindowInsetBottom
                    consumed = insets.consumeSystemWindowInsets()
                }
            }
            if (l != insetLeft || t != insetTop || r != insetRight || b != insetBottom) {
                insetLeft = l
                insetTop = t
                insetRight = r
                insetBottom = b
                requestLayout()
            }
            consumed
        }
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LayoutParams

    override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams()

    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LayoutParams =
        if (p is LayoutParams) p else LayoutParams()

    override fun onViewAdded(child: View?) {
        super.onViewAdded(child)
        drawingOrderDirty = true
    }

    override fun onViewRemoved(child: View?) {
        super.onViewRemoved(child)
        drawingOrderDirty = true
    }

    fun invalidateDrawingOrder() {
        drawingOrderDirty = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)

        val availW = (width - insetLeft - insetRight).coerceAtLeast(1)
        val availH = (height - insetTop - insetBottom).coerceAtLeast(1)
        val newTransform = StageMath.computeTransform(insetLeft, insetTop, availW, availH, overscanPercent)
        if (newTransform != currentTransform) {
            currentTransform = newTransform
            post { onTransformChanged?.invoke(newTransform) }
        }

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams as LayoutParams
            if (lp.fullBleed) {
                child.measure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
                )
            } else {
                val px = StageMath.project(lp.virtualRect, currentTransform)
                child.measure(
                    MeasureSpec.makeMeasureSpec(px.width.coerceAtLeast(1), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(px.height.coerceAtLeast(1), MeasureSpec.EXACTLY)
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams as LayoutParams
            if (lp.fullBleed) {
                child.layout(0, 0, w, h)
            } else {
                val px = StageMath.project(lp.virtualRect, currentTransform)
                child.layout(px.left, px.top, px.right, px.bottom)
            }
        }
    }

    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int {
        if (drawingOrderDirty || drawingOrder.size != childCount) {
            rebuildDrawingOrder(childCount)
        }
        return drawingOrder[drawingPosition]
    }

    private fun rebuildDrawingOrder(count: Int) {
        if (drawingOrder.size != count) {
            drawingOrder = IntArray(count)
            drawingKeys = FloatArray(count)
        }
        for (i in 0 until count) {
            val child = getChildAt(i)
            val lp = child.layoutParams as? LayoutParams
            drawingOrder[i] = i
            drawingKeys[i] = (lp?.zOrder ?: 0f) + child.z * 0.001f
        }
        // Stable insertion sort on primitives (zero allocations; almost already sorted by zOrder)
        for (i in 1 until count) {
            val idxVal = drawingOrder[i]
            val keyVal = drawingKeys[i]
            var j = i - 1
            while (j >= 0 && drawingKeys[j] > keyVal) {
                drawingOrder[j + 1] = drawingOrder[j]
                drawingKeys[j + 1] = drawingKeys[j]
                j--
            }
            drawingOrder[j + 1] = idxVal
            drawingKeys[j + 1] = keyVal
        }
        drawingOrderDirty = false
    }

    fun exportVirtualBounds(): Map<String, IntArray> {
        val out = LinkedHashMap<String, IntArray>()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val lp = child.layoutParams as? LayoutParams ?: continue
            if (lp.nodeId.isNotEmpty()) {
                val key = if (lp.isBackgroundLayer) "bg:${lp.nodeId}" else lp.nodeId
                val vr = lp.virtualRect
                out[key] = intArrayOf(vr.x, vr.y, vr.w, vr.h)
            }
        }
        return out
    }

    fun exportPhysicalBounds(): Map<String, IntArray> {
        val out = LinkedHashMap<String, IntArray>()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val lp = child.layoutParams as? LayoutParams ?: continue
            if (lp.nodeId.isNotEmpty()) {
                val key = if (lp.isBackgroundLayer) "bg:${lp.nodeId}" else lp.nodeId
                out[key] = intArrayOf(child.left, child.top, child.right - child.left, child.bottom - child.top)
            }
        }
        return out
    }

    fun addNode(
        view: View,
        nodeId: String,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        zOrder: Float = 2f,
        fullBleed: Boolean = false
    ) {
        addView(view, LayoutParams(nodeId, x, y, w, h, zOrder, fullBleed))
    }

    fun updateNodeRect(view: View, x: Int, y: Int, w: Int, h: Int, zOrder: Float? = null) {
        val lp = view.layoutParams as? LayoutParams ?: return
        val rectChanged = lp.virtualRect.x != x || lp.virtualRect.y != y || lp.virtualRect.w != w || lp.virtualRect.h != h
        val zChanged = zOrder != null && lp.zOrder != zOrder
        if (rectChanged) {
            lp.virtualRect = VirtualRect(x, y, w, h)
        }
        if (zOrder != null && lp.zOrder != zOrder) {
            lp.zOrder = zOrder
            drawingOrderDirty = true
        }
        if (rectChanged) {
            requestLayout()
        }
        if (rectChanged || zChanged) {
            invalidate()
        }
    }

    private val focusRing = FocusRing()

    override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
        val clipBottom = (child.layoutParams as? LayoutParams)?.clipBottomStagePx ?: Float.POSITIVE_INFINITY
        val shouldClip = clipBottom.isFinite()
        val save = if (shouldClip) {
            val s = canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), clipBottom)
            s
        } else {
            -1
        }
        try {
            if (child is FocusShadowProvider && child.visibility == View.VISIBLE && child.alpha > 0.01f &&
                (child.castsFocusShadow || child.castsAmbientShadow)
            ) {
                val w = child.right - child.left
                val h = child.bottom - child.top
                if (w > 0 && h > 0) {
                    val sx = child.scaleX
                    val sy = child.scaleY
                    val cx = (child.left + child.right) / 2f + child.translationX
                    val cy = (child.top + child.bottom) / 2f + child.translationY
                    val hw = w * sx / 2f
                    val hh = h * sy / 2f
                    val scale = currentTransform.scale.toFloat().coerceAtLeast(0.1f)
                    val rad = child.shadowCornerRadiusVirtual * scale * minOf(sx, sy)
                    if (child.castsFocusShadow) {
                        focusRing.drawShadow(
                            canvas = canvas,
                            left = cx - hw,
                            top = cy - hh,
                            right = cx + hw,
                            bottom = cy + hh,
                            radius = rad,
                            scale = scale,
                            alphaMultiplier = child.alpha * child.focusShadowAlphaMultiplier.coerceIn(0f, 1f),
                            circular = child.shadowCircular,
                            elevationScale = child.shadowElevationScale
                        )
                    } else {
                        focusRing.drawAmbientShadow(
                            canvas = canvas,
                            left = cx - hw,
                            top = cy - hh,
                            right = cx + hw,
                            bottom = cy + hh,
                            radius = rad,
                            scale = scale,
                            alphaMultiplier = child.alpha * child.ambientShadowAlphaMultiplier.coerceIn(0f, 1f),
                            circular = child.shadowCircular
                        )
                    }
                }
            }
            return super.drawChild(canvas, child, drawingTime)
        } finally {
            if (shouldClip) {
                canvas.restoreToCount(save)
            }
        }
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        onFirstFrameDrawn?.invoke()
    }
}
