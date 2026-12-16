package me.kavishdevar.librepods.flow.asr.storage

import android.content.Context
import androidx.core.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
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
    )

    private fun loadFromDisk(): FlowSettings {
        if (!file.exists()) return FlowSettings()
        return runCatching {
            val raw = AtomicFile(file).readFully().toString(Charsets.UTF_8)
            val json = JSONObject(raw)
            val vocabArr = json.optJSONArray("customVocabulary")
            val vocab = if (vocabArr != null) {
                List(vocabArr.length()) { i -> vocabArr.optString(i) }.filter { it.isNotBlank() }
            } else {
                FlowSettings.DEFAULT_VOCABULARY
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
                    keepOnClipboardAfterPaste = json.optBoolean("keepOnClipboardAfterPaste", true),
                    floatingPillEnabled = json.optBoolean("floatingPillEnabled", true),
                    airPodsStemTriggersFlow = json.optBoolean("airPodsStemTriggersFlow", false),
                    silenceDurationMs = json.optInt("silenceDurationMs", FlowSettings.DEFAULT_SILENCE_MS),
                    customVocabulary = vocab,
                    activeLocalModel = enumOrDefault(json.optString("activeLocalModel"), LocalModelKind.COHERE_TRANSCRIBE_NANO),
                    localThreadCount = json.optInt("localThreadCount", FlowSettings.EXYNOS_2500_RECOMMENDED_THREADS),
                    localIdleUnloadSeconds = json.optInt("localIdleUnloadSeconds", FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC),
                    personaOverrides = overrides,
                )
            )
        }.getOrDefault(FlowSettings())
    }

    private fun saveToDisk(s: FlowSettings) {
        file.parentFile?.mkdirs()
        val json = JSONObject().apply {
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
}
