package me.kavishdevar.librepods.flow.asr.model

/**
 * Curated custom vocabulary packs tuned for AI agent prompts, professional emails,
 * and Jake's Samsung Galaxy S26 FE / Pixel 6 Pro / AirPods Pro 3 / `pro` workflow.
 */
data class VocabularyPack(
    val id: String,
    val title: String,
    val subtitle: String,
    val terms: List<String>,
)

object VocabularyPacks {
    val LEGACY_STARTER_VOCAB: Set<String> = setOf(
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

    val AI_AND_AGENTS = VocabularyPack(
        id = "ai_agents",
        title = "AI & Agents",
        subtitle = "Models, prompting, coding tools, and API terms",
        terms = listOf(
            "Antigravity",
            "Claude",
            "Claude Code",
            "Anthropic",
            "Opus",
            "Sonnet",
            "Haiku",
            "Artifact",
            "Gemini",
            "Gemini Live",
            "Google AI Studio",
            "Gemma",
            "Cohere",
            "Cohere Transcribe",
            "Command A",
            "Command R7B",
            "OpenRouter",
            "Groq",
            "Qwen",
            "Parakeet",
            "Whisper",
            "ExecuTorch",
            "ONNX",
            "GGUF",
            "LLM",
            "MCP",
            "API",
            "SDK",
            "JSON",
            "YAML",
            "Markdown",
            "GitHub",
            "pull request",
            "commit",
            "branch",
            "deploy",
            "prompt",
            "system prompt",
            "context window",
            "token",
            "rate limit",
            "RPM",
            "TPM",
            "RPD",
            "RAG",
            "WER",
            "VAD",
            "WebSocket",
            "webhook",
            "CLI",
            "IDE",
            "sub-agent",
            "orchestrator",
            "SKILL.md",
            "CLAUDE.md",
        ),
    )

    val EMAILS_AND_WORK = VocabularyPack(
        id = "emails_work",
        title = "Emails & Work",
        subtitle = "Clear phrasing, status updates, and everyday apps",
        terms = listOf(
            "follow-up",
            "action items",
            "takeaways",
            "recap",
            "deliverable",
            "timeline",
            "deadline",
            "bandwidth",
            "sync up",
            "touch base",
            "circle back",
            "loop in",
            "CC",
            "BCC",
            "FYI",
            "EOD",
            "EOW",
            "ASAP",
            "ETA",
            "TBD",
            "Q1",
            "Q2",
            "Q3",
            "Q4",
            "agenda",
            "onboarding",
            "walkthrough",
            "milestone",
            "stakeholder",
            "feedback",
            "proposal",
            "invoice",
            "calendar invite",
            "Gmail",
            "Outlook",
            "Google Docs",
            "Google Sheets",
            "Google Drive",
            "Google Meet",
            "Zoom",
            "Notion",
            "Slack",
            "Discord",
            "Figma",
            "Linear",
            "Jira",
            "Loom",
        ),
    )

    val DEVICES_AND_APPS = VocabularyPack(
        id = "devices_apps",
        title = "Devices & Apps",
        subtitle = "Galaxy S26 FE, Pixel 6 Pro, AirPods, and pro terms",
        terms = listOf(
            "Galaxy S26 FE",
            "One UI",
            "Exynos",
            "Pixel 6 Pro",
            "AirPods Pro",
            "Beats Solo",
            "LibrePods",
            "JWR",
            "Breathe",
            "Flow",
            "Dynamic Island",
            "Good Lock",
            "One Hand Operation",
            "RegiStar",
            "Jetpack Compose",
            "Kotlin",
            "Gradle",
            "Android Studio",
            "Robolectric",
            "APK",
            "A2DP",
            "AAC-ELD",
        ),
    )

    val ALL_PACKS: List<VocabularyPack> = listOf(
        AI_AND_AGENTS,
        EMAILS_AND_WORK,
        DEVICES_AND_APPS,
    )

    val DEFAULT_TERMS: List<String> = (
        AI_AND_AGENTS.terms +
            EMAILS_AND_WORK.terms +
            DEVICES_AND_APPS.terms
        ).distinct()

    /**
     * Merges the expanded starter vocabulary when upgrading from the original 15-term list,
     * while preserving every term a user added manually.
     */
    fun migrateIfLegacy(existing: List<String>): List<String> {
        if (existing.isEmpty()) return DEFAULT_TERMS
        val cleaned = existing.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val isLegacySubset = cleaned.size <= LEGACY_STARTER_VOCAB.size &&
            cleaned.all { it in LEGACY_STARTER_VOCAB }
        return if (isLegacySubset) (cleaned + DEFAULT_TERMS).distinct() else cleaned
    }
}
