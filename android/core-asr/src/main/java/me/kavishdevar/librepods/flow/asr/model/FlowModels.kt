package me.kavishdevar.librepods.flow.asr.model

/**
 * Execution profile controlling how Flow routes live audio across cloud and on-device engines.
 */
enum class ExecutionMode(val label: String, val shortLabel: String, val summary: String) {
    CLOUD_PRIMARY(
        label = "Cloud + Offline Fallback",
        shortLabel = "Cloud",
        summary = "Lowest RAM and battery. Uses your chosen cloud speech engine and falls back to on-device or saved recovery offline.",
    ),
    LOCAL_ONLY(
        label = "Local Only (Privacy Lock)",
        shortLabel = "Local",
        summary = "Zero network traffic. Runs strictly on-device in the isolated :asr process.",
    ),
    DUAL_RACE(
        label = "Dual-Engine Race",
        shortLabel = "Race",
        summary = "Feeds Cloud and Local together from one mic tee and emits exactly one winner.",
    ),
}

/**
 * Arbitration heuristic used when [ExecutionMode.DUAL_RACE] is active.
 */
enum class RacingStrategy(val label: String, val summary: String) {
    GRACE_WINDOW(
        label = "Grace-Window Quality",
        summary = "If Local finishes first, wait briefly for Cloud SMART finalization before emitting Local.",
    ),
    FASTEST_VALID(
        label = "Fastest Valid First",
        summary = "Emit whichever engine passes sanity and hallucination checks first.",
    ),
    ADAPTIVE_HYBRID(
        label = "Adaptive Hybrid",
        summary = "Auto-downgrades racing to single-engine if the phone is warm or RAM headroom is tight.",
    ),
}

/**
 * Pluggable microphone source feeding Flow's single 16 kHz mono PCM fan-out bus.
 */
enum class AudioSourceKind(val label: String, val summary: String) {
    BUILT_IN_MIC(
        label = "Phone mic (keeps AirPods stereo)",
        summary = "Explicitly locks recording to the phone mic so AirPods stay in A2DP stereo with zero HFP lag or whisper gating.",
    ),
    AIRPODS_NATIVE_AAC_ELD(
        label = "AirPods native mic (Experimental)",
        summary = "Streams AAC-ELD directly over the AirPods link without HFP/SCO call mode when connected.",
    ),
    SYSTEM_DEFAULT(
        label = "Android default mic",
        summary = "Lets Android pick the active input device automatically.",
    ),
}

/**
 * Context-aware AI polishing persona selected automatically from the target app or overridden per re-polish.
 */
enum class DictationPersona(val label: String, val shortLabel: String, val instruction: String) {
    AUTO(
        label = "Exact Clean (Auto)",
        shortLabel = "Exact",
        instruction = "Keep the speaker's exact wording, phrasing, order of ideas, and emphasis unchanged. Only cut filler words (um, uh, er, ah, hmm) and repeated stutters, fix punctuation/spelling, and very carefully resolve explicit spoken self-corrections.",
    ),
    CLAUDE_PROMPT(
        label = "Exact Clean (No Rewrite)",
        shortLabel = "Exact",
        instruction = "Keep the speaker's EXACT wording, phrasing, order of ideas, and emphasis. NEVER reformat into headings, bullet lists, or formal prose; NEVER summarize, rephrase, or drop any detail. ONLY cut filler words (um, uh, er, ah, hmm, verbal filler), fix repeated stutters, fix punctuation/capitalization/spelling, and very carefully fix explicit spoken self-corrections where the speaker clearly takes back a phrase.",
    ),
    CASUAL_CHAT(
        label = "Casual Message",
        shortLabel = "Chat",
        instruction = "Keep the speaker's exact casual words and tone. Only cut ums/stutters, fix punctuation, and carefully resolve explicit self-corrections without rewriting.",
    ),
    EMAIL(
        label = "Clean Email / Prose",
        shortLabel = "Email",
        instruction = "Polish into clear, well-punctuated prose with natural paragraph breaks, removing spoken filler and stumbles while preserving the speaker's exact intent.",
    ),
    STRUCTURED_NOTES(
        label = "Structured Notes",
        shortLabel = "Notes",
        instruction = "Organize spoken thoughts into concise bullet points and clean headings where helpful, removing filler words and keeping technical terms intact.",
    ),
    VERBATIM(
        label = "Raw / Verbatim",
        shortLabel = "Raw",
        instruction = "Preserve the spoken words as faithfully as possible with light punctuation only.",
    ),
}

/**
 * Supported API vendors in the encrypted multi-key vault.
 */
enum class ApiVendor(
    val displayName: String,
    val defaultBaseUrl: String,
    val keyPrefixHint: String,
    val dashboardUrl: String,
) {
    GOOGLE_AI_STUDIO(
        displayName = "Google AI Studio",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
        keyPrefixHint = "AIza...",
        dashboardUrl = "https://aistudio.google.com/apikey",
    ),
    COHERE(
        displayName = "Cohere",
        defaultBaseUrl = "https://api.cohere.com/v2",
        keyPrefixHint = "co_... or trial key",
        dashboardUrl = "https://dashboard.cohere.com/api-keys",
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        keyPrefixHint = "sk-or-...",
        dashboardUrl = "https://openrouter.ai/settings/keys",
    ),
    OPENAI_COMPATIBLE(
        displayName = "OpenAI-Compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        keyPrefixHint = "sk-...",
        dashboardUrl = "https://platform.openai.com/api-keys",
    ),
}

/**
 * Official Cohere Transcribe 2 API model tiers.
 */
enum class CohereSpeechModel(
    val modelId: String,
    val openRouterId: String,
    val label: String,
    val summary: String,
) {
    POWER_2B(
        modelId = "cohere-transcribe-2.0",
        openRouterId = "cohere/transcribe-2",
        label = "Transcribe 2 (Power · 2B)",
        summary = "Highest accuracy (4.39% WER), noisy/accented speech, native Clean mode.",
    ),
    LIGHT_NANO(
        modelId = "cohere-transcribe-2.0-nano",
        openRouterId = "cohere/transcribe-2-nano",
        label = "Transcribe 2 Nano (Light · 450M)",
        summary = "Fastest lightweight API (5.22% WER), $0.03/hr on OpenRouter.",
    ),
}

/**
 * Official Cohere Command v2 Chat model tiers for fast or flagship polishing.
 */
enum class CohereTextModel(
    val modelId: String,
    val label: String,
    val summary: String,
) {
    COMMAND_A_POWER(
        modelId = "command-a-03-2025",
        label = "Command A (Power)",
        summary = "Cohere's flagship model for careful light cleanup that preserves your exact wording.",
    ),
    COMMAND_A_PLUS(
        modelId = "command-a-plus-05-2026",
        label = "Command A+ (Flagship)",
        summary = "Newest Cohere frontier reasoning and text model.",
    ),
    COMMAND_R7B_LIGHT(
        modelId = "command-r7b-12-2024",
        label = "Command R7B (Light · Fast)",
        summary = "Ultra-fast, low-cost 7B model for snappy dictation cleanup.",
    ),
}

/**
 * Plain-English primary speech-to-text engine selector.
 */
enum class SpeechProviderChoice(
    val label: String,
    val shortLabel: String,
    val summary: String,
) {
    AUTO(
        label = "Smart Auto",
        shortLabel = "Auto",
        summary = "Uses Gemini Live when a Google key is ready, else Cohere, OpenRouter, or on-device Nano.",
    ),
    GEMINI_LIVE(
        label = "Gemini Live 1 (Streaming)",
        shortLabel = "Gemini Live",
        summary = "Streaming WebSocket · Free 50K TPM/key (no per-chunk RPM burn) · real-time words.",
    ),
    COHERE_POWER(
        label = "Cohere Transcribe 2 (Power · 2B)",
        shortLabel = "Cohere 2B",
        summary = "Best accuracy · Free live preview with a Google key, then 1 Cohere 2B pass on Stop.",
    ),
    COHERE_LIGHT(
        label = "Cohere Transcribe 2 Nano (Light)",
        shortLabel = "Cohere Light",
        summary = "Direct Cohere API · 450M fast · Trial: 20 RPM, 1,000 calls/mo.",
    ),
    OPENROUTER_COHERE_POWER(
        label = "OpenRouter · Cohere 2B",
        shortLabel = "OR Cohere 2B",
        summary = "Pay-as-you-go via OpenRouter ($0.09/hr 2B; subject to OpenRouter availability).",
    ),
    OPENROUTER_COHERE_LIGHT(
        label = "OpenRouter · Cohere Nano",
        shortLabel = "OR Nano",
        summary = "Pay-as-you-go via OpenRouter ($0.03/hr Nano; subject to OpenRouter availability).",
    ),
    LOCAL_COHERE_NANO(
        label = "On-Device Cohere Nano (Offline)",
        shortLabel = "Local Nano",
        summary = "100% free & private on your phone via ONNX Runtime ARM64.",
    ),
}

/**
 * Small/flagship LLM selector used for post-transcription context formatting & chunk boundary smoothing.
 */
enum class PolishBrainChoice(
    val label: String,
    val shortLabel: String,
    val modelId: String?,
    val preferredVendor: ApiVendor?,
    val summary: String,
) {
    AUTO(
        label = "Automatic (Recommended)",
        shortLabel = "Auto",
        modelId = null,
        preferredVendor = null,
        summary = "Adds punctuation with your Google or Cohere key, then tidies on the phone. A check throws the answer away if any word changed.",
    ),
    LOCAL_CLEAN(
        label = "On this phone only",
        shortLabel = "Phone only",
        modelId = null,
        preferredVendor = null,
        summary = "No text is sent anywhere for tidying. Removes ums and stutters. Adds no punctuation.",
    ),
    GEMINI_35_FLASH_LITE(
        label = "Gemini 3.5 Flash Lite",
        shortLabel = "3.5 Lite",
        modelId = "gemini-3.5-flash-lite",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "15 RPM · 500/day per key (3,000/day across 6 keys). Ultra-fast minimal thinking light cleanup.",
    ),
    GEMINI_31_FLASH_LITE(
        label = "Gemini 3.1 Flash Lite",
        shortLabel = "3.1 Lite",
        modelId = "gemini-3.1-flash-lite",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "15 RPM · 500/day per key. Reliable low-latency light cleanup.",
    ),
    GEMMA_4_26B(
        label = "Gemma 4 26B (Huge Quota)",
        shortLabel = "Gemma 26B",
        modelId = "gemma-4-26b-a4b-it",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "30 RPM · 14.4K/day per key (86.4K/day across 6 keys!). Fast MoE light cleanup.",
    ),
    GEMMA_4_31B(
        label = "Gemma 4 31B",
        shortLabel = "Gemma 31B",
        modelId = "gemma-4-31b-it",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "30 RPM · 14.4K/day per key. Careful light cleanup with massive quota.",
    ),
    GEMINI_38_FLASH(
        label = "Gemini 3.8 Flash (Power)",
        shortLabel = "3.8 Flash",
        modelId = "gemini-3.8-flash",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "5 RPM · 20/day per key (120/day across 6 keys). Flagship light cleanup.",
    ),
    COHERE_POWER(
        label = "Cohere Command A (Power)",
        shortLabel = "Cmd A",
        modelId = "command-a-03-2025",
        preferredVendor = ApiVendor.COHERE,
        summary = "Cohere's strongest model for careful light cleanup.",
    ),
    COHERE_LIGHT(
        label = "Cohere Command R7B (Light)",
        shortLabel = "Cmd R7B",
        modelId = "command-r7b-12-2024",
        preferredVendor = ApiVendor.COHERE,
        summary = "Fast, lightweight Cohere light cleanup model.",
    ),
    OFF(
        label = "Off",
        shortLabel = "Off",
        modelId = null,
        preferredVendor = null,
        summary = "Keeps exactly what the speech engine returned.",
    ),
}

/**
 * Selectable Flow tab UI layout styles matching `pro`'s design quality.
 */
/** How dictated speech is written out. */
enum class WritingStyle(val label: String, val summary: String) {
    CLEAN(
        label = "Clean (Recommended)",
        summary = "Your words with punctuation. Ums, stutters and false starts are taken out.",
    ),
    EXACT(
        label = "Every word",
        summary = "Everything you said, including um and repeats, with punctuation.",
    ),
    SMART(
        label = "Smart rewrite",
        summary = "The speech service tidies and formats for you. It can change your wording, and Google also follows spoken commands like \"scratch that\".",
    ),
}

enum class FlowStudioStyle(val label: String, val summary: String) {
    APPLE_GLASS(
        label = "Apple Glass",
        summary = "Matches your AirPods and Phone tabs seamlessly with ambient glow and grouped cards.",
    ),
    COMPACT_PRO(
        label = "Compact Studio",
        summary = "Tighter hero and side-by-side status pills so recent dictations sit right in view.",
    ),
    FOCUS_MINIMAL(
        label = "Minimal Focus",
        summary = "Calm, distraction-free mic orb with live waveform and clean single-line status.",
    ),
}

/**
 * Selectable cross-app floating dictation UI styles.
 */
enum class FloatingUiStyle(val label: String, val summary: String) {
    WISPR_FLOW(
        label = "Wispr Flow",
        summary = "Sleek dark pill with loudness-reactive sound bars and 2-line live spoken words.",
    ),
    DYNAMIC_PILL(
        label = "Liquid Glass Pill",
        summary = "Apple Liquid Glass capsule with reflective edges, live 5-6 spoken words, and quick controls.",
    ),
    FLOATING_ORB(
        label = "Liquid Glass Orb",
        summary = "Translucent Liquid Glass orb that sits cleanly anywhere with a 5-6 word bubble.",
    ),
    MINIMAL_BAR(
        label = "Slim Bar",
        summary = "Ultra-slim bar showing reactive bars, 5-6 spoken words, and 1-tap Done/Hide.",
    ),
}

/**
 * Selectable floating popup size multiplier applied instantly to both the quick-launch bubble and active popup.
 */
enum class BubbleSize(val label: String, val scale: Float) {
    COMPACT("Compact", 0.88f),
    STANDARD("Standard", 1.0f),
    LARGE("Large", 1.14f),
}

/**
 * Preferred magnetic anchor edge for the floating pill / orb / quick-start bubble.
 */
enum class OverlayAnchorEdge {
    TOP_CENTER,
    LEFT_EDGE,
    RIGHT_EDGE,
}

/**
 * Hardware volume-button trigger modes handled via AccessibilityService `onKeyEvent`.
 */
enum class VolumeShortcutMode(val label: String, val summary: String) {
    OFF(
        label = "Off",
        summary = "Volume keys work normally without starting Flow.",
    ),
    BOTH_VOLUME_KEYS(
        label = "Press Vol Up + Down together",
        summary = "Starts or stops Flow instantly with zero accidental volume change.",
    ),
    HOLD_VOLUME_DOWN(
        label = "Hold Volume Down (0.5 s)",
        summary = "Quick tap still lowers volume; holding starts or stops Flow.",
    ),
    HOLD_VOLUME_UP(
        label = "Hold Volume Up (0.5 s)",
        summary = "Quick tap still raises volume; holding starts or stops Flow.",
    ),
    DOUBLE_PRESS_VOLUME_DOWN(
        label = "Double-press Volume Down",
        summary = "Two quick taps start or stop Flow from any app.",
    ),
}

/**
 * Runtime key-selection strategy for the multi-key vault.
 */
enum class KeyPolicy(val label: String, val summary: String) {
    MANUAL_ACTIVE(
        label = "Manual active profile",
        summary = "Always use the single profile you picked for each vendor. Safest default for Google Terms of Service.",
    ),
    PER_CAPABILITY(
        label = "Per-capability binding",
        summary = "Bind distinct keys to Live Streaming, Batch Recovery, and AI Polish independently.",
    ),
    EXPLICIT_FAILOVER(
        label = "Explicit quota/error failover",
        summary = "Stay on your primary key and fail over across all backup keys on HTTP 429 / auth errors, tracking cooldowns.",
    ),
    ROUND_ROBIN_POOL(
        label = "Pool rotation (all keys)",
        summary = "Smoothly rotate across all enabled keys (ideal for spreading load across your 6 Google AI Studio keys).",
    ),
}

/**
 * Distinct dictation capabilities that can bind to separate keys under [KeyPolicy.PER_CAPABILITY].
 */
enum class KeyCapability(val label: String) {
    LIVE_STREAMING("Live streaming"),
    BATCH_RECOVERY("Batch recovery"),
    AI_POLISH("Light cleanup"),
}

/**
 * On-device local speech models tailored for 8 GB ARM64 devices (Exynos 2500 / Tensor).
 */
enum class LocalModelKind(
    val id: String,
    val displayName: String,
    val architectureNote: String,
    val approxSizeMb: Int,
    val approxRamMb: Int,
    val maxChunkSeconds: Int,
    val recommendedThreads: Int,
    val downloadUrl: String,
    val fileName: String,
    val isMultiFileBundle: Boolean = false,
) {
    COHERE_TRANSCRIBE_NANO(
        id = "cohere-transcribe-2.0-nano",
        displayName = "Cohere Transcribe 2.0 Nano (450M)",
        architectureNote = "~5.2% WER, native Clean mode, Apache 2.0. Verified 284 MB download (~490 MB unpacked) running locally via ONNX Runtime ARM64.",
        approxSizeMb = 284,
        approxRamMb = 520,
        maxChunkSeconds = 32,
        recommendedThreads = 4,
        downloadUrl = "https://huggingface.co/whisperian/cohere-transcribe-2.0-nano-onnx/resolve/main/",
        fileName = "cohere-transcribe-2.0-nano",
        isMultiFileBundle = true,
    ),
    PARAKEET_TDT_06B(
        id = "parakeet-tdt-0.6b-v3-int8",
        displayName = "NVIDIA Parakeet TDT 0.6B v3 (Optional)",
        architectureNote = "Legacy single-file reference option. Use Cohere Transcribe 2.0 Nano above for verified on-device ONNX Runtime support.",
        approxSizeMb = 671,
        approxRamMb = 920,
        maxChunkSeconds = 45,
        recommendedThreads = 4,
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/encoder.int8.onnx",
        fileName = "parakeet-tdt-0.6b-v3.int8.onnx",
        isMultiFileBundle = false,
    ),
}

/**
 * Durable lifecycle status of a recorded dictation session.
 */
enum class SessionStatus(val label: String) {
    RECORDING("Recording"),
    PROCESSING("Cleaning"),
    COMPLETED("Completed"),
    NEEDS_RECOVERY("Needs recovery"),
    FAILED("Saved · Retry"),
}

/**
 * Engine identifier recorded with every transcript candidate for full auditability.
 */
enum class EngineTag(val label: String) {
    GEMINI_LIVE_1("Gemini Live 1"),
    GEMINI_BATCH_1("Gemini Transcribe 1"),
    GEMINI_POLISH("Gemini Flash Lite"),
    COHERE_TRANSCRIBE_2("Cohere Transcribe 2 (2B)"),
    COHERE_TRANSCRIBE_NANO("Cohere Transcribe 2 Nano"),
    COHERE_POLISH("Cohere Command"),
    OPENROUTER_COHERE("OpenRouter Cohere"),
    LOCAL_COHERE_NANO("Local Cohere Nano"),
    LOCAL_CLEAN_POLISH("Local Clean"),
    LOCAL_PARAKEET_TDT("Local Parakeet TDT"),
    LOCAL_DEVICE_STUB("Local Offline Queue"),
    CUSTOM_ENDPOINT("OpenAI-Compatible"),
}

/**
 * Durable record for a single dictation session backed by append-only WAV audio on disk.
 */
data class DictationSession(
    val id: Long,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val durationMs: Long,
    val audioPath: String,
    val audioBytes: Long,
    val targetPackage: String?,
    val targetAppName: String?,
    val persona: DictationPersona,
    val executionMode: ExecutionMode,
    val status: SessionStatus,
    val rawTranscript: String = "",
    val polishedTranscript: String = "",
    val alternateTranscript: String? = null,
    val winningEngine: EngineTag? = null,
    val alternateEngine: EngineTag? = null,
    val keyLabelUsed: String? = null,
    val errorMessage: String? = null,
    val waveformPeaks: List<Float> = emptyList(),
) {
    val bestText: String
        get() = polishedTranscript.ifBlank { rawTranscript }

    val hasAlternate: Boolean
        get() = !alternateTranscript.isNullOrBlank() && alternateTranscript != bestText
}

/**
 * User-configurable settings for Flow, stored atomically in `filesDir/flow/settings.json`.
 */
data class FlowSettings(
    val executionMode: ExecutionMode = ExecutionMode.CLOUD_PRIMARY,
    val racingStrategy: RacingStrategy = RacingStrategy.GRACE_WINDOW,
    val graceWindowMs: Long = DEFAULT_GRACE_WINDOW_MS,
    val audioSource: AudioSourceKind = AudioSourceKind.BUILT_IN_MIC,
    val whisperBoostEnabled: Boolean = false,
    val useUnprocessedAudio: Boolean = false,
    /** How the final text reads. Live preview is always word for word. */
    val writingStyle: WritingStyle = WritingStyle.CLEAN,
    /** After Stop, transcribe the whole recording again in one piece and use that text. */
    val finalAccuracyPassEnabled: Boolean = true,
    /** Pause music and videos while the microphone is listening so they are not picked up. */
    val pauseMediaWhileDictating: Boolean = true,
    val defaultPersona: DictationPersona = DictationPersona.AUTO,
    val autoPasteEnabled: Boolean = true,
    val keepOnClipboardAfterPaste: Boolean = false,
    val floatingPillEnabled: Boolean = true,
    val airPodsStemTriggersFlow: Boolean = false,
    val silenceDurationMs: Int = DEFAULT_SILENCE_MS,
    val customVocabulary: List<String> = DEFAULT_VOCABULARY,
    val activeLocalModel: LocalModelKind = LocalModelKind.COHERE_TRANSCRIBE_NANO,
    val localThreadCount: Int = EXYNOS_2500_RECOMMENDED_THREADS,
    val localIdleUnloadSeconds: Int = DEFAULT_LOCAL_IDLE_UNLOAD_SEC,
    val personaOverrides: Map<String, DictationPersona> = emptyMap(),
    // Flow v2/v3 additions
    val speechProvider: SpeechProviderChoice = SpeechProviderChoice.AUTO,
    val polishBrain: PolishBrainChoice = PolishBrainChoice.AUTO,
    val cohereSpeechModel: CohereSpeechModel = CohereSpeechModel.POWER_2B,
    val cohereTextModel: CohereTextModel = CohereTextModel.COMMAND_R7B_LIGHT,
    val speechLanguage: String = "en",
    val chunkedQueueEnabled: Boolean = true,
    val chunkCadenceMs: Int = DEFAULT_CHUNK_CADENCE_MS,
    val studioStyle: FlowStudioStyle = FlowStudioStyle.APPLE_GLASS,
    val floatingUiStyle: FloatingUiStyle = FloatingUiStyle.WISPR_FLOW,
    val showLiveWordTicker: Boolean = true,
    val ghostPreviewEnabled: Boolean = false,
    val showQuickBubbleOnTextFocus: Boolean = true,
    val persistentEdgeBubbleEnabled: Boolean = false,
    val overlayAnchorEdge: OverlayAnchorEdge = OverlayAnchorEdge.RIGHT_EDGE,
    val overlayYFraction: Float = DEFAULT_OVERLAY_Y_FRACTION,
    val overlayXFraction: Float = DEFAULT_OVERLAY_X_FRACTION,
    val hasCustomOverlayPosition: Boolean = false,
    val quickBubbleXFraction: Float = DEFAULT_QUICK_BUBBLE_X_FRACTION,
    val quickBubbleYFraction: Float = DEFAULT_QUICK_BUBBLE_Y_FRACTION,
    val hasCustomQuickBubblePosition: Boolean = false,
    val bubbleSize: BubbleSize = BubbleSize.STANDARD,
    val bubbleSnoozeMinutes: Int = DEFAULT_BUBBLE_SNOOZE_MINUTES,
    val cohereQuotaSaverSinglePass: Boolean = true,
    val volumeShortcutMode: VolumeShortcutMode = VolumeShortcutMode.OFF,
) {
    companion object {
        const val MIN_GRACE_WINDOW_MS = 200L
        const val DEFAULT_GRACE_WINDOW_MS = 450L
        const val MAX_GRACE_WINDOW_MS = 800L
        const val DEFAULT_SILENCE_MS = 2_000
        const val DEFAULT_CHUNK_CADENCE_MS = 2_000
        const val MIN_CHUNK_CADENCE_MS = 1_500
        const val MAX_CHUNK_CADENCE_MS = 4_000
        const val DEFAULT_OVERLAY_X_FRACTION = 0.92f
        const val DEFAULT_OVERLAY_Y_FRACTION = 0.52f
        const val DEFAULT_QUICK_BUBBLE_X_FRACTION = 0.94f
        const val DEFAULT_QUICK_BUBBLE_Y_FRACTION = 0.52f
        const val DEFAULT_BUBBLE_SNOOZE_MINUTES = 15
        const val MIN_BUBBLE_SNOOZE_MINUTES = 5
        const val MAX_BUBBLE_SNOOZE_MINUTES = 60
        const val MAX_CUSTOM_VOCABULARY = 1_000
        const val EXYNOS_2500_RECOMMENDED_THREADS = 4
        const val DEFAULT_LOCAL_IDLE_UNLOAD_SEC = 90

        val DEFAULT_VOCABULARY: List<String> = VocabularyPacks.DEFAULT_TERMS
    }
}

/**
 * Resolves the active cleanup persona.
 *
 * Defaults strictly to [DictationPersona.CLAUDE_PROMPT] (`Exact Clean`) unless the user explicitly
 * selects another persona or per-app override, so Flow never unexpectedly rewrites or reformats speech.
 */
object PersonaResolver {
    fun resolve(
        targetPackage: String?,
        requested: DictationPersona,
        overrides: Map<String, DictationPersona> = emptyMap(),
    ): DictationPersona {
        if (requested != DictationPersona.AUTO) return requested
        val pkg = targetPackage?.trim().orEmpty()
        if (pkg.isNotEmpty()) {
            overrides[pkg]?.takeIf { it != DictationPersona.AUTO }?.let { return it }
        }
        return DictationPersona.CLAUDE_PROMPT
    }
}
