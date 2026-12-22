package me.kavishdevar.librepods.flow.dictation.controller

import java.io.File
import java.util.Collections
import kotlinx.coroutines.Job
import me.kavishdevar.librepods.flow.asr.arbiter.SingleEmissionArbiter
import me.kavishdevar.librepods.flow.asr.audio.AudioCaptureSource
import me.kavishdevar.librepods.flow.asr.audio.PcmFanOutBus
import me.kavishdevar.librepods.flow.asr.engine.ChunkedTranscriptionPipeline
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveTranscribeClient
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.SpeechProviderChoice
import me.kavishdevar.librepods.flow.asr.storage.AppendOnlyWavWriter
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry

/**
 * Everything that belongs to one recording. Finishing a recording only touches its own parts, so a
 * new dictation started while the last one is still being written cannot disturb it (they used to
 * share these, and the second recording could cut off or freeze the first).
 */
internal class RecordingRun(
    val session: DictationSession,
    val audioFile: File,
    val bus: PcmFanOutBus,
    val wavWriter: AppendOnlyWavWriter,
    val arbiter: SingleEmissionArbiter,
    val startedAtMs: Long,
    @Volatile var capture: AudioCaptureSource,
) {
    @Volatile var provider: SpeechProviderChoice = SpeechProviderChoice.AUTO
    @Volatile var cloudKey: ApiKeyEntry? = null
    @Volatile var geminiLive: GeminiLiveTranscribeClient? = null
    @Volatile var chunkedCloud: ChunkedTranscriptionPipeline? = null
    @Volatile var chunkedCloudEngine: EngineTag? = null
    @Volatile var chunkedLocal: ChunkedTranscriptionPipeline? = null
    @Volatile var usedChunkedStream = false

    /** The newest words shown while recording, from whichever engine streams them. */
    @Volatile var livePreview = ""
    val localChunks: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())

    var timerJob: Job? = null
    var waveformJob: Job? = null
    var micWatchdogJob: Job? = null
    var diskJob: Job? = null
    var cloudJob: Job? = null
    @Volatile var cloudUpdatesJob: Job? = null
    var localJob: Job? = null
}
