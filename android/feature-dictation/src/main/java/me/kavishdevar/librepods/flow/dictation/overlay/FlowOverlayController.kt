package me.kavishdevar.librepods.flow.dictation.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle
import me.kavishdevar.librepods.flow.asr.model.OverlayAnchorEdge
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.controller.FlowDictationController
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.controller.FlowUiState
import me.kavishdevar.librepods.flow.dictation.service.FlowDictationService
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Smart Apple Liquid Glass floating overlay manager for Flow supporting:
 * - 3 Liquid Glass styles matching `pro`'s AirPods Settings button:
 *   [FloatingUiStyle.DYNAMIC_PILL], [FloatingUiStyle.FLOATING_ORB], [FloatingUiStyle.MINIMAL_BAR]
 * - Smooth calm magnetic edge-snapping respecting `PhoneProfile.edgeDp` (10 dp S26 FE / 18 dp Pixel 6 Pro)
 * - Real platform cross-window blur on single-capsule windows (`DYNAMIC_PILL` / `MINIMAL_BAR`)
 * - Automatic avoidance of the focused text input box
 * - 1-flick upward/edge swipe dismissal
 * - Live 5–6 spoken word preview window with 1-tap Hide
 */
class FlowOverlayController(
    private val context: Context,
    private val controller: FlowDictationController,
    private val settingsStore: FlowSettingsStore,
) : LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var activeWindowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var systemBlur: FlowSystemBlur? = null
    private var currentBlurStyle: FloatingUiStyle? = null
    private var snapAnimator: ValueAnimator? = null

    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    fun show(): Boolean {
        if (composeView != null) return true
        if (FlowHostBridge.isOverlaySuppressed()) return false

        val accessWm = FlowHostBridge.accessibilityWindowManager?.invoke()
        val useAccessOverlay = accessWm != null
        val wm = accessWm ?: context.getSystemService(WindowManager::class.java) ?: return false
        if (!useAccessOverlay && !Settings.canDrawOverlays(context)) return false

        val settings = settingsStore.current
        val dm = context.resources.displayMetrics
        val density = dm.density
        val edgeMarginPx = ((FlowHostBridge.edgeMarginDpProvider?.invoke() ?: 10f) * density).roundToInt()
        val topInsetPx = resolveTopInsetPx(density)
        val bottomInsetPx = (36f * density).roundToInt()
        val estW = when (settings.floatingUiStyle) {
            FloatingUiStyle.FLOATING_ORB -> (84f * density).roundToInt()
            FloatingUiStyle.MINIMAL_BAR -> (230f * density).roundToInt()
            FloatingUiStyle.DYNAMIC_PILL -> (320f * density).roundToInt()
        }
        val estH = (56f * density).roundToInt()

        val (startX, baseY) = OverlaySnapMath.positionFromAnchor(
            anchorEdge = settings.overlayAnchorEdge,
            yFraction = settings.overlayYFraction,
            viewW = estW,
            viewH = estH,
            screenW = dm.widthPixels,
            screenH = dm.heightPixels,
            edgeMarginPx = edgeMarginPx,
            topInsetPx = topInsetPx,
            bottomInsetPx = bottomInsetPx,
        )
        val safeY = OverlaySnapMath.avoidFocusedField(
            targetY = baseY,
            viewH = estH,
            focusedBounds = controller.uiState.value.focusedFieldBounds,
            screenH = dm.heightPixels,
            topInsetPx = topInsetPx,
            bottomInsetPx = bottomInsetPx,
        )

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val reduceTransparency = FlowHostBridge.isReduceTransparencyEnabled(context)
        val styleSupportsWindowBlur = settings.floatingUiStyle != FloatingUiStyle.FLOATING_ORB
        val blurEnabled = !reduceTransparency && styleSupportsWindowBlur && FlowSystemBlur.isEnabled(wm)
        currentBlurStyle = if (blurEnabled) settings.floatingUiStyle else null

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (useAccessOverlay) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = safeY
            title = "pro · Flow"
            windowAnimations = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@FlowOverlayController)
            setViewTreeSavedStateRegistryOwner(this@FlowOverlayController)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val ui by controller.uiState.collectAsState()
                val cfg by settingsStore.state.collectAsState()
                val windowBlurred = blurEnabled && cfg.floatingUiStyle != FloatingUiStyle.FLOATING_ORB
                FlowOverlayHost(
                    state = ui,
                    style = cfg.floatingUiStyle,
                    showWordTicker = cfg.showLiveWordTicker && !ui.liveTickerTemporarilyHidden,
                    dark = isDark,
                    solid = reduceTransparency,
                    hasBlurredWindow = windowBlurred,
                    anchorEdge = cfg.overlayAnchorEdge,
                    reduceMotion = FlowHostBridge.isReduceMotionEnabled(context),
                    onStop = { FlowDictationService.stop(context) },
                    onCancel = { FlowDictationService.cancel(context) },
                    onTogglePrivacy = { controller.togglePrivacyLock() },
                    onHideTicker = { controller.toggleLiveTickerHidden() },
                    onPasteOrCopy = { controller.pasteOrCopyReadyTranscript() },
                    onDismiss = {
                        controller.dismissBannerState()
                        dismiss()
                    },
                )
            }
            if (blurEnabled) {
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        post {
                            if (composeView !== v) return@post
                            val activeStyle = currentBlurStyle ?: return@post
                            val b = FlowSystemBlur.create(v) ?: return@post
                            systemBlur = b
                            val radiusPx = (20f * density).roundToInt()
                            val cornerDp = if (activeStyle == FloatingUiStyle.DYNAMIC_PILL) 28f else 20f
                            val tint = if (isDark) 0x520B0C10 else 0x45FFFFFF
                            b.applyTo(v, radiusPx, cornerDp * density, tint)
                        }
                    }

                    override fun onViewDetachedFromWindow(v: View) {
                        systemBlur?.clearFrom(v)
                        systemBlur = null
                    }
                })
            }
            setOnTouchListener(
                SmartSnapDragListener(
                    wm = wm,
                    view = this,
                    lp = lp,
                    screenW = dm.widthPixels,
                    screenH = dm.heightPixels,
                    edgeMarginPx = edgeMarginPx,
                    topInsetPx = topInsetPx,
                    bottomInsetPx = bottomInsetPx,
                    density = density,
                    allowTopCenter = { settingsStore.current.floatingUiStyle != FloatingUiStyle.FLOATING_ORB },
                    reduceMotion = { FlowHostBridge.isReduceMotionEnabled(context) },
                    onSnapped = { edge, yFrac ->
                        settingsStore.update { it.copy(overlayAnchorEdge = edge, overlayYFraction = yFrac) }
                    },
                    onSwipeDismiss = {
                        if (controller.uiState.value.isActiveRecording) {
                            dismiss()
                        } else {
                            controller.dismissBannerState()
                            dismiss()
                        }
                    },
                    onAnimateStart = { anim ->
                        snapAnimator?.cancel()
                        snapAnimator = anim
                    },
                )
            )
        }

        return try {
            wm.addView(view, lp)
            composeView = view
            layoutParams = lp
            activeWindowManager = wm
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Could not attach Flow overlay: ${t.message}")
            false
        }
    }

    fun dismiss() {
        snapAnimator?.cancel()
        snapAnimator = null
        val v = composeView ?: return
        composeView = null
        layoutParams = null
        currentBlurStyle = null
        systemBlur?.clearFrom(v)
        systemBlur = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runCatching { activeWindowManager?.removeViewImmediate(v) }
        activeWindowManager = null
    }

    private fun resolveTopInsetPx(density: Float): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val sb = if (resId > 0) context.resources.getDimensionPixelSize(resId) else (32f * density).roundToInt()
        return sb + (14f * density).roundToInt()
    }

    /** Drags smoothly and settles calmly to the closest magnetic edge with zero overshoot snapping. */
    private class SmartSnapDragListener(
        private val wm: WindowManager,
        private val view: View,
        private val lp: WindowManager.LayoutParams,
        private val screenW: Int,
        private val screenH: Int,
        private val edgeMarginPx: Int,
        private val topInsetPx: Int,
        private val bottomInsetPx: Int,
        private val density: Float,
        private val allowTopCenter: () -> Boolean,
        private val reduceMotion: () -> Boolean,
        private val onSnapped: (OverlayAnchorEdge, Float) -> Unit,
        private val onSwipeDismiss: () -> Unit,
        private val onAnimateStart: (ValueAnimator) -> Unit,
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var dragging = false
        private var velocityTracker: VelocityTracker? = null

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragging = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!dragging && (abs(dx) > 12f * density || abs(dy) > 12f * density)) {
                        dragging = true
                    }
                    if (dragging) {
                        lp.x = startX + dx.roundToInt()
                        lp.y = (startY + dy.roundToInt()).coerceAtLeast(16)
                        runCatching { wm.updateViewLayout(view, lp) }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.addMovement(event)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    if (dragging) {
                        dragging = false
                        val dx = event.rawX - touchX
                        val dy = event.rawY - touchY
                        val vw = view.width.coerceAtLeast(120)
                        val vh = view.height.coerceAtLeast(48)
                        val preSnap = OverlaySnapMath.snapTarget(
                            currentX = lp.x,
                            currentY = lp.y,
                            viewW = vw,
                            viewH = vh,
                            screenW = screenW,
                            screenH = screenH,
                            edgeMarginPx = edgeMarginPx,
                            topInsetPx = topInsetPx,
                            bottomInsetPx = bottomInsetPx,
                            allowTopCenter = allowTopCenter(),
                        )
                        if (event.actionMasked == MotionEvent.ACTION_UP &&
                            OverlaySnapMath.shouldSwipeDismiss(dx, dy, vx, vy, preSnap.anchorEdge, density)
                        ) {
                            onSwipeDismiss()
                            return true
                        }
                        onSnapped(preSnap.anchorEdge, preSnap.yFraction)
                        animateTo(preSnap.x, preSnap.y)
                        return true
                    }
                }
            }
            return false
        }

        private fun animateTo(targetX: Int, targetY: Int) {
            if (reduceMotion()) {
                lp.x = targetX
                lp.y = targetY
                runCatching { wm.updateViewLayout(view, lp) }
                return
            }
            val fromX = lp.x
            val fromY = lp.y
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 200L
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { a ->
                    val t = a.animatedValue as Float
                    lp.x = (fromX + (targetX - fromX) * t).roundToInt()
                    lp.y = (fromY + (targetY - fromY) * t).roundToInt()
                    runCatching { wm.updateViewLayout(view, lp) }
                }
            }
            onAnimateStart(anim)
            anim.start()
        }
    }

    private companion object {
        const val TAG = "FlowOverlay"
    }
}

/**
 * Dispatcher composable rendering the selected Apple Liquid Glass floating UI style cleanly.
 */
@Composable
fun FlowOverlayHost(
    state: FlowUiState,
    style: FloatingUiStyle,
    showWordTicker: Boolean,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onTogglePrivacy: () -> Unit,
    onHideTicker: () -> Unit,
    onPasteOrCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    solid: Boolean = false,
    hasBlurredWindow: Boolean = false,
    anchorEdge: OverlayAnchorEdge = OverlayAnchorEdge.RIGHT_EDGE,
    reduceMotion: Boolean = false,
) {
    when (style) {
        FloatingUiStyle.DYNAMIC_PILL -> FlowFloatingPill(
            state = state,
            showWordTicker = showWordTicker,
            onStop = onStop,
            onCancel = onCancel,
            onTogglePrivacy = onTogglePrivacy,
            onHideTicker = onHideTicker,
            onPasteOrCopy = onPasteOrCopy,
            onDismiss = onDismiss,
            modifier = modifier,
            dark = dark,
            solid = solid,
            hasBlurredWindow = hasBlurredWindow,
            reduceMotion = reduceMotion,
        )
        FloatingUiStyle.FLOATING_ORB -> FlowFloatingOrb(
            state = state,
            showWordTicker = showWordTicker,
            onStop = onStop,
            onCancel = onCancel,
            onHideTicker = onHideTicker,
            onPasteOrCopy = onPasteOrCopy,
            onDismiss = onDismiss,
            modifier = modifier,
            dark = dark,
            solid = solid,
            anchorEdge = anchorEdge,
            reduceMotion = reduceMotion,
        )
        FloatingUiStyle.MINIMAL_BAR -> FlowMinimalWhisperBar(
            state = state,
            showWordTicker = showWordTicker,
            onStop = onStop,
            onCancel = onCancel,
            onHideTicker = onHideTicker,
            onPasteOrCopy = onPasteOrCopy,
            onDismiss = onDismiss,
            modifier = modifier,
            dark = dark,
            solid = solid,
            hasBlurredWindow = hasBlurredWindow,
        )
    }
}

/**
 * Style 1: Apple Liquid Glass Dynamic Pill matching `pro`'s AirPods Settings button refraction,
 * with a live 5–6 spoken word preview strip (1-tap hideable) and Artifact Mode Paste/Copy.
 */
@Composable
fun FlowFloatingPill(
    state: FlowUiState,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onTogglePrivacy: () -> Unit,
    onPasteOrCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    showWordTicker: Boolean = true,
    onHideTicker: () -> Unit = {},
    dark: Boolean = true,
    solid: Boolean = false,
    hasBlurredWindow: Boolean = false,
    reduceMotion: Boolean = false,
) {
    val pillShape = RoundedCornerShape(28.dp)
    val accent = flowAccentFor(state)
    val ink = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    val mutedInk = ink.copy(alpha = 0.62f)
    val chipFill = if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
    val outerPadModifier = if (hasBlurredWindow) Modifier else Modifier.padding(horizontal = 8.dp, vertical = 4.dp)

    Box(
        modifier = modifier
            .then(outerPadModifier)
            .widthIn(min = 204.dp, max = 356.dp)
            .clip(pillShape)
            .flowLiquidGlass(
                shape = pillShape,
                dark = dark,
                solid = solid,
                accentGlow = if (state.isActiveRecording) accent else Color.Transparent,
                hasBlurredWindow = hasBlurredWindow,
                elevation = if (hasBlurredWindow) 0.dp else 14.dp,
            )
            .animateContentSize(animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f)),
    ) {
        AnimatedContent(
            targetState = state.phase,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "flow-pill-phase",
        ) { phase ->
            when (phase) {
                FlowPhase.STARTING, FlowPhase.LISTENING -> {
                    Column(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                            WhisperMiniBars(
                                bars = state.waveform.bars.take(9),
                                accent = accent,
                                reduceMotion = reduceMotion,
                                modifier = Modifier.width(50.dp).height(18.dp),
                            )
                            Text(
                                text = formatElapsed(state.elapsedMs),
                                color = ink,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(chipFill)
                                    .clickable(onClick = onTogglePrivacy)
                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    if (state.privacyLockActive) {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = "Privacy Lock",
                                            tint = accent,
                                            modifier = Modifier.size(10.dp),
                                        )
                                    }
                                    Text(
                                        text = state.activeMode.shortLabel,
                                        color = ink.copy(alpha = 0.90f),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(accent)
                                    .clickable(onClick = onStop)
                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                            ) {
                                Text("Done", color = Color(0xFF04070B), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Cancel dictation",
                                tint = mutedInk,
                                modifier = Modifier.size(17.dp).clickable(onClick = onCancel),
                            )
                        }

                        // Live 5–6 spoken word preview window (easily hidden with 1 tap).
                        AnimatedVisibility(visible = showWordTicker && state.liveTickerWords.isNotBlank()) {
                            LiveTickerRow(
                                words = state.liveTickerWords,
                                accent = accent,
                                mutedInk = mutedInk,
                                chipBg = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
                                onHide = onHideTicker,
                            )
                        }
                    }
                }

                FlowPhase.POLISHING -> {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                        Text(
                            text = state.statusMessage ?: "Cleaning transcript...",
                            color = ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                FlowPhase.INSERTED -> {
                    Row(
                        modifier = Modifier.clickable(onClick = onDismiss).padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                        Text(
                            text = state.statusMessage ?: "Inserted",
                            color = ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                FlowPhase.READY_TO_PASTE -> {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = state.lastDeliveredText.ifBlank { "Ready on clipboard" },
                            color = ink.copy(alpha = 0.90f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(accent)
                                .clickable(onClick = onPasteOrCopy)
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                        ) {
                            Text("Paste / Copy", color = Color(0xFF04070B), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Dismiss",
                            tint = mutedInk,
                            modifier = Modifier.size(18.dp).clickable(onClick = onDismiss),
                        )
                    }
                }

                FlowPhase.SAVED_OFFLINE, FlowPhase.ERROR, FlowPhase.IDLE -> {
                    Row(
                        modifier = Modifier.clickable(onClick = onDismiss).padding(horizontal = 15.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                        Text(
                            text = state.statusMessage ?: "Saved safely in Flow",
                            color = ink,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                }
            }
        }
    }
}

/**
 * Style 2: Apple Liquid Glass Magnetic Edge Orb with fixed 54 dp layout box (GPU-only scale so
 * WindowManager never jitters) and an inward-facing 5–6 word glass preview chip.
 */
@Composable
fun FlowFloatingOrb(
    state: FlowUiState,
    showWordTicker: Boolean,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onHideTicker: () -> Unit,
    onPasteOrCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    solid: Boolean = false,
    anchorEdge: OverlayAnchorEdge = OverlayAnchorEdge.RIGHT_EDGE,
    reduceMotion: Boolean = false,
) {
    val accent = flowAccentFor(state)
    val ink = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    val orbScale by animateFloatAsState(
        targetValue = if (state.isActiveRecording && !reduceMotion) 1f + (state.waveform.rms * 0.07f) else 1f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 320f),
        label = "orb-pulse",
    )
    val showBubble = state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank()
    val bubbleFirst = anchorEdge != OverlayAnchorEdge.LEFT_EDGE

    val orbNode: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(54.dp)
                .graphicsLayer {
                    scaleX = orbScale
                    scaleY = orbScale
                }
                .clip(CircleShape)
                .flowLiquidGlass(
                    shape = CircleShape,
                    dark = dark,
                    solid = solid,
                    accentGlow = if (state.isActiveRecording) accent else Color.Transparent,
                    hasBlurredWindow = false,
                    elevation = 12.dp,
                )
                .clickable {
                    when (state.phase) {
                        FlowPhase.LISTENING, FlowPhase.STARTING -> onStop()
                        FlowPhase.READY_TO_PASTE -> onPasteOrCopy()
                        else -> onDismiss()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            when (state.phase) {
                FlowPhase.LISTENING, FlowPhase.STARTING -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(14.dp).clip(RoundedCornerShape(4.dp)).background(accent))
                        Text(formatElapsed(state.elapsedMs), color = ink, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                    }
                }
                FlowPhase.INSERTED -> Icon(Icons.Filled.Check, contentDescription = "Inserted", tint = accent, modifier = Modifier.size(22.dp))
                FlowPhase.READY_TO_PASTE -> Text("Paste", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                FlowPhase.POLISHING -> Box(Modifier.size(12.dp).clip(CircleShape).background(accent))
                else -> Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = ink, modifier = Modifier.size(18.dp).clickable(onClick = onCancel))
            }
        }
    }

    val bubbleNode: @Composable () -> Unit = {
        val bubbleShape = RoundedCornerShape(20.dp)
        Box(
            modifier = Modifier
                .widthIn(min = 148.dp, max = 240.dp)
                .clip(bubbleShape)
                .flowLiquidGlass(
                    shape = bubbleShape,
                    dark = dark,
                    solid = solid,
                    accentGlow = Color.Transparent,
                    hasBlurredWindow = false,
                    elevation = 10.dp,
                )
                .animateContentSize(animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text(
                    text = state.liveTickerWords,
                    color = ink,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Hide live words",
                    tint = ink.copy(alpha = 0.55f),
                    modifier = Modifier.size(14.dp).clickable(onClick = onHideTicker),
                )
            }
        }
    }

    Row(
        modifier = modifier.padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (bubbleFirst) {
            if (showBubble) bubbleNode()
            orbNode()
        } else {
            orbNode()
            if (showBubble) bubbleNode()
        }
    }
}

/**
 * Style 3: Ultra-slim Apple Liquid Glass Whisper Bar showing a live dot, 5–6 spoken words, and 1-tap Done/Hide.
 */
@Composable
fun FlowMinimalWhisperBar(
    state: FlowUiState,
    showWordTicker: Boolean,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onHideTicker: () -> Unit,
    onPasteOrCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    solid: Boolean = false,
    hasBlurredWindow: Boolean = false,
) {
    val accent = flowAccentFor(state)
    val ink = if (dark) Color(0xFFF5F5F7) else Color(0xFF1C1C1E)
    val mutedInk = ink.copy(alpha = 0.55f)
    val shape = RoundedCornerShape(20.dp)
    val outerPadModifier = if (hasBlurredWindow) Modifier else Modifier.padding(horizontal = 8.dp, vertical = 4.dp)

    Box(
        modifier = modifier
            .then(outerPadModifier)
            .widthIn(min = 148.dp, max = 336.dp)
            .clip(shape)
            .flowLiquidGlass(
                shape = shape,
                dark = dark,
                solid = solid,
                accentGlow = if (state.isActiveRecording) accent else Color.Transparent,
                hasBlurredWindow = hasBlurredWindow,
                elevation = if (hasBlurredWindow) 0.dp else 10.dp,
            )
            .animateContentSize(animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f))
            .clickable {
                when (state.phase) {
                    FlowPhase.LISTENING, FlowPhase.STARTING -> onStop()
                    FlowPhase.READY_TO_PASTE -> onPasteOrCopy()
                    else -> onDismiss()
                }
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
            val label = when {
                state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank() -> state.liveTickerWords
                state.isActiveRecording -> "Listening · ${formatElapsed(state.elapsedMs)}"
                state.phase == FlowPhase.POLISHING -> "Cleaning..."
                state.phase == FlowPhase.READY_TO_PASTE -> "Tap to paste"
                state.phase == FlowPhase.INSERTED -> "Inserted"
                else -> state.statusMessage ?: "Saved"
            }
            Text(
                text = label,
                color = ink,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank()) {
                Text(
                    text = "Hide",
                    color = mutedInk,
                    fontSize = 10.sp,
                    modifier = Modifier.clickable(onClick = onHideTicker),
                )
            }
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Cancel",
                tint = mutedInk,
                modifier = Modifier.size(14.dp).clickable(onClick = if (state.isActiveRecording) onCancel else onDismiss),
            )
        }
    }
}

@Composable
private fun LiveTickerRow(
    words: String,
    accent: Color,
    mutedInk: Color,
    chipBg: Color,
    onHide: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(chipBg)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            text = words,
            color = accent.copy(alpha = 0.96f),
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = "Hide",
            color = mutedInk,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.clickable(onClick = onHide),
        )
    }
}

private fun flowAccentFor(state: FlowUiState): Color = when (state.phase) {
    FlowPhase.LISTENING, FlowPhase.STARTING -> if (state.privacyLockActive) Color(0xFF4ADE80) else Color(0xFF0091FF)
    FlowPhase.POLISHING -> Color(0xFFB39DFF)
    FlowPhase.INSERTED -> Color(0xFF4ADE80)
    FlowPhase.READY_TO_PASTE -> Color(0xFF38BDF8)
    FlowPhase.SAVED_OFFLINE -> Color(0xFFFBBF24)
    FlowPhase.ERROR -> Color(0xFFFF453A)
    FlowPhase.IDLE -> Color.White
}

@Composable
private fun WhisperMiniBars(
    bars: List<Float>,
    accent: Color,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val safeBars = if (bars.size >= 9) bars else List(9) { idx -> bars.getOrElse(idx) { 0.08f } }
    val animated = safeBars.mapIndexed { idx, raw ->
        val target = raw.coerceIn(0.12f, 1f)
        if (reduceMotion) target
        else animateFloatAsState(
            targetValue = target,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
            label = "pill-bar-$idx",
        ).value
    }
    Canvas(modifier = modifier) {
        val count = animated.size
        val gap = 3.dp.toPx()
        val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val cy = size.height / 2f
        for (i in 0 until count) {
            val h = (size.height * animated[i]).coerceAtLeast(3.dp.toPx())
            val x = i * (barW + gap)
            drawRoundRect(
                color = accent.copy(alpha = 0.55f + 0.45f * animated[i]),
                topLeft = Offset(x, cy - h / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

internal fun formatElapsed(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}
