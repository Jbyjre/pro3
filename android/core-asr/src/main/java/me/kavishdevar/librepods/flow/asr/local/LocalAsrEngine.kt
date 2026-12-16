package me.kavishdevar.librepods.flow.asr.local

import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Whisper-friendly local energy VAD chunker.
 *
 * Splits continuous 16 kHz mono PCM streams on natural speech pauses while enforcing a strict ceiling
 * of [maxChunkMs] (default 32 s for Cohere Transcribe 2.0 Nano's 35 s window) so long 10-minute rambles
 * never silently drop trailing words on local inference engines.
 */
class EnergyVadChunker(
    private val maxChunkMs: Int = 32_000,
    private val minChunkMs: Int = 1_200,
    private val pauseCommitMs: Int = 900,
    private val speechRmsThreshold: Float = 0.008f,
) {
    private val buffer = ByteArrayOutputStream()
    private var accumulatedMs = 0
    private var trailingSilenceMs = 0
    private var hasSpeechInBuffer = false

    /**
     * Feeds one 100 ms PCM chunk and returns a finalized PCM chunk ready for local inference if
     * either a natural pause occurred after speech or the hard chunk ceiling was reached.
     */
    fun feed(pcm16Le: ByteArray): ByteArray? {
        if (pcm16Le.isEmpty()) return null
        val chunkMs = ((pcm16Le.size / 2L) * 1000L / AudioFormatSpec.SAMPLE_RATE).toInt().coerceAtLeast(1)
        val rms = computeRms(pcm16Le)

        buffer.write(pcm16Le)
        accumulatedMs += chunkMs

        if (rms >= speechRmsThreshold) {
            hasSpeechInBuffer = true
            trailingSilenceMs = 0
        } else {
            trailingSilenceMs += chunkMs
        }

        val hitHardCeiling = accumulatedMs >= maxChunkMs
        val hitPauseAfterSpeech = hasSpeechInBuffer && accumulatedMs >= minChunkMs && trailingSilenceMs >= pauseCommitMs

        return if (hitHardCeiling || hitPauseAfterSpeech) {
            drainIfHasSpeech()
        } else {
            null
        }
    }

    /** Flushes any trailing spoken audio at the end of dictation. */
    fun flush(): ByteArray? = drainIfHasSpeech()

    fun reset() {
        buffer.reset()
        accumulatedMs = 0
        trailingSilenceMs = 0
        hasSpeechInBuffer = false
    }

    private fun drainIfHasSpeech(): ByteArray? {
        val emit = if (hasSpeechInBuffer && buffer.size() > 0) buffer.toByteArray() else null
        reset()
        return emit
    }

    private fun computeRms(pcm16Le: ByteArray): Float {
        val count = pcm16Le.size / 2
        if (count <= 0) return 0f
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = bb.short / 32768.0
            sumSq += s * s
        }
        return sqrt(sumSq / count).toFloat()
    }
}

/**
 * Pluggable on-device ASR runtime interface.
 *
 * Isolates native ARM64 inference (e.g. `sherpa-onnx` 2.0.x+ or `ggml`/`CrispASR`) behind a clean Kotlin
 * boundary so CPU thread caps (4 threads on Exynos 2500) and `:asr` process unloading are enforced uniformly.
 */
interface LocalAsrRuntime {
    val runtimeName: String
    val isAvailable: Boolean
    fun load(model: LocalModelKind, modelFile: File, threadCount: Int): Boolean
    fun transcribePcm16(pcm16Le: ByteArray): String?
    fun unload()
}

/**
 * Discovers an installed native runtime (`sherpa-onnx` or `ggml`) if bundled in the APK, or reports
 * honest availability so Flow preserves recordings safely for cloud/recovery instead of faking results.
 */
object LocalRuntimeRegistry {
    @Volatile
    private var overrideRuntime: LocalAsrRuntime? = null

    fun setRuntimeForTesting(runtime: LocalAsrRuntime?) {
        overrideRuntime = runtime
    }

    fun currentRuntime(): LocalAsrRuntime {
        overrideRuntime?.let { return it }
        val hasSherpa = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
            true
        }.getOrDefault(false)
        if (hasSherpa) {
            return ReflectiveSherpaRuntime()
        }
        return UnbundledLocalRuntime
    }
}

private object UnbundledLocalRuntime : LocalAsrRuntime {
    override val runtimeName: String = "ONNX / GGML runtime (not bundled yet)"
    override val isAvailable: Boolean = false
    override fun load(model: LocalModelKind, modelFile: File, threadCount: Int): Boolean = false
    override fun transcribePcm16(pcm16Le: ByteArray): String? = null
    override fun unload() = Unit
}

/**
 * Placeholder reflective adapter ready for dropping in `sherpa-onnx` 2.0.x+ ARM64 `.aar`/`.so` binaries
 * in a follow-up session without modifying `:core-asr` orchestration or `:feature-dictation` UI.
 */
private class ReflectiveSherpaRuntime : LocalAsrRuntime {
    override val runtimeName: String = "sherpa-onnx ARM64"
    override val isAvailable: Boolean = false // Flips to true once JNI decoder invocation is wired to matching .so ABI.
    override fun load(model: LocalModelKind, modelFile: File, threadCount: Int): Boolean = false
    override fun transcribePcm16(pcm16Le: ByteArray): String? = null
    override fun unload() = Unit
}
