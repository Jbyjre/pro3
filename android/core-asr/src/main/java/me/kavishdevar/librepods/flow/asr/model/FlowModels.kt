package me.kavishdevar.librepods.flow.asr.model

/**
 * Execution profile controlling how Flow routes live audio across cloud and on-device engines.
 */
enum class ExecutionMode(val label: String, val shortLabel: String, val summary: String) {
    CLOUD_PRIMARY(
        label = "Cloud + Offline Fallback",
        shortLabel = "Cloud",
        summary = "Lowest RAM and battery. Streams to Gemini Live and falls back to local or saved recovery when offline.",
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
        summary = "Explicitly locks recording to the S26 FE mic so AirPods stay in A2DP stereo with zero HFP lag or whisper gating.",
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
) {
    GOOGLE_AI_STUDIO(
        displayName = "Google AI Studio",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
        keyPrefixHint = "AIza...",
    ),
    GROQ(
        displayName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        keyPrefixHint = "gsk_...",
    ),
    COHERE(
        displayName = "Cohere",
        defaultBaseUrl = "https://api.cohere.com/v2",
        keyPrefixHint = "co_...",
    ),
    OPENAI_COMPATIBLE(
        displayName = "OpenAI-Compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        keyPrefixHint = "sk-...",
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
        summary = "Stay on your primary key and fail over to a backup only on HTTP 429 / auth errors, tracking cooldowns.",
    ),
    ROUND_ROBIN_POOL(
        label = "Pool rotation (opt-in)",
        summary = "Rotate across enabled keys for vendors or projects where multi-key pooling is permitted.",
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
 * On-device local speech models tailored for 8 GB ARM64 devices (Exynos 2500).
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
) {
    COHERE_TRANSCRIBE_NANO(
        id = "cohere-transcribe-2.0-nano",
        displayName = "Cohere Transcribe 2.0 Nano (450M)",
        architectureNote = "~5.2% WER, native Clean mode. Uses 32 s local VAD chunking to stay under its 35 s window.",
        approxSizeMb = 482,
        approxRamMb = 720,
        maxChunkSeconds = 32,
        recommendedThreads = 4,
        downloadUrl = "https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano-onnx/resolve/main/model.int8.onnx",
        fileName = "cohere-transcribe-2.0-nano.int8.onnx",
    ),
    PARAKEET_TDT_06B(
        id = "parakeet-tdt-0.6b-v3-int8",
        displayName = "NVIDIA Parakeet TDT 0.6B v3 (int8)",
        architectureNote = "Fast ARM64 transducer (~0.09 RTF) with strong silence/whisper hallucination resistance.",
        approxSizeMb = 671,
        approxRamMb = 920,
        maxChunkSeconds = 45,
        recommendedThreads = 4,
        downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main/encoder.int8.onnx",
        fileName = "parakeet-tdt-0.6b-v3.int8.onnx",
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
) {
    companion object {
        const val MIN_GRACE_WINDOW_MS = 200L
        const val DEFAULT_GRACE_WINDOW_MS = 450L
        const val MAX_GRACE_WINDOW_MS = 800L
        const val DEFAULT_SILENCE_MS = 1_500
        const val MAX_CUSTOM_VOCABULARY = 1_000
        const val EXYNOS_2500_RECOMMENDED_THREADS = 4
        const val DEFAULT_LOCAL_IDLE_UNLOAD_SEC = 90

        val DEFAULT_VOCABULARY: List<String> = listOf(
            "Antigravity",
            "Claude",
            "Claude Code",
            "Artifact",
            "LibrePods",
            "One UI",
            "Exynos",
            "AirPods Pro",
            "Gemini",
            "Groq",
            "Jetpack Compose",
            "Kotlin",
            "Gradle",
            "WebSocket",
            "ONNX",
        )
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
