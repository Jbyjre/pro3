package me.kavishdevar.librepods.flow.dictation.controller

import java.io.File
import me.kavishdevar.librepods.flow.asr.engine.CloudCallResult
import me.kavishdevar.librepods.flow.asr.engine.CohereTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiBatchTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.OpenRouterTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.PolishAndOpenAiClient
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.local.LocalRuntimeRegistry
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.CohereSpeechModel
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import me.kavishdevar.librepods.flow.asr.model.SpeechProviderChoice
import me.kavishdevar.librepods.flow.asr.model.VocabularyPacks
import me.kavishdevar.librepods.flow.asr.model.WritingStyle
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.vault.FlowQuotaTracker

/** Writes out a finished recording, with a cloud service or with the on-phone model. */
internal class SpeechTranscriber(
    private val keyVault: FlowKeyVault,
    private val modelManager: LocalModelManager,
    private val localAsrClient: LocalAsrProcessClient,
    private val quotaTracker: FlowQuotaTracker?,
    private val geminiBatchClient: GeminiBatchTranscribeClient,
    private val cohereClient: CohereTranscribeClient,
    private val openRouterClient: OpenRouterTranscribeClient,
    private val polishClient: PolishAndOpenAiClient,
) {
    /** Cloud services, the one the user picked first. */
    fun cloud(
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
        // True last resort: only if every dedicated ASR model failed, try strictly-verbatim audio
        // transcription via Gemini Flash Lite so speech is never lost during an ASR endpoint outage.
        if (forcedVendor == null || forcedVendor == ApiVendor.GOOGLE_AI_STUDIO) {
            val vocab = VocabularyPacks.filterApiHintTerms(settings.customVocabulary)
            val fallbackKeys = keyVault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, ApiVendor.GOOGLE_AI_STUDIO)
            for (resolution in fallbackKeys) {
                val key = resolution.entry
                quotaTracker?.recordCall(ApiVendor.GOOGLE_AI_STUDIO)
                val res = geminiBatchClient.transcribeAudioWithLlmFallback(audioFile, key, vocab)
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

    fun isOnDeviceReady(settings: FlowSettings): Boolean =
        LocalRuntimeRegistry.currentRuntime().isAvailable && modelManager.isInstalled(settings.activeLocalModel)

    suspend fun onDevice(
        audioFile: File,
        settings: FlowSettings,
        style: WritingStyle = settings.writingStyle,
    ): CloudCallResult {
        val result = localAsrClient.transcribeWavFile(
            wavFile = audioFile,
            model = settings.activeLocalModel,
            threads = settings.localThreadCount,
            idleUnloadSeconds = settings.localIdleUnloadSeconds,
            language = settings.speechLanguage,
            cleanMode = style != WritingStyle.EXACT,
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

    companion object {
        /** Services that can apply the "smart" tidy-up to a whole recording themselves. */
        val TIDIES_OWN_TEXT = setOf(EngineTag.GEMINI_BATCH_1, EngineTag.COHERE_TRANSCRIBE_2, EngineTag.COHERE_TRANSCRIBE_NANO)
    }
}
