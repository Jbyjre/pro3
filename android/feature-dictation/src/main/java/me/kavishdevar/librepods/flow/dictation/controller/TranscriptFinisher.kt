package me.kavishdevar.librepods.flow.dictation.controller

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.flow.asr.arbiter.FinalAccuracySelector
import me.kavishdevar.librepods.flow.asr.engine.CloudCallResult
import me.kavishdevar.librepods.flow.asr.engine.CohereChatPolishClient
import me.kavishdevar.librepods.flow.asr.engine.LocalTranscriptCleaner
import me.kavishdevar.librepods.flow.asr.engine.PolishAndOpenAiClient
import me.kavishdevar.librepods.flow.asr.engine.PolishFidelityGuard
import me.kavishdevar.librepods.flow.asr.engine.PunctuationGuard
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.CohereTextModel
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.PolishBrainChoice
import me.kavishdevar.librepods.flow.asr.model.WritingStyle
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.vault.FlowQuotaTracker

/** Turns a speech service's words into what gets typed: punctuation, tidy-up, or an email or notes layout. */
internal class TranscriptFinisher(
    private val scope: CoroutineScope,
    private val keyVault: FlowKeyVault,
    private val quotaTracker: FlowQuotaTracker?,
    private val polishClient: PolishAndOpenAiClient,
    private val punctuationClient: PolishAndOpenAiClient,
    private val cohereChatClient: CohereChatPolishClient,
    private val isOnline: () -> Boolean,
) {
    fun writingStyleFor(persona: DictationPersona, settings: FlowSettings): WritingStyle =
        if (persona == DictationPersona.VERBATIM) WritingStyle.EXACT else settings.writingStyle

    /** Turns the speech service's text into what gets typed, following the chosen writing style. */
    suspend fun finish(
        raw: String,
        persona: DictationPersona,
        targetAppName: String?,
        settings: FlowSettings,
        onDevice: Boolean,
        alreadyTidied: Boolean,
        fromChunkedStream: Boolean,
        onStatus: (String) -> Unit,
    ): String {
        if (raw.isBlank() || settings.polishBrain == PolishBrainChoice.OFF) return raw
        val style = writingStyleFor(persona, settings)
        val cloudAllowed = !onDevice && settings.polishBrain != PolishBrainChoice.LOCAL_CLEAN && isOnline()

        // Email and Notes personas are an explicit request to reshape the text.
        val formats = persona == DictationPersona.EMAIL || persona == DictationPersona.STRUCTURED_NOTES
        if (formats && cloudAllowed && style != WritingStyle.EXACT) {
            onStatus("Formatting as ${persona.shortLabel}...")
            val job = scope.async { polish(raw, persona, targetAppName, settings, fromChunkedStream) }
            val polished = withTimeoutOrNull(15_000L) { job.await() }
            job.cancel()
            if (polished is CloudCallResult.Success) {
                return PolishFidelityGuard.validate(raw, polished.text, persona, settings.customVocabulary)
            }
        }

        if (style == WritingStyle.SMART && alreadyTidied) return raw
        var text = raw
        if (cloudAllowed && PunctuationGuard.needsPunctuation(text)) {
            onStatus("Adding punctuation...")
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
    fun polish(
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
                val r = invokePolish(rawTranscript, persona, targetAppName, settings, resKey.entry, brain.modelId, fromChunkedStream)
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
        settings: FlowSettings,
        key: ApiKeyEntry,
        modelId: String?,
        fromChunkedStream: Boolean,
    ): CloudCallResult = when (key.vendor) {
        ApiVendor.COHERE -> {
            val cohereModel = CohereTextModel.entries.firstOrNull { it.modelId == modelId }
                ?: settings.cohereTextModel
            cohereChatClient.polishTranscript(rawTranscript, persona, targetAppName, settings.customVocabulary, key, cohereModel, fromChunkedStream)
        }
        else -> polishClient.polishTranscript(rawTranscript, persona, targetAppName, settings.customVocabulary, key, modelId, fromChunkedStream)
    }
}
