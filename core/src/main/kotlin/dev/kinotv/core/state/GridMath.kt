package dev.kinotv.core.state

import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

data class GridMoveResult(
    val index: Int,
    val preferredCol: Int
)

object GridMath {
    fun move(
        index: Int,
        preferredCol: Int,
        count: Int,
        columns: Int,
        dir: Direction
    ): GridMoveResult {
        if (count <= 0 || columns <= 0) return GridMoveResult(0, 0)
        val clamped = index.coerceIn(0, count - 1)
        val row = clamped / columns
        val col = clamped % columns
        val lastRow = (count - 1) / columns

        return when (dir) {
            Direction.LEFT -> {
                if (col > 0) GridMoveResult(clamped - 1, col - 1)
                else GridMoveResult(clamped, col)
            }
            Direction.RIGHT -> {
                if (col < columns - 1 && clamped + 1 < count) GridMoveResult(clamped + 1, col + 1)
                else GridMoveResult(clamped, col)
            }
            Direction.UP -> {
                if (row == 0) {
                    GridMoveResult(clamped, preferredCol.coerceIn(0, columns - 1))
                } else {
                    val targetRowStart = (row - 1) * columns
                    val countInRow = min(columns, count - targetRowStart)
                    val target = targetRowStart + min(preferredCol.coerceIn(0, columns - 1), countInRow - 1)
                    GridMoveResult(target, preferredCol.coerceIn(0, columns - 1))
                }
            }
            Direction.DOWN -> {
                if (row >= lastRow) {
                    GridMoveResult(clamped, preferredCol.coerceIn(0, columns - 1))
                } else {
                    val targetRowStart = (row + 1) * columns
                    val countInRow = min(columns, count - targetRowStart)
                    val target = targetRowStart + min(preferredCol.coerceIn(0, columns - 1), countInRow - 1)
                    GridMoveResult(target, preferredCol.coerceIn(0, columns - 1))
                }
            }
        }
    }

    /**
     * Returns nearest valid index when an item disappears. On equal distance, chooses left.
     */
    fun nearestIndex(oldIndex: Int, newCount: Int): Int {
        if (newCount <= 0) return 0
        if (oldIndex < 0) return 0
        if (oldIndex >= newCount) return newCount - 1
        return oldIndex
    }

    fun firstRowForFocus(
        focusIndex: Int,
        columns: Int,
        currentFirstRow: Int,
        visibleRows: Int
    ): Int {
        if (columns <= 0 || visibleRows <= 0) return 0
        val row = focusIndex.coerceAtLeast(0) / columns
        return when {
            row < currentFirstRow -> row
            row >= currentFirstRow + visibleRows -> row - visibleRows + 1
            else -> currentFirstRow.coerceAtLeast(0)
        }
    }

    /**
     * Row-by-row tvOS camera scroll for Library / unified S06a:
     * keeps the focused row anchored as the top visible row, clamped at (totalRows - 2).
     */
    fun libraryFirstRowForFocus(
        focusIndex: Int,
        totalItems: Int,
        columns: Int
    ): Int {
        if (columns <= 0 || totalItems <= 0) return 0
        val clamped = focusIndex.coerceIn(0, totalItems - 1)
        val row = clamped / columns
        val totalRows = (totalItems + columns - 1) / columns
        val maxFirst = (totalRows - 2).coerceAtLeast(0)
        return row.coerceIn(0, maxFirst)
    }
}

data class VirtualRect(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int
)

data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

data class StageTransform(
    val scale: Double,
    val offsetX: Double,
    val offsetY: Double
)

object StageMath {
    const val VIRTUAL_WIDTH = 1920.0
    const val VIRTUAL_HEIGHT = 1080.0

    fun overscanFraction(percent: Int): Double = when (percent) {
        3 -> 0.03
        5 -> 0.05
        else -> 0.0
    }

    fun computeTransform(
        containerLeft: Int,
        containerTop: Int,
        availableWidth: Int,
        availableHeight: Int,
        overscanPercent: Int = 0
    ): StageTransform {
        val w = availableWidth.coerceAtLeast(1).toDouble()
        val h = availableHeight.coerceAtLeast(1).toDouble()
        val p = overscanFraction(overscanPercent)
        val scale = min(w / VIRTUAL_WIDTH, h / VIRTUAL_HEIGHT) * (1.0 - 2.0 * p)
        val ox = containerLeft + (w - VIRTUAL_WIDTH * scale) / 2.0
        val oy = containerTop + (h - VIRTUAL_HEIGHT * scale) / 2.0
        return StageTransform(scale = scale, offsetX = ox, offsetY = oy)
    }

    /**
     * Rounds left/right and top/bottom edges separately, deriving width/height by subtraction (SPEC §4).
     */
    fun project(rect: VirtualRect, transform: StageTransform): PixelRect {
        val left = (transform.offsetX + rect.x * transform.scale).roundToInt()
        val right = (transform.offsetX + (rect.x + rect.w) * transform.scale).roundToInt()
        val top = (transform.offsetY + rect.y * transform.scale).roundToInt()
        val bottom = (transform.offsetY + (rect.y + rect.h) * transform.scale).roundToInt()
        return PixelRect(left = left, top = top, right = right, bottom = bottom)
    }

    fun project(x: Int, y: Int, w: Int, h: Int, transform: StageTransform): PixelRect =
        project(VirtualRect(x, y, w, h), transform)

    fun libraryTileRect(index: Int, firstRow: Int, largeText: Boolean): VirtualRect {
        return if (largeText) {
            val cols = 5
            val row = index / cols - firstRow
            val col = index % cols
            VirtualRect(x = 96 + 350 * col, y = 280 + 272 * row, w = 328, h = 174)
        } else {
            val cols = 6
            val row = index / cols - firstRow
            val col = index % cols
            VirtualRect(x = 90 + 298 * col, y = 280 + 255 * row, w = 250, h = 150)
        }
    }

    fun libraryLabelRect(index: Int, firstRow: Int, largeText: Boolean): VirtualRect {
        val tile = libraryTileRect(index, firstRow, largeText)
        return if (largeText) {
            val labelW = 430
            val centeredX = tile.x + tile.w / 2 - labelW / 2
            VirtualRect(x = centeredX.coerceIn(0, 1920 - labelW), y = tile.y + 186, w = labelW, h = 62)
        } else {
            VirtualRect(x = tile.x - 14, y = tile.y + 171, w = 278, h = 44)
        }
    }
}

object PerfStats {
    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        } else {
            sorted[mid]
        }
    }

    fun p95(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val idx = (ceil(0.95 * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
