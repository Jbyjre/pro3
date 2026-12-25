package me.kavishdevar.librepods.flow.asr.local

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Output tensors required by Whisperian's Cohere Transcribe 2.0 Nano ONNX encoder.
 *
 * [features] is laid out row-major as `[frameCount, FEATURE_BINS]` float32 (`[1, T, 128]`),
 * and [attentionMask] has length [frameCount] (`[1, T]` boolean).
 */
data class MelFeatureResult(
    val features: FloatArray,
    val attentionMask: BooleanArray,
    val frameCount: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MelFeatureResult) return false
        return frameCount == other.frameCount &&
            features.contentEquals(other.features) &&
            attentionMask.contentEquals(other.attentionMask)
    }

    override fun hashCode(): Int =
        31 * (31 * frameCount + features.contentHashCode()) + attentionMask.contentHashCode()
}

/**
 * Bit-exact pure-Kotlin port of `whisperian/cohere-transcribe-2.0-nano-onnx/transcribe.py:features()`.
 *
 * Loads `frontend.f32` (400-float window followed by `128 x 257` mel filterbank), applies optional
 * quiet-clip lift, deterministic dither, preemphasis (0.97), centered 512-pt Radix-2 FFT,
 * log-mel projection, and Bessel-corrected per-bin normalization.
 */
class CohereMelFrontend(
    private val window: FloatArray,
    private val melFilterbank: FloatArray,
    private val fftSize: Int = DEFAULT_FFT_SIZE,
    private val windowSize: Int = DEFAULT_WINDOW_SIZE,
    private val hopSize: Int = DEFAULT_HOP_SIZE,
    private val featureBins: Int = DEFAULT_FEATURE_BINS,
    private val dither: Float = DEFAULT_DITHER,
    private val preemphasis: Float = DEFAULT_PREEMPHASIS,
) {
    private val specBins = fftSize / 2 + 1 // 257

    // Precomputed bit-reversal & twiddle tables for ultra-fast 512-pt FFT on phone CPU.
    private val bitRev = IntArray(fftSize)
    private val cosTable = FloatArray(fftSize / 2)
    private val sinTable = FloatArray(fftSize / 2)

    init {
        require(fftSize and (fftSize - 1) == 0) { "fftSize must be a power of 2" }
        require(window.size == windowSize) { "Expected $windowSize window floats, got ${window.size}" }
        require(melFilterbank.size == featureBins * specBins) {
            "Expected ${featureBins * specBins} mel floats, got ${melFilterbank.size}"
        }
        val bits = Integer.numberOfTrailingZeros(fftSize)
        for (i in 0 until fftSize) {
            var x = i
            var r = 0
            for (b in 0 until bits) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            bitRev[i] = r
        }
        for (k in 0 until fftSize / 2) {
            val angle = -2.0 * PI * k / fftSize
            cosTable[k] = cos(angle).toFloat()
            sinTable[k] = sin(angle).toFloat()
        }
    }

    /** Computes normalized `[frameCount, 128]` log-mel features from 16 kHz mono signed PCM16 LE bytes. */
    fun computeFromPcm16(pcm16Le: ByteArray, applyQuietClipLift: Boolean = true): MelFeatureResult {
        val sampleCount = pcm16Le.size / 2
        require(sampleCount >= 2 * hopSize) { "Audio must contain at least 2 feature frames (20 ms)." }

        val samples = FloatArray(sampleCount)
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            samples[i] = bb.short / 32768f
        }
        return computeFromFloat(samples, applyQuietClipLift = applyQuietClipLift)
    }

    /** Computes normalized `[frameCount, 128]` log-mel features from float32 samples in `[-1, 1]`. */
    fun computeFromFloat(audio: FloatArray, applyQuietClipLift: Boolean = true): MelFeatureResult {
        val count = audio.size
        val validFrames = count / hopSize
        require(validFrames >= 2) { "Audio must contain at least 2 feature frames (20 ms)." }

        val inputAudio = if (applyQuietClipLift) {
            liftFloatIfQuiet(audio)
        } else {
            audio
        }

        // Deterministic tiny dither + preemphasis matching Whisperian's PyTorch reference.
        val rng = Random(count.toLong())
        val dithered = FloatArray(count)
        for (i in 0 until count) {
            val v = inputAudio[i]
            val safe = if (v.isFinite()) v else 0f
            dithered[i] = safe + dither * rng.nextGaussian().toFloat()
        }
        val pre = FloatArray(count)
        pre[0] = dithered[0]
        for (i in 1 until count) {
            pre[i] = dithered[i] - preemphasis * dithered[i - 1]
        }

        // Center-padded STFT: torch.stft(..., center=True, pad_mode="constant")
        val pad = fftSize / 2
        val padded = FloatArray(count + 2 * pad)
        System.arraycopy(pre, 0, padded, pad, count)

        val frameCount = 1 + (padded.size - fftSize) / hopSize
        val winPadLeft = (fftSize - windowSize) / 2
        val re = FloatArray(fftSize)
        val im = FloatArray(fftSize)
        val power = FloatArray(specBins)
        val features = FloatArray(frameCount * featureBins)
        val logFloor = (1.0 / (1 shl 24)).toFloat() // 2^-24

        for (t in 0 until frameCount) {
            val start = t * hopSize
            re.fill(0f)
            im.fill(0f)
            for (n in 0 until windowSize) {
                re[winPadLeft + n] = padded[start + winPadLeft + n] * window[n]
            }
            fftInPlace(re, im)
            for (k in 0 until specBins) {
                power[k] = re[k] * re[k] + im[k] * im[k]
            }
            val rowOffset = t * featureBins
            for (m in 0 until featureBins) {
                val melOffset = m * specBins
                var acc = 0f
                for (k in 0 until specBins) {
                    acc += melFilterbank[melOffset + k] * power[k]
                }
                features[rowOffset + m] = ln((acc + logFloor).coerceAtLeast(logFloor))
            }
        }

        val mask = BooleanArray(frameCount) { it < validFrames }
        // Per-mel-bin zero-mean / unit-variance normalization across validFrames (Bessel corrected).
        val denom = (validFrames - 1).coerceAtLeast(1)
        for (m in 0 until featureBins) {
            var sum = 0.0
            for (t in 0 until validFrames) {
                sum += features[t * featureBins + m]
            }
            val mean = sum / validFrames
            var varSum = 0.0
            for (t in 0 until validFrames) {
                val diff = features[t * featureBins + m] - mean
                varSum += diff * diff
            }
            val invStd = (1.0 / (sqrt(varSum / denom) + 1e-5)).toFloat()
            for (t in 0 until frameCount) {
                val idx = t * featureBins + m
                features[idx] = if (mask[t]) {
                    ((features[idx] - mean) * invStd).toFloat()
                } else {
                    0f
                }
            }
        }
        return MelFeatureResult(features = features, attentionMask = mask, frameCount = frameCount)
    }

    internal fun liftFloatIfQuiet(audio: FloatArray): FloatArray {
        if (audio.isEmpty()) return audio
        var sumSq = 0.0
        var peakAbs = 0f
        for (s in audio) {
            if (s.isFinite()) {
                sumSq += s.toDouble() * s.toDouble()
                val a = kotlin.math.abs(s)
                if (a > peakAbs) peakAbs = a
            }
        }
        val rms = sqrt(sumSq / audio.size).toFloat()
        if (rms !in 0.0015f..0.025f || peakAbs !in 0.003f..0.08f) return audio
        val gain = minOf(2.0f, 0.90f / peakAbs).coerceAtLeast(1f)
        if (gain <= 1.01f) return audio
        return FloatArray(audio.size) { i ->
            val v = audio[i]
            if (v.isFinite()) (v * gain).coerceIn(-0.95f, 0.95f) else 0f
        }
    }

    private fun fftInPlace(re: FloatArray, im: FloatArray) {
        val n = fftSize
        for (i in 0 until n) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len ushr 1
            val step = n / len
            var i = 0
            while (i < n) {
                var tableIdx = 0
                for (j in 0 until half) {
                    val c = cosTable[tableIdx]
                    val s = sinTable[tableIdx]
                    val uIdx = i + j
                    val vIdx = uIdx + half
                    val vr = re[vIdx] * c - im[vIdx] * s
                    val vi = re[vIdx] * s + im[vIdx] * c
                    re[vIdx] = re[uIdx] - vr
                    im[vIdx] = im[uIdx] - vi
                    re[uIdx] += vr
                    im[uIdx] += vi
                    tableIdx += step
                }
                i += len
            }
            len = len shl 1
        }
    }

    companion object {
        const val DEFAULT_FFT_SIZE = 512
        const val DEFAULT_WINDOW_SIZE = 400
        const val DEFAULT_HOP_SIZE = 160
        const val DEFAULT_FEATURE_BINS = 128
        const val DEFAULT_DITHER = 1e-5f
        const val DEFAULT_PREEMPHASIS = 0.97f

        fun fromFile(
            frontendFile: File,
            fftSize: Int = DEFAULT_FFT_SIZE,
            windowSize: Int = DEFAULT_WINDOW_SIZE,
            hopSize: Int = DEFAULT_HOP_SIZE,
            featureBins: Int = DEFAULT_FEATURE_BINS,
            dither: Float = DEFAULT_DITHER,
            preemphasis: Float = DEFAULT_PREEMPHASIS,
        ): CohereMelFrontend {
            val bytes = frontendFile.readBytes()
            val floatCount = bytes.size / 4
            val floats = FloatArray(floatCount)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
            val specBins = fftSize / 2 + 1
            val window = floats.copyOfRange(0, windowSize)
            val mel = floats.copyOfRange(windowSize, windowSize + featureBins * specBins)
            return CohereMelFrontend(
                window = window,
                melFilterbank = mel,
                fftSize = fftSize,
                windowSize = windowSize,
                hopSize = hopSize,
                featureBins = featureBins,
                dither = dither,
                preemphasis = preemphasis,
            )
        }
    }
}
