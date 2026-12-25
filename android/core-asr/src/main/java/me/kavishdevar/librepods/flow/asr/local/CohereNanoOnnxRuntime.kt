package me.kavishdevar.librepods.flow.asr.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.os.Build
import android.util.Log
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Real ARM64 ONNX Runtime implementation for Whisperian's quantized
 * `cohere-transcribe-2.0-nano-onnx` bundle (Apache 2.0, ~284 MB download / ~490 MB unpacked).
 *
 * Ports the exact inference flow from `transcribe.py`:
 * 1. Split audio > 35 s at lowest-energy boundary in final 5 s.
 * 2. Compute normalized log-Mel features (`CohereMelFrontend`).
 * 3. Run `encoder/model.onnx` -> `cache_init/model.onnx` -> release encoder outputs immediately.
 * 4. Run merged `decoder/model.onnx` prefill on `prompts[language][mode]`, then autoregressive
 *    single-token loop closing EVERY previous KV-cache tensor and `OrtSession.Result` in `finally`
 *    so 8 GB phones stay completely free of native memory leaks.
 */
class CohereNanoOnnxRuntime : LocalAsrRuntime {
    override val runtimeName: String = "ONNX Runtime 1.32 ARM64"

    override val isAvailable: Boolean
        get() = checkRuntimeAvailable()

    private var env: OrtEnvironment? = null
    private var encoderSession: OrtSession? = null
    private var cacheInitSession: OrtSession? = null
    private var decoderSession: OrtSession? = null
    private var frontend: CohereMelFrontend? = null
    private var decoder: SentencePieceBpeDecoder? = null
    private var prompts: Map<String, Map<String, IntArray>> = emptyMap()
    private var eosTokenId: Int = DEFAULT_EOS_TOKEN_ID
    private var maxLength: Int = DEFAULT_MAX_LENGTH
    private var maxChunkSamples: Int = DEFAULT_MAX_CHUNK_SAMPLES
    private var boundarySearchSamples: Int = DEFAULT_BOUNDARY_SEARCH_SAMPLES
    private var energyWindowSamples: Int = DEFAULT_ENERGY_WINDOW_SAMPLES

    override fun load(model: LocalModelKind, modelFile: File, threadCount: Int): Boolean {
        if (!isAvailable || model != LocalModelKind.COHERE_TRANSCRIBE_NANO) return false
        unload()
        val modelDir = if (modelFile.isDirectory) modelFile else modelFile.parentFile ?: return false
        return try {
            val configFile = File(modelDir, "config.json")
            val encoderFile = File(modelDir, "encoder/model.onnx")
            val cacheInitFile = File(modelDir, "cache_init/model.onnx")
            val decoderFile = File(modelDir, "decoder/model.onnx")
            val frontendFile = File(modelDir, "frontend.f32")
            val tokenizerFile = File(modelDir, "tokenizer.json")
            val required = listOf(configFile, encoderFile, cacheInitFile, decoderFile, frontendFile, tokenizerFile)
            if (required.any { !it.isFile || it.length() == 0L }) {
                Log.w(TAG, "Cohere Nano bundle incomplete in ${modelDir.absolutePath}")
                return false
            }

            val bundle = JSONObject(configFile.readText(Charsets.UTF_8)).getJSONObject("onnx_bundle")
            eosTokenId = bundle.optInt("eos_token_id", DEFAULT_EOS_TOKEN_ID)
            maxLength = bundle.optInt("max_length", DEFAULT_MAX_LENGTH)
            maxChunkSamples = bundle.optInt("max_chunk_samples", DEFAULT_MAX_CHUNK_SAMPLES)
            boundarySearchSamples = bundle.optInt("boundary_search_samples", DEFAULT_BOUNDARY_SEARCH_SAMPLES)
            energyWindowSamples = bundle.optInt("energy_window_samples", DEFAULT_ENERGY_WINDOW_SAMPLES)
            prompts = parsePrompts(bundle.optJSONObject("prompts"))

            val ortEnv = OrtEnvironment.getEnvironment()
            env = ortEnv

            val threads = threadCount.coerceIn(2, 6)
            fun makeOptions(enableArena: Boolean): OrtSession.SessionOptions =
                OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(threads)
                    setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setCPUArenaAllocator(enableArena)
                }

            makeOptions(enableArena = false).use { opt ->
                encoderSession = ortEnv.createSession(encoderFile.absolutePath, opt)
            }
            makeOptions(enableArena = false).use { opt ->
                cacheInitSession = ortEnv.createSession(cacheInitFile.absolutePath, opt)
            }
            makeOptions(enableArena = false).use { opt ->
                decoderSession = ortEnv.createSession(decoderFile.absolutePath, opt)
            }

            frontend = CohereMelFrontend.fromFile(
                frontendFile = frontendFile,
                fftSize = bundle.optInt("fft_size", CohereMelFrontend.DEFAULT_FFT_SIZE),
                windowSize = bundle.optInt("window_size", CohereMelFrontend.DEFAULT_WINDOW_SIZE),
                hopSize = bundle.optInt("hop_size", CohereMelFrontend.DEFAULT_HOP_SIZE),
                featureBins = bundle.optInt("feature_bins", CohereMelFrontend.DEFAULT_FEATURE_BINS),
                dither = bundle.optDouble("dither", CohereMelFrontend.DEFAULT_DITHER.toDouble()).toFloat(),
                preemphasis = bundle.optDouble("preemphasis", CohereMelFrontend.DEFAULT_PREEMPHASIS.toDouble()).toFloat(),
            )
            decoder = SentencePieceBpeDecoder.fromFile(tokenizerFile)
            Log.i(TAG, "Loaded Cohere Transcribe 2.0 Nano ONNX ($threads threads, arena=off)")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed loading Cohere Nano ONNX bundle: ${t.message}", t)
            unload()
            false
        }
    }

    override fun transcribePcm16(pcm16Le: ByteArray): String? =
        transcribePcm16(pcm16Le, language = "en", cleanMode = false)

    override fun transcribePcm16(pcm16Le: ByteArray, language: String, cleanMode: Boolean): String? {
        val sampleCount = pcm16Le.size / 2
        if (sampleCount < 320) return null
        val floats = FloatArray(sampleCount)
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            floats[i] = bb.short / 32768f
        }
        val trimmed = trimOuterSilence(floats)
        val chunks = splitAtLowEnergy(
            audio = trimmed,
            maxSamples = minOf(maxChunkSamples, PREFERRED_MAX_CHUNK_SAMPLES),
            searchSamples = boundarySearchSamples,
            windowSamples = energyWindowSamples,
            overlapSamples = OVERLAP_SAMPLES,
        )
        val texts = mutableListOf<String>()
        for (chunk in chunks) {
            var attempt = runCatching { transcribeChunkFloat(chunk, language, cleanMode) }
            if (attempt.isFailure) {
                Log.w(TAG, "Part failed, trying it once more", attempt.exceptionOrNull())
                attempt = runCatching { transcribeChunkFloat(chunk, language, cleanMode) }
            }
            // Returning the rest would silently drop up to half a minute of speech. Reporting a
            // failure instead keeps the recording and lets another engine write it.
            val t = attempt.getOrElse {
                Log.e(TAG, "Chunk inference error: ${it.message}", it)
                return null
            }
            if (!t.isNullOrBlank()) texts += t
        }
        val combined = if (texts.size > 1) {
            me.kavishdevar.librepods.flow.asr.engine.OverlapTranscriptStitcher.stitch(texts)
        } else {
            texts.firstOrNull().orEmpty()
        }
        return combined.trim().takeIf { it.isNotEmpty() }
    }

    override fun unload() {
        runCatching { encoderSession?.close() }
        runCatching { cacheInitSession?.close() }
        runCatching { decoderSession?.close() }
        encoderSession = null
        cacheInitSession = null
        decoderSession = null
        frontend = null
        decoder = null
        env = null
    }

    private fun transcribeChunkFloat(audio: FloatArray, language: String, cleanMode: Boolean): String? {
        val ortEnv = env ?: return null
        val enc = encoderSession ?: return null
        val init = cacheInitSession ?: return null
        val dec = decoderSession ?: return null
        val mel = frontend ?: return null
        val bpe = decoder ?: return null

        val feat = mel.computeFromFloat(audio)
        val featureBins = CohereMelFrontend.DEFAULT_FEATURE_BINS
        val featShape = longArrayOf(1L, feat.frameCount.toLong(), featureBins.toLong())
        val maskShape = longArrayOf(1L, feat.frameCount.toLong())

        var featTensor: OnnxTensor? = null
        var maskTensor: OnnxTensor? = null
        var encResult: OrtSession.Result? = null
        var initResult: OrtSession.Result? = null
        var crossBiasTensor: OnnxTensor? = null
        val pastSelfTensors = mutableMapOf<String, OnnxTensor>()
        val crossTensors = mutableMapOf<String, OnnxTensor>()

        try {
            featTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(feat.features), featShape)
            maskTensor = createBoolTensor(ortEnv, feat.attentionMask, maskShape)

            val encInputs = mutableMapOf<String, OnnxTensor>()
            for (name in enc.inputNames) {
                val c = canonical(name)
                when (c) {
                    "input_features" -> encInputs[name] = featTensor
                    "attention_mask" -> encInputs[name] = maskTensor
                }
            }
            encResult = enc.run(encInputs)
            val hiddenVal = findOutput(encResult, "last_hidden_state") as? OnnxTensor ?: return null
            val outMaskVal = findOutput(encResult, "attention_mask") as? OnnxTensor ?: return null

            // Extract attention mask ints to build cross_bias float32[1, 1, 1, S].
            val maskInts = extractMaskInts(outMaskVal)
            val seqLen = maskInts.size

            val initInputs = mutableMapOf<String, OnnxTensor>()
            for (name in init.inputNames) {
                when (canonical(name)) {
                    "encoder_outputs.last_hidden_state", "last_hidden_state" -> initInputs[name] = hiddenVal
                    "encoder_outputs.attention_mask", "attention_mask" -> initInputs[name] = outMaskVal
                }
            }
            initResult = init.run(initInputs)

            // Copy cross-attention caches into owned tensors so we can close encoder & init results right away.
            for (entry in initResult) {
                val tensor = entry.value as? OnnxTensor ?: continue
                val key = canonical(entry.key)
                crossTensors[key] = cloneFloatTensor(ortEnv, tensor)
            }
            encResult.close(); encResult = null
            initResult.close(); initResult = null
            featTensor.close(); featTensor = null
            maskTensor.close(); maskTensor = null

            val crossBias = FloatArray(seqLen) { i -> if (maskInts[i] != 0) 0f else -1e4f }
            crossBiasTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(crossBias),
                longArrayOf(1L, 1L, 1L, seqLen.toLong()),
            )

            // Initialize empty self-attention KV caches from decoder input metadata.
            for ((inputName, nodeInfo) in dec.inputInfo) {
                val canon = canonical(inputName)
                if (!canon.startsWith("past_key_values.")) continue
                val ti = nodeInfo.info as? TensorInfo ?: continue
                val shape = ti.shape.copyOf()
                val heads = if (shape.size > 1 && shape[1] > 0) shape[1] else 4L
                val headDim = if (shape.size > 3 && shape[3] > 0) shape[3] else 128L
                pastSelfTensors[canon] = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(FloatArray(0)),
                    longArrayOf(1L, heads, 0L, headDim),
                )
            }

            val promptTokens = selectPrompt(language, cleanMode)
            var currentTokens = promptTokens
            var position = 0L
            val generated = ArrayList<Int>(128)
            val durationSec = audio.size / 16_000.0
            val dynamicCap = maxOf(32, (durationSec * 10.0).toInt() + 24)
            val maxSteps = minOf((maxLength - promptTokens.size).coerceAtLeast(1), dynamicCap)

            for (step in 0 until maxSteps) {
                val idsLong = LongArray(currentTokens.size) { currentTokens[it].toLong() }
                val posLong = LongArray(currentTokens.size) { position + it }
                var idsTensor: OnnxTensor? = null
                var posTensor: OnnxTensor? = null
                var stepResult: OrtSession.Result? = null
                try {
                    idsTensor = OnnxTensor.createTensor(
                        ortEnv,
                        LongBuffer.wrap(idsLong),
                        longArrayOf(1L, currentTokens.size.toLong()),
                    )
                    posTensor = OnnxTensor.createTensor(
                        ortEnv,
                        LongBuffer.wrap(posLong),
                        longArrayOf(1L, currentTokens.size.toLong()),
                    )
                    val decInputs = HashMap<String, OnnxTensor>(dec.inputNames.size)
                    for (name in dec.inputNames) {
                        val c = canonical(name)
                        when {
                            c == "input_ids" -> decInputs[name] = idsTensor
                            c == "position_ids" -> decInputs[name] = posTensor
                            c == "cross_bias" -> decInputs[name] = crossBiasTensor
                            c.startsWith("past_key_values.") -> pastSelfTensors[c]?.let { decInputs[name] = it }
                            else -> crossTensors[c]?.let { decInputs[name] = it }
                        }
                    }

                    stepResult = dec.run(decInputs)
                    val logitsTensor = findOutput(stepResult, "logits") as? OnnxTensor ?: break
                    val nextToken = argmaxLastLogit(logitsTensor)
                    if (nextToken == eosTokenId) break
                    generated.add(nextToken)
                    if (trimRepetitionLoop(generated)) {
                        Log.w(TAG, "Broke greedy repetition loop at step $step (${generated.size} tokens kept)")
                        break
                    }

                    // Swap self-attention caches cleanly (clone -> replace -> close old).
                    for (entry in stepResult) {
                        val c = canonical(entry.key)
                        if (!c.startsWith("present.")) continue
                        val targetKey = "past_key_values." + c.removePrefix("present.")
                        val newTensor = entry.value as? OnnxTensor ?: continue
                        val cloned = cloneFloatTensor(ortEnv, newTensor)
                        pastSelfTensors.put(targetKey, cloned)?.close()
                    }
                    position += currentTokens.size
                    currentTokens = intArrayOf(nextToken)
                } finally {
                    runCatching { stepResult?.close() }
                    runCatching { idsTensor?.close() }
                    runCatching { posTensor?.close() }
                }
            }

            if (generated.isEmpty()) return null
            return bpe.decode(generated.toIntArray(), skipSpecialTokens = true).takeIf { it.isNotBlank() }
        } finally {
            runCatching { encResult?.close() }
            runCatching { initResult?.close() }
            runCatching { featTensor?.close() }
            runCatching { maskTensor?.close() }
            runCatching { crossBiasTensor?.close() }
            pastSelfTensors.values.forEach { runCatching { it.close() } }
            crossTensors.values.forEach { runCatching { it.close() } }
        }
    }

    private fun selectPrompt(language: String, cleanMode: Boolean): IntArray {
        val modeKey = if (cleanMode) "clean" else "verbatim"
        val langKey = language.trim().lowercase().ifBlank { "en" }
        prompts[langKey]?.get(modeKey)?.let { return it }
        prompts["en"]?.get(modeKey)?.let { return it }
        prompts["auto"]?.get(modeKey)?.let { return it }
        return if (cleanMode) DEFAULT_EN_CLEAN_PROMPT else DEFAULT_EN_VERBATIM_PROMPT
    }

    private fun canonical(name: String): String =
        name.removePrefix("input.").removePrefix("output.")

    private fun findOutput(result: OrtSession.Result, canonicalName: String): OnnxValue? {
        for (entry in result) {
            if (canonical(entry.key) == canonicalName) return entry.value
        }
        return null
    }

    private fun extractMaskInts(tensor: OnnxTensor): IntArray {
        val info = tensor.info as TensorInfo
        val count = info.shape.fold(1L) { acc, d -> acc * d.coerceAtLeast(1L) }.toInt()
        val out = IntArray(count)
        when (info.type) {
            ai.onnxruntime.OnnxJavaType.INT32 -> {
                tensor.intBuffer.get(out)
            }
            ai.onnxruntime.OnnxJavaType.INT64 -> {
                val tmp = LongArray(count)
                tensor.longBuffer.get(tmp)
                for (i in 0 until count) out[i] = if (tmp[i] != 0L) 1 else 0
            }
            ai.onnxruntime.OnnxJavaType.BOOL -> {
                val buf = tensor.byteBuffer
                for (i in 0 until count) out[i] = if (buf.get(i).toInt() != 0) 1 else 0
            }
            else -> out.fill(1)
        }
        return out
    }

    private fun argmaxLastLogit(logitsTensor: OnnxTensor): Int {
        val info = logitsTensor.info as TensorInfo
        val shape = info.shape // [1, L, V]
        val seqLen = if (shape.size >= 3) shape[1].toInt() else 1
        val vocabSize = if (shape.size >= 3) shape[2].toInt() else shape.last().toInt()
        val buf = logitsTensor.floatBuffer
        val startOffset = ((seqLen - 1).coerceAtLeast(0)) * vocabSize
        var bestIdx = 0
        var bestVal = Float.NEGATIVE_INFINITY
        for (v in 0 until vocabSize) {
            val valAt = buf.get(startOffset + v)
            if (valAt > bestVal) {
                bestVal = valAt
                bestIdx = v
            }
        }
        return bestIdx
    }

    private fun cloneFloatTensor(env: OrtEnvironment, src: OnnxTensor): OnnxTensor {
        val shape = (src.info as TensorInfo).shape
        val total = shape.fold(1L) { acc, d -> acc * d.coerceAtLeast(0L) }.toInt()
        if (total == 0) {
            return OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(0)), shape)
        }
        val copy = FloatArray(total)
        val srcBuf = src.floatBuffer
        srcBuf.rewind()
        srcBuf.get(copy)
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(copy), shape)
    }

    private fun createBoolTensor(env: OrtEnvironment, values: BooleanArray, shape: LongArray): OnnxTensor {
        val buf = ByteBuffer.allocateDirect(values.size).order(ByteOrder.nativeOrder())
        for (b in values) buf.put(if (b) 1.toByte() else 0.toByte())
        buf.rewind()
        return OnnxTensor.createTensor(env, buf, shape, ai.onnxruntime.OnnxJavaType.BOOL)
    }

    private fun parsePrompts(promptsObj: JSONObject?): Map<String, Map<String, IntArray>> {
        if (promptsObj == null) return emptyMap()
        val out = mutableMapOf<String, Map<String, IntArray>>()
        val langs = promptsObj.keys()
        while (langs.hasNext()) {
            val lang = langs.next()
            val modesObj = promptsObj.optJSONObject(lang) ?: continue
            val modes = mutableMapOf<String, IntArray>()
            val modeKeys = modesObj.keys()
            while (modeKeys.hasNext()) {
                val m = modeKeys.next()
                val arr = modesObj.optJSONArray(m) ?: continue
                modes[m] = IntArray(arr.length()) { i -> arr.optInt(i) }
            }
            out[lang] = modes
        }
        return out
    }

    companion object {
        private const val TAG = "CohereNanoORT"
        private const val DEFAULT_EOS_TOKEN_ID = 3
        private const val DEFAULT_MAX_LENGTH = 512
        private const val DEFAULT_MAX_CHUNK_SAMPLES = 560_000
        internal const val PREFERRED_MAX_CHUNK_SAMPLES = 480_000 // 30 s @ 16 kHz
        internal const val OVERLAP_SAMPLES = 4_000 // 250 ms @ 16 kHz
        private const val DEFAULT_BOUNDARY_SEARCH_SAMPLES = 80_000
        private const val DEFAULT_ENERGY_WINDOW_SAMPLES = 1_600
        private const val SILENCE_FRAME_SAMPLES = 320 // 20 ms @ 16 kHz
        private const val LEAD_SILENCE_TRIGGER_SAMPLES = 5_600 // 350 ms
        private const val TRAIL_SILENCE_TRIGGER_SAMPLES = 7_200 // 450 ms
        private const val SILENCE_PAD_SAMPLES = 3_200 // 200 ms
        private val DEFAULT_EN_CLEAN_PROMPT = intArrayOf(13764, 7, 4, 5, 222, 62)
        private val DEFAULT_EN_VERBATIM_PROMPT = intArrayOf(13764, 7, 4, 5, 221, 62)

        /**
         * Trims excessive outer dead silence while preserving 200 ms padding and leaving soft whispers
         * untouched when no 20 ms window exceeds the active threshold.
         */
        internal fun trimOuterSilence(audio: FloatArray): FloatArray {
            if (audio.size < SILENCE_FRAME_SAMPLES * 4) return audio
            var firstActive = -1
            var lastActive = -1
            var offset = 0
            while (offset + SILENCE_FRAME_SAMPLES <= audio.size) {
                var sumSq = 0.0
                var peak = 0f
                val end = offset + SILENCE_FRAME_SAMPLES
                for (i in offset until end) {
                    val s = audio[i]
                    if (s.isFinite()) {
                        sumSq += s.toDouble() * s.toDouble()
                        val a = kotlin.math.abs(s)
                        if (a > peak) peak = a
                    }
                }
                val rms = kotlin.math.sqrt(sumSq / SILENCE_FRAME_SAMPLES).toFloat()
                if (rms >= 0.004f || peak >= 0.012f) {
                    if (firstActive < 0) firstActive = offset
                    lastActive = end
                }
                offset += SILENCE_FRAME_SAMPLES
            }
            if (firstActive < 0 || lastActive <= firstActive) return audio
            val start = if (firstActive > LEAD_SILENCE_TRIGGER_SAMPLES) {
                (firstActive - SILENCE_PAD_SAMPLES).coerceAtLeast(0)
            } else {
                0
            }
            val end = if (audio.size - lastActive > TRAIL_SILENCE_TRIGGER_SAMPLES) {
                (lastActive + SILENCE_PAD_SAMPLES).coerceAtMost(audio.size)
            } else {
                audio.size
            }
            if (start == 0 && end == audio.size) return audio
            return audio.copyOfRange(start, end)
        }

        /**
         * Splits audio longer than [maxSamples] at the midpoint of the lowest-energy window inside
         * the trailing [searchSamples], carrying [overlapSamples] into the next chunk so boundary words
         * are never clipped.
         */
        internal fun splitAtLowEnergy(
            audio: FloatArray,
            maxSamples: Int = PREFERRED_MAX_CHUNK_SAMPLES,
            searchSamples: Int = DEFAULT_BOUNDARY_SEARCH_SAMPLES,
            windowSamples: Int = DEFAULT_ENERGY_WINDOW_SAMPLES,
            overlapSamples: Int = OVERLAP_SAMPLES,
        ): List<FloatArray> {
            val safeMax = maxSamples.coerceAtLeast(windowSamples * 2)
            val safeWin = windowSamples.coerceAtLeast(1)
            val safeOverlap = overlapSamples.coerceIn(0, safeMax / 4)
            if (audio.size <= safeMax) return listOf(audio)

            val out = mutableListOf<FloatArray>()
            var start = 0
            while (start < audio.size) {
                var end = minOf(start + safeMax, audio.size)
                if (end < audio.size) {
                    val searchStart = maxOf(start + safeWin, end - searchSamples)
                    var bestOffset = (searchStart + end - safeWin) / 2
                    var bestEnergy = Double.MAX_VALUE
                    var offset = searchStart
                    while (offset <= end - safeWin) {
                        var sumSq = 0.0
                        for (i in offset until offset + safeWin) {
                            val s = audio[i]
                            sumSq += s * s
                        }
                        if (sumSq < bestEnergy) {
                            bestEnergy = sumSq
                            bestOffset = offset
                        }
                        offset += safeWin
                    }
                    end = (bestOffset + safeWin / 2).coerceIn(start + safeWin, end)
                }
                if (end > start) {
                    out.add(audio.copyOfRange(start, end))
                }
                if (end >= audio.size) break
                val nextStart = (end - safeOverlap).coerceAtLeast(start + safeWin)
                start = if (nextStart > start) nextStart else end
            }
            return out
        }

        /**
         * Detects greedy autoregressive repetition loops and strips the repeated tail in place.
         * - Single-token stall: same token >= 8 consecutive times -> drop trailing 7 copies.
         * - Short n-gram loop (n in 2..4): same pattern >= 5 consecutive times -> drop trailing 4 repeats.
         */
        internal fun trimRepetitionLoop(tokens: MutableList<Int>): Boolean {
            val size = tokens.size
            if (size >= 8) {
                val last = tokens[size - 1]
                var allSame = true
                for (i in size - 8 until size) {
                    if (tokens[i] != last) {
                        allSame = false
                        break
                    }
                }
                if (allSame) {
                    tokens.subList(size - 7, size).clear()
                    return true
                }
            }
            for (n in 2..4) {
                val span = n * 5
                if (size < span) continue
                val base = size - span
                var matched = true
                for (rep in 1 until 5) {
                    val repStart = base + rep * n
                    for (j in 0 until n) {
                        if (tokens[repStart + j] != tokens[base + j]) {
                            matched = false
                            break
                        }
                    }
                    if (!matched) break
                }
                if (matched) {
                    tokens.subList(base + n, size).clear()
                    return true
                }
            }
            return false
        }

        @Volatile
        private var cachedAvailability: Boolean? = null

        fun checkRuntimeAvailable(): Boolean {
            cachedAvailability?.let { return it }
            val hasArm64 = runCatching {
                Build.SUPPORTED_ABIS?.any { it == "arm64-v8a" } == true
            }.getOrDefault(false)
            val ok = hasArm64 && runCatching {
                OrtEnvironment.getEnvironment() != null
            }.getOrDefault(false)
            cachedAvailability = ok
            return ok
        }
    }
}
