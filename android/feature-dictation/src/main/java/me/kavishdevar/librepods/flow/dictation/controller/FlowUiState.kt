package me.kavishdevar.librepods.flow.dictation.controller

import android.graphics.Rect
import me.kavishdevar.librepods.flow.asr.audio.WaveformSnapshot
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode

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
