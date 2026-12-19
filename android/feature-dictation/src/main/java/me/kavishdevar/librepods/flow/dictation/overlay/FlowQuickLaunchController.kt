package me.kavishdevar.librepods.flow.dictation.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Displays a sleek, translucent Apple-style Liquid Glass quick-mic bubble whenever Jake taps into
 * any editable text field across apps (when Accessibility is connected and enabled in Flow settings).
 *
 * One tap starts Flow immediately via Android 17 WIU trampoline [FlowTriggerActivity.launchStart].
 * Dragging repositions smoothly with a calm decelerate settle; flicking off-edge hides it until the next field focus.
 */
class FlowQuickLaunchController(
    private val context: Context,
) : LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var activeWm: WindowManager? = null
    private var bubbleView: ComposeView? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var systemBlur: FlowSystemBlur? = null
    private var settleAnim: ValueAnimator? = null
    private var dismissedForCurrentFocus = false
    private var lastAnchorPackage: String? = null

    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    fun showForField(packageName: String?, fieldBounds: Rect?) {
        if (packageName != lastAnchorPackage) {
            dismissedForCurrentFocus = false
            lastAnchorPackage = packageName
        }
        if (dismissedForCurrentFocus || FlowHostBridge.isOverlaySuppressed()) return

        val accessWm = FlowHostBridge.accessibilityWindowManager?.invoke()
        val useAccess = accessWm != null
        val wm = accessWm ?: context.getSystemService(WindowManager::class.java) ?: return
        if (!useAccess && !Settings.canDrawOverlays(context)) return

        val dm = context.resources.displayMetrics
        val density = dm.density
        val edgeMarginPx = ((FlowHostBridge.edgeMarginDpProvider?.invoke() ?: 10f) * density).roundToInt()
        val sizePx = (44f * density).roundToInt()
        val topInsetPx = resolveTopInsetPx(density)
        val bottomInsetPx = (48f * density).roundToInt()

        val targetX = (dm.widthPixels - edgeMarginPx - sizePx).coerceAtLeast(edgeMarginPx)
        val targetY = computeSafeY(fieldBounds, sizePx, dm.heightPixels, topInsetPx, bottomInsetPx, density)

        val existing = bubbleView
        val existingLp = bubbleLp
        if (existing != null && existingLp != null) {
            if (abs(existingLp.y - targetY) > (24f * density).roundToInt()) {
                existingLp.y = targetY
                runCatching { activeWm?.updateViewLayout(existing, existingLp) }
            }
            return
        }

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val reduceTransparency = FlowHostBridge.isReduceTransparencyEnabled(context)
        val blurEnabled = !reduceTransparency && FlowSystemBlur.isEnabled(wm)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (useAccess) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = targetX
            y = targetY
            title = "pro · Flow Quick Mic"
            windowAnimations = 0
        }

        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@FlowQuickLaunchController)
            setViewTreeSavedStateRegistryOwner(this@FlowQuickLaunchController)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                FlowQuickMicBubble(
                    dark = isDark,
                    solid = reduceTransparency,
                    hasBlurredWindow = blurEnabled,
                    onClick = { FlowTriggerActivity.launchStart(context) },
                )
            }
            if (blurEnabled) {
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        post {
                            if (bubbleView !== v) return@post
                            val b = FlowSystemBlur.create(v) ?: return@post
                            systemBlur = b
                            val radiusPx = (18f * density).roundToInt()
                            val cornerPx = (22f * density)
                            val tint = if (isDark) 0x520B0C10 else 0x45FFFFFF
                            b.applyTo(v, radiusPx, cornerPx, tint)
                        }
                    }

                    override fun onViewDetachedFromWindow(v: View) {
                        systemBlur?.clearFrom(v)
                        systemBlur = null
                    }
                })
            }
            setOnTouchListener(
                BubbleDragListener(
                    wm = wm,
                    view = this,
                    lp = lp,
                    screenW = dm.widthPixels,
                    screenH = dm.heightPixels,
                    edgeMarginPx = edgeMarginPx,
                    topInsetPx = topInsetPx,
                    bottomInsetPx = bottomInsetPx,
                    density = density,
                    onFlickDismiss = {
                        dismissedForCurrentFocus = true
                        hide(resetDismissFlag = false)
                    },
                    onAnimateStart = { anim ->
                        settleAnim?.cancel()
                        settleAnim = anim
                    },
                )
            )
        }

        runCatching {
            wm.addView(view, lp)
            bubbleView = view
            bubbleLp = lp
            activeWm = wm
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }.onFailure {
            Log.d(TAG, "Quick-mic bubble not attached: ${it.message}")
        }
    }

    fun hide(resetDismissFlag: Boolean = true) {
        if (resetDismissFlag) {
            dismissedForCurrentFocus = false
            lastAnchorPackage = null
        }
        settleAnim?.cancel()
        settleAnim = null
        val v = bubbleView ?: return
        bubbleView = null
        bubbleLp = null
        systemBlur?.clearFrom(v)
        systemBlur = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runCatching { activeWm?.removeViewImmediate(v) }
        activeWm = null
    }

    private fun computeSafeY(
        fieldBounds: Rect?,
        sizePx: Int,
        screenH: Int,
        topInsetPx: Int,
        bottomInsetPx: Int,
        density: Float,
    ): Int {
        val maxY = (screenH - bottomInsetPx - sizePx).coerceAtLeast(topInsetPx)
        if (fieldBounds == null || fieldBounds.isEmpty) {
            return (screenH * 0.44f).roundToInt().coerceIn(topInsetPx, maxY)
        }
        // Sit right alongside the upper edge of the focused input box without covering typed text.
        val above = fieldBounds.top - sizePx - (10f * density).roundToInt()
        return if (above >= topInsetPx) above else (fieldBounds.centerY() - sizePx / 2).coerceIn(topInsetPx, maxY)
    }

    private fun resolveTopInsetPx(density: Float): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val sb = if (resId > 0) context.resources.getDimensionPixelSize(resId) else (32f * density).roundToInt()
        return sb + (14f * density).roundToInt()
    }

    private class BubbleDragListener(
        private val wm: WindowManager,
        private val view: View,
        private val lp: WindowManager.LayoutParams,
        private val screenW: Int,
        private val screenH: Int,
        private val edgeMarginPx: Int,
        private val topInsetPx: Int,
        private val bottomInsetPx: Int,
        private val density: Float,
        private val onFlickDismiss: () -> Unit,
        private val onAnimateStart: (ValueAnimator) -> Unit,
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var dragging = false
        private var vt: VelocityTracker? = null

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x; startY = lp.y
                    touchX = event.rawX; touchY = event.rawY
                    dragging = false
                    vt?.recycle()
                    vt = VelocityTracker.obtain().apply { addMovement(event) }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(event)
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!dragging && (abs(dx) > 10f * density || abs(dy) > 10f * density)) dragging = true
                    if (dragging) {
                        lp.x = startX + dx.roundToInt()
                        lp.y = (startY + dy.roundToInt()).coerceAtLeast(topInsetPx)
                        runCatching { wm.updateViewLayout(view, lp) }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(event)
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    if (dragging) {
                        dragging = false
                        val dx = event.rawX - touchX
                        val dy = event.rawY - touchY
                        val vw = view.width.coerceAtLeast(48)
                        val vh = view.height.coerceAtLeast(48)
                        val snap = OverlaySnapMath.snapTarget(
                            currentX = lp.x, currentY = lp.y, viewW = vw, viewH = vh,
                            screenW = screenW, screenH = screenH, edgeMarginPx = edgeMarginPx,
                            topInsetPx = topInsetPx, bottomInsetPx = bottomInsetPx, allowTopCenter = false,
                        )
                        if (event.actionMasked == MotionEvent.ACTION_UP &&
                            OverlaySnapMath.shouldSwipeDismiss(dx, dy, vx, vy, snap.anchorEdge, density)
                        ) {
                            onFlickDismiss()
                            return true
                        }
                        val fromX = lp.x; val fromY = lp.y
                        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                            duration = 200L
                            interpolator = DecelerateInterpolator(1.6f)
                            addUpdateListener { a ->
                                val t = a.animatedValue as Float
                                lp.x = (fromX + (snap.x - fromX) * t).roundToInt()
                                lp.y = (fromY + (snap.y - fromY) * t).roundToInt()
                                runCatching { wm.updateViewLayout(view, lp) }
                            }
                        }
                        onAnimateStart(anim)
                        anim.start()
                        return true
                    }
                }
            }
            return false
        }
    }

    private companion object {
        const val TAG = "FlowQuickLaunch"
    }
}

/**
 * Translucent Apple-style Liquid Glass 44 dp quick-start mic orb matching the AirPods Settings button.
 */
@Composable
fun FlowQuickMicBubble(
    dark: Boolean = true,
    solid: Boolean = false,
    hasBlurredWindow: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val ink = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .flowLiquidGlass(
                shape = CircleShape,
                dark = dark,
                solid = solid,
                accentGlow = Color(0xFF0091FF).copy(alpha = 0.25f),
                hasBlurredWindow = hasBlurredWindow,
                elevation = if (hasBlurredWindow) 0.dp else 10.dp,
            )
            .semantics { contentDescription = "Start Flow voice dictation" }
            .clickable(role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        // Crisp 5-bar mini waveform mark mirroring the Flow tab icon
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf(7.dp, 13.dp, 18.dp, 12.dp, 7.dp).forEach { h ->
                Box(
                    Modifier
                        .width(2.2.dp)
                        .height(h)
                        .clip(RoundedCornerShape(50))
                        .background(ink)
                )
            }
        }
    }
}
