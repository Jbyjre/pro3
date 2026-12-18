package me.kavishdevar.librepods.flow.asr.engine

import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import java.io.ByteArrayOutputStream

/**
 * Lightweight in-memory RIFF/WAV framing utilities so rolling 2-second PCM chunks can be sent
 * straight to HTTP speech endpoints without creating temp files on flash storage.
 */
object WavEncoding {
    fun pcm16ToWavBytes(
        pcm16Le: ByteArray,
        sampleRate: Int = AudioFormatSpec.SAMPLE_RATE,
        channels: Int = AudioFormatSpec.CHANNELS,
        bitsPerSample: Int = AudioFormatSpec.BITS_PER_SAMPLE,
    ): ByteArray {
        val dataSize = pcm16Le.size
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val out = ByteArray(44 + dataSize)

        fun writeAscii(offset: Int, text: String) {
            for (i in text.indices) out[offset + i] = text[i].code.toByte()
        }

        fun writeIntLE(offset: Int, value: Int) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            out[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        fun writeShortLE(offset: Int, value: Int) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }

        writeAscii(0, "RIFF")
        writeIntLE(4, 36 + dataSize)
        writeAscii(8, "WAVE")
        writeAscii(12, "fmt ")
        writeIntLE(16, 16)
        writeShortLE(20, 1) // PCM
        writeShortLE(22, channels)
        writeIntLE(24, sampleRate)
        writeIntLE(28, byteRate)
        writeShortLE(32, blockAlign)
        writeShortLE(34, bitsPerSample)
        writeAscii(36, "data")
        writeIntLE(40, dataSize)
        System.arraycopy(pcm16Le, 0, out, 44, dataSize)
        return out
    }

    /** Strips a standard 44-byte RIFF/WAVE header (or searches for the `data` subchunk). */
    fun extractPcm16(wavBytes: ByteArray): ByteArray {
        if (wavBytes.size <= 44) return ByteArray(0)
        // Walk RIFF subchunks so non-canonical WAV headers with extra metadata work too.
        var pos = 12
        while (pos + 8 <= wavBytes.size) {
            val id = String(wavBytes, pos, 4, Charsets.US_ASCII)
            val size = (wavBytes[pos + 4].toInt() and 0xFF) or
                ((wavBytes[pos + 5].toInt() and 0xFF) shl 8) or
                ((wavBytes[pos + 6].toInt() and 0xFF) shl 16) or
                ((wavBytes[pos + 7].toInt() and 0xFF) shl 24)
            if (id == "data") {
                val start = pos + 8
                val end = if (size > 0 && start + size <= wavBytes.size) start + size else wavBytes.size
                return wavBytes.copyOfRange(start, end)
            }
            if (size < 0) break
            pos += 8 + size + (size and 1)
        }
        return wavBytes.copyOfRange(44, wavBytes.size)
    }

    /** Splits raw 16 kHz mono PCM into multiple <= [maxChunkBytes] WAV payloads. */
    fun splitPcmIntoWavChunks(pcm16Le: ByteArray, maxChunkBytes: Int): List<ByteArray> {
        val alignedMax = (maxChunkBytes / 2) * 2
        if (alignedMax <= 0 || pcm16Le.size <= alignedMax) {
            return listOf(pcm16ToWavBytes(pcm16Le))
        }
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < pcm16Le.size) {
            val end = minOf(offset + alignedMax, pcm16Le.size)
            chunks += pcm16ToWavBytes(pcm16Le.copyOfRange(offset, end))
            offset = end
        }
        return chunks
    }
}

/** Shared multipart/form-data writer helper for Cohere v2 and OpenAI-style audio uploads. */
internal class MultipartFormBuilder(private val boundary: String) {
    private val out = ByteArrayOutputStream()

    fun addField(name: String, value: String) {
        out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
        out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray(Charsets.UTF_8))
        out.write(value.toByteArray(Charsets.UTF_8))
        out.write("\r\n".toByteArray(Charsets.UTF_8))
    }

    fun addFile(name: String, filename: String, contentType: String, bytes: ByteArray) {
        out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
        out.write("Content-Disposition: form-data; name=\"$name\"; filename=\"$filename\"\r\n".toByteArray(Charsets.UTF_8))
        out.write("Content-Type: $contentType\r\n\r\n".toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.write("\r\n".toByteArray(Charsets.UTF_8))
    }

    fun build(): ByteArray {
        out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }
}
