package me.kavishdevar.librepods.flow.dictation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import me.kavishdevar.librepods.flow.asr.audio.WaveformSnapshot
import me.kavishdevar.librepods.flow.asr.model.BubbleSize
import me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.FlowStudioStyle
import me.kavishdevar.librepods.flow.asr.model.OverlayAnchorEdge
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.controller.FlowUiState
import me.kavishdevar.librepods.flow.dictation.overlay.FlowOverlayHost
import kotlin.math.abs
import kotlin.math.sin

/**
 * Instant, live popup customization sheet:
 * - Animated preview reflecting popup style, size, and 2-line (5-6 word) live spoken words IMMEDIATELY
 * - One-tap "Test Live Popup on Screen" spawning the real draggable overlay + bottom X/Snooze dock
 * - Auto-appear on typing/keyboard toggle (ON by default) & configurable snooze timer chips
 * - Reset BOTH active popup and quick-launch bubble positions cleanly back above the keyboard
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowAppearanceSheet(
    settingsStore: FlowSettingsStore,
    palette: FlowPalette,
    isLivePreviewShowing: Boolean = false,
    reduceMotion: Boolean = false,
    onToggleLivePreview: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val settings by settingsStore.state.collectAsState()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.background,
        contentColor = palette.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SheetHeader(
                title = "Appearance & Floating UI",
                subtitle = "Changes apply instantly to both the preview and your real popup",
                palette = palette,
                onDismiss = onDismiss,
            )

            // Live animated preview card
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.8.dp, palette.line.copy(alpha = 0.65f), RoundedCornerShape(24.dp)),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "LIVE PREVIEW",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.2.sp,
                        color = palette.secondary,
                    )
                    AnimatedPopupPreview(
                        style = settings.floatingUiStyle,
                        bubbleSize = settings.bubbleSize,
                        showTicker = settings.showLiveWordTicker,
                        dark = palette.dark,
                        reduceMotion = reduceMotion,
                    )
                    Button(
                        onClick = onToggleLivePreview,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isLivePreviewShowing) palette.dangerRed else palette.accent,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (isLivePreviewShowing) "Hide live preview" else "Test live popup on screen",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        "Tip: Hold the live popup and drag down to the bottom X to hide or snooze, or drop it anywhere you like.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                }
            }

            // Floating popup UI selector
            Surface(color = palette.surface, shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Popup style", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    FloatingUiStyle.entries.forEach { style ->
                        AppearanceOptionRow(
                            title = style.label,
                            subtitle = style.summary,
                            selected = settings.floatingUiStyle == style,
                            palette = palette,
                            onClick = { settingsStore.update { it.copy(floatingUiStyle = style) } },
                        )
                    }
                }
            }

            // Popup size selector
            Surface(color = palette.surface, shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Popup size", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BubbleSize.entries.forEach { sizeOption ->
                            FilterPill(
                                text = sizeOption.label,
                                selected = settings.bubbleSize == sizeOption,
                                palette = palette,
                                onClick = { settingsStore.update { it.copy(bubbleSize = sizeOption) } },
                            )
                        }
                    }
                }
            }

            // Smart floating & snooze behaviors
            Surface(color = palette.surface, shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Smart popup behavior", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    AppearanceToggleRow(
                        title = "Auto-appear when typing",
                        subtitle = "Shows a compact bubble right above the right side of your keyboard in messaging and text apps.",
                        checked = settings.showQuickBubbleOnTextFocus,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(showQuickBubbleOnTextFocus = v) } },
                    )
                    HorizontalDivider(color = palette.line)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Snooze length (bottom dock)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = palette.ink)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(5, 10, 15, 30).forEach { mins ->
                                FilterPill(
                                    text = "${mins}m",
                                    selected = settings.bubbleSnoozeMinutes == mins,
                                    palette = palette,
                                    onClick = { settingsStore.update { it.copy(bubbleSnoozeMinutes = mins) } },
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = palette.line)
                    AppearanceToggleRow(
                        title = "Live spoken words (2 lines, 5-6 words)",
                        subtitle = "Shows the last 5-6 heard words coming right out of the sound bars. Tap Hide anytime.",
                        checked = settings.showLiveWordTicker,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(showLiveWordTicker = v) } },
                    )
                    HorizontalDivider(color = palette.line)
                    AppearanceToggleRow(
                        title = "Show active popup when dictating",
                        subtitle = "Displays reactive sound bars while speaking so you always know Flow is listening.",
                        checked = settings.floatingPillEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(floatingPillEnabled = v) } },
                    )
                    OutlinedButton(
                        onClick = {
                            settingsStore.update {
                                it.copy(
                                    overlayAnchorEdge = OverlayAnchorEdge.RIGHT_EDGE,
                                    overlayXFraction = FlowSettings.DEFAULT_OVERLAY_X_FRACTION,
                                    overlayYFraction = FlowSettings.DEFAULT_OVERLAY_Y_FRACTION,
                                    hasCustomOverlayPosition = false,
                                    quickBubbleXFraction = FlowSettings.DEFAULT_QUICK_BUBBLE_X_FRACTION,
                                    quickBubbleYFraction = FlowSettings.DEFAULT_QUICK_BUBBLE_Y_FRACTION,
                                    hasCustomQuickBubblePosition = false,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Reset popup position above keyboard")
                    }
                }
            }

            // Flow tab studio style selector
            Surface(color = palette.surface, shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Flow tab layout", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    FlowStudioStyle.entries.forEach { style ->
                        AppearanceOptionRow(
                            title = style.label,
                            subtitle = style.summary,
                            selected = settings.studioStyle == style,
                            palette = palette,
                            onClick = { settingsStore.update { it.copy(studioStyle = style) } },
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun AnimatedPopupPreview(
    style: FloatingUiStyle,
    bubbleSize: BubbleSize,
    showTicker: Boolean,
    dark: Boolean,
    reduceMotion: Boolean = false,
) {
    var phase by remember { mutableFloatStateOf(0.8f) }
    LaunchedEffect(reduceMotion) {
        if (!reduceMotion) {
            while (true) {
                phase += 0.28f
                delay(75L)
            }
        }
    }
    val loudness = (0.35f + 0.55f * ((sin(phase.toDouble()) + 1.0) / 2.0).toFloat()).coerceIn(0.16f, 0.96f)
    val bars = List(14) { i ->
        val center = 1f - (abs(i - 6.5f) / 7.5f)
        val wave = ((sin((phase * 1.35f + i * 0.7f).toDouble()) + 1.0) / 2.0).toFloat()
        (0.14f + loudness * (0.45f + 0.55f * wave) * (0.55f + 0.45f * center)).coerceIn(0.10f, 1.0f)
    }
    val previewState = FlowUiState(
        phase = FlowPhase.LISTENING,
        elapsedMs = 4_000L,
        liveTickerWords = "keep my exact wording and order",
        waveform = WaveformSnapshot(rms = loudness, peak = loudness, bars = bars),
    )
    FlowOverlayHost(
        state = previewState,
        style = style,
        bubbleSize = bubbleSize,
        showWordTicker = showTicker,
        dark = dark,
        solid = false,
        hasBlurredWindow = false,
        reduceMotion = reduceMotion,
        onStop = {},
        onCancel = {},
        onTogglePrivacy = {},
        onHideTicker = {},
        onPasteOrCopy = {},
        onDismiss = {},
    )
}

@Composable
private fun AppearanceOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    palette: FlowPalette,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) palette.accentSoft else Color.Transparent)
            .border(1.dp, if (selected) palette.accent else palette.line, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = palette.ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = palette.secondary, style = MaterialTheme.typography.bodySmall)
        }
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun AppearanceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    palette: FlowPalette,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = palette.ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, color = palette.secondary, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
