package me.kavishdevar.librepods.flow.dictation.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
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
import me.kavishdevar.librepods.flow.asr.model.BubbleSize
import me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Displays a compact, Wispr Flow-style quick-start bubble right above the right edge of the
 * soft keyboard whenever Jake taps into a text field or starts typing across apps.
 *
 * - Updates style (`WISPR_FLOW` vs Liquid Glass) and size (`Compact` / `Standard` / `Large`) INSTANTLY.
 * - Holding (~260 ms) or dragging raises the bottom X / Snooze dock.
 * - Releasing anywhere else saves the exact custom position precisely (zero forced edge snap).
 */
class FlowQuickLaunchController(
    private val context: Context,
    private val settingsStore: FlowSettingsStore,
    private val dismissDock: FlowDismissDockController,
    private val onDismissNow: (packageName: String?) -> Unit = {},
    private val onSnooze: () -> Unit = {},
) : LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var activeWm: WindowManager? = null
    private var container: DraggableOverlayContainer? = null
    private var bubbleView: ComposeView? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var systemBlur by androidx.compose.runtime.mutableStateOf<FlowSystemBlur?>(null)
    private var currentPackageName: String? = null

    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    fun showForField(
        packageName: String?,
        fieldBounds: Rect?,
        keyboardBounds: Rect? = null,
    ) {
        if (FlowHostBridge.isOverlaySuppressed()) return
        currentPackageName = packageName

        val accessWm = FlowHostBridge.accessibilityWindowManager?.invoke()
        val useAccess = accessWm != null
        val wm = accessWm ?: context.getSystemService(WindowManager::class.java) ?: return
        if (!useAccess && !Settings.canDrawOverlays(context)) return

        val settings = settingsStore.current
        val metrics = OverlayMetrics.read(context, wm)
        val density = metrics.density
        val scale = settings.bubbleSize.scale
        val isWispr = settings.floatingUiStyle == FloatingUiStyle.WISPR_FLOW
        val estW = ((if (isWispr) 48f else 44f) * scale * density).roundToInt()
        val estH = ((if (isWispr) 38f else 44f) * scale * density).roundToInt()

        val (targetX, targetY) = if (settings.hasCustomQuickBubblePosition) {
            val (fx, fy) = OverlaySnapMath.positionFromFractions(
                xFraction = settings.quickBubbleXFraction,
                yFraction = settings.quickBubbleYFraction,
                viewW = estW,
                viewH = estH,
                screenW = metrics.screenW,
                screenH = metrics.screenH,
                edgeMarginPx = metrics.edgeMarginPx,
                topInsetPx = metrics.topInsetPx,
                bottomInsetPx = metrics.bottomInsetPx,
            )
            // Always stay clear above the open soft keyboard even when using a custom resting spot.
            val maxAboveIme = keyboardBounds?.takeIf { !it.isEmpty && it.height() > 100 }
                ?.let { (it.top - estH - (12f * density).roundToInt()).coerceAtLeast(metrics.topInsetPx) }
                ?: fy
            fx to minOf(fy, maxAboveIme)
        } else {
            OverlaySnapMath.positionAboveKeyboardRight(
                viewW = estW,
                viewH = estH,
                screenW = metrics.screenW,
                screenH = metrics.screenH,
                edgeMarginPx = metrics.edgeMarginPx,
                topInsetPx = metrics.topInsetPx,
                bottomInsetPx = metrics.bottomInsetPx,
                keyboardBounds = keyboardBounds,
                fieldBounds = fieldBounds,
                density = density,
            )
        }

        val existing = container
        val existingLp = bubbleLp
        if (existing != null && existingLp != null) {
            if (existing.isDragging) return
            val moveSlop = (8f * density).roundToInt()
            if (abs(existingLp.x - targetX) > moveSlop || abs(existingLp.y - targetY) > moveSlop) {
                existing.animateToPosition(targetX, targetY)
            }
            return
        }

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val reduceTransparency = FlowHostBridge.isReduceTransparencyEnabled(context)
        val platformBlurAvailable = !reduceTransparency && FlowSystemBlur.isEnabled(wm)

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

        val compose = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@FlowQuickLaunchController)
            setViewTreeSavedStateRegistryOwner(this@FlowQuickLaunchController)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val cfg by settingsStore.state.collectAsState()
                val wispr = cfg.floatingUiStyle == FloatingUiStyle.WISPR_FLOW
                val windowBlurred = platformBlurAvailable && !wispr

                LaunchedEffect(cfg.floatingUiStyle, cfg.bubbleSize, windowBlurred, systemBlur) {
                    val b = systemBlur ?: return@LaunchedEffect
                    if (windowBlurred) {
                        val radiusPx = (18f * density).roundToInt()
                        val rawCornerPx = 22f * cfg.bubbleSize.scale * density
                        val clampedCorner = if (height > 0) minOf(rawCornerPx, height / 2f) else rawCornerPx
                        val tint = if (isDark) 0x520B0C10 else 0x45FFFFFF
                        b.applyTo(this@apply, radiusPx, clampedCorner, tint)
                    } else {
                        b.clearFrom(this@apply)
                    }
                }

                FlowQuickMicBubble(
                    dark = isDark,
                    solid = reduceTransparency,
                    hasBlurredWindow = windowBlurred,
                    wisprStyle = wispr,
                    bubbleSize = cfg.bubbleSize,
                    onClick = {
                        val curLp = bubbleLp
                        val root = container
                        if (curLp != null) {
                            val w = root?.width?.takeIf { it > 0 } ?: estW
                            val h = root?.height?.takeIf { it > 0 } ?: estH
                            FlowHostBridge.lastQuickBubbleAnchor =
                                me.kavishdevar.librepods.flow.dictation.bridge.OverlayAnchorSnapshot(
                                    rightX = curLp.x + w,
                                    bottomY = curLp.y + h,
                                    updatedAtMs = android.os.SystemClock.elapsedRealtime(),
                                )
                        }
                        FlowTriggerActivity.launchStart(context)
                    },
                )
            }
            if (platformBlurAvailable) {
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        post {
                            if (bubbleView !== v) return@post
                            val b = FlowSystemBlur.create(v) ?: return@post
                            systemBlur = b
                            val cfgNow = settingsStore.current
                            if (cfgNow.floatingUiStyle != FloatingUiStyle.WISPR_FLOW) {
                                val radiusPx = (18f * density).roundToInt()
                                val rawCornerPx = 22f * cfgNow.bubbleSize.scale * density
                                val clampedCorner = if (v.height > 0) minOf(rawCornerPx, v.height / 2f) else rawCornerPx
                                val tint = if (isDark) 0x520B0C10 else 0x45FFFFFF
                                b.applyTo(v, radiusPx, clampedCorner, tint)
                            }
                        }
                    }

                    override fun onViewDetachedFromWindow(v: View) {
                        systemBlur?.clearFrom(v)
                        systemBlur = null
                    }
                })
            }
        }

        val dragRoot = DraggableOverlayContainer(context).apply {
            setViewTreeLifecycleOwner(this@FlowQuickLaunchController)
            setViewTreeSavedStateRegistryOwner(this@FlowQuickLaunchController)
            addView(compose)
            pinBottomOnResize = true
            reduceMotionProvider = { FlowHostBridge.isReduceMotionEnabled(context) }
            lpProvider = { bubbleLp }
            wmProvider = { activeWm }
            boundsProvider = {
                val live = OverlayMetrics.read(context, activeWm)
                DraggableOverlayContainer.DragBounds(
                    screenW = live.screenW,
                    screenH = live.screenH,
                    edgeMarginPx = live.edgeMarginPx,
                    topInsetPx = live.topInsetPx,
                    bottomInsetPx = live.bottomInsetPx,
                    density = live.density,
                )
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    if (container === v) {
                        container = null
                        bubbleView = null
                        bubbleLp = null
                        activeWm = null
                        systemBlur = null
                        lifecycleRegistry.currentState = Lifecycle.State.CREATED
                    }
                }
            })
            onHoldOrDragStart = {
                dismissDock.showDock(settingsStore.current.bubbleSnoozeMinutes)
            }
            onDragMove = { _, _, hovered ->
                dismissDock.setHovered(hovered)
            }
            onDragCancelled = {
                dismissDock.hideDock()
            }
            onDropFree = { finalX, finalY ->
                dismissDock.hideDock()
                val live = OverlayMetrics.read(context, activeWm)
                val vw = width.coerceAtLeast(estW)
                val vh = height.coerceAtLeast(estH)
                val (fx, fy) = OverlaySnapMath.toFractions(
                    x = finalX,
                    y = finalY,
                    viewW = vw,
                    viewH = vh,
                    screenW = live.screenW,
                    screenH = live.screenH,
                    edgeMarginPx = live.edgeMarginPx,
                    topInsetPx = live.topInsetPx,
                    bottomInsetPx = live.bottomInsetPx,
                )
                settingsStore.update {
                    it.copy(
                        quickBubbleXFraction = fx,
                        quickBubbleYFraction = fy,
                        hasCustomQuickBubblePosition = true,
                    )
                }
            }
            onDropTarget = { target ->
                val pkg = currentPackageName
                when (target) {
                    OverlaySnapMath.DismissTarget.HIDE_NOW -> {
                        dismissDock.hideDock()
                        dismissDock.showBriefToast("Hidden for 2 min · Shortcut still works", 2_000L)
                        hide()
                        onDismissNow(pkg)
                    }
                    OverlaySnapMath.DismissTarget.SNOOZE -> {
                        val mins = settingsStore.current.bubbleSnoozeMinutes
                        dismissDock.hideDock()
                        dismissDock.showBriefToast("Flow snoozed for $mins min · Shortcut still works", 2_500L)
                        hide()
                        onSnooze()
                    }
                    OverlaySnapMath.DismissTarget.NONE -> dismissDock.hideDock()
                }
            }
        }

        runCatching {
            wm.addView(dragRoot, lp)
            container = dragRoot
            bubbleView = compose
            bubbleLp = lp
            activeWm = wm
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }.onFailure {
            Log.d(TAG, "Quick-mic bubble not attached: ${it.message}")
        }
    }

    fun hide() {
        dismissDock.hideDock()
        val v = container ?: return
        val bv = bubbleView
        container = null
        bubbleView = null
        bubbleLp = null
        if (bv != null) systemBlur?.clearFrom(bv)
        systemBlur = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runCatching { activeWm?.removeViewImmediate(v) }
        activeWm = null
    }

    private companion object {
        const val TAG = "FlowQuickLaunch"
    }
}

/**
 * Compact quick-start Flow bubble matching either the crisp dark **Wispr Flow** capsule or
 * Apple **Liquid Glass** orb, scaled instantly by [bubbleSize].
 */
@Composable
fun FlowQuickMicBubble(
    dark: Boolean = true,
    solid: Boolean = false,
    hasBlurredWindow: Boolean = false,
    wisprStyle: Boolean = true,
    bubbleSize: BubbleSize = BubbleSize.STANDARD,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val s = bubbleSize.scale
    val barHeights = listOf((7f * s).dp, (13f * s).dp, (18f * s).dp, (12f * s).dp, (7f * s).dp)

    if (wisprStyle) {
        val pillShape = RoundedCornerShape(50)
        Box(
            modifier = modifier
                .width((48f * s).dp)
                .height((38f * s).dp)
                .shadow(
                    elevation = 10.dp,
                    shape = pillShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.45f),
                    spotColor = Color.Black.copy(alpha = 0.55f),
                )
                .clip(pillShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF1D1F25), Color(0xFF0E0F13))
                    )
                )
                .border(0.9.dp, Color.White.copy(alpha = 0.22f), pillShape)
                .semantics { contentDescription = "Start Flow voice dictation" }
                .clickable(role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy((2.4f * s).dp),
            ) {
                barHeights.forEach { h ->
                    Box(
                        Modifier
                            .width((2.5f * s).dp)
                            .height(h)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White)
                    )
                }
            }
        }
        return
    }

    val ink = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    Box(
        modifier = modifier
            .size((44f * s).dp)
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
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((2f * s).dp),
        ) {
            barHeights.forEach { h ->
                Box(
                    Modifier
                        .width((2.2f * s).dp)
                        .height(h)
                        .clip(RoundedCornerShape(50))
                        .background(ink)
                )
            }
        }
    }
}
