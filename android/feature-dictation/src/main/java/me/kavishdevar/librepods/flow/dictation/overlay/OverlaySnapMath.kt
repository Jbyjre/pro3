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

    /** Bottom-center targets revealed when holding or dragging a floating Flow bubble or popup. */
    enum class DismissTarget {
        NONE,
        HIDE_NOW,
        SNOOZE,
    }

    /**
     * Wispr Flow default placement: right side just above the soft keyboard when visible,
     * nudging cleanly above [fieldBounds] if the text input / send button would otherwise be covered.
     */
    fun positionAboveKeyboardRight(
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        edgeMarginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        keyboardBounds: Rect?,
        fieldBounds: Rect?,
        density: Float,
    ): Pair<Int, Int> {
        val safeX = (screenW - edgeMarginPx - viewW).coerceAtLeast(edgeMarginPx)
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenH - bottomInsetPx - viewH).coerceAtLeast(minY)
        val gapPx = (12f * density).roundToInt()

        val hasIme = keyboardBounds != null && !keyboardBounds.isEmpty && keyboardBounds.height() > 100
        val hasField = fieldBounds != null && !fieldBounds.isEmpty && fieldBounds.height() > 0

        val targetY = when {
            hasIme -> {
                val aboveIme = keyboardBounds.top - viewH - gapPx
                if (hasField) {
                    val overlapsField = aboveIme < fieldBounds.bottom + gapPx && aboveIme + viewH > fieldBounds.top - gapPx
                    if (overlapsField) {
                        val aboveField = fieldBounds.top - viewH - (10f * density).roundToInt()
                        if (aboveField >= minY) aboveField else aboveIme
                    } else {
                        aboveIme
                    }
                } else {
                    aboveIme
                }
            }
            hasField -> {
                val aboveField = fieldBounds.top - viewH - (10f * density).roundToInt()
                if (aboveField >= minY) aboveField else fieldBounds.centerY() - viewH / 2
            }
            else -> (screenH * 0.52f).roundToInt()
        }
        return safeX to targetY.coerceIn(minY, maxY)
    }

    /** Clamps a freely dragged popup precisely inside the safe screen area with zero forced edge snapping. */
    fun clampFreePosition(
        x: Int,
        y: Int,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        edgeMarginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
    ): Pair<Int, Int> {
        val minX = edgeMarginPx.coerceAtLeast(0)
        val maxX = (screenW - edgeMarginPx - viewW).coerceAtLeast(minX)
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenH - bottomInsetPx - viewH).coerceAtLeast(minY)
        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    /** Restores an exact freely dragged position from normalized `(xFraction, yFraction)` coordinates. */
    fun positionFromFractions(
        xFraction: Float,
        yFraction: Float,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        edgeMarginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
    ): Pair<Int, Int> {
        val minX = edgeMarginPx.coerceAtLeast(0)
        val maxX = (screenW - edgeMarginPx - viewW).coerceAtLeast(minX)
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenH - bottomInsetPx - viewH).coerceAtLeast(minY)
        val usableW = (maxX - minX).coerceAtLeast(1)
        val usableH = (maxY - minY).coerceAtLeast(1)
        val x = (minX + usableW * xFraction.coerceIn(0f, 1f)).roundToInt().coerceIn(minX, maxX)
        val y = (minY + usableH * yFraction.coerceIn(0f, 1f)).roundToInt().coerceIn(minY, maxY)
        return x to y
    }

    /** Converts a pixel `(x, y)` top-left position into normalized `(xFraction, yFraction)` for saving. */
    fun toFractions(
        x: Int,
        y: Int,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        edgeMarginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
    ): Pair<Float, Float> {
        val minX = edgeMarginPx.coerceAtLeast(0)
        val maxX = (screenW - edgeMarginPx - viewW).coerceAtLeast(minX)
        val minY = topInsetPx.coerceAtLeast(0)
        val maxY = (screenH - bottomInsetPx - viewH).coerceAtLeast(minY)
        val fx = ((x - minX).toFloat() / (maxX - minX).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val fy = ((y - minY).toFloat() / (maxY - minY).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        return fx to fy
    }

    const val DOCK_CIRCLE_DIAMETER_DP = 60f
    const val DOCK_CIRCLE_GAP_DP = 28f
    const val DOCK_CIRCLE_OFFSET_X_DP = (DOCK_CIRCLE_DIAMETER_DP + DOCK_CIRCLE_GAP_DP) / 2f // 44 dp
    const val DOCK_CIRCLE_CENTER_ABOVE_INSET_DP = 68f // 16 dp pad + 16 dp label + 6 dp gap + 30 dp radius
    const val DOCK_HIT_RADIUS_DP = 56f

    /**
     * Hit-tests a screen point against the bottom-center dual dismiss dock:
     * left circle = [DismissTarget.HIDE_NOW] (`×`), right circle = [DismissTarget.SNOOZE] (`◷`).
     */
    fun hitTestDismissTarget(
        bubbleCenterX: Float,
        bubbleCenterY: Float,
        screenW: Int,
        screenH: Int,
        bottomInsetPx: Int,
        density: Float,
    ): DismissTarget {
        val dockCenterY = screenH - bottomInsetPx - (DOCK_CIRCLE_CENTER_ABOVE_INSET_DP * density)
        val offsetX = DOCK_CIRCLE_OFFSET_X_DP * density
        val radius = DOCK_HIT_RADIUS_DP * density
        val hideX = screenW / 2f - offsetX
        val snoozeX = screenW / 2f + offsetX

        val dHideSq = (bubbleCenterX - hideX) * (bubbleCenterX - hideX) +
            (bubbleCenterY - dockCenterY) * (bubbleCenterY - dockCenterY)
        val dSnoozeSq = (bubbleCenterX - snoozeX) * (bubbleCenterX - snoozeX) +
            (bubbleCenterY - dockCenterY) * (bubbleCenterY - dockCenterY)
        val rSq = radius * radius

        return when {
            dHideSq <= rSq && dHideSq <= dSnoozeSq -> DismissTarget.HIDE_NOW
            dSnoozeSq <= rSq -> DismissTarget.SNOOZE
            else -> DismissTarget.NONE
        }
    }

    /** Tests the user's finger position first, falling back to popup center so wide capsules drop easily. */
    fun hitTestDismissTargetWithPointer(
        pointerX: Float,
        pointerY: Float,
        bubbleCenterX: Float,
        bubbleCenterY: Float,
        screenW: Int,
        screenH: Int,
        bottomInsetPx: Int,
        density: Float,
    ): DismissTarget {
        val byPointer = hitTestDismissTarget(pointerX, pointerY, screenW, screenH, bottomInsetPx, density)
        if (byPointer != DismissTarget.NONE) return byPointer
        return hitTestDismissTarget(bubbleCenterX, bubbleCenterY, screenW, screenH, bottomInsetPx, density)
    }

    /**
     * Keeps the bottom edge pinned (so live words expand upward above the capsule) and pins the
     * nearest horizontal edge (right edge in right half, left edge in left half) on WRAP_CONTENT resizes.
     */
    fun compensateAnchorOnResize(
        currentX: Int,
        currentY: Int,
        oldW: Int,
        oldH: Int,
        newW: Int,
        newH: Int,
        screenW: Int,
        screenH: Int,
        edgeMarginPx: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        pinBottom: Boolean = true,
    ): Pair<Int, Int> {
        val nextX = if (oldW > 0 && newW > 0 && (currentX + oldW / 2f) >= (screenW / 2f)) {
            currentX - (newW - oldW)
        } else {
            currentX
        }
        val nextY = if (pinBottom && oldH > 0 && newH > 0) {
            currentY - (newH - oldH)
        } else {
            currentY
        }
        return clampFreePosition(
            x = nextX,
            y = nextY,
            viewW = newW.coerceAtLeast(1),
            viewH = newH.coerceAtLeast(1),
            screenW = screenW,
            screenH = screenH,
            edgeMarginPx = edgeMarginPx,
            topInsetPx = topInsetPx,
            bottomInsetPx = bottomInsetPx,
        )
    }
}
