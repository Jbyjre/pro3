package me.kavishdevar.librepods.flow.dictation.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.flow.MutableStateFlow
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Bottom-center dual dismiss / snooze dock that slides up smoothly whenever the user holds (~260 ms)
 * or drags a Flow bubble/popup (matching Wispr Flow's X-to-dismiss + timed snooze muscle memory).
 *
 * Non-focusable & non-touchable so touches pass straight through to the dragged popup and underlying apps.
 */
class FlowDismissDockController(
    private val context: Context,
) : LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val handler = Handler(Looper.getMainLooper())
    private var activeWm: WindowManager? = null
    private var dockView: ComposeView? = null
    private var hideToastRunnable: Runnable? = null
    private var hideDockRunnable: Runnable? = null

    private val dockVisible = MutableStateFlow(false)
    private val hoveredTarget = MutableStateFlow(OverlaySnapMath.DismissTarget.NONE)
    private val snoozeMinutesFlow = MutableStateFlow(15)
    private val toastMessageFlow = MutableStateFlow<String?>(null)

    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    fun showDock(snoozeMinutes: Int) {
        hideDockRunnable?.let { handler.removeCallbacks(it) }
        hideDockRunnable = null
        snoozeMinutesFlow.value = snoozeMinutes
        hoveredTarget.value = OverlaySnapMath.DismissTarget.NONE
        toastMessageFlow.value = null
        ensureAttached()
        dockVisible.value = true
    }

    fun setHovered(target: OverlaySnapMath.DismissTarget) {
        hoveredTarget.value = target
    }

    fun hideDock() {
        dockVisible.value = false
        hoveredTarget.value = OverlaySnapMath.DismissTarget.NONE
        if (toastMessageFlow.value == null) {
            scheduleDetach(220L)
        }
    }

    fun showBriefToast(message: String, durationMs: Long = 2_400L) {
        hideDockRunnable?.let { handler.removeCallbacks(it) }
        hideDockRunnable = null
        hideToastRunnable?.let { handler.removeCallbacks(it) }
        dockVisible.value = false
        hoveredTarget.value = OverlaySnapMath.DismissTarget.NONE
        toastMessageFlow.value = message
        ensureAttached()
        val r = Runnable {
            toastMessageFlow.value = null
            scheduleDetach(260L)
        }
        hideToastRunnable = r
        handler.postDelayed(r, durationMs)
    }

    private fun scheduleDetach(delayMs: Long) {
        hideDockRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!dockVisible.value && toastMessageFlow.value == null) {
                detachImmediate()
            }
        }
        hideDockRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun ensureAttached() {
        if (dockView != null) return
        val accessWm = FlowHostBridge.accessibilityWindowManager?.invoke()
        val useAccess = accessWm != null
        val wm = accessWm ?: context.getSystemService(WindowManager::class.java) ?: return
        if (!useAccess && !Settings.canDrawOverlays(context)) return

        val density = context.resources.displayMetrics.density
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            (176f * density).roundToInt(),
            if (useAccess) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (28f * density).roundToInt()
            title = "pro · Flow Dismiss Dock"
            windowAnimations = 0
        }

        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@FlowDismissDockController)
            setViewTreeSavedStateRegistryOwner(this@FlowDismissDockController)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val visible by dockVisible.collectAsState()
                val hovered by hoveredTarget.collectAsState()
                val snoozeMin by snoozeMinutesFlow.collectAsState()
                val toast by toastMessageFlow.collectAsState()
                FlowDismissDockContent(
                    visible = visible,
                    hovered = hovered,
                    snoozeMinutes = snoozeMin,
                    toastMessage = toast,
                )
            }
        }
        runCatching {
            wm.addView(view, lp)
            dockView = view
            activeWm = wm
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
    }

    fun detachImmediate() {
        hideDockRunnable?.let { handler.removeCallbacks(it) }
        hideDockRunnable = null
        hideToastRunnable?.let { handler.removeCallbacks(it) }
        hideToastRunnable = null
        val v = dockView ?: return
        dockView = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runCatching { activeWm?.removeViewImmediate(v) }
        activeWm = null
    }
}

@Composable
internal fun FlowDismissDockContent(
    visible: Boolean,
    hovered: OverlaySnapMath.DismissTarget,
    snoozeMinutes: Int,
    toastMessage: String?,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DockCircle(
                    active = hovered == OverlaySnapMath.DismissTarget.HIDE_NOW,
                    activeColor = Color(0xFFFF453A),
                    label = "Hide",
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Hide now",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
                DockCircle(
                    active = hovered == OverlaySnapMath.DismissTarget.SNOOZE,
                    activeColor = Color(0xFFFF9F0A),
                    label = "${snoozeMinutes}m",
                ) {
                    Text(
                        text = "${snoozeMinutes}m",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = !visible && !toastMessage.isNullOrBlank(),
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xE8131418))
                    .border(0.8.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(50))
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(
                    text = toastMessage.orEmpty(),
                    color = Color(0xFFF5F5F7),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun DockCircle(
    active: Boolean,
    activeColor: Color,
    label: String,
    icon: @Composable () -> Unit,
) {
    val scale by animateFloatAsState(
        targetValue = if (active) 1.18f else 1.0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "dock-circle-$label",
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .scale(scale)
                .clip(CircleShape)
                .background(if (active) activeColor.copy(alpha = 0.92f) else Color(0xD815161B))
                .border(
                    width = if (active) 1.5.dp else 1.dp,
                    color = if (active) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.28f),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
        Text(
            text = label,
            color = if (active) Color.White else Color.White.copy(alpha = 0.82f),
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

/**
 * Touch-intercepting overlay container that separates taps from drags cleanly:
 * - Short taps pass directly to Compose buttons/clickable children without interference.
 * - Holding for ~260 ms OR dragging past touch slop slides up the bottom X / Snooze dock.
 * - Moving freely places the popup EXACTLY where dropped (no violent edge snapping).
 * - Dropping inside the bottom X or Snooze target fires [onDropTarget].
 */
internal class DraggableOverlayContainer(
    context: Context,
) : FrameLayout(context) {

    var onHoldOrDragStart: (() -> Unit)? = null
    var onDragMove: ((newX: Int, newY: Int, hovered: OverlaySnapMath.DismissTarget) -> Unit)? = null
    var onDropFree: ((finalX: Int, finalY: Int) -> Unit)? = null
    var onDropTarget: ((OverlaySnapMath.DismissTarget) -> Unit)? = null
    var onDragCancelled: (() -> Unit)? = null
    var lpProvider: (() -> WindowManager.LayoutParams?)? = null
    var wmProvider: (() -> WindowManager?)? = null
    var boundsProvider: (() -> DragBounds)? = null

    data class DragBounds(
        val screenW: Int,
        val screenH: Int,
        val edgeMarginPx: Int,
        val topInsetPx: Int,
        val bottomInsetPx: Int,
        val density: Float,
    )

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.coerceAtLeast(10)
    private val holdHandler = Handler(Looper.getMainLooper())
    private var downRawX = 0f
    private var downRawY = 0f
    private var startLpX = 0
    private var startLpY = 0
    private var dragging = false
    private var holdFired = false
    private var lastHovered = OverlaySnapMath.DismissTarget.NONE

    private val holdRunnable = Runnable {
        if (!dragging) {
            holdFired = true
            dragging = true
            lastHovered = OverlaySnapMath.DismissTarget.NONE
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            parent?.requestDisallowInterceptTouchEvent(true)
            onHoldOrDragStart?.invoke()
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val lp = lpProvider?.invoke() ?: return false
                downRawX = ev.rawX
                downRawY = ev.rawY
                startLpX = lp.x
                startLpY = lp.y
                dragging = false
                holdFired = false
                lastHovered = OverlaySnapMath.DismissTarget.NONE
                holdHandler.removeCallbacks(holdRunnable)
                holdHandler.postDelayed(holdRunnable, HOLD_TO_REVEAL_MS)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (holdFired || abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    holdHandler.removeCallbacks(holdRunnable)
                    if (!dragging) {
                        dragging = true
                        onHoldOrDragStart?.invoke()
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                holdHandler.removeCallbacks(holdRunnable)
                if (holdFired) {
                    holdFired = false
                    dragging = false
                    onDragCancelled?.invoke()
                    return true
                }
            }
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val lp = lpProvider?.invoke() ?: return false
        val wm = wmProvider?.invoke() ?: return false
        val b = boundsProvider?.invoke() ?: return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val vw = width.coerceAtLeast(40)
                val vh = height.coerceAtLeast(40)
                val rawX = (startLpX + (ev.rawX - downRawX)).roundToInt()
                val rawY = (startLpY + (ev.rawY - downRawY)).roundToInt()
                // Allow dragging downward into the bottom dock region smoothly.
                val minX = b.edgeMarginPx.coerceAtLeast(0)
                val maxX = (b.screenW - b.edgeMarginPx - vw).coerceAtLeast(minX)
                val minY = b.topInsetPx.coerceAtLeast(0)
                val maxY = (b.screenH - vh).coerceAtLeast(minY)
                lp.x = rawX.coerceIn(minX, maxX)
                lp.y = rawY.coerceIn(minY, maxY)
                runCatching { wm.updateViewLayout(this, lp) }

                val hovered = OverlaySnapMath.hitTestDismissTarget(
                    bubbleCenterX = lp.x + vw / 2f,
                    bubbleCenterY = lp.y + vh / 2f,
                    screenW = b.screenW,
                    screenH = b.screenH,
                    bottomInsetPx = b.bottomInsetPx,
                    density = b.density,
                )
                if (hovered != lastHovered) {
                    lastHovered = hovered
                    if (hovered != OverlaySnapMath.DismissTarget.NONE) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                onDragMove?.invoke(lp.x, lp.y, hovered)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                holdHandler.removeCallbacks(holdRunnable)
                val target = lastHovered
                val wasDragging = dragging
                dragging = false
                holdFired = false
                lastHovered = OverlaySnapMath.DismissTarget.NONE
                if (wasDragging) {
                    if (ev.actionMasked == MotionEvent.ACTION_UP && target != OverlaySnapMath.DismissTarget.NONE) {
                        onDropTarget?.invoke(target)
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        val vw = width.coerceAtLeast(40)
                        val vh = height.coerceAtLeast(40)
                        val (cx, cy) = OverlaySnapMath.clampFreePosition(
                            x = lp.x,
                            y = lp.y,
                            viewW = vw,
                            viewH = vh,
                            screenW = b.screenW,
                            screenH = b.screenH,
                            edgeMarginPx = b.edgeMarginPx,
                            topInsetPx = b.topInsetPx,
                            bottomInsetPx = b.bottomInsetPx,
                        )
                        lp.x = cx
                        lp.y = cy
                        runCatching { wm.updateViewLayout(this, lp) }
                        onDropFree?.invoke(cx, cy)
                    } else {
                        onDragCancelled?.invoke()
                    }
                    return true
                }
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        holdHandler.removeCallbacks(holdRunnable)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val HOLD_TO_REVEAL_MS = 260L
    }
}
