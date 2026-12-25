package me.kavishdevar.librepods.flow.asr.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicInteger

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
    val smartMode: Boolean = false,
    val languageCodes: List<String> = listOf("en-US"),
    val customVocabulary: List<String> = emptyList(),
    val silenceDurationMs: Int = FlowSettings.DEFAULT_SILENCE_MS,
    val prefixPaddingMs: Int = 350,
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
 * Always streams in `VERBATIM` mode so later speech never triggers Voice Editing rewrites of earlier text:
 * - Waits strictly for `setupComplete` before transmitting any PCM frame (buffers early speech in FIFO order).
 * - Uses `START_SENSITIVITY_HIGH` + `END_SENSITIVITY_LOW` for quiet whispers and patient long rambles.
 * - Appends each finalized `inputTranscription` segment and replaces `interimInputTranscription` previews in place.
 * - Tracks `sessionResumptionUpdate.newHandle` and handles `goAway` for >10 minute sessions (disabled under ZDR).
 */
class GeminiLiveTranscribeClient(
    private val config: GeminiLiveConfig,
    private val wsFactory: FlowWebSocketFactory = Rfc6455WebSocketFactory(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val sendLock = Any()
    private val pendingAudio = ArrayDeque<ByteArray>()
    private val sentencesAfterStop = AtomicInteger(0)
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

    /** Opens the WebSocket and transmits the setup frame; audio queued before `setupComplete` is buffered safely. */
    fun start() {
        stopping.set(false)
        closed.set(false)
        connectInternal(handle = null)
    }

    /** Queues one 100 ms 16 kHz mono PCM frame and sends whatever is due. Never sends before `setupComplete`. */
    fun sendPcmChunk(pcm16Le: ByteArray) {
        if (closed.get() || stopping.get() || pcm16Le.isEmpty()) return
        synchronized(lock) {
            // Hold up to 30 seconds while the connection opens, so a slow network never eats the first words.
            while (pendingAudio.size >= MAX_PENDING_CHUNKS) pendingAudio.pollFirst()
            pendingAudio.addLast(pcm16Le)
        }
        sendPendingInOrder()
    }

    /**
     * Signals `audioStreamEnd` (preceded by 600 ms of quiet padding so the last syllable flushes cleanly)
     * and awaits the server's finalized commit up to [finalizeTimeoutMs].
     */
    suspend fun finishAndAwaitFinal(finalizeTimeoutMs: Long = DEFAULT_FINALIZE_TIMEOUT_MS): String {
        if (!stopping.compareAndSet(false, true)) {
            return currentBestTranscript()
        }
        // Wait briefly if setup handshake was still in flight on very short utterances.
        if (!setupReady) {
            withTimeoutOrNull(2_500L) { setupDeferred.await() }
        }
        synchronized(sendLock) {
            sendPendingInOrder()
            val activeSocket = synchronized(lock) { if (setupReady) ws else null }
            if (activeSocket != null) {
                repeat(3) {
                    activeSocket.sendText(buildRealtimeAudioJson(ByteArray(AudioFormatSpec.CHUNK_BYTES)))
                }
                activeSocket.sendText(buildAudioStreamEndJson())
            }
        }
        awaitLastSentence(finalizeTimeoutMs)
        val result = currentBestTranscript()
        close()
        return result
    }

    /**
     * The first sentence finished after Stop is often not the last one, so this waits until the
     * service says the turn is over or nothing more has arrived for a moment.
     */
    private suspend fun awaitLastSentence(timeoutMs: Long) {
        var waited = 0L
        var quiet = 0L
        var seen = 0
        while (waited < timeoutMs && !finalCommitDeferred.isCompleted) {
            val finished = sentencesAfterStop.get()
            if (finished != seen) {
                seen = finished
                quiet = 0L
            }
            val current = _updates.value
            if (finished > 0 && quiet >= SETTLE_MS && current.interimText.isBlank()) return
            if (finished == 0 && quiet >= ALREADY_FINAL_SETTLE_MS &&
                current.finalizedText.isNotBlank() && current.interimText.isBlank()
            ) {
                return
            }
            delay(SETTLE_STEP_MS)
            waited += SETTLE_STEP_MS
            quiet += SETTLE_STEP_MS
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val socket = synchronized(lock) {
            setupReady = false
            pendingAudio.clear()
            ws.also { ws = null }
        }
        runCatching { socket?.close(1000, "done") }
        if (!setupDeferred.isCompleted) setupDeferred.complete(false)
        if (!finalCommitDeferred.isCompleted) finalCommitDeferred.complete(currentBestTranscript())
        scope.cancel()
    }

    private fun currentBestTranscript(): String = synchronized(lock) {
        val current = _updates.value
        val base = verbatimSegments.joinToString(" ").trim()
        val interim = current.interimText.trim()
        when {
            base.isNotBlank() && interim.isNotBlank() && !base.lowercase().endsWith(interim.lowercase()) ->
                OverlapTranscriptStitcher.stitch(listOf(base, interim))
            base.isNotBlank() -> base
            else -> interim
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
                    if (!closed.get() && !stopping.get() && code != 1000) {
                        val mappedStatus = mapCloseCodeToHttpStatus(code, reason)
                        _updates.value = _updates.value.copy(
                            error = reason.ifBlank { "Connection closed ($code)" },
                            httpStatus = mappedStatus,
                        )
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

    private fun mapCloseCodeToHttpStatus(code: Int, reason: String): Int? {
        val lower = reason.lowercase()
        return when {
            "quota" in lower || "rate" in lower || "exhausted" in lower || "limit" in lower -> 429
            code == 1008 -> 403
            code == 1007 -> 400
            code == 1011 -> 503
            else -> null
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
            sendPendingInOrder()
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
                        if (verbatimSegments.lastOrNull()?.equals(text, ignoreCase = true) != true) {
                            verbatimSegments.add(text)
                        }
                        nextInterim = ""
                    }
                }

                val turnDone = serverContent.optBoolean("turnComplete", false) ||
                    serverContent.optBoolean("turn_complete", false) ||
                    serverContent.optBoolean("generationComplete", false) ||
                    serverContent.optBoolean("generation_complete", false)
                if (stopping.get() && finalObj != null) sentencesAfterStop.incrementAndGet()
                if (stopping.get() && !finalCommitDeferred.isCompleted && turnDone) {
                    val finalized = verbatimSegments.joinToString(" ").trim()
                    val best = when {
                        finalized.isNotBlank() && nextInterim.isNotBlank() && !finalized.lowercase().endsWith(nextInterim.lowercase()) ->
                            OverlapTranscriptStitcher.stitch(listOf(finalized, nextInterim))
                        finalized.isNotBlank() -> finalized
                        else -> nextInterim
                    }
                    finalCommitDeferred.complete(best)
                }

                val finalized = verbatimSegments.joinToString(" ").trim()
                _updates.value = _updates.value.copy(
                    interimText = nextInterim,
                    finalizedText = finalized,
                    languageCode = nextLang,
                )
            }
        }
    }

    /**
     * Every frame goes through this one queue. Sending new frames directly while an older batch was
     * still going out let them overtake it, and the service then heard the opening words scrambled.
     */
    private fun sendPendingInOrder() {
        synchronized(sendLock) {
            while (true) {
                val socket: FlowWebSocket
                val frame: ByteArray
                synchronized(lock) {
                    socket = ws ?: return
                    if (!setupReady) return
                    frame = pendingAudio.pollFirst() ?: return
                }
                if (!socket.sendText(buildRealtimeAudioJson(frame))) {
                    // The connection just dropped: keep the frame for the reconnect.
                    synchronized(lock) { pendingAudio.addFirst(frame) }
                    return
                }
            }
        }
    }

    companion object {
        private const val MAX_PENDING_CHUNKS = 300
        private const val SETTLE_STEP_MS = 40L

        /** After Stop, this long without another finished sentence means the last one has arrived. */
        private const val SETTLE_MS = 720L
        /** If speech was already finalized before Stop, don't stall the full 6 s waiting for another sentence. */
        private const val ALREADY_FINAL_SETTLE_MS = 1_200L
        const val DEFAULT_FINALIZE_TIMEOUT_MS = 6_000L

        /** Resolves BCP-47 language hint list for Live sessions (sends `["en-US"]` when `en`). */
        fun resolveLanguageCodes(speechLanguage: String): List<String> = when (speechLanguage.trim().lowercase()) {
            "en", "en-us" -> listOf("en-US")
            "auto", "" -> emptyList()
            else -> listOf(speechLanguage.trim())
        }

        fun buildSetupJson(config: GeminiLiveConfig, resumeHandle: String? = null): String {
            val vocab = config.customVocabulary
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(me.kavishdevar.librepods.flow.asr.model.VocabularyPacks.MAX_API_HINT_TERMS)

            val langCodes = config.languageCodes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val transcriptionObj = JSONObject().apply {
                put("mode", "VERBATIM")
                put("languageCodes", JSONArray(langCodes))
                if (vocab.isNotEmpty()) {
                    put("customVocabulary", JSONArray(vocab))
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

        /**
         * Distinguishes a cumulative refinement of the same SMART turn (`isNewTurn = false`)
         * from a brand-new turn started after a long mid-ramble pause (`isNewTurn = true`),
         * preventing later sentences from overwriting earlier speech.
         */
        fun mergeSmartTurn(previous: String, incoming: String): Pair<Boolean, String> {
            val prev = previous.trim()
            val next = incoming.trim()
            if (prev.isEmpty()) return false to next
            if (next.isEmpty()) return false to prev

            val prevWords = normalizeWords(prev)
            val nextWords = normalizeWords(next)
            if (prevWords.isEmpty() || nextWords.isEmpty()) return false to next

            if (prevWords.size <= 3) {
                return if (prevWords[0] == nextWords[0] && nextWords.size >= prevWords.size) {
                    false to next
                } else {
                    true to next
                }
            }

            // Same cumulative turn if >=45% of previous unique words appear in incoming revision.
            val prevSet = prevWords.toSet()
            val nextSet = nextWords.toSet()
            val overlapRatio = prevSet.count { it in nextSet }.toDouble() / prevSet.size.toDouble()
            if (overlapRatio >= 0.45) return false to next

            // Or if the first 4 words match AND incoming isn't drastically shorter than previous.
            val prefixCheck = minOf(4, prevWords.size, nextWords.size)
            val prefixMatches = prefixCheck >= 4 && (0 until prefixCheck).all { prevWords[it] == nextWords[it] }
            val lengthOk = nextWords.size >= (prevWords.size * 0.70).toInt()
            return if (prefixMatches && lengthOk) false to next else true to next
        }

        private fun normalizeWords(text: String): List<String> =
            text.lowercase()
                .replace(Regex("""[^a-z0-9']+"""), " ")
                .split(' ')
                .filter { it.isNotBlank() }
    }
}
