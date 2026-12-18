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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.FlowStudioStyle
import me.kavishdevar.librepods.flow.asr.model.OverlayAnchorEdge
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore

/**
 * Sheet for picking Flow's 3 tab UI styles, 3 floating popup styles, live 1–3 spoken word ticker,
 * opt-in faint ghost text near the active input box, and magnetic edge bubble snapping.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowAppearanceSheet(
    settingsStore: FlowSettingsStore,
    palette: FlowPalette,
    onDismiss: () -> Unit,
) {
    val settings by settingsStore.state.collectAsState()
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)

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
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SheetHeader(
                title = "Appearance & Floating UI",
                subtitle = "Choose how Flow looks in the app and over other apps",
                palette = palette,
                onDismiss = onDismiss,
            )

            // Live mini preview card of selected floating popup style
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().border(0.8.dp, palette.line, RoundedCornerShape(24.dp)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "LIVE PREVIEW",
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.2.sp,
                        color = palette.secondary,
                    )
                    FloatingStylePreview(
                        style = settings.floatingUiStyle,
                        showTicker = settings.showLiveWordTicker,
                        accent = palette.accent,
                    )
                    if (settings.ghostPreviewEnabled) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (palette.dark) Color(0x40FFFFFF) else Color(0x18000000))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "faint live preview near your text box…",
                                color = palette.ink.copy(alpha = 0.55f),
                                fontSize = 11.sp,
                                fontStyle = FontStyle.Italic,
                            )
                        }
                    }
                }
            }

            // Floating popup UI selector
            Surface(color = palette.surface, shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Floating popup style", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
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

            // Smart floating behaviors
            Surface(color = palette.surface, shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Smart floating behavior", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    AppearanceToggleRow(
                        title = "Live spoken words (1–3 words)",
                        subtitle = "Shows the last 1–3 heard words right in the popup so you can check clarity. Tap Hide anytime.",
                        checked = settings.showLiveWordTicker,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(showLiveWordTicker = v) } },
                    )
                    HorizontalDivider(color = palette.line)
                    AppearanceToggleRow(
                        title = "Faint live text near input box",
                        subtitle = "Shows a subtle non-blocking ghost preview next to the active text field while dictating.",
                        checked = settings.ghostPreviewEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(ghostPreviewEnabled = v) } },
                    )
                    HorizontalDivider(color = palette.line)
                    AppearanceToggleRow(
                        title = "Show floating popup over other apps",
                        subtitle = "Magnetic edge-snapping with automatic keyboard avoidance and swipe-to-dismiss.",
                        checked = settings.floatingPillEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(floatingPillEnabled = v) } },
                    )
                    OutlinedButton(
                        onClick = {
                            settingsStore.update {
                                it.copy(
                                    overlayAnchorEdge = OverlayAnchorEdge.TOP_CENTER,
                                    overlayYFraction = FlowSettings.DEFAULT_OVERLAY_Y_FRACTION,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Reset popup position to top center")
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun FloatingStylePreview(
    style: FloatingUiStyle,
    showTicker: Boolean,
    accent: Color,
) {
    when (style) {
        FloatingUiStyle.DYNAMIC_PILL -> {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF0A0B0F))
                    .border(0.8.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                    Text("0:04", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.14f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                        Text("Cloud", color = Color.White, fontSize = 10.sp)
                    }
                    Box(Modifier.clip(RoundedCornerShape(12.dp)).background(accent).padding(horizontal = 9.dp, vertical = 3.dp)) {
                        Text("Done", color = Color(0xFF05070B), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                if (showTicker) {
                    Text("ship it tomorrow", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        FloatingUiStyle.FLOATING_ORB -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showTicker) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF0A0B0F))
                            .border(0.7.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text("ship it tomorrow", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0A0B0F))
                        .border(1.8.dp, accent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(13.dp).clip(RoundedCornerShape(4.dp)).background(accent))
                }
            }
        }
        FloatingUiStyle.MINIMAL_BAR -> {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF0A0B0F))
                    .border(0.7.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
                Text(
                    text = if (showTicker) "ship it tomorrow" else "Listening · 0:04",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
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
