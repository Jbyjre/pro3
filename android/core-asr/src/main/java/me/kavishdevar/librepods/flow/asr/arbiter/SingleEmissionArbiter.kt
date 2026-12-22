package me.kavishdevar.librepods.flow.asr.arbiter

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * A single finalized transcript candidate produced by either Cloud or Local ASR during a session.
 */
data class TranscriptCandidate(
    val sessionId: Long,
    val engine: EngineTag,
    val isCloud: Boolean,
    val text: String,
    val keyLabel: String? = null,
    val completedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Result of arbitration: strictly ONE winning transcript is ever emitted to paste/clipboard,
 * while a secondary candidate (if one arrives) is preserved ONLY as an inspectable alternate.
 */
data class ArbitrationDecision(
    val sessionId: Long,
    val winner: TranscriptCandidate,
    val alternate: TranscriptCandidate? = null,
    val downgradedFromRace: Boolean = false,
)

/**
 * Sanity and hallucination guard rejecting empty outputs, silence-hallucination artifacts, and
 * looping phrase repetitions before any engine is allowed to win the single-emission latch.
 */
object TranscriptSanityGuard {
    private val knownHallucinations = setOf(
        "thank you for watching",
        "thank you for watching.",
        "thanks for watching",
        "thanks for watching.",
        "subtitles by",
        "please subscribe",
        "...",
    )

    /** Services also write these for silence, but people really say them. They count when a voice was heard. */
    private val realReplies = setOf("thank you", "thank you.", "thanks", "thanks.", "you")

    fun isValid(text: String, audioDurationMs: Long, heardSpeech: Boolean = false): Boolean {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return false
        val normalized = cleaned.lowercase().replace(Regex("\\s+"), " ")
        if (audioDurationMs >= 1_500L && normalized in knownHallucinations) return false
        if (audioDurationMs >= 1_500L && !heardSpeech && normalized in realReplies) return false
        if (hasRepetitionLoop(normalized)) return false
        // Guard against extreme hallucinated output explosion on very short clips (<2 s producing >120 words).
        val wordCount = normalized.split(' ').count { it.isNotBlank() }
        if (audioDurationMs in 1L..2_000L && wordCount > 100) return false
        return true
    }

    /**
     * Flags live transcripts that are suspiciously short for a longer recording so Flow can
     * automatically run full-WAV batch recovery on the lossless disk file.
     */
    fun isSuspiciouslyTruncated(text: String, activeSpeechMs: Long): Boolean {
        if (activeSpeechMs < 7_000L) return false
        val wordCount = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        return wordCount < 4
    }

    /**
     * True when a stuck engine repeated itself for most of the text. A real "no no no no no" inside a
     * longer dictation is left alone: throwing the whole dictation away for it lost every other word.
     */
    internal fun hasRepetitionLoop(normalizedLower: String): Boolean {
        val tokens = normalizedLower
            .replace(Regex("[^a-z0-9' ]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (tokens.size < 6) return false

        fun isMostOfText(looped: Int) = looped * 2 >= tokens.size

        // Detect single word repeated 5+ times consecutively ("you you you you you").
        var run = 1
        for (i in 1 until tokens.size) {
            if (tokens[i] == tokens[i - 1]) {
                run++
                if (run >= 5 && isMostOfText(run)) return true
            } else {
                run = 1
            }
        }

        // Detect short 2-to-4 word phrase repeated 4+ times consecutively ("thank you thank you thank you thank you").
        for (phraseLen in 2..4) {
            if (tokens.size < phraseLen * 4) continue
            var i = 0
            while (i + phraseLen * 4 <= tokens.size) {
                val base = tokens.subList(i, i + phraseLen)
                var repeats = 1
                var j = i + phraseLen
                while (j + phraseLen <= tokens.size && tokens.subList(j, j + phraseLen) == base) {
                    repeats++
                    j += phraseLen
                }
                if (repeats >= 4 && isMostOfText(repeats * phraseLen)) return true
                i++
            }
        }
        return false
    }
}

/**
 * Decides whether the post-stop full-WAV verbatim accuracy pass should replace the live transcript.
 */
object FinalAccuracySelector {
    const val MIN_AUDIO_MS = 1_500L
    const val MIN_WORD_RATIO = 0.60
    private const val NEARLY_ALL_WORDS = 0.90

    fun countWords(text: String): Int =
        text.trim().split(Regex("\\s+")).count { it.isNotBlank() }

    fun shouldPrefer(
        candidateText: String,
        liveText: String,
        elapsedMs: Long,
        heardSpeech: Boolean = false,
    ): Boolean {
        val candidate = candidateText.trim()
        if (!TranscriptSanityGuard.isValid(candidate, elapsedMs, heardSpeech)) return false
        val liveWords = countWords(liveText)
        if (liveWords == 0) return true
        val candidateWords = countWords(candidate)
        if (candidateWords < liveWords * MIN_WORD_RATIO) return false
        return candidateWords >= liveWords * NEARLY_ALL_WORDS || !stopsEarly(candidate, liveText)
    }

    /** True when the live text carries on after [candidate] ends, so the candidate lost the last part. */
    internal fun stopsEarly(candidate: String, liveText: String): Boolean {
        val live = words(liveText)
        val other = words(candidate)
        if (live.size < 12) return false
        val lastSaid = live.takeLast(8).filter { it.length > 3 }.toSet()
        if (lastSaid.size < 3) return false
        val ending = other.takeLast(24).toSet()
        return lastSaid.count { it in ending } * 3 < lastSaid.size
    }

    private fun words(text: String): List<String> =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotBlank() }
}

/**
 * Checks device thermal and RAM pressure on 8 GB Galaxy S26 FE class hardware so
 * [RacingStrategy.ADAPTIVE_HYBRID] can auto-downgrade parallel racing before Android LMK evicts Claude.
 */
interface DevicePressureProbe {
    fun isUnderPressure(): Boolean
}

class AndroidDevicePressureProbe(private val context: Context) : DevicePressureProbe {
    override fun isUnderPressure(): Boolean {
        val thermalHot = runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            (pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) >= PowerManager.THERMAL_STATUS_MODERATE
        }.getOrDefault(false)
        if (thermalHot) return true

        val lowRam = runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching false
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.lowMemory || info.availMem < MIN_COMFORTABLE_FREE_RAM_BYTES
        }.getOrDefault(false)
        return lowRam
    }

    private companion object {
        // Reserve ~950 MB headroom on 8 GB S26 FE before spinning up dual cloud+local racing.
        const val MIN_COMFORTABLE_FREE_RAM_BYTES = 950L * 1024L * 1024L
    }
}

/**
 * Hard-invariant Single-Emission Arbiter for Flow dictation sessions.
 *
 * Every session receives a monotonic [sessionId] and an atomic `emitted` latch.
 * At most ONE candidate can transition `emitted` from `false` -> `true` and invoke [onPrimaryEmit].
 * Any secondary candidate that arrives later is routed strictly to [onAlternateCaptured] for the
 * Recovery Drawer and can NEVER trigger a second paste or clipboard overwrite.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SingleEmissionArbiter(
    val sessionId: Long = nextSessionId(),
    private val strategy: RacingStrategy = RacingStrategy.GRACE_WINDOW,
    private val graceWindowMs: Long = 450L,
    private val audioDurationMsProvider: () -> Long = { 3_000L },
    private val heardSpeechProvider: () -> Boolean = { false },
    private val onPrimaryEmit: (TranscriptCandidate) -> Unit = {},
    private val onAlternateCaptured: (TranscriptCandidate) -> Unit = {},
) {
    private val emitted = AtomicBoolean(false)
    private val lock = Any()
    private val cloudDeferred = CompletableDeferred<TranscriptCandidate?>()
    private val localDeferred = CompletableDeferred<TranscriptCandidate?>()
    private val primaryDeferred = CompletableDeferred<TranscriptCandidate>()
    private val allFailedDeferred = CompletableDeferred<Unit>()

    @Volatile var primaryWinner: TranscriptCandidate? = null
        private set

    @Volatile var secondaryAlternate: TranscriptCandidate? = null
        private set

    val hasEmitted: Boolean get() = emitted.get()

    /** Submit a candidate from Cloud or Local. Returns true ONLY for the single winning emission. */
    fun submit(candidate: TranscriptCandidate): Boolean {
        if (candidate.sessionId != sessionId) return false
        val valid = TranscriptSanityGuard.isValid(candidate.text, audioDurationMsProvider(), heardSpeechProvider())
        val resolved = if (valid) candidate else null

        if (candidate.isCloud) {
            if (!cloudDeferred.isCompleted) cloudDeferred.complete(resolved)
        } else {
            if (!localDeferred.isCompleted) localDeferred.complete(resolved)
        }
        checkAllFailed()

        if (resolved == null) return false

        // Under FASTEST_VALID, first valid candidate wins immediately.
        if (strategy == RacingStrategy.FASTEST_VALID) {
            return tryEmitPrimary(resolved)
        }

        // Under GRACE_WINDOW / ADAPTIVE_HYBRID, Cloud wins immediately; Local awaits the grace window via resolveRace().
        if (resolved.isCloud) {
            return tryEmitPrimary(resolved)
        }

        // If Cloud already failed/completed invalid, Local can emit immediately.
        if (cloudDeferred.isCompleted && runCatching { cloudDeferred.getCompleted() }.getOrNull() == null) {
            return tryEmitPrimary(resolved)
        }

        // If primary was already emitted (e.g. Cloud already won), capture Local silently as alternate.
        if (emitted.get()) {
            captureAlternate(resolved)
        }
        return false
    }

    /** Mark one side as finished with no valid candidate so the other side need not wait out the grace window. */
    fun markFailed(isCloud: Boolean) {
        if (isCloud) {
            if (!cloudDeferred.isCompleted) cloudDeferred.complete(null)
            val local = if (localDeferred.isCompleted) runCatching { localDeferred.getCompleted() }.getOrNull() else null
            if (local != null) tryEmitPrimary(local)
        } else {
            if (!localDeferred.isCompleted) localDeferred.complete(null)
            val cloud = if (cloudDeferred.isCompleted) runCatching { cloudDeferred.getCompleted() }.getOrNull() else null
            if (cloud != null) tryEmitPrimary(cloud)
        }
        checkAllFailed()
    }

    private fun checkAllFailed() {
        if (cloudDeferred.isCompleted && localDeferred.isCompleted &&
            runCatching { cloudDeferred.getCompleted() }.getOrNull() == null &&
            runCatching { localDeferred.getCompleted() }.getOrNull() == null
        ) {
            allFailedDeferred.complete(Unit)
        }
    }

    /**
     * Resolves a dual-engine race after recording stops, enforcing [graceWindowMs] for Cloud SMART finalization
     * when Local finishes first, and strictly guaranteeing at most ONE primary emission.
     */
    suspend fun resolveRace(totalTimeoutMs: Long = 5_000L): ArbitrationDecision? {
        primaryWinner?.let { winner ->
            return ArbitrationDecision(sessionId = sessionId, winner = winner, alternate = secondaryAlternate)
        }

        when (strategy) {
            RacingStrategy.FASTEST_VALID -> {
                val winner = withTimeoutOrNull(totalTimeoutMs) {
                    kotlinx.coroutines.selects.select<TranscriptCandidate?> {
                        primaryDeferred.onAwait { it }
                        allFailedDeferred.onAwait { null }
                    }
                }
                if (winner != null) tryEmitPrimary(winner)
            }

            RacingStrategy.GRACE_WINDOW, RacingStrategy.ADAPTIVE_HYBRID -> {
                val raceOutcome = withTimeoutOrNull(totalTimeoutMs) {
                    kotlinx.coroutines.selects.select<TranscriptCandidate?> {
                        primaryDeferred.onAwait { it }
                        localDeferred.onAwait { it }
                        allFailedDeferred.onAwait { null }
                    }
                }
                if (primaryWinner == null) {
                    if (raceOutcome != null && !raceOutcome.isCloud) {
                        // Local finished first: wait grace window for Cloud's higher-precision output.
                        val cloudInGrace = withTimeoutOrNull(graceWindowMs) { cloudDeferred.await() }
                        if (cloudInGrace != null) {
                            tryEmitPrimary(cloudInGrace)
                            captureAlternate(raceOutcome)
                        } else {
                            tryEmitPrimary(raceOutcome)
                        }
                    } else if (raceOutcome != null) {
                        tryEmitPrimary(raceOutcome)
                    } else if (!cloudDeferred.isCompleted) {
                        val cloud = withTimeoutOrNull(totalTimeoutMs) { cloudDeferred.await() }
                        if (cloud != null) tryEmitPrimary(cloud)
                    }
                }
            }
        }

        val winner = primaryWinner ?: return null
        return ArbitrationDecision(
            sessionId = sessionId,
            winner = winner,
            alternate = secondaryAlternate,
        )
    }

    private fun tryEmitPrimary(candidate: TranscriptCandidate): Boolean {
        if (emitted.compareAndSet(false, true)) {
            primaryWinner = candidate
            primaryDeferred.complete(candidate)
            onPrimaryEmit(candidate)
            return true
        }
        captureAlternate(candidate)
        return false
    }

    private fun captureAlternate(candidate: TranscriptCandidate) {
        val shouldNotify = synchronized(lock) {
            if (primaryWinner?.engine == candidate.engine) return@synchronized false
            if (secondaryAlternate != null) return@synchronized false
            secondaryAlternate = candidate
            true
        }
        if (shouldNotify) {
            onAlternateCaptured(candidate)
        }
    }

    companion object {
        private val monotonicSessionId = AtomicLong(0L)
        fun nextSessionId(): Long = monotonicSessionId.incrementAndGet()
    }
}
