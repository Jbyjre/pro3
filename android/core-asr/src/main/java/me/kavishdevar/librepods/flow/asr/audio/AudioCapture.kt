package me.kavishdevar.librepods.flow.asr.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Canonical Flow audio wire format: 16 kHz, 16-bit signed little-endian mono PCM, 100 ms frames.
 * Matches Gemini Transcribe Live 1 (16 kHz raw PCM in 100 ms chunks) and on-device ONNX models.
 */
object AudioFormatSpec {
    const val SAMPLE_RATE = 16_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val BYTES_PER_SAMPLE = 2
    const val CHUNK_MS = 100
    const val CHUNK_SAMPLES = (SAMPLE_RATE * CHUNK_MS) / 1000 // 1,600 samples
    const val CHUNK_BYTES = CHUNK_SAMPLES * BYTES_PER_SAMPLE // 3,200 bytes
    const val METER_SUBFRAME_MS = 25
    const val METER_SUBFRAME_SAMPLES = (SAMPLE_RATE * METER_SUBFRAME_MS) / 1000 // 400 samples (40 Hz)
    const val METER_SUBFRAME_BYTES = METER_SUBFRAME_SAMPLES * BYTES_PER_SAMPLE // 800 bytes
}

/**
 * Single 100 ms PCM chunk emitted down [PcmFanOutBus] with precomputed whisper-sensitive levels.
 */
data class PcmFrame(
    val pcm16Le: ByteArray,
    val sequence: Long,
    val timestampMs: Long,
    val rms: Float,
    val peak: Float,
    val bars: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PcmFrame) return false
        return sequence == other.sequence && timestampMs == other.timestampMs
    }

    override fun hashCode(): Int = sequence.hashCode() * 31 + timestampMs.hashCode()
}

/**
 * Live audio meter snapshot consumed by both the floating pill and the Flow tab waveform orb.
 */
data class WaveformSnapshot(
    val rms: Float = 0f,
    val peak: Float = 0f,
    val bars: List<Float> = List(WaveformAnalyzer.BAR_COUNT) { 0f },
    val isWhisperDetected: Boolean = false,
)

/**
 * Pluggable PCM capture source. Both the S26 FE built-in mic override and the experimental
 * AirPods AAC-ELD native stream sit behind this identical interface.
 */
interface AudioCaptureSource {
    val kind: AudioSourceKind
    fun start(onChunk: (ByteArray) -> Unit): Boolean
    fun start(onChunk: (ByteArray) -> Unit, onMeterSubframe: (ByteArray) -> Unit): Boolean = start(onChunk)
    fun stop()
}

/**
 * Soft-knee software RMS normalizer tuned for quiet whispers and relaxed speech without a harsh noise gate.
 * Keeps quiet syllables intelligible while soft-limiting sudden plosives smoothly via tanh().
 */
class WhisperNormalizer(
    private val enabled: Boolean = true,
    private val targetRms: Float = 0.15f,
    private val maxGain: Float = 6.0f,
    private val minSignalFloor: Float = 0.0018f,
) {
    private var smoothedGain = 1.0f

    fun process(pcm16Le: ByteArray): ByteArray {
        if (!enabled || pcm16Le.size < 2) return pcm16Le
        val sampleCount = pcm16Le.size / 2
        val shorts = ShortArray(sampleCount)
        ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)

        var sumSq = 0.0
        for (s in shorts) {
            val f = s / 32768.0
            sumSq += f * f
        }
        val rms = sqrt(sumSq / sampleCount).toFloat()

        // Never boost pure silence (thermal noise floor), and gently lift whispers above minSignalFloor.
        val desiredGain = if (rms < minSignalFloor) {
            1.0f
        } else {
            (targetRms / rms).coerceIn(1.0f, maxGain)
        }
        // Fast attack for whisper onset, calm release to avoid breathing/pumping artifacts.
        val alpha = if (desiredGain > smoothedGain) 0.35f else 0.12f
        smoothedGain += (desiredGain - smoothedGain) * alpha

        if (smoothedGain <= 1.02f) return pcm16Le

        val out = ByteArray(pcm16Le.size)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            val boosted = (shorts[i] / 32768.0f) * smoothedGain
            // Soft limiter above 0.80 so loud sounds never hard-clip.
            val limited = if (abs(boosted) > 0.80f) {
                (tanh(boosted.toDouble()) * 0.96).toFloat()
            } else {
                boosted
            }
            val sample = (limited * 32767.0f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            outBuf.putShort(sample)
        }
        return out
    }
}

/**
 * Computes whisper-sensitive RMS, peak, and 14-bar visualizer levels using logarithmic dBFS mapping
 * on the RAW pre-AGC audio so louder speech drives noticeably taller bars and softer speech shrinks calmly.
 */
object WaveformAnalyzer {
    const val BAR_COUNT = 14
    private const val MIN_DB = -52f
    private const val MAX_DB = -6f

    fun analyze(pcm16Le: ByteArray): Triple<Float, Float, FloatArray> {
        val sampleCount = pcm16Le.size / 2
        if (sampleCount <= 0) return Triple(0f, 0f, FloatArray(BAR_COUNT))
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        var maxAbs = 0f
        val bars = FloatArray(BAR_COUNT)
        val samplesPerBar = max(1, sampleCount / BAR_COUNT)

        var barIdx = 0
        var barSumSq = 0.0
        var barCount = 0

        for (i in 0 until sampleCount) {
            val sample = bb.short / 32768f
            val absSample = abs(sample)
            if (absSample > maxAbs) maxAbs = absSample
            sumSq += sample * sample
            barSumSq += sample * sample
            barCount++
            if (barCount >= samplesPerBar && barIdx < BAR_COUNT) {
                val bRms = sqrt(barSumSq / barCount).toFloat()
                bars[barIdx] = rmsToVisualLevel(bRms)
                barIdx++
                barSumSq = 0.0
                barCount = 0
            }
        }
        while (barIdx < BAR_COUNT) {
            bars[barIdx] = if (barCount > 0) rmsToVisualLevel(sqrt(barSumSq / barCount).toFloat()) else 0f
            barIdx++
        }
        val rms = sqrt(sumSq / sampleCount).toFloat()
        return Triple(rmsToVisualLevel(rms), maxAbs.coerceIn(0f, 1f), bars)
    }

    fun rmsToVisualLevel(linearRms: Float): Float {
        if (linearRms <= 1e-6f) return 0f
        val db = (20.0 * ln(linearRms.toDouble()) / ln(10.0)).toFloat()
        val normalized = ((db - MIN_DB) / (MAX_DB - MIN_DB)).coerceIn(0f, 1f)
        // Perceptual loudness curve: keeps whispers subtly visible while letting loud speech surge clearly.
        return normalized.pow(1.25f)
    }
}

/**
 * Linear resampler turning arbitrary PCM (e.g., AirPods 48 kHz mono/stereo AAC-ELD) into 16 kHz mono PCM.
 */
object PcmResampler {
    fun to16kMono(inputPcm16Le: ByteArray, inputSampleRate: Int, inputChannels: Int): ByteArray {
        val channels = inputChannels.coerceIn(1, 2)
        val srcRate = inputSampleRate.coerceIn(8_000, 192_000)
        val totalSamples = inputPcm16Le.size / 2
        val inputFrames = totalSamples / channels
        if (inputFrames <= 0) return ByteArray(0)

        val mono = FloatArray(inputFrames)
        val inBuf = ByteBuffer.wrap(inputPcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until inputFrames) {
            mono[i] = if (channels == 1) {
                inBuf.short.toFloat()
            } else {
                val left = inBuf.short.toInt()
                val right = inBuf.short.toInt()
                (left + right) * 0.5f
            }
        }
        if (srcRate == AudioFormatSpec.SAMPLE_RATE) {
            val out = ByteArray(inputFrames * 2)
            val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            for (s in mono) {
                outBuf.putShort(s.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
            return out
        }

        val ratio = srcRate.toDouble() / AudioFormatSpec.SAMPLE_RATE.toDouble()
        val outFrames = max(1, (inputFrames / ratio).toInt())
        val out = ByteArray(outFrames * 2)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outFrames) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, inputFrames - 1)
            val idx1 = min(idx0 + 1, inputFrames - 1)
            val frac = (srcPos - idx0).toFloat()
            val sample = mono[idx0] + (mono[idx1] - mono[idx0]) * frac
            outBuf.putShort(sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        return out
    }
}

/**
 * Default high-reliability capture source: locks `AudioRecord` to `TYPE_BUILTIN_MIC` so AirPods Pro 3
 * stay in A2DP stereo without switching to HFP/SCO call mode or engaging Bluetooth noise gates.
 */
class BuiltInMicCaptureSource(
    private val context: Context,
    override val kind: AudioSourceKind = AudioSourceKind.BUILT_IN_MIC,
    private val useUnprocessed: Boolean = false,
) : AudioCaptureSource {

    private val running = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var readThread: Thread? = null

    override fun start(onChunk: (ByteArray) -> Unit): Boolean = start(onChunk) {}

    @SuppressLint("MissingPermission")
    override fun start(onChunk: (ByteArray) -> Unit, onMeterSubframe: (ByteArray) -> Unit): Boolean {
        if (!running.compareAndSet(false, true)) return true
        val minBuf = AudioRecord.getMinBufferSize(
            AudioFormatSpec.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            Log.e(TAG, "AudioRecord.getMinBufferSize failed: $minBuf")
            running.set(false)
            return false
        }
        val bufferBytes = max(minBuf * 2, AudioFormatSpec.CHUNK_BYTES * 4)
        val primarySource = if (useUnprocessed) {
            MediaRecorder.AudioSource.UNPROCESSED
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }

        val rec = createAudioRecord(primarySource, bufferBytes)
            ?: (if (primarySource != MediaRecorder.AudioSource.MIC) createAudioRecord(MediaRecorder.AudioSource.MIC, bufferBytes) else null)

        if (rec == null) {
            Log.e(TAG, "AudioRecord could not be initialized on any audio source")
            running.set(false)
            return false
        }

        if (kind == AudioSourceKind.BUILT_IN_MIC) {
            val am = context.getSystemService(AudioManager::class.java)
            val builtIn = pickPrimaryBuiltInMic(am?.getDevices(AudioManager.GET_DEVICES_INPUTS))
            if (builtIn != null) {
                val ok = runCatching { rec.setPreferredDevice(builtIn) }.getOrDefault(false)
                Log.d(TAG, "Preferred input locked to primary TYPE_BUILTIN_MIC (addr=${builtIn.address}): $ok")
            }
        }

        try {
            rec.startRecording()
        } catch (t: Throwable) {
            Log.e(TAG, "startRecording failed: ${t.message}")
            runCatching { rec.release() }
            running.set(false)
            return false
        }

        recorder = rec
        val thread = Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            val chunk = ByteArray(AudioFormatSpec.CHUNK_BYTES)
            val subBuf = ByteArray(AudioFormatSpec.METER_SUBFRAME_BYTES)
            var filled = 0
            while (running.get()) {
                val read = try {
                    rec.read(subBuf, 0, subBuf.size, AudioRecord.READ_BLOCKING)
                } catch (_: Throwable) {
                    break
                }
                if (read <= 0) {
                    if (read < 0) Log.w(TAG, "AudioRecord read error: $read")
                    continue
                }
                // 40 Hz raw pre-AGC loudness update for crisp sound-bar motion.
                onMeterSubframe(if (read == subBuf.size) subBuf.copyOf() else subBuf.copyOf(read))

                var srcOff = 0
                while (srcOff < read) {
                    val toCopy = min(chunk.size - filled, read - srcOff)
                    System.arraycopy(subBuf, srcOff, chunk, filled, toCopy)
                    filled += toCopy
                    srcOff += toCopy
                    if (filled >= chunk.size) {
                        onChunk(chunk.copyOf())
                        filled = 0
                    }
                }
            }
            if (filled > 0) {
                onChunk(chunk.copyOf(filled))
            }
        }, "flow-pcm-capture").apply { isDaemon = true }
        readThread = thread
        thread.start()
        return true
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(audioSource: Int, bufferBytes: Int): AudioRecord? {
        val rec = try {
            AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(AudioFormatSpec.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .build()
        } catch (t: Throwable) {
            Log.w(TAG, "AudioRecord init failed for source=$audioSource: ${t.message}")
            return null
        }
        return if (rec.state == AudioRecord.STATE_INITIALIZED) {
            rec
        } else {
            runCatching { rec.release() }
            null
        }
    }

    private fun pickPrimaryBuiltInMic(devices: Array<AudioDeviceInfo>?): AudioDeviceInfo? {
        val builtIns = devices?.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }.orEmpty()
        if (builtIns.isEmpty()) return null
        return builtIns.firstOrNull { it.address.equals("bottom", ignoreCase = true) }
            ?: builtIns.firstOrNull {
                it.address.contains("bottom", ignoreCase = true) ||
                    it.address.contains("primary", ignoreCase = true)
            }
            ?: builtIns.firstOrNull {
                !it.address.contains("back", ignoreCase = true) &&
                    !it.address.contains("rear", ignoreCase = true) &&
                    !it.address.contains("top", ignoreCase = true)
            }
            ?: builtIns.first()
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        val rec = recorder
        recorder = null
        runCatching { rec?.stop() }
        runCatching { readThread?.join(400L) }
        readThread = null
        runCatching { rec?.release() }
    }

    private companion object {
        const val TAG = "BuiltInMicCapture"
    }
}

/**
 * Pluggable capture source fed by external PCM callbacks (such as the experimental AirPods 0x58 AAC-ELD tap).
 * Automatically resamples incoming frames to 16 kHz mono and emits uniform 100 ms chunks.
 */
class ExternalPcmCaptureSource(
    override val kind: AudioSourceKind,
    private val onStartStream: () -> Boolean,
    private val onStopStream: () -> Unit,
) : AudioCaptureSource {

    private val running = AtomicBoolean(false)
    private val lock = Any()
    private var chunkCallback: ((ByteArray) -> Unit)? = null
    private var accumulator = ByteArray(AudioFormatSpec.CHUNK_BYTES * 2)
    private var accSize = 0

    override fun start(onChunk: (ByteArray) -> Unit): Boolean {
        if (!running.compareAndSet(false, true)) return true
        synchronized(lock) {
            chunkCallback = onChunk
            accSize = 0
        }
        if (!onStartStream()) {
            running.set(false)
            synchronized(lock) { chunkCallback = null }
            return false
        }
        return true
    }

    /** Push raw decoded PCM from AirPods AAC-ELD or a test harness. */
    fun pushPcm(pcm16Le: ByteArray, sampleRate: Int, channels: Int) {
        if (!running.get() || pcm16Le.isEmpty()) return
        val resampled = PcmResampler.to16kMono(pcm16Le, sampleRate, channels)
        if (resampled.isEmpty()) return
        val toEmit = mutableListOf<ByteArray>()
        val cb: ((ByteArray) -> Unit)?
        synchronized(lock) {
            cb = chunkCallback
            if (accSize + resampled.size > accumulator.size) {
                accumulator = accumulator.copyOf(max(accumulator.size * 2, accSize + resampled.size))
            }
            System.arraycopy(resampled, 0, accumulator, accSize, resampled.size)
            accSize += resampled.size
            while (accSize >= AudioFormatSpec.CHUNK_BYTES) {
                toEmit += accumulator.copyOfRange(0, AudioFormatSpec.CHUNK_BYTES)
                val remaining = accSize - AudioFormatSpec.CHUNK_BYTES
                if (remaining > 0) {
                    System.arraycopy(accumulator, AudioFormatSpec.CHUNK_BYTES, accumulator, 0, remaining)
                }
                accSize = remaining
            }
        }
        if (cb != null) {
            for (chunk in toEmit) cb.invoke(chunk)
        }
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        val tail: ByteArray?
        val cb: ((ByteArray) -> Unit)?
        synchronized(lock) {
            tail = if (accSize > 0) accumulator.copyOf(accSize) else null
            accSize = 0
            cb = chunkCallback
            chunkCallback = null
        }
        runCatching { onStopStream() }
        if (tail != null && cb != null) cb.invoke(tail)
    }
}

/**
 * Single-capture PCM fan-out tee: distributes each 100 ms PCM chunk to disk storage, waveform UI,
 * and one or more concurrent ASR engines without opening multiple `AudioRecord` instances.
 */
class PcmFanOutBus(
    whisperBoostEnabled: Boolean = true,
) {
    private val normalizer = WhisperNormalizer(enabled = whisperBoostEnabled)
    private val sequence = AtomicLong(0L)
    private val meterLock = Any()
    private var smoothedRms = 0f
    private val smoothedBars = FloatArray(WaveformAnalyzer.BAR_COUNT)
    @Volatile var totalAudioFrames: Long = 0L
        private set
    @Volatile var lastNonZeroFrameAtMs: Long = 0L
        private set
    @Volatile private var hasExternalMeter = false
    private val subscribers = CopyOnWriteArrayList<Channel<PcmFrame>>()
    private val _waveform = MutableStateFlow(WaveformSnapshot())
    val waveform: StateFlow<WaveformSnapshot> = _waveform.asStateFlow()

    /** Register a consumer receiving bounded PCM frames (never blocks the audio capture thread). */
    fun subscribe(capacity: Int = 256, dropOldest: Boolean = false): ReceiveChannel<PcmFrame> {
        val channel = Channel<PcmFrame>(
            capacity = capacity,
            onBufferOverflow = if (dropOldest) BufferOverflow.DROP_OLDEST else BufferOverflow.SUSPEND,
        )
        subscribers.add(channel)
        return channel
    }

    fun unsubscribe(channel: ReceiveChannel<PcmFrame>) {
        val ch = subscribers.firstOrNull { it === channel } ?: return
        subscribers.remove(ch)
        ch.close()
    }

    /** Updates the live waveform meter at 40 Hz from RAW pre-AGC PCM so loud vs soft speech reads cleanly. */
    fun publishMeterSample(rawSubframePcm16Le: ByteArray, nowMs: Long = System.currentTimeMillis()) {
        if (rawSubframePcm16Le.size < 2) return
        hasExternalMeter = true
        updateMeterLocked(rawSubframePcm16Le, nowMs)
    }

    /** Push one raw 16 kHz mono PCM chunk from the single active [AudioCaptureSource]. */
    fun publish(rawPcm16Le: ByteArray, nowMs: Long = System.currentTimeMillis()): PcmFrame {
        totalAudioFrames = sequence.incrementAndGet()
        val (rawRms, rawPeak, rawBars) = WaveformAnalyzer.analyze(rawPcm16Le)
        if (rawPeak > 0.0005f) {
            lastNonZeroFrameAtMs = nowMs
        }
        val processed = normalizer.process(rawPcm16Le)
        if (!hasExternalMeter) {
            updateMeterFromAnalysis(rawRms, rawPeak, rawBars)
        }
        val frame = PcmFrame(
            pcm16Le = processed,
            sequence = totalAudioFrames,
            timestampMs = nowMs,
            rms = rawRms,
            peak = rawPeak,
            bars = rawBars,
        )
        for (subscriber in subscribers) {
            subscriber.trySend(frame)
        }
        return frame
    }

    private fun updateMeterLocked(rawPcm16Le: ByteArray, nowMs: Long) {
        val (rms, peak, bars) = WaveformAnalyzer.analyze(rawPcm16Le)
        if (peak > 0.0005f) {
            lastNonZeroFrameAtMs = nowMs
        }
        updateMeterFromAnalysis(rms, peak, bars)
    }

    private fun updateMeterFromAnalysis(rms: Float, peak: Float, bars: FloatArray) {
        val snapshot = synchronized(meterLock) {
            val rmsAlpha = if (rms > smoothedRms) 0.55f else 0.22f
            smoothedRms += (rms - smoothedRms) * rmsAlpha
            for (i in 0 until WaveformAnalyzer.BAR_COUNT) {
                val target = bars.getOrElse(i) { 0f }
                val alpha = if (target > smoothedBars[i]) 0.55f else 0.22f
                smoothedBars[i] += (target - smoothedBars[i]) * alpha
            }
            WaveformSnapshot(
                rms = smoothedRms.coerceIn(0f, 1f),
                peak = peak.coerceIn(0f, 1f),
                bars = smoothedBars.toList(),
                isWhisperDetected = smoothedRms in 0.05f..0.40f,
            )
        }
        _waveform.value = snapshot
    }

    /** Signal end-of-stream cleanly to all registered consumers and reset live meters. */
    fun closeAll() {
        for (subscriber in subscribers) {
            subscriber.close()
        }
        subscribers.clear()
        synchronized(meterLock) {
            smoothedRms = 0f
            smoothedBars.fill(0f)
        }
        hasExternalMeter = false
        _waveform.value = WaveformSnapshot()
    }
}
