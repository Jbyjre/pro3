package me.kavishdevar.librepods.flow.dictation.controller

import android.content.Context
import android.graphics.Rect
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.flow.asr.arbiter.AndroidDevicePressureProbe
import me.kavishdevar.librepods.flow.asr.arbiter.DevicePressureProbe
import me.kavishdevar.librepods.flow.asr.arbiter.FinalAccuracySelector
import me.kavishdevar.librepods.flow.asr.arbiter.SingleEmissionArbiter
import me.kavishdevar.librepods.flow.asr.arbiter.TranscriptCandidate
import me.kavishdevar.librepods.flow.asr.arbiter.TranscriptSanityGuard
import me.kavishdevar.librepods.flow.asr.audio.AudioCaptureSource
import me.kavishdevar.librepods.flow.asr.audio.BuiltInMicCaptureSource
import me.kavishdevar.librepods.flow.asr.audio.ExternalPcmCaptureSource
import me.kavishdevar.librepods.flow.asr.audio.PcmFanOutBus
import me.kavishdevar.librepods.flow.asr.audio.WaveformSnapshot
import me.kavishdevar.librepods.flow.asr.controller.VolumeShortcutDetector
import me.kavishdevar.librepods.flow.asr.engine.ApiKeyHealthChecker
import me.kavishdevar.librepods.flow.asr.engine.ChunkedTranscriptionPipeline
import me.kavishdevar.librepods.flow.asr.engine.CloudCallResult
import me.kavishdevar.librepods.flow.asr.engine.CohereChatPolishClient
import me.kavishdevar.librepods.flow.asr.engine.CohereTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiBatchTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveConfig
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.KeyHealthResult
import me.kavishdevar.librepods.flow.asr.engine.LiveWordTicker
import me.kavishdevar.librepods.flow.asr.engine.LocalTranscriptCleaner
import me.kavishdevar.librepods.flow.asr.engine.PolishAndOpenAiClient
import me.kavishdevar.librepods.flow.asr.engine.OpenRouterTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.PolishFidelityGuard
import me.kavishdevar.librepods.flow.asr.engine.PunctuationGuard
import me.kavishdevar.librepods.flow.asr.local.EnergyVadChunker
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.local.LocalRuntimeRegistry
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.CohereSpeechModel
import me.kavishdevar.librepods.flow.asr.model.CohereTextModel
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import me.kavishdevar.librepods.flow.asr.model.PersonaResolver
import me.kavishdevar.librepods.flow.asr.model.PolishBrainChoice
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.asr.model.SpeechProviderChoice
import me.kavishdevar.librepods.flow.asr.model.VocabularyPacks
import me.kavishdevar.librepods.flow.asr.model.VolumeShortcutMode
import me.kavishdevar.librepods.flow.asr.model.WritingStyle
import me.kavishdevar.librepods.flow.asr.storage.AppendOnlyWavWriter
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.asr.storage.SqliteFlowSessionStore
import me.kavishdevar.librepods.flow.asr.storage.WavHeaderRepair
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.vault.FlowQuotaTracker
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.bridge.PasteOutcome
import me.kavishdevar.librepods.flow.dictation.overlay.FlowDismissDockController
import me.kavishdevar.librepods.flow.dictation.overlay.FlowOverlayController
import me.kavishdevar.librepods.flow.dictation.overlay.FlowQuickLaunchController
import me.kavishdevar.librepods.flow.dictation.service.FlowDictationService
import me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

enum class FlowPhase {
    IDLE,
    STARTING,
    LISTENING,
    POLISHING,
    INSERTED,
    READY_TO_PASTE,
    SAVED_OFFLINE,
    ERROR,
}

/** Explicit re-transcription target offered inside the Recovery & History dialog. */
enum class ReTranscribeTarget(val label: String, val subtitle: String) {
    COHERE_POWER("Cohere Transcribe 2 (Power · 2B)", "Highest accuracy, verbatim mode"),
    COHERE_LIGHT("Cohere Transcribe 2 Nano (Light)", "Fast lightweight API, verbatim mode"),
    OPENROUTER_COHERE("OpenRouter · Cohere Transcribe 2", "Pay-as-you-go fallback"),
    GEMINI_BATCH("Google Gemini Transcribe 1", "Up to 8 hr, verbatim mode, <=100 proper nouns"),
    LOCAL_NANO("On-Device Cohere Nano (Offline)", "100% private in :asr process"),
}

data class FlowUiState(
    val phase: FlowPhase = FlowPhase.IDLE,
    val activeSessionId: Long? = null,
    val elapsedMs: Long = 0L,
    val liveInterimText: String = "",
    val liveFinalizedText: String = "",
    val liveTickerWords: String = "",
    val liveTickerTemporarilyHidden: Boolean = false,
    val lastDeliveredText: String = "",
    val activeMode: ExecutionMode = ExecutionMode.CLOUD_PRIMARY,
    val effectiveModeNote: String? = null,
    val activePersona: DictationPersona = DictationPersona.CLAUDE_PROMPT,
    val targetPackage: String? = null,
    val targetAppName: String? = null,
    val focusedFieldBounds: Rect? = null,
    val privacyLockActive: Boolean = false,
    val activeKeyLabel: String? = null,
    val winningEngine: EngineTag? = null,
    val statusMessage: String? = null,
    val waveform: WaveformSnapshot = WaveformSnapshot(),
    val playingAudioSessionId: Long? = null,
    val busySessionId: Long? = null,
) {
    val isActiveRecording: Boolean
        get() = phase == FlowPhase.STARTING || phase == FlowPhase.LISTENING

    val isBusy: Boolean
        get() = isActiveRecording || phase == FlowPhase.POLISHING

    val livePreview: String
        get() = when {
            liveInterimText.isBlank() -> liveFinalizedText
            liveFinalizedText.isBlank() -> liveInterimText
            else -> "$liveFinalizedText $liveInterimText".trim()
        }
}

/**
 * Singleton hub owning Flow's durable stores, encrypted multi-key vault, local model manager,
 * volume-key shortcut detector, API health results, and runtime controller.
 */
class FlowEngineHub private constructor(private val appContext: Context) {
    val settingsStore = FlowSettingsStore(appContext)
    val sessionStore = SqliteFlowSessionStore(appContext)
    val keyVault = FlowKeyVault(appContext)
    val quotaTracker = FlowQuotaTracker(appContext)
    val dismissDock = FlowDismissDockController(appContext)
    val modelManager = LocalModelManager(appContext)
    val localAsrClient = LocalAsrProcessClient(appContext)
    val controller = FlowDictationController(
        context = appContext,
        settingsStore = settingsStore,
        sessionStore = sessionStore,
        keyVault = keyVault,
        modelManager = modelManager,
        localAsrClient = localAsrClient,
        pressureProbe = AndroidDevicePressureProbe(appContext),
        quotaTracker = quotaTracker,
    )

    private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _snoozeUntilMs = MutableStateFlow(0L)
    val snoozeUntilMs: StateFlow<Long> = _snoozeUntilMs.asStateFlow()
    private var snoozeExpireJob: Job? = null
    private val _dismissedUntilByPkg = MutableStateFlow<Map<String, Long>>(emptyMap())
    private var previewOverlay: FlowOverlayController? = null
    private val _isLivePreviewShowing = MutableStateFlow(false)
    val isLivePreviewShowing: StateFlow<Boolean> = _isLivePreviewShowing.asStateFlow()

    private val quickLaunchController = FlowQuickLaunchController(
        context = appContext,
        settingsStore = settingsStore,
        dismissDock = dismissDock,
        onDismissNow = { pkg -> dismissBubbleForCurrentFocus(pkg) },
        onSnooze = { snoozeBubble() },
    )
    private var quickHideJob: Job? = null
    private val _keyHealth = MutableStateFlow<Map<String, KeyHealthResult>>(emptyMap())
    val keyHealth: StateFlow<Map<String, KeyHealthResult>> = _keyHealth.asStateFlow()
    private val _testingKeys = MutableStateFlow(false)
    val testingKeys: StateFlow<Boolean> = _testingKeys.asStateFlow()

    val volumeShortcutDetector = VolumeShortcutDetector(
        modeProvider = { settingsStore.current.volumeShortcutMode },
        shouldIntercept = { !FlowHostBridge.isOverlaySuppressed() },
        onTrigger = { handleVolumeShortcutTriggered() },
        onShortTapVolumeAdjust = { direction ->
            runCatching {
                val am = appContext.getSystemService(AudioManager::class.java)
                val flag = if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                am?.adjustSuggestedStreamVolume(flag, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
            }
        },
    )

    init {
        FlowHostBridge.shouldInterceptHardwareKeys = {
            settingsStore.current.volumeShortcutMode != VolumeShortcutMode.OFF
        }
        FlowHostBridge.onHardwareKeyEvent = { event -> volumeShortcutDetector.onKeyEvent(event) }
        Thread({
            runCatching { sessionStore.recoverInterruptedSessions() }
            runCatching { sessionStore.refresh() }
            runCatching { modelManager.refresh() }
        }, "flow-startup-recovery").apply { isDaemon = true }.start()
        mainScope.launch {
            combine(
                FlowHostBridge.editableFocus,
                controller.uiState,
                settingsStore.state,
                _snoozeUntilMs,
                _dismissedUntilByPkg,
            ) { focus, ui, settings, snoozeUntil, dismissedMap ->
                QuickBubbleInput(focus, ui, settings, snoozeUntil, dismissedMap)
            }.collect { (focus, ui, settings, snoozeUntil, dismissedMap) ->
                val now = System.currentTimeMillis()
                if (ui.phase != FlowPhase.IDLE && previewOverlay?.isShowingPreview == true) {
                    dismissLiveOverlayPreview()
                }
                val isSnoozed = snoozeUntil > now
                val pkgKey = focus.packageName.orEmpty()
                val isDismissedForPkg = (dismissedMap[pkgKey] ?: 0L) > now
                val previewActive = _isLivePreviewShowing.value
                val shouldShow = settings.showQuickBubbleOnTextFocus &&
                    (focus.focused || focus.keyboardVisible) &&
                    ui.phase == FlowPhase.IDLE &&
                    !isSnoozed &&
                    !isDismissedForPkg &&
                    !FlowHostBridge.isOverlaySuppressed() &&
                    !previewActive
                if (shouldShow) {
                    quickHideJob?.cancel()
                    quickHideJob = null
                    quickLaunchController.showForField(focus.packageName, focus.bounds, focus.keyboardBounds)
                } else if (!settings.showQuickBubbleOnTextFocus ||
                    ui.phase != FlowPhase.IDLE ||
                    isSnoozed ||
                    isDismissedForPkg ||
                    FlowHostBridge.isOverlaySuppressed() ||
                    previewActive
                ) {
                    quickHideJob?.cancel()
                    quickHideJob = null
                    quickLaunchController.hide()
                } else if (quickHideJob == null) {
                    quickHideJob = mainScope.launch {
                        delay(180L)
                        quickLaunchController.hide()
                        quickHideJob = null
                    }
                }
            }
        }
    }

    private data class QuickBubbleInput(
        val focus: me.kavishdevar.librepods.flow.dictation.bridge.EditableFocusState,
        val ui: FlowUiState,
        val settings: FlowSettings,
        val snoozeUntilMs: Long,
        val dismissedByPkg: Map<String, Long>,
    )

    /** Snoozes the auto-appearing quick popup globally; manual shortcuts still work immediately. */
    fun snoozeBubble(minutes: Int = settingsStore.current.bubbleSnoozeMinutes) {
        val mins = minutes.coerceIn(1, 120)
        val durationMs = mins * 60_000L
        val until = System.currentTimeMillis() + durationMs
        _snoozeUntilMs.value = until
        snoozeExpireJob?.cancel()
        snoozeExpireJob = mainScope.launch {
            delay(durationMs)
            if (_snoozeUntilMs.value == until) {
                _snoozeUntilMs.value = 0L
            }
        }
        quickLaunchController.hide()
    }

    fun clearSnooze() {
        snoozeExpireJob?.cancel()
        snoozeExpireJob = null
        _snoozeUntilMs.value = 0L
        _dismissedUntilByPkg.value = emptyMap()
    }

    /** Temporarily hides the quick bubble for the current app for 2 minutes. */
    fun dismissBubbleForCurrentFocus(packageName: String?) {
        val key = packageName.orEmpty()
        val until = System.currentTimeMillis() + 120_000L
        _dismissedUntilByPkg.update { it + (key to until) }
        mainScope.launch {
            delay(120_000L)
            _dismissedUntilByPkg.update { current ->
                if (current[key] == until) current - key else current
            }
        }
    }

    /** Spawns or hides a real draggable live preview popup over the current screen. */
    fun toggleLiveOverlayPreview() {
        mainScope.launch {
            if (previewOverlay?.isShowingPreview == true) {
                dismissLiveOverlayPreview()
                return@launch
            }
            val overlay = FlowOverlayController(
                context = appContext,
                controller = controller,
                settingsStore = settingsStore,
                dismissDock = dismissDock,
                onSnoozeRequested = { snoozeBubble() },
                onDismissed = { _isLivePreviewShowing.value = false },
            )
            previewOverlay = overlay
            val shown = overlay.showPreview()
            _isLivePreviewShowing.value = shown
            if (!shown) {
                previewOverlay = null
            } else {
                quickLaunchController.hide()
            }
        }
    }

    fun dismissLiveOverlayPreview() {
        previewOverlay?.dismissPreview()
        previewOverlay = null
        _isLivePreviewShowing.value = false
    }

    fun testKey(entry: ApiKeyEntry) {
        hubScope.launch {
            val result = ApiKeyHealthChecker.check(entry)
            if (result.ok) {
                keyVault.recordSuccess(entry.id)
            } else if (result.httpStatus > 0) {
                keyVault.recordFailure(entry.id, result.httpStatus, result.summary)
            }
            _keyHealth.update { it + (entry.id to result) }
        }
    }

    fun testAllKeys() {
        val entries = keyVault.current.keys.filter { it.enabled }
        if (entries.isEmpty()) return
        hubScope.launch {
            _testingKeys.value = true
            try {
                val results = entries.map { entry ->
                    async {
                        val res = ApiKeyHealthChecker.check(entry)
                        if (res.ok) keyVault.recordSuccess(entry.id)
                        else if (res.httpStatus > 0) keyVault.recordFailure(entry.id, res.httpStatus, res.summary)
                        entry.id to res
                    }
                }.awaitAll().toMap()
                _keyHealth.update { it + results }
            } finally {
                _testingKeys.value = false
            }
        }
    }

    private fun handleVolumeShortcutTriggered() {
        dismissLiveOverlayPreview()
        runCatching {
            val vm = appContext.getSystemService(VibratorManager::class.java)
            vm?.defaultVibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
        }
        if (controller.uiState.value.isActiveRecording) {
            FlowDictationService.stop(appContext)
        } else {
            FlowTriggerActivity.launchToggle(appContext)
        }
    }

    companion object {
        @Volatile private var instance: FlowEngineHub? = null

        fun get(context: Context): FlowEngineHub =
            instance ?: synchronized(this) {
                instance ?: FlowEngineHub(context.applicationContext).also { instance = it }
            }
    }
}

/**
 * Coordinates single-capture PCM fan-out, append-only zero-loss WAV recording,
 * Gemini Live (with multi-key handshake failover across all 6 Google keys),
 * 2-second rolling chunked pre-transcription (Cohere Power/Light, OpenRouter, Local Nano),
 * Single-Emission Dual-Engine Racing, fast LLM polish cascades, and cursor-safe delivery.
 */
class FlowDictationController(
    private val context: Context,
    private val settingsStore: FlowSettingsStore,
    private val sessionStore: SqliteFlowSessionStore,
    private val keyVault: FlowKeyVault,
    private val modelManager: LocalModelManager,
    private val localAsrClient: LocalAsrProcessClient,
    private val pressureProbe: DevicePressureProbe,
    private val geminiBatchClient: GeminiBatchTranscribeClient = GeminiBatchTranscribeClient(),
    private val cohereClient: CohereTranscribeClient = CohereTranscribeClient(),
    private val cohereChatClient: CohereChatPolishClient = CohereChatPolishClient(),
    private val openRouterClient: OpenRouterTranscribeClient = OpenRouterTranscribeClient(),
    private val polishClient: PolishAndOpenAiClient = PolishAndOpenAiClient(),
    private val punctuationClient: PolishAndOpenAiClient = PolishAndOpenAiClient(
        connectTimeoutMs = 5_000,
        readTimeoutMs = 10_000,
    ),
    private val quotaTracker: FlowQuotaTracker? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transitionLock = Any()
    private val recordingActive = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(FlowUiState())
    val uiState: StateFlow<FlowUiState> = _uiState.asStateFlow()

    private var activeCapture: AudioCaptureSource? = null
    private var activeBus: PcmFanOutBus? = null
    private var activeWavWriter: AppendOnlyWavWriter? = null
    private var activeSession: DictationSession? = null
    private var activeGeminiLive: GeminiLiveTranscribeClient? = null
    private var activeChunkedCloudPipeline: ChunkedTranscriptionPipeline? = null
    private var activeChunkedCloudEngine: EngineTag? = null
    private var activeChunkedLocalPipeline: ChunkedTranscriptionPipeline? = null
    private var activeArbiter: SingleEmissionArbiter? = null
    private var activeCloudKey: ApiKeyEntry? = null
    private var activeAudioFile: File? = null
    private var usedChunkedStream = false
    private var startedElapsedRealtime: Long = 0L

    private var timerJob: Job? = null
    private var waveformJob: Job? = null
    private var micWatchdogJob: Job? = null
    private var diskJob: Job? = null
    private var cloudJob: Job? = null
    private var cloudUpdatesJob: Job? = null
    private var localJob: Job? = null
    private var autoResetJob: Job? = null
    private var localChunksAccumulated = mutableListOf<String>()

    private var activeProvider: SpeechProviderChoice = SpeechProviderChoice.AUTO
    private var mediaPlayer: MediaPlayer? = null
    private val audioFocus = DictationAudioFocus(context)

    fun startRecording(): Boolean {
        if (!recordingActive.compareAndSet(false, true)) return true
        autoResetJob?.cancel()
        stopAudioPlayback()

        val settings = settingsStore.current
        val targetPkg = FlowHostBridge.targetPackage.value
        val targetApp = FlowHostBridge.targetAppName.value
        val focusedBounds = runCatching { FlowHostBridge.focusedInputBounds?.invoke() }.getOrNull()
        val resolvedPersona = PersonaResolver.resolve(targetPkg, settings.defaultPersona, settings.personaOverrides)

        var effectiveMode = settings.executionMode
        var modeNote: String? = null
        if (effectiveMode == ExecutionMode.DUAL_RACE &&
            settings.racingStrategy == RacingStrategy.ADAPTIVE_HYBRID &&
            pressureProbe.isUnderPressure()
        ) {
            effectiveMode = ExecutionMode.CLOUD_PRIMARY
            modeNote = "Adaptive downgraded Race -> Cloud (thermal/RAM headroom)"
        }

        val audioFile = sessionStore.newAudioFile()
        val session = try {
            sessionStore.createRecordingSession(
                audioFile = audioFile,
                targetPackage = targetPkg,
                targetAppName = targetApp,
                persona = resolvedPersona,
                executionMode = effectiveMode,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Failed creating durable session row", t)
            recordingActive.set(false)
            _uiState.update { it.copy(phase = FlowPhase.ERROR, statusMessage = "Could not create recording file.") }
            return false
        }

        val wavWriter = try {
            AppendOnlyWavWriter(audioFile)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed opening append-only WAV writer", t)
            recordingActive.set(false)
            _uiState.update { it.copy(phase = FlowPhase.ERROR, statusMessage = "Could not open disk audio writer.") }
            return false
        }

        val bus = PcmFanOutBus(whisperBoostEnabled = settings.whisperBoostEnabled)
        val capture = buildCaptureSource(settings)

        // Start disk writer BEFORE microphone so zero milliseconds of audio are ever lost.
        val diskChannel = bus.subscribe(capacity = 512, dropOldest = false)
        diskJob = scope.launch {
            for (frame in diskChannel) {
                wavWriter.append(frame.pcm16Le)
            }
        }

        if (settings.pauseMediaWhileDictating) audioFocus.pauseOtherSound()
        val started = capture.start(
            onChunk = { pcmChunk -> bus.publish(pcmChunk) },
            onMeterSubframe = { subframe -> bus.publishMeterSample(subframe) },
        )
        if (!started) {
            audioFocus.release()
            bus.closeAll()
            wavWriter.close()
            sessionStore.delete(session.id)
            recordingActive.set(false)
            _uiState.update {
                it.copy(
                    phase = FlowPhase.ERROR,
                    statusMessage = "Microphone could not start. Check Microphone permission.",
                )
            }
            return false
        }

        val startedAt = SystemClock.elapsedRealtime()
        val arbiter = SingleEmissionArbiter(
            sessionId = session.id,
            strategy = settings.racingStrategy,
            graceWindowMs = settings.graceWindowMs,
            audioDurationMsProvider = { (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1_000L) },
        )

        synchronized(transitionLock) {
            activeCapture = capture
            activeBus = bus
            activeWavWriter = wavWriter
            activeSession = session
            activeAudioFile = audioFile
            activeArbiter = arbiter
            activeCloudKey = null
            activeGeminiLive = null
            activeChunkedCloudPipeline = null
            activeChunkedCloudEngine = null
            activeChunkedLocalPipeline = null
            usedChunkedStream = false
            startedElapsedRealtime = startedAt
            localChunksAccumulated = mutableListOf()
        }

        _uiState.value = FlowUiState(
            phase = FlowPhase.STARTING,
            activeSessionId = session.id,
            elapsedMs = 0L,
            activeMode = effectiveMode,
            effectiveModeNote = modeNote,
            activePersona = resolvedPersona,
            targetPackage = targetPkg,
            targetAppName = targetApp,
            focusedFieldBounds = focusedBounds,
            privacyLockActive = effectiveMode == ExecutionMode.LOCAL_ONLY,
            statusMessage = modeNote,
        )

        // The microphone takes a moment to open. Showing "Listening" early made people start
        // speaking before it could hear them, so wait for the first real sound data.
        scope.launch {
            withTimeoutOrNull(1_500L) {
                while (recordingActive.get() && bus.totalAudioFrames == 0L) delay(20L)
            }
            _uiState.update { if (it.phase == FlowPhase.STARTING) it.copy(phase = FlowPhase.LISTENING) else it }
        }

        waveformJob = scope.launch {
            bus.waveform.collect { snap ->
                _uiState.update { if (it.isActiveRecording) it.copy(waveform = snap) else it }
            }
        }

        timerJob = scope.launch {
            while (isActive && recordingActive.get()) {
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                _uiState.update { if (it.isActiveRecording) it.copy(elapsedMs = elapsed) else it }
                delay(150L)
            }
        }

        micWatchdogJob?.cancel()
        micWatchdogJob = scope.launch {
            if (capture.kind == me.kavishdevar.librepods.flow.asr.model.AudioSourceKind.AIRPODS_NATIVE_AAC_ELD) {
                delay(950L)
                if (recordingActive.get() && (bus.totalAudioFrames == 0L || bus.lastNonZeroFrameAtMs == 0L)) {
                    Log.w(TAG, "AirPods native mic produced no usable audio in 950 ms; failing over to built-in mic")
                    runCatching { capture.stop() }
                    val fallback = BuiltInMicCaptureSource(
                        context = context,
                        kind = me.kavishdevar.librepods.flow.asr.model.AudioSourceKind.BUILT_IN_MIC,
                        useUnprocessed = settings.useUnprocessedAudio,
                    )
                    val ok = fallback.start(
                        onChunk = { chunk -> bus.publish(chunk) },
                        onMeterSubframe = { subframe -> bus.publishMeterSample(subframe) },
                    )
                    if (ok && recordingActive.get()) {
                        synchronized(transitionLock) {
                            activeCapture = fallback
                        }
                        _uiState.update {
                            if (it.isActiveRecording) {
                                it.copy(statusMessage = "AirPods mic silent · Switched to phone mic")
                            } else it
                        }
                    } else {
                        runCatching { fallback.stop() }
                    }
                }
                delay(1_050L)
            } else {
                delay(2_000L)
            }
            if (recordingActive.get() && bus.lastNonZeroFrameAtMs == 0L) {
                _uiState.update {
                    if (it.isActiveRecording) {
                        it.copy(statusMessage = "Mic seems muted · Check microphone access")
                    } else it
                }
            }
        }

        val online = isOnline()
        val resolvedProvider = resolveEffectiveProvider(settings, online)
        activeProvider = resolvedProvider
        val wantCloud = effectiveMode != ExecutionMode.LOCAL_ONLY &&
            resolvedProvider != SpeechProviderChoice.LOCAL_COHERE_NANO && online
        val wantLocal = effectiveMode == ExecutionMode.LOCAL_ONLY ||
            effectiveMode == ExecutionMode.DUAL_RACE ||
            resolvedProvider == SpeechProviderChoice.LOCAL_COHERE_NANO ||
            (effectiveMode == ExecutionMode.CLOUD_PRIMARY && !online)

        if (wantCloud) {
            when (resolvedProvider) {
                SpeechProviderChoice.GEMINI_LIVE -> {
                    val googleKeys = keyVault.resolveKeySequence(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)
                    if (googleKeys.isNotEmpty()) {
                        startGeminiLiveWithFailover(bus, settings, googleKeys.map { it.entry })
                    } else {
                        _uiState.update { it.copy(statusMessage = "Recording safely · Add an API key in Key Vault.") }
                    }
                }
                SpeechProviderChoice.COHERE_POWER,
                SpeechProviderChoice.COHERE_LIGHT,
                SpeechProviderChoice.OPENROUTER_COHERE_POWER,
                SpeechProviderChoice.OPENROUTER_COHERE_LIGHT -> {
                    startChunkedCloudStreaming(bus, settings, resolvedProvider)
                }
                else -> Unit
            }
        } else if (effectiveMode != ExecutionMode.LOCAL_ONLY && !online) {
            _uiState.update {
                it.copy(statusMessage = "Offline — recording safely to disk for recovery / local Nano.")
            }
        }

        if (wantLocal) {
            startLocalStreaming(bus, settings)
        }

        return true
    }

    fun togglePrivacyLock() {
        val next = if (settingsStore.current.executionMode == ExecutionMode.LOCAL_ONLY) {
            ExecutionMode.CLOUD_PRIMARY
        } else {
            ExecutionMode.LOCAL_ONLY
        }
        settingsStore.update { it.copy(executionMode = next) }
        _uiState.update { it.copy(privacyLockActive = next == ExecutionMode.LOCAL_ONLY, activeMode = next) }
    }

    /** Hides or shows the 1–3 spoken word live ticker inside the floating popup instantly. */
    fun toggleLiveTickerHidden() {
        _uiState.update { it.copy(liveTickerTemporarilyHidden = !it.liveTickerTemporarilyHidden) }
    }

    fun stopAndFinalize(onFinished: () -> Unit = {}) {
        if (!recordingActive.compareAndSet(true, false)) {
            onFinished()
            return
        }
        scope.launch {
            val capture: AudioCaptureSource?
            val bus: PcmFanOutBus?
            val wavWriter: AppendOnlyWavWriter?
            val session: DictationSession?
            val audioFile: File?
            val geminiLive: GeminiLiveTranscribeClient?
            val chunkedCloud: ChunkedTranscriptionPipeline?
            val chunkedCloudEngine: EngineTag?
            val chunkedLocal: ChunkedTranscriptionPipeline?
            val arbiter: SingleEmissionArbiter?
            val cloudKey: ApiKeyEntry?
            val wasChunked: Boolean
            val provider: SpeechProviderChoice
            val settings = settingsStore.current

            synchronized(transitionLock) {
                capture = activeCapture.also { activeCapture = null }
                bus = activeBus.also { activeBus = null }
                wavWriter = activeWavWriter.also { activeWavWriter = null }
                session = activeSession.also { activeSession = null }
                audioFile = activeAudioFile.also { activeAudioFile = null }
                geminiLive = activeGeminiLive.also { activeGeminiLive = null }
                chunkedCloud = activeChunkedCloudPipeline.also { activeChunkedCloudPipeline = null }
                chunkedCloudEngine = activeChunkedCloudEngine.also { activeChunkedCloudEngine = null }
                chunkedLocal = activeChunkedLocalPipeline.also { activeChunkedLocalPipeline = null }
                arbiter = activeArbiter.also { activeArbiter = null }
                cloudKey = activeCloudKey.also { activeCloudKey = null }
                wasChunked = usedChunkedStream
                usedChunkedStream = false
                provider = activeProvider
            }

            _uiState.update {
                it.copy(
                    phase = FlowPhase.POLISHING,
                    waveform = WaveformSnapshot(),
                    statusMessage = "Finishing transcript...",
                )
            }

            // Hold capture open briefly so the trailing syllable spoken as Stop is tapped is never clipped.
            micWatchdogJob?.cancel()
            micWatchdogJob = null
            delay(350L)
            runCatching { capture?.stop() }
            audioFocus.release()
            runCatching { bus?.closeAll() }
            timerJob?.cancelAndJoin()
            waveformJob?.cancelAndJoin()
            runCatching { diskJob?.join() }
            runCatching { wavWriter?.close() }
            runCatching { cloudJob?.join() }
            runCatching { localJob?.join() }

            if (session == null || audioFile == null || arbiter == null) {
                _uiState.update { it.copy(phase = FlowPhase.IDLE) }
                onFinished()
                return@launch
            }

            val inspected = WavHeaderRepair.repairAndInspect(audioFile)
            val elapsedMs = inspected.durationMs.takeIf { it > 0L }
                ?: (SystemClock.elapsedRealtime() - startedElapsedRealtime).coerceAtLeast(0L)

            val partialChunkedFallback = java.util.concurrent.atomic.AtomicReference<String?>(null)
            val style = writingStyleFor(session.persona, settings)
            val onDevice = session.executionMode == ExecutionMode.LOCAL_ONLY ||
                provider == SpeechProviderChoice.LOCAL_COHERE_NANO

            // One pass over the complete recording hears every sentence in context, so it is more
            // accurate than live or 2-second pieces. It runs while those wrap up.
            val hasSound = inspected.valid && elapsedMs >= 400L && (inspected.peaks.maxOrNull() ?: 0f) >= 0.008f
            val wholeRecording: Deferred<CloudCallResult?>? = if (
                settings.finalAccuracyPassEnabled &&
                session.executionMode != ExecutionMode.DUAL_RACE &&
                hasSound &&
                (if (onDevice) isLocalReady(settings) else isOnline())
            ) {
                scope.async {
                    if (onDevice) {
                        transcribeOnDevice(audioFile, settings)
                    } else {
                        runCloudBatchTranscription(audioFile, settings, style = style, preferred = provider)
                    }
                }
            } else {
                null
            }

            val cloudFinalizeJob = scope.launch {
                when {
                    geminiLive != null -> {
                        val liveText = runCatching { geminiLive.finishAndAwaitFinal() }.getOrDefault("")
                        cloudUpdatesJob?.cancel()
                        val lastUpdate = geminiLive.updates.value
                        val liveHttpStatus = lastUpdate.httpStatus
                        if (liveHttpStatus != null && cloudKey != null && liveText.isBlank()) {
                            keyVault.recordFailure(cloudKey.id, liveHttpStatus, lastUpdate.error ?: "Live error")
                        }
                        if (liveText.isNotBlank() && TranscriptSanityGuard.isSuspiciouslyTruncated(liveText, elapsedMs)) {
                            Log.w(TAG, "Gemini Live output looks truncated for ${elapsedMs} ms audio; running full-WAV batch recovery")
                            partialChunkedFallback.set(liveText)
                            arbiter.markFailed(isCloud = true)
                        } else if (liveText.isNotBlank()) {
                            cloudKey?.let { keyVault.recordSuccess(it.id) }
                            val cand = TranscriptCandidate(
                                sessionId = session.id,
                                engine = EngineTag.GEMINI_LIVE_1,
                                isCloud = true,
                                text = liveText,
                                keyLabel = cloudKey?.label,
                            )
                            val submitted = arbiter.submit(cand)
                            if (!submitted && arbiter.hasEmitted) saveLateAlternate(session.id, cand)
                        } else {
                            arbiter.markFailed(isCloud = true)
                        }
                    }
                    chunkedCloud != null -> {
                        val stitched = runCatching { chunkedCloud.finishAndJoin(timeoutMs = 14_000L) }.getOrDefault("")
                        if (stitched.isNotBlank()) {
                            partialChunkedFallback.set(stitched)
                        }
                        if (stitched.isNotBlank() && !chunkedCloud.hasChunkFailures) {
                            val cand = TranscriptCandidate(
                                sessionId = session.id,
                                engine = chunkedCloudEngine ?: EngineTag.COHERE_TRANSCRIBE_2,
                                isCloud = true,
                                text = stitched,
                                keyLabel = cloudKey?.label,
                            )
                            val submitted = arbiter.submit(cand)
                            if (!submitted && arbiter.hasEmitted) saveLateAlternate(session.id, cand)
                        } else {
                            // Any failed chunk forces full-WAV batch recovery so zero words are ever cut off.
                            arbiter.markFailed(isCloud = true)
                        }
                    }
                    else -> arbiter.markFailed(isCloud = true)
                }
            }

            val localFinalizeJob = scope.launch {
                val localText = when {
                    chunkedLocal != null -> runCatching { chunkedLocal.finishAndJoin(timeoutMs = 15_000L) }.getOrDefault("")
                    else -> localChunksAccumulated.joinToString(" ").trim()
                }
                if (localText.isNotBlank()) {
                    val localTag = if (settings.activeLocalModel == LocalModelKind.PARAKEET_TDT_06B) {
                        EngineTag.LOCAL_PARAKEET_TDT
                    } else {
                        EngineTag.LOCAL_COHERE_NANO
                    }
                    val cand = TranscriptCandidate(
                        sessionId = session.id,
                        engine = localTag,
                        isCloud = false,
                        text = localText,
                    )
                    val submitted = arbiter.submit(cand)
                    if (!submitted && arbiter.hasEmitted) saveLateAlternate(session.id, cand)
                } else {
                    arbiter.markFailed(isCloud = false)
                }
            }

            var winningCandidate: TranscriptCandidate? = null
            var alternateCandidate: TranscriptCandidate? = null
            var fromWholeRecording = false

            val wholeResult: CloudCallResult.Success? = wholeRecording?.let { pass ->
                _uiState.update { it.copy(statusMessage = "Writing your words...") }
                val budgetMs = (12_000L + elapsedMs / 4L).coerceAtMost(60_000L)
                withTimeoutOrNull(budgetMs) { pass.await() } as? CloudCallResult.Success
            }
            wholeRecording?.cancel()

            val livePreview = (geminiLive?.updates?.value?.displayPreview ?: _uiState.value.liveFinalizedText).trim()
            if (wholeResult != null &&
                FinalAccuracySelector.shouldPrefer(wholeResult.text, livePreview, elapsedMs)
            ) {
                fromWholeRecording = true
                winningCandidate = TranscriptCandidate(
                    sessionId = session.id,
                    engine = wholeResult.engine,
                    isCloud = !onDevice,
                    text = wholeResult.text.trim(),
                    keyLabel = wholeResult.keyLabel,
                )
                cloudFinalizeJob.cancel()
                localFinalizeJob.cancel()
                runCatching { geminiLive?.close() }
            } else {
                val decision = arbiter.resolveRace(totalTimeoutMs = 18_000L)
                if (decision == null) {
                    cloudFinalizeJob.cancel()
                    localFinalizeJob.cancel()
                }
                winningCandidate = decision?.winner
                alternateCandidate = decision?.alternate
            }

            // Recovery Cascade 1: Full-WAV cloud batch, when the pass above did not already run.
            if (winningCandidate == null &&
                wholeRecording == null &&
                session.executionMode != ExecutionMode.LOCAL_ONLY &&
                inspected.valid &&
                isOnline()
            ) {
                _uiState.update { it.copy(statusMessage = "Running recovery transcription...") }
                val batchResult = runCloudBatchTranscription(audioFile, settings, style = style, preferred = provider)
                if (batchResult is CloudCallResult.Success) {
                    fromWholeRecording = true
                    winningCandidate = TranscriptCandidate(
                        sessionId = session.id,
                        engine = batchResult.engine,
                        isCloud = true,
                        text = batchResult.text,
                        keyLabel = batchResult.keyLabel,
                    )
                }
            }
            // A whole-recording result that looked short is still better than nothing.
            if (winningCandidate == null && wholeResult != null &&
                TranscriptSanityGuard.isValid(wholeResult.text, elapsedMs)
            ) {
                fromWholeRecording = true
                winningCandidate = TranscriptCandidate(
                    sessionId = session.id,
                    engine = wholeResult.engine,
                    isCloud = !onDevice,
                    text = wholeResult.text.trim(),
                    keyLabel = wholeResult.keyLabel,
                )
            }

            // Recovery Cascade 2: Local Cohere Nano offline / dead-zone fallback if installed.
            if (winningCandidate == null &&
                inspected.valid &&
                LocalRuntimeRegistry.currentRuntime().isAvailable &&
                modelManager.isInstalled(settings.activeLocalModel)
            ) {
                _uiState.update { it.copy(statusMessage = "Transcribing offline with Local Nano...") }
                val localRes = localAsrClient.transcribeWavFile(
                    wavFile = audioFile,
                    model = settings.activeLocalModel,
                    threads = settings.localThreadCount,
                    idleUnloadSeconds = settings.localIdleUnloadSeconds,
                    language = settings.speechLanguage,
                    cleanMode = false,
                )
                val localText = localRes.text?.trim()
                if (!localText.isNullOrBlank()) {
                    winningCandidate = TranscriptCandidate(
                        sessionId = session.id,
                        engine = if (settings.activeLocalModel == LocalModelKind.PARAKEET_TDT_06B) {
                            EngineTag.LOCAL_PARAKEET_TDT
                        } else {
                            EngineTag.LOCAL_COHERE_NANO
                        },
                        isCloud = false,
                        text = localText,
                        keyLabel = "On-device",
                    )
                }
            }

            // Recovery Cascade 3: Keep stitched partial chunk output rather than losing everything.
            val partialText = partialChunkedFallback.get()?.trim()
            if (winningCandidate == null && !partialText.isNullOrBlank()) {
                winningCandidate = TranscriptCandidate(
                    sessionId = session.id,
                    engine = chunkedCloudEngine ?: EngineTag.COHERE_TRANSCRIBE_2,
                    isCloud = true,
                    text = partialText,
                    keyLabel = cloudKey?.label,
                )
            }

            if (winningCandidate == null) {
                val isSilentOrTiny = !inspected.valid ||
                    elapsedMs < 400L ||
                    (inspected.peaks.maxOrNull() ?: 0f) < 0.008f
                if (isSilentOrTiny) {
                    sessionStore.delete(session.id)
                    _uiState.update {
                        it.copy(
                            phase = FlowPhase.IDLE,
                            activeSessionId = null,
                            statusMessage = "No speech detected",
                        )
                    }
                    scheduleAutoReset(1_800L)
                    onFinished()
                    return@launch
                }
                val saved = session.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    durationMs = elapsedMs,
                    audioBytes = inspected.dataBytes,
                    status = SessionStatus.NEEDS_RECOVERY,
                    errorMessage = buildRecoveryHint(settings),
                    waveformPeaks = inspected.peaks,
                )
                sessionStore.update(saved)
                _uiState.update {
                    it.copy(
                        phase = FlowPhase.SAVED_OFFLINE,
                        statusMessage = "Audio saved safely · Recover anytime in Flow",
                        activeSessionId = saved.id,
                    )
                }
                scheduleAutoReset(3_500L)
                onFinished()
                return@launch
            }

            val rawWinner = winningCandidate.text.trim()
            // Durably persist COMPLETED BEFORE running cleanup so a network hiccup can never lose the transcript.
            val baseCompleted = session.copy(
                updatedAtMs = System.currentTimeMillis(),
                durationMs = elapsedMs,
                audioBytes = inspected.dataBytes,
                status = SessionStatus.COMPLETED,
                rawTranscript = rawWinner,
                polishedTranscript = rawWinner,
                alternateTranscript = alternateCandidate?.text,
                winningEngine = winningCandidate.engine,
                alternateEngine = alternateCandidate?.engine,
                keyLabelUsed = winningCandidate.keyLabel,
                errorMessage = null,
                waveformPeaks = inspected.peaks,
            )
            sessionStore.update(baseCompleted)

            val finalPolished = finishTranscript(
                raw = rawWinner,
                persona = session.persona,
                targetAppName = session.targetAppName,
                settings = settings,
                onDevice = session.executionMode == ExecutionMode.LOCAL_ONLY,
                // Only a cloud pass over the whole recording applies the "smart" style itself.
                alreadyTidied = fromWholeRecording && winningCandidate.isCloud,
                fromChunkedStream = wasChunked && !fromWholeRecording,
            )

            val completed = if (finalPolished != rawWinner) {
                baseCompleted.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    polishedTranscript = finalPolished,
                ).also { sessionStore.update(it) }
            } else {
                baseCompleted
            }
            deliverTranscript(completed, settings)
            onFinished()
        }
    }

    fun cancelRecording(onFinished: () -> Unit = {}) {
        if (!recordingActive.compareAndSet(true, false)) {
            onFinished()
            return
        }
        scope.launch {
            val capture: AudioCaptureSource?
            val bus: PcmFanOutBus?
            val wavWriter: AppendOnlyWavWriter?
            val session: DictationSession?
            val audioFile: File?
            val geminiLive: GeminiLiveTranscribeClient?

            synchronized(transitionLock) {
                capture = activeCapture.also { activeCapture = null }
                bus = activeBus.also { activeBus = null }
                wavWriter = activeWavWriter.also { activeWavWriter = null }
                session = activeSession.also { activeSession = null }
                audioFile = activeAudioFile.also { activeAudioFile = null }
                geminiLive = activeGeminiLive.also { activeGeminiLive = null }
                activeChunkedCloudPipeline = null
                activeChunkedLocalPipeline = null
                activeArbiter = null
                activeCloudKey = null
            }

            micWatchdogJob?.cancel()
            micWatchdogJob = null
            runCatching { capture?.stop() }
            audioFocus.release()
            runCatching { bus?.closeAll() }
            runCatching { geminiLive?.close() }
            timerJob?.cancelAndJoin()
            waveformJob?.cancelAndJoin()
            cloudUpdatesJob?.cancel()
            runCatching { diskJob?.join() }
            runCatching { wavWriter?.close() }

            if (session != null && audioFile != null) {
                val inspected = WavHeaderRepair.repairAndInspect(audioFile)
                val hasSpeech = inspected.valid &&
                    inspected.durationMs >= 1_500L &&
                    (inspected.peaks.maxOrNull() ?: 0f) >= 0.008f
                if (hasSpeech) {
                    sessionStore.update(
                        session.copy(
                            updatedAtMs = System.currentTimeMillis(),
                            durationMs = inspected.durationMs,
                            audioBytes = inspected.dataBytes,
                            status = SessionStatus.NEEDS_RECOVERY,
                            errorMessage = "Cancelled mid-ramble — recording kept in Recovery.",
                            waveformPeaks = inspected.peaks,
                        )
                    )
                } else {
                    sessionStore.delete(session.id)
                }
            }

            _uiState.update {
                it.copy(
                    phase = FlowPhase.IDLE,
                    activeSessionId = null,
                    elapsedMs = 0L,
                    liveInterimText = "",
                    liveFinalizedText = "",
                    liveTickerWords = "",
                    liveTickerTemporarilyHidden = false,
                    waveform = WaveformSnapshot(),
                    statusMessage = null,
                )
            }
            onFinished()
        }
    }

    fun pasteOrCopyReadyTranscript(): PasteOutcome {
        val text = _uiState.value.lastDeliveredText
        if (text.isBlank()) return PasteOutcome.COPIED_ONLY
        val settings = settingsStore.current
        val outcome = deliverTextNow(text, settings)
        if (outcome == PasteOutcome.INSERTED) {
            _uiState.update { it.copy(phase = FlowPhase.INSERTED, statusMessage = "Inserted") }
            scheduleAutoReset(1_800L)
        } else {
            _uiState.update { it.copy(statusMessage = "Copied to clipboard") }
        }
        return outcome
    }

    fun dismissBannerState() {
        autoResetJob?.cancel()
        if (!recordingActive.get()) {
            _uiState.update {
                it.copy(phase = FlowPhase.IDLE, statusMessage = null, liveTickerWords = "", liveTickerTemporarilyHidden = false)
            }
        }
    }

    /** Re-transcribes a saved recording from disk using any selected cloud or local engine. */
    fun reTranscribeSession(sessionId: Long, target: ReTranscribeTarget) {
        scope.launch {
            val session = sessionStore.getById(sessionId) ?: return@launch
            val file = File(session.audioPath)
            if (!file.exists()) return@launch
            _uiState.update { it.copy(busySessionId = sessionId, statusMessage = "Re-transcribing with ${target.label}...") }
            val settings = settingsStore.current

            val result: CloudCallResult = when (target) {
                ReTranscribeTarget.LOCAL_NANO -> {
                    val res = localAsrClient.transcribeWavFile(
                        wavFile = file,
                        model = LocalModelKind.COHERE_TRANSCRIBE_NANO,
                        threads = settings.localThreadCount,
                        idleUnloadSeconds = settings.localIdleUnloadSeconds,
                        language = settings.speechLanguage,
                        cleanMode = false,
                    )
                    if (!res.text.isNullOrBlank()) {
                        CloudCallResult.Success(res.text!!, EngineTag.LOCAL_COHERE_NANO, "On-device")
                    } else {
                        CloudCallResult.Failure(res.error ?: "Local Cohere Nano unavailable")
                    }
                }
                ReTranscribeTarget.COHERE_POWER -> runCloudBatchTranscription(
                    file, settings, forcedVendor = ApiVendor.COHERE, cohereModel = CohereSpeechModel.POWER_2B,
                )
                ReTranscribeTarget.COHERE_LIGHT -> runCloudBatchTranscription(
                    file, settings, forcedVendor = ApiVendor.COHERE, cohereModel = CohereSpeechModel.LIGHT_NANO,
                )
                ReTranscribeTarget.OPENROUTER_COHERE -> runCloudBatchTranscription(
                    file, settings, forcedVendor = ApiVendor.OPENROUTER, cohereModel = settings.cohereSpeechModel,
                )
                ReTranscribeTarget.GEMINI_BATCH -> runCloudBatchTranscription(
                    file, settings, forcedVendor = ApiVendor.GOOGLE_AI_STUDIO,
                )
            }

            when (result) {
                is CloudCallResult.Success -> {
                    val cleaned = finishTranscript(
                        raw = result.text,
                        persona = session.persona,
                        targetAppName = session.targetAppName,
                        settings = settings,
                        onDevice = target == ReTranscribeTarget.LOCAL_NANO,
                        alreadyTidied = target != ReTranscribeTarget.LOCAL_NANO,
                        fromChunkedStream = false,
                    )
                    val updated = session.copy(
                        updatedAtMs = System.currentTimeMillis(),
                        status = SessionStatus.COMPLETED,
                        rawTranscript = result.text,
                        polishedTranscript = cleaned,
                        winningEngine = result.engine,
                        keyLabelUsed = result.keyLabel,
                        errorMessage = null,
                    )
                    sessionStore.update(updated)
                    FlowHostBridge.copyToClipboard(context, cleaned)
                    _uiState.update {
                        it.copy(
                            busySessionId = null,
                            lastDeliveredText = cleaned,
                            statusMessage = "Recovered with ${result.engine.label} · Copied",
                        )
                    }
                }
                is CloudCallResult.Failure -> {
                    sessionStore.update(
                        session.copy(
                            updatedAtMs = System.currentTimeMillis(),
                            errorMessage = result.message,
                        )
                    )
                    _uiState.update { it.copy(busySessionId = null, statusMessage = result.message) }
                }
            }
        }
    }

    fun rePolishSession(sessionId: Long, persona: DictationPersona) {
        scope.launch {
            val session = sessionStore.getById(sessionId) ?: return@launch
            val sourceText = session.rawTranscript.ifBlank { session.polishedTranscript }
            if (sourceText.isBlank()) return@launch

            if (persona == DictationPersona.VERBATIM) {
                val updated = session.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    persona = persona,
                    polishedTranscript = sourceText,
                )
                sessionStore.update(updated)
                FlowHostBridge.copyToClipboard(context, sourceText)
                _uiState.update { it.copy(lastDeliveredText = sourceText, statusMessage = "Restored verbatim · Copied") }
                return@launch
            }

            val settings = settingsStore.current
            val formats = persona == DictationPersona.EMAIL || persona == DictationPersona.STRUCTURED_NOTES
            if (!formats || settings.polishBrain == PolishBrainChoice.LOCAL_CLEAN || !isOnline()) {
                // Asking to clean a saved dictation always tidies it, whatever the everyday settings say.
                val cleaned = finishTranscript(
                    raw = sourceText,
                    persona = persona,
                    targetAppName = session.targetAppName,
                    settings = settings.copy(
                        writingStyle = WritingStyle.CLEAN,
                        polishBrain = if (settings.polishBrain == PolishBrainChoice.OFF) {
                            PolishBrainChoice.AUTO
                        } else {
                            settings.polishBrain
                        },
                    ),
                    onDevice = false,
                    alreadyTidied = false,
                    fromChunkedStream = false,
                )
                val updated = session.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    persona = persona,
                    polishedTranscript = cleaned,
                )
                sessionStore.update(updated)
                FlowHostBridge.copyToClipboard(context, cleaned)
                _uiState.update {
                    it.copy(
                        busySessionId = null,
                        lastDeliveredText = cleaned,
                        statusMessage = "Cleaned · Copied",
                    )
                }
                return@launch
            }

            _uiState.update { it.copy(busySessionId = sessionId, statusMessage = "Cleaning as ${persona.shortLabel}...") }
            when (val result = runPolishCascade(sourceText, persona, session.targetAppName, settings, fromChunkedStream = false)) {
                is CloudCallResult.Success -> {
                    val guarded = PolishFidelityGuard.validate(
                        raw = sourceText,
                        polished = result.text,
                        persona = persona,
                        customVocabulary = settings.customVocabulary,
                    )
                    val updated = session.copy(
                        updatedAtMs = System.currentTimeMillis(),
                        persona = persona,
                        polishedTranscript = guarded,
                        keyLabelUsed = result.keyLabel,
                    )
                    sessionStore.update(updated)
                    FlowHostBridge.copyToClipboard(context, guarded)
                    _uiState.update {
                        it.copy(
                            busySessionId = null,
                            lastDeliveredText = guarded,
                            statusMessage = "Cleaned as ${persona.shortLabel} · Copied",
                        )
                    }
                }
                is CloudCallResult.Failure -> {
                    _uiState.update { it.copy(busySessionId = null, statusMessage = result.message) }
                }
            }
        }
    }

    fun promoteAlternate(sessionId: Long) {
        scope.launch {
            val session = sessionStore.getById(sessionId) ?: return@launch
            val alt = session.alternateTranscript?.takeIf { it.isNotBlank() } ?: return@launch
            val updated = session.copy(
                updatedAtMs = System.currentTimeMillis(),
                polishedTranscript = alt,
                alternateTranscript = session.bestText,
                winningEngine = session.alternateEngine,
                alternateEngine = session.winningEngine,
            )
            sessionStore.update(updated)
            FlowHostBridge.copyToClipboard(context, alt)
            _uiState.update {
                it.copy(lastDeliveredText = alt, statusMessage = "Switched to alternate transcript · Copied")
            }
        }
    }

    fun deleteSession(sessionId: Long) {
        if (_uiState.value.playingAudioSessionId == sessionId) stopAudioPlayback()
        scope.launch { sessionStore.delete(sessionId) }
    }

    fun deleteAllSessions() {
        stopAudioPlayback()
        scope.launch {
            sessionStore.sessions.value.forEach { sessionStore.delete(it.id) }
        }
    }

    fun toggleAudioPlayback(sessionId: Long) {
        if (_uiState.value.playingAudioSessionId == sessionId) {
            stopAudioPlayback()
            return
        }
        stopAudioPlayback()
        val session = sessionStore.getById(sessionId) ?: return
        val file = File(session.audioPath)
        if (!file.exists() || file.length() <= 44L) return

        scope.launch {
            val mp = runCatching {
                MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    setOnCompletionListener { stopAudioPlayback() }
                    setOnErrorListener { _, _, _ -> stopAudioPlayback(); true }
                    prepare()
                    start()
                }
            }.getOrNull()
            if (mp != null) {
                mediaPlayer = mp
                _uiState.update { it.copy(playingAudioSessionId = sessionId) }
            }
        }
    }

    fun stopAudioPlayback() {
        val mp = mediaPlayer
        mediaPlayer = null
        runCatching { mp?.stop() }
        runCatching { mp?.release() }
        _uiState.update { if (it.playingAudioSessionId != null) it.copy(playingAudioSessionId = null) else it }
    }

    private fun resolveEffectiveProvider(settings: FlowSettings, online: Boolean): SpeechProviderChoice {
        if (settings.executionMode == ExecutionMode.LOCAL_ONLY) return SpeechProviderChoice.LOCAL_COHERE_NANO
        if (!online) return SpeechProviderChoice.LOCAL_COHERE_NANO
        if (settings.speechProvider != SpeechProviderChoice.AUTO) return settings.speechProvider

        val hasGoogle = keyVault.resolveKeySequence(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO).isNotEmpty()
        val hasCohere = keyVault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, ApiVendor.COHERE).isNotEmpty()
        val hasOpenRouter = keyVault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, ApiVendor.OPENROUTER).isNotEmpty()
        return when {
            hasGoogle -> SpeechProviderChoice.GEMINI_LIVE
            hasCohere -> if (settings.cohereSpeechModel == CohereSpeechModel.LIGHT_NANO) {
                SpeechProviderChoice.COHERE_LIGHT
            } else {
                SpeechProviderChoice.COHERE_POWER
            }
            hasOpenRouter -> if (settings.cohereSpeechModel == CohereSpeechModel.LIGHT_NANO) {
                SpeechProviderChoice.OPENROUTER_COHERE_LIGHT
            } else {
                SpeechProviderChoice.OPENROUTER_COHERE_POWER
            }
            else -> SpeechProviderChoice.LOCAL_COHERE_NANO
        }
    }

    private fun startGeminiLiveWithFailover(bus: PcmFanOutBus, settings: FlowSettings, keys: List<ApiKeyEntry>) {
        val bufferedEarlyFrames = ArrayList<ByteArray>(30)
        val cloudChannel = bus.subscribe(capacity = 256, dropOldest = false)

        fun connectKey(index: Int) {
            val key = keys[index]
            activeCloudKey = key
            _uiState.update { it.copy(activeKeyLabel = key.label) }
            val client = GeminiLiveTranscribeClient(
                config = GeminiLiveConfig(
                    apiKey = key.secret,
                    smartMode = false,
                    languageCodes = GeminiLiveTranscribeClient.resolveLanguageCodes(settings.speechLanguage),
                    customVocabulary = VocabularyPacks.filterApiHintTerms(settings.customVocabulary),
                    silenceDurationMs = settings.silenceDurationMs,
                    allowSessionResumption = !key.zdrEnabled,
                )
            )
            activeGeminiLive = client
            quotaTracker?.recordCall(ApiVendor.GOOGLE_AI_STUDIO)
            client.start()
            synchronized(bufferedEarlyFrames) {
                for (pcm in bufferedEarlyFrames) client.sendPcmChunk(pcm)
            }
            cloudUpdatesJob?.cancel()
            cloudUpdatesJob = scope.launch {
                var didSetup = false
                client.updates.collect { u ->
                    if (u.setupComplete) didSetup = true
                    // Automatic live handshake failover across all 6 Google keys before setupComplete!
                    if (!didSetup && u.httpStatus in setOf(429, 401, 403) && index + 1 < keys.size && recordingActive.get()) {
                        keyVault.recordFailure(key.id, u.httpStatus ?: 429, u.error ?: "Handshake error")
                        client.close()
                        connectKey(index + 1)
                        return@collect
                    }
                    val preview = u.displayPreview
                    val ticker = LiveWordTicker.extractTailWords(preview, maxWords = 6)
                    _uiState.update { state ->
                        if (!state.isActiveRecording) state
                        else state.copy(
                            liveInterimText = u.interimText,
                            liveFinalizedText = u.finalizedText,
                            liveTickerWords = if (ticker.isNotBlank()) ticker else state.liveTickerWords,
                            statusMessage = when {
                                u.reconnecting -> "Reconnecting seamlessly..."
                                u.error != null -> "Cloud paused (${u.error}) · Audio safe"
                                else -> state.effectiveModeNote
                            },
                        )
                    }
                }
            }
        }

        connectKey(0)
        cloudJob = scope.launch {
            for (frame in cloudChannel) {
                synchronized(bufferedEarlyFrames) {
                    if (bufferedEarlyFrames.size < 45) bufferedEarlyFrames.add(frame.pcm16Le)
                }
                activeGeminiLive?.sendPcmChunk(frame.pcm16Le)
            }
        }
    }

    private fun startChunkedCloudStreaming(
        bus: PcmFanOutBus,
        settings: FlowSettings,
        provider: SpeechProviderChoice,
    ) {
        val (vendor, cohereModel, engineTag) = when (provider) {
            SpeechProviderChoice.COHERE_LIGHT -> Triple(ApiVendor.COHERE, CohereSpeechModel.LIGHT_NANO, EngineTag.COHERE_TRANSCRIBE_NANO)
            SpeechProviderChoice.OPENROUTER_COHERE_POWER -> Triple(ApiVendor.OPENROUTER, CohereSpeechModel.POWER_2B, EngineTag.OPENROUTER_COHERE)
            SpeechProviderChoice.OPENROUTER_COHERE_LIGHT -> Triple(ApiVendor.OPENROUTER, CohereSpeechModel.LIGHT_NANO, EngineTag.OPENROUTER_COHERE)
            else -> Triple(ApiVendor.COHERE, CohereSpeechModel.POWER_2B, EngineTag.COHERE_TRANSCRIBE_2)
        }
        val firstKey = keyVault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, vendor).firstOrNull()?.entry
        if (firstKey == null) {
            _uiState.update { it.copy(statusMessage = "Recording safely · Add a ${vendor.displayName} key in Key Vault.") }
            return
        }
        // Protect Cohere's 1,000 calls/month free trial by sending 1 full-WAV call on Stop instead of 5-15 chunk calls.
        if (vendor == ApiVendor.COHERE && settings.cohereQuotaSaverSinglePass && !firstKey.paidTier) {
            activeCloudKey = firstKey
            activeChunkedCloudEngine = engineTag
            activeChunkedCloudPipeline = null
            usedChunkedStream = false
            _uiState.update {
                it.copy(
                    activeKeyLabel = firstKey.label,
                    statusMessage = "Cohere Quota-Saver · Listening",
                )
            }
            return
        }
        val cohereKeyCount = if (vendor == ApiVendor.COHERE) {
            keyVault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, ApiVendor.COHERE).size
        } else {
            0
        }
        val cadenceMs = if (vendor == ApiVendor.COHERE && cohereKeyCount <= 1) {
            maxOf(settings.chunkCadenceMs, 3_000)
        } else {
            settings.chunkCadenceMs
        }
        activeCloudKey = firstKey
        activeChunkedCloudEngine = engineTag
        usedChunkedStream = true
        _uiState.update { it.copy(activeKeyLabel = firstKey.label, statusMessage = "${provider.shortLabel} · ${cadenceMs / 1000}s queue") }

        val pipeline = ChunkedTranscriptionPipeline(
            scope = scope,
            targetChunkMs = cadenceMs,
            maxConcurrency = 2,
            transcribeChunk = { _, pcmSlice ->
                val keys = keyVault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, vendor)
                var resultText: String? = null
                for (resKey in keys) {
                    val key = resKey.entry
                    quotaTracker?.recordCall(vendor)
                    val r = when (vendor) {
                        ApiVendor.COHERE -> cohereClient.transcribePcm16(
                            pcm16Le = pcmSlice,
                            key = key,
                            model = cohereModel,
                            language = settings.speechLanguage,
                            cleanMode = false,
                        )
                        ApiVendor.OPENROUTER -> openRouterClient.transcribePcm16(
                            pcm16Le = pcmSlice,
                            key = key,
                            model = cohereModel,
                        )
                        else -> CloudCallResult.Failure("Unsupported chunked vendor")
                    }
                    when (r) {
                        is CloudCallResult.Success -> {
                            keyVault.recordSuccess(key.id)
                            activeCloudKey = key
                            resultText = r.text
                            break
                        }
                        is CloudCallResult.Failure -> {
                            if (r.httpStatus > 0) keyVault.recordFailure(key.id, r.httpStatus, r.message, r.retryAfterMs)
                        }
                    }
                }
                resultText
            },
            onLiveTextUpdate = { stitched, ticker ->
                _uiState.update { state ->
                    if (!state.isActiveRecording) state
                    else state.copy(
                        liveFinalizedText = stitched,
                        liveInterimText = "",
                        liveTickerWords = ticker.ifBlank { state.liveTickerWords },
                    )
                }
            },
        )
        activeChunkedCloudPipeline = pipeline
        val cloudChannel = bus.subscribe(capacity = 256, dropOldest = false)
        cloudJob = scope.launch {
            for (frame in cloudChannel) {
                pipeline.feedPcm(frame.pcm16Le)
            }
        }
    }

    private fun startLocalStreaming(bus: PcmFanOutBus, settings: FlowSettings) {
        val model = settings.activeLocalModel
        if (settings.chunkedQueueEnabled) {
            usedChunkedStream = true
            val pipeline = ChunkedTranscriptionPipeline(
                scope = scope,
                targetChunkMs = settings.chunkCadenceMs.coerceAtLeast(2_000),
                maxConcurrency = 1,
                transcribeChunk = { _, slice ->
                    if (!LocalRuntimeRegistry.currentRuntime().isAvailable || !modelManager.isInstalled(model)) {
                        return@ChunkedTranscriptionPipeline null
                    }
                    localAsrClient.transcribeChunk(
                        pcm16Le = slice,
                        model = model,
                        threads = settings.localThreadCount,
                        idleUnloadSeconds = settings.localIdleUnloadSeconds,
                        language = settings.speechLanguage,
                        cleanMode = false,
                    ).text
                },
                onLiveTextUpdate = { stitched, ticker ->
                    _uiState.update { state ->
                        if (!state.isActiveRecording) state
                        else state.copy(
                            liveFinalizedText = if (state.liveFinalizedText.isBlank() || state.privacyLockActive) stitched else state.liveFinalizedText,
                            liveTickerWords = if (ticker.isNotBlank() && (state.liveTickerWords.isBlank() || state.privacyLockActive)) ticker else state.liveTickerWords,
                        )
                    }
                },
            )
            activeChunkedLocalPipeline = pipeline
            val localChannel = bus.subscribe(capacity = 256, dropOldest = false)
            localJob = scope.launch {
                for (frame in localChannel) {
                    pipeline.feedPcm(frame.pcm16Le)
                }
            }
            return
        }

        val chunker = EnergyVadChunker(maxChunkMs = model.maxChunkSeconds * 1_000)
        val localChannel = bus.subscribe(capacity = 256, dropOldest = false)
        localJob = scope.launch {
            for (frame in localChannel) {
                val readyChunk = chunker.feed(frame.pcm16Le) ?: continue
                processLocalVadChunk(readyChunk, settings)
            }
            chunker.flush()?.let { tail -> processLocalVadChunk(tail, settings) }
        }
    }

    private suspend fun processLocalVadChunk(chunk: ByteArray, settings: FlowSettings) {
        if (!LocalRuntimeRegistry.currentRuntime().isAvailable || !modelManager.isInstalled(settings.activeLocalModel)) {
            return
        }
        val res = localAsrClient.transcribeChunk(
            pcm16Le = chunk,
            model = settings.activeLocalModel,
            threads = settings.localThreadCount,
            idleUnloadSeconds = settings.localIdleUnloadSeconds,
            language = settings.speechLanguage,
            cleanMode = false,
        )
        val localText = res.text
        if (!localText.isNullOrBlank()) {
            localChunksAccumulated.add(localText.trim())
            val joined = localChunksAccumulated.joinToString(" ")
            val ticker = LiveWordTicker.extractTailWords(localText, maxWords = 6)
            _uiState.update { state ->
                if (state.isActiveRecording && state.liveFinalizedText.isBlank()) {
                    state.copy(liveFinalizedText = joined, liveTickerWords = ticker)
                } else state
            }
        }
    }

    private fun saveLateAlternate(sessionId: Long, candidate: TranscriptCandidate) {
        val current = sessionStore.getById(sessionId) ?: return
        if (!current.alternateTranscript.isNullOrBlank()) return
        if (current.bestText.equals(candidate.text.trim(), ignoreCase = true)) return
        sessionStore.update(
            current.copy(
                updatedAtMs = System.currentTimeMillis(),
                alternateTranscript = candidate.text.trim(),
                alternateEngine = candidate.engine,
            )
        )
    }

    private fun runCloudBatchTranscription(
        audioFile: File,
        settings: FlowSettings,
        forcedVendor: ApiVendor? = null,
        cohereModel: CohereSpeechModel? = null,
        style: WritingStyle = settings.writingStyle,
        preferred: SpeechProviderChoice = settings.speechProvider,
    ): CloudCallResult {
        // The service the user picked goes first; the others are only backups.
        val first = when (preferred) {
            SpeechProviderChoice.COHERE_POWER, SpeechProviderChoice.COHERE_LIGHT -> ApiVendor.COHERE
            SpeechProviderChoice.OPENROUTER_COHERE_POWER,
            SpeechProviderChoice.OPENROUTER_COHERE_LIGHT -> ApiVendor.OPENROUTER
            else -> ApiVendor.GOOGLE_AI_STUDIO
        }
        val tryOrder = if (forcedVendor != null) {
            listOf(forcedVendor)
        } else {
            listOf(
                first,
                ApiVendor.GOOGLE_AI_STUDIO,
                ApiVendor.COHERE,
                ApiVendor.OPENROUTER,
                ApiVendor.OPENAI_COMPATIBLE,
            ).distinct()
        }
        val speechModel = cohereModel ?: when (preferred) {
            SpeechProviderChoice.COHERE_LIGHT, SpeechProviderChoice.OPENROUTER_COHERE_LIGHT -> CohereSpeechModel.LIGHT_NANO
            SpeechProviderChoice.COHERE_POWER, SpeechProviderChoice.OPENROUTER_COHERE_POWER -> CohereSpeechModel.POWER_2B
            else -> settings.cohereSpeechModel
        }
        var lastFailure = CloudCallResult.Failure("No cloud API key configured in Key Vault.")
        for (vendor in tryOrder) {
            val sequence = keyVault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, vendor)
            for (resolution in sequence) {
                val key = resolution.entry
                quotaTracker?.recordCall(vendor)
                val res = when (vendor) {
                    ApiVendor.COHERE -> cohereClient.transcribeFile(
                        audioFile = audioFile,
                        key = key,
                        model = speechModel,
                        language = settings.speechLanguage,
                        cleanMode = style != WritingStyle.EXACT,
                    )
                    ApiVendor.OPENROUTER -> openRouterClient.transcribeFile(
                        audioFile = audioFile,
                        key = key,
                        model = speechModel,
                    )
                    ApiVendor.GOOGLE_AI_STUDIO -> geminiBatchClient.transcribeFile(
                        audioFile = audioFile,
                        key = key,
                        smartMode = style == WritingStyle.SMART,
                        customVocabulary = VocabularyPacks.filterApiHintTerms(settings.customVocabulary),
                        languageCodes = GeminiLiveTranscribeClient.resolveLanguageCodes(settings.speechLanguage),
                    )
                    ApiVendor.OPENAI_COMPATIBLE -> polishClient.transcribeWav(
                        audioFile = audioFile,
                        key = key,
                        customVocabulary = VocabularyPacks.filterApiHintTerms(settings.customVocabulary),
                    )
                }
                when (res) {
                    is CloudCallResult.Success -> {
                        keyVault.recordSuccess(key.id)
                        return res
                    }
                    is CloudCallResult.Failure -> {
                        if (res.httpStatus > 0) {
                            keyVault.recordFailure(key.id, res.httpStatus, res.message, res.retryAfterMs)
                        }
                        lastFailure = res
                    }
                }
            }
        }
        return lastFailure
    }

    private fun isLocalReady(settings: FlowSettings): Boolean =
        LocalRuntimeRegistry.currentRuntime().isAvailable && modelManager.isInstalled(settings.activeLocalModel)

    private suspend fun transcribeOnDevice(audioFile: File, settings: FlowSettings): CloudCallResult {
        val result = localAsrClient.transcribeWavFile(
            wavFile = audioFile,
            model = settings.activeLocalModel,
            threads = settings.localThreadCount,
            idleUnloadSeconds = settings.localIdleUnloadSeconds,
            language = settings.speechLanguage,
            cleanMode = false,
        )
        val text = result.text?.trim()
        if (text.isNullOrBlank()) return CloudCallResult.Failure(result.error ?: "On-device transcription unavailable")
        val engine = if (settings.activeLocalModel == LocalModelKind.PARAKEET_TDT_06B) {
            EngineTag.LOCAL_PARAKEET_TDT
        } else {
            EngineTag.LOCAL_COHERE_NANO
        }
        return CloudCallResult.Success(text, engine, "On-device")
    }

    private fun writingStyleFor(persona: DictationPersona, settings: FlowSettings): WritingStyle =
        if (persona == DictationPersona.VERBATIM) WritingStyle.EXACT else settings.writingStyle

    /** Turns the speech service's text into what gets typed, following the chosen writing style. */
    private suspend fun finishTranscript(
        raw: String,
        persona: DictationPersona,
        targetAppName: String?,
        settings: FlowSettings,
        onDevice: Boolean,
        alreadyTidied: Boolean,
        fromChunkedStream: Boolean,
    ): String {
        if (raw.isBlank() || settings.polishBrain == PolishBrainChoice.OFF) return raw
        val style = writingStyleFor(persona, settings)
        val cloudAllowed = !onDevice && settings.polishBrain != PolishBrainChoice.LOCAL_CLEAN && isOnline()

        // Email and Notes personas are an explicit request to reshape the text.
        val formats = persona == DictationPersona.EMAIL || persona == DictationPersona.STRUCTURED_NOTES
        if (formats && cloudAllowed && style != WritingStyle.EXACT) {
            _uiState.update { it.copy(statusMessage = "Formatting as ${persona.shortLabel}...") }
            val job = scope.async { runPolishCascade(raw, persona, targetAppName, settings, fromChunkedStream) }
            val polished = withTimeoutOrNull(15_000L) { job.await() }
            job.cancel()
            if (polished is CloudCallResult.Success) {
                return PolishFidelityGuard.validate(raw, polished.text, persona, settings.customVocabulary)
            }
        }

        if (style == WritingStyle.SMART && alreadyTidied) return raw
        var text = raw
        if (cloudAllowed && PunctuationGuard.needsPunctuation(text)) {
            _uiState.update { it.copy(statusMessage = "Adding punctuation...") }
            text = addPunctuation(text, settings) ?: text
        }
        return if (style == WritingStyle.EXACT) {
            text
        } else {
            LocalTranscriptCleaner.clean(text, settings.customVocabulary, fromChunkedStream)
        }
    }

    /** Punctuation only: the answer is used only if every word is unchanged. Null keeps the original. */
    private suspend fun addPunctuation(text: String, settings: FlowSettings): String? {
        val brain = settings.polishBrain
        val choices = buildList {
            brain.preferredVendor?.let { add(it to brain.modelId) }
            add(ApiVendor.GOOGLE_AI_STUDIO to PolishAndOpenAiClient.GEMINI_POLISH_CASCADE[0])
            add(ApiVendor.GOOGLE_AI_STUDIO to PolishAndOpenAiClient.GEMINI_POLISH_CASCADE[1])
            add(ApiVendor.COHERE to CohereTextModel.COMMAND_R7B_LIGHT.modelId)
            add(ApiVendor.OPENROUTER to null)
            add(ApiVendor.OPENAI_COMPATIBLE to null)
        }.distinct()
        val budgetMs = (5_000L + FinalAccuracySelector.countWords(text) * 5L).coerceAtMost(15_000L)
        val job = scope.async {
            for ((vendor, model) in choices) {
                for (resolution in keyVault.resolveKeySequence(KeyCapability.AI_POLISH, vendor)) {
                    if (!isActive) return@async null
                    val key = resolution.entry
                    quotaTracker?.recordCall(vendor)
                    val result = punctuationClient.polishTranscript(
                        rawTranscript = text,
                        persona = DictationPersona.VERBATIM,
                        targetAppName = null,
                        customVocabulary = emptyList(),
                        key = key,
                        modelOverride = model,
                        systemPromptOverride = PunctuationGuard.SYSTEM_PROMPT,
                    )
                    when (result) {
                        is CloudCallResult.Success -> {
                            keyVault.recordSuccess(key.id)
                            return@async PunctuationGuard.accept(text, result.text)
                        }
                        is CloudCallResult.Failure -> if (result.httpStatus > 0) {
                            keyVault.recordFailure(key.id, result.httpStatus, result.message, result.retryAfterMs)
                        }
                    }
                }
            }
            null
        }
        val punctuated = withTimeoutOrNull(budgetMs) { job.await() }
        job.cancel()
        return punctuated
    }

    /**
     * Traverses ALL configured keys (e.g., all 6 Google AI Studio keys) AND high-quota model cascade
     * (`gemini-3.5-flash-lite` -> `gemini-3.1-flash-lite` -> `gemma-4-26b-a4b-it`) before falling back
     * to Cohere v2 Chat and other configured services.
     */
    private fun runPolishCascade(
        rawTranscript: String,
        persona: DictationPersona,
        targetAppName: String?,
        settings: FlowSettings,
        fromChunkedStream: Boolean,
    ): CloudCallResult {
        val brain = settings.polishBrain
        if (brain == PolishBrainChoice.OFF) {
            return CloudCallResult.Success(rawTranscript, EngineTag.GEMINI_POLISH, "Off")
        }
        if (brain == PolishBrainChoice.LOCAL_CLEAN) {
            val cleaned = LocalTranscriptCleaner.clean(rawTranscript, settings.customVocabulary, fromChunkedStream)
            return CloudCallResult.Success(cleaned, EngineTag.LOCAL_CLEAN_POLISH, "On-device")
        }

        var lastFailure = CloudCallResult.Failure("Add a Google AI Studio or Cohere key to polish text.")

        // 1. User picked an explicit vendor/model brain — try all keys for that vendor first.
        if (brain != PolishBrainChoice.AUTO && brain.preferredVendor != null) {
            val vendor = brain.preferredVendor
            val keys = keyVault.resolveKeySequence(KeyCapability.AI_POLISH, vendor)
            for (resKey in keys) {
                quotaTracker?.recordCall(resKey.entry.vendor)
                val r = invokePolish(rawTranscript, persona, targetAppName, settings.customVocabulary, resKey.entry, brain.modelId, fromChunkedStream)
                if (r is CloudCallResult.Success) {
                    keyVault.recordSuccess(resKey.entry.id)
                    return r
                }
                if (r is CloudCallResult.Failure) {
                    if (r.httpStatus > 0) keyVault.recordFailure(resKey.entry.id, r.httpStatus, r.message, r.retryAfterMs)
                    lastFailure = r
                }
            }
        }

        // 2. AUTO / fallback: cascade Google high-quota models across ALL 6 Google keys!
        val googleKeys = keyVault.resolveKeySequence(KeyCapability.AI_POLISH, ApiVendor.GOOGLE_AI_STUDIO)
        if (googleKeys.isNotEmpty()) {
            for (modelId in PolishAndOpenAiClient.GEMINI_POLISH_CASCADE) {
                for (resKey in googleKeys) {
                    quotaTracker?.recordCall(ApiVendor.GOOGLE_AI_STUDIO)
                    val r = polishClient.polishTranscript(
                        rawTranscript = rawTranscript,
                        persona = persona,
                        targetAppName = targetAppName,
                        customVocabulary = settings.customVocabulary,
                        key = resKey.entry,
                        modelOverride = modelId,
                        fromChunkedStream = fromChunkedStream,
                    )
                    if (r is CloudCallResult.Success) {
                        keyVault.recordSuccess(resKey.entry.id)
                        return r
                    }
                    if (r is CloudCallResult.Failure) {
                        if (r.httpStatus > 0) keyVault.recordFailure(resKey.entry.id, r.httpStatus, r.message, r.retryAfterMs)
                        lastFailure = r
                    }
                }
            }
        }

        // 3. Fallback to Cohere v2 Chat -> OpenRouter -> OpenAI-Compatible.
        val cohereKeys = keyVault.resolveKeySequence(KeyCapability.AI_POLISH, ApiVendor.COHERE)
        for (resKey in cohereKeys) {
            quotaTracker?.recordCall(ApiVendor.COHERE)
            val r = cohereChatClient.polishTranscript(
                rawTranscript = rawTranscript,
                persona = persona,
                targetAppName = targetAppName,
                customVocabulary = settings.customVocabulary,
                key = resKey.entry,
                model = settings.cohereTextModel,
                fromChunkedStream = fromChunkedStream,
            )
            if (r is CloudCallResult.Success) {
                keyVault.recordSuccess(resKey.entry.id)
                return r
            }
            if (r is CloudCallResult.Failure) {
                if (r.httpStatus > 0) keyVault.recordFailure(resKey.entry.id, r.httpStatus, r.message, r.retryAfterMs)
                lastFailure = r
            }
        }

        for (vendor in listOf(ApiVendor.OPENROUTER, ApiVendor.OPENAI_COMPATIBLE)) {
            val keys = keyVault.resolveKeySequence(KeyCapability.AI_POLISH, vendor)
            for (resKey in keys) {
                quotaTracker?.recordCall(vendor)
                val r = polishClient.polishTranscript(
                    rawTranscript = rawTranscript,
                    persona = persona,
                    targetAppName = targetAppName,
                    customVocabulary = settings.customVocabulary,
                    key = resKey.entry,
                    fromChunkedStream = fromChunkedStream,
                )
                if (r is CloudCallResult.Success) {
                    keyVault.recordSuccess(resKey.entry.id)
                    return r
                }
                if (r is CloudCallResult.Failure) {
                    if (r.httpStatus > 0) keyVault.recordFailure(resKey.entry.id, r.httpStatus, r.message, r.retryAfterMs)
                    lastFailure = r
                }
            }
        }

        return lastFailure
    }

    private fun invokePolish(
        rawTranscript: String,
        persona: DictationPersona,
        targetAppName: String?,
        vocab: List<String>,
        key: ApiKeyEntry,
        modelId: String?,
        fromChunkedStream: Boolean,
    ): CloudCallResult = when (key.vendor) {
        ApiVendor.COHERE -> {
            val cohereModel = CohereTextModel.entries.firstOrNull { it.modelId == modelId }
                ?: settingsStore.current.cohereTextModel
            cohereChatClient.polishTranscript(rawTranscript, persona, targetAppName, vocab, key, cohereModel, fromChunkedStream)
        }
        else -> polishClient.polishTranscript(rawTranscript, persona, targetAppName, vocab, key, modelId, fromChunkedStream)
    }

    private fun buildCaptureSource(settings: FlowSettings): AudioCaptureSource {
        if (settings.audioSource == me.kavishdevar.librepods.flow.asr.model.AudioSourceKind.AIRPODS_NATIVE_AAC_ELD) {
            val bridge = FlowHostBridge.airPodsMicBridge
            if (bridge != null && bridge.isAirPodsConnected()) {
                var externalSource: ExternalPcmCaptureSource? = null
                externalSource = ExternalPcmCaptureSource(
                    kind = me.kavishdevar.librepods.flow.asr.model.AudioSourceKind.AIRPODS_NATIVE_AAC_ELD,
                    onStartStream = {
                        bridge.startNativeMic { pcm, rate, ch -> externalSource?.pushPcm(pcm, rate, ch) }
                    },
                    onStopStream = { bridge.stopNativeMic() },
                )
                return externalSource
            }
        }
        val effectiveKind = if (settings.audioSource == me.kavishdevar.librepods.flow.asr.model.AudioSourceKind.SYSTEM_DEFAULT) {
            me.kavishdevar.librepods.flow.asr.model.AudioSourceKind.SYSTEM_DEFAULT
        } else {
            me.kavishdevar.librepods.flow.asr.model.AudioSourceKind.BUILT_IN_MIC
        }
        return BuiltInMicCaptureSource(
            context = context,
            kind = effectiveKind,
            useUnprocessed = settings.useUnprocessedAudio,
        )
    }

    private suspend fun deliverTranscript(session: DictationSession, settings: FlowSettings) {
        val text = session.bestText
        val outcome = withContext(Dispatchers.Main) { deliverTextNow(text, settings) }
        val appLabel = session.targetAppName?.let { " into $it" }.orEmpty()
        when (outcome) {
            PasteOutcome.INSERTED -> {
                _uiState.update {
                    it.copy(
                        phase = FlowPhase.INSERTED,
                        lastDeliveredText = text,
                        winningEngine = session.winningEngine,
                        activeKeyLabel = session.keyLabelUsed,
                        statusMessage = "Inserted$appLabel",
                    )
                }
                scheduleAutoReset(2_000L)
            }
            PasteOutcome.COPIED_ARTIFACT_MODE -> {
                _uiState.update {
                    it.copy(
                        phase = FlowPhase.READY_TO_PASTE,
                        lastDeliveredText = text,
                        winningEngine = session.winningEngine,
                        activeKeyLabel = session.keyLabelUsed,
                        statusMessage = "Ready to paste · Tap or Copy",
                    )
                }
                scheduleAutoReset(12_000L)
            }
            PasteOutcome.COPIED_ONLY -> {
                _uiState.update {
                    it.copy(
                        phase = FlowPhase.READY_TO_PASTE,
                        lastDeliveredText = text,
                        winningEngine = session.winningEngine,
                        activeKeyLabel = session.keyLabelUsed,
                        statusMessage = "Copied to clipboard",
                    )
                }
                scheduleAutoReset(6_000L)
            }
        }
    }

    private fun deliverTextNow(text: String, settings: FlowSettings): PasteOutcome {
        val pasteFn = FlowHostBridge.pasteIntoFocusedField
        if (settings.autoPasteEnabled && pasteFn != null) {
            return pasteFn.invoke(text, settings.keepOnClipboardAfterPaste)
        }
        FlowHostBridge.copyToClipboard(context, text)
        return PasteOutcome.COPIED_ONLY
    }

    private fun scheduleAutoReset(delayMs: Long) {
        autoResetJob?.cancel()
        autoResetJob = scope.launch {
            delay(delayMs)
            if (!recordingActive.get()) {
                _uiState.update {
                    if (it.phase == FlowPhase.INSERTED ||
                        it.phase == FlowPhase.READY_TO_PASTE ||
                        it.phase == FlowPhase.SAVED_OFFLINE ||
                        it.phase == FlowPhase.ERROR
                    ) {
                        it.copy(phase = FlowPhase.IDLE, statusMessage = null, liveTickerWords = "", liveTickerTemporarilyHidden = false)
                    } else it
                }
            }
        }
    }

    private fun isOnline(): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
        val net = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    private fun buildRecoveryHint(settings: FlowSettings): String = when {
        settings.executionMode == ExecutionMode.LOCAL_ONLY && !modelManager.isInstalled(settings.activeLocalModel) ->
            "Audio saved safely. Install Cohere Transcribe 2.0 Nano (284 MB) in On-Device Models, or tap Re-transcribe with cloud."
        settings.executionMode == ExecutionMode.LOCAL_ONLY ->
            "Audio saved safely. Tap Re-transcribe to retry on-device Cohere Nano or cloud."
        !isOnline() ->
            "Phone was offline — audio saved safely on disk. Tap Re-transcribe once back online or with Local Nano."
        keyVault.current.keys.none { it.enabled } ->
            "Audio saved safely on disk. Add a Google AI Studio or Cohere API key in Key Vault, then tap Re-transcribe."
        else ->
            "Transcription did not complete — audio saved safely on disk. Tap Re-transcribe to retry."
    }

    private companion object {
        const val TAG = "FlowController"
    }
}
