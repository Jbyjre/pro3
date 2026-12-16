package me.kavishdevar.librepods.flow.dictation.controller

import android.content.Context
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.flow.asr.arbiter.AndroidDevicePressureProbe
import me.kavishdevar.librepods.flow.asr.arbiter.DevicePressureProbe
import me.kavishdevar.librepods.flow.asr.arbiter.SingleEmissionArbiter
import me.kavishdevar.librepods.flow.asr.arbiter.TranscriptCandidate
import me.kavishdevar.librepods.flow.asr.audio.AudioCaptureSource
import me.kavishdevar.librepods.flow.asr.audio.BuiltInMicCaptureSource
import me.kavishdevar.librepods.flow.asr.audio.ExternalPcmCaptureSource
import me.kavishdevar.librepods.flow.asr.audio.PcmFanOutBus
import me.kavishdevar.librepods.flow.asr.audio.WaveformSnapshot
import me.kavishdevar.librepods.flow.asr.engine.CloudCallResult
import me.kavishdevar.librepods.flow.asr.engine.GeminiBatchTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveConfig
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GroqAndOpenAiClient
import me.kavishdevar.librepods.flow.asr.local.EnergyVadChunker
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.local.LocalRuntimeRegistry
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import me.kavishdevar.librepods.flow.asr.model.PersonaResolver
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.asr.storage.AppendOnlyWavWriter
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.asr.storage.SqliteFlowSessionStore
import me.kavishdevar.librepods.flow.asr.storage.WavHeaderRepair
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.bridge.PasteOutcome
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

data class FlowUiState(
    val phase: FlowPhase = FlowPhase.IDLE,
    val activeSessionId: Long? = null,
    val elapsedMs: Long = 0L,
    val liveInterimText: String = "",
    val liveFinalizedText: String = "",
    val lastDeliveredText: String = "",
    val activeMode: ExecutionMode = ExecutionMode.CLOUD_PRIMARY,
    val effectiveModeNote: String? = null,
    val activePersona: DictationPersona = DictationPersona.CLAUDE_PROMPT,
    val targetPackage: String? = null,
    val targetAppName: String? = null,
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
 * Singleton hub owning Flow's durable stores, encrypted vault, model manager, and runtime controller.
 */
class FlowEngineHub private constructor(private val appContext: Context) {
    val settingsStore = FlowSettingsStore(appContext)
    val sessionStore = SqliteFlowSessionStore(appContext)
    val keyVault = FlowKeyVault(appContext)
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
    )

    init {
        // Recover any interrupted WAV recordings off the main thread immediately at startup.
        Thread({
            runCatching { sessionStore.recoverInterruptedSessions() }
            runCatching { sessionStore.refresh() }
            runCatching { modelManager.refresh() }
        }, "flow-startup-recovery").apply { isDaemon = true }.start()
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
 * Coordinates single-capture PCM fan-out, append-only zero-loss WAV recording, Gemini Live / Local `:asr`
 * streaming, Single-Emission Dual-Engine Racing, context-aware AI sharpening, and cursor-safe delivery.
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
    private val groqClient: GroqAndOpenAiClient = GroqAndOpenAiClient(),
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
    private var activeArbiter: SingleEmissionArbiter? = null
    private var activeCloudKey: ApiKeyEntry? = null
    private var activeAudioFile: File? = null
    private var startedElapsedRealtime: Long = 0L

    private var timerJob: Job? = null
    private var waveformJob: Job? = null
    private var diskJob: Job? = null
    private var cloudJob: Job? = null
    private var cloudUpdatesJob: Job? = null
    private var localJob: Job? = null
    private var autoResetJob: Job? = null
    private var localChunksAccumulated = mutableListOf<String>()

    private var mediaPlayer: MediaPlayer? = null

    /**
     * Starts a decoupled cross-app dictation session. Safe to invoke from `FlowDictationService`
     * (after WIU `startForeground`) or in-app.
     */
    fun startRecording(): Boolean {
        if (!recordingActive.compareAndSet(false, true)) return true
        autoResetJob?.cancel()
        stopAudioPlayback()

        val settings = settingsStore.current
        val targetPkg = FlowHostBridge.targetPackage.value
        val targetApp = FlowHostBridge.targetAppName.value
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

        // Start disk writer BEFORE starting microphone so zero milliseconds of audio are ever lost.
        val diskChannel = bus.subscribe(capacity = 512, dropOldest = false)
        diskJob = scope.launch {
            for (frame in diskChannel) {
                wavWriter.append(frame.pcm16Le)
            }
        }

        val started = capture.start { pcmChunk ->
            bus.publish(pcmChunk)
        }
        if (!started) {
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
            startedElapsedRealtime = startedAt
            localChunksAccumulated = mutableListOf()
        }

        _uiState.value = FlowUiState(
            phase = FlowPhase.LISTENING,
            activeSessionId = session.id,
            elapsedMs = 0L,
            activeMode = effectiveMode,
            effectiveModeNote = modeNote,
            activePersona = resolvedPersona,
            targetPackage = targetPkg,
            targetAppName = targetApp,
            privacyLockActive = effectiveMode == ExecutionMode.LOCAL_ONLY,
            statusMessage = modeNote,
        )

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

        // Launch Cloud Live streaming if online & permitted by mode.
        val online = isOnline()
        val wantCloud = effectiveMode == ExecutionMode.CLOUD_PRIMARY || effectiveMode == ExecutionMode.DUAL_RACE
        val wantLocal = effectiveMode == ExecutionMode.LOCAL_ONLY || effectiveMode == ExecutionMode.DUAL_RACE ||
            (effectiveMode == ExecutionMode.CLOUD_PRIMARY && !online)

        if (wantCloud && online) {
            val resolvedKey = keyVault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)
            if (resolvedKey != null) {
                activeCloudKey = resolvedKey.entry
                _uiState.update { it.copy(activeKeyLabel = resolvedKey.entry.label) }
                startCloudStreaming(bus, settings, resolvedKey.entry)
            } else {
                _uiState.update {
                    it.copy(statusMessage = "Recording safely to disk · Add a Google AI Studio or Groq key in Flow to transcribe.")
                }
            }
        } else if (wantCloud && !online) {
            _uiState.update {
                it.copy(statusMessage = "Offline — recording safely to disk for recovery.")
            }
        }

        if (wantLocal) {
            startLocalStreaming(bus, settings)
        }

        return true
    }

    /** Toggles Privacy Lock (`LOCAL_ONLY`) for subsequent recordings (or updates settings cleanly). */
    fun togglePrivacyLock() {
        val next = if (settingsStore.current.executionMode == ExecutionMode.LOCAL_ONLY) {
            ExecutionMode.CLOUD_PRIMARY
        } else {
            ExecutionMode.LOCAL_ONLY
        }
        settingsStore.update { it.copy(executionMode = next) }
        _uiState.update { it.copy(privacyLockActive = next == ExecutionMode.LOCAL_ONLY, activeMode = next) }
    }

    /**
     * Stops recording cleanly, flushes append-only disk audio, resolves the single winning transcript
     * through [SingleEmissionArbiter], sharpens contextually, and inserts or stages to clipboard.
     */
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
            val arbiter: SingleEmissionArbiter?
            val cloudKey: ApiKeyEntry?
            val settings = settingsStore.current

            synchronized(transitionLock) {
                capture = activeCapture.also { activeCapture = null }
                bus = activeBus.also { activeBus = null }
                wavWriter = activeWavWriter.also { activeWavWriter = null }
                session = activeSession.also { activeSession = null }
                audioFile = activeAudioFile.also { activeAudioFile = null }
                geminiLive = activeGeminiLive.also { activeGeminiLive = null }
                arbiter = activeArbiter.also { activeArbiter = null }
                cloudKey = activeCloudKey.also { activeCloudKey = null }
            }

            _uiState.update {
                it.copy(
                    phase = FlowPhase.POLISHING,
                    waveform = WaveformSnapshot(),
                    statusMessage = "Finishing transcript...",
                )
            }

            // 1. Stop microphone & close PCM fan-out so disk writer drains every remaining byte.
            runCatching { capture?.stop() }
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

            // 2. Finalize streaming engines concurrently into the Single-Emission Arbiter.
            //    Do NOT block resolveRace() on a lagging engine so the configured grace window works in real time.
            val cloudJobFinalize = scope.launch {
                if (geminiLive != null) {
                    val liveText = runCatching { geminiLive.finishAndAwaitFinal() }.getOrDefault("")
                    cloudUpdatesJob?.cancel()
                    val lastUpdate = geminiLive.updates.value
                    val liveHttpStatus = lastUpdate.httpStatus
                    if (liveHttpStatus != null && cloudKey != null && liveText.isBlank()) {
                        keyVault.recordFailure(cloudKey.id, liveHttpStatus, lastUpdate.error ?: "Live error")
                    }
                    if (liveText.isNotBlank()) {
                        cloudKey?.let { keyVault.recordSuccess(it.id) }
                        val cand = TranscriptCandidate(
                            sessionId = session.id,
                            engine = EngineTag.GEMINI_LIVE_1,
                            isCloud = true,
                            text = liveText,
                            keyLabel = cloudKey?.label,
                        )
                        val submitted = arbiter.submit(cand)
                        if (!submitted && arbiter.hasEmitted) {
                            // Cloud finished after Local already won the race: save silently as Recovery alternate, never re-emit.
                            saveLateAlternate(session.id, cand)
                        }
                    } else {
                        arbiter.markFailed(isCloud = true)
                    }
                } else {
                    arbiter.markFailed(isCloud = true)
                }
            }

            val localJobFinalize = scope.launch {
                val localText = localChunksAccumulated.joinToString(" ").trim()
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
                    if (!submitted && arbiter.hasEmitted) {
                        saveLateAlternate(session.id, cand)
                    }
                } else {
                    arbiter.markFailed(isCloud = false)
                }
            }

            var decision = arbiter.resolveRace(totalTimeoutMs = 5_000L)
            if (decision == null) {
                cloudJobFinalize.cancel()
                localJobFinalize.cancel()
            }

            // 3. Automatic zero-loss cloud batch fallback if streaming missed/dropped and we're not in Privacy Lock.
            if (decision == null &&
                session.executionMode != ExecutionMode.LOCAL_ONLY &&
                inspected.valid &&
                isOnline()
            ) {
                _uiState.update { it.copy(statusMessage = "Running recovery transcription...") }
                val batchResult = runCloudBatchTranscription(audioFile, settings)
                if (batchResult is CloudCallResult.Success) {
                    val fallbackCandidate = TranscriptCandidate(
                        sessionId = session.id,
                        engine = batchResult.engine,
                        isCloud = true,
                        text = batchResult.text,
                        keyLabel = batchResult.keyLabel,
                    )
                    arbiter.submit(fallbackCandidate)
                    decision = arbiter.resolveRace(totalTimeoutMs = 500L)
                }
            }

            // 4. If nothing could transcribe (e.g., offline without native local .so or no API key),
            //    keep the WAV safely in the Recovery Drawer — NEVER lose a ramble!
            if (decision == null) {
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

            // 5. Optional context-aware post-polish pass (skipped if Gemini SMART already polished for raw/default,
            //    or applied when user enabled post-polish and a polish key is available).
            val rawWinner = decision.winner.text.trim()
            var finalPolished = rawWinner
            if (settings.postPolishEnabled &&
                session.persona != DictationPersona.VERBATIM &&
                session.executionMode != ExecutionMode.LOCAL_ONLY &&
                isOnline()
            ) {
                val needExtraPolish = decision.winner.engine != EngineTag.GEMINI_LIVE_1 ||
                    !settings.smartModeEnabled ||
                    session.persona == DictationPersona.CLAUDE_PROMPT ||
                    session.persona == DictationPersona.STRUCTURED_NOTES
                if (needExtraPolish) {
                    val polishKey = resolvePolishKey()
                    if (polishKey != null) {
                        _uiState.update { it.copy(statusMessage = "Sharpening for ${session.persona.shortLabel}...") }
                        when (val polished = groqClient.polishTranscript(
                            rawTranscript = rawWinner,
                            persona = session.persona,
                            targetAppName = session.targetAppName,
                            customVocabulary = settings.customVocabulary,
                            key = polishKey,
                        )) {
                            is CloudCallResult.Success -> {
                                keyVault.recordSuccess(polishKey.id)
                                finalPolished = polished.text
                            }
                            is CloudCallResult.Failure -> {
                                if (polished.httpStatus > 0) {
                                    keyVault.recordFailure(polishKey.id, polished.httpStatus, polished.message, polished.retryAfterMs)
                                }
                            }
                        }
                    }
                }
            }

            val completed = session.copy(
                updatedAtMs = System.currentTimeMillis(),
                durationMs = elapsedMs,
                audioBytes = inspected.dataBytes,
                status = SessionStatus.COMPLETED,
                rawTranscript = rawWinner,
                polishedTranscript = finalPolished,
                alternateTranscript = decision.alternate?.text,
                winningEngine = decision.winner.engine,
                alternateEngine = decision.alternate?.engine,
                keyLabelUsed = decision.winner.keyLabel,
                errorMessage = null,
                waveformPeaks = inspected.peaks,
            )
            sessionStore.update(completed)

            // 6. Deliver strictly ONCE via cursor-safe paste or Artifact clipboard fallback.
            deliverTranscript(completed, settings)
            onFinished()
        }
    }

    /** Cancels an active recording cleanly; preserves audio >1 s as Needs Recovery so nothing is accidentally lost. */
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
                activeArbiter = null
                activeCloudKey = null
            }

            runCatching { capture?.stop() }
            runCatching { bus?.closeAll() }
            runCatching { geminiLive?.close() }
            timerJob?.cancelAndJoin()
            waveformJob?.cancelAndJoin()
            cloudUpdatesJob?.cancel()
            runCatching { diskJob?.join() }
            runCatching { wavWriter?.close() }

            if (session != null && audioFile != null) {
                val inspected = WavHeaderRepair.repairAndInspect(audioFile)
                if (inspected.valid && inspected.durationMs >= 1_200L) {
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
                    waveform = WaveformSnapshot(),
                    statusMessage = null,
                )
            }
            onFinished()
        }
    }

    /** Copies the last ready transcript again or attempts a 1-tap paste from Artifact Mode. */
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
            _uiState.update { it.copy(phase = FlowPhase.IDLE, statusMessage = null) }
        }
    }

    /** Re-transcribes a saved recording from disk using Gemini Transcribe 1, Groq Whisper, or Local `:asr`. */
    fun reTranscribeSession(sessionId: Long, preferredVendor: ApiVendor?) {
        scope.launch {
            val session = sessionStore.getById(sessionId) ?: return@launch
            val file = File(session.audioPath)
            if (!file.exists()) return@launch
            _uiState.update { it.copy(busySessionId = sessionId, statusMessage = "Re-transcribing...") }
            val settings = settingsStore.current

            val result: CloudCallResult = if (preferredVendor == null) {
                // Local on-device re-transcription via isolated :asr process.
                val pcmBytes = runCatching {
                    val all = file.readBytes()
                    if (all.size > 44) all.copyOfRange(44, all.size) else ByteArray(0)
                }.getOrDefault(ByteArray(0))
                val res = localAsrClient.transcribeChunk(
                    pcm16Le = pcmBytes,
                    model = settings.activeLocalModel,
                    threads = settings.localThreadCount,
                    idleUnloadSeconds = settings.localIdleUnloadSeconds,
                )
                val localText = res.text
                if (!localText.isNullOrBlank()) {
                    val tag = if (settings.activeLocalModel == LocalModelKind.PARAKEET_TDT_06B) {
                        EngineTag.LOCAL_PARAKEET_TDT
                    } else {
                        EngineTag.LOCAL_COHERE_NANO
                    }
                    CloudCallResult.Success(localText, tag, "On-device")
                } else {
                    CloudCallResult.Failure(res.error ?: "Local engine unavailable")
                }
            } else {
                runCloudBatchTranscription(file, settings, forcedVendor = preferredVendor)
            }

            when (result) {
                is CloudCallResult.Success -> {
                    val updated = session.copy(
                        updatedAtMs = System.currentTimeMillis(),
                        status = SessionStatus.COMPLETED,
                        rawTranscript = result.text,
                        polishedTranscript = result.text,
                        winningEngine = result.engine,
                        keyLabelUsed = result.keyLabel,
                        errorMessage = null,
                    )
                    sessionStore.update(updated)
                    FlowHostBridge.copyToClipboard(context, result.text)
                    _uiState.update {
                        it.copy(
                            busySessionId = null,
                            lastDeliveredText = result.text,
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

    /** Re-polishes an existing session transcript into a different persona (Prompt / Chat / Email / Notes / Raw). */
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

            val key = resolvePolishKey()
            if (key == null) {
                _uiState.update { it.copy(statusMessage = "Add a Groq, Gemini, or OpenAI key in Vault to re-polish.") }
                return@launch
            }
            _uiState.update { it.copy(busySessionId = sessionId, statusMessage = "Sharpening as ${persona.shortLabel}...") }
            val result = groqClient.polishTranscript(
                rawTranscript = sourceText,
                persona = persona,
                targetAppName = session.targetAppName,
                customVocabulary = settingsStore.current.customVocabulary,
                key = key,
            )
            when (result) {
                is CloudCallResult.Success -> {
                    keyVault.recordSuccess(key.id)
                    val updated = session.copy(
                        updatedAtMs = System.currentTimeMillis(),
                        persona = persona,
                        polishedTranscript = result.text,
                        keyLabelUsed = result.keyLabel,
                    )
                    sessionStore.update(updated)
                    FlowHostBridge.copyToClipboard(context, result.text)
                    _uiState.update {
                        it.copy(
                            busySessionId = null,
                            lastDeliveredText = result.text,
                            statusMessage = "Polished as ${persona.shortLabel} · Copied",
                        )
                    }
                }
                is CloudCallResult.Failure -> {
                    if (result.httpStatus > 0) {
                        keyVault.recordFailure(key.id, result.httpStatus, result.message, result.retryAfterMs)
                    }
                    _uiState.update { it.copy(busySessionId = null, statusMessage = result.message) }
                }
            }
        }
    }

    /** Swaps the dual-engine alternate candidate into the primary transcript and copies it. */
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

    /** Plays or stops the saved WAV audio for [sessionId] inside the Recovery Drawer. */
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

    private fun buildCaptureSource(settings: FlowSettings): AudioCaptureSource {
        if (settings.audioSource == AudioSourceKind.AIRPODS_NATIVE_AAC_ELD) {
            val bridge = FlowHostBridge.airPodsMicBridge
            if (bridge != null && bridge.isAirPodsConnected()) {
                var externalSource: ExternalPcmCaptureSource? = null
                externalSource = ExternalPcmCaptureSource(
                    kind = AudioSourceKind.AIRPODS_NATIVE_AAC_ELD,
                    onStartStream = {
                        bridge.startNativeMic { pcm, rate, ch ->
                            externalSource?.pushPcm(pcm, rate, ch)
                        }
                    },
                    onStopStream = { bridge.stopNativeMic() },
                )
                return externalSource
            }
        }
        val effectiveKind = if (settings.audioSource == AudioSourceKind.SYSTEM_DEFAULT) {
            AudioSourceKind.SYSTEM_DEFAULT
        } else {
            AudioSourceKind.BUILT_IN_MIC
        }
        return BuiltInMicCaptureSource(
            context = context,
            kind = effectiveKind,
            useUnprocessed = settings.useUnprocessedAudio,
        )
    }

    private fun startCloudStreaming(bus: PcmFanOutBus, settings: FlowSettings, key: ApiKeyEntry) {
        val client = GeminiLiveTranscribeClient(
            config = GeminiLiveConfig(
                apiKey = key.secret,
                smartMode = settings.smartModeEnabled,
                customVocabulary = settings.customVocabulary,
                silenceDurationMs = settings.silenceDurationMs,
                // Strict ZDR invariant: disable server-side session resumption whenever ZDR is marked on this key.
                allowSessionResumption = !key.zdrEnabled,
            )
        )
        activeGeminiLive = client
        client.start()

        cloudUpdatesJob = scope.launch {
            client.updates.collect { u ->
                _uiState.update { state ->
                    if (!state.isActiveRecording) state
                    else state.copy(
                        liveInterimText = u.interimText,
                        liveFinalizedText = u.finalizedText,
                        statusMessage = when {
                            u.reconnecting -> "Reconnecting session seamlessly..."
                            u.error != null -> "Cloud paused (${u.error}) · Audio safe on disk"
                            else -> state.effectiveModeNote
                        },
                    )
                }
            }
        }

        val cloudChannel = bus.subscribe(capacity = 256, dropOldest = false)
        cloudJob = scope.launch {
            for (frame in cloudChannel) {
                client.sendPcmChunk(frame.pcm16Le)
            }
        }
    }

    private fun startLocalStreaming(bus: PcmFanOutBus, settings: FlowSettings) {
        val model = settings.activeLocalModel
        val chunker = EnergyVadChunker(maxChunkMs = model.maxChunkSeconds * 1_000)
        val localChannel = bus.subscribe(capacity = 256, dropOldest = false)
        localJob = scope.launch {
            for (frame in localChannel) {
                val readyChunk = chunker.feed(frame.pcm16Le) ?: continue
                processLocalVadChunk(readyChunk, settings)
            }
            chunker.flush()?.let { tail ->
                processLocalVadChunk(tail, settings)
            }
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
        )
        val localText = res.text
        if (!localText.isNullOrBlank()) {
            localChunksAccumulated.add(localText.trim())
            val joined = localChunksAccumulated.joinToString(" ")
            _uiState.update { state ->
                if (state.isActiveRecording && state.liveFinalizedText.isBlank()) {
                    state.copy(liveFinalizedText = joined)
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
    ): CloudCallResult {
        val tryOrder = if (forcedVendor != null) {
            listOf(forcedVendor)
        } else {
            listOf(ApiVendor.GOOGLE_AI_STUDIO, ApiVendor.GROQ, ApiVendor.OPENAI_COMPATIBLE)
        }
        var lastFailure: CloudCallResult.Failure = CloudCallResult.Failure("No cloud API key configured in Vault.")
        for (vendor in tryOrder) {
            val triedKeyIds = mutableSetOf<String>()
            repeat(2) {
                val resolution = keyVault.resolveKey(KeyCapability.BATCH_RECOVERY, vendor) ?: return@repeat
                val key = resolution.entry
                if (!triedKeyIds.add(key.id)) return@repeat
                val res = when (vendor) {
                    ApiVendor.GOOGLE_AI_STUDIO -> geminiBatchClient.transcribeFile(
                        audioFile = audioFile,
                        key = key,
                        smartMode = settings.smartModeEnabled,
                        customVocabulary = settings.customVocabulary,
                    )
                    ApiVendor.GROQ, ApiVendor.OPENAI_COMPATIBLE, ApiVendor.COHERE -> groqClient.transcribeWav(
                        audioFile = audioFile,
                        key = key,
                        customVocabulary = settings.customVocabulary,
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

    private fun resolvePolishKey(): ApiKeyEntry? {
        keyVault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.GROQ)?.let { return it.entry }
        keyVault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.GOOGLE_AI_STUDIO)?.let { return it.entry }
        keyVault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.OPENAI_COMPATIBLE)?.let { return it.entry }
        keyVault.resolveKey(KeyCapability.AI_POLISH, null)?.let { return it.entry }
        return null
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
                        it.copy(phase = FlowPhase.IDLE, statusMessage = null)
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
        settings.executionMode == ExecutionMode.LOCAL_ONLY ->
            "Audio saved safely. Local ONNX/GGML runtime is ready to attach — tap Re-transcribe to run on cloud when ready."
        !isOnline() ->
            "Phone was offline — audio saved safely on disk. Tap Re-transcribe once back online."
        keyVault.current.keys.none { it.enabled } ->
            "Audio saved safely on disk. Add a free Google AI Studio or Groq API key in Key Vault, then tap Re-transcribe."
        else ->
            "Cloud transcription did not complete — audio saved safely on disk. Tap Re-transcribe to retry."
    }

    private companion object {
        const val TAG = "FlowController"
    }
}
