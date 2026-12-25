package me.kavishdevar.librepods.flow.dictation.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.local.LocalRuntimeRegistry
import me.kavishdevar.librepods.flow.asr.local.ModelInstallStatus
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import me.kavishdevar.librepods.flow.asr.model.PolishBrainChoice
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import me.kavishdevar.librepods.flow.asr.model.SpeechProviderChoice
import me.kavishdevar.librepods.flow.asr.model.VocabularyPacks
import me.kavishdevar.librepods.flow.asr.model.VolumeShortcutMode
import me.kavishdevar.librepods.flow.asr.model.WritingStyle
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity

/**
 * Engines, 1-Tap Quick Recipes, 2-Second Chunked Queue, Small LLM Polish Brain,
 * Audio Source, and Searchable Custom Vocabulary Packs (up to 1,000 terms) sheet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FlowEngineSettingsSheet(
    settingsStore: FlowSettingsStore,
    palette: FlowPalette,
    onDismiss: () -> Unit,
) {
    val settings by settingsStore.state.collectAsState()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    var showAdvanced by remember { mutableStateOf(false) }
    var vocabInput by remember { mutableStateOf("") }
    var vocabSearch by remember { mutableStateOf("") }

    val filteredVocab = remember(settings.customVocabulary, vocabSearch) {
        val q = vocabSearch.trim()
        if (q.isEmpty()) settings.customVocabulary
        else settings.customVocabulary.filter { it.contains(q, ignoreCase = true) }
    }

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
            SheetHeader("Models, Speed & Vocabulary", "Pick simple recipes or tune every layer", palette, onDismiss)

            // The one choice that changes what gets typed, first and in plain words.
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("How your words come out", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    WritingStyle.entries.forEach { style ->
                        SelectableOptionRow(
                            title = style.label,
                            subtitle = style.summary,
                            selected = settings.writingStyle == style,
                            palette = palette,
                            onClick = { settingsStore.update { it.copy(writingStyle = style) } },
                        )
                    }
                    ToggleRow("Best accuracy", "When you stop, the whole recording is transcribed again in one piece and that text is used", settings.finalAccuracyPassEnabled, palette) { v ->
                        settingsStore.update { it.copy(finalAccuracyPassEnabled = v) }
                    }
                    ToggleRow("Pause music while you talk", "Stops music and videos being picked up by the microphone", settings.pauseMediaWhileDictating, palette) { v ->
                        settingsStore.update { it.copy(pauseMediaWhileDictating = v) }
                    }
                }
            }

            // 1-Tap Quick Setup Recipes
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Quick recipes", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterPill(
                            text = "Smart Auto",
                            selected = settings.executionMode == ExecutionMode.CLOUD_PRIMARY && settings.speechProvider == SpeechProviderChoice.AUTO,
                            palette = palette,
                        ) {
                            settingsStore.update {
                                it.copy(
                                    executionMode = ExecutionMode.CLOUD_PRIMARY,
                                    speechProvider = SpeechProviderChoice.AUTO,
                                    polishBrain = PolishBrainChoice.AUTO,
                                    chunkedQueueEnabled = true,
                                    chunkCadenceMs = 2_000,
                                )
                            }
                        }
                        FilterPill(
                            text = "Cohere 2B + Live",
                            selected = settings.speechProvider == SpeechProviderChoice.COHERE_POWER,
                            palette = palette,
                        ) {
                            settingsStore.update {
                                it.copy(
                                    executionMode = ExecutionMode.CLOUD_PRIMARY,
                                    speechProvider = SpeechProviderChoice.COHERE_POWER,
                                    polishBrain = PolishBrainChoice.AUTO,
                                    finalAccuracyPassEnabled = true,
                                    cohereQuotaSaverSinglePass = true,
                                    speechLanguage = "en",
                                )
                            }
                        }
                        FilterPill(
                            text = "Google AI Studio",
                            selected = settings.executionMode == ExecutionMode.CLOUD_PRIMARY && settings.speechProvider == SpeechProviderChoice.GEMINI_LIVE,
                            palette = palette,
                        ) {
                            settingsStore.update {
                                it.copy(
                                    executionMode = ExecutionMode.CLOUD_PRIMARY,
                                    speechProvider = SpeechProviderChoice.GEMINI_LIVE,
                                    polishBrain = PolishBrainChoice.AUTO,
                                    finalAccuracyPassEnabled = true,
                                    speechLanguage = "en",
                                )
                            }
                        }
                        FilterPill(
                            text = "Cohere Light",
                            selected = settings.speechProvider == SpeechProviderChoice.COHERE_LIGHT,
                            palette = palette,
                        ) {
                            settingsStore.update {
                                it.copy(
                                    executionMode = ExecutionMode.CLOUD_PRIMARY,
                                    speechProvider = SpeechProviderChoice.COHERE_LIGHT,
                                    polishBrain = PolishBrainChoice.AUTO,
                                    finalAccuracyPassEnabled = true,
                                    cohereQuotaSaverSinglePass = true,
                                    speechLanguage = "en",
                                )
                            }
                        }
                        FilterPill(
                            text = "100% Offline Nano",
                            selected = settings.executionMode == ExecutionMode.LOCAL_ONLY,
                            palette = palette,
                        ) {
                            settingsStore.update {
                                it.copy(
                                    executionMode = ExecutionMode.LOCAL_ONLY,
                                    speechProvider = SpeechProviderChoice.LOCAL_COHERE_NANO,
                                    activeLocalModel = LocalModelKind.COHERE_TRANSCRIBE_NANO,
                                    polishBrain = PolishBrainChoice.LOCAL_CLEAN,
                                    finalAccuracyPassEnabled = true,
                                    speechLanguage = "en",
                                )
                            }
                        }
                        FilterPill(
                            text = "Dual Race",
                            selected = settings.executionMode == ExecutionMode.DUAL_RACE,
                            palette = palette,
                        ) {
                            settingsStore.update {
                                it.copy(executionMode = ExecutionMode.DUAL_RACE, racingStrategy = RacingStrategy.GRACE_WINDOW)
                            }
                        }
                    }
                }
            }

            // Primary speech engine selector
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Speech engine", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    SpeechProviderChoice.entries.forEach { choice ->
                        SelectableOptionRow(
                            title = choice.label,
                            subtitle = choice.summary,
                            selected = settings.speechProvider == choice,
                            palette = palette,
                            onClick = { settingsStore.update { it.copy(speechProvider = choice) } },
                        )
                    }
                }
            }

            TextButton(onClick = { showAdvanced = !showAdvanced }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    if (showAdvanced) "Hide advanced options" else "Advanced options",
                    color = palette.accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (showAdvanced) {
                // Rolling 2-second chunked queue + language
                Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Speed & chunk queue", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        ToggleRow(
                            title = "Rolling chunk pre-transcription",
                            subtitle = "Splits live speech into quick overlapping chunks so text is queued and ready while you're still talking.",
                            checked = settings.chunkedQueueEnabled,
                            palette = palette,
                            onCheckedChange = { v -> settingsStore.update { it.copy(chunkedQueueEnabled = v) } },
                        )
                        if (settings.chunkedQueueEnabled) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterPill("2 s (Fastest)", settings.chunkCadenceMs <= 2_000, palette) {
                                    settingsStore.update { it.copy(chunkCadenceMs = 2_000) }
                                }
                                FilterPill("3 s (Balanced)", settings.chunkCadenceMs in 2_001..3_000, palette) {
                                    settingsStore.update { it.copy(chunkCadenceMs = 3_000) }
                                }
                                FilterPill("4 s (Context)", settings.chunkCadenceMs > 3_000, palette) {
                                    settingsStore.update { it.copy(chunkCadenceMs = 4_000) }
                                }
                            }
                        }
                        HorizontalDivider(color = palette.line)
                        Text("Speech language", style = MaterialTheme.typography.labelLarge, color = palette.ink)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterPill("English (Recommended)", settings.speechLanguage == "en", palette) {
                                settingsStore.update { it.copy(speechLanguage = "en") }
                            }
                            FilterPill("Auto detect", settings.speechLanguage == "auto", palette) {
                                settingsStore.update { it.copy(speechLanguage = "auto") }
                            }
                        }
                        Text(
                            "Setting English explicitly avoids Cohere's accuracy drop on short (<4 s) clips.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondary,
                        )
                        HorizontalDivider(color = palette.line)
                        ToggleRow(
                            title = "Cohere Trial Quota-Saver (1 call/dictation)",
                            subtitle = "Protects Cohere's 1,000/month free trial limit by sending one clean recording on stop instead of slicing every 2-3 seconds.",
                            checked = settings.cohereQuotaSaverSinglePass,
                            palette = palette,
                            onCheckedChange = { v -> settingsStore.update { it.copy(cohereQuotaSaverSinglePass = v) } },
                        )
                    }
                }

                // Speech cleanup selector (default: offline Local Clean, never rewrites or reorders)
                Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Punctuation and tidy-up", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        Text(
                            "Who does the finishing touches. None of these may change your words, except the Email and Notes styles, which you pick on purpose.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondary,
                        )
                        val orderedBrains = remember {
                            listOf(PolishBrainChoice.LOCAL_CLEAN, PolishBrainChoice.OFF) +
                                PolishBrainChoice.entries.filter { it != PolishBrainChoice.LOCAL_CLEAN && it != PolishBrainChoice.OFF }
                        }
                        orderedBrains.forEach { brain ->
                            SelectableOptionRow(
                                title = brain.label,
                                subtitle = brain.summary,
                                selected = settings.polishBrain == brain,
                                palette = palette,
                                onClick = {
                                    settingsStore.update { it.copy(polishBrain = brain) }
                                },
                            )
                        }
                    }
                }

                // Execution mode + Dual-Engine Racing
                Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Execution profile", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        ExecutionMode.entries.forEach { mode ->
                            SelectableOptionRow(
                                title = mode.label,
                                subtitle = mode.summary,
                                selected = settings.executionMode == mode,
                                palette = palette,
                                onClick = { settingsStore.update { it.copy(executionMode = mode) } },
                            )
                        }
                        if (settings.executionMode == ExecutionMode.DUAL_RACE) {
                            HorizontalDivider(color = palette.line)
                            RacingStrategy.entries.forEach { strategy ->
                                SelectableOptionRow(
                                    title = strategy.label,
                                    subtitle = strategy.summary,
                                    selected = settings.racingStrategy == strategy,
                                    palette = palette,
                                    onClick = { settingsStore.update { it.copy(racingStrategy = strategy) } },
                                )
                            }
                            if (settings.racingStrategy != RacingStrategy.FASTEST_VALID) {
                                Text("Cloud SMART grace window: ${settings.graceWindowMs} ms", style = MaterialTheme.typography.labelMedium, color = palette.ink)
                                Slider(
                                    value = settings.graceWindowMs.toFloat(),
                                    onValueChange = { v -> settingsStore.update { it.copy(graceWindowMs = (v / 50f).roundToInt() * 50L) } },
                                    valueRange = FlowSettings.MIN_GRACE_WINDOW_MS.toFloat()..FlowSettings.MAX_GRACE_WINDOW_MS.toFloat(),
                                )
                            }
                        }
                    }
                }
            }

            // Audio Capture Source & Delivery
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Microphone & delivery", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    AudioSourceKind.entries.forEach { src ->
                        SelectableOptionRow(
                            title = src.label,
                            subtitle = src.summary,
                            selected = settings.audioSource == src,
                            palette = palette,
                            onClick = { settingsStore.update { it.copy(audioSource = src) } },
                        )
                    }
                    Text(
                        "Recommended with AirPods Pro 3: Phone mic keeps stereo audio crisp with zero Bluetooth noise-gate cutoff. If AirPods native mic goes silent, Flow automatically switches to the phone mic mid-recording.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    HorizontalDivider(color = palette.line)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DictationPersona.entries.forEach { p ->
                            FilterPill(p.shortLabel, settings.defaultPersona == p, palette) {
                                settingsStore.update { it.copy(defaultPersona = p) }
                            }
                        }
                    }
                    ToggleRow("Gentle quiet-mic lift (optional)", "Off by default so cloud speech engines get raw undistorted audio", settings.whisperBoostEnabled, palette) { v ->
                        settingsStore.update { it.copy(whisperBoostEnabled = v) }
                    }
                    ToggleRow("Auto-paste at cursor", "Inserts directly into the focused text box without spamming your clipboard", settings.autoPasteEnabled, palette) { v ->
                        settingsStore.update { it.copy(autoPasteEnabled = v) }
                    }
                    ToggleRow("Also keep copy on clipboard", "Off by default — turn on only if you want a clipboard backup after direct insert", settings.keepOnClipboardAfterPaste, palette) { v ->
                        settingsStore.update { it.copy(keepOnClipboardAfterPaste = v) }
                    }
                }
            }

            // Full searchable Custom Vocabulary with 1-tap curated packs
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "Custom vocabulary (${settings.customVocabulary.size} / ${FlowSettings.MAX_CUSTOM_VOCABULARY})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.ink,
                        )
                        TextButton(onClick = { settingsStore.update { it.copy(customVocabulary = FlowSettings.DEFAULT_VOCABULARY) } }) {
                            Text("Load all")
                        }
                    }
                    Text(
                        "Tap a pack to merge terms. Only up to 100 proper nouns are sent to cloud speech engines; the full list fixes local casing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VocabularyPacks.ALL_PACKS.forEach { pack ->
                            FilterPill("+ ${pack.title} (${pack.terms.size})", selected = false, palette = palette) {
                                settingsStore.update { it.copy(customVocabulary = it.customVocabulary + pack.terms) }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextField(
                            shape = FlowFieldShape,
                            colors = flowFieldColors(),
                            value = vocabInput,
                            onValueChange = { vocabInput = it },
                            label = { Text("Add custom terms (comma-separated)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                val added = vocabInput.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                                if (added.isNotEmpty()) {
                                    settingsStore.update { it.copy(customVocabulary = it.customVocabulary + added) }
                                    vocabInput = ""
                                }
                            },
                            enabled = vocabInput.isNotBlank(),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = "Add vocabulary terms", tint = palette.accent)
                        }
                    }
                    TextField(
                        shape = FlowFieldShape,
                        colors = flowFieldColors(),
                        value = vocabSearch,
                        onValueChange = { vocabSearch = it },
                        label = { Text("Search ${settings.customVocabulary.size} terms...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        filteredVocab.forEach { term ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.surfaceElevated)
                                    .clickable { settingsStore.update { it.copy(customVocabulary = it.customVocabulary - term) } }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(term, fontSize = 12.sp, color = palette.ink)
                                Icon(Icons.Filled.Close, contentDescription = "Remove $term", tint = palette.secondary, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * On-demand Local Model Manager with verified Whisperian Cohere Transcribe 2.0 Nano ONNX bundle install,
 * SHA-256 verification, cross-host resume, honest ARM64 runtime status, and `:asr` RAM controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowModelManagerSheet(
    modelManager: LocalModelManager,
    localAsrClient: LocalAsrProcessClient,
    settingsStore: FlowSettingsStore,
    palette: FlowPalette,
    onDismiss: () -> Unit,
) {
    val models by modelManager.states.collectAsState()
    val settings by settingsStore.state.collectAsState()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val runtime = remember { LocalRuntimeRegistry.currentRuntime() }
    val freeStorageGb = remember(models) { (modelManager.availableStorageMb() / 1024f) }
    val usedMb = remember(models) { modelManager.totalUsedMb() }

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
            SheetHeader("On-Device Cohere Nano", "Runs 100% offline inside pro's isolated :asr process", palette, onDismiss)

            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Phone runtime", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        MiniBadge(
                            text = if (runtime.isAvailable) "ONNX ARM64 Ready" else "Phone Ready",
                            textColor = if (runtime.isAvailable) palette.privacyGreen else palette.accent,
                            bgColor = (if (runtime.isAvailable) palette.privacyGreen else palette.accent).copy(alpha = 0.16f),
                        )
                    }
                    Text(
                        "${runtime.runtimeName} · ${"%.1f".format(freeStorageGb)} GB free · $usedMb MB stored",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    Text(
                        "One-tap install fetches the verified Apache 2.0 Cohere Transcribe 2.0 Nano bundle (284 MB download, unpacked & SHA-256 verified to ~490 MB) — completely free and private forever.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    Text(
                        "Why Nano instead of 2B on the phone? Nano uses ~490 MB of storage and ~1.1 GB of memory, so it fits comfortably offline on an 8 GB phone. Full Cohere 2B is ~3.5 GB unpacked and needs ~4.5 GB of memory, which can cause Android to close other apps. For 2B accuracy, pick Cohere 2B + Live under Quick recipes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    OutlinedButton(onClick = { localAsrClient.unloadAndUnbind() }, shape = RoundedCornerShape(14.dp)) {
                        Text("Free :asr RAM now")
                    }
                }
            }

            // Recommended first: Cohere Transcribe 2.0 Nano
            LocalModelKind.entries.forEach { kind ->
                val state = models[kind]
                val isSelected = settings.activeLocalModel == kind
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.border(
                        width = 1.dp,
                        color = if (isSelected) palette.accent else palette.line,
                        shape = RoundedCornerShape(28.dp),
                    ),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(kind.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                                Text(
                                    "${kind.approxSizeMb} MB download · ~${kind.approxRamMb} MB :asr RAM · ${kind.maxChunkSeconds}s max pass",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.secondary,
                                )
                            }
                            if (kind == LocalModelKind.COHERE_TRANSCRIBE_NANO) {
                                MiniBadge("Recommended", palette.privacyGreen, palette.privacyGreen.copy(alpha = 0.16f))
                            }
                        }
                        Text(kind.architectureNote, style = MaterialTheme.typography.bodySmall, color = palette.secondary)

                        when (state?.status ?: ModelInstallStatus.NOT_INSTALLED) {
                            ModelInstallStatus.NOT_INSTALLED, ModelInstallStatus.ERROR -> {
                                state?.error?.takeIf { it.isNotBlank() }?.let { errText ->
                                    Text(errText, style = MaterialTheme.typography.bodySmall, color = palette.dangerRed)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { modelManager.download(kind) },
                                        shape = RoundedCornerShape(14.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color.White),
                                    ) {
                                        Text(
                                            if (state?.status == ModelInstallStatus.ERROR) "Retry Download"
                                            else "Install (${kind.approxSizeMb} MB)"
                                        )
                                    }
                                    if (!isSelected) {
                                        OutlinedButton(
                                            onClick = { settingsStore.update { it.copy(activeLocalModel = kind) } },
                                            shape = RoundedCornerShape(14.dp),
                                        ) {
                                            Text("Select")
                                        }
                                    }
                                }
                            }
                            ModelInstallStatus.DOWNLOADING -> {
                                LinearProgressIndicator(
                                    progress = { state?.progress ?: 0f },
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                                    color = palette.accent,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = state?.statusDetail ?: "Downloading ${((state?.progress ?: 0f) * 100f).roundToInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.secondary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { modelManager.cancelDownload(kind) }) { Text("Pause") }
                                }
                            }
                            ModelInstallStatus.INSTALLED -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (!isSelected) {
                                            Button(
                                                onClick = { settingsStore.update { it.copy(activeLocalModel = kind) } },
                                                shape = RoundedCornerShape(14.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color.White),
                                            ) {
                                                Text("Use model")
                                            }
                                        } else {
                                            MiniBadge(state?.statusDetail ?: "Installed & ready", palette.privacyGreen, palette.privacyGreen.copy(alpha = 0.16f))
                                        }
                                    }
                                    IconButton(onClick = { modelManager.delete(kind) }) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete ${kind.displayName}", tint = palette.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("CPU threads (Exynos 2500 / Tensor)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2, 3, 4, 6).forEach { count ->
                            FilterPill(
                                text = if (count == 4) "4 (Best)" else "$count",
                                selected = settings.localThreadCount == count,
                                palette = palette,
                                onClick = { settingsStore.update { it.copy(localThreadCount = count) } },
                            )
                        }
                    }
                    Text("Auto-unload :asr process after idle", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(30 to "30 s", 90 to "90 s", 180 to "3 min").forEach { (sec, label) ->
                            FilterPill(
                                text = label,
                                selected = settings.localIdleUnloadSeconds == sec,
                                palette = palette,
                                onClick = { settingsStore.update { it.copy(localIdleUnloadSeconds = sec) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Hardware Volume Key Shortcut selector, live 5-point Permissions Readiness checklist,
 * AirPods stem toggle, and Galaxy S26 FE / One UI 9 shortcut guide.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowTriggersSheet(
    settingsStore: FlowSettingsStore,
    palette: FlowPalette,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val settings by settingsStore.state.collectAsState()
    val accessConnected by FlowHostBridge.accessibilityConnected.collectAsState()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val overlayOk = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    val notifOk = runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(true)
    val batteryOk = runCatching {
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)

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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHeader("Shortcuts & Permissions", "Auto-appears above your keyboard when typing, with zero volume-key interference", palette, onDismiss)

            // Primary Wispr-style trigger: auto-appear on typing / keyboard open
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow(
                        title = "Auto-appear when typing (Recommended)",
                        subtitle = "Pops up right above the right side of your keyboard in messaging and text apps. Hold and drag to the bottom X to hide or snooze.",
                        checked = settings.showQuickBubbleOnTextFocus,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(showQuickBubbleOnTextFocus = v) } },
                    )
                    if (!accessConnected && settings.showQuickBubbleOnTextFocus) {
                        OutlinedButton(
                            onClick = { FlowHostBridge.openAccessibilitySettings?.invoke(context) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("Enable pro Accessibility for keyboard auto-appear")
                        }
                    }
                }
            }

            // Hardware Volume Key Shortcut Picker (off by default)
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Volume button shortcut (Optional)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        MiniBadge(
                            text = if (settings.volumeShortcutMode == VolumeShortcutMode.OFF) "Off" else if (accessConnected) "Active" else "Needs Access",
                            textColor = if (settings.volumeShortcutMode == VolumeShortcutMode.OFF) palette.secondary else if (accessConnected) palette.privacyGreen else palette.warningAmber,
                            bgColor = if (settings.volumeShortcutMode == VolumeShortcutMode.OFF) palette.surfaceElevated else (if (accessConnected) palette.privacyGreen else palette.warningAmber).copy(alpha = 0.16f),
                        )
                    }
                    Text(
                        "Left Off by default so your volume up and down buttons always work completely normally.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    VolumeShortcutMode.entries.forEach { mode ->
                        SelectableOptionRow(
                            title = mode.label,
                            subtitle = mode.summary,
                            selected = settings.volumeShortcutMode == mode,
                            palette = palette,
                            onClick = { settingsStore.update { it.copy(volumeShortcutMode = mode) } },
                        )
                    }
                    if (!accessConnected && settings.volumeShortcutMode != VolumeShortcutMode.OFF) {
                        OutlinedButton(
                            onClick = { FlowHostBridge.openAccessibilitySettings?.invoke(context) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("Enable pro Accessibility to activate volume shortcut")
                        }
                    }
                }
            }

            // Live 5-point permissions readiness checklist
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Permissions checklist", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    PermissionRow("Microphone", "Records your voice when you trigger Flow", micOk, palette) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    HorizontalDivider(color = palette.line)
                    PermissionRow("Accessibility", "Enables cursor auto-paste, volume shortcut & floating overlay", accessConnected, palette) {
                        FlowHostBridge.openAccessibilitySettings?.invoke(context)
                    }
                    HorizontalDivider(color = palette.line)
                    PermissionRow("Draw over other apps", "Backup window layer when Accessibility is off", overlayOk, palette) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    HorizontalDivider(color = palette.line)
                    PermissionRow("Notifications", "Shows live listening controls in the shade", notifOk, palette) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    HorizontalDivider(color = palette.line)
                    PermissionRow("Unrestricted battery", "Keeps Flow awake during long rambles", batteryOk, palette) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
            }

            // AirPods stem + test button
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow(
                        title = "AirPods Pro 3 stem hold starts Flow",
                        subtitle = "Turns a press-and-hold into a hands-free Flow toggle",
                        checked = settings.airPodsStemTriggersFlow,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(airPodsStemTriggersFlow = v) } },
                    )
                    Button(
                        onClick = {
                            onDismiss()
                            FlowTriggerActivity.launchToggle(context)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color.White),
                    ) {
                        Text("Test Floating Trigger Now", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Samsung One UI 9 shortcuts guide
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Galaxy S26 FE · One UI 9 shortcuts", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    TriggerStep("1. Quick Settings Tile", "Swipe down twice -> Edit -> drag the Flow tile into your Quick Panel.", palette)
                    HorizontalDivider(color = palette.line)
                    TriggerStep("2. Good Lock -> One Hand Operation+", "Map a diagonal edge swipe -> Flow Dictation.", palette)
                    HorizontalDivider(color = palette.line)
                    TriggerStep("3. Side Button Double-Press", "Settings -> Advanced features -> Side button -> Flow Dictation.", palette)
                    HorizontalDivider(color = palette.line)
                    TriggerStep("4. Good Lock -> RegiStar", "Map Back-Tap double/triple tap to Flow Dictation.", palette)
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    palette: FlowPalette,
    onFix: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (granted) palette.privacyGreen else palette.warningAmber)
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = palette.ink)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.secondary)
        }
        if (granted) {
            MiniBadge("Allowed", palette.privacyGreen, palette.privacyGreen.copy(alpha = 0.16f))
        } else {
            TextButton(onClick = onFix) { Text("Allow") }
        }
    }
}

@Composable
private fun TriggerStep(title: String, body: String, palette: FlowPalette) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = palette.ink)
        Text(body, style = MaterialTheme.typography.bodySmall, color = palette.secondary)
    }
}

@Composable
internal fun SheetHeader(title: String, subtitle: String, palette: FlowPalette, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.secondary)
        }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Filled.Close, contentDescription = "Close", tint = palette.secondary)
        }
    }
}

@Composable
private fun SelectableOptionRow(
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
        if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun ToggleRow(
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
        LocalFlowAppParts.current.switch(checked, onCheckedChange)
    }
}
