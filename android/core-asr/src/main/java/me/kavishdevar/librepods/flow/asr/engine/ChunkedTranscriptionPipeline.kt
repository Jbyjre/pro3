package me.kavishdevar.librepods.flow.asr.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * Slices a live 16 kHz mono PCM stream into fast ~2-second rolling chunks cut near natural energy dips,
 * retaining [overlapMs] of trailing audio into the next chunk so boundary words are never cut in half.
 * Pure silence chunks are skipped automatically to save API quota and CPU time.
 */
class RollingChunkSlicer(
    private val targetChunkMs: Int = 2_000,
    private val minChunkMs: Int = 1_500,
    private val maxChunkMs: Int = 2_600,
    private val overlapMs: Int = 350,
    private val speechRmsThreshold: Float = 0.0035f,
) {
    private val buffer = ByteArrayOutputStream()
    private var accumulatedMs = 0
    private var hasSpeech = false
    private val overlapBytes = ((overlapMs * AudioFormatSpec.SAMPLE_RATE) / 1000) * AudioFormatSpec.BYTES_PER_SAMPLE

    /** Feeds one PCM chunk (typically 100 ms) and returns a ready ~2 s slice when a cut point is hit. */
    fun feed(pcm16Le: ByteArray): ByteArray? {
        if (pcm16Le.isEmpty()) return null
        val chunkMs = ((pcm16Le.size / 2L) * 1000L / AudioFormatSpec.SAMPLE_RATE).toInt().coerceAtLeast(1)
        val rms = computeRms(pcm16Le)

        buffer.write(pcm16Le)
        accumulatedMs += chunkMs
        if (rms >= speechRmsThreshold) {
            hasSpeech = true
        }

        val hitMax = accumulatedMs >= maxChunkMs
        val hitDipAfterTarget = accumulatedMs >= targetChunkMs && rms < speechRmsThreshold * 1.4f
        val hitClearPauseAfterMin = accumulatedMs >= minChunkMs && rms < speechRmsThreshold * 0.7f

        if (!hitMax && !hitDipAfterTarget && !hitClearPauseAfterMin) {
            return null
        }
        return drain(keepOverlap = true)
    }

    /** Flushes any trailing spoken audio (>= 250 ms) when dictation ends. */
    fun flush(): ByteArray? = drain(keepOverlap = false, minFlushMs = 250)

    fun reset() {
        buffer.reset()
        accumulatedMs = 0
        hasSpeech = false
    }

    private fun drain(keepOverlap: Boolean, minFlushMs: Int = 0): ByteArray? {
        val all = buffer.toByteArray()
        val emit = if (hasSpeech && all.isNotEmpty() && accumulatedMs >= minFlushMs) all else null
        buffer.reset()
        hasSpeech = false
        accumulatedMs = 0

        if (keepOverlap && all.size > overlapBytes && overlapBytes > 0) {
            val start = all.size - overlapBytes
            buffer.write(all, start, overlapBytes)
            accumulatedMs = overlapMs
            // Carry speech flag only if the overlap tail actually contains energy.
            hasSpeech = computeRms(all, start, overlapBytes) >= speechRmsThreshold
        }
        return emit
    }

    private fun computeRms(pcm16Le: ByteArray, offset: Int = 0, length: Int = pcm16Le.size): Float {
        val count = length / 2
        if (count <= 0) return 0f
        val bb = ByteBuffer.wrap(pcm16Le, offset, length).order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = bb.short / 32768.0
            sumSq += s * s
        }
        return sqrt(sumSq / count).toFloat()
    }
}

/**
 * Joins ordered transcripts produced from overlapping chunks, removing duplicated
 * 1-to-6 word boundary overlaps (normalized lowercase, punctuation-insensitive) for fast speech.
 */
object OverlapTranscriptStitcher {
    fun stitch(orderedChunks: List<String>): String {
        val acc = mutableListOf<String>()
        for (raw in orderedChunks) {
            val nextWords = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (nextWords.isEmpty()) continue
            if (acc.isEmpty()) {
                acc.addAll(nextWords)
                continue
            }
            val overlap = findOverlapLength(acc, nextWords, maxOverlap = 6)
            for (i in overlap until nextWords.size) {
                acc.add(nextWords[i])
            }
        }
        return acc.joinToString(" ").trim()
    }

    private fun findOverlapLength(prev: List<String>, next: List<String>, maxOverlap: Int): Int {
        val limit = minOf(maxOverlap, prev.size, next.size)
        for (k in limit downTo 1) {
            var matches = true
            for (i in 0 until k) {
                val pNorm = normalize(prev[prev.size - k + i])
                val nNorm = normalize(next[i])
                if (pNorm.isEmpty() || pNorm != nNorm) {
                    matches = false
                    break
                }
            }
            if (matches) return k
        }
        return 0
    }

    private fun normalize(word: String): String =
        word.lowercase().replace(Regex("[^\\p{L}\\p{N}']"), "")
}

/**
 * Extracts the crisp last 5-to-6 spoken words for the floating popup's live preview window.
 */
object LiveWordTicker {
    fun extractTailWords(text: String, maxWords: Int = 6): String {
        val words = text.trim()
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        val take = maxWords.coerceIn(1, 8)
        return words.takeLast(take).joinToString(" ")
    }
}

/**
 * Bounded concurrent pre-transcription queue fed by [RollingChunkSlicer].
 *
 * Slices live dictation every ~2 seconds with 350 ms overlap while Jake is still talking,
 * tracks chunk failures so Flow can automatically trigger full-WAV recovery with zero cutoffs,
 * and streams live 5–6 word ticker updates immediately.
 */
class ChunkedTranscriptionPipeline(
    private val scope: CoroutineScope,
    private val targetChunkMs: Int = 2_000,
    private val maxConcurrency: Int = 2,
    private val transcribeChunk: suspend (chunkIndex: Int, pcm16Le: ByteArray) -> String?,
    private val onLiveTextUpdate: (stitchedText: String, latestWords: String) -> Unit = { _, _ -> },
) {
    private val slicer = RollingChunkSlicer(
        targetChunkMs = targetChunkMs.coerceIn(1_500, 4_000),
        minChunkMs = (targetChunkMs - 500).coerceAtLeast(1_000),
        maxChunkMs = (targetChunkMs + 600).coerceAtMost(4_500),
        overlapMs = 350,
    )
    private val semaphore = Semaphore(permits = maxConcurrency.coerceIn(1, 4))
    private val nextIndex = AtomicInteger(0)
    private val failedChunks = AtomicInteger(0)
    private val succeededChunks = AtomicInteger(0)
    private val results = ConcurrentHashMap<Int, String>()
    private val jobs = CopyOnWriteArrayList<Job>()

    val totalChunkCount: Int get() = nextIndex.get()
    val succeededChunkCount: Int get() = succeededChunks.get()
    val failedChunkCount: Int get() = failedChunks.get()
    val hasChunkFailures: Boolean get() = failedChunks.get() > 0

    /** Feeds one 100 ms PCM frame; immediately enqueues a worker when a ~2 s slice completes. */
    fun feedPcm(pcm16Le: ByteArray) {
        val slice = slicer.feed(pcm16Le) ?: return
        enqueueSlice(slice)
    }

    /** Flushes the final tail, awaits in-flight workers, and returns the ordered stitched transcript. */
    suspend fun finishAndJoin(timeoutMs: Long = 15_000L): String {
        slicer.flush()?.let { enqueueSlice(it) }
        val pending = jobs.toList()
        val finishedInTime = withTimeoutOrNull(timeoutMs) {
            pending.joinAll()
            true
        } ?: false
        if (!finishedInTime) {
            failedChunks.incrementAndGet()
        }
        return buildOrderedTranscript()
    }

    fun buildOrderedTranscript(): String {
        val total = nextIndex.get()
        if (total <= 0) return ""
        val ordered = ArrayList<String>(total)
        for (i in 0 until total) {
            results[i]?.takeIf { it.isNotBlank() }?.let { ordered.add(it) }
        }
        return OverlapTranscriptStitcher.stitch(ordered)
    }

    private fun enqueueSlice(slice: ByteArray) {
        val idx = nextIndex.getAndIncrement()
        val job = scope.launch {
            val text = semaphore.withPermit {
                runCatching { transcribeChunk(idx, slice) }.getOrNull()?.trim()
            }
            if (!text.isNullOrBlank()) {
                results[idx] = text
                succeededChunks.incrementAndGet()
                val stitched = buildOrderedTranscript()
                val ticker = LiveWordTicker.extractTailWords(stitched, maxWords = 6)
                onLiveTextUpdate(stitched, ticker)
            } else {
                failedChunks.incrementAndGet()
            }
        }
        jobs.add(job)
    }
}
