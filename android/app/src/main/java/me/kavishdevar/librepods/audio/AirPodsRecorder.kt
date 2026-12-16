/*
    Glint, a fork of LibrePods - AirPods liberated from Apple's ecosystem
    Copyright (C) 2026 Glint contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/
package me.kavishdevar.librepods.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue

/**
 * Records straight from the AirPods' microphones over their own link (AACP message 0x58),
 * without switching Bluetooth into call mode. The AirPods send AAC-ELD frames; Android's
 * decoder turns them into PCM, saved as a WAV file. Ported from LibrePods' rewrite branch,
 * where it is marked work in progress: experimental here too.
 */
object AirPodsRecorder {
    const val OPCODE: Byte = 0x58

    /** Default sample rate matching csd-0 (0xF8 0xE6 0x30 0x00 -> AAC-ELD 48 kHz mono). */
    const val DEFAULT_SAMPLE_RATE = 48_000

    /** Body to start the microphone stream (after the 04 00 04 00 header). */
    val START = byteArrayOf(OPCODE, 0x00, 0x00, 0x00, 0x09, 0x00, 0x00, 0x01, 0x82.toByte(), 0x00, 0x00, 0x00, 0x04, 0x96.toByte(), 0x00)
    val STOP = byteArrayOf(OPCODE, 0x00, 0x00, 0x00, 0x02, 0x00, 0x03, 0x01)

    data class State(
        val recording: Boolean = false,
        val startedAt: Long = 0L,
        val frames: Int = 0,
        val file: File? = null,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pro-recorder").apply { isDaemon = true } }
    private val pendingPackets = LinkedBlockingQueue<ByteArray>(256)
    private val lock = Any()
    @Volatile private var active = false
    private var decoder: EldDecoder? = null
    private var writer: WavWriter? = null
    private var currentFile: File? = null
    private var wroteAudioBytes = 0L

    /** Optional live PCM tap (48 kHz mono PCM) consumed by Flow when AirPods native AAC-ELD mic is selected. */
    @Volatile
    var pcmTap: ((pcm: ByteArray, sampleRate: Int, channels: Int) -> Unit)? = null

    fun folder(context: Context): File = File(context.filesDir, "recordings").apply { mkdirs() }

    fun recordings(context: Context): List<File> =
        folder(context).listFiles { f -> f.extension == "wav" && f.length() > 44L }
            .orEmpty()
            .sortedByDescending { it.lastModified() }

    /** Reads the actual WAV byte rate from the header (bytes 28..31) so duration matches any firmware sample rate. */
    fun durationSeconds(file: File): Long {
        val dataBytes = (file.length() - 44L).coerceAtLeast(0L)
        if (dataBytes <= 0L) return 0L
        val byteRate = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 32L) return@use 0
                raf.seek(28)
                val buf = ByteArray(4)
                raf.readFully(buf)
                ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int
            }
        }.getOrDefault(0).takeIf { it in 16_000..768_000 } ?: (DEFAULT_SAMPLE_RATE * 2)
        return dataBytes / byteRate
    }

    /** Starts a recording session; safe to call from IO (closes any previous active session first). */
    fun begin(context: Context): File? = synchronized(lock) {
        if (active || decoder != null || writer != null) {
            closeSessionLocked(deleteIfEmpty = true)
        }
        pendingPackets.clear()
        try {
            val file = File(
                folder(context),
                "Recording ${java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date())}.wav",
            )
            val d = EldDecoder()
            val w = WavWriter(file, sampleRate = DEFAULT_SAMPLE_RATE, channels = 1)
            decoder = d
            writer = w
            currentFile = file
            wroteAudioBytes = 0L
            active = true
            _state.value = State(recording = true, startedAt = System.currentTimeMillis(), file = file)
            file
        } catch (e: Exception) {
            Log.e("AirPodsRecorder", "Couldn't start", e)
            closeSessionLocked(deleteIfEmpty = true)
            _state.value = State(error = "Couldn't start the recorder on this phone: ${e.message}")
            null
        }
    }

    /** Stops recording cleanly off the caller's thread if needed, flushing queued audio frames first. */
    fun end() {
        active = false
        _state.update { it.copy(recording = false) }
        worker.execute {
            synchronized(lock) {
                drainQueueLocked()
                closeSessionLocked(deleteIfEmpty = true)
            }
        }
    }

    /** Synchronous stop for service teardown so headers are guaranteed finalized before exit. */
    fun endBlocking() {
        active = false
        _state.update { it.copy(recording = false) }
        synchronized(lock) {
            drainQueueLocked()
            closeSessionLocked(deleteIfEmpty = true)
        }
    }

    /** A 0x58 packet (with the 04 00 04 00 header) from the AirPods. Never blocks the Bluetooth read loop. */
    fun onPacket(packet: ByteArray) {
        if (!active) return
        if (!pendingPackets.offer(packet)) {
            pendingPackets.poll()
            pendingPackets.offer(packet)
        }
        worker.execute {
            synchronized(lock) {
                drainQueueLocked()
            }
        }
    }

    private fun drainQueueLocked() {
        val d = decoder ?: return
        val w = writer ?: return
        while (true) {
            val pkt = pendingPackets.poll() ?: break
            val frames = parseFrames(pkt)
            for (au in frames) {
                try {
                    d.decode(au) { pcm, sampleRate, channels ->
                        w.updateFormat(sampleRate, channels)
                        w.write(pcm)
                        wroteAudioBytes += pcm.size
                        runCatching { pcmTap?.invoke(pcm, sampleRate, channels) }
                    }
                } catch (e: Exception) {
                    Log.w("AirPodsRecorder", "decode: ${e.message}")
                }
            }
            if (frames.isNotEmpty()) _state.update { it.copy(frames = it.frames + frames.size) }
        }
    }

    private fun closeSessionLocked(deleteIfEmpty: Boolean) {
        active = false
        try {
            val d = decoder
            val w = writer
            if (d != null && w != null) {
                d.drainEos { pcm, sampleRate, channels ->
                    w.updateFormat(sampleRate, channels)
                    w.write(pcm)
                    wroteAudioBytes += pcm.size
                    runCatching { pcmTap?.invoke(pcm, sampleRate, channels) }
                }
            }
        } catch (_: Exception) {}
        try { writer?.close() } catch (_: Exception) {}
        try { decoder?.close() } catch (_: Exception) {}
        val file = currentFile
        val empty = wroteAudioBytes <= 0L
        writer = null
        decoder = null
        currentFile = null
        wroteAudioBytes = 0L
        pendingPackets.clear()
        if (deleteIfEmpty && empty && file != null) {
            runCatching { file.delete() }
        }
        _state.update { it.copy(recording = false, file = if (deleteIfEmpty && empty) null else it.file) }
    }

    /** Access units in a microphone packet: from byte 22, repeated (timestamp u32 LE, length u8, data). */
    fun parseFrames(packet: ByteArray): List<ByteArray> {
        if (packet.size < 22 || packet[4] != OPCODE) return emptyList()
        if (packet[6] != 0x01.toByte() || packet[7] != 0x00.toByte()) return emptyList()
        val out = mutableListOf<ByteArray>()
        var offset = 22
        while (offset + 5 <= packet.size) {
            val length = packet[offset + 4].toInt() and 0xFF
            val start = offset + 5
            val end = start + length
            if (end > packet.size) break
            out += packet.copyOfRange(start, end)
            offset = end
        }
        return out
    }
}

/** AAC-ELD decoder configured to match the AirPods' 48 kHz mono ELD stream, tracking real codec output format. */
class EldDecoder : AutoCloseable {
    private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    var outputSampleRate: Int = AirPodsRecorder.DEFAULT_SAMPLE_RATE
        private set
    var outputChannels: Int = 1
        private set

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AirPodsRecorder.DEFAULT_SAMPLE_RATE, 1)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
        // ISO/IEC 14496-3 AudioSpecificConfig: objectType=39 (AAC-ELD), freqIndex=3 (48 kHz), channels=1.
        format.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x30, 0x00)))
        codec.configure(format, null, null, 0)
        codec.start()
    }

    fun decode(accessUnit: ByteArray, onPcm: (pcm: ByteArray, sampleRate: Int, channels: Int) -> Unit) {
        val input = codec.dequeueInputBuffer(10_000)
        if (input >= 0) {
            codec.getInputBuffer(input)?.apply { clear(); put(accessUnit) }
            codec.queueInputBuffer(input, 0, accessUnit.size, 0, 0)
        }
        drainOutputs(onPcm, waitUs = 0)
    }

    fun drainEos(onPcm: (pcm: ByteArray, sampleRate: Int, channels: Int) -> Unit) {
        val input = codec.dequeueInputBuffer(5_000)
        if (input >= 0) {
            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drainOutputs(onPcm, waitUs = 5_000)
        }
    }

    private fun drainOutputs(onPcm: (pcm: ByteArray, sampleRate: Int, channels: Int) -> Unit, waitUs: Long) {
        while (true) {
            val output = codec.dequeueOutputBuffer(info, waitUs)
            if (output < 0) {
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = codec.outputFormat
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        outputSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8_000, 192_000)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        outputChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                    }
                    continue
                }
                break
            }
            val buffer = codec.getOutputBuffer(output)
            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
            if (buffer != null && info.size > 0) {
                val pcm = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                buffer.get(pcm)
                onPcm(pcm, outputSampleRate, outputChannels)
            }
            codec.releaseOutputBuffer(output, false)
            if (eos) break
        }
    }

    override fun close() {
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }
}

/** 16-bit PCM to a WAV file; final sample rate, channel count, and header sizes are filled in on close. */
class WavWriter(
    file: File,
    private var sampleRate: Int = AirPodsRecorder.DEFAULT_SAMPLE_RATE,
    private var channels: Int = 1,
) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw")
    private var dataSize = 0L

    init {
        raf.write(buildHeader(sampleRate, channels, 0L))
    }

    fun updateFormat(newSampleRate: Int, newChannels: Int) {
        if (newSampleRate in 8_000..192_000) sampleRate = newSampleRate
        if (newChannels in 1..2) channels = newChannels
    }

    fun write(pcm: ByteArray) {
        raf.write(pcm)
        dataSize += pcm.size
    }

    override fun close() {
        raf.seek(0)
        raf.write(buildHeader(sampleRate, channels, dataSize))
        raf.close()
    }

    companion object {
        fun buildHeader(sampleRate: Int, channels: Int, dataSize: Long): ByteArray {
            val blockAlign = (channels * 2).toShort()
            val byteRate = sampleRate * channels * 2
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt((36 + dataSize).toInt()).put("WAVE".toByteArray())
            h.put("fmt ".toByteArray())
                .putInt(16)
                .putShort(1) // PCM
                .putShort(channels.toShort())
                .putInt(sampleRate)
                .putInt(byteRate)
                .putShort(blockAlign)
                .putShort(16)
            h.put("data".toByteArray()).putInt(dataSize.toInt())
            return h.array()
        }
    }
}
