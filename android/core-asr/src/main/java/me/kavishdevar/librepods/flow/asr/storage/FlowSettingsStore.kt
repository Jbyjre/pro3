package me.kavishdevar.librepods.flow.asr.storage

import android.content.Context
import androidx.core.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import me.kavishdevar.librepods.flow.asr.model.CohereSpeechModel
import me.kavishdevar.librepods.flow.asr.model.CohereTextModel
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.FlowStudioStyle
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import me.kavishdevar.librepods.flow.asr.model.OverlayAnchorEdge
import me.kavishdevar.librepods.flow.asr.model.PolishBrainChoice
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import me.kavishdevar.librepods.flow.asr.model.SpeechProviderChoice
import me.kavishdevar.librepods.flow.asr.model.VocabularyPacks
import me.kavishdevar.librepods.flow.asr.model.VolumeShortcutMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Atomic JSON-backed store for [FlowSettings] inside `filesDir/flow/settings.json`.
 */
class FlowSettingsStore(private val file: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "flow/settings.json"))

    private val lock = Any()
    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<FlowSettings> = _state.asStateFlow()

    val current: FlowSettings get() = _state.value

    fun update(transform: (FlowSettings) -> FlowSettings): FlowSettings = synchronized(lock) {
        val next = sanitize(transform(_state.value))
        saveToDisk(next)
        _state.value = next
        next
    }

    private fun sanitize(s: FlowSettings): FlowSettings = s.copy(
        graceWindowMs = s.graceWindowMs.coerceIn(FlowSettings.MIN_GRACE_WINDOW_MS, FlowSettings.MAX_GRACE_WINDOW_MS),
        silenceDurationMs = s.silenceDurationMs.coerceIn(400, 4_000),
        customVocabulary = s.customVocabulary
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(FlowSettings.MAX_CUSTOM_VOCABULARY),
        localThreadCount = s.localThreadCount.coerceIn(2, 6),
        localIdleUnloadSeconds = s.localIdleUnloadSeconds.coerceIn(15, 600),
        chunkCadenceMs = s.chunkCadenceMs.coerceIn(FlowSettings.MIN_CHUNK_CADENCE_MS, FlowSettings.MAX_CHUNK_CADENCE_MS),
        overlayYFraction = s.overlayYFraction.coerceIn(0.04f, 0.86f),
        speechLanguage = s.speechLanguage.trim().ifBlank { "en" }.lowercase(),
    )

    private fun loadFromDisk(): FlowSettings {
        if (!file.exists()) return FlowSettings()
        return runCatching {
            val raw = AtomicFile(file).readFully().toString(Charsets.UTF_8)
            val json = JSONObject(raw)
            val vocabArr = json.optJSONArray("customVocabulary")
            val loadedVocab = if (vocabArr != null) {
                List(vocabArr.length()) { i -> vocabArr.optString(i) }.filter { it.isNotBlank() }
            } else {
                FlowSettings.DEFAULT_VOCABULARY
            }
            // Upgrade legacy 15-term starter list once without losing user-added custom terms.
            val vocab = if (json.optInt("vocabPackVersion", 0) < VOCAB_PACK_VERSION) {
                VocabularyPacks.migrateIfLegacy(loadedVocab)
            } else {
                loadedVocab
            }
            val overridesObj = json.optJSONObject("personaOverrides")
            val overrides = buildMap {
                if (overridesObj != null) {
                    val keys = overridesObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        runCatching { DictationPersona.valueOf(overridesObj.optString(k)) }
                            .getOrNull()?.let { put(k, it) }
                    }
                }
            }
            val settingsVersion = json.optInt("settingsVersion", 1)
            val keepClip = if (settingsVersion < SETTINGS_VERSION) {
                false
            } else {
                json.optBoolean("keepOnClipboardAfterPaste", false)
            }
            val ghostEnabled = if (settingsVersion < SETTINGS_VERSION) {
                false
            } else {
                json.optBoolean("ghostPreviewEnabled", false)
            }
            val quickBubble = if (settingsVersion < SETTINGS_VERSION) {
                false
            } else {
                json.optBoolean("showQuickBubbleOnTextFocus", false)
            }
            val rawPolishBrain = json.optString("polishBrain")
            val migratedPolishBrain = if (settingsVersion < SETTINGS_VERSION &&
                (rawPolishBrain.isBlank() || rawPolishBrain == PolishBrainChoice.AUTO.name)
            ) {
                PolishBrainChoice.LOCAL_CLEAN
            } else {
                enumOrDefault(rawPolishBrain, PolishBrainChoice.LOCAL_CLEAN)
            }
            sanitize(
                FlowSettings(
                    executionMode = enumOrDefault(json.optString("executionMode"), ExecutionMode.CLOUD_PRIMARY),
                    racingStrategy = enumOrDefault(json.optString("racingStrategy"), RacingStrategy.GRACE_WINDOW),
                    graceWindowMs = json.optLong("graceWindowMs", FlowSettings.DEFAULT_GRACE_WINDOW_MS),
                    audioSource = enumOrDefault(json.optString("audioSource"), AudioSourceKind.BUILT_IN_MIC),
                    whisperBoostEnabled = json.optBoolean("whisperBoostEnabled", true),
                    useUnprocessedAudio = json.optBoolean("useUnprocessedAudio", false),
                    smartModeEnabled = json.optBoolean("smartModeEnabled", true),
                    postPolishEnabled = json.optBoolean("postPolishEnabled", true),
                    defaultPersona = enumOrDefault(json.optString("defaultPersona"), DictationPersona.AUTO),
                    autoPasteEnabled = json.optBoolean("autoPasteEnabled", true),
                    keepOnClipboardAfterPaste = keepClip,
                    floatingPillEnabled = json.optBoolean("floatingPillEnabled", true),
                    airPodsStemTriggersFlow = json.optBoolean("airPodsStemTriggersFlow", false),
                    silenceDurationMs = json.optInt("silenceDurationMs", FlowSettings.DEFAULT_SILENCE_MS),
                    customVocabulary = vocab,
                    activeLocalModel = enumOrDefault(json.optString("activeLocalModel"), LocalModelKind.COHERE_TRANSCRIBE_NANO),
                    localThreadCount = json.optInt("localThreadCount", FlowSettings.EXYNOS_2500_RECOMMENDED_THREADS),
                    localIdleUnloadSeconds = json.optInt("localIdleUnloadSeconds", FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC),
                    personaOverrides = overrides,
                    speechProvider = enumOrDefault(json.optString("speechProvider"), SpeechProviderChoice.AUTO),
                    polishBrain = migratedPolishBrain,
                    cohereSpeechModel = enumOrDefault(json.optString("cohereSpeechModel"), CohereSpeechModel.POWER_2B),
                    cohereTextModel = enumOrDefault(json.optString("cohereTextModel"), CohereTextModel.COMMAND_R7B_LIGHT),
                    speechLanguage = json.optString("speechLanguage", "en"),
                    chunkedQueueEnabled = json.optBoolean("chunkedQueueEnabled", true),
                    chunkCadenceMs = json.optInt("chunkCadenceMs", FlowSettings.DEFAULT_CHUNK_CADENCE_MS),
                    studioStyle = enumOrDefault(json.optString("studioStyle"), FlowStudioStyle.APPLE_GLASS),
                    floatingUiStyle = enumOrDefault(json.optString("floatingUiStyle"), FloatingUiStyle.DYNAMIC_PILL),
                    showLiveWordTicker = json.optBoolean("showLiveWordTicker", true),
                    ghostPreviewEnabled = ghostEnabled,
                    showQuickBubbleOnTextFocus = quickBubble,
                    persistentEdgeBubbleEnabled = json.optBoolean("persistentEdgeBubbleEnabled", false),
                    overlayAnchorEdge = enumOrDefault(json.optString("overlayAnchorEdge"), OverlayAnchorEdge.TOP_CENTER),
                    overlayYFraction = json.optDouble("overlayYFraction", FlowSettings.DEFAULT_OVERLAY_Y_FRACTION.toDouble()).toFloat(),
                    volumeShortcutMode = enumOrDefault(json.optString("volumeShortcutMode"), VolumeShortcutMode.OFF),
                )
            )
        }.getOrDefault(FlowSettings())
    }

    private fun saveToDisk(s: FlowSettings) {
        file.parentFile?.mkdirs()
        val json = JSONObject().apply {
            put("vocabPackVersion", VOCAB_PACK_VERSION)
            put("settingsVersion", SETTINGS_VERSION)
            put("executionMode", s.executionMode.name)
            put("racingStrategy", s.racingStrategy.name)
            put("graceWindowMs", s.graceWindowMs)
            put("audioSource", s.audioSource.name)
            put("whisperBoostEnabled", s.whisperBoostEnabled)
            put("useUnprocessedAudio", s.useUnprocessedAudio)
            put("smartModeEnabled", s.smartModeEnabled)
            put("postPolishEnabled", s.postPolishEnabled)
            put("defaultPersona", s.defaultPersona.name)
            put("autoPasteEnabled", s.autoPasteEnabled)
            put("keepOnClipboardAfterPaste", s.keepOnClipboardAfterPaste)
            put("floatingPillEnabled", s.floatingPillEnabled)
            put("airPodsStemTriggersFlow", s.airPodsStemTriggersFlow)
            put("silenceDurationMs", s.silenceDurationMs)
            put("customVocabulary", JSONArray(s.customVocabulary))
            put("activeLocalModel", s.activeLocalModel.name)
            put("localThreadCount", s.localThreadCount)
            put("localIdleUnloadSeconds", s.localIdleUnloadSeconds)
            put("personaOverrides", JSONObject().apply {
                for ((k, v) in s.personaOverrides) put(k, v.name)
            })
            put("speechProvider", s.speechProvider.name)
            put("polishBrain", s.polishBrain.name)
            put("cohereSpeechModel", s.cohereSpeechModel.name)
            put("cohereTextModel", s.cohereTextModel.name)
            put("speechLanguage", s.speechLanguage)
            put("chunkedQueueEnabled", s.chunkedQueueEnabled)
            put("chunkCadenceMs", s.chunkCadenceMs)
            put("studioStyle", s.studioStyle.name)
            put("floatingUiStyle", s.floatingUiStyle.name)
            put("showLiveWordTicker", s.showLiveWordTicker)
            put("ghostPreviewEnabled", s.ghostPreviewEnabled)
            put("showQuickBubbleOnTextFocus", s.showQuickBubbleOnTextFocus)
            put("persistentEdgeBubbleEnabled", s.persistentEdgeBubbleEnabled)
            put("overlayAnchorEdge", s.overlayAnchorEdge.name)
            put("overlayYFraction", s.overlayYFraction.toDouble())
            put("volumeShortcutMode", s.volumeShortcutMode.name)
        }
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(json.toString(2).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
        } catch (t: Throwable) {
            atomic.failWrite(out)
            throw t
        }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T =
        raw?.takeIf { it.isNotBlank() }?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    companion object {
        private const val VOCAB_PACK_VERSION = 2
        private const val SETTINGS_VERSION = 3
    }
}
