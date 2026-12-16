package me.kavishdevar.librepods.flow.dictation.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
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
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.controller.FlowDictationController
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.controller.FlowUiState
import me.kavishdevar.librepods.flow.dictation.service.FlowDictationService
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Manages Flow's compact, draggable cross-app floating pill.
 *
 * Prefers `TYPE_ACCESSIBILITY_OVERLAY` through the host `BreathAccessService` (zero extra permission
 * and stable over One UI 9 windows), falling back cleanly to `TYPE_APPLICATION_OVERLAY` when
 * Draw Over Other Apps is granted. Suppresses itself automatically while a Breathe pause runs.
 */
class FlowOverlayController(
    private val context: Context,
    private val controller: FlowDictationController,
) : LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var activeWindowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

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

        val density = context.resources.displayMetrics.density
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
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = (76f * density).roundToInt()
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
                FlowFloatingPill(
                    state = ui,
                    reduceMotion = FlowHostBridge.isReduceMotionEnabled(context),
                    onStop = { FlowDictationService.stop(context) },
                    onCancel = { FlowDictationService.cancel(context) },
                    onTogglePrivacy = { controller.togglePrivacyLock() },
                    onPasteOrCopy = { controller.pasteOrCopyReadyTranscript() },
                    onDismiss = { controller.dismissBannerState() },
                )
            }
            setOnTouchListener(DragTouchListener(wm, this, lp))
        }

        return try {
            wm.addView(view, lp)
            composeView = view
            layoutParams = lp
            activeWindowManager = wm
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Could not attach Flow floating pill: ${t.message}")
            false
        }
    }

    fun dismiss() {
        val v = composeView ?: return
        composeView = null
        layoutParams = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runCatching { activeWindowManager?.removeViewImmediate(v) }
        activeWindowManager = null
    }

    /** Smoothly drags the pill without swallowing tap clicks on its internal buttons. */
    private class DragTouchListener(
        private val wm: WindowManager,
        private val view: View,
        private val lp: WindowManager.LayoutParams,
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var dragging = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!dragging && (abs(dx) > 14f || abs(dy) > 14f)) {
                        dragging = true
                    }
                    if (dragging) {
                        lp.x = startX + dx.roundToInt()
                        lp.y = (startY + dy.roundToInt()).coerceAtLeast(24)
                        runCatching { wm.updateViewLayout(view, lp) }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        return true
                    }
                }
            }
            return false
        }
    }

    private companion object {
        const val TAG = "FlowOverlay"
    }
}

/**
 * Compact, dark-glass cross-app floating pill with whisper-reactive live waveform,
 * elapsed ramble timer, mode/privacy badge, and Artifact-mode 1-tap Paste/Copy state.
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
    reduceMotion: Boolean = false,
) {
    val pillShape = RoundedCornerShape(28.dp)
    val accent = when (state.phase) {
        FlowPhase.LISTENING, FlowPhase.STARTING -> if (state.privacyLockActive) Color(0xFF8CE0B0) else Color(0xFF56B4FF)
        FlowPhase.POLISHING -> Color(0xFFB39DFF)
        FlowPhase.INSERTED -> Color(0xFF4ADE80)
        FlowPhase.READY_TO_PASTE -> Color(0xFF60C5FF)
        FlowPhase.SAVED_OFFLINE -> Color(0xFFFBBF24)
        FlowPhase.ERROR -> Color(0xFFF87171)
        FlowPhase.IDLE -> Color.White
    }

    Surface(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .widthIn(min = 190.dp, max = 356.dp)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.06f))
                ),
                shape = pillShape,
            ),
        shape = pillShape,
        color = Color(0xEC111318),
        shadowElevation = 14.dp,
    ) {
        AnimatedContent(
            targetState = state.phase,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "flow-pill-phase",
        ) { phase ->
            when (phase) {
                FlowPhase.STARTING, FlowPhase.LISTENING -> {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(accent)
                        )
                        WhisperMiniBars(
                            bars = state.waveform.bars.take(9),
                            accent = accent,
                            reduceMotion = reduceMotion,
                            modifier = Modifier
                                .width(54.dp)
                                .height(20.dp),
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
                                .background(Color.White.copy(alpha = 0.11f))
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
                                        modifier = Modifier.size(11.dp),
                                    )
                                }
                                Text(
                                    text = state.activeMode.shortLabel,
                                    color = Color.White.copy(alpha = 0.88f),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(accent)
                                .clickable(onClick = onStop)
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = "Done",
                                color = Color(0xFF0A0D12),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Cancel dictation",
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier
                                .size(18.dp)
                                .clickable(onClick = onCancel),
                        )
                    }
                }

                FlowPhase.POLISHING -> {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(accent)
                        )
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
                        modifier = Modifier
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp),
                        )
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
                            Text(
                                text = "Paste / Copy",
                                color = Color(0xFF0A0D12),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Dismiss",
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier
                                .size(18.dp)
                                .clickable(onClick = onDismiss),
                        )
                    }
                }

                FlowPhase.SAVED_OFFLINE, FlowPhase.ERROR, FlowPhase.IDLE -> {
                    Row(
                        modifier = Modifier
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 15.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(accent)
                        )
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
