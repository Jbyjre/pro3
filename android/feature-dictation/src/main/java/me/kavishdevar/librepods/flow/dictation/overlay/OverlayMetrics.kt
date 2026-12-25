package me.kavishdevar.librepods.flow.dictation.overlay

import android.content.Context
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import kotlin.math.roundToInt

/**
 * Live screen dimensions and safe insets read from `WindowManager.currentWindowMetrics`
 * so overlays never rely on stale `resources.displayMetrics` or hardcoded nav-bar offsets.
 */
internal data class OverlayMetrics(
    val screenW: Int,
    val screenH: Int,
    val density: Float,
    val edgeMarginPx: Int,
    val topInsetPx: Int,
    val bottomInsetPx: Int,
) {
    companion object {
        fun read(context: Context, wm: WindowManager?): OverlayMetrics {
            val dm = context.resources.displayMetrics
            val density = dm.density.coerceAtLeast(0.5f)
            val edgeMarginPx = ((FlowHostBridge.edgeMarginDpProvider?.invoke() ?: 10f) * density).roundToInt()

            var width = dm.widthPixels
            var height = dm.heightPixels
            var topInset = 0
            var bottomInset = 0

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
                runCatching {
                    val metrics = wm.currentWindowMetrics
                    val bounds = metrics.bounds
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        width = bounds.width()
                        height = bounds.height()
                    }
                    val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.statusBars() or
                            WindowInsets.Type.displayCutout() or
                            WindowInsets.Type.navigationBars()
                    )
                    topInset = insets.top
                    bottomInset = insets.bottom
                }
            }

            val statusResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            val resStatus = if (statusResId > 0) context.resources.getDimensionPixelSize(statusResId) else 0
            val safeTop = maxOf(topInset, resStatus, (24f * density).roundToInt()) + (10f * density).roundToInt()
            val safeBottom = maxOf(bottomInset, (16f * density).roundToInt())

            return OverlayMetrics(
                screenW = width.coerceAtLeast(1),
                screenH = height.coerceAtLeast(1),
                density = density,
                edgeMarginPx = edgeMarginPx,
                topInsetPx = safeTop,
                bottomInsetPx = safeBottom,
            )
        }
    }
}
