package me.kavishdevar.librepods.flow.dictation.controller

import android.content.Context
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
import me.kavishdevar.librepods.flow.asr.engine.ChunkedTranscriptionPipeline
import me.kavishdevar.librepods.flow.asr.engine.CloudCallResult
import me.kavishdevar.librepods.flow.asr.engine.CohereChatPolishClient
import me.kavishdevar.librepods.flow.asr.engine.CohereTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiBatchTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveConfig
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.LiveWordTicker
import me.kavishdevar.librepods.flow.asr.engine.OpenRouterTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.PolishAndOpenAiClient
import me.kavishdevar.librepods.flow.asr.engine.PolishFidelityGuard
import me.kavishdevar.librepods.flow.asr.local.EnergyVadChunker
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.local.LocalRuntimeRegistry
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import me.kavishdevar.librepods.flow.asr.model.CohereSpeechModel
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

/**
 * Coordinates single-capture PCM fan-out, append-only zero-loss WAV recording,
 * Gemini Live (with multi-key handshake failover across all 6 Google keys),
 * 2-second rolling chunked pre-transcription (Cohere Power/Light, OpenRouter, Local Nano),
 * Single-Emission Dual-Engine Racing, fast LLM polish cascades, and cursor-safe delivery.
 *
 * Writing out a finished recording is [SpeechTranscriber]; tidying its words is [TranscriptFinisher];
 * the parts of the recording in progress are a [RecordingRun].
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
    /** Lets tests stand in for the microphone. */
    private val captureFactory: ((FlowSettings) -> AudioCaptureSource)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transitionLock = Any()
    private val recordingActive = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(FlowUiState())
    val uiState: StateFlow<FlowUiState> = _uiState.asStateFlow()

    private val transcriber = SpeechTranscriber(
        keyVault, modelManager, localAsrClient, quotaTracker,
        geminiBatchClient, cohereClient, openRouterClient, polishClient,
    )
    private val finisher = TranscriptFinisher(
        scope, keyVault, quotaTracker, polishClient, punctuationClient, cohereChatClient, ::isOnline,
    )

    /** The recording in progress, if any. */
    @Volatile private var current: RecordingRun? = null

    /** The newest recording started; only it may change what the screen shows. */
    @Volatile private var latestSessionId = 0L
    private var autoResetJob: Job? = null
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
            return failStart("Could not create recording file.")
        }

        val wavWriter = try {
            AppendOnlyWavWriter(audioFile)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed opening append-only WAV writer", t)
            return failStart("Could not open disk audio writer.")
        }

        val bus = PcmFanOutBus(whisperBoostEnabled = settings.whisperBoostEnabled)
        val capture = captureFactory?.invoke(settings) ?: buildCaptureSource(settings)

        // Start disk writer BEFORE microphone so zero milliseconds of audio are ever lost.
        val diskChannel = bus.subscribe(capacity = 512, dropOldest = false)
        val diskJob = scope.launch {
            for (frame in diskChannel) {
                wavWriter.append(frame.pcm16Le)
            }
        }

        if (settings.pauseMediaWhileDictating) synchronized(transitionLock) { audioFocus.pauseOtherSound() }
        val started = capture.start(
            onChunk = { pcmChunk -> bus.publish(pcmChunk) },
            onMeterSubframe = { subframe -> bus.publishMeterSample(subframe) },
        )
        if (!started) {
            audioFocus.release()
            bus.closeAll()
            wavWriter.close()
            sessionStore.delete(session.id)
            return failStart("Microphone could not start. Check Microphone permission.")
        }

        val startedAt = SystemClock.elapsedRealtime()
        val arbiter = SingleEmissionArbiter(
            sessionId = session.id,
            strategy = settings.racingStrategy,
            graceWindowMs = settings.graceWindowMs,
            audioDurationMsProvider = { (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1_000L) },
            heardSpeechProvider = { bus.heardSpeech },
        )
        val run = RecordingRun(session, audioFile, bus, wavWriter, arbiter, startedAt, capture)
        run.diskJob = diskJob
        synchronized(transitionLock) {
            latestSessionId = session.id
            current = run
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
                while (current === run && bus.totalAudioFrames == 0L) delay(20L)
            }
            updateFor(run) { if (it.phase == FlowPhase.STARTING) it.copy(phase = FlowPhase.LISTENING) else it }
        }

        run.waveformJob = scope.launch {
            bus.waveform.collect { snap ->
                updateFor(run) { if (it.isActiveRecording) it.copy(waveform = snap) else it }
            }
        }

        run.timerJob = scope.launch {
            while (isActive && current === run) {
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                updateFor(run) { if (it.isActiveRecording) it.copy(elapsedMs = elapsed) else it }
                delay(150L)
            }
        }

        run.micWatchdogJob = scope.launch { watchMicrophone(run, settings) }

        val online = isOnline()
        val provider = resolveEffectiveProvider(settings, online)
        run.provider = provider
        val wantCloud = effectiveMode != ExecutionMode.LOCAL_ONLY &&
            provider != SpeechProviderChoice.LOCAL_COHERE_NANO && online
        val wantLocal = effectiveMode == ExecutionMode.LOCAL_ONLY ||
            effectiveMode == ExecutionMode.DUAL_RACE ||
            provider == SpeechProviderChoice.LOCAL_COHERE_NANO ||
            (effectiveMode == ExecutionMode.CLOUD_PRIMARY && !online)

        if (wantCloud) {
            when (provider) {
                SpeechProviderChoice.GEMINI_LIVE -> {
                    val googleKeys = keyVault.resolveKeySequence(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)
                    if (googleKeys.isNotEmpty()) {
                        startGeminiLiveWithFailover(run, settings, googleKeys.map { it.entry })
                    } else {
                        updateFor(run) { it.copy(statusMessage = "Recording safely · Add an API key in Key Vault.") }
                    }
                }
                SpeechProviderChoice.COHERE_POWER,
                SpeechProviderChoice.COHERE_LIGHT,
                SpeechProviderChoice.OPENROUTER_COHERE_POWER,
                SpeechProviderChoice.OPENROUTER_COHERE_LIGHT -> {
                    startChunkedCloudStreaming(run, settings, provider)
                }
                else -> Unit
            }
        } else if (effectiveMode != ExecutionMode.LOCAL_ONLY && !online) {
            updateFor(run) {
                it.copy(statusMessage = "Offline — recording safely to disk for recovery / local Nano.")
            }
        }

        if (wantLocal) {
            startLocalStreaming(run, settings)
        }

        return true
    }

    private fun failStart(message: String): Boolean {
        recordingActive.set(false)
        _uiState.update { it.copy(phase = FlowPhase.ERROR, statusMessage = message) }
        // Without this the error stayed forever and the floating microphone button never came back.
        scheduleAutoReset(6_000L)
        return false
    }

    /** Falls back to the phone's microphone if AirPods send nothing, and warns if the microphone is muted. */
    private suspend fun watchMicrophone(run: RecordingRun, settings: FlowSettings) {
        val bus = run.bus
        if (run.capture.kind == AudioSourceKind.AIRPODS_NATIVE_AAC_ELD) {
            delay(950L)
            if (current === run && (bus.totalAudioFrames == 0L || bus.lastNonZeroFrameAtMs == 0L)) {
                Log.w(TAG, "AirPods native mic produced no usable audio in 950 ms; failing over to built-in mic")
                runCatching { run.capture.stop() }
                val fallback = BuiltInMicCaptureSource(
                    context = context,
                    kind = AudioSourceKind.BUILT_IN_MIC,
                    useUnprocessed = settings.useUnprocessedAudio,
                )
                val ok = fallback.start(
                    onChunk = { chunk -> bus.publish(chunk) },
                    onMeterSubframe = { subframe -> bus.publishMeterSample(subframe) },
                )
                if (ok && current === run) {
                    run.capture = fallback
                    updateFor(run) {
                        if (it.isActiveRecording) it.copy(statusMessage = "AirPods mic silent · Switched to phone mic") else it
                    }
                } else {
                    runCatching { fallback.stop() }
                }
            }
            delay(1_050L)
        } else {
            delay(2_000L)
        }
        if (current === run && bus.lastNonZeroFrameAtMs == 0L) {
            updateFor(run) {
                if (it.isActiveRecording) it.copy(statusMessage = "Mic seems muted · Check microphone access") else it
            }
        }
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
        val run = takeCurrentRun()
        if (run == null) {
            onFinished()
            return
        }
        scope.launch {
            val settings = settingsStore.current
            val session = run.session
            val audioFile = run.audioFile
            val arbiter = run.arbiter
            val provider = run.provider
            val geminiLive = run.geminiLive
            val chunkedCloud = run.chunkedCloud
            val chunkedLocal = run.chunkedLocal

            updateFor(run) {
                it.copy(
                    phase = FlowPhase.POLISHING,
                    waveform = WaveformSnapshot(),
                    statusMessage = "Finishing transcript...",
                )
            }

            // Hold capture open briefly so the trailing syllable spoken as Stop is tapped is never clipped.
            run.micWatchdogJob?.cancel()
            delay(350L)
            runCatching { run.capture.stop() }
            releaseAudioFocusIfIdle()
            runCatching { run.bus.closeAll() }
            run.timerJob?.cancelAndJoin()
            run.waveformJob?.cancelAndJoin()
            runCatching { run.diskJob?.join() }
            runCatching { run.wavWriter.close() }
            // A dead connection can leave a send stuck; the whole recording is on disk either way.
            withTimeoutOrNull(5_000L) { run.cloudJob?.join() }
            runCatching { run.localJob?.join() }

            val inspected = WavHeaderRepair.repairAndInspect(audioFile)
            val elapsedMs = inspected.durationMs.takeIf { it > 0L }
                ?: (SystemClock.elapsedRealtime() - run.startedAtMs).coerceAtLeast(0L)

            val partialFallback = java.util.concurrent.atomic.AtomicReference<Pair<String, EngineTag>?>(null)
            val heard = run.bus.heardSpeech
            val style = finisher.writingStyleFor(session.persona, settings)
            val onDevice = session.executionMode == ExecutionMode.LOCAL_ONLY ||
                provider == SpeechProviderChoice.LOCAL_COHERE_NANO

            // One pass over the complete recording hears every sentence in context, so it is more
            // accurate than live or 2-second pieces. It runs while those wrap up.
            val hasSound = inspected.valid && elapsedMs >= 400L && (inspected.peaks.maxOrNull() ?: 0f) >= 0.008f
            val wholeRecording: Deferred<CloudCallResult?>? = if (
                settings.finalAccuracyPassEnabled &&
                session.executionMode != ExecutionMode.DUAL_RACE &&
                hasSound &&
                (if (onDevice) transcriber.isOnDeviceReady(settings) else isOnline())
            ) {
                scope.async {
                    if (onDevice) {
                        transcriber.onDevice(audioFile, settings, style = style)
                    } else {
                        transcriber.cloud(audioFile, settings, style = style, preferred = provider)
                    }
                }
            } else {
                null
            }

            val cloudFinalizeJob = scope.launch {
                when {
                    geminiLive != null -> {
                        val liveText = runCatching { geminiLive.finishAndAwaitFinal() }.getOrDefault("")
                        run.cloudUpdatesJob?.cancel()
                        val lastUpdate = geminiLive.updates.value
                        val liveHttpStatus = lastUpdate.httpStatus
                        val cloudKey = run.cloudKey
                        if (liveHttpStatus != null && cloudKey != null && liveText.isBlank()) {
                            keyVault.recordFailure(cloudKey.id, liveHttpStatus, lastUpdate.error ?: "Live error")
                        }
                        if (liveText.isNotBlank() && TranscriptSanityGuard.isSuspiciouslyTruncated(liveText, elapsedMs)) {
                            Log.w(TAG, "Gemini Live output looks truncated for ${elapsedMs} ms audio; running full-WAV batch recovery")
                            partialFallback.set(liveText to EngineTag.GEMINI_LIVE_1)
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
                            partialFallback.set(stitched to (run.chunkedCloudEngine ?: EngineTag.COHERE_TRANSCRIBE_2))
                        }
                        if (stitched.isNotBlank() && !chunkedCloud.hasChunkFailures) {
                            val cand = TranscriptCandidate(
                                sessionId = session.id,
                                engine = run.chunkedCloudEngine ?: EngineTag.COHERE_TRANSCRIBE_2,
                                isCloud = true,
                                text = stitched,
                                keyLabel = run.cloudKey?.label,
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
                    else -> synchronized(run.localChunks) { run.localChunks.joinToString(" ") }.trim()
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
                updateFor(run) { it.copy(statusMessage = "Writing your words...") }
                val budgetMs = (12_000L + elapsedMs / 4L).coerceAtMost(60_000L)
                withTimeoutOrNull(budgetMs) { pass.await() } as? CloudCallResult.Success
            }
            wholeRecording?.cancel()

            val livePreview = (geminiLive?.updates?.value?.displayPreview ?: run.livePreview).trim()
            if (wholeResult != null &&
                FinalAccuracySelector.shouldPrefer(wholeResult.text, livePreview, elapsedMs, heard)
            ) {
                fromWholeRecording = true
                winningCandidate = TranscriptCandidate(
                    sessionId = session.id,
                    engine = wholeResult.engine,
                    isCloud = !onDevice,
                    text = wholeResult.text.trim(),
                    keyLabel = wholeResult.keyLabel,
                )
                if (livePreview.isNotBlank() && !livePreview.equals(wholeResult.text.trim(), ignoreCase = true)) {
                    val liveEngine = when {
                        geminiLive != null -> EngineTag.GEMINI_LIVE_1
                        chunkedCloud != null -> run.chunkedCloudEngine ?: EngineTag.COHERE_TRANSCRIBE_2
                        else -> if (settings.activeLocalModel == LocalModelKind.PARAKEET_TDT_06B) {
                            EngineTag.LOCAL_PARAKEET_TDT
                        } else {
                            EngineTag.LOCAL_COHERE_NANO
                        }
                    }
                    alternateCandidate = TranscriptCandidate(
                        sessionId = session.id,
                        engine = liveEngine,
                        isCloud = geminiLive != null || chunkedCloud != null,
                        text = livePreview,
                    )
                }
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
                updateFor(run) { it.copy(statusMessage = "Running recovery transcription...") }
                val batchResult = transcriber.cloud(audioFile, settings, style = style, preferred = provider)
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
                TranscriptSanityGuard.isValid(wholeResult.text, elapsedMs, heard)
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
                updateFor(run) { it.copy(statusMessage = "Transcribing offline with Local Nano...") }
                val localRes = localAsrClient.transcribeWavFile(
                    wavFile = audioFile,
                    model = settings.activeLocalModel,
                    threads = settings.localThreadCount,
                    idleUnloadSeconds = settings.localIdleUnloadSeconds,
                    language = settings.speechLanguage,
                    cleanMode = style != WritingStyle.EXACT,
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
            val partial = partialFallback.get()
            if (winningCandidate == null && partial != null && partial.first.isNotBlank()) {
                winningCandidate = TranscriptCandidate(
                    sessionId = session.id,
                    engine = partial.second,
                    isCloud = true,
                    text = partial.first.trim(),
                    keyLabel = run.cloudKey?.label,
                )
            }

            if (winningCandidate == null) {
                val isSilentOrTiny = !inspected.valid ||
                    elapsedMs < 400L ||
                    (inspected.peaks.maxOrNull() ?: 0f) < 0.008f
                if (isSilentOrTiny) {
                    sessionStore.delete(session.id)
                    updateFor(run) {
                        it.copy(
                            phase = FlowPhase.IDLE,
                            activeSessionId = null,
                            statusMessage = "No speech detected",
                        )
                    }
                    if (isLatest(run)) scheduleAutoReset(1_800L)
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
                updateFor(run) {
                    it.copy(
                        phase = FlowPhase.SAVED_OFFLINE,
                        statusMessage = "Audio saved safely · Recover anytime in Flow",
                        activeSessionId = saved.id,
                    )
                }
                if (isLatest(run)) scheduleAutoReset(3_500L)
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

            val finalPolished = finisher.finish(
                raw = rawWinner,
                persona = session.persona,
                targetAppName = session.targetAppName,
                settings = settings,
                onDevice = session.executionMode == ExecutionMode.LOCAL_ONLY,
                // Only some services, given the whole recording, apply the "smart" style themselves.
                alreadyTidied = fromWholeRecording && winningCandidate.engine in SpeechTranscriber.TIDIES_OWN_TEXT,
                fromChunkedStream = run.usedChunkedStream && !fromWholeRecording,
                onStatus = { message -> updateFor(run) { it.copy(statusMessage = message) } },
            )

            val completed = if (finalPolished != rawWinner) {
                baseCompleted.copy(
                    updatedAtMs = System.currentTimeMillis(),
                    polishedTranscript = finalPolished,
                ).also { sessionStore.update(it) }
            } else {
                baseCompleted
            }
            deliverTranscript(run, completed, settings)
            onFinished()
        }
    }

    fun cancelRecording(onFinished: () -> Unit = {}) {
        val run = takeCurrentRun()
        if (run == null) {
            onFinished()
            return
        }
        scope.launch {
            val session = run.session
            run.micWatchdogJob?.cancel()
            runCatching { run.capture.stop() }
            releaseAudioFocusIfIdle()
            runCatching { run.bus.closeAll() }
            runCatching { run.geminiLive?.close() }
            run.timerJob?.cancelAndJoin()
            run.waveformJob?.cancelAndJoin()
            run.cloudUpdatesJob?.cancel()
            // Nothing is going to be written out, so stop sending the sound anywhere.
            run.cloudJob?.cancel()
            run.localJob?.cancel()
            runCatching { run.diskJob?.join() }
            runCatching { run.wavWriter.close() }

            val inspected = WavHeaderRepair.repairAndInspect(run.audioFile)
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

            updateFor(run) {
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

    private fun takeCurrentRun(): RecordingRun? = synchronized(transitionLock) {
        if (!recordingActive.compareAndSet(true, false)) null else current.also { current = null }
    }

    private fun isLatest(run: RecordingRun): Boolean = latestSessionId == run.session.id

    /** Screen updates from a recording are dropped once a newer one has started. */
    private fun updateFor(run: RecordingRun, change: (FlowUiState) -> FlowUiState) {
        _uiState.update { if (isLatest(run)) change(it) else it }
    }

    private fun releaseAudioFocusIfIdle() = synchronized(transitionLock) {
        if (!recordingActive.get()) audioFocus.release()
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
                    val reStyle = finisher.writingStyleFor(session.persona, settings)
                    val res = localAsrClient.transcribeWavFile(
                        wavFile = file,
                        model = LocalModelKind.COHERE_TRANSCRIBE_NANO,
                        threads = settings.localThreadCount,
                        idleUnloadSeconds = settings.localIdleUnloadSeconds,
                        language = settings.speechLanguage,
                        cleanMode = reStyle != WritingStyle.EXACT,
                    )
                    if (!res.text.isNullOrBlank()) {
                        CloudCallResult.Success(res.text!!, EngineTag.LOCAL_COHERE_NANO, "On-device")
                    } else {
                        CloudCallResult.Failure(res.error ?: "Local Cohere Nano unavailable")
                    }
                }
                ReTranscribeTarget.COHERE_POWER -> transcriber.cloud(
                    file, settings, forcedVendor = ApiVendor.COHERE, cohereModel = CohereSpeechModel.POWER_2B,
                )
                ReTranscribeTarget.COHERE_LIGHT -> transcriber.cloud(
                    file, settings, forcedVendor = ApiVendor.COHERE, cohereModel = CohereSpeechModel.LIGHT_NANO,
                )
                ReTranscribeTarget.OPENROUTER_COHERE -> transcriber.cloud(
                    file, settings, forcedVendor = ApiVendor.OPENROUTER, cohereModel = settings.cohereSpeechModel,
                )
                ReTranscribeTarget.GEMINI_BATCH -> transcriber.cloud(
                    file, settings, forcedVendor = ApiVendor.GOOGLE_AI_STUDIO,
                )
            }

            when (result) {
                is CloudCallResult.Success -> {
                    val cleaned = finisher.finish(
                        raw = result.text,
                        persona = session.persona,
                        targetAppName = session.targetAppName,
                        settings = settings,
                        onDevice = target == ReTranscribeTarget.LOCAL_NANO,
                        alreadyTidied = result.engine in SpeechTranscriber.TIDIES_OWN_TEXT,
                        fromChunkedStream = false,
                        onStatus = { message -> _uiState.update { it.copy(statusMessage = message) } },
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
                val cleaned = finisher.finish(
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
                    onStatus = { message -> _uiState.update { it.copy(statusMessage = message) } },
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
            when (val result = finisher.polish(sourceText, persona, session.targetAppName, settings, fromChunkedStream = false)) {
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
    private fun startGeminiLiveWithFailover(
        run: RecordingRun,
        settings: FlowSettings,
        keys: List<ApiKeyEntry>,
        liveStatusLabel: String? = null,
    ) {
        // The sound so far, replayed to the next key if the first one is refused while connecting.
        val heard = ArrayList<ByteArray>()
        val swap = Any()
        val cloudChannel = run.bus.subscribe(capacity = 256, dropOldest = false)

        fun connectKey(index: Int) {
            val key = keys[index]
            run.cloudKey = key
            updateFor(run) {
                it.copy(
                    activeKeyLabel = key.label,
                    statusMessage = liveStatusLabel ?: it.statusMessage,
                )
            }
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
            quotaTracker?.recordCall(ApiVendor.GOOGLE_AI_STUDIO)
            client.start()
            // Replay and switch in one step, so no piece of sound is sent twice or out of order.
            synchronized(swap) {
                for (pcm in heard) client.sendPcmChunk(pcm)
                run.geminiLive = client
            }
            run.cloudUpdatesJob?.cancel()
            run.cloudUpdatesJob = scope.launch {
                var didSetup = false
                client.updates.collect { u ->
                    if (u.setupComplete) didSetup = true
                    // Automatic live handshake failover across all 6 Google keys before setupComplete!
                    if (!didSetup && u.httpStatus in setOf(429, 401, 403) && index + 1 < keys.size && current === run) {
                        keyVault.recordFailure(key.id, u.httpStatus ?: 429, u.error ?: "Handshake error")
                        client.close()
                        connectKey(index + 1)
                        return@collect
                    }
                    val preview = u.displayPreview
                    val ticker = LiveWordTicker.extractTailWords(preview, maxWords = 6)
                    run.livePreview = preview
                    updateFor(run) { state ->
                        if (!state.isActiveRecording) state
                        else state.copy(
                            liveInterimText = u.interimText,
                            liveFinalizedText = u.finalizedText,
                            liveTickerWords = if (ticker.isNotBlank()) ticker else state.liveTickerWords,
                            statusMessage = when {
                                u.reconnecting -> "Reconnecting seamlessly..."
                                u.error != null -> "Cloud paused (${u.error}) · Audio safe"
                                else -> liveStatusLabel ?: state.effectiveModeNote
                            },
                        )
                    }
                }
            }
        }

        connectKey(0)
        run.cloudJob = scope.launch {
            for (frame in cloudChannel) {
                synchronized(swap) {
                    if (heard.size < MAX_REPLAY_FRAMES) heard.add(frame.pcm16Le)
                    run.geminiLive?.sendPcmChunk(frame.pcm16Le)
                }
            }
        }
    }

    private fun startChunkedCloudStreaming(
        run: RecordingRun,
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
            updateFor(run) { it.copy(statusMessage = "Recording safely · Add a ${vendor.displayName} key in Key Vault.") }
            return
        }
        // Protect Cohere's 1,000 calls/month free trial by sending 1 full-WAV call on Stop instead of 5-15 chunk calls.
        // If a Google AI Studio key is configured, stream free Gemini Live preview while speaking (0 Cohere calls spent).
        if (vendor == ApiVendor.COHERE && settings.cohereQuotaSaverSinglePass && !firstKey.paidTier) {
            run.cloudKey = firstKey
            run.chunkedCloudEngine = engineTag
            val googleKeys = keyVault.resolveKeySequence(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)
            if (googleKeys.isNotEmpty()) {
                val label = "${provider.shortLabel} + Live · Listening"
                updateFor(run) { it.copy(activeKeyLabel = firstKey.label, statusMessage = label) }
                startGeminiLiveWithFailover(
                    run = run,
                    settings = settings,
                    keys = googleKeys.map { it.entry },
                    liveStatusLabel = label,
                )
            } else {
                updateFor(run) {
                    it.copy(
                        activeKeyLabel = firstKey.label,
                        statusMessage = "Cohere Quota-Saver · Listening",
                    )
                }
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
        run.cloudKey = firstKey
        run.chunkedCloudEngine = engineTag
        run.usedChunkedStream = true
        updateFor(run) { it.copy(activeKeyLabel = firstKey.label, statusMessage = "${provider.shortLabel} · ${cadenceMs / 1000}s queue") }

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
                            run.cloudKey = key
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
                run.livePreview = stitched
                updateFor(run) { state ->
                    if (!state.isActiveRecording) state
                    else state.copy(
                        liveFinalizedText = stitched,
                        liveInterimText = "",
                        liveTickerWords = ticker.ifBlank { state.liveTickerWords },
                    )
                }
            },
        )
        run.chunkedCloud = pipeline
        val cloudChannel = run.bus.subscribe(capacity = 256, dropOldest = false)
        run.cloudJob = scope.launch {
            for (frame in cloudChannel) {
                pipeline.feedPcm(frame.pcm16Le)
            }
        }
    }

    private fun startLocalStreaming(run: RecordingRun, settings: FlowSettings) {
        val model = settings.activeLocalModel
        val cleanMode = finisher.writingStyleFor(run.session.persona, settings) != WritingStyle.EXACT

        // When final accuracy pass is enabled on Nano, avoid slicing audio into choppy 2s pieces
        // that clog the single-threaded :asr worker. Pre-warm the model while speaking instead so
        // the full recording runs immediately on Stop with zero queue backlog.
        if (settings.finalAccuracyPassEnabled &&
            run.session.executionMode != ExecutionMode.DUAL_RACE &&
            model == LocalModelKind.COHERE_TRANSCRIBE_NANO
        ) {
            run.localJob = scope.launch {
                if (!LocalRuntimeRegistry.currentRuntime().isAvailable || !modelManager.isInstalled(model)) {
                    return@launch
                }
                val warmed = localAsrClient.prewarm(
                    model = model,
                    threads = settings.localThreadCount,
                    idleUnloadSeconds = settings.localIdleUnloadSeconds,
                )
                val isLocalPrimary = run.session.executionMode == ExecutionMode.LOCAL_ONLY ||
                    run.provider == SpeechProviderChoice.LOCAL_COHERE_NANO
                if (warmed && isLocalPrimary) {
                    updateFor(run) { state ->
                        if (state.isActiveRecording) state.copy(statusMessage = "Local Nano ready · Listening") else state
                    }
                }
            }
            return
        }

        if (settings.chunkedQueueEnabled) {
            run.usedChunkedStream = true
            val pipeline = ChunkedTranscriptionPipeline(
                scope = scope,
                targetChunkMs = settings.chunkCadenceMs.coerceAtLeast(4_000),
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
                        cleanMode = cleanMode,
                    ).text
                },
                onLiveTextUpdate = { stitched, ticker ->
                    if (run.livePreview.isBlank()) run.livePreview = stitched
                    updateFor(run) { state ->
                        if (!state.isActiveRecording) state
                        else state.copy(
                            liveFinalizedText = if (state.liveFinalizedText.isBlank() || state.privacyLockActive) stitched else state.liveFinalizedText,
                            liveTickerWords = if (ticker.isNotBlank() && (state.liveTickerWords.isBlank() || state.privacyLockActive)) ticker else state.liveTickerWords,
                        )
                    }
                },
            )
            run.chunkedLocal = pipeline
            val localChannel = run.bus.subscribe(capacity = 256, dropOldest = false)
            run.localJob = scope.launch {
                for (frame in localChannel) {
                    pipeline.feedPcm(frame.pcm16Le)
                }
            }
            return
        }

        val chunker = EnergyVadChunker(maxChunkMs = model.maxChunkSeconds * 1_000)
        val localChannel = run.bus.subscribe(capacity = 256, dropOldest = false)
        run.localJob = scope.launch {
            for (frame in localChannel) {
                val readyChunk = chunker.feed(frame.pcm16Le) ?: continue
                processLocalVadChunk(run, readyChunk, settings)
            }
            chunker.flush()?.let { tail -> processLocalVadChunk(run, tail, settings) }
        }
    }

    private suspend fun processLocalVadChunk(run: RecordingRun, chunk: ByteArray, settings: FlowSettings) {
        if (!LocalRuntimeRegistry.currentRuntime().isAvailable || !modelManager.isInstalled(settings.activeLocalModel)) {
            return
        }
        val cleanMode = finisher.writingStyleFor(run.session.persona, settings) != WritingStyle.EXACT
        val res = localAsrClient.transcribeChunk(
            pcm16Le = chunk,
            model = settings.activeLocalModel,
            threads = settings.localThreadCount,
            idleUnloadSeconds = settings.localIdleUnloadSeconds,
            language = settings.speechLanguage,
            cleanMode = cleanMode,
        )
        val localText = res.text
        if (!localText.isNullOrBlank()) {
            run.localChunks.add(localText.trim())
            val joined = synchronized(run.localChunks) { run.localChunks.joinToString(" ") }
            val ticker = LiveWordTicker.extractTailWords(localText, maxWords = 6)
            updateFor(run) { state ->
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

    private fun buildCaptureSource(settings: FlowSettings): AudioCaptureSource {
        if (settings.audioSource == AudioSourceKind.AIRPODS_NATIVE_AAC_ELD) {
            val bridge = FlowHostBridge.airPodsMicBridge
            if (bridge != null && bridge.isAirPodsConnected()) {
                var externalSource: ExternalPcmCaptureSource? = null
                externalSource = ExternalPcmCaptureSource(
                    kind = AudioSourceKind.AIRPODS_NATIVE_AAC_ELD,
                    onStartStream = {
                        bridge.startNativeMic { pcm, rate, ch -> externalSource?.pushPcm(pcm, rate, ch) }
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

    private suspend fun deliverTranscript(run: RecordingRun, session: DictationSession, settings: FlowSettings) {
        val text = session.bestText
        val outcome = withContext(Dispatchers.Main) { deliverTextNow(text, settings) }
        val appLabel = session.targetAppName?.let { " into $it" }.orEmpty()
        when (outcome) {
            PasteOutcome.INSERTED -> {
                updateFor(run) {
                    it.copy(
                        phase = FlowPhase.INSERTED,
                        lastDeliveredText = text,
                        winningEngine = session.winningEngine,
                        activeKeyLabel = session.keyLabelUsed,
                        statusMessage = "Inserted$appLabel",
                    )
                }
                if (isLatest(run)) scheduleAutoReset(2_000L)
            }
            PasteOutcome.COPIED_ARTIFACT_MODE -> {
                updateFor(run) {
                    it.copy(
                        phase = FlowPhase.READY_TO_PASTE,
                        lastDeliveredText = text,
                        winningEngine = session.winningEngine,
                        activeKeyLabel = session.keyLabelUsed,
                        statusMessage = "Ready to paste · Tap or Copy",
                    )
                }
                if (isLatest(run)) scheduleAutoReset(12_000L)
            }
            PasteOutcome.COPIED_ONLY -> {
                updateFor(run) {
                    it.copy(
                        phase = FlowPhase.READY_TO_PASTE,
                        lastDeliveredText = text,
                        winningEngine = session.winningEngine,
                        activeKeyLabel = session.keyLabelUsed,
                        statusMessage = "Copied to clipboard",
                    )
                }
                if (isLatest(run)) scheduleAutoReset(6_000L)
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

        /** 30 seconds of 100 ms pieces. */
        const val MAX_REPLAY_FRAMES = 300
    }
}
