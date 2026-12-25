package me.kavishdevar.librepods.flow.asr.engine

import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.UUID

/**
 * Outcome returned by batch transcription or post-polish HTTP clients, carrying HTTP status and
 * optional Retry-After backoff so [me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault] can manage cooldowns.
 */
sealed interface CloudCallResult {
    data class Success(
        val text: String,
        val engine: EngineTag,
        val keyLabel: String,
    ) : CloudCallResult

    data class Failure(
        val message: String,
        val httpStatus: Int = 0,
        val retryAfterMs: Long? = null,
    ) : CloudCallResult
}

/**
 * Builds strict, zero-chatter sharpening prompts tailored to the target app persona and custom vocabulary.
 */
object ContextPromptBuilder {
    fun buildSystemPrompt(
        persona: DictationPersona,
        targetAppName: String?,
        customVocabulary: List<String>,
        fromChunkedStream: Boolean = false,
    ): String = buildString {
        append("You are Flow, a strict speech-to-text cleaner. ")
        append("Return ONLY the cleaned transcript with zero preamble, zero explanation, and zero surrounding quotes.\n")
        append("STRICT RULES — DO NOT REWRITE:\n")
        append("- NEVER rephrase, summarize, formalize, or change what the speaker said or how they said it.\n")
        append("- NEVER reorder sentences, clauses, or ideas. Keep the speaker's exact sentence order and phrasing.\n")
        append("- NEVER add headings, bullet lists, numbered lists, or markdown formatting unless explicitly requested in the style goal below.\n")
        append("- NEVER drop information, technical details, qualifiers, or emphasis.\n")
        append("- ONLY remove spoken filler words (um, uh, er, ah, hmm, empty verbal filler) and repeated word stutters.\n")
        append("- ONLY resolve unmistakable spoken self-corrections where the speaker immediately takes back a phrase (e.g. 'use Tuesday, wait no Wednesday' -> 'use Wednesday'), keeping every other word intact.\n")
        append("- Fix punctuation, capitalization, and domain vocabulary spelling cleanly.\n")
        if (fromChunkedStream) {
            append("- The input was stitched from short rolling audio chunks: remove any duplicated edge words or awkward mid-sentence punctuation breaks while keeping every word of the speaker's content.\n")
        }
        append("- Style goal (${persona.label}): ${persona.instruction}\n")
        if (!targetAppName.isNullOrBlank()) {
            append("- Target app context (spelling only, do not reformat for it unless style goal asks): $targetAppName.\n")
        }
        val vocab = customVocabulary.take(100)
        if (vocab.isNotEmpty()) {
            append("- Preferred spelling for domain terms: ${vocab.joinToString(", ")}.\n")
        }
    }
}

/**
 * Batch recovery transcription via Google Gemini Transcribe 1 (`gemini-transcribe-1`) Interactions API.
 * Supports up to 8 hours via Gemini Files upload (or direct inline base64 under 15 MB).
 */
class GeminiBatchTranscribeClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 120_000,
) {
    fun transcribePcm16(
        pcm16Le: ByteArray,
        key: ApiKeyEntry,
        smartMode: Boolean = false,
        customVocabulary: List<String> = emptyList(),
        languageCodes: List<String> = emptyList(),
    ): CloudCallResult {
        if (pcm16Le.isEmpty()) return CloudCallResult.Failure("Audio chunk is empty.")
        return transcribeWavBytes(WavEncoding.pcm16ToWavBytes(pcm16Le), key, smartMode, customVocabulary, languageCodes)
    }

    fun transcribeWavBytes(
        wavBytes: ByteArray,
        key: ApiKeyEntry,
        smartMode: Boolean = false,
        customVocabulary: List<String> = emptyList(),
        languageCodes: List<String> = emptyList(),
    ): CloudCallResult {
        if (wavBytes.size <= 44) return CloudCallResult.Failure("Audio chunk is empty.")
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        return try {
            val b64 = Base64.getEncoder().encodeToString(wavBytes)
            val inputPart = JSONObject()
                .put("type", "audio")
                .put("data", b64)
                .put("mime_type", "audio/wav")
            return submitInteraction(baseUrl, inputPart, key, customVocabulary, languageCodes, smartMode)
        } catch (t: Throwable) {
            CloudCallResult.Failure("Gemini Transcribe 1 error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun transcribeFile(
        audioFile: File,
        key: ApiKeyEntry,
        smartMode: Boolean = false,
        customVocabulary: List<String> = emptyList(),
        languageCodes: List<String> = emptyList(),
    ): CloudCallResult {
        if (!audioFile.exists() || audioFile.length() <= 44L) {
            return CloudCallResult.Failure("Audio recording file is empty or missing.")
        }
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        return try {
            val inlineBytes = if (audioFile.length() <= INLINE_LIMIT_BYTES) audioFile.readBytes() else null
            val inputPart = if (inlineBytes != null) {
                val b64 = Base64.getEncoder().encodeToString(inlineBytes)
                JSONObject()
                    .put("type", "audio")
                    .put("data", b64)
                    .put("mime_type", "audio/wav")
            } else {
                val uploadedUri = uploadToFilesApi(audioFile, baseUrl, key.secret)
                    ?: return CloudCallResult.Failure("Could not upload large recording to Gemini Files API.")
                JSONObject()
                    .put("type", "audio")
                    .put("uri", uploadedUri)
                    .put("mime_type", "audio/wav")
            }
            submitInteraction(baseUrl, inputPart, key, customVocabulary, languageCodes, smartMode)
        } catch (t: Throwable) {
            CloudCallResult.Failure("Gemini Transcribe 1 error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /**
     * True last-resort audio transcription using a general Gemini Flash Lite model.
     * Always runs with a strictly verbatim prompt and tags the key label as fallback so it never
     * silently overrides or blocks dedicated `gemini-transcribe-1` key rotation.
     */
    fun transcribeAudioWithLlmFallback(
        audioFile: File,
        key: ApiKeyEntry,
        customVocabulary: List<String> = emptyList(),
    ): CloudCallResult {
        if (!audioFile.exists() || audioFile.length() <= 44L || audioFile.length() > INLINE_LIMIT_BYTES) {
            return CloudCallResult.Failure("Audio recording is unavailable for fallback transcription.")
        }
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        return try {
            val res = transcribeWithGenerateContent(
                baseUrl = baseUrl,
                wavBytes = audioFile.readBytes(),
                key = key,
                smartMode = false,
                customVocabulary = customVocabulary,
            )
            if (res is CloudCallResult.Success) {
                res.copy(keyLabel = "${res.keyLabel} (fallback)")
            } else {
                res
            }
        } catch (t: Throwable) {
            CloudCallResult.Failure("Gemini audio fallback error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun transcribeWithGenerateContent(
        baseUrl: String,
        wavBytes: ByteArray,
        key: ApiKeyEntry,
        smartMode: Boolean,
        customVocabulary: List<String>,
    ): CloudCallResult {
        val body = buildAudioGenerateContentJson(wavBytes, smartMode, customVocabulary)
        var lastFailure = CloudCallResult.Failure("Gemini audio fallback failed.")
        for (modelId in FALLBACK_AUDIO_MODELS) {
            val resp = runCatching {
                postJson(
                    url = "$baseUrl/v1beta/models/$modelId:generateContent",
                    headers = mapOf("x-goog-api-key" to key.secret),
                    body = body,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                )
            }.getOrNull() ?: continue
            if (resp.code in 200..299) {
                val text = PolishAndOpenAiClient.parseGenerateContentText(resp.body)
                if (text.isNotBlank()) {
                    return CloudCallResult.Success(text, EngineTag.GEMINI_BATCH_1, key.label)
                }
            } else {
                lastFailure = CloudCallResult.Failure(
                    message = extractErrorMessage(resp.body, "Gemini audio HTTP ${resp.code}"),
                    httpStatus = resp.code,
                    retryAfterMs = resp.retryAfterMs,
                )
                if (resp.code != 404 && resp.code != 429) return lastFailure
            }
        }
        return lastFailure
    }

    private fun submitInteraction(
        baseUrl: String,
        inputPart: JSONObject,
        key: ApiKeyEntry,
        customVocabulary: List<String>,
        languageCodes: List<String>,
        smartMode: Boolean,
    ): CloudCallResult {
        return try {
            val body = buildInteractionRequestJson(inputPart, customVocabulary, languageCodes, smartMode)

            val resp = postJson(
                url = "$baseUrl/v1beta/interactions",
                headers = mapOf("x-goog-api-key" to key.secret),
                body = body.toString(),
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
            )
            if (resp.code !in 200..299) {
                return CloudCallResult.Failure(
                    message = extractErrorMessage(resp.body, "Gemini Transcribe 1 HTTP ${resp.code}"),
                    httpStatus = resp.code,
                    retryAfterMs = resp.retryAfterMs,
                )
            }
            val text = parseInteractionText(resp.body)
            if (text.isBlank()) {
                CloudCallResult.Failure("Gemini Transcribe 1 returned an empty transcript.", resp.code)
            } else {
                CloudCallResult.Success(text = text, engine = EngineTag.GEMINI_BATCH_1, keyLabel = key.label)
            }
        } catch (t: Throwable) {
            CloudCallResult.Failure("Gemini Transcribe 1 error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun uploadToFilesApi(file: File, baseUrl: String, apiKey: String): String? {
        val startConn = (URL("$baseUrl/upload/v1beta/files").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("x-goog-api-key", apiKey)
            setRequestProperty("X-Goog-Upload-Protocol", "resumable")
            setRequestProperty("X-Goog-Upload-Command", "start")
            setRequestProperty("X-Goog-Upload-Header-Content-Length", file.length().toString())
            setRequestProperty("X-Goog-Upload-Header-Content-Type", "audio/wav")
            setRequestProperty("Content-Type", "application/json")
        }
        val meta = JSONObject().put("file", JSONObject().put("display_name", file.name)).toString()
        startConn.outputStream.use { it.write(meta.toByteArray(Charsets.UTF_8)) }
        if (startConn.responseCode !in 200..299) return null
        val uploadUrl = startConn.getHeaderField("X-Goog-Upload-URL") ?: return null
        startConn.disconnect()

        val uploadConn = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setFixedLengthStreamingMode(file.length())
            setRequestProperty("Content-Length", file.length().toString())
            setRequestProperty("X-Goog-Upload-Offset", "0")
            setRequestProperty("X-Goog-Upload-Command", "upload, finalize")
        }
        uploadConn.outputStream.use { out ->
            file.inputStream().use { input -> input.copyTo(out) }
        }
        val body = readResponseBody(uploadConn)
        val ok = uploadConn.responseCode in 200..299
        uploadConn.disconnect()
        if (!ok) return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        return json.optJSONObject("file")?.optString("uri")?.takeIf { it.isNotBlank() }
    }

    companion object {
        const val MODEL_ID = "gemini-transcribe-1"
        private const val INLINE_LIMIT_BYTES = 15L * 1024L * 1024L

        fun buildInteractionRequestJson(
            inputPart: JSONObject,
            customVocabulary: List<String> = emptyList(),
            languageCodes: List<String> = emptyList(),
            smartMode: Boolean = false,
        ): JSONObject {
            val vocab = customVocabulary
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(me.kavishdevar.librepods.flow.asr.model.VocabularyPacks.MAX_API_HINT_TERMS)

            val transcriptionConfig = JSONObject().apply {
                put("mode", if (smartMode) "smart" else JSONObject().put("type", "verbatim"))
                // Naming the language helps accuracy; an empty list means "detect it".
                if (languageCodes.isNotEmpty()) {
                    put("language_codes", JSONArray(languageCodes))
                }
                if (vocab.isNotEmpty()) {
                    put("custom_vocabulary", JSONArray(vocab))
                }
            }

            return JSONObject()
                .put("model", MODEL_ID)
                .put("input", JSONArray().put(inputPart))
                .put(
                    "generation_config",
                    JSONObject().put("transcription_config", transcriptionConfig)
                )
        }

        fun parseInteractionText(rawJson: String): String {
            val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ""
            json.optString("output_text").trim().takeIf { it.isNotEmpty() }?.let { return it }
            json.optString("outputText").trim().takeIf { it.isNotEmpty() }?.let { return it }
            val outputs = json.optJSONArray("outputs") ?: json.optJSONArray("steps")
            if (outputs != null) {
                val sb = StringBuilder()
                for (i in 0 until outputs.length()) {
                    val item = outputs.optJSONObject(i) ?: continue
                    if (item.optString("type") in setOf("thought", "user_input")) continue
                    val direct = item.optString("text").trim()
                    if (direct.isNotEmpty()) {
                        if (sb.isNotEmpty()) sb.append('\n')
                        sb.append(direct)
                    }
                    val content = item.optJSONArray("content")
                    if (content != null) {
                        for (j in 0 until content.length()) {
                            val c = content.optJSONObject(j) ?: continue
                            val t = c.optString("text").trim()
                            if (t.isNotEmpty()) {
                                if (sb.isNotEmpty()) sb.append('\n')
                                sb.append(t)
                            }
                        }
                    }
                }
                if (sb.isNotEmpty()) return sb.toString().trim()
            }
            return ""
        }

        val FALLBACK_AUDIO_MODELS: List<String> = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
        )

        fun buildAudioGenerateContentJson(
            wavBytes: ByteArray,
            smartMode: Boolean,
            customVocabulary: List<String>,
        ): String {
            val vocab = customVocabulary
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(100)
            val prompt = buildString {
                append("Transcribe this audio verbatim. Keep every word and detail the speaker says. ")
                if (smartMode) {
                    append("Only remove spoken filler words (um, uh, er, ah, hmm) and repeated word stutters — never rewrite or summarize. ")
                }
                append("Output ONLY the transcript with no preamble or quotes.")
                if (vocab.isNotEmpty()) {
                    append(" Preferred spellings: ")
                    append(vocab.joinToString(", "))
                    append(".")
                }
            }
            val b64 = Base64.getEncoder().encodeToString(wavBytes)
            val parts = JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "audio/wav")
                            .put("data", b64)
                    )
                )
            return JSONObject()
                .put("generationConfig", JSONObject().put("temperature", 0.0))
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .toString()
        }
    }
}

/** Text tidy-up (Google, Cohere, OpenRouter) and OpenAI-compatible transcription. */
class PolishAndOpenAiClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 90_000,
) {
    fun transcribePcm16(
        pcm16Le: ByteArray,
        key: ApiKeyEntry,
        customVocabulary: List<String>,
        model: String = OPENAI_TRANSCRIBE_MODEL,
    ): CloudCallResult {
        if (pcm16Le.isEmpty()) return CloudCallResult.Failure("Audio chunk is empty.")
        return transcribeWavBytes(WavEncoding.pcm16ToWavBytes(pcm16Le), "chunk.wav", key, customVocabulary, model)
    }

    fun transcribeWav(
        audioFile: File,
        key: ApiKeyEntry,
        customVocabulary: List<String>,
        model: String = OPENAI_TRANSCRIBE_MODEL,
    ): CloudCallResult {
        if (!audioFile.exists() || audioFile.length() <= 44L) {
            return CloudCallResult.Failure("Audio file is empty or missing.")
        }
        val wavBytes = runCatching { audioFile.readBytes() }.getOrElse {
            return CloudCallResult.Failure("Could not read audio file: ${it.message}")
        }
        return transcribeWavBytes(wavBytes, audioFile.name, key, customVocabulary, model)
    }

    fun transcribeWavBytes(
        wavBytes: ByteArray,
        fileName: String,
        key: ApiKeyEntry,
        customVocabulary: List<String>,
        model: String = OPENAI_TRANSCRIBE_MODEL,
    ): CloudCallResult {
        if (wavBytes.size <= 44) return CloudCallResult.Failure("Audio file is empty or missing.")
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        val boundary = "----FlowBoundary${UUID.randomUUID()}"
        val endpoint = "$baseUrl/audio/transcriptions"
        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer ${key.secret}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            val payload = ByteArrayOutputStream()
            fun addField(name: String, value: String) {
                payload.write("--$boundary\r\n".toByteArray())
                payload.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                payload.write(value.toByteArray(Charsets.UTF_8))
                payload.write("\r\n".toByteArray())
            }
            addField("model", model)
            addField("response_format", "json")
            val promptBias = customVocabulary.take(40).joinToString(", ")
            if (promptBias.isNotBlank()) {
                addField("prompt", promptBias)
            }
            payload.write("--$boundary\r\n".toByteArray())
            payload.write("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n".toByteArray())
            payload.write("Content-Type: audio/wav\r\n\r\n".toByteArray())
            payload.write(wavBytes)
            payload.write("\r\n--$boundary--\r\n".toByteArray())

            conn.outputStream.use { it.write(payload.toByteArray()) }
            val code = conn.responseCode
            val body = readResponseBody(conn)
            val retryAfter = parseRetryAfterMs(conn.getHeaderField("Retry-After"))
            conn.disconnect()

            if (code !in 200..299) {
                return CloudCallResult.Failure(
                    message = extractErrorMessage(body, "Audio transcription HTTP $code"),
                    httpStatus = code,
                    retryAfterMs = retryAfter,
                )
            }
            val text = runCatching { JSONObject(body).optString("text").trim() }.getOrDefault("")
            if (text.isBlank()) {
                CloudCallResult.Failure("Transcription endpoint returned empty text.", code)
            } else {
                CloudCallResult.Success(text = text, engine = EngineTag.CUSTOM_ENDPOINT, keyLabel = key.label)
            }
        } catch (t: Throwable) {
            CloudCallResult.Failure("Batch transcription error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun polishTranscript(
        rawTranscript: String,
        persona: DictationPersona,
        targetAppName: String?,
        customVocabulary: List<String>,
        key: ApiKeyEntry,
        modelOverride: String? = null,
        fromChunkedStream: Boolean = false,
        systemPromptOverride: String? = null,
    ): CloudCallResult {
        if (rawTranscript.isBlank() || (persona == DictationPersona.VERBATIM && systemPromptOverride == null)) {
            return CloudCallResult.Success(rawTranscript.trim(), EngineTag.LOCAL_CLEAN_POLISH, key.label)
        }
        val systemPrompt = systemPromptOverride ?: ContextPromptBuilder.buildSystemPrompt(
            persona = persona,
            targetAppName = targetAppName,
            customVocabulary = customVocabulary,
            fromChunkedStream = fromChunkedStream,
        )
        return when (key.vendor) {
            ApiVendor.GOOGLE_AI_STUDIO -> polishWithGemini(
                rawTranscript = rawTranscript,
                systemPrompt = systemPrompt,
                key = key,
                modelId = modelOverride ?: GEMINI_POLISH_MODEL,
            )
            ApiVendor.COHERE -> {
                val cohereModel = me.kavishdevar.librepods.flow.asr.model.CohereTextModel.entries
                    .firstOrNull { it.modelId == modelOverride }
                    ?: me.kavishdevar.librepods.flow.asr.model.CohereTextModel.COMMAND_R7B_LIGHT
                CohereChatPolishClient(connectTimeoutMs, readTimeoutMs).polishTranscript(
                    rawTranscript = rawTranscript,
                    persona = persona,
                    targetAppName = targetAppName,
                    customVocabulary = customVocabulary,
                    key = key,
                    model = cohereModel,
                    fromChunkedStream = fromChunkedStream,
                    systemPromptOverride = systemPromptOverride,
                )
            }
            ApiVendor.OPENAI_COMPATIBLE, ApiVendor.OPENROUTER ->
                polishWithChatCompletions(rawTranscript, systemPrompt, key, modelOverride)
        }
    }

    private fun polishWithGemini(
        rawTranscript: String,
        systemPrompt: String,
        key: ApiKeyEntry,
        modelId: String = GEMINI_POLISH_MODEL,
    ): CloudCallResult {
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        val body = buildGeminiGenerateContentJson(rawTranscript, systemPrompt, modelId)
        return try {
            val resp = postJson(
                url = "$baseUrl/v1beta/models/$modelId:generateContent",
                headers = mapOf("x-goog-api-key" to key.secret),
                body = body,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
            )
            if (resp.code !in 200..299) {
                return CloudCallResult.Failure(
                    message = extractErrorMessage(resp.body, "Gemini polish HTTP ${resp.code}"),
                    httpStatus = resp.code,
                    retryAfterMs = resp.retryAfterMs,
                )
            }
            val cleaned = parseGenerateContentText(resp.body)
                .ifBlank { GeminiBatchTranscribeClient.parseInteractionText(resp.body) }
                .ifBlank { rawTranscript.trim() }
            CloudCallResult.Success(cleaned, EngineTag.GEMINI_POLISH, key.label)
        } catch (t: Throwable) {
            CloudCallResult.Failure("Gemini polish error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun polishWithChatCompletions(
        rawTranscript: String,
        systemPrompt: String,
        key: ApiKeyEntry,
        modelOverride: String?,
    ): CloudCallResult {
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        val model = modelOverride?.takeIf { it.isNotBlank() } ?: when (key.vendor) {
            ApiVendor.OPENROUTER -> "google/gemini-2.5-flash-lite"
            else -> "gpt-4o-mini"
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))
            .put(JSONObject().put("role", "user").put("content", rawTranscript))
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", 0.0)

        return try {
            val headers = buildMap {
                put("Authorization", "Bearer ${key.secret}")
                if (key.vendor == ApiVendor.OPENROUTER) put("X-Title", "pro Flow")
            }
            val resp = postJson(
                url = "$baseUrl/chat/completions",
                headers = headers,
                body = body.toString(),
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
            )
            if (resp.code !in 200..299) {
                return CloudCallResult.Failure(
                    message = extractErrorMessage(resp.body, "${key.vendor.displayName} polish HTTP ${resp.code}"),
                    httpStatus = resp.code,
                    retryAfterMs = resp.retryAfterMs,
                )
            }
            val cleaned = parseOpenAiChoiceText(resp.body).ifBlank { rawTranscript.trim() }
            CloudCallResult.Success(cleaned, EngineTag.CUSTOM_ENDPOINT, key.label)
        } catch (t: Throwable) {
            CloudCallResult.Failure("Polish error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    companion object {
        const val OPENAI_TRANSCRIBE_MODEL = "whisper-1"
        const val GEMINI_POLISH_MODEL = "gemini-3.5-flash-lite"

        /**
         * Ordered high-quota Gemini/Gemma polish cascade tried per Google key on 429/quota exhaustion.
         * Combined with 6 Google AI Studio keys this unlocks 3,000+ Flash Lite + 86K+ Gemma 4 requests/day.
         */
        val GEMINI_POLISH_CASCADE: List<String> = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemma-4-26b-a4b-it",
        )

        fun buildGeminiGenerateContentJson(
            rawTranscript: String,
            systemPrompt: String,
            modelId: String,
        ): String {
            val isGemma = modelId.startsWith("gemma-", ignoreCase = true)
            val genConfig = JSONObject().put("temperature", 0.0)
            // Minimal thinking on Gemini 3.5 Flash Lite gives fastest cleanup turnaround.
            if (modelId.startsWith("gemini-3.5-flash-lite", ignoreCase = true)) {
                genConfig.put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
            }
            val root = JSONObject().put("generationConfig", genConfig)
            if (isGemma) {
                // Inline system instructions for maximum compatibility with Gemma 4 instruction-tuned endpoints.
                val combined = "$systemPrompt\n\nTranscript to clean:\n$rawTranscript"
                root.put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", combined)))
                    )
                )
            } else {
                root.put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                )
                root.put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", rawTranscript)))
                    )
                )
            }
            return root.toString()
        }

        fun parseGenerateContentText(rawJson: String): String = runCatching {
            val json = JSONObject(rawJson)
            val parts = json.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts") ?: return@runCatching ""
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                if (p.optBoolean("thought", false)) continue
                val t = p.optString("text").trim()
                if (t.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(t)
                }
            }
            sb.toString().trim()
        }.getOrDefault("")

        fun parseOpenAiChoiceText(rawJson: String): String = runCatching {
            val json = JSONObject(rawJson)
            json.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?.trim()
                .orEmpty()
        }.getOrDefault("")
    }
}

private data class SimpleHttpResponse(
    val code: Int,
    val body: String,
    val retryAfterMs: Long?,
)

private fun postJson(
    url: String,
    headers: Map<String, String>,
    body: String,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
): SimpleHttpResponse {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        doOutput = true
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        setRequestProperty("Content-Type", "application/json; charset=utf-8")
        for ((k, v) in headers) setRequestProperty(k, v)
    }
    try {
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val respBody = readResponseBody(conn)
        val retryAfter = parseRetryAfterMs(conn.getHeaderField("Retry-After"))
        return SimpleHttpResponse(code, respBody, retryAfter)
    } finally {
        conn.disconnect()
    }
}

private fun readResponseBody(conn: HttpURLConnection): String {
    val stream = try {
        if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
    } catch (_: IOException) {
        conn.errorStream
    } ?: return ""
    return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}

private fun parseRetryAfterMs(header: String?): Long? {
    val seconds = header?.trim()?.toLongOrNull() ?: return null
    return (seconds * 1_000L).coerceIn(1_000L, 3_600_000L)
}

private fun extractErrorMessage(body: String, fallback: String): String = runCatching {
    val json = JSONObject(body)
    val err = json.optJSONObject("error")
    err?.optString("message")?.takeIf { it.isNotBlank() }
        ?: json.optString("message").takeIf { it.isNotBlank() }
        ?: fallback
}.getOrDefault(fallback)
