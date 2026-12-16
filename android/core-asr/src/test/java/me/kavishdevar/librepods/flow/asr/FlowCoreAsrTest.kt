package me.kavishdevar.librepods.flow.asr

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.kavishdevar.librepods.flow.asr.arbiter.SingleEmissionArbiter
import me.kavishdevar.librepods.flow.asr.arbiter.TranscriptCandidate
import me.kavishdevar.librepods.flow.asr.arbiter.TranscriptSanityGuard
import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.audio.PcmFanOutBus
import me.kavishdevar.librepods.flow.asr.audio.PcmResampler
import me.kavishdevar.librepods.flow.asr.audio.WhisperNormalizer
import me.kavishdevar.librepods.flow.asr.engine.GeminiBatchTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveConfig
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GroqAndOpenAiClient
import me.kavishdevar.librepods.flow.asr.local.EnergyVadChunker
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.KeyPolicy
import me.kavishdevar.librepods.flow.asr.model.PersonaResolver
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocket
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocketFactory
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocketListener
import me.kavishdevar.librepods.flow.asr.storage.AppendOnlyWavWriter
import me.kavishdevar.librepods.flow.asr.storage.WavHeaderRepair
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.vault.VaultCipher
import me.kavishdevar.librepods.flow.asr.vault.VaultStorage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FlowCoreAsrTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---- 1. Single-Emission Arbiter invariants ----

    @Test
    fun singleEmissionArbiterEmitsStrictlyOnceInGraceWindowRace() = runBlocking {
        val emitCount = AtomicInteger(0)
        val alternates = CopyOnWriteArrayList<TranscriptCandidate>()
        val arbiter = SingleEmissionArbiter(
            sessionId = 42L,
            strategy = RacingStrategy.GRACE_WINDOW,
            graceWindowMs = 350L,
            onPrimaryEmit = { emitCount.incrementAndGet() },
            onAlternateCaptured = { alternates.add(it) },
        )

        // Local finishes first; Cloud SMART finishes 80 ms later inside the 350 ms grace window.
        val localWonImmediately = arbiter.submit(
            TranscriptCandidate(42L, EngineTag.LOCAL_COHERE_NANO, isCloud = false, text = "local draft")
        )
        assertFalse("Local should wait for Cloud grace window", localWonImmediately)

        val resolver = async { arbiter.resolveRace(totalTimeoutMs = 1_000L) }
        delay(80L)
        val cloudWon = arbiter.submit(
            TranscriptCandidate(42L, EngineTag.GEMINI_LIVE_1, isCloud = true, text = "Polished cloud transcript.")
        )
        assertTrue(cloudWon)

        val decision = resolver.await()
        assertNotNull(decision)
        assertEquals(1, emitCount.get())
        assertEquals(EngineTag.GEMINI_LIVE_1, decision!!.winner.engine)
        assertEquals("Polished cloud transcript.", decision.winner.text)
        assertEquals(EngineTag.LOCAL_COHERE_NANO, decision.alternate?.engine)
        assertEquals("local draft", decision.alternate?.text)
    }

    @Test
    fun singleEmissionArbiterEmitsLocalWhenCloudMissesGraceWindowAndNeverDoubleEmits() = runBlocking {
        val emitCount = AtomicInteger(0)
        val alternates = CopyOnWriteArrayList<TranscriptCandidate>()
        val arbiter = SingleEmissionArbiter(
            sessionId = 77L,
            strategy = RacingStrategy.GRACE_WINDOW,
            graceWindowMs = 120L,
            onPrimaryEmit = { emitCount.incrementAndGet() },
            onAlternateCaptured = { alternates.add(it) },
        )

        arbiter.submit(
            TranscriptCandidate(77L, EngineTag.LOCAL_PARAKEET_TDT, isCloud = false, text = "Fast local output.")
        )
        val decision = arbiter.resolveRace(totalTimeoutMs = 1_000L)
        assertNotNull(decision)
        assertEquals(1, emitCount.get())
        assertEquals(EngineTag.LOCAL_PARAKEET_TDT, decision!!.winner.engine)

        // Late cloud candidate must NEVER trigger a second primary emission — only silent alternate!
        val secondEmit = arbiter.submit(
            TranscriptCandidate(77L, EngineTag.GEMINI_LIVE_1, isCloud = true, text = "Late cloud output.")
        )
        assertFalse(secondEmit)
        assertEquals(1, emitCount.get())
        assertEquals(1, alternates.size)
        assertEquals("Late cloud output.", alternates.first().text)
    }

    @Test
    fun sanityGuardRejectsHallucinationsAndRepetitionLoops() {
        assertFalse(TranscriptSanityGuard.isValid("", 4_000L))
        assertFalse(TranscriptSanityGuard.isValid("Thank you for watching.", 5_000L))
        assertFalse(TranscriptSanityGuard.isValid("you you you you you you", 3_000L))
        assertFalse(TranscriptSanityGuard.isValid("thank you thank you thank you thank you", 4_000L))
        assertTrue(TranscriptSanityGuard.isValid("Refactor the Gradle build to isolate core-asr.", 3_500L))
    }

    // ---- 2. Gemini Live 1 protocol & setupComplete barrier ----

    @Test
    fun geminiLiveEnforcesSetupCompleteBarrierAndSmartCumulativeReplacement() = runBlocking {
        val sentFrames = CopyOnWriteArrayList<String>()
        var capturedListener: FlowWebSocketListener? = null
        var capturedHeaders: Map<String, String> = emptyMap()

        val fakeWs = object : FlowWebSocket {
            override fun sendText(text: String): Boolean {
                sentFrames.add(text)
                return true
            }
            override fun close(code: Int, reason: String) = Unit
        }
        val factory = object : FlowWebSocketFactory {
            override fun connect(url: String, headers: Map<String, String>, listener: FlowWebSocketListener): FlowWebSocket {
                capturedHeaders = headers
                capturedListener = listener
                listener.onOpen(fakeWs)
                return fakeWs
            }
        }

        val client = GeminiLiveTranscribeClient(
            config = GeminiLiveConfig(
                apiKey = "test-secret-key",
                smartMode = true,
                customVocabulary = listOf("LibrePods", "Antigravity"),
                allowSessionResumption = false, // ZDR enabled!
            ),
            wsFactory = factory,
        )

        client.start()
        assertEquals("test-secret-key", capturedHeaders["x-goog-api-key"])
        assertEquals("Only setup frame should be sent before setupComplete", 1, sentFrames.size)

        val setup = JSONObject(sentFrames[0]).getJSONObject("setup")
        assertEquals("models/gemini-transcribe-live-1", setup.getString("model"))
        assertFalse("ZDR sessions must omit sessionResumption", setup.has("sessionResumption"))
        assertEquals(
            "START_SENSITIVITY_HIGH",
            setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getString("startOfSpeechSensitivity")
        )

        // Queue 2 PCM chunks BEFORE setupComplete — neither may hit the wire yet!
        client.sendPcmChunk(ByteArray(AudioFormatSpec.CHUNK_BYTES) { 1 })
        client.sendPcmChunk(ByteArray(AudioFormatSpec.CHUNK_BYTES) { 2 })
        assertEquals("No PCM may be transmitted prior to setupComplete", 1, sentFrames.size)

        // Now deliver setupComplete — both queued PCM frames must flush immediately in order.
        val listener = capturedListener!!
        listener.onText(fakeWs, """{"setupComplete":{}}""")
        assertEquals(3, sentFrames.size)
        assertTrue(JSONObject(sentFrames[1]).has("realtimeInput"))

        // Verify SMART mode replaces cumulative text instead of duplicating turns.
        listener.onText(fakeWs, """{"serverContent":{"interimInputTranscription":{"text":"build a"}}}""")
        assertEquals("build a", client.updates.value.interimText)
        listener.onText(fakeWs, """{"serverContent":{"inputTranscription":{"text":"Build a Flow tab."}}}""")
        assertEquals("Build a Flow tab.", client.updates.value.finalizedText)
        listener.onText(fakeWs, """{"serverContent":{"inputTranscription":{"text":"Build a Flow tab for voice dictation."}}}""")
        assertEquals("Build a Flow tab for voice dictation.", client.updates.value.finalizedText)

        val finalJob = async { client.finishAndAwaitFinal(finalizeTimeoutMs = 400L) }
        delay(40L)
        listener.onText(fakeWs, """{"serverContent":{"inputTranscription":{"text":"Build a Flow tab for voice dictation."}}}""")
        val finalText = finalJob.await()
        assertEquals("Build a Flow tab for voice dictation.", finalText)
        assertTrue(sentFrames.any { it.contains("audioStreamEnd") })
    }

    @Test
    fun batchParsersExtractGeminiAndGroqPayloadsCleanly() {
        assertEquals(
            "Hello from Gemini Transcribe 1",
            GeminiBatchTranscribeClient.parseInteractionText("""{"output_text":"Hello from Gemini Transcribe 1"}"""),
        )
        assertEquals(
            "Polished by Qwen 3.8",
            GroqAndOpenAiClient.parseOpenAiChoiceText("""{"choices":[{"message":{"content":"Polished by Qwen 3.8"}}]}"""),
        )
    }

    // ---- 3. Multi-Key Vendor Vault & all 4 key strategies ----

    @Test
    fun keyVaultEncryptsAndSupportsAllFourKeyPolicies() {
        var now = 1_000_000L
        val memStorage = InMemoryVaultStorage()
        val xorCipher = TestXorCipher()
        val vault = FlowKeyVault(cipher = xorCipher, storage = memStorage, clock = { now })

        val g1 = vault.upsertKey(ApiKeyEntry(vendor = ApiVendor.GOOGLE_AI_STUDIO, label = "Personal Free", secret = "AIzaPrimary123456"), makeActive = true)
        val g2 = vault.upsertKey(ApiKeyEntry(vendor = ApiVendor.GOOGLE_AI_STUDIO, label = "AI Pro Paid ZDR", secret = "AIzaBackup987654", paidTier = true, zdrEnabled = true))
        val groq = vault.upsertKey(ApiKeyEntry(vendor = ApiVendor.GROQ, label = "Groq Polish", secret = "gsk_1234567890"))

        // Plaintext secret must never appear raw in persisted storage bytes.
        val rawPersisted = memStorage.bytes!!.toString(Charsets.UTF_8)
        assertFalse(rawPersisted.contains("AIzaPrimary123456"))
        assertEquals("AIza••••3456", g1.maskedSecret())

        // 1. MANUAL_ACTIVE
        vault.setPolicy(KeyPolicy.MANUAL_ACTIVE)
        assertEquals(g1.id, vault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id)

        // 2. PER_CAPABILITY
        vault.setPolicy(KeyPolicy.PER_CAPABILITY)
        vault.bindCapability(KeyCapability.LIVE_STREAMING, g1.id)
        vault.bindCapability(KeyCapability.BATCH_RECOVERY, g2.id)
        vault.bindCapability(KeyCapability.AI_POLISH, groq.id)
        assertEquals(g1.id, vault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id)
        assertEquals(g2.id, vault.resolveKey(KeyCapability.BATCH_RECOVERY, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id)
        assertEquals(groq.id, vault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.GROQ)?.entry?.id)

        // 3. EXPLICIT_FAILOVER with HTTP 429 cooldown
        vault.setPolicy(KeyPolicy.EXPLICIT_FAILOVER)
        vault.recordFailure(g1.id, httpStatus = 429, reason = "Rate limited", retryAfterMs = 60_000L)
        val failover = vault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)
        assertNotNull(failover)
        assertTrue(failover!!.usedFailover)
        assertEquals(g2.id, failover.entry.id)

        // After cooldown expires, primary returns automatically.
        now += 65_000L
        val restored = vault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)
        assertEquals(g1.id, restored?.entry?.id)
        assertFalse(restored!!.usedFailover)

        // 4. ROUND_ROBIN_POOL
        vault.setPolicy(KeyPolicy.ROUND_ROBIN_POOL)
        val first = vault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id
        val second = vault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id
        assertTrue(first != second)

        // Reload from encrypted storage verifies full durability.
        val reloaded = FlowKeyVault(cipher = xorCipher, storage = memStorage, clock = { now })
        assertEquals(3, reloaded.current.keys.size)
        assertTrue(reloaded.current.keys.first { it.id == g2.id }.zdrEnabled)
    }

    // ---- 4. Audio capture tee, whisper boost, resampling, VAD chunker, and zero-loss WAV repair ----

    @Test
    fun whisperNormalizerResamplerFanOutAndWavRepairWorkAccurately() {
        // Generate quiet 440 Hz whisper (~-38 dBFS) at 16 kHz.
        val whisperPcm = generateTonePcm(sampleRate = 16_000, frames = 1_600, amplitude = 360)
        val normalizer = WhisperNormalizer(enabled = true)
        val boosted = normalizer.process(whisperPcm)
        val origPeak = peakSample(whisperPcm)
        val boostedPeak = peakSample(boosted)
        assertTrue("Whisper should be gently amplified ($origPeak -> $boostedPeak)", boostedPeak > origPeak)

        // Resample 48 kHz mono AirPods frame -> exact 16 kHz mono (1/3 frame count).
        val airpods48k = generateTonePcm(sampleRate = 48_000, frames = 4_800, amplitude = 2_000)
        val downsampled = PcmResampler.to16kMono(airpods48k, 48_000, 1)
        assertEquals(1_600 * 2, downsampled.size)

        // Single-capture PCM fan-out delivers identical frame to multiple concurrent subscribers.
        val bus = PcmFanOutBus(whisperBoostEnabled = false)
        val subA = bus.subscribe()
        val subB = bus.subscribe()
        bus.publish(whisperPcm)
        assertEquals(1L, subA.tryReceive().getOrNull()?.sequence)
        assertEquals(1L, subB.tryReceive().getOrNull()?.sequence)
        bus.closeAll()

        // Zero-loss WAV header repair recovers unclosed crash-interrupted audio.
        val wavFile = tempFolder.newFile("crashed_ramble.wav")
        val writer = AppendOnlyWavWriter(wavFile, checkpointIntervalBytes = Long.MAX_VALUE)
        writer.append(whisperPcm)
        writer.append(whisperPcm)
        // Simulate hard process kill without closing writer (header still declares 0 bytes!).
        RandomAccessFile(wavFile, "r").use { raf ->
            raf.seek(40)
            val b = ByteArray(4)
            raf.readFully(b)
            assertEquals(0, ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int)
        }
        val inspected = WavHeaderRepair.repairAndInspect(wavFile, barCount = 12)
        assertTrue(inspected.valid)
        assertTrue(inspected.repaired)
        assertEquals((whisperPcm.size * 2).toLong(), inspected.dataBytes)
        assertEquals(200L, inspected.durationMs)
        assertEquals(12, inspected.peaks.size)
        writer.close()
    }

    @Test
    fun energyVadChunkerEnforces32SecondHardCeilingForCohereNano() {
        val chunker = EnergyVadChunker(maxChunkMs = 3_000, minChunkMs = 500, pauseCommitMs = 600)
        val speech100ms = generateTonePcm(sampleRate = 16_000, frames = 1_600, amplitude = 6_000)
        var emitted: ByteArray? = null
        for (i in 1..30) {
            emitted = chunker.feed(speech100ms)
            if (emitted != null) break
        }
        assertNotNull("Continuous speech without pause must emit at hard ceiling", emitted)
        assertEquals(30 * AudioFormatSpec.CHUNK_BYTES, emitted!!.size)
    }

    @Test
    fun personaResolverMapsAppsAccurately() {
        assertEquals(DictationPersona.CLAUDE_PROMPT, PersonaResolver.resolve("com.anthropic.claude", DictationPersona.AUTO))
        assertEquals(DictationPersona.CASUAL_CHAT, PersonaResolver.resolve("com.whatsapp", DictationPersona.AUTO))
        assertEquals(DictationPersona.EMAIL, PersonaResolver.resolve("com.google.android.gm", DictationPersona.AUTO))
        assertEquals(DictationPersona.STRUCTURED_NOTES, PersonaResolver.resolve("md.obsidian", DictationPersona.AUTO))
        assertEquals(
            DictationPersona.VERBATIM,
            PersonaResolver.resolve("com.anthropic.claude", DictationPersona.AUTO, mapOf("com.anthropic.claude" to DictationPersona.VERBATIM)),
        )
    }

    private fun generateTonePcm(sampleRate: Int, frames: Int, amplitude: Int): ByteArray {
        val out = ByteArray(frames * 2)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val v = (sin(2.0 * Math.PI * 440.0 * i / sampleRate) * amplitude).toInt().toShort()
            bb.putShort(v)
        }
        return out
    }

    private fun peakSample(pcm: ByteArray): Int {
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        var maxV = 0
        for (i in 0 until pcm.size / 2) {
            val v = kotlin.math.abs(bb.short.toInt())
            if (v > maxV) maxV = v
        }
        return maxV
    }

    private class InMemoryVaultStorage : VaultStorage {
        var bytes: ByteArray? = null
        override fun read(): ByteArray? = bytes?.copyOf()
        override fun write(bytes: ByteArray) { this.bytes = bytes.copyOf() }
        override fun clear() { bytes = null }
    }

    private class TestXorCipher : VaultCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x5A).toByte() }
        override fun decrypt(ciphertext: ByteArray): ByteArray = ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x5A).toByte() }
    }
}
