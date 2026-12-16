package me.kavishdevar.librepods.flow.dictation.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.controller.FlowEngineHub
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.overlay.formatElapsed
import me.kavishdevar.librepods.flow.dictation.service.FlowDictationService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class FlowSheet { NONE, KEY_VAULT, ENGINES, MODELS, TRIGGERS }
private enum class HistoryFilter(val label: String) {
    ALL("All"),
    RECOVERY("Needs recovery"),
    ALTERNATES("Alternates"),
}

/**
 * Primary **Flow** tab screen hosted inside `pro`'s bottom navigation bar.
 *
 * Delivers an ultra-clean, dark-first dictation studio with:
 * - Hero whisper-reactive orb & live transcript preview
 * - Instant execution mode switcher (`Cloud` / `Local` / `Race`) + Privacy Lock
 * - 4 modular hub tiles (Key Vault, Engines & Audio, Local Models, Triggers)
 * - Durable zero-loss Recovery & History Drawer with waveform playback, Re-transcribe, Re-polish, and Alternate compare
 */
@Composable
fun FlowScreen(
    topBarSpace: Dp = 76.dp,
    bottomBarSpace: Dp = 84.dp,
    reduceMotion: Boolean = false,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val palette = rememberFlowPalette()
    val hub = remember(context) { FlowEngineHub.get(context) }

    val uiState by hub.controller.uiState.collectAsState()
    val settings by hub.settingsStore.state.collectAsState()
    val vaultSnap by hub.keyVault.state.collectAsState()
    val sessions by hub.sessionStore.sessions.collectAsState()
    val models by hub.modelManager.states.collectAsState()
    val accessConnected by FlowHostBridge.accessibilityConnected.collectAsState()
    val lastTargetApp by FlowHostBridge.targetAppName.collectAsState()

    var permTick by remember { mutableIntStateOf(0) }
    val micGranted = remember(permTick, context) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permTick++
        if (granted) FlowDictationService.startFromForeground(context)
    }

    var activeSheet by rememberSaveable { mutableStateOf(FlowSheet.NONE) }
    var historyFilter by rememberSaveable { mutableStateOf(HistoryFilter.ALL) }
    var reTranscribeTarget by remember { mutableStateOf<DictationSession?>(null) }
    var rePolishTarget by remember { mutableStateOf<DictationSession?>(null) }
    var compareAlternateTarget by remember { mutableStateOf<DictationSession?>(null) }

    val hasAnyKey = vaultSnap.keys.any { it.enabled }
    val installedModelsCount = models.values.count { it.status == me.kavishdevar.librepods.flow.asr.local.ModelInstallStatus.INSTALLED }
    val needsRecoveryCount = sessions.count { it.status == SessionStatus.NEEDS_RECOVERY || it.status == SessionStatus.FAILED }

    val readinessMessage = when {
        !micGranted -> "Allow Microphone to start dictating"
        !hasAnyKey && settings.executionMode != ExecutionMode.LOCAL_ONLY -> "Add a free Google AI Studio or Groq key"
        !accessConnected -> "Optional: Connect Accessibility for cursor auto-paste"
        else -> "Ready · ${settings.executionMode.label}"
    }
    val readinessAction: (() -> Unit)? = when {
        !micGranted -> { { micLauncher.launch(Manifest.permission.RECORD_AUDIO) } }
        !hasAnyKey && settings.executionMode != ExecutionMode.LOCAL_ONLY -> { { activeSheet = FlowSheet.KEY_VAULT } }
        !accessConnected -> { { FlowHostBridge.openAccessibilitySettings?.invoke(context) } }
        else -> null
    }

    val filteredSessions = remember(sessions, historyFilter) {
        when (historyFilter) {
            HistoryFilter.ALL -> sessions
            HistoryFilter.RECOVERY -> sessions.filter { it.status == SessionStatus.NEEDS_RECOVERY || it.status == SessionStatus.FAILED }
            HistoryFilter.ALTERNATES -> sessions.filter { it.hasAlternate }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Spacer(Modifier.height(topBarSpace))

        // Editorial hero header matching Breathe's calm typography
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                "CROSS-APP VOICE AGENT",
                color = palette.secondary,
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.8.sp,
            )
            Text(
                "Flow.",
                color = palette.ink,
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 44.sp,
                    lineHeight = 48.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-1.5).sp,
                ),
            )
            Text(
                "Zero-loss voice to text across every app.",
                color = palette.secondary,
                style = MaterialTheme.typography.bodyLarge,
            )
        }

        // Readiness strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.line, RoundedCornerShape(14.dp))
                .then(
                    if (readinessAction != null) Modifier.clickable(role = Role.Button, onClick = readinessAction)
                    else Modifier
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val dotColor = when {
                !micGranted -> palette.warningAmber
                !hasAnyKey && settings.executionMode != ExecutionMode.LOCAL_ONLY -> palette.accent
                !accessConnected -> palette.secondary
                else -> palette.privacyGreen
            }
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
            Text(
                text = readinessMessage,
                color = palette.ink,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            if (readinessAction != null) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = palette.ink, modifier = Modifier.size(18.dp))
            }
        }

        // Hero Dictation Stage Card
        FlowHeroStageCard(
            uiState = uiState,
            mode = settings.executionMode,
            targetAppLabel = uiState.targetAppName ?: lastTargetApp ?: "Any app",
            palette = palette,
            reduceMotion = reduceMotion,
            onToggleRecord = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                if (uiState.isActiveRecording) {
                    FlowDictationService.stop(context)
                } else if (!micGranted) {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    FlowDictationService.startFromForeground(context)
                }
            },
            onCancel = { FlowDictationService.cancel(context) },
            onSelectMode = { mode ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                hub.settingsStore.update { it.copy(executionMode = mode) }
            },
            onCopyLatest = {
                val text = uiState.livePreview.ifBlank { uiState.lastDeliveredText }
                if (text.isNotBlank()) {
                    FlowHostBridge.copyToClipboard(context, text)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            },
        )

        // 2x2 Quick Hub Tiles
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HubTile(
                    title = "Key Vault",
                    subtitle = if (vaultSnap.keys.isEmpty()) "Add free key" else "${vaultSnap.keys.size} ${if (vaultSnap.keys.size == 1) "key" else "keys"} · ${vaultSnap.policy.label.substringBefore(' ')}",
                    badge = if (hasAnyKey) "Encrypted" else "Setup",
                    badgeColor = if (hasAnyKey) palette.privacyGreen else palette.accent,
                    palette = palette,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { activeSheet = FlowSheet.KEY_VAULT },
                )
                HubTile(
                    title = "Engines & Audio",
                    subtitle = "${settings.customVocabulary.size} vocab · ${if (settings.whisperBoostEnabled) "Whisper boost" else "Standard"}",
                    badge = settings.executionMode.shortLabel,
                    badgeColor = palette.accent,
                    palette = palette,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { activeSheet = FlowSheet.ENGINES },
                )
            }
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HubTile(
                    title = "Local Models",
                    subtitle = if (installedModelsCount == 0) "Cohere Nano · Parakeet" else "$installedModelsCount installed · ${settings.localThreadCount}T :asr",
                    badge = "Offline",
                    badgeColor = palette.polishViolet,
                    palette = palette,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { activeSheet = FlowSheet.MODELS },
                )
                HubTile(
                    title = "Triggers",
                    subtitle = if (settings.airPodsStemTriggersFlow) "AirPods + One UI shortcuts" else "QS tile · Edge swipe · Side key",
                    badge = "S26 FE",
                    badgeColor = palette.secondary,
                    palette = palette,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { activeSheet = FlowSheet.TRIGGERS },
                )
            }
        }

        // Durable Recovery & History Drawer
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Recovery & History",
                    color = palette.ink,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (needsRecoveryCount > 0) {
                    MiniBadge(
                        text = "$needsRecoveryCount saved",
                        textColor = palette.warningAmber,
                        bgColor = palette.warningAmber.copy(alpha = 0.16f),
                    )
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HistoryFilter.entries.forEach { f ->
                    FilterPill(
                        text = f.label,
                        selected = historyFilter == f,
                        palette = palette,
                        onClick = { historyFilter = f },
                    )
                }
            }

            if (filteredSessions.isEmpty()) {
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, palette.line, RoundedCornerShape(22.dp)),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (sessions.isEmpty()) "Your recordings live here safely" else "Nothing matches this filter",
                            color = palette.ink,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Every ramble streams directly to local WAV storage before it ever hits the network, so dropped Wi-Fi or rate limits can never lose your words.",
                            color = palette.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            } else {
                filteredSessions.forEach { session ->
                    FlowSessionCard(
                        session = session,
                        isPlaying = uiState.playingAudioSessionId == session.id,
                        isBusy = uiState.busySessionId == session.id,
                        palette = palette,
                        onPlayToggle = { hub.controller.toggleAudioPlayback(session.id) },
                        onCopy = {
                            if (session.bestText.isNotBlank()) {
                                FlowHostBridge.copyToClipboard(context, session.bestText)
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onReTranscribe = { reTranscribeTarget = session },
                        onRePolish = { rePolishTarget = session },
                        onCompareAlternate = { compareAlternateTarget = session },
                        onDelete = { hub.controller.deleteSession(session.id) },
                    )
                }
            }
        }

        Spacer(Modifier.height(bottomBarSpace + 16.dp))
    }

    // Modular sub-sheets
    when (activeSheet) {
        FlowSheet.KEY_VAULT -> FlowKeyVaultSheet(hub.keyVault, palette) { activeSheet = FlowSheet.NONE }
        FlowSheet.ENGINES -> FlowEngineSettingsSheet(hub.settingsStore, palette) { activeSheet = FlowSheet.NONE }
        FlowSheet.MODELS -> FlowModelManagerSheet(hub.modelManager, hub.localAsrClient, hub.settingsStore, palette) { activeSheet = FlowSheet.NONE }
        FlowSheet.TRIGGERS -> FlowTriggersSheet(hub.settingsStore, palette) { activeSheet = FlowSheet.NONE }
        FlowSheet.NONE -> Unit
    }

    // Re-transcribe engine picker dialog
    reTranscribeTarget?.let { session ->
        AlertDialog(
            onDismissRequest = { reTranscribeTarget = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.secondary,
            title = { Text("Re-transcribe recording") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Pick which engine should transcribe this saved WAV file:")
                    TextButton(onClick = {
                        hub.controller.reTranscribeSession(session.id, ApiVendor.GOOGLE_AI_STUDIO)
                        reTranscribeTarget = null
                    }) { Text("Google Gemini Transcribe 1 (up to 8 hr, SMART)") }
                    TextButton(onClick = {
                        hub.controller.reTranscribeSession(session.id, ApiVendor.GROQ)
                        reTranscribeTarget = null
                    }) { Text("Groq Whisper v3 Turbo (fast batch)") }
                    TextButton(onClick = {
                        hub.controller.reTranscribeSession(session.id, null)
                        reTranscribeTarget = null
                    }) { Text("Local on-device (:asr process)") }
                }
            },
            confirmButton = {
                TextButton(onClick = { reTranscribeTarget = null }) { Text("Close") }
            },
        )
    }

    // Re-polish persona picker dialog
    rePolishTarget?.let { session ->
        AlertDialog(
            onDismissRequest = { rePolishTarget = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.secondary,
            title = { Text("Re-polish transcript") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Reshape this recording for a specific style:")
                    listOf(
                        DictationPersona.CLAUDE_PROMPT,
                        DictationPersona.CASUAL_CHAT,
                        DictationPersona.EMAIL,
                        DictationPersona.STRUCTURED_NOTES,
                        DictationPersona.VERBATIM,
                    ).forEach { persona ->
                        TextButton(onClick = {
                            hub.controller.rePolishSession(session.id, persona)
                            rePolishTarget = null
                        }) { Text(persona.label) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { rePolishTarget = null }) { Text("Close") }
            },
        )
    }

    // Dual-Engine Race alternate candidate inspection dialog
    compareAlternateTarget?.let { session ->
        AlertDialog(
            onDismissRequest = { compareAlternateTarget = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.ink,
            title = { Text("Dual-Engine Alternate") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Emitted winner (${session.winningEngine?.label ?: "Primary"}):",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                    )
                    Text(session.bestText, style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider(color = palette.line)
                    Text(
                        "Silent alternate (${session.alternateEngine?.label ?: "Secondary"}):",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.polishViolet,
                    )
                    Text(session.alternateTranscript.orEmpty(), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    hub.controller.promoteAlternate(session.id)
                    compareAlternateTarget = null
                }) { Text("Use Alternate & Copy") }
            },
            dismissButton = {
                TextButton(onClick = { compareAlternateTarget = null }) { Text("Keep Winner") }
            },
        )
    }
}

@Composable
private fun FlowHeroStageCard(
    uiState: me.kavishdevar.librepods.flow.dictation.controller.FlowUiState,
    mode: ExecutionMode,
    targetAppLabel: String,
    palette: FlowPalette,
    reduceMotion: Boolean,
    onToggleRecord: () -> Unit,
    onCancel: () -> Unit,
    onSelectMode: (ExecutionMode) -> Unit,
    onCopyLatest: () -> Unit,
) {
    val active = uiState.isActiveRecording
    val stageAccent by animateColorAsState(
        targetValue = when {
            active && mode == ExecutionMode.LOCAL_ONLY -> palette.privacyGreen
            active -> palette.accent
            uiState.phase == FlowPhase.POLISHING -> palette.polishViolet
            uiState.phase == FlowPhase.INSERTED -> palette.privacyGreen
            else -> palette.accent
        },
        label = "flow-stage-accent",
    )
    val orbScale by animateFloatAsState(
        targetValue = if (active) 1f + (uiState.waveform.rms * 0.10f) else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 420f),
        label = "flow-orb-scale",
    )

    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        if (active) stageAccent.copy(alpha = 0.6f) else palette.line,
                        palette.line.copy(alpha = 0.4f),
                    )
                ),
                shape = RoundedCornerShape(26.dp),
            ),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Top context strip: target app + whisper indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (mode == ExecutionMode.LOCAL_ONLY) {
                        Icon(Icons.Filled.Lock, contentDescription = null, tint = palette.privacyGreen, modifier = Modifier.size(13.dp))
                    }
                    Text(
                        text = "$targetAppLabel · ${uiState.activePersona.shortLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.secondary,
                    )
                }
                Text(
                    text = if (active) formatElapsed(uiState.elapsedMs) else if (uiState.phase == FlowPhase.POLISHING) "Sharpening" else "Ready",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (active) stageAccent else palette.secondary,
                )
            }

            // Whisper-reactive waveform bar array
            FlowHeroWaveform(
                bars = uiState.waveform.bars,
                isActive = active,
                accent = stageAccent,
                idleColor = palette.line,
                reduceMotion = reduceMotion,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(horizontal = 8.dp),
            )

            // Central tactile record/stop orb
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (active) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(palette.surfaceElevated),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel recording", tint = palette.secondary)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .scale(if (reduceMotion) 1f else orbScale)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(stageAccent, stageAccent.copy(alpha = 0.78f))
                            )
                        )
                        .semantics { contentDescription = if (active) "Finish dictation" else "Start Flow dictation" }
                        .clickable(role = Role.Button, onClick = onToggleRecord),
                    contentAlignment = Alignment.Center,
                ) {
                    val orbInk = if (palette.dark) Color(0xFF0A0C10) else Color.White
                    if (active) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(orbInk)
                        )
                    } else {
                        Text(
                            text = "Speak",
                            color = orbInk,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (active) {
                    Spacer(Modifier.width(44.dp))
                }
            }

            // Live interim/finalized transcript preview or status line
            val preview = uiState.livePreview.ifBlank { uiState.lastDeliveredText }
            AnimatedVisibility(visible = preview.isNotBlank() || !uiState.statusMessage.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surfaceElevated)
                        .clickable(enabled = preview.isNotBlank(), onClick = onCopyLatest)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (preview.isNotBlank()) {
                        Text(
                            text = preview,
                            color = palette.ink,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = uiState.statusMessage
                                ?: if (active && uiState.waveform.isWhisperDetected) "Whisper picked up clearly"
                                else "Tap to copy transcript",
                            color = palette.secondary,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        uiState.winningEngine?.let { eng ->
                            MiniBadge(eng.label, palette.accent, palette.accentSoft)
                        }
                    }
                }
            }

            // Execution mode quick segmented capsule
            val capsuleTrack = if (palette.dark) Color(0xFF0E121A) else palette.surfaceElevated
            val capsuleSelected = if (palette.dark) palette.surfaceElevated else palette.surface
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(capsuleTrack)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ExecutionMode.entries.forEach { option ->
                    val on = mode == option
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (on) capsuleSelected else Color.Transparent)
                            .then(
                                if (on && palette.dark) Modifier.border(1.dp, palette.line, RoundedCornerShape(12.dp))
                                else Modifier
                            )
                            .clickable { onSelectMode(option) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = option.shortLabel,
                            color = if (on) palette.ink else palette.secondary,
                            fontSize = 13.sp,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HubTile(
    title: String,
    subtitle: String,
    badge: String,
    badgeColor: Color,
    palette: FlowPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
            .border(1.dp, palette.line, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MiniBadge(badge, badgeColor, badgeColor.copy(alpha = 0.16f))
            Text(title, color = palette.ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(subtitle, color = palette.secondary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun FlowSessionCard(
    session: DictationSession,
    isPlaying: Boolean,
    isBusy: Boolean,
    palette: FlowPalette,
    onPlayToggle: () -> Unit,
    onCopy: () -> Unit,
    onReTranscribe: () -> Unit,
    onRePolish: () -> Unit,
    onCompareAlternate: () -> Unit,
    onDelete: () -> Unit,
) {
    val timeLabel = remember(session.createdAtMs) {
        SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()).format(Date(session.createdAtMs))
    }
    val statusColor = when (session.status) {
        SessionStatus.COMPLETED -> palette.privacyGreen
        SessionStatus.NEEDS_RECOVERY -> palette.warningAmber
        SessionStatus.FAILED -> palette.dangerRed
        SessionStatus.PROCESSING -> palette.polishViolet
        SessionStatus.RECORDING -> palette.accent
    }

    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, palette.line, RoundedCornerShape(22.dp)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    MiniBadge(session.status.label, statusColor, statusColor.copy(alpha = 0.16f))
                    session.targetAppName?.let { app ->
                        MiniBadge(app, palette.secondary, palette.surfaceElevated)
                    }
                    if (session.hasAlternate) {
                        MiniBadge("Alternate", palette.polishViolet, palette.polishViolet.copy(alpha = 0.18f))
                    }
                }
                Text(
                    text = "$timeLabel · ${formatElapsed(session.durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.secondary,
                )
            }

            // Audio replay strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surfaceElevated)
                    .clickable(onClick = onPlayToggle)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) palette.accent else palette.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Close else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Stop playback" else "Play recording",
                        tint = if (isPlaying) Color(0xFF0A0C10) else palette.ink,
                        modifier = Modifier.size(16.dp),
                    )
                }
                SessionWaveformStrip(
                    peaks = session.waveformPeaks,
                    playing = isPlaying,
                    accent = palette.accent,
                    muted = palette.secondary,
                    modifier = Modifier
                        .weight(1f)
                        .height(24.dp),
                )
            }

            // Transcript or recovery message
            if (session.bestText.isNotBlank()) {
                Text(
                    text = session.bestText,
                    color = palette.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (!session.errorMessage.isNullOrBlank()) {
                Text(
                    text = session.errorMessage.orEmpty(),
                    color = palette.warningAmber,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            val metaParts = buildList {
                session.winningEngine?.let { add(it.label) }
                session.keyLabelUsed?.let { add(it) }
                add(session.persona.shortLabel)
            }
            Text(
                text = if (isBusy) "Working..." else metaParts.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = palette.secondary,
            )

            // 1-tap Recovery & Reuse action row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (session.bestText.isNotBlank()) {
                    SmallActionChip("Copy", Icons.Filled.Check, palette, onCopy)
                }
                SmallActionChip("Re-transcribe", Icons.Filled.Refresh, palette, onReTranscribe)
                if (session.bestText.isNotBlank()) {
                    SmallActionChip("Re-polish", null, palette, onRePolish)
                }
                if (session.hasAlternate) {
                    SmallActionChip("Compare Alternate", null, palette, onCompareAlternate)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete recording", tint = palette.secondary, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SmallActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    palette: FlowPalette,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(palette.surfaceElevated)
            .border(1.dp, palette.line, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = palette.accent, modifier = Modifier.size(13.dp))
        }
        Text(label, color = palette.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
