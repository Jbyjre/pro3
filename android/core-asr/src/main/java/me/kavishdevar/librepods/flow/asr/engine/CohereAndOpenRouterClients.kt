package me.kavishdevar.librepods.flow.asr.engine

import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.audio.WhisperNormalizer
import me.kavishdevar.librepods.flow.asr.model.CohereSpeechModel
import me.kavishdevar.librepods.flow.asr.model.CohereTextModel
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.UUID

/**
 * Official Cohere Transcribe 2 v2 API client (`POST https://api.cohere.com/v2/audio/transcriptions`).
 *
 * Verified against Cohere docs (Dec 2026):
 * - Supports `cohere-transcribe-2.0` (Power 2B) and `cohere-transcribe-2.0-nano` (Light 450M).
 * - Requires `language` field (`"en"` default avoids <4s auto-detect accuracy drop; `"auto"` supported).
 * - Supports `transcript_mode="clean"` (strips ums/uhs/stutters natively) or `"verbatim"`.
 * - Enforces 25 MB limit by auto-splitting long recordings at 20 MB PCM chunks.
 * - Guards against the "Quiet Clip" empty-string bug on <4.5 s clips with one gentle gain-boost retry.
 */
class CohereTranscribeClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 90_000,
) {
    fun transcribeFile(
        audioFile: File,
        key: ApiKeyEntry,
        model: CohereSpeechModel = CohereSpeechModel.POWER_2B,
        language: String = "en",
        cleanMode: Boolean = false,
    ): CloudCallResult {
        if (!audioFile.exists() || audioFile.length() <= 44L) {
            return CloudCallResult.Failure("Audio recording file is empty or missing.")
        }
        val wavBytes = runCatching { audioFile.readBytes() }.getOrElse {
            return CloudCallResult.Failure("Could not read recording file: ${it.message}")
        }
        return transcribeWavBytes(wavBytes, key, model, language, cleanMode)
    }

    fun transcribePcm16(
        pcm16Le: ByteArray,
        key: ApiKeyEntry,
        model: CohereSpeechModel = CohereSpeechModel.POWER_2B,
        language: String = "en",
        cleanMode: Boolean = false,
    ): CloudCallResult {
        if (pcm16Le.isEmpty()) return CloudCallResult.Failure("Empty audio chunk.")
        return transcribeWavBytes(WavEncoding.pcm16ToWavBytes(pcm16Le), key, model, language, cleanMode)
    }

    fun transcribeWavBytes(
        wavBytes: ByteArray,
        key: ApiKeyEntry,
        model: CohereSpeechModel = CohereSpeechModel.POWER_2B,
        language: String = "en",
        cleanMode: Boolean = false,
    ): CloudCallResult {
        if (wavBytes.size <= 44) return CloudCallResult.Failure("Audio recording is empty.")
        val engineTag = if (model == CohereSpeechModel.LIGHT_NANO) {
            EngineTag.COHERE_TRANSCRIBE_NANO
        } else {
            EngineTag.COHERE_TRANSCRIBE_2
        }
        val pcm = WavEncoding.extractPcm16(wavBytes)
        val durationMs = (pcm.size / 2L) * 1000L / AudioFormatSpec.SAMPLE_RATE

        // Split recordings above 24 MB cleanly to stay under Cohere's 25 MB hard upload cap.
        if (wavBytes.size > MAX_SINGLE_UPLOAD_BYTES) {
            val segments = WavEncoding.splitPcmIntoWavChunks(pcm, MAX_CHUNK_PCM_BYTES)
            val stitched = mutableListOf<String>()
            for (seg in segments) {
                when (val res = sendSingleUpload(seg, key, model, language, cleanMode, engineTag)) {
                    is CloudCallResult.Success -> if (res.text.isNotBlank()) stitched += res.text.trim()
                    is CloudCallResult.Failure -> return res
                }
            }
            val joined = stitched.joinToString(" ").trim()
            return if (joined.isNotBlank()) {
                CloudCallResult.Success(joined, engineTag, key.label)
            } else {
                CloudCallResult.Failure("Cohere returned an empty transcript.")
            }
        }

        val first = sendSingleUpload(wavBytes, key, model, language, cleanMode, engineTag)
        if (first is CloudCallResult.Success) return first

        // Quiet-clip empty retry guard: short quiet commands (<4.5 s) occasionally return "" from Cohere.
        if (first is CloudCallResult.Failure && first.httpStatus in 200..299 && durationMs in 200L..4_500L && pcm.isNotEmpty()) {
            val liftedPcm = WhisperNormalizer(enabled = true, fixedQuietGain = 2.0f, minSignalFloor = 0.001f).process(pcm)
            val retryWav = WavEncoding.pcm16ToWavBytes(liftedPcm)
            return sendSingleUpload(retryWav, key, model, language, cleanMode, engineTag)
        }
        return first
    }

    private fun sendSingleUpload(
        wavBytes: ByteArray,
        key: ApiKeyEntry,
        model: CohereSpeechModel,
        language: String,
        cleanMode: Boolean,
        engineTag: EngineTag,
    ): CloudCallResult {
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        val endpoint = "$baseUrl/audio/transcriptions"
        val boundary = "----FlowCohere${UUID.randomUUID()}"
        val payload = buildMultipartPayload(
            boundary = boundary,
            wavBytes = wavBytes,
            modelId = model.modelId,
            language = language.ifBlank { "en" },
            cleanMode = cleanMode,
        )
        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer ${key.secret}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            try {
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val body = readStreamBody(conn)
                val retryAfter = parseCohereRetryAfterMs(conn.getHeaderField("Retry-After"))
                if (code !in 200..299) {
                    return CloudCallResult.Failure(
                        message = extractCohereError(body, "Cohere Transcribe HTTP $code"),
                        httpStatus = code,
                        retryAfterMs = retryAfter,
                    )
                }
                val text = parseTranscriptionText(body)
                if (text.isBlank()) {
                    CloudCallResult.Failure("Cohere returned an empty transcript.", httpStatus = code)
                } else {
                    CloudCallResult.Success(text = text, engine = engineTag, keyLabel = key.label)
                }
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            CloudCallResult.Failure("Cohere Transcribe error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    companion object {
        private const val MAX_SINGLE_UPLOAD_BYTES = 24 * 1024 * 1024
        private const val MAX_CHUNK_PCM_BYTES = 20 * 1024 * 1024

        fun buildMultipartPayload(
            boundary: String,
            wavBytes: ByteArray,
            modelId: String = CohereSpeechModel.POWER_2B.modelId,
            language: String = "en",
            cleanMode: Boolean = false,
            temperature: String = "0.0",
        ): ByteArray = MultipartFormBuilder(boundary).apply {
            addField("model", modelId)
            addField("language", language.ifBlank { "en" })
            addField("transcript_mode", if (cleanMode) "clean" else "verbatim")
            addField("temperature", temperature)
            addFile("file", "audio.wav", "audio/wav", wavBytes)
        }.build()

        fun parseTranscriptionText(rawJson: String): String = runCatching {
            JSONObject(rawJson).optString("text").trim()
        }.getOrDefault("")
    }
}

/**
 * OpenRouter pay-as-you-go Cohere Transcribe 2 client (`POST https://openrouter.ai/api/v1/audio/transcriptions`).
 *
 * Verified against OpenRouter llms.txt (Dec 2026):
 * - `cohere/transcribe-2`: $0.000025/sec ($0.09/hr)
 * - `cohere/transcribe-2-nano`: $0.000008/sec (~$0.03/hr)
 */
class OpenRouterTranscribeClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 90_000,
) {
    fun transcribeFile(
        audioFile: File,
        key: ApiKeyEntry,
        model: CohereSpeechModel = CohereSpeechModel.LIGHT_NANO,
    ): CloudCallResult {
        if (!audioFile.exists() || audioFile.length() <= 44L) {
            return CloudCallResult.Failure("Audio recording file is empty or missing.")
        }
        val wavBytes = runCatching { audioFile.readBytes() }.getOrElse {
            return CloudCallResult.Failure("Could not read recording file: ${it.message}")
        }
        return transcribeWavBytes(wavBytes, key, model)
    }

    fun transcribePcm16(
        pcm16Le: ByteArray,
        key: ApiKeyEntry,
        model: CohereSpeechModel = CohereSpeechModel.LIGHT_NANO,
    ): CloudCallResult {
        if (pcm16Le.isEmpty()) return CloudCallResult.Failure("Empty audio chunk.")
        return transcribeWavBytes(WavEncoding.pcm16ToWavBytes(pcm16Le), key, model)
    }

    fun transcribeWavBytes(
        wavBytes: ByteArray,
        key: ApiKeyEntry,
        model: CohereSpeechModel = CohereSpeechModel.LIGHT_NANO,
    ): CloudCallResult {
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        val body = buildRequestJson(wavBytes, model.openRouterId)
        return try {
            val conn = (URL("$baseUrl/audio/transcriptions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer ${key.secret}")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Title", "pro Flow")
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val respBody = readStreamBody(conn)
                val retryAfter = parseCohereRetryAfterMs(conn.getHeaderField("Retry-After"))
                if (code !in 200..299) {
                    return CloudCallResult.Failure(
                        message = extractCohereError(respBody, "OpenRouter Transcribe HTTP $code"),
                        httpStatus = code,
                        retryAfterMs = retryAfter,
                    )
                }
                val text = CohereTranscribeClient.parseTranscriptionText(respBody)
                if (text.isBlank()) {
                    CloudCallResult.Failure("OpenRouter returned an empty transcript.", httpStatus = code)
                } else {
                    CloudCallResult.Success(text = text, engine = EngineTag.OPENROUTER_COHERE, keyLabel = key.label)
                }
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            CloudCallResult.Failure("OpenRouter Transcribe error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    companion object {
        fun buildRequestJson(wavBytes: ByteArray, openRouterModelId: String): String {
            val b64 = Base64.getEncoder().encodeToString(wavBytes)
            return JSONObject()
                .put("model", openRouterModelId)
                .put(
                    "input_audio",
                    JSONObject()
                        .put("data", b64)
                        .put("format", "wav")
                )
                .toString()
        }
    }
}

/**
 * Official Cohere v2 Chat client (`POST https://api.cohere.com/v2/chat`) used for post-transcription
 * sharpening with Command A (Power), Command A+, or Command R7B (Light).
 */
class CohereChatPolishClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) {
    fun polishTranscript(
        rawTranscript: String,
        persona: DictationPersona,
        targetAppName: String?,
        customVocabulary: List<String>,
        key: ApiKeyEntry,
        model: CohereTextModel = CohereTextModel.COMMAND_R7B_LIGHT,
        fromChunkedStream: Boolean = false,
        systemPromptOverride: String? = null,
    ): CloudCallResult {
        if (rawTranscript.isBlank() || (persona == DictationPersona.VERBATIM && systemPromptOverride == null)) {
            return CloudCallResult.Success(rawTranscript.trim(), EngineTag.COHERE_POLISH, key.label)
        }
        val systemPrompt = systemPromptOverride ?: ContextPromptBuilder.buildSystemPrompt(
            persona = persona,
            targetAppName = targetAppName,
            customVocabulary = customVocabulary,
            fromChunkedStream = fromChunkedStream,
        )
        val baseUrl = key.resolvedBaseUrl().trimEnd('/')
        val body = buildChatRequestJson(systemPrompt, rawTranscript, model.modelId)
        return try {
            val conn = (URL("$baseUrl/chat").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer ${key.secret}")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Client-Name", "pro-flow")
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val respBody = readStreamBody(conn)
                val retryAfter = parseCohereRetryAfterMs(conn.getHeaderField("Retry-After"))
                if (code !in 200..299) {
                    return CloudCallResult.Failure(
                        message = extractCohereError(respBody, "Cohere Chat HTTP $code"),
                        httpStatus = code,
                        retryAfterMs = retryAfter,
                    )
                }
                val cleaned = parseChatResponseText(respBody).ifBlank { rawTranscript.trim() }
                CloudCallResult.Success(cleaned, EngineTag.COHERE_POLISH, key.label)
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            CloudCallResult.Failure("Cohere Chat error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    companion object {
        fun buildChatRequestJson(systemPrompt: String, rawTranscript: String, modelId: String): String =
            JSONObject()
                .put("model", modelId)
                .put("temperature", 0.0)
                .put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", systemPrompt))
                        .put(JSONObject().put("role", "user").put("content", rawTranscript))
                )
                .toString()

        /** Parses Cohere v2 `message.content[].text` (falling back to OpenAI `choices[0].message.content`). */
        fun parseChatResponseText(rawJson: String): String = runCatching {
            val json = JSONObject(rawJson)
            val contentArr = json.optJSONObject("message")?.optJSONArray("content")
            if (contentArr != null) {
                val sb = StringBuilder()
                for (i in 0 until contentArr.length()) {
                    val part = contentArr.optJSONObject(i) ?: continue
                    val type = part.optString("type")
                    if (type.isBlank() || type == "text") {
                        val t = part.optString("text").trim()
                        if (t.isNotEmpty()) {
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(t)
                        }
                    }
                }
                if (sb.isNotEmpty()) return sb.toString().trim()
            }
            PolishAndOpenAiClient.parseOpenAiChoiceText(rawJson)
        }.getOrDefault("")
    }
}

private fun readStreamBody(conn: HttpURLConnection): String {
    val stream = try {
        if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
    } catch (_: IOException) {
        conn.errorStream
    } ?: return ""
    return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}

private fun parseCohereRetryAfterMs(header: String?): Long? {
    val seconds = header?.trim()?.toLongOrNull() ?: return null
    return (seconds * 1_000L).coerceIn(1_000L, 3_600_000L)
}

private fun extractCohereError(body: String, fallback: String): String = runCatching {
    val json = JSONObject(body)
    val err = json.optJSONObject("error")
    err?.optString("message")?.takeIf { it.isNotBlank() }
        ?: json.optString("message").takeIf { it.isNotBlank() }
        ?: fallback
}.getOrDefault(fallback)
