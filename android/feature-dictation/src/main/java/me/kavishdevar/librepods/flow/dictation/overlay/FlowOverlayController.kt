package me.kavishdevar.librepods.flow.dictation.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import kotlinx.coroutines.delay
import me.kavishdevar.librepods.flow.asr.audio.WaveformSnapshot
import me.kavishdevar.librepods.flow.asr.model.BubbleSize
import me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle
import me.kavishdevar.librepods.flow.asr.model.OverlayAnchorEdge
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.controller.FlowDictationController
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.controller.FlowUiState
import me.kavishdevar.librepods.flow.dictation.service.FlowDictationService
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Floating overlay manager for Flow supporting:
 * - Default **Wispr Flow** sleek dark capsule with 40 Hz loudness-reactive sound bars and 2-line (5-6 word) live output bubble
 * - 3 Apple **Liquid Glass** styles (`DYNAMIC_PILL`, `FLOATING_ORB`, `MINIMAL_BAR`) with live platform blur sync
 * - Instant style/size updates + **Live Interactive Preview** mode launched from Appearance settings
 * - Precise free dragging anywhere on screen (no forced snap-back)
 * - Hold/drag bottom **X (Hide)** and **Snooze** dock
 */
class FlowOverlayController(
    private val context: Context,
    private val controller: FlowDictationController,
    private val settingsStore: FlowSettingsStore,
    private val dismissDock: FlowDismissDockController,
    private val onSnoozeRequested: () -> Unit = {},
    private val onDismissed: () -> Unit = {},
) : LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var activeWindowManager: WindowManager? = null
    private var container: DraggableOverlayContainer? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var systemBlur: FlowSystemBlur? = null
    private var isPreviewMode = false

    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    val isShowingPreview: Boolean get() = isPreviewMode && container != null

    fun show(): Boolean = showInternal(preview = false)

    fun showPreview(): Boolean = showInternal(preview = true)

    fun dismissPreview() {
        if (isPreviewMode) dismiss()
    }

    private fun showInternal(preview: Boolean): Boolean {
        if (container != null) {
            if (isPreviewMode == preview) return true
            dismiss()
        }
        if (!preview && FlowHostBridge.isOverlaySuppressed()) return false

        val accessWm = FlowHostBridge.accessibilityWindowManager?.invoke()
        val useAccessOverlay = accessWm != null
        val wm = accessWm ?: context.getSystemService(WindowManager::class.java) ?: return false
        if (!useAccessOverlay && !Settings.canDrawOverlays(context)) return false

        isPreviewMode = preview
        val settings = settingsStore.current
        val dm = context.resources.displayMetrics
        val density = dm.density
        val edgeMarginPx = ((FlowHostBridge.edgeMarginDpProvider?.invoke() ?: 10f) * density).roundToInt()
        val topInsetPx = resolveTopInsetPx(density)
        val bottomInsetPx = (40f * density).roundToInt()
        val scale = settings.bubbleSize.scale
        val estW = (when (settings.floatingUiStyle) {
            FloatingUiStyle.FLOATING_ORB -> 160f
            FloatingUiStyle.MINIMAL_BAR -> 260f
            FloatingUiStyle.DYNAMIC_PILL -> 310f
            FloatingUiStyle.WISPR_FLOW -> 280f
        } * scale * density).roundToInt()
        val estH = (72f * scale * density).roundToInt()

        val keyboardBounds = FlowHostBridge.editableFocus.value.keyboardBounds
            ?: runCatching { FlowHostBridge.keyboardBoundsProvider?.invoke() }.getOrNull()
        val (startX, startY) = if (settings.hasCustomOverlayPosition) {
            OverlaySnapMath.positionFromFractions(
                xFraction = settings.overlayXFraction,
                yFraction = settings.overlayYFraction,
                viewW = estW,
                viewH = estH,
                screenW = dm.widthPixels,
                screenH = dm.heightPixels,
                edgeMarginPx = edgeMarginPx,
                topInsetPx = topInsetPx,
                bottomInsetPx = bottomInsetPx,
            )
        } else {
            OverlaySnapMath.positionAboveKeyboardRight(
                viewW = estW,
                viewH = estH,
                screenW = dm.widthPixels,
                screenH = dm.heightPixels,
                edgeMarginPx = edgeMarginPx,
                topInsetPx = topInsetPx,
                bottomInsetPx = bottomInsetPx,
                keyboardBounds = keyboardBounds,
                fieldBounds = controller.uiState.value.focusedFieldBounds,
                density = density,
            )
        }

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val reduceTransparency = FlowHostBridge.isReduceTransparencyEnabled(context)
        val platformBlurAvailable = !reduceTransparency && FlowSystemBlur.isEnabled(wm)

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
            y = startY
            title = if (preview) "pro · Flow Preview" else "pro · Flow"
            windowAnimations = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val view = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@FlowOverlayController)
            setViewTreeSavedStateRegistryOwner(this@FlowOverlayController)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val cfg by settingsStore.state.collectAsState()
                val liveUi by controller.uiState.collectAsState()
                val ui = if (preview) rememberSimulatedPreviewState() else liveUi

                val styleSupportsWindowBlur = cfg.floatingUiStyle == FloatingUiStyle.DYNAMIC_PILL ||
                    cfg.floatingUiStyle == FloatingUiStyle.MINIMAL_BAR
                val windowBlurred = platformBlurAvailable && styleSupportsWindowBlur

                // Dynamically sync platform cross-window blur whenever the user switches style or size live.
                LaunchedEffect(cfg.floatingUiStyle, cfg.bubbleSize, windowBlurred, systemBlur) {
                    val b = systemBlur ?: return@LaunchedEffect
                    if (windowBlurred) {
                        val cornerDp = if (cfg.floatingUiStyle == FloatingUiStyle.DYNAMIC_PILL) 28f else 20f
                        val tint = if (isDark) 0x520B0C10 else 0x45FFFFFF
                        b.applyTo(this@apply, (20f * density).roundToInt(), cornerDp * cfg.bubbleSize.scale * density, tint)
                    } else {
                        b.clearFrom(this@apply)
                    }
                }

                FlowOverlayHost(
                    state = ui,
                    style = cfg.floatingUiStyle,
                    bubbleSize = cfg.bubbleSize,
                    showWordTicker = cfg.showLiveWordTicker && !ui.liveTickerTemporarilyHidden,
                    dark = isDark,
                    solid = reduceTransparency,
                    hasBlurredWindow = windowBlurred,
                    anchorEdge = cfg.overlayAnchorEdge,
                    reduceMotion = FlowHostBridge.isReduceMotionEnabled(context),
                    onStop = {
                        if (preview) dismiss() else FlowDictationService.stop(context)
                    },
                    onCancel = {
                        if (preview) dismiss() else FlowDictationService.cancel(context)
                    },
                    onTogglePrivacy = {
                        if (!preview) controller.togglePrivacyLock()
                    },
                    onHideTicker = {
                        if (!preview) controller.toggleLiveTickerHidden()
                    },
                    onPasteOrCopy = {
                        if (preview) dismiss() else controller.pasteOrCopyReadyTranscript()
                    },
                    onDismiss = {
                        if (!preview) controller.dismissBannerState()
                        dismiss()
                    },
                )
            }
            if (platformBlurAvailable) {
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        post {
                            if (composeView !== v) return@post
                            val b = FlowSystemBlur.create(v) ?: return@post
                            systemBlur = b
                            val styleNow = settingsStore.current.floatingUiStyle
                            if (styleNow == FloatingUiStyle.DYNAMIC_PILL || styleNow == FloatingUiStyle.MINIMAL_BAR) {
                                val cornerDp = if (styleNow == FloatingUiStyle.DYNAMIC_PILL) 28f else 20f
                                val tint = if (isDark) 0x520B0C10 else 0x45FFFFFF
                                b.applyTo(v, (20f * density).roundToInt(), cornerDp * settingsStore.current.bubbleSize.scale * density, tint)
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
            setViewTreeLifecycleOwner(this@FlowOverlayController)
            setViewTreeSavedStateRegistryOwner(this@FlowOverlayController)
            addView(view)
            lpProvider = { this@FlowOverlayController.layoutParams }
            wmProvider = { activeWindowManager }
            boundsProvider = {
                DraggableOverlayContainer.DragBounds(
                    screenW = dm.widthPixels,
                    screenH = dm.heightPixels,
                    edgeMarginPx = edgeMarginPx,
                    topInsetPx = topInsetPx,
                    bottomInsetPx = bottomInsetPx,
                    density = density,
                )
            }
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
                val vw = width.coerceAtLeast(estW)
                val vh = height.coerceAtLeast(estH)
                val (fx, fy) = OverlaySnapMath.toFractions(
                    x = finalX,
                    y = finalY,
                    viewW = vw,
                    viewH = vh,
                    screenW = dm.widthPixels,
                    screenH = dm.heightPixels,
                    edgeMarginPx = edgeMarginPx,
                    topInsetPx = topInsetPx,
                    bottomInsetPx = bottomInsetPx,
                )
                settingsStore.update {
                    it.copy(
                        overlayXFraction = fx,
                        overlayYFraction = fy,
                        hasCustomOverlayPosition = true,
                    )
                }
            }
            onDropTarget = { target ->
                dismissDock.hideDock()
                when (target) {
                    OverlaySnapMath.DismissTarget.HIDE_NOW -> {
                        if (preview) {
                            dismiss()
                        } else if (controller.uiState.value.isActiveRecording) {
                            FlowDictationService.cancel(context)
                        } else {
                            controller.dismissBannerState()
                            dismiss()
                        }
                    }
                    OverlaySnapMath.DismissTarget.SNOOZE -> {
                        val mins = settingsStore.current.bubbleSnoozeMinutes
                        if (!preview && controller.uiState.value.isActiveRecording) {
                            FlowDictationService.cancel(context)
                        } else {
                            dismiss()
                        }
                        onSnoozeRequested()
                        dismissDock.showBriefToast("Flow snoozed for $mins min · Shortcut still works", 2_500L)
                    }
                    OverlaySnapMath.DismissTarget.NONE -> Unit
                }
            }
        }

        return try {
            wm.addView(dragRoot, lp)
            container = dragRoot
            composeView = view
            layoutParams = lp
            activeWindowManager = wm
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Could not attach Flow overlay: ${t.message}")
            isPreviewMode = false
            false
        }
    }

    fun dismiss() {
        dismissDock.hideDock()
        isPreviewMode = false
        val v = container ?: return
        val cv = composeView
        container = null
        composeView = null
        layoutParams = null
        if (cv != null) systemBlur?.clearFrom(cv)
        systemBlur = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runCatching { activeWindowManager?.removeViewImmediate(v) }
        activeWindowManager = null
        onDismissed()
    }

    private fun resolveTopInsetPx(density: Float): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val sb = if (resId > 0) context.resources.getDimensionPixelSize(resId) else (32f * density).roundToInt()
        return sb + (14f * density).roundToInt()
    }

    private companion object {
        const val TAG = "FlowOverlay"
    }
}

@Composable
private fun rememberSimulatedPreviewState(): FlowUiState {
    var phase by remember { mutableFloatStateOf(0f) }
    var sampleIdx by remember { mutableStateOf(0) }
    val phrases = remember {
        listOf(
            "keep my exact wording and order",
            "speak louder and bars grow tall",
            "hold to drag down and snooze",
        )
    }
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            phase += 0.35f
            tick++
            if (tick % 38 == 0) sampleIdx = (sampleIdx + 1) % phrases.size
            delay(65L)
        }
    }
    val loudness = (0.38f + 0.52f * ((sin(phase.toDouble()) + 1.0) / 2.0).toFloat()).coerceIn(0.14f, 0.96f)
    val bars = List(14) { i ->
        val center = 1f - (kotlin.math.abs(i - 6.5f) / 7.5f)
        val wave = ((sin((phase * 1.4f + i * 0.72f).toDouble()) + 1.0) / 2.0).toFloat()
        (0.12f + loudness * (0.45f + 0.55f * wave) * (0.55f + 0.45f * center)).coerceIn(0.1f, 1f)
    }
    return FlowUiState(
        phase = FlowPhase.LISTENING,
        elapsedMs = 4_000L,
        liveTickerWords = phrases[sampleIdx],
        waveform = WaveformSnapshot(rms = loudness, peak = loudness, bars = bars),
    )
}

/**
 * Dispatcher composable rendering the chosen floating dictation style cleanly.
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
    bubbleSize: BubbleSize = BubbleSize.STANDARD,
    dark: Boolean = true,
    solid: Boolean = false,
    hasBlurredWindow: Boolean = false,
    anchorEdge: OverlayAnchorEdge = OverlayAnchorEdge.RIGHT_EDGE,
    reduceMotion: Boolean = false,
) {
    when (style) {
        FloatingUiStyle.WISPR_FLOW -> FlowWisprPopup(
            state = state,
            bubbleSize = bubbleSize,
            showWordTicker = showWordTicker,
            onStop = onStop,
            onCancel = onCancel,
            onHideTicker = onHideTicker,
            onPasteOrCopy = onPasteOrCopy,
            onDismiss = onDismiss,
            reduceMotion = reduceMotion,
            modifier = modifier,
        )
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
            reduceMotion = reduceMotion,
        )
    }
}

/**
 * Style 0 (NEW DEFAULT): Sleek **Wispr Flow** obsidian capsule with prominent loudness-reactive
 * sound bars (bigger when louder, smaller when softer) and an attached 2-line (5-6 word) live output card.
 */
@Composable
fun FlowWisprPopup(
    state: FlowUiState,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    onPasteOrCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    bubbleSize: BubbleSize = BubbleSize.STANDARD,
    showWordTicker: Boolean = true,
    onHideTicker: () -> Unit = {},
    reduceMotion: Boolean = false,
) {
    val s = bubbleSize.scale
    val accent = flowAccentFor(state)
    val capsuleShape = RoundedCornerShape(50)
    val wordShape = RoundedCornerShape((18f * s).dp)

    Column(
        modifier = modifier
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .animateContentSize(animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f)),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Attached 2-line live spoken words card (5-6 words) flowing cleanly out of the sound-bar pill.
        AnimatedVisibility(
            visible = state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Row(
                modifier = Modifier
                    .widthIn(min = (140f * s).dp, max = (248f * s).dp)
                    .shadow(
                        elevation = 10.dp,
                        shape = wordShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.35f),
                        spotColor = Color.Black.copy(alpha = 0.45f),
                    )
                    .clip(wordShape)
                    .background(Color(0xEE111216))
                    .border(0.8.dp, Color.White.copy(alpha = 0.16f), wordShape)
                    .padding(horizontal = (12f * s).dp, vertical = (7f * s).dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = state.liveTickerWords,
                    color = Color(0xFFF5F5F7),
                    fontSize = (13f * s).sp,
                    lineHeight = (16f * s).sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = "Hide",
                    color = Color.White.copy(alpha = 0.56f),
                    fontSize = (10f * s).sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable(onClick = onHideTicker),
                )
            }
        }

        // Main dark obsidian Wispr Flow capsule with prominent loudness-reactive sound bars.
        Box(
            modifier = Modifier
                .shadow(
                    elevation = 14.dp,
                    shape = capsuleShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.48f),
                    spotColor = Color.Black.copy(alpha = 0.62f),
                )
                .clip(capsuleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xF51D1F25), Color(0xF70C0D11))
                    )
                )
                .border(
                    width = 0.9.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            if (state.isActiveRecording) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.24f),
                            Color.White.copy(alpha = 0.08f),
                        )
                    ),
                    shape = capsuleShape,
                ),
        ) {
            AnimatedContent(
                targetState = state.phase,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "wispr-popup-phase",
            ) { phase ->
                when (phase) {
                    FlowPhase.STARTING, FlowPhase.LISTENING -> {
                        Row(
                            modifier = Modifier.padding(horizontal = (10f * s).dp, vertical = (7f * s).dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy((10f * s).dp),
                        ) {
                            // Cancel X circle
                            Box(
                                modifier = Modifier
                                    .size((30f * s).dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.12f))
                                    .clickable(onClick = onCancel),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Cancel dictation",
                                    tint = Color.White.copy(alpha = 0.88f),
                                    modifier = Modifier.size((15f * s).dp),
                                )
                            }

                            // Center loudness-reactive sound bars
                            ReactiveSoundBars(
                                bars = state.waveform.bars,
                                rms = state.waveform.rms,
                                barCount = 9,
                                activeColor = Color.White,
                                peakTint = accent,
                                reduceMotion = reduceMotion,
                                barWidth = (3.4f * s).dp,
                                gap = (3.2f * s).dp,
                                modifier = Modifier
                                    .width((70f * s).dp)
                                    .height((26f * s).dp),
                            )

                            Text(
                                text = formatElapsed(state.elapsedMs),
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = (11f * s).sp,
                                fontWeight = FontWeight.SemiBold,
                            )

                            // Stop / Insert button
                            Box(
                                modifier = Modifier
                                    .size((32f * s).dp)
                                    .clip(CircleShape)
                                    .background(accent)
                                    .semantics { contentDescription = "Finish dictation" }
                                    .clickable(onClick = onStop),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size((11f * s).dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(Color(0xFF05070B))
                                )
                            }
                        }
                    }

                    FlowPhase.POLISHING -> {
                        Row(
                            modifier = Modifier.padding(horizontal = (15f * s).dp, vertical = (10f * s).dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                            Text(
                                text = state.statusMessage ?: "Finishing...",
                                color = Color(0xFFF5F5F7),
                                fontSize = (12f * s).sp,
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
                                .padding(horizontal = (15f * s).dp, vertical = (10f * s).dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                            Text(
                                text = state.statusMessage ?: "Inserted",
                                color = Color(0xFFF5F5F7),
                                fontSize = (12f * s).sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    FlowPhase.READY_TO_PASTE -> {
                        Row(
                            modifier = Modifier
                                .widthIn(max = (320f * s).dp)
                                .padding(horizontal = (12f * s).dp, vertical = (8f * s).dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Text(
                                text = state.lastDeliveredText.ifBlank { "Ready on clipboard" },
                                color = Color.White.copy(alpha = 0.90f),
                                fontSize = (12f * s).sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(accent)
                                    .clickable(onClick = onPasteOrCopy)
                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                            ) {
                                Text("Paste / Copy", color = Color(0xFF05070B), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Dismiss",
                                tint = Color.White.copy(alpha = 0.6f),
                                modifier = Modifier.size(17.dp).clickable(onClick = onDismiss),
                            )
                        }
                    }

                    FlowPhase.SAVED_OFFLINE, FlowPhase.ERROR, FlowPhase.IDLE -> {
                        Row(
                            modifier = Modifier
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = (14f * s).dp, vertical = (10f * s).dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                            Text(
                                text = state.statusMessage ?: "Saved safely in Flow",
                                color = Color(0xFFF5F5F7),
                                fontSize = (12f * s).sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Style 1: Apple Liquid Glass Dynamic Pill with reflective edges, reactive sound bars,
 * live 5-6 spoken word preview strip (1-tap hideable), and Artifact Mode Paste/Copy.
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
                            ReactiveSoundBars(
                                bars = state.waveform.bars,
                                rms = state.waveform.rms,
                                barCount = 9,
                                activeColor = accent,
                                peakTint = if (dark) Color.White else accent,
                                reduceMotion = reduceMotion,
                                barWidth = 3.dp,
                                gap = 2.6.dp,
                                modifier = Modifier.width(52.dp).height(22.dp),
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
 * Style 2: Apple Liquid Glass Orb with fixed 54 dp layout box (GPU-only scale),
 * live mini sound bars inside the orb, and an inward-facing 2-line 5-6 word glass preview chip.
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
        targetValue = if (state.isActiveRecording && !reduceMotion) 1f + (state.waveform.rms * 0.08f) else 1f,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 340f),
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
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        ReactiveSoundBars(
                            bars = state.waveform.bars,
                            rms = state.waveform.rms,
                            barCount = 5,
                            activeColor = accent,
                            peakTint = if (dark) Color.White else accent,
                            reduceMotion = reduceMotion,
                            barWidth = 2.6.dp,
                            gap = 2.2.dp,
                            modifier = Modifier.width(24.dp).height(18.dp),
                        )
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
 * Style 3: Ultra-slim Apple Liquid Glass Bar showing reactive bars, 5-6 spoken words, and 1-tap Done/Hide.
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
    reduceMotion: Boolean = false,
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
            if (state.isActiveRecording) {
                ReactiveSoundBars(
                    bars = state.waveform.bars,
                    rms = state.waveform.rms,
                    barCount = 5,
                    activeColor = accent,
                    peakTint = if (dark) Color.White else accent,
                    reduceMotion = reduceMotion,
                    barWidth = 2.4.dp,
                    gap = 2.dp,
                    modifier = Modifier.width(22.dp).height(16.dp),
                )
            } else {
                Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
            }
            val label = when {
                state.isActiveRecording && showWordTicker && state.liveTickerWords.isNotBlank() -> state.liveTickerWords
                state.phase == me.kavishdevar.librepods.flow.dictation.controller.FlowPhase.STARTING -> "Starting…"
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
    FlowPhase.LISTENING, FlowPhase.STARTING -> if (state.privacyLockActive) Color(0xFF4ADE80) else Color(0xFF0A84FF)
    FlowPhase.POLISHING -> Color(0xFFB39DFF)
    FlowPhase.INSERTED -> Color(0xFF4ADE80)
    FlowPhase.READY_TO_PASTE -> Color(0xFF38BDF8)
    FlowPhase.SAVED_OFFLINE -> Color(0xFFFBBF24)
    FlowPhase.ERROR -> Color(0xFFFF453A)
    FlowPhase.IDLE -> Color.White
}

/**
 * Shared 40 Hz loudness-reactive waveform bars: louder speech pushes center-weighted bars tall with
 * luminous tips; softer speech or quiet pauses shrink them smoothly down to a calm baseline.
 */
@Composable
internal fun ReactiveSoundBars(
    bars: List<Float>,
    rms: Float,
    barCount: Int,
    activeColor: Color,
    peakTint: Color,
    reduceMotion: Boolean,
    barWidth: Dp = 3.dp,
    gap: Dp = 2.6.dp,
    modifier: Modifier = Modifier,
) {
    val safeCount = barCount.coerceIn(3, 14)
    val mid = (safeCount - 1) / 2f
    val targets = List(safeCount) { i ->
        val srcIdx = if (bars.isNotEmpty()) {
            ((i.toFloat() / safeCount.toFloat()) * bars.size).toInt().coerceIn(0, bars.lastIndex)
        } else 0
        val raw = if (bars.isNotEmpty()) bars[srcIdx] else rms
        val weight = 1f - (kotlin.math.abs(i - mid) / (mid + 1.2f)) * 0.42f
        val blended = ((raw * 0.72f + rms * 0.28f) * weight).coerceIn(0.10f, 1.0f)
        blended
    }
    val animated = targets.mapIndexed { idx, target ->
        if (reduceMotion) target
        else animateFloatAsState(
            targetValue = target,
            animationSpec = spring(dampingRatio = 0.68f, stiffness = 520f),
            label = "reactive-bar-$idx",
        ).value
    }

    Canvas(modifier = modifier) {
        val gapPx = gap.toPx()
        val barWPx = barWidth.toPx().coerceAtLeast(2f)
        val totalW = safeCount * barWPx + (safeCount - 1) * gapPx
        val startX = ((size.width - totalW) / 2f).coerceAtLeast(0f)
        val cy = size.height / 2f
        for (i in 0 until safeCount) {
            val level = animated[i]
            val h = (size.height * level).coerceAtLeast(barWPx * 1.15f)
            val x = startX + i * (barWPx + gapPx)
            val color = if (level > 0.68f) {
                lerpColor(activeColor, peakTint, ((level - 0.68f) / 0.32f).coerceIn(0f, 1f))
            } else {
                activeColor.copy(alpha = 0.48f + 0.52f * level)
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(x, cy - h / 2f),
                size = Size(barWPx, h),
                cornerRadius = CornerRadius(barWPx / 2f, barWPx / 2f),
            )
        }
    }
}

private fun lerpColor(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)

internal fun formatElapsed(ms: Long): String {
    val totalSec = (ms / 1_000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}
