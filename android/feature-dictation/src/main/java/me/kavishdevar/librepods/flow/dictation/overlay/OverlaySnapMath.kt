package me.kavishdevar.librepods.flow.dictation.overlay

import android.graphics.Rect
import me.kavishdevar.librepods.flow.asr.model.OverlayAnchorEdge
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure, unit-testable magnetic edge-snapping, focused-box avoidance, and flick-dismiss math
 * for Flow's floating pill, orb, whisper bar, and quick-start edge bubble.
 */
object OverlaySnapMath {
    data class SnapResult(
        val x: Int,
        val y: Int,
        val anchorEdge: OverlayAnchorEdge,
        val yFraction: Float,
    )

    /**
     * Computes the snapped `(x, y)` coordinates in top-left screen space (`Gravity.TOP or Gravity.START`).
     */
    fun snapTarget(
        currentX: Int,
        currentY: Int,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        edgeMarginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        allowTopCenter: Boolean = true,
    ): SnapResult {
        val safeW = screenW.coerceAtLeast(viewW + edgeMarginPx * 2 + 1)
        val safeH = screenH.coerceAtLeast(topInsetPx + bottomInsetPx + viewH + 1)
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (safeH - bottomInsetPx - viewH).coerceAtLeast(minY)
        val clampedY = currentY.coerceIn(minY, maxY)
        val centerX = currentX + viewW / 2f
        val yFraction = ((clampedY - minY).toFloat() / (safeH - minY - bottomInsetPx).coerceAtLeast(1).toFloat())
            .coerceIn(0.04f, 0.86f)

        val topBandBottom = minY + (safeH * 0.16f).roundToInt()
        val inCenterBand = centerX in (safeW * 0.25f)..(safeW * 0.75f)
        if (allowTopCenter && clampedY <= topBandBottom && inCenterBand) {
            return SnapResult(
                x = ((safeW - viewW) / 2f).roundToInt(),
                y = minY,
                anchorEdge = OverlayAnchorEdge.TOP_CENTER,
                yFraction = 0.08f,
            )
        }

        val anchorLeft = centerX < safeW / 2f
        val targetX = if (anchorLeft) edgeMarginPx else (safeW - edgeMarginPx - viewW).coerceAtLeast(edgeMarginPx)
        return SnapResult(
            x = targetX,
            y = clampedY,
            anchorEdge = if (anchorLeft) OverlayAnchorEdge.LEFT_EDGE else OverlayAnchorEdge.RIGHT_EDGE,
            yFraction = yFraction,
        )
    }

    /** Restores `(x, y)` from persisted [anchorEdge] and [yFraction]. */
    fun positionFromAnchor(
        anchorEdge: OverlayAnchorEdge,
        yFraction: Float,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        edgeMarginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
    ): Pair<Int, Int> {
        val minY = topInsetPx.coerceAtLeast(0)
        val usableH = (screenH - minY - bottomInsetPx).coerceAtLeast(viewH + 1)
        val maxY = (screenH - bottomInsetPx - viewH).coerceAtLeast(minY)
        val targetY = (minY + usableH * yFraction.coerceIn(0.04f, 0.86f)).roundToInt().coerceIn(minY, maxY)
        val targetX = when (anchorEdge) {
            OverlayAnchorEdge.TOP_CENTER -> ((screenW - viewW) / 2f).roundToInt().coerceAtLeast(edgeMarginPx)
            OverlayAnchorEdge.LEFT_EDGE -> edgeMarginPx
            OverlayAnchorEdge.RIGHT_EDGE -> (screenW - edgeMarginPx - viewW).coerceAtLeast(edgeMarginPx)
        }
        return targetX to (if (anchorEdge == OverlayAnchorEdge.TOP_CENTER) minY else targetY)
    }

    /**
     * Nudges the overlay vertically clear of a focused text input box so it never obscures what
     * Jake is typing, without overwriting his saved resting position.
     */
    fun avoidFocusedField(
        targetY: Int,
        viewH: Int,
        focusedBounds: Rect?,
        screenH: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        gapPx: Int = 18,
    ): Int {
        if (focusedBounds == null || focusedBounds.isEmpty) return targetY
        val overlap = targetY < focusedBounds.bottom + gapPx && targetY + viewH > focusedBounds.top - gapPx
        if (!overlap) return targetY

        val aboveY = focusedBounds.top - viewH - gapPx
        if (aboveY >= topInsetPx) return aboveY

        val belowY = focusedBounds.bottom + gapPx
        if (belowY + viewH <= screenH - bottomInsetPx) return belowY

        return topInsetPx.coerceAtLeast(0)
    }

    /** True when the user deliberately flicked upward or swiped off the docked side edge to hide the popup. */
    fun shouldSwipeDismiss(
        dxPx: Float,
        dyPx: Float,
        velocityXPxPerSec: Float,
        velocityYPxPerSec: Float,
        anchorEdge: OverlayAnchorEdge,
        density: Float,
    ): Boolean {
        val upDragThreshold = 62f * density
        val edgeDragThreshold = 74f * density
        if (dyPx < -upDragThreshold || velocityYPxPerSec < -900f) return true
        return when (anchorEdge) {
            OverlayAnchorEdge.LEFT_EDGE -> dxPx < -edgeDragThreshold || velocityXPxPerSec < -1_100f
            OverlayAnchorEdge.RIGHT_EDGE -> dxPx > edgeDragThreshold || velocityXPxPerSec > 1_100f
            OverlayAnchorEdge.TOP_CENTER -> abs(dxPx) > edgeDragThreshold * 1.45f
        }
    }
}
