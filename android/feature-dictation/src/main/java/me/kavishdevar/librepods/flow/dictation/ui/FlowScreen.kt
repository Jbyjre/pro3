package me.kavishdevar.librepods.flow.dictation.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.flow.asr.local.ModelInstallStatus
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FlowStudioStyle
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.asr.model.VolumeShortcutMode
import me.kavishdevar.librepods.flow.asr.storage.FlowInsightsCalculator
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.controller.FlowEngineHub
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.controller.FlowUiState
import me.kavishdevar.librepods.flow.dictation.controller.ReTranscribeTarget
import me.kavishdevar.librepods.flow.dictation.overlay.formatElapsed
import me.kavishdevar.librepods.flow.dictation.service.FlowDictationService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class FlowSheet { NONE, KEY_VAULT, ENGINES, MODELS, APPEARANCE, TRIGGERS, INSIGHTS }

private enum class HistoryFilter(val label: String) {
    ALL("All"),
    RECOVERY("Needs recovery"),
    ALTERNATES("Alternates"),
}

private enum class HistorySort(val label: String) {
    NEWEST("Newest"),
    OLDEST("Oldest"),
    LONGEST("Longest"),
    BY_APP("By app"),
}

/**
 * Primary **Flow** tab screen hosted inside `pro`'s bottom navigation bar.
 *
 * Visually aligned 1:1 with the AirPods and Phone tabs:
 * - Calm `16.dp` horizontal margins on `MaterialTheme.colorScheme.surfaceContainer`
 * - Top centered status dot & concise readiness line (no duplicate giant title beneath the Liquid Glass header)
 * - `32.dp` Liquid Glass studio hero adapting across [FlowStudioStyle.APPLE_GLASS], [FlowStudioStyle.COMPACT_PRO], and [FlowStudioStyle.FOCUS_MINIMAL]
 * - Grouped `28.dp` iOS-style settings list with colored icon tiles and hairline inset dividers
 * - Searchable Recent Dictations & Recovery drawer with audio replay, 6-target Re-transcribe, Re-polish, Alternate compare, and Clear all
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
    val quotaSnap by hub.quotaTracker.state.collectAsState()
    val snoozeUntilMs by hub.snoozeUntilMs.collectAsState()
    val isLivePreviewShowing by hub.isLivePreviewShowing.collectAsState()
    val sessions by hub.sessionStore.sessions.collectAsState()
    val models by hub.modelManager.states.collectAsState()
    val keyHealth by hub.keyHealth.collectAsState()
    val testingKeys by hub.testingKeys.collectAsState()
    val accessConnected by FlowHostBridge.accessibilityConnected.collectAsState()
    val lastTargetApp by FlowHostBridge.targetAppName.collectAsState()
    val reduceTransparency = remember(context) { FlowHostBridge.isReduceTransparencyEnabled(context) }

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
    var historySort by rememberSaveable { mutableStateOf(HistorySort.NEWEST) }
    var historySearch by rememberSaveable { mutableStateOf("") }
    var readerTarget by remember { mutableStateOf<DictationSession?>(null) }
    var reTranscribeTarget by remember { mutableStateOf<DictationSession?>(null) }
    var rePolishTarget by remember { mutableStateOf<DictationSession?>(null) }
    var compareAlternateTarget by remember { mutableStateOf<DictationSession?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }

    val enabledKeys = vaultSnap.keys.filter { it.enabled }
    val googleCount = enabledKeys.count { it.vendor == ApiVendor.GOOGLE_AI_STUDIO }
    val cohereCount = enabledKeys.count { it.vendor == ApiVendor.COHERE }
    val openRouterCount = enabledKeys.count { it.vendor == ApiVendor.OPENROUTER }
    val hasAnyKey = enabledKeys.isNotEmpty()
    val installedModelsCount = models.values.count { it.status == ModelInstallStatus.INSTALLED }
    val needsRecoveryCount = sessions.count { it.status == SessionStatus.NEEDS_RECOVERY || it.status == SessionStatus.FAILED }
    val insights = remember(sessions) { FlowInsightsCalculator.compute(sessions) }

    val keySummary = remember(googleCount, cohereCount, openRouterCount, enabledKeys.size, settings.cohereSpeechModel) {
        val parts = buildList {
            if (googleCount > 0) add("$googleCount Google")
            if (cohereCount > 0) add("Cohere ${if (settings.cohereSpeechModel.modelId.contains("nano")) "Nano" else "2B"}")
            if (openRouterCount > 0) add("OpenRouter")
        }
        when {
            parts.isNotEmpty() -> parts.joinToString(" · ")
            enabledKeys.isNotEmpty() -> "${enabledKeys.size} ${if (enabledKeys.size == 1) "key" else "keys"} ready"
            else -> "Add Cohere or Google keys"
        }
    }

    val readinessMessage = when {
        !micGranted -> "Allow Microphone to start dictating"
        !hasAnyKey && settings.executionMode != ExecutionMode.LOCAL_ONLY -> "Tap to add a Cohere or Google API key"
        !accessConnected -> "Optional: Turn on Accessibility for cursor paste"
        else -> "Ready · $keySummary"
    }
    val readinessDot = when {
        !micGranted -> palette.warningAmber
        !hasAnyKey && settings.executionMode != ExecutionMode.LOCAL_ONLY -> palette.accent
        !accessConnected -> palette.secondary
        else -> palette.privacyGreen
    }
    val readinessAction: (() -> Unit)? = when {
        !micGranted -> { { micLauncher.launch(Manifest.permission.RECORD_AUDIO) } }
        !hasAnyKey && settings.executionMode != ExecutionMode.LOCAL_ONLY -> { { activeSheet = FlowSheet.KEY_VAULT } }
        !accessConnected -> { { FlowHostBridge.openAccessibilitySettings?.invoke(context) } }
        else -> null
    }

    val filteredSessions = remember(sessions, historyFilter, historySort, historySearch) {
        val q = historySearch.trim()
        val matched = sessions.filter { session ->
            val matchesFilter = when (historyFilter) {
                HistoryFilter.ALL -> true
                HistoryFilter.RECOVERY -> session.status == SessionStatus.NEEDS_RECOVERY || session.status == SessionStatus.FAILED
                HistoryFilter.ALTERNATES -> session.hasAlternate
            }
            val matchesQuery = q.isEmpty() ||
                session.bestText.contains(q, ignoreCase = true) ||
                (session.targetAppName?.contains(q, ignoreCase = true) == true) ||
                (session.winningEngine?.label?.contains(q, ignoreCase = true) == true)
            matchesFilter && matchesQuery
        }
        when (historySort) {
            HistorySort.NEWEST -> matched.sortedByDescending { it.createdAtMs }
            HistorySort.OLDEST -> matched.sortedBy { it.createdAtMs }
            HistorySort.LONGEST -> matched.sortedByDescending { FlowInsightsCalculator.countWords(it.bestText) }
            HistorySort.BY_APP -> matched.sortedWith(
                compareBy<DictationSession> { (it.targetAppName ?: "Flow").lowercase(Locale.getDefault()) }
                    .thenByDescending { it.createdAtMs }
            )
        }
    }

    val onToggleRecord = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        if (uiState.isActiveRecording) {
            FlowDictationService.stop(context)
        } else if (!micGranted) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            FlowDictationService.startFromForeground(context)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(topBarSpace))

        // Calm centered status indicator matching AirPods/Phone aesthetic
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(50))
                .then(
                    if (readinessAction != null) Modifier.clickable(role = Role.Button, onClick = readinessAction)
                    else Modifier
                )
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(readinessDot))
            Spacer(Modifier.width(8.dp))
            Text(
                text = readinessMessage,
                color = palette.ink.copy(alpha = 0.84f),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (readinessAction != null) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = palette.secondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        // Snoozed quick-popup resume banner
        val nowMs = System.currentTimeMillis()
        if (snoozeUntilMs > nowMs) {
            val remainingMin = (((snoozeUntilMs - nowMs) + 59_999L) / 60_000L).coerceAtLeast(1L)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(50))
                    .background(palette.warningAmber.copy(alpha = 0.16f))
                    .border(0.8.dp, palette.warningAmber.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = { hub.clearSnooze() })
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "Popup snoozed (${remainingMin}m left) · Tap to resume",
                    color = palette.warningAmber,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        val latestReadableSession = remember(sessions) { sessions.firstOrNull { it.bestText.isNotBlank() } }

        // 32.dp Liquid Glass studio hero adapting to the chosen FlowStudioStyle
        FlowStudioHero(
            studioStyle = settings.studioStyle,
            uiState = uiState,
            mode = settings.executionMode,
            targetAppLabel = uiState.targetAppName ?: lastTargetApp ?: "Any app",
            showWordTicker = settings.showLiveWordTicker,
            speechLabel = settings.speechProvider.shortLabel,
            polishLabel = settings.polishBrain.shortLabel,
            chunkSecondsLabel = if (settings.chunkedQueueEnabled) "${settings.chunkCadenceMs / 1000}s queue" else "Single pass",
            palette = palette,
            reduceMotion = reduceMotion,
            reduceTransparency = reduceTransparency,
            onToggleRecord = onToggleRecord,
            onCancel = { FlowDictationService.cancel(context) },
            onSelectMode = { mode ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                hub.settingsStore.update { it.copy(executionMode = mode) }
            },
            onOpenLatestReader = if (!uiState.isActiveRecording && latestReadableSession != null) {
                { readerTarget = latestReadableSession }
            } else null,
            onCopyLatest = {
                val text = uiState.livePreview.ifBlank { uiState.lastDeliveredText }
                if (text.isNotBlank()) {
                    FlowHostBridge.copyToClipboard(context, text)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            },
        )

        // Grouped 28.dp iOS-style settings list matching AirPods & Phone tabs
        Surface(
            color = palette.surface,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(0.6.dp, palette.line.copy(alpha = 0.55f), RoundedCornerShape(28.dp)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                FlowGroupedRow(
                    icon = Icons.Filled.Lock,
                    iconBg = Color(0xFF34C759),
                    title = "Key Vault",
                    summary = keySummary,
                    badge = if (hasAnyKey) "${enabledKeys.size}" else "Setup",
                    badgeColor = if (hasAnyKey) palette.privacyGreen else palette.accent,
                    palette = palette,
                    onClick = { activeSheet = FlowSheet.KEY_VAULT },
                )
                FlowRowDivider(palette)
                FlowGroupedRow(
                    icon = Icons.Filled.Build,
                    iconBg = Color(0xFF007AFF),
                    title = "Models, Speed & Vocabulary",
                    summary = "${settings.speechProvider.shortLabel} · ${settings.polishBrain.shortLabel} · ${settings.customVocabulary.size} terms",
                    palette = palette,
                    onClick = { activeSheet = FlowSheet.ENGINES },
                )
                FlowRowDivider(palette)
                FlowGroupedRow(
                    icon = Icons.Filled.Star,
                    iconBg = Color(0xFFAF52DE),
                    title = "On-Device Cohere Nano",
                    summary = if (installedModelsCount > 0) "Installed · offline ready" else "284 MB download · runs locally",
                    badge = if (installedModelsCount > 0) "Ready" else "Offline",
                    badgeColor = if (installedModelsCount > 0) palette.privacyGreen else palette.polishViolet,
                    palette = palette,
                    onClick = { activeSheet = FlowSheet.MODELS },
                )
                FlowRowDivider(palette)
                FlowGroupedRow(
                    icon = Icons.Filled.Settings,
                    iconBg = Color(0xFFFF9500),
                    title = "Appearance & Floating UI",
                    summary = "${settings.studioStyle.label} · ${settings.floatingUiStyle.label}",
                    palette = palette,
                    onClick = { activeSheet = FlowSheet.APPEARANCE },
                )
                FlowRowDivider(palette)
                val popupPart = if (settings.showQuickBubbleOnTextFocus) "Auto-popup on typing" else "Auto-popup off"
                val volPart = if (settings.volumeShortcutMode == VolumeShortcutMode.OFF) "Volume keys off" else settings.volumeShortcutMode.label
                FlowGroupedRow(
                    icon = Icons.Filled.Info,
                    iconBg = Color(0xFF5856D6),
                    title = "Shortcuts & Permissions",
                    summary = "$popupPart · $volPart",
                    palette = palette,
                    onClick = { activeSheet = FlowSheet.TRIGGERS },
                )
                FlowRowDivider(palette)
                FlowGroupedRow(
                    icon = Icons.AutoMirrored.Filled.List,
                    iconBg = Color(0xFF32ADE6),
                    title = "Insights & Usage",
                    summary = if (insights.totalSessions > 0) {
                        "${"%,d".format(insights.totalWords)} words · ${insights.totalSessions} ${if (insights.totalSessions == 1) "dictation" else "dictations"}"
                    } else {
                        "Words, pace & time saved"
                    },
                    palette = palette,
                    onClick = { activeSheet = FlowSheet.INSIGHTS },
                )
            }
        }

        // Recent Dictations & Recovery section
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Recent Dictations",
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
                if (sessions.isNotEmpty()) {
                    TextButton(onClick = { confirmClearAll = true }) {
                        Text("Clear all", color = palette.dangerRed, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            if (sessions.isNotEmpty()) {
                OutlinedTextField(
                    value = historySearch,
                    onValueChange = { historySearch = it },
                    placeholder = { Text("Search recordings or apps") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = palette.secondary) },
                    trailingIcon = {
                        if (historySearch.isNotEmpty()) {
                            IconButton(onClick = { historySearch = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = palette.secondary)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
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

            if (sessions.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HistorySort.entries.forEach { s ->
                        FilterPill(
                            text = s.label,
                            selected = historySort == s,
                            palette = palette,
                            onClick = { historySort = s },
                        )
                    }
                }
            }

            if (filteredSessions.isEmpty()) {
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.6.dp, palette.line.copy(alpha = 0.55f), RoundedCornerShape(28.dp)),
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
                            text = "Every dictation saves locally before it hits the network, so you can replay, swipe to delete, or re-transcribe with Cohere, Gemini, Groq, or on-device Nano anytime.",
                            color = palette.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            } else {
                filteredSessions.forEach { session ->
                    SwipeToDeleteCard(
                        palette = palette,
                        onDelete = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            hub.controller.deleteSession(session.id)
                        },
                    ) {
                        FlowSessionCard(
                            session = session,
                            isPlaying = uiState.playingAudioSessionId == session.id,
                            isBusy = uiState.busySessionId == session.id,
                            palette = palette,
                            onPlayToggle = { hub.controller.toggleAudioPlayback(session.id) },
                            onOpenReader = { readerTarget = session },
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
        }

        Spacer(Modifier.height(bottomBarSpace + 16.dp))
    }

    // Modular sub-sheets
    when (activeSheet) {
        FlowSheet.KEY_VAULT -> FlowKeyVaultSheet(
            vault = hub.keyVault,
            settingsStore = hub.settingsStore,
            keyHealth = keyHealth,
            testingKeys = testingKeys,
            onTestKey = hub::testKey,
            onTestAllKeys = hub::testAllKeys,
            palette = palette,
            quotaSnapshot = quotaSnap,
            onDismiss = { activeSheet = FlowSheet.NONE },
        )
        FlowSheet.ENGINES -> FlowEngineSettingsSheet(
            settingsStore = hub.settingsStore,
            palette = palette,
            onDismiss = { activeSheet = FlowSheet.NONE },
        )
        FlowSheet.MODELS -> FlowModelManagerSheet(
            modelManager = hub.modelManager,
            localAsrClient = hub.localAsrClient,
            settingsStore = hub.settingsStore,
            palette = palette,
            onDismiss = { activeSheet = FlowSheet.NONE },
        )
        FlowSheet.APPEARANCE -> FlowAppearanceSheet(
            settingsStore = hub.settingsStore,
            palette = palette,
            isLivePreviewShowing = isLivePreviewShowing,
            reduceMotion = reduceMotion,
            onToggleLivePreview = { hub.toggleLiveOverlayPreview() },
            onDismiss = { activeSheet = FlowSheet.NONE },
        )
        FlowSheet.TRIGGERS -> FlowTriggersSheet(
            settingsStore = hub.settingsStore,
            palette = palette,
            onDismiss = { activeSheet = FlowSheet.NONE },
        )
        FlowSheet.INSIGHTS -> FlowInsightsSheet(
            sessions = sessions,
            palette = palette,
            onDismiss = { activeSheet = FlowSheet.NONE },
        )
        FlowSheet.NONE -> Unit
    }

    // Full non-truncated transcript reader sheet
    readerTarget?.let { target ->
        val liveSession = sessions.firstOrNull { it.id == target.id } ?: target
        FlowTranscriptReaderSheet(
            session = liveSession,
            isPlaying = uiState.playingAudioSessionId == liveSession.id,
            palette = palette,
            onPlayToggle = { hub.controller.toggleAudioPlayback(liveSession.id) },
            onReTranscribe = { reTranscribeTarget = liveSession },
            onRePolish = { rePolishTarget = liveSession },
            onDelete = {
                hub.controller.deleteSession(liveSession.id)
                readerTarget = null
            },
            onDismiss = { readerTarget = null },
        )
    }

    // Re-transcribe engine picker (all 6 targets)
    reTranscribeTarget?.let { session ->
        AlertDialog(
            onDismissRequest = { reTranscribeTarget = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.secondary,
            title = { Text("Re-transcribe recording") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Pick which engine should transcribe this saved audio:")
                    ReTranscribeTarget.entries.forEach { target ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(palette.surfaceElevated)
                                .clickable {
                                    hub.controller.reTranscribeSession(session.id, target)
                                    reTranscribeTarget = null
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(target.label, color = palette.ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text(target.subtitle, color = palette.secondary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { reTranscribeTarget = null }) { Text("Close") }
            },
        )
    }

    // Re-clean persona picker
    rePolishTarget?.let { session ->
        AlertDialog(
            onDismissRequest = { rePolishTarget = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.secondary,
            title = { Text("Clean transcript") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Remove ums/stutters (or pick a style):")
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

    // Dual-Engine Race alternate candidate inspection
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

    // Clear all recordings confirmation
    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.secondary,
            title = { Text("Delete all recordings?") },
            text = { Text("This permanently deletes all ${sessions.size} saved audio files and transcripts from your phone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        hub.controller.deleteAllSessions()
                        confirmClearAll = false
                    },
                ) { Text("Delete all", color = palette.dangerRed) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun FlowStudioHero(
    studioStyle: FlowStudioStyle,
    uiState: FlowUiState,
    mode: ExecutionMode,
    targetAppLabel: String,
    showWordTicker: Boolean,
    speechLabel: String,
    polishLabel: String,
    chunkSecondsLabel: String,
    palette: FlowPalette,
    reduceMotion: Boolean,
    reduceTransparency: Boolean,
    onToggleRecord: () -> Unit,
    onCancel: () -> Unit,
    onSelectMode: (ExecutionMode) -> Unit,
    onOpenLatestReader: (() -> Unit)?,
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

    val heroBackdrop = rememberLayerBackdrop()
    val heroShape = RoundedCornerShape(32.dp)
    val compact = studioStyle == FlowStudioStyle.COMPACT_PRO
    val minimal = studioStyle == FlowStudioStyle.FOCUS_MINIMAL
    val verticalPad = if (compact) 16.dp else 22.dp
    val orbSize = when {
        compact -> 64.dp
        minimal -> 84.dp
        else -> 76.dp
    }
    val waveformHeight = when {
        compact -> 36.dp
        minimal -> 54.dp
        else -> 46.dp
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(heroShape)
            .border(
                width = 0.85.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        if (active) stageAccent.copy(alpha = 0.70f) else Color.White.copy(alpha = if (palette.dark) 0.34f else 0.90f),
                        palette.line.copy(alpha = if (palette.dark) 0.25f else 0.35f),
                    )
                ),
                shape = heroShape,
            ),
    ) {
        // Real studio gradient canvas recorded as the refraction backdrop layer for Kyant Liquid Glass controls.
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .layerBackdrop(heroBackdrop),
        ) {
            drawFlowStudioBackdrop(palette.dark, stageAccent)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = verticalPad),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp),
        ) {
            if (!minimal) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .flowBackdropGlass(
                            backdrop = heroBackdrop,
                            dark = palette.dark,
                            solid = reduceTransparency,
                            shape = RoundedCornerShape(50),
                            tier = FlowGlassTier.Inline,
                            tint = if (reduceTransparency) {
                                if (palette.dark) Color(0xFF1C1C1E) else Color(0xFFF5F5F7)
                            } else {
                                if (palette.dark) Color(0xFF181A20).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.56f)
                            },
                        )
                        .padding(horizontal = 14.dp, vertical = 8.dp),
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
                        text = when {
                            active -> formatElapsed(uiState.elapsedMs)
                            uiState.phase == FlowPhase.POLISHING -> "Cleaning"
                            else -> chunkSecondsLabel
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) stageAccent else palette.secondary,
                    )
                }
            }

            if (!minimal) {
                Text(
                    text = "Zero-loss voice to text across every app.",
                    color = palette.secondary,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            } else {
                // Keep text present in semantics/tree for consistency across styles
                Text(
                    text = "Zero-loss voice to text across every app.",
                    color = palette.secondary.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                )
            }

            FlowHeroWaveform(
                bars = uiState.waveform.bars,
                isActive = active,
                accent = stageAccent,
                idleColor = palette.line.copy(alpha = if (palette.dark) 0.55f else 0.75f),
                reduceMotion = reduceMotion,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(waveformHeight)
                    .padding(horizontal = 8.dp),
            )

            // Live 5–6 spoken word feedback strip while recording
            if (active && showWordTicker && !uiState.liveTickerTemporarilyHidden && uiState.liveTickerWords.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .flowBackdropGlass(
                            backdrop = heroBackdrop,
                            dark = palette.dark,
                            solid = reduceTransparency,
                            shape = RoundedCornerShape(18.dp),
                            tier = FlowGlassTier.Inline,
                            tint = stageAccent.copy(alpha = if (reduceTransparency) 0.24f else 0.16f),
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = uiState.liveTickerWords,
                        color = stageAccent,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Floating Liquid Glass Speak/Stop orb
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (active) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .size(44.dp)
                            .flowBackdropGlass(
                                backdrop = heroBackdrop,
                                dark = palette.dark,
                                solid = reduceTransparency,
                                shape = CircleShape,
                                tier = FlowGlassTier.Inline,
                            )
                            .clip(CircleShape),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel recording", tint = palette.secondary)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(orbSize)
                        .scale(if (reduceMotion) 1f else orbScale)
                        .flowBackdropGlass(
                            backdrop = heroBackdrop,
                            dark = palette.dark,
                            solid = reduceTransparency,
                            shape = CircleShape,
                            tier = FlowGlassTier.Floating,
                            tint = stageAccent.copy(alpha = if (reduceTransparency) 1f else 0.78f),
                        )
                        .clip(CircleShape)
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

            if (compact && !active) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MiniBadge(speechLabel, palette.accent, palette.accentSoft)
                    MiniBadge(polishLabel, palette.polishViolet, palette.polishViolet.copy(alpha = 0.14f))
                }
            }

            // Live transcript preview tray (concentric 16.dp inside 32.dp hero with 16.dp padding)
            val preview = uiState.livePreview.ifBlank { uiState.lastDeliveredText }
            AnimatedVisibility(visible = preview.isNotBlank() || !uiState.statusMessage.isNullOrBlank()) {
                val trayAction = onOpenLatestReader ?: onCopyLatest
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .flowBackdropGlass(
                            backdrop = heroBackdrop,
                            dark = palette.dark,
                            solid = reduceTransparency,
                            shape = RoundedCornerShape(16.dp),
                            tier = FlowGlassTier.Inline,
                            tint = if (reduceTransparency) {
                                palette.surfaceElevated
                            } else {
                                if (palette.dark) Color(0xFF1C1D24).copy(alpha = 0.56f) else Color.White.copy(alpha = 0.68f)
                            },
                        )
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(enabled = preview.isNotBlank(), onClick = trayAction)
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
                                else if (onOpenLatestReader != null) "Tap to read full"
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

            // Liquid Glass segmented capsule: Cloud / Local / Race
            val capsuleSelected = if (palette.dark) Color(0xFF3A3A3C).copy(alpha = if (reduceTransparency) 1f else 0.88f)
            else Color.White.copy(alpha = if (reduceTransparency) 1f else 0.92f)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .flowBackdropGlass(
                        backdrop = heroBackdrop,
                        dark = palette.dark,
                        solid = reduceTransparency,
                        shape = RoundedCornerShape(50),
                        tier = FlowGlassTier.Inline,
                        tint = if (reduceTransparency) {
                            if (palette.dark) Color(0xFF1C1C1E) else palette.surfaceElevated
                        } else {
                            if (palette.dark) Color(0xFF16171C).copy(alpha = 0.48f) else Color.White.copy(alpha = 0.46f)
                        },
                    )
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ExecutionMode.entries.forEach { option ->
                    val on = mode == option
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(if (on) capsuleSelected else Color.Transparent)
                            .then(
                                if (on) Modifier.border(
                                    0.6.dp,
                                    Color.White.copy(alpha = if (palette.dark) 0.24f else 0.85f),
                                    RoundedCornerShape(50),
                                ) else Modifier
                            )
                            .clickable { onSelectMode(option) }
                            .padding(vertical = 8.dp),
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
private fun FlowGroupedRow(
    icon: ImageVector,
    iconBg: Color,
    title: String,
    summary: String,
    palette: FlowPalette,
    badge: String? = null,
    badgeColor: Color = palette.accent,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                color = palette.ink,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = summary,
                color = palette.secondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (badge != null) {
            MiniBadge(badge, badgeColor, badgeColor.copy(alpha = 0.14f))
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.secondary.copy(alpha = 0.65f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun FlowRowDivider(palette: FlowPalette) {
    HorizontalDivider(
        modifier = Modifier.padding(start = 58.dp),
        thickness = 0.5.dp,
        color = palette.line.copy(alpha = 0.6f),
    )
}

@Composable
private fun FlowSessionCard(
    session: DictationSession,
    isPlaying: Boolean,
    isBusy: Boolean,
    palette: FlowPalette,
    onPlayToggle: () -> Unit,
    onOpenReader: () -> Unit,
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
    val wordCount = remember(session.bestText) { FlowInsightsCalculator.countWords(session.bestText) }
    var isTruncated by remember(session.id, session.bestText) { mutableStateOf(false) }

    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .border(0.6.dp, palette.line.copy(alpha = 0.55f), RoundedCornerShape(28.dp))
            .clickable(enabled = session.bestText.isNotBlank(), onClick = onOpenReader),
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

            if (session.bestText.isNotBlank()) {
                Text(
                    text = session.bestText,
                    color = palette.ink,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { isTruncated = it.hasVisualOverflow },
                )
                if (isTruncated || wordCount > 35) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(palette.accentSoft)
                            .clickable(role = Role.Button, onClick = onOpenReader)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Read full · $wordCount words ›",
                            color = palette.accent,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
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
                    SmallActionChip("Re-clean", null, palette, onRePolish)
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

/**
 * Zero-deprecation horizontal swipe-to-delete wrapper that yields cleanly to vertical scroll,
 * reveals a rounded red Delete pill on left drag, springs back if released early, and calls
 * [onDelete] once dragged past 38% of card width.
 */
@Composable
private fun SwipeToDeleteCard(
    palette: FlowPalette,
    onDelete: () -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    var cardWidthPx by remember { mutableIntStateOf(1) }

    val draggableState = rememberDraggableState { delta ->
        scope.launch {
            val next = (offsetX.value + delta).coerceIn(-cardWidthPx.toFloat() * 0.7f, 0f)
            offsetX.snapTo(next)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { cardWidthPx = it.width.coerceAtLeast(1) },
    ) {
        if (offsetX.value < -8f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(28.dp))
                    .background(palette.dangerRed.copy(alpha = ((-offsetX.value / (cardWidthPx * 0.35f)).coerceIn(0.25f, 1f))))
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = Color.White, modifier = Modifier.size(20.dp))
                    Text("Delete", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .draggable(
                    state = draggableState,
                    orientation = Orientation.Horizontal,
                    onDragStopped = {
                        val threshold = cardWidthPx * 0.38f
                        if (offsetX.value <= -threshold) {
                            offsetX.animateTo(-cardWidthPx.toFloat(), animationSpec = spring(dampingRatio = 0.9f, stiffness = 420f))
                            onDelete()
                        } else {
                            offsetX.animateTo(0f, animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f))
                        }
                    },
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun SmallActionChip(
    label: String,
    icon: ImageVector?,
    palette: FlowPalette,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(palette.surfaceElevated)
            .border(0.8.dp, palette.line.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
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
