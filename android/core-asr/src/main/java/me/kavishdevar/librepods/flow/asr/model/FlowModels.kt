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
        label = "Auto (by app)",
        shortLabel = "Auto",
        instruction = "Match the formatting style to the target application automatically.",
    ),
    CLAUDE_PROMPT(
        label = "AI Prompt",
        shortLabel = "Prompt",
        instruction = "Remove filler words and false starts, resolve spoken self-corrections, preserve every technical requirement and nuance, and organize long thoughts into crisp paragraphs or numbered points ready for an AI assistant.",
    ),
    CASUAL_CHAT(
        label = "Casual Message",
        shortLabel = "Chat",
        instruction = "Keep the natural tone and brevity of a text message. Remove ums and stumbles, resolve self-corrections, and fix basic punctuation without making it overly formal.",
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
    GROQ(
        displayName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        keyPrefixHint = "gsk_...",
        dashboardUrl = "https://console.groq.com/keys",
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
        summary = "Cohere's flagship model for rich rewriting and structured emails/prompts.",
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
        summary = "Uses Gemini Live when a Google key is ready, else Cohere, OpenRouter, Groq, or on-device Nano.",
    ),
    GEMINI_LIVE(
        label = "Gemini Live 1 (Streaming)",
        shortLabel = "Gemini Live",
        summary = "Real-time WebSocket streaming with whisper pickup and 1,000-term vocabulary.",
    ),
    COHERE_POWER(
        label = "Cohere Transcribe 2 (Power · 2B)",
        shortLabel = "Cohere 2B",
        summary = "Direct Cohere API · highest accuracy (4.39% WER), 2s rolling queue, Clean mode.",
    ),
    COHERE_LIGHT(
        label = "Cohere Transcribe 2 Nano (Light)",
        shortLabel = "Cohere Light",
        summary = "Direct Cohere API · lightweight 450M speed with native Clean mode.",
    ),
    OPENROUTER_COHERE_POWER(
        label = "OpenRouter · Cohere 2B",
        shortLabel = "OR Cohere 2B",
        summary = "Pay-as-you-go $0.09/hr · unlimited beyond Cohere's 1,000/mo free trial.",
    ),
    OPENROUTER_COHERE_LIGHT(
        label = "OpenRouter · Cohere Nano",
        shortLabel = "OR Nano",
        summary = "Pay-as-you-go $0.03/hr · 33+ hours per $1.",
    ),
    LOCAL_COHERE_NANO(
        label = "On-Device Cohere Nano (Offline)",
        shortLabel = "Local Nano",
        summary = "100% free & private on your phone via ONNX Runtime ARM64.",
    ),
    GROQ_WHISPER(
        label = "Groq Whisper v3 Turbo",
        shortLabel = "Groq Whisper",
        summary = "Fast cloud batch transcription in 2s rolling chunks.",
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
        label = "Auto · Fastest high-quota",
        shortLabel = "Auto",
        modelId = null,
        preferredVendor = null,
        summary = "Cycles Gemini 3.5 Flash Lite -> 3.1 Flash Lite -> Gemma 4 26B across all Google keys, then Cohere / Groq.",
    ),
    GEMINI_35_FLASH_LITE(
        label = "Gemini 3.5 Flash Lite",
        shortLabel = "3.5 Lite",
        modelId = "gemini-3.5-flash-lite",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "15 RPM · 500/day per key (3,000/day across 6 keys). Ultra-fast minimal thinking.",
    ),
    GEMINI_31_FLASH_LITE(
        label = "Gemini 3.1 Flash Lite",
        shortLabel = "3.1 Lite",
        modelId = "gemini-3.1-flash-lite",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "15 RPM · 500/day per key. Reliable low-latency cleanup.",
    ),
    GEMMA_4_26B(
        label = "Gemma 4 26B (Huge Quota)",
        shortLabel = "Gemma 26B",
        modelId = "gemma-4-26b-a4b-it",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "30 RPM · 14.4K/day per key (86.4K/day across 6 keys!). Fast MoE cleanup.",
    ),
    GEMMA_4_31B(
        label = "Gemma 4 31B",
        shortLabel = "Gemma 31B",
        modelId = "gemma-4-31b-it",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "30 RPM · 14.4K/day per key. Stronger phrasing with massive quota.",
    ),
    GEMINI_38_FLASH(
        label = "Gemini 3.8 Flash (Power)",
        shortLabel = "3.8 Flash",
        modelId = "gemini-3.8-flash",
        preferredVendor = ApiVendor.GOOGLE_AI_STUDIO,
        summary = "5 RPM · 20/day per key (120/day across 6 keys). Flagship rewrite polish.",
    ),
    COHERE_POWER(
        label = "Cohere Command A (Power)",
        shortLabel = "Cmd A",
        modelId = "command-a-03-2025",
        preferredVendor = ApiVendor.COHERE,
        summary = "Cohere's strongest model for rich emails and structured prompts.",
    ),
    COHERE_LIGHT(
        label = "Cohere Command R7B (Light)",
        shortLabel = "Cmd R7B",
        modelId = "command-r7b-12-2024",
        preferredVendor = ApiVendor.COHERE,
        summary = "Fast, lightweight Cohere cleanup model.",
    ),
    GROQ_QWEN(
        label = "Groq Qwen 3.8 27B",
        shortLabel = "Qwen 27B",
        modelId = "qwen/qwen3.8-27b",
        preferredVendor = ApiVendor.GROQ,
        summary = "Blazing-fast sharpening via Groq.",
    ),
    OFF(
        label = "Off · Raw clean ASR",
        shortLabel = "Off",
        modelId = null,
        preferredVendor = null,
        summary = "Skip the LLM pass and keep the speech engine's direct transcript.",
    ),
}

/**
 * Selectable Flow tab UI layout styles matching `pro`'s design quality.
 */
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
    DYNAMIC_PILL(
        label = "Dynamic Pill",
        summary = "Dark-glass capsule matching the Dynamic Island with live 1–3 spoken words and quick controls.",
    ),
    FLOATING_ORB(
        label = "Magnetic Edge Orb",
        summary = "Sleek circular orb that snaps to the screen edge with a peek-out 1–3 word bubble.",
    ),
    MINIMAL_BAR(
        label = "Whisper Bar",
        summary = "Ultra-slim bar showing only a glowing dot, 1–3 spoken words, and 1-tap Done/Hide.",
    ),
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
    AI_POLISH("AI sharpening"),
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
    PROCESSING("Sharpening"),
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
    GROQ_WHISPER("Groq Whisper v3 Turbo"),
    GROQ_POLISH("Groq Qwen 3.8 27B"),
    LOCAL_COHERE_NANO("Local Cohere Nano"),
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
    val whisperBoostEnabled: Boolean = true,
    val useUnprocessedAudio: Boolean = false,
    val smartModeEnabled: Boolean = true,
    val postPolishEnabled: Boolean = true,
    val defaultPersona: DictationPersona = DictationPersona.AUTO,
    val autoPasteEnabled: Boolean = true,
    val keepOnClipboardAfterPaste: Boolean = true,
    val floatingPillEnabled: Boolean = true,
    val airPodsStemTriggersFlow: Boolean = false,
    val silenceDurationMs: Int = DEFAULT_SILENCE_MS,
    val customVocabulary: List<String> = DEFAULT_VOCABULARY,
    val activeLocalModel: LocalModelKind = LocalModelKind.COHERE_TRANSCRIBE_NANO,
    val localThreadCount: Int = EXYNOS_2500_RECOMMENDED_THREADS,
    val localIdleUnloadSeconds: Int = DEFAULT_LOCAL_IDLE_UNLOAD_SEC,
    val personaOverrides: Map<String, DictationPersona> = emptyMap(),
    // Flow v2 additions
    val speechProvider: SpeechProviderChoice = SpeechProviderChoice.AUTO,
    val polishBrain: PolishBrainChoice = PolishBrainChoice.AUTO,
    val cohereSpeechModel: CohereSpeechModel = CohereSpeechModel.POWER_2B,
    val cohereTextModel: CohereTextModel = CohereTextModel.COMMAND_R7B_LIGHT,
    val speechLanguage: String = "en",
    val chunkedQueueEnabled: Boolean = true,
    val chunkCadenceMs: Int = DEFAULT_CHUNK_CADENCE_MS,
    val studioStyle: FlowStudioStyle = FlowStudioStyle.APPLE_GLASS,
    val floatingUiStyle: FloatingUiStyle = FloatingUiStyle.DYNAMIC_PILL,
    val showLiveWordTicker: Boolean = true,
    val ghostPreviewEnabled: Boolean = false,
    val persistentEdgeBubbleEnabled: Boolean = false,
    val overlayAnchorEdge: OverlayAnchorEdge = OverlayAnchorEdge.TOP_CENTER,
    val overlayYFraction: Float = DEFAULT_OVERLAY_Y_FRACTION,
    val volumeShortcutMode: VolumeShortcutMode = VolumeShortcutMode.OFF,
) {
    companion object {
        const val MIN_GRACE_WINDOW_MS = 200L
        const val DEFAULT_GRACE_WINDOW_MS = 450L
        const val MAX_GRACE_WINDOW_MS = 800L
        const val DEFAULT_SILENCE_MS = 1_500
        const val DEFAULT_CHUNK_CADENCE_MS = 2_000
        const val MIN_CHUNK_CADENCE_MS = 1_500
        const val MAX_CHUNK_CADENCE_MS = 4_000
        const val DEFAULT_OVERLAY_Y_FRACTION = 0.09f
        const val MAX_CUSTOM_VOCABULARY = 1_000
        const val EXYNOS_2500_RECOMMENDED_THREADS = 4
        const val DEFAULT_LOCAL_IDLE_UNLOAD_SEC = 90

        val DEFAULT_VOCABULARY: List<String> = VocabularyPacks.DEFAULT_TERMS
    }
}

/**
 * Resolves the active polishing persona from the foreground app package name and user overrides.
 */
object PersonaResolver {
    private val aiPromptPackages = setOf(
        "com.anthropic.claude",
        "com.openai.chatgpt",
        "com.google.android.apps.bard",
        "ai.perplexity.app.android",
        "com.deepseek.chat",
        "com.github.android",
        "com.termux",
    )

    private val chatPackages = setOf(
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.whatsapp",
        "org.telegram.messenger",
        "com.discord",
        "com.Slack",
        "com.instagram.android",
        "com.snapchat.android",
        "org.thoughtcrime.securesms",
    )

    private val emailPackages = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.samsung.android.email.provider",
        "ch.protonmail.android",
    )

    private val notesPackages = setOf(
        "com.samsung.android.app.notes",
        "com.google.android.keep",
        "notion.id",
        "md.obsidian",
        "com.google.android.apps.docs",
    )

    fun resolve(
        targetPackage: String?,
        requested: DictationPersona,
        overrides: Map<String, DictationPersona> = emptyMap(),
    ): DictationPersona {
        if (requested != DictationPersona.AUTO) return requested
        val pkg = targetPackage?.trim().orEmpty()
        if (pkg.isEmpty()) return DictationPersona.CLAUDE_PROMPT
        overrides[pkg]?.takeIf { it != DictationPersona.AUTO }?.let { return it }
        return when {
            pkg in aiPromptPackages || pkg.contains("claude", ignoreCase = true) || pkg.contains("chatgpt", ignoreCase = true) ->
                DictationPersona.CLAUDE_PROMPT
            pkg in chatPackages || pkg.contains("messag", ignoreCase = true) ->
                DictationPersona.CASUAL_CHAT
            pkg in emailPackages || pkg.contains("mail", ignoreCase = true) ->
                DictationPersona.EMAIL
            pkg in notesPackages || pkg.contains("note", ignoreCase = true) ->
                DictationPersona.STRUCTURED_NOTES
            else -> DictationPersona.EMAIL
        }
    }
}
