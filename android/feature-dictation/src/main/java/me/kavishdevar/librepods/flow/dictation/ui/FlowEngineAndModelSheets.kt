package me.kavishdevar.librepods.flow.dictation.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.local.LocalRuntimeRegistry
import me.kavishdevar.librepods.flow.asr.local.ModelInstallStatus
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity
import kotlin.math.roundToInt

/**
 * Engines, Dual-Engine Racing, Audio Capture Source, Persona, and Custom Vocabulary (up to 1,000 terms) sheet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FlowEngineSettingsSheet(
    settingsStore: FlowSettingsStore,
    palette: FlowPalette,
    onDismiss: () -> Unit,
) {
    val settings by settingsStore.state.collectAsState()
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    var vocabInput by remember { mutableStateOf("") }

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
            SheetHeader("Engines, Audio & Vocabulary", "Tune speech pickup, racing, and domain spelling", palette, onDismiss)

            // Execution mode + Dual-Engine Racing
            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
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
                        Text("Dual-engine arbitration (never emits twice)", style = MaterialTheme.typography.labelLarge, color = palette.accent)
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
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Cloud SMART grace window: ${settings.graceWindowMs} ms",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.ink,
                                )
                                Slider(
                                    value = settings.graceWindowMs.toFloat(),
                                    onValueChange = { v ->
                                        settingsStore.update { it.copy(graceWindowMs = (v / 50f).roundToInt() * 50L) }
                                    },
                                    valueRange = FlowSettings.MIN_GRACE_WINDOW_MS.toFloat()..FlowSettings.MAX_GRACE_WINDOW_MS.toFloat(),
                                )
                            }
                        }
                    }
                }
            }

            // Audio Capture Source (Section 5: avoids HFP/SCO trap!)
            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Microphone source", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    AudioSourceKind.entries.forEach { src ->
                        SelectableOptionRow(
                            title = src.label,
                            subtitle = src.summary,
                            selected = settings.audioSource == src,
                            palette = palette,
                            onClick = { settingsStore.update { it.copy(audioSource = src) } },
                        )
                    }
                    HorizontalDivider(color = palette.line)
                    ToggleRow(
                        title = "Whisper soft-gain boost",
                        subtitle = "Gently lifts quiet whispers without harsh noise gating",
                        checked = settings.whisperBoostEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(whisperBoostEnabled = v) } },
                    )
                    ToggleRow(
                        title = "Unprocessed mic input",
                        subtitle = "Uses AudioSource.UNPROCESSED instead of VOICE_RECOGNITION",
                        checked = settings.useUnprocessedAudio,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(useUnprocessedAudio = v) } },
                    )
                }
            }

            // AI Sharpening & Delivery
            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Sharpening & Delivery", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DictationPersona.entries.forEach { p ->
                            FilterPill(
                                text = p.shortLabel,
                                selected = settings.defaultPersona == p,
                                palette = palette,
                                onClick = { settingsStore.update { it.copy(defaultPersona = p) } },
                            )
                        }
                    }
                    ToggleRow(
                        title = "Gemini SMART transcription",
                        subtitle = "Cleans ums, false starts, and self-corrections live as you talk",
                        checked = settings.smartModeEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(smartModeEnabled = v) } },
                    )
                    ToggleRow(
                        title = "Context-aware AI polish",
                        subtitle = "Formats Claude prompts, chat messages, and email prose to fit the active app",
                        checked = settings.postPolishEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(postPolishEnabled = v) } },
                    )
                    ToggleRow(
                        title = "Auto-paste at cursor",
                        subtitle = "Inserts cleanly via ACTION_PASTE; switches to Paste/Copy pill when reading an Artifact",
                        checked = settings.autoPasteEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(autoPasteEnabled = v) } },
                    )
                    ToggleRow(
                        title = "Keep transcript on clipboard",
                        subtitle = "Leaves the final text on clipboard after pasting as an extra safety net",
                        checked = settings.keepOnClipboardAfterPaste,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(keepOnClipboardAfterPaste = v) } },
                    )
                    ToggleRow(
                        title = "Floating cross-app pill",
                        subtitle = "Shows live whisper bars, timer, and Artifact Paste/Copy pill over other apps",
                        checked = settings.floatingPillEnabled,
                        palette = palette,
                        onCheckedChange = { v -> settingsStore.update { it.copy(floatingPillEnabled = v) } },
                    )
                }
            }

            // Custom Vocabulary (up to 1,000 terms for Gemini Live 1 & Batch 1).
            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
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
                        TextButton(onClick = {
                            settingsStore.update { it.copy(customVocabulary = FlowSettings.DEFAULT_VOCABULARY) }
                        }) {
                            Text("Reset starter")
                        }
                    }
                    Text(
                        "Bias names, code terms, and jargon so Gemini spells them accurately every time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = vocabInput,
                            onValueChange = { vocabInput = it },
                            label = { Text("Add terms (comma-separated)") },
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
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        settings.customVocabulary.take(40).forEach { term ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.surfaceElevated)
                                    .clickable {
                                        settingsStore.update { it.copy(customVocabulary = it.customVocabulary - term) }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(term, fontSize = 12.sp, color = palette.ink)
                                Icon(Icons.Filled.Close, contentDescription = "Remove $term", tint = palette.secondary, modifier = Modifier.size(12.dp))
                            }
                        }
                    }
                    if (settings.customVocabulary.size > 40) {
                        Text(
                            "+ ${settings.customVocabulary.size - 40} more terms sent on every session",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * On-demand Local Model Manager & isolated `:asr` RAM/thread settings sheet tailored for Galaxy S26 FE (8 GB RAM).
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
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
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
            SheetHeader("Local Offline Models", "Runs isolated in :asr so 8 GB RAM stays free for Claude", palette, onDismiss)

            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Hardware & :asr runtime", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        MiniBadge(
                            text = if (runtime.isAvailable) "Native Ready" else "Weights Ready · Runtime Next",
                            textColor = if (runtime.isAvailable) palette.privacyGreen else palette.warningAmber,
                            bgColor = (if (runtime.isAvailable) palette.privacyGreen else palette.warningAmber).copy(alpha = 0.16f),
                        )
                    }
                    Text(
                        "Exynos 2500 ARM64 CPU · ${"%.1f".format(freeStorageGb)} GB free · $usedMb MB models stored",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    if (!runtime.isAvailable) {
                        Text(
                            "Model weights download cleanly into app storage now, while the optional native sherpa-onnx / ggml ARM64 engine plugs into LocalAsrRuntime in the next step without changing Flow.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondary,
                        )
                    }
                    OutlinedButton(
                        onClick = { localAsrClient.unloadAndUnbind() },
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Unload :asr process now")
                    }
                }
            }

            // Model cards (Cohere Nano 450M + NVIDIA Parakeet TDT 0.6B).
            LocalModelKind.entries.forEach { kind ->
                val state = models[kind]
                val isSelected = settings.activeLocalModel == kind
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.border(
                        width = 1.dp,
                        color = if (isSelected) palette.accent else palette.line,
                        shape = RoundedCornerShape(20.dp),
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
                                    "~${kind.approxSizeMb} MB disk · ~${kind.approxRamMb} MB peak :asr RAM · ${kind.maxChunkSeconds}s VAD window",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.secondary,
                                )
                            }
                            if (isSelected) {
                                MiniBadge("Selected", palette.accent, palette.accentSoft)
                            }
                        }
                        Text(kind.architectureNote, style = MaterialTheme.typography.bodySmall, color = palette.secondary)

                        when (state?.status ?: ModelInstallStatus.NOT_INSTALLED) {
                            ModelInstallStatus.NOT_INSTALLED, ModelInstallStatus.ERROR -> {
                                val errText = state?.error
                                if (!errText.isNullOrBlank()) {
                                    Text(errText, style = MaterialTheme.typography.bodySmall, color = palette.dangerRed)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { modelManager.download(kind) },
                                        shape = RoundedCornerShape(14.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = palette.accent,
                                            contentColor = if (palette.dark) Color(0xFF0A0C10) else Color.White,
                                        ),
                                    ) {
                                        Text("Download (~${kind.approxSizeMb} MB)")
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
                                        "Downloading ${((state?.progress ?: 0f) * 100f).roundToInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.secondary,
                                    )
                                    TextButton(onClick = { modelManager.cancelDownload(kind) }) { Text("Cancel") }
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
                                                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                                            ) {
                                                Text("Use model")
                                            }
                                        } else {
                                            MiniBadge("Installed & active", palette.privacyGreen, palette.privacyGreen.copy(alpha = 0.16f))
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

            // Thread cap & idle RAM unload tuned for Exynos 2500.
            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("CPU threads (Exynos 2500 cap)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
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
 * Plain-language Triggers & Galaxy S26 FE / AirPods Pro 3 launch shortcuts guide sheet.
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHeader("Instant Triggers", "Launch Flow from anywhere without changing keyboards", palette, onDismiss)

            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow(
                        title = "AirPods Pro 3 stem hold starts Flow",
                        subtitle = "Turns a press-and-hold (set to Assistant or Flow) into a hands-free Flow toggle",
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
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    ) {
                        Text("Test WIU Floating Trigger Now", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Galaxy S26 FE · One UI 9 shortcuts", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    TriggerStep("1. Quick Settings Tile", "Swipe down twice -> tap Edit -> drag the Flow tile into your Quick Panel for 1-tap start/stop.", palette)
                    HorizontalDivider(color = palette.line)
                    TriggerStep("2. Good Lock -> One Hand Operation+", "Pick a diagonal screen-edge swipe -> choose Shortcut / App -> Flow Dictation. Starts & stops without leaving Claude.", palette)
                    HorizontalDivider(color = palette.line)
                    TriggerStep("3. Side Button Double-Press", "One UI Settings -> Advanced features -> Side button -> Double press -> Open app -> Flow Dictation.", palette)
                    HorizontalDivider(color = palette.line)
                    TriggerStep("4. Good Lock -> RegiStar", "Map Back-Tap (double or triple tap) to launch Flow Dictation from any screen.", palette)
                    HorizontalDivider(color = palette.line)
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", context.packageName, null)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Open pro Battery settings (set Unrestricted)")
                    }
                }
            }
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
private fun SheetHeader(title: String, subtitle: String, palette: FlowPalette, onDismiss: () -> Unit) {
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
            .border(
                width = 1.dp,
                color = if (selected) palette.accent else palette.line,
                shape = RoundedCornerShape(14.dp),
            )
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
