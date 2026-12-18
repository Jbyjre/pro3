package me.kavishdevar.librepods.flow.dictation.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontStyle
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
 * Smart floating overlay manager for Flow supporting:
 * - 3 high-craft UI styles: [FloatingUiStyle.DYNAMIC_PILL], [FloatingUiStyle.FLOATING_ORB], [FloatingUiStyle.MINIMAL_BAR]
 * - Smooth magnetic spring edge-snapping respecting `PhoneProfile.edgeDp` (10 dp S26 FE / 18 dp Pixel 6 Pro)
 * - Automatic avoidance of the focused text input box
 * - 1-flick upward/edge swipe dismissal
 * - Live 1–3 spoken word ticker with 1-tap Hide
 * - Optional non-touchable faint ghost preview anchored right next to the active input box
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
    private var snapAnimator: ValueAnimator? = null

    private var ghostView: ComposeView? = null
    private var ghostWm: WindowManager? = null
    private var ghostLp: WindowManager.LayoutParams? = null

    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    fun show(): Boolean {
        if (composeView != null) {
            updateGhostPreview()
            return true
        }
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
            FloatingUiStyle.MINIMAL_BAR -> (220f * density).roundToInt()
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
                FlowOverlayHost(
                    state = ui,
                    style = cfg.floatingUiStyle,
                    showWordTicker = cfg.showLiveWordTicker && !ui.liveTickerTemporarilyHidden,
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
            updateGhostPreview()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Could not attach Flow overlay: ${t.message}")
            false
        }
    }

    /** Shows or updates the opt-in non-touchable faint live text preview near the active text box. */
    fun updateGhostPreview() {
        val settings = settingsStore.current
        val ui = controller.uiState.value
        val bounds = ui.focusedFieldBounds
        val shouldShow = settings.ghostPreviewEnabled &&
            ui.isActiveRecording &&
            ui.livePreview.isNotBlank() &&
            bounds != null &&
            !FlowHostBridge.isOverlaySuppressed()

        if (!shouldShow) {
            dismissGhostPreview()
            return
        }

        val dm = context.resources.displayMetrics
        val density = dm.density
        val safeBounds = bounds
        val targetY = (safeBounds.top - (44f * density).roundToInt()).coerceAtLeast(resolveTopInsetPx(density))
        val targetX = safeBounds.left.coerceIn((12f * density).roundToInt(), (dm.widthPixels - (180f * density).roundToInt()).coerceAtLeast(12))

        val existing = ghostView
        val existingLp = ghostLp
        if (existing != null && existingLp != null) {
            existingLp.x = targetX
            existingLp.y = targetY
            runCatching { ghostWm?.updateViewLayout(existing, existingLp) }
            return
        }

        val accessWm = FlowHostBridge.accessibilityWindowManager?.invoke()
        val useAccess = accessWm != null
        val wm = accessWm ?: context.getSystemService(WindowManager::class.java) ?: return
        if (!useAccess && !Settings.canDrawOverlays(context)) return

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (useAccess) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = targetX
            y = targetY
            title = "pro · Flow Ghost"
            windowAnimations = 0
        }
        val gv = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@FlowOverlayController)
            setViewTreeSavedStateRegistryOwner(this@FlowOverlayController)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val state by controller.uiState.collectAsState()
                FlowGhostPreviewChip(text = state.livePreview)
            }
        }
        if (lifecycleRegistry.currentState != Lifecycle.State.RESUMED) {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
        runCatching {
            wm.addView(gv, lp)
            ghostView = gv
            ghostLp = lp
            ghostWm = wm
        }
    }

    fun dismissGhostPreview() {
        val v = ghostView ?: return
        ghostView = null
        ghostLp = null
        if (composeView == null) {
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }
        runCatching { ghostWm?.removeViewImmediate(v) }
        ghostWm = null
    }

    fun dismiss() {
        snapAnimator?.cancel()
        snapAnimator = null
        dismissGhostPreview()
        val v = composeView ?: return
        composeView = null
        layoutParams = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runCatching { activeWindowManager?.removeViewImmediate(v) }
        activeWindowManager = null
    }

    private fun resolveTopInsetPx(density: Float): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val sb = if (resId > 0) context.resources.getDimensionPixelSize(resId) else (32f * density).roundToInt()
        return sb + (14f * density).roundToInt()
    }

    /** Drags smoothly, snaps to closest magnetic edge on spring, or dismisses cleanly on upward/edge flick. */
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
                duration = 230L
                interpolator = OvershootInterpolator(0.55f)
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
 * Dispatcher composable rendering the selected floating UI style cleanly.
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
        )
    }
}

/**
 * Style 1: Dynamic Pill matching `pro`'s dark-glass Dynamic Island aesthetic,
 * with live 1–3 spoken word enunciation strip (1-tap hideable) and Artifact Mode Paste/Copy.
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
    reduceMotion: Boolean = false,
) {
    val pillShape = RoundedCornerShape(28.dp)
    val accent = flowAccentFor(state)

    Surface(
        modifier = modifier
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .widthIn(min = 196.dp, max = 356.dp)
            .border(
                width = 0.8.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.05f))
                ),
                shape = pillShape,
            ),
        shape = pillShape,
        color = Color(0xF008090C),
        shadowElevation = 16.dp,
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
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.12f))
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
                                        color = Color.White.copy(alpha = 0.90f),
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
                                tint = Color.White.copy(alpha = 0.62f),
                                modifier = Modifier.size(17.dp).clickable(onClick = onCancel),
                            )
                        }

                        // Live 1–3 spoken word enunciation strip (easily hidden with 1 tap).
                        AnimatedVisibility(visible = showWordTicker && state.liveTickerWords.isNotBlank()) {
                            LiveTickerRow(
                                words = state.liveTickerWords,
                                accent = accent,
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
                            text = state.statusMessage ?: "Sharpening for ${state.activePersona.shortLabel}...",
                            color = Color.White,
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
                            color = Color.White,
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
                            color = Color.White.copy(alpha = 0.90f),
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
                            tint = Color.White.copy(alpha = 0.6f),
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
                            color = Color.White,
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
 * Style 2: Sleek Magnetic Edge Orb with live whisper ring and optional 1–3 word speech bubble.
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
    reduceMotion: Boolean = false,
) {
    val accent = flowAccentFor(state)
    val scale by animateFloatAsState(
        targetValue = if (state.isActiveRecording && !reduceMotion) 1f + (state.waveform.rms * 0.14f) else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 460f),
        label = "orb-pulse",
    )

    Row(
        modifier = modifier.padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xEB0B0D12),
                modifier = Modifier.border(0.7.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(18.dp)),
                shadowElevation = 10.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = state.liveTickerWords,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Hide live words",
                        tint = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.size(13.dp).clickable(onClick = onHideTicker),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .size((52f * scale).dp)
                .clip(CircleShape)
                .background(Color(0xF008090C))
                .border(1.8.dp, accent, CircleShape)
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
                        Text(formatElapsed(state.elapsedMs), color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                    }
                }
                FlowPhase.INSERTED -> Icon(Icons.Filled.Check, contentDescription = "Inserted", tint = accent, modifier = Modifier.size(22.dp))
                FlowPhase.READY_TO_PASTE -> Text("Paste", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                FlowPhase.POLISHING -> Box(Modifier.size(12.dp).clip(CircleShape).background(accent))
                else -> Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = Color.White, modifier = Modifier.size(18.dp).clickable(onClick = onCancel))
            }
        }
    }
}

/**
 * Style 3: Ultra-slim Whisper Bar showing only a live dot, 1–3 spoken words, and 1-tap Done/Hide.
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
) {
    val accent = flowAccentFor(state)
    val shape = RoundedCornerShape(18.dp)
    Surface(
        shape = shape,
        color = Color(0xEB08090C),
        shadowElevation = 10.dp,
        modifier = modifier
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .widthIn(min = 128.dp, max = 320.dp)
            .border(0.7.dp, Color.White.copy(alpha = 0.22f), shape)
            .clickable {
                when (state.phase) {
                    FlowPhase.LISTENING, FlowPhase.STARTING -> onStop()
                    FlowPhase.READY_TO_PASTE -> onPasteOrCopy()
                    else -> onDismiss()
                }
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
            val label = when {
                state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank() -> state.liveTickerWords
                state.isActiveRecording -> "Listening · ${formatElapsed(state.elapsedMs)}"
                state.phase == FlowPhase.POLISHING -> "Sharpening..."
                state.phase == FlowPhase.READY_TO_PASTE -> "Tap to paste"
                state.phase == FlowPhase.INSERTED -> "Inserted"
                else -> state.statusMessage ?: "Saved"
            }
            Text(
                text = label,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank()) {
                Text(
                    text = "Hide",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 10.sp,
                    modifier = Modifier.clickable(onClick = onHideTicker),
                )
            }
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Cancel",
                tint = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.size(14.dp).clickable(onClick = if (state.isActiveRecording) onCancel else onDismiss),
            )
        }
    }
}

@Composable
private fun LiveTickerRow(
    words: String,
    accent: Color,
    onHide: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = words,
            color = accent.copy(alpha = 0.95f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = "Hide",
            color = Color.White.copy(alpha = 0.50f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.clickable(onClick = onHide),
        )
    }
}

/** Optional opt-in faint live text preview anchored softly near the focused input box while dictating. */
@Composable
fun FlowGhostPreviewChip(text: String) {
    val tail = text.trim().takeLast(96)
    Box(
        modifier = Modifier
            .widthIn(max = 310.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x5212161E))
            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = tail,
            color = Color.White.copy(alpha = 0.60f),
            fontSize = 12.sp,
            fontStyle = FontStyle.Italic,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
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
            animationSpec = spring(dampingRatio = 0.65f, stiffness = 540f),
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
