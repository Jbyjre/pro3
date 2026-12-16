package me.kavishdevar.librepods.flow.asr.storage

import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.audio.WaveformAnalyzer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Append-only, crash-resilient 16 kHz 16-bit mono WAV writer.
 *
 * Streams PCM straight to disk and periodically patches the 44-byte RIFF header + fsyncs so
 * even an OS kill or battery drop mid-ramble preserves every spoken second on disk.
 */
class AppendOnlyWavWriter(
    val file: File,
    private val sampleRate: Int = AudioFormatSpec.SAMPLE_RATE,
    private val channels: Int = AudioFormatSpec.CHANNELS,
    private val checkpointIntervalBytes: Long = AudioFormatSpec.SAMPLE_RATE.toLong() * 2L * 5L, // ~5 s
) : AutoCloseable {

    private val lock = Any()
    private val raf: RandomAccessFile
    private var dataBytes: Long = 0L
    private var bytesSinceCheckpoint: Long = 0L
    private var closed = false

    init {
        file.parentFile?.mkdirs()
        raf = RandomAccessFile(file, "rw")
        raf.setLength(0L)
        raf.write(buildHeader(sampleRate, channels, 0L))
    }

    val totalDataBytes: Long
        get() = synchronized(lock) { dataBytes }

    val durationMs: Long
        get() {
            val byteRate = sampleRate.toLong() * channels.toLong() * 2L
            return if (byteRate <= 0L) 0L else (totalDataBytes * 1000L) / byteRate
        }

    fun append(pcm16Le: ByteArray) {
        if (pcm16Le.isEmpty()) return
        synchronized(lock) {
            if (closed) return
            raf.seek(HEADER_SIZE + dataBytes)
            raf.write(pcm16Le)
            dataBytes += pcm16Le.size
            bytesSinceCheckpoint += pcm16Le.size
            if (bytesSinceCheckpoint >= checkpointIntervalBytes) {
                patchHeaderLocked(sync = true)
                bytesSinceCheckpoint = 0L
            }
        }
    }

    fun checkpoint() {
        synchronized(lock) {
            if (!closed) {
                patchHeaderLocked(sync = true)
                bytesSinceCheckpoint = 0L
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { patchHeaderLocked(sync = true) }
            runCatching { raf.close() }
        }
    }

    private fun patchHeaderLocked(sync: Boolean) {
        val pos = HEADER_SIZE + dataBytes
        raf.seek(0L)
        raf.write(buildHeader(sampleRate, channels, dataBytes))
        raf.seek(pos)
        if (sync) {
            runCatching { raf.fd.sync() }
        }
    }

    companion object {
        const val HEADER_SIZE = 44L

        fun buildHeader(sampleRate: Int, channels: Int, dataSize: Long): ByteArray {
            val clampedData = dataSize.coerceIn(0L, Int.MAX_VALUE.toLong() - 36L)
            val blockAlign = (channels * 2).toShort()
            val byteRate = sampleRate * channels * 2
            val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            buf.put("RIFF".toByteArray(Charsets.US_ASCII))
            buf.putInt((36L + clampedData).toInt())
            buf.put("WAVE".toByteArray(Charsets.US_ASCII))
            buf.put("fmt ".toByteArray(Charsets.US_ASCII))
            buf.putInt(16)
            buf.putShort(1) // PCM
            buf.putShort(channels.toShort())
            buf.putInt(sampleRate)
            buf.putInt(byteRate)
            buf.putShort(blockAlign)
            buf.putShort(16)
            buf.put("data".toByteArray(Charsets.US_ASCII))
            buf.putInt(clampedData.toInt())
            return buf.array()
        }
    }
}

/**
 * Repairs incomplete WAV headers after an unexpected process kill and extracts compact waveform peaks for UI replay.
 */
object WavHeaderRepair {

    data class InspectedWav(
        val valid: Boolean,
        val repaired: Boolean,
        val dataBytes: Long,
        val durationMs: Long,
        val peaks: List<Float>,
    )

    fun repairAndInspect(file: File, barCount: Int = 36): InspectedWav {
        if (!file.exists() || file.length() <= AppendOnlyWavWriter.HEADER_SIZE) {
            return InspectedWav(valid = false, repaired = false, dataBytes = 0L, durationMs = 0L, peaks = emptyList())
        }
        val actualDataBytes = ((file.length() - AppendOnlyWavWriter.HEADER_SIZE) / 2L) * 2L
        var sampleRate = AudioFormatSpec.SAMPLE_RATE
        var channels = AudioFormatSpec.CHANNELS
        var repaired = false

        RandomAccessFile(file, "rw").use { raf ->
            val header = ByteArray(44)
            raf.readFully(header)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val riffOk = header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
                header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte()
            val headerChannels = bb.getShort(22).toInt().takeIf { it in 1..2 } ?: AudioFormatSpec.CHANNELS
            val headerRate = bb.getInt(24).takeIf { it in 8_000..192_000 } ?: AudioFormatSpec.SAMPLE_RATE
            val declaredData = bb.getInt(40).toLong() and 0xFFFFFFFFL
            sampleRate = headerRate
            channels = headerChannels

            if (!riffOk || declaredData != actualDataBytes) {
                raf.seek(0L)
                raf.write(AppendOnlyWavWriter.buildHeader(sampleRate, channels, actualDataBytes))
                runCatching { raf.fd.sync() }
                repaired = true
            }
        }

        val byteRate = sampleRate.toLong() * channels.toLong() * 2L
        val durationMs = if (byteRate > 0L) (actualDataBytes * 1000L) / byteRate else 0L
        val peaks = extractWaveformPeaks(file, actualDataBytes, barCount)
        return InspectedWav(
            valid = actualDataBytes > 0L,
            repaired = repaired,
            dataBytes = actualDataBytes,
            durationMs = durationMs,
            peaks = peaks,
        )
    }

    fun extractWaveformPeaks(file: File, dataBytes: Long, barCount: Int = 36): List<Float> {
        if (!file.exists() || dataBytes <= 0L || barCount <= 0) return emptyList()
        val result = ArrayList<Float>(barCount)
        val stride = max(2L, (dataBytes / barCount) and 1L.inv())
        val probeBytes = min(stride, 2_048L).toInt().coerceAtLeast(2)
        val buf = ByteArray(probeBytes)
        RandomAccessFile(file, "r").use { raf ->
            for (i in 0 until barCount) {
                val offset = AppendOnlyWavWriter.HEADER_SIZE + (i * stride)
                if (offset >= file.length()) {
                    result.add(0f)
                    continue
                }
                raf.seek(offset)
                val read = raf.read(buf, 0, min(probeBytes.toLong(), file.length() - offset).toInt())
                if (read >= 2) {
                    val slice = if (read == buf.size) buf else buf.copyOf(read and 1.inv())
                    val (rms, _, _) = WaveformAnalyzer.analyze(slice)
                    result.add(rms)
                } else {
                    result.add(0f)
                }
            }
        }
        return result
    }
}
