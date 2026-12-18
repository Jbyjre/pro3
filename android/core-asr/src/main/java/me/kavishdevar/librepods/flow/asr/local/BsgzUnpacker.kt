package me.kavishdevar.librepods.flow.asr.local

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Pure-Kotlin implementation of Whisperian's `byte-shuffle-gzip-v1` unpacker (`unpack.py`).
 *
 * Streams block-by-block through [GZIPInputStream], un-shuffles 4-byte strides in place,
 * verifies exact restored byte count AND lowercase hex SHA-256 before moving into place.
 */
object BsgzUnpacker {
    const val DEFAULT_BLOCK_BYTES = 1024 * 1024

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().toHexLower()
    }

    /**
     * Un-shuffles a single `byte-shuffle-gzip-v1` block matching:
     * `np.frombuffer(block[:aligned], dtype=np.uint8).reshape(4, -1).T.tobytes() + block[aligned:]`.
     */
    fun unshuffleBlock(block: ByteArray, length: Int = block.size, out: ByteArray = ByteArray(length)): ByteArray {
        val aligned = (length / 4) * 4
        val stride = aligned / 4
        for (i in 0 until stride) {
            val base = i * 4
            out[base] = block[i]
            out[base + 1] = block[stride + i]
            out[base + 2] = block[stride * 2 + i]
            out[base + 3] = block[stride * 3 + i]
        }
        if (aligned < length) {
            System.arraycopy(block, aligned, out, aligned, length - aligned)
        }
        return out
    }

    /**
     * Restores [packedFile] into [targetFile] using [expectedBytes] and [expectedSha256].
     * Throws [IllegalStateException] on truncated stream, oversized stream, or SHA-256 mismatch.
     */
    fun unpack(
        packedFile: File,
        targetFile: File,
        expectedBytes: Long,
        expectedSha256: String,
        blockBytes: Int = DEFAULT_BLOCK_BYTES,
        onProgress: ((restoredBytes: Long, totalBytes: Long) -> Unit)? = null,
    ) {
        targetFile.parentFile?.mkdirs()
        val tempOut = File(targetFile.parentFile, "${targetFile.name}.unpacking")
        val digest = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(blockBytes)
        val restored = ByteArray(blockBytes)
        var remaining = expectedBytes
        var done = 0L

        try {
            GZIPInputStream(FileInputStream(packedFile).buffered(64 * 1024), 64 * 1024).use { gz ->
                FileOutputStream(tempOut).buffered(64 * 1024).use { output ->
                    while (remaining > 0L) {
                        val want = minOf(remaining, blockBytes.toLong()).toInt()
                        var filled = 0
                        while (filled < want) {
                            val n = gz.read(block, filled, want - filled)
                            if (n < 0) {
                                throw IllegalStateException("Truncated packed weights file: ${packedFile.name}")
                            }
                            filled += n
                        }
                        unshuffleBlock(block, filled, restored)
                        output.write(restored, 0, filled)
                        digest.update(restored, 0, filled)
                        remaining -= filled
                        done += filled
                        onProgress?.invoke(done, expectedBytes)
                    }
                    if (gz.read() != -1) {
                        throw IllegalStateException("Oversized packed weights file: ${packedFile.name}")
                    }
                    output.flush()
                }
            }
            val actualHex = digest.digest().toHexLower()
            if (tempOut.length() != expectedBytes || !actualHex.equals(expectedSha256, ignoreCase = true)) {
                throw IllegalStateException("Checksum mismatch after unpacking ${targetFile.name}")
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tempOut.renameTo(targetFile)) {
                tempOut.copyTo(targetFile, overwrite = true)
                tempOut.delete()
            }
        } catch (t: Throwable) {
            runCatching { tempOut.delete() }
            throw t
        }
    }

    private fun ByteArray.toHexLower(): String {
        val hex = CharArray(size * 2)
        val digits = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }
}
