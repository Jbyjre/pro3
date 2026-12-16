package me.kavishdevar.librepods.flow.asr.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocket
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocketFactory
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocketListener
import me.kavishdevar.librepods.flow.asr.network.Rfc6455WebSocketFactory
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live state emitted while streaming audio to Google Gemini Transcribe Live 1 (`gemini-transcribe-live-1`).
 */
data class LiveTranscriptUpdate(
    val interimText: String = "",
    val finalizedText: String = "",
    val languageCode: String? = null,
    val setupComplete: Boolean = false,
    val reconnecting: Boolean = false,
    val error: String? = null,
    val httpStatus: Int? = null,
) {
    val displayPreview: String
        get() = when {
            interimText.isBlank() -> finalizedText
            finalizedText.isBlank() -> interimText
            else -> "$finalizedText $interimText".trim()
        }
}

/**
 * Configuration for a single `gemini-transcribe-live-1` WebSocket session.
 */
data class GeminiLiveConfig(
    val apiKey: String,
    val smartMode: Boolean = true,
    val customVocabulary: List<String> = emptyList(),
    val silenceDurationMs: Int = FlowSettings.DEFAULT_SILENCE_MS,
    val prefixPaddingMs: Int = 300,
    val allowSessionResumption: Boolean = true,
    val initialSourceText: String? = null,
    val model: String = MODEL_ID,
    val wsEndpoint: String = DEFAULT_WS_ENDPOINT,
) {
    companion object {
        const val MODEL_ID = "models/gemini-transcribe-live-1"
        const val DEFAULT_WS_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}

/**
 * Bidirectional streaming client for `gemini-transcribe-live-1`.
 *
 * Enforces all verified December 2026 protocol invariants:
 * - Waits strictly for `setupComplete` before transmitting any PCM frame (buffers early speech in FIFO order).
 * - Uses `START_SENSITIVITY_HIGH` + `END_SENSITIVITY_LOW` for quiet whispers and patient long rambles.
 * - Replaces the active finalized buffer in `SMART` mode (cumulative server state) and appends in `VERBATIM` mode.
 * - Tracks `sessionResumptionUpdate.newHandle` and handles `goAway` for >10 minute sessions (disabled under ZDR).
 */
class GeminiLiveTranscribeClient(
    private val config: GeminiLiveConfig,
    private val wsFactory: FlowWebSocketFactory = Rfc6455WebSocketFactory(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val pendingPreSetupAudio = ArrayDeque<ByteArray>()
    private val stopping = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile private var ws: FlowWebSocket? = null
    @Volatile private var setupReady = false
    @Volatile private var resumptionHandle: String? = null
    @Volatile private var setupDeferred = CompletableDeferred<Boolean>()
    @Volatile private var finalCommitDeferred = CompletableDeferred<String>()

    private val _updates = MutableStateFlow(LiveTranscriptUpdate())
    val updates: StateFlow<LiveTranscriptUpdate> = _updates.asStateFlow()

    private val verbatimSegments = mutableListOf<String>()
    private var cumulativeSmartText = ""

    /** Opens the WebSocket and transmits the setup frame; audio queued before `setupComplete` is buffered safely. */
    fun start() {
        stopping.set(false)
        closed.set(false)
        connectInternal(handle = null)
    }

    /** Queues or immediately streams one 100 ms 16 kHz mono PCM frame. Never sends before `setupComplete`. */
    fun sendPcmChunk(pcm16Le: ByteArray) {
        if (closed.get() || stopping.get() || pcm16Le.isEmpty()) return
        val activeWs: FlowWebSocket?
        synchronized(lock) {
            if (!setupReady || ws == null) {
                // Keep up to 6 seconds (~60 chunks) while WebSocket handshake completes so first words are never clipped.
                while (pendingPreSetupAudio.size >= MAX_PRE_SETUP_CHUNKS) {
                    pendingPreSetupAudio.pollFirst()
                }
                pendingPreSetupAudio.addLast(pcm16Le)
                return
            }
            activeWs = ws
        }
        activeWs?.sendText(buildRealtimeAudioJson(pcm16Le))
    }

    /**
     * Signals `audioStreamEnd` and awaits the server's finalized commit up to [finalizeTimeoutMs].
     * Always returns the best accumulated transcript (finalized + interim fallback) if the server closes cleanly.
     */
    suspend fun finishAndAwaitFinal(finalizeTimeoutMs: Long = 3_500L): String {
        if (!stopping.compareAndSet(false, true)) {
            return currentBestTranscript()
        }
        // Wait briefly if setup handshake was still in flight on very short utterances.
        if (!setupReady) {
            withTimeoutOrNull(2_000L) { setupDeferred.await() }
        }
        flushPendingAudioLocked()
        ws?.sendText(buildAudioStreamEndJson())
        withTimeoutOrNull(finalizeTimeoutMs) { finalCommitDeferred.await() }
        val result = currentBestTranscript()
        close()
        return result
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val socket = synchronized(lock) {
            setupReady = false
            pendingPreSetupAudio.clear()
            ws.also { ws = null }
        }
        runCatching { socket?.close(1000, "done") }
        if (!setupDeferred.isCompleted) setupDeferred.complete(false)
        if (!finalCommitDeferred.isCompleted) finalCommitDeferred.complete(currentBestTranscript())
        scope.cancel()
    }

    private fun currentBestTranscript(): String = synchronized(lock) {
        val current = _updates.value
        val base = if (config.smartMode) cumulativeSmartText else verbatimSegments.joinToString(" ").trim()
        when {
            base.isNotBlank() && current.interimText.isNotBlank() && !base.endsWith(current.interimText) ->
                if (config.smartMode) base else "$base ${current.interimText}".trim()
            base.isNotBlank() -> base
            else -> current.interimText.trim()
        }
    }

    private fun connectInternal(handle: String?) {
        synchronized(lock) {
            setupReady = false
            setupDeferred = CompletableDeferred()
        }
        val headers = mapOf("x-goog-api-key" to config.apiKey)
        val socket = wsFactory.connect(
            url = config.wsEndpoint,
            headers = headers,
            listener = object : FlowWebSocketListener {
                override fun onOpen(ws: FlowWebSocket) {
                    val setupJson = buildSetupJson(config, handle)
                    ws.sendText(setupJson)
                }

                override fun onText(ws: FlowWebSocket, text: String) {
                    handleServerMessage(text)
                }

                override fun onClosed(ws: FlowWebSocket, code: Int, reason: String) {
                    if (!closed.get() && !stopping.get() && config.allowSessionResumption && resumptionHandle != null) {
                        scheduleReconnect()
                        return
                    }
                    if (!setupDeferred.isCompleted) setupDeferred.complete(false)
                    if (!finalCommitDeferred.isCompleted) finalCommitDeferred.complete(currentBestTranscript())
                }

                override fun onFailure(ws: FlowWebSocket, error: Throwable, httpStatus: Int?) {
                    _updates.value = _updates.value.copy(
                        error = error.message ?: "Connection failed",
                        httpStatus = httpStatus,
                    )
                    if (!setupDeferred.isCompleted) setupDeferred.complete(false)
                    if (!finalCommitDeferred.isCompleted) finalCommitDeferred.complete(currentBestTranscript())
                }
            },
        )
        synchronized(lock) {
            ws = socket
        }
    }

    private fun scheduleReconnect() {
        val handle = resumptionHandle ?: return
        _updates.value = _updates.value.copy(reconnecting = true)
        scope.launch {
            if (!closed.get() && !stopping.get()) {
                connectInternal(handle)
            }
        }
    }

    private fun handleServerMessage(rawJson: String) {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return

        if (json.has("setupComplete") || json.has("setup_complete")) {
            synchronized(lock) {
                setupReady = true
            }
            if (!setupDeferred.isCompleted) setupDeferred.complete(true)
            _updates.value = _updates.value.copy(setupComplete = true, reconnecting = false)
            flushPendingAudioLocked()
            return
        }

        val resumption = json.optJSONObject("sessionResumptionUpdate")
            ?: json.optJSONObject("session_resumption_update")
        if (resumption != null) {
            val handle = resumption.optString("newHandle").ifBlank { resumption.optString("new_handle") }
            if (handle.isNotBlank()) resumptionHandle = handle
        }

        if (json.has("goAway") || json.has("go_away")) {
            if (config.allowSessionResumption && resumptionHandle != null && !stopping.get() && !closed.get()) {
                val old = synchronized(lock) { ws.also { ws = null; setupReady = false } }
                runCatching { old?.close(1000, "resuming") }
                scheduleReconnect()
            }
            return
        }

        val serverContent = json.optJSONObject("serverContent") ?: json.optJSONObject("server_content")
        if (serverContent != null) {
            val interimObj = serverContent.optJSONObject("interimInputTranscription")
                ?: serverContent.optJSONObject("interim_input_transcription")
            val finalObj = serverContent.optJSONObject("inputTranscription")
                ?: serverContent.optJSONObject("input_transcription")

            synchronized(lock) {
                var nextInterim = _updates.value.interimText
                var nextLang = _updates.value.languageCode

                if (interimObj != null) {
                    val t = interimObj.optString("text")
                    // Always replace interim preview (never append), matching official Live 1 semantics.
                    nextInterim = t.trim()
                }

                if (finalObj != null) {
                    val text = finalObj.optString("text").trim()
                    val lang = finalObj.optString("languageCode")
                        .ifBlank { finalObj.optString("language_code") }
                        .takeIf { it.isNotBlank() }
                    if (lang != null) nextLang = lang
                    if (text.isNotEmpty()) {
                        if (config.smartMode) {
                            // SMART mode returns the cumulative transcript so far on each turn — replace, never append!
                            cumulativeSmartText = text
                        } else {
                            verbatimSegments.add(text)
                        }
                        nextInterim = ""
                    }
                    if (stopping.get() && !finalCommitDeferred.isCompleted) {
                        finalCommitDeferred.complete(if (config.smartMode) cumulativeSmartText else verbatimSegments.joinToString(" ").trim())
                    }
                }

                val finalized = if (config.smartMode) cumulativeSmartText else verbatimSegments.joinToString(" ").trim()
                _updates.value = _updates.value.copy(
                    interimText = nextInterim,
                    finalizedText = finalized,
                    languageCode = nextLang,
                )
            }
        }
    }

    private fun flushPendingAudioLocked() {
        val frames = mutableListOf<ByteArray>()
        val activeWs: FlowWebSocket?
        synchronized(lock) {
            if (!setupReady) return
            activeWs = ws
            while (pendingPreSetupAudio.isNotEmpty()) {
                frames.add(pendingPreSetupAudio.removeFirst())
            }
        }
        if (activeWs != null) {
            for (chunk in frames) {
                activeWs.sendText(buildRealtimeAudioJson(chunk))
            }
        }
    }

    companion object {
        private const val MAX_PRE_SETUP_CHUNKS = 60

        fun buildSetupJson(config: GeminiLiveConfig, resumeHandle: String? = null): String {
            val vocab = config.customVocabulary
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(FlowSettings.MAX_CUSTOM_VOCABULARY)

            val transcriptionObj = JSONObject().apply {
                put("mode", if (config.smartMode) "SMART" else "VERBATIM")
                put("languageCodes", JSONArray())
                if (vocab.isNotEmpty()) {
                    put("customVocabulary", JSONArray(vocab))
                }
                if (config.smartMode && !config.initialSourceText.isNullOrBlank()) {
                    val trimmed = config.initialSourceText.toByteArray(Charsets.UTF_8)
                    if (trimmed.size <= 65_536) {
                        put("sourceText", config.initialSourceText)
                    }
                }
            }

            val vadObj = JSONObject().apply {
                put("disabled", false)
                put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                put("prefixPaddingMs", config.prefixPaddingMs)
                put("silenceDurationMs", config.silenceDurationMs)
            }

            val setupObj = JSONObject().apply {
                put("model", config.model)
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("TEXT"))
                })
                put("inputAudioTranscription", transcriptionObj)
                put("realtimeInputConfig", JSONObject().apply {
                    put("automaticActivityDetection", vadObj)
                })
                // Never enable sessionResumption when Zero Data Retention (ZDR) is required.
                if (config.allowSessionResumption) {
                    put("sessionResumption", JSONObject().apply {
                        if (!resumeHandle.isNullOrBlank()) put("handle", resumeHandle)
                    })
                }
            }
            return JSONObject().put("setup", setupObj).toString()
        }

        fun buildRealtimeAudioJson(pcm16Le: ByteArray): String {
            val b64 = Base64.getEncoder().encodeToString(pcm16Le)
            return JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("data", b64)
                        .put("mimeType", "audio/pcm;rate=${AudioFormatSpec.SAMPLE_RATE}")
                )
            ).toString()
        }

        fun buildAudioStreamEndJson(): String =
            JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString()
    }
}
