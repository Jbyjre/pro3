package me.kavishdevar.librepods.flow.asr

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.kavishdevar.librepods.flow.asr.arbiter.FinalAccuracySelector
import me.kavishdevar.librepods.flow.asr.arbiter.SingleEmissionArbiter
import me.kavishdevar.librepods.flow.asr.arbiter.TranscriptCandidate
import me.kavishdevar.librepods.flow.asr.arbiter.TranscriptSanityGuard
import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.audio.PcmFanOutBus
import me.kavishdevar.librepods.flow.asr.audio.PcmResampler
import me.kavishdevar.librepods.flow.asr.audio.WhisperNormalizer
import me.kavishdevar.librepods.flow.asr.controller.VolumeShortcutDetector
import me.kavishdevar.librepods.flow.asr.engine.ChunkedTranscriptionPipeline
import me.kavishdevar.librepods.flow.asr.engine.CohereChatPolishClient
import me.kavishdevar.librepods.flow.asr.engine.CohereTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.CursorTextSplicer
import me.kavishdevar.librepods.flow.asr.engine.GeminiBatchTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveConfig
import me.kavishdevar.librepods.flow.asr.engine.GeminiLiveTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.LiveWordTicker
import me.kavishdevar.librepods.flow.asr.engine.LocalTranscriptCleaner
import me.kavishdevar.librepods.flow.asr.engine.OpenRouterTranscribeClient
import me.kavishdevar.librepods.flow.asr.engine.OverlapTranscriptStitcher
import me.kavishdevar.librepods.flow.asr.engine.PolishAndOpenAiClient
import me.kavishdevar.librepods.flow.asr.engine.PolishFidelityGuard
import me.kavishdevar.librepods.flow.asr.engine.PunctuationGuard
import me.kavishdevar.librepods.flow.asr.engine.RollingChunkSlicer
import me.kavishdevar.librepods.flow.asr.local.BsgzUnpacker
import me.kavishdevar.librepods.flow.asr.local.CohereMelFrontend
import me.kavishdevar.librepods.flow.asr.local.EnergyVadChunker
import me.kavishdevar.librepods.flow.asr.local.SentencePieceBpeDecoder
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.CohereSpeechModel
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.KeyPolicy
import me.kavishdevar.librepods.flow.asr.model.PersonaResolver
import me.kavishdevar.librepods.flow.asr.model.RacingStrategy
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.asr.model.VocabularyPacks
import me.kavishdevar.librepods.flow.asr.model.VolumeShortcutMode
import me.kavishdevar.librepods.flow.asr.model.WritingStyle
import me.kavishdevar.librepods.flow.asr.model.PolishBrainChoice
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocket
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocketFactory
import me.kavishdevar.librepods.flow.asr.network.FlowWebSocketListener
import me.kavishdevar.librepods.flow.asr.storage.AppendOnlyWavWriter
import me.kavishdevar.librepods.flow.asr.storage.FlowInsightsCalculator
import me.kavishdevar.librepods.flow.asr.storage.WavHeaderRepair
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.vault.VaultCipher
import me.kavishdevar.librepods.flow.asr.vault.VaultStorage
import android.view.KeyEvent
import java.time.Instant
import java.time.ZoneOffset
import org.json.JSONObject
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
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
        val txCfg = setup.getJSONObject("inputAudioTranscription")
        assertEquals("VERBATIM", txCfg.getString("mode"))
        assertEquals("en-US", txCfg.getJSONArray("languageCodes").getString(0))
        assertFalse("ZDR sessions must omit sessionResumption", setup.has("sessionResumption"))
        assertEquals(
            "START_SENSITIVITY_HIGH",
            setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getString("startOfSpeechSensitivity")
        )
        assertEquals(
            "END_SENSITIVITY_LOW",
            setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getString("endOfSpeechSensitivity")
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

        // Verify VERBATIM mode replaces interim previews in place and appends finalized segments.
        listener.onText(fakeWs, """{"serverContent":{"interimInputTranscription":{"text":"build a"}}}""")
        assertEquals("build a", client.updates.value.interimText)
        listener.onText(fakeWs, """{"serverContent":{"interimInputTranscription":{"text":"build a Flow"}}}""")
        assertEquals("build a Flow", client.updates.value.interimText)
        listener.onText(fakeWs, """{"serverContent":{"inputTranscription":{"text":"Build a Flow tab"}}}""")
        assertEquals("Build a Flow tab", client.updates.value.finalizedText)
        assertEquals("", client.updates.value.interimText)
        listener.onText(fakeWs, """{"serverContent":{"inputTranscription":{"text":"for voice dictation."}}}""")
        assertEquals("Build a Flow tab for voice dictation.", client.updates.value.finalizedText)

        val finalJob = async { client.finishAndAwaitFinal(finalizeTimeoutMs = 400L) }
        delay(40L)
        listener.onText(fakeWs, """{"serverContent":{"inputTranscription":{"text":"Thank you."}}}""")
        val finalText = finalJob.await()
        assertEquals("Build a Flow tab for voice dictation. Thank you.", finalText)
        assertTrue(sentFrames.any { it.contains("audioStreamEnd") })
    }

    @Test
    fun batchParsersExtractGeminiAndChatPayloadsCleanly() {
        assertEquals(
            "Hello from Gemini Transcribe 1",
            GeminiBatchTranscribeClient.parseInteractionText("""{"output_text":"Hello from Gemini Transcribe 1"}"""),
        )
        assertEquals(
            "Polished by Qwen 3.8",
            PolishAndOpenAiClient.parseOpenAiChoiceText("""{"choices":[{"message":{"content":"Polished by Qwen 3.8"}}]}"""),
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
        val chat = vault.upsertKey(ApiKeyEntry(vendor = ApiVendor.OPENAI_COMPATIBLE, label = "Chat Polish", secret = "sk-1234567890"))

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
        vault.bindCapability(KeyCapability.AI_POLISH, chat.id)
        assertEquals(g1.id, vault.resolveKey(KeyCapability.LIVE_STREAMING, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id)
        assertEquals(g2.id, vault.resolveKey(KeyCapability.BATCH_RECOVERY, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id)
        assertEquals(chat.id, vault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.OPENAI_COMPATIBLE)?.entry?.id)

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
        assertEquals(DictationPersona.CLAUDE_PROMPT, PersonaResolver.resolve("com.whatsapp", DictationPersona.AUTO))
        assertEquals(DictationPersona.CLAUDE_PROMPT, PersonaResolver.resolve("com.google.android.gm", DictationPersona.AUTO))
        assertEquals(DictationPersona.CLAUDE_PROMPT, PersonaResolver.resolve("md.obsidian", DictationPersona.AUTO))
        assertEquals(
            DictationPersona.VERBATIM,
            PersonaResolver.resolve("com.anthropic.claude", DictationPersona.AUTO, mapOf("com.anthropic.claude" to DictationPersona.VERBATIM)),
        )
        assertEquals(
            DictationPersona.EMAIL,
            PersonaResolver.resolve("com.google.android.gm", DictationPersona.AUTO, mapOf("com.google.android.gm" to DictationPersona.EMAIL)),
        )
    }

    // ---- 5. Flow v2: Cohere, OpenRouter, Gemini 3.5 / Gemma 4 polish ----

    @Test
    fun cohereAndOpenRouterAndGeminiPolishBuildersAndParsersWork() {
        val fakeWav = ByteArray(100) { (it % 7).toByte() }
        val multipart = CohereTranscribeClient.buildMultipartPayload(
            boundary = "test-boundary",
            wavBytes = fakeWav,
            modelId = CohereSpeechModel.POWER_2B.modelId,
            language = "en",
            cleanMode = true,
        ).toString(Charsets.UTF_8)
        assertTrue(multipart.contains("name=\"model\"\r\n\r\ncohere-transcribe-2.0"))
        assertTrue(multipart.contains("name=\"language\"\r\n\r\nen"))
        assertTrue(multipart.contains("name=\"transcript_mode\"\r\n\r\nclean"))
        assertTrue(multipart.contains("filename=\"audio.wav\""))
        assertEquals("Clean Cohere text", CohereTranscribeClient.parseTranscriptionText("""{"text":"Clean Cohere text"}"""))

        val orJson = JSONObject(OpenRouterTranscribeClient.buildRequestJson(fakeWav, CohereSpeechModel.LIGHT_NANO.openRouterId))
        assertEquals("cohere/transcribe-2-nano", orJson.getString("model"))
        assertEquals("wav", orJson.getJSONObject("input_audio").getString("format"))
        assertTrue(orJson.getJSONObject("input_audio").getString("data").isNotBlank())

        val chatReq = JSONObject(CohereChatPolishClient.buildChatRequestJson("Be crisp.", "um hello world", "command-r7b-12-2024"))
        assertEquals("command-r7b-12-2024", chatReq.getString("model"))
        assertEquals(
            "Hello world.",
            CohereChatPolishClient.parseChatResponseText("""{"message":{"content":[{"type":"text","text":"Hello world."}]}}"""),
        )
        assertEquals(
            "Fallback text.",
            CohereChatPolishClient.parseChatResponseText("""{"choices":[{"message":{"content":"Fallback text."}}]}"""),
        )

        val gem35 = JSONObject(PolishAndOpenAiClient.buildGeminiGenerateContentJson("um test", "Polish cleanly.", "gemini-3.5-flash-lite"))
        assertEquals("MINIMAL", gem35.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertTrue(gem35.has("systemInstruction"))
        assertEquals(
            "Test.",
            PolishAndOpenAiClient.parseGenerateContentText(
                """{"candidates":[{"content":{"parts":[{"thought":true,"text":"thinking"},{"text":"Test."}]}}]}"""
            ),
        )

        val gemma = JSONObject(PolishAndOpenAiClient.buildGeminiGenerateContentJson("um test", "Polish cleanly.", "gemma-4-26b-a4b-it"))
        assertFalse("Gemma must omit systemInstruction", gemma.has("systemInstruction"))
        assertFalse("Gemma must omit thinkingConfig", gemma.getJSONObject("generationConfig").has("thinkingConfig"))
        val gemmaUser = gemma.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(gemmaUser.contains("Polish cleanly."))
        assertTrue(gemmaUser.contains("um test"))
    }

    // ---- 6. Six-key Google AI Studio bulk import, failover, cooldown clear & round-robin ----

    @Test
    fun keyVaultBulkImportsSixGoogleKeysAndTraversesAllOnFailover() {
        var now = 5_000_000L
        val vault = FlowKeyVault(cipher = TestXorCipher(), storage = InMemoryVaultStorage(), clock = { now })
        val rawPaste = """
            AIzaKeyNumber0001
            AIzaKeyNumber0002, AIzaKeyNumber0003
            AIzaKeyNumber0002
            AIzaKeyNumber0004
            AIzaKeyNumber0005
            AIzaKeyNumber0006
        """.trimIndent()

        val added = vault.bulkImportKeys(ApiVendor.GOOGLE_AI_STUDIO, rawPaste)
        assertEquals(6, added.size)
        assertEquals(6, vault.current.keys.size)
        assertEquals(KeyPolicy.EXPLICIT_FAILOVER, vault.current.policy)
        assertEquals("Google AI Studio 1", vault.current.keys[0].label)
        assertEquals("Google AI Studio 6", vault.current.keys[5].label)

        // Fail keys 1..5 with HTTP 429 and confirm key 6 is selected.
        val seq = vault.resolveKeySequence(KeyCapability.AI_POLISH, ApiVendor.GOOGLE_AI_STUDIO)
        assertEquals(6, seq.size)
        for (i in 0 until 5) {
            vault.recordFailure(seq[i].entry.id, httpStatus = 429, reason = "RPM hit", retryAfterMs = 60_000L)
        }
        val survivor = vault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.GOOGLE_AI_STUDIO)
        assertNotNull(survivor)
        assertEquals(seq[5].entry.id, survivor!!.entry.id)
        assertTrue(survivor.usedFailover)

        vault.clearAllCooldowns()
        val afterClear = vault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.GOOGLE_AI_STUDIO)
        assertEquals(seq[0].entry.id, afterClear?.entry?.id)

        // Pool rotation visits every single one of the 6 keys across 6 consecutive calls.
        vault.setPolicy(KeyPolicy.ROUND_ROBIN_POOL)
        val visited = (1..6).mapNotNull {
            vault.resolveKey(KeyCapability.AI_POLISH, ApiVendor.GOOGLE_AI_STUDIO)?.entry?.id
        }.toSet()
        assertEquals(6, visited.size)
    }

    // ---- 7. Custom Vocabulary Pack migration ----

    @Test
    fun vocabularyMigrationExpandsLegacyTermsWhilePreservingCustomOnes() {
        val legacy = listOf("LibrePods", "Claude Code")
        val migrated = VocabularyPacks.migrateIfLegacy(legacy)
        assertTrue(migrated.contains("LibrePods"))
        assertTrue(migrated.size >= VocabularyPacks.DEFAULT_TERMS.size)

        val customized = listOf("LibrePods", "MyCustomProjectWord")
        assertEquals(customized, VocabularyPacks.migrateIfLegacy(customized))
    }

    // ---- 8. Whisperian BSGZ unpacker, Cohere Mel frontend & SentencePiece BPE decoder ----

    @Test
    fun bsgzUnpackerRestoresOriginalBytesAndRejectsCorruption() {
        val original = ByteArray(1030) { i -> ((i * 37) and 0xFF).toByte() }
        val expectedSha = sha256Hex(original)
        val shuffled = shuffleBlock(original)
        val packed = tempFolder.newFile("test.bsgz")
        GZIPOutputStream(FileOutputStream(packed)).use { it.write(shuffled) }

        val target = tempFolder.newFile("restored.bin")
        BsgzUnpacker.unpack(
            packedFile = packed,
            targetFile = target,
            expectedBytes = original.size.toLong(),
            expectedSha256 = expectedSha,
            blockBytes = 512,
        )
        assertTrue(original.contentEquals(target.readBytes()))

        val badTarget = tempFolder.newFile("bad.bin")
        var threw = false
        try {
            BsgzUnpacker.unpack(
                packedFile = packed,
                targetFile = badTarget,
                expectedBytes = original.size.toLong(),
                expectedSha256 = "0".repeat(64),
                blockBytes = 512,
            )
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("Expected checksum mismatch to throw", threw)
    }

    @Test
    fun cohereMelFrontendComputesExpectedShapeNormalizationAndQuietLift() {
        val fftSize = 512
        val windowSize = 400
        val hopSize = 160
        val bins = 128
        val specBins = fftSize / 2 + 1
        val window = FloatArray(windowSize) { 0.54f }
        val mel = FloatArray(bins * specBins) { 0.01f }
        val frontend = CohereMelFrontend(window, mel, fftSize, windowSize, hopSize, bins)

        val pcm = generateTonePcm(sampleRate = 16_000, frames = 16_000, amplitude = 240)
        val res = frontend.computeFromPcm16(pcm, applyQuietClipLift = true)
        val expectedFrames = 1 + 16_000 / hopSize
        assertEquals(expectedFrames, res.frameCount)
        assertEquals(expectedFrames * bins, res.features.size)
        assertTrue(res.attentionMask[0])
        assertTrue(res.attentionMask[expectedFrames - 2])
        assertFalse(res.attentionMask[expectedFrames - 1])

        // Confirm per-bin zero mean across valid frames.
        val valid = 16_000 / hopSize
        var sum = 0.0
        for (t in 0 until valid) sum += res.features[t * bins]
        assertEquals(0.0, sum / valid, 1e-3)

        // Quiet 1 s clip lifted vs unlifted produces finite non-identical features when dither=0.
        val noDither = CohereMelFrontend(window, mel, fftSize, windowSize, hopSize, bins, dither = 0f)
        val lifted = noDither.computeFromPcm16(pcm, applyQuietClipLift = true)
        val unlifted = noDither.computeFromPcm16(pcm, applyQuietClipLift = false)
        assertTrue(lifted.features.all { it.isFinite() })
        assertTrue(unlifted.features.all { it.isFinite() })
        assertFalse(lifted.features.contentEquals(unlifted.features))
    }

    @Test
    fun sentencePieceBpeDecoderHandlesSpacesByteFallbackAndSpecialTokens() {
        val json = """
            {
              "model": {
                "vocab": {
                  "<bos>": 0,
                  "<eos>": 3,
                  "▁Hello": 10,
                  "▁world": 11,
                  "<0xE2>": 12,
                  "<0x80>": 13,
                  "<0x94>": 14,
                  "!": 15
                }
              },
              "added_tokens": [
                {"id": 0, "content": "<bos>", "special": true},
                {"id": 3, "content": "<eos>", "special": true}
              ]
            }
        """.trimIndent()
        val dec = SentencePieceBpeDecoder.fromJson(json)
        assertEquals("Hello world—!", dec.decode(intArrayOf(0, 10, 11, 12, 13, 14, 15, 3)))
    }

    // ---- 9. Rolling 2-second chunked pipeline & live 1-3 word ticker ----

    @Test
    fun rollingChunkSlicerStitcherTickerAndPipelinePreserveOrder() = runBlocking {
        val slicer = RollingChunkSlicer(targetChunkMs = 2_000, minChunkMs = 1_500, maxChunkMs = 2_600, overlapMs = 200)
        val speech100ms = generateTonePcm(16_000, 1_600, 4_000)
        val emitted = mutableListOf<ByteArray>()
        repeat(28) {
            slicer.feed(speech100ms)?.let { emitted.add(it) }
        }
        assertTrue("Expected at least 1 rolling chunk during 2.8s speech", emitted.isNotEmpty())
        slicer.flush()?.let { emitted.add(it) }

        val stitched = OverlapTranscriptStitcher.stitch(
            listOf("Hey Claude please review", "please review the Android build", "Android build and push main")
        )
        assertEquals("Hey Claude please review the Android build and push main", stitched)
        assertEquals("and push main", LiveWordTicker.extractTailWords(stitched, maxWords = 3))

        // Out-of-order completion still re-assembles cleanly in sequence order.
        val liveUpdates = CopyOnWriteArrayList<Pair<String, String>>()
        val pipeline = ChunkedTranscriptionPipeline(
            scope = this,
            targetChunkMs = 2_000,
            maxConcurrency = 2,
            transcribeChunk = { idx, _ ->
                if (idx == 0) delay(80L) else delay(10L)
                when (idx) {
                    0 -> "first second third"
                    1 -> "second third fourth"
                    else -> "fourth fifth"
                }
            },
            onLiveTextUpdate = { s, w -> liveUpdates.add(s to w) },
        )
        repeat(45) { pipeline.feedPcm(speech100ms) }
        val finalText = pipeline.finishAndJoin(timeoutMs = 2_000L)
        assertTrue(finalText.startsWith("first second third fourth"))
        assertTrue(liveUpdates.isNotEmpty())
    }

    // ---- 10. Hardware volume-key shortcut detector ----

    @Test
    fun volumeShortcutDetectorSupportsChordHoldReplayDoublePressAndBypass() {
        var now = 1_000L
        var triggers = 0
        val volumeAdjusts = mutableListOf<Int>()
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val scheduler = object : VolumeShortcutDetector.DelayedScheduler {
            override fun postDelayed(delayMs: Long, action: () -> Unit): Any {
                val entry = (now + delayMs) to action
                scheduled.add(entry)
                return entry
            }
            override fun cancel(token: Any) {
                scheduled.remove(token)
            }
        }
        var mode = VolumeShortcutMode.OFF
        var intercept = true
        val detector = VolumeShortcutDetector(
            modeProvider = { mode },
            shouldIntercept = { intercept },
            onTrigger = { triggers++ },
            onShortTapVolumeAdjust = { volumeAdjusts.add(it) },
            clockMs = { now },
            scheduler = scheduler,
        )

        // OFF bypasses completely.
        assertFalse(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN))

        // BOTH_VOLUME_KEYS chord within 220 ms triggers once.
        mode = VolumeShortcutMode.BOTH_VOLUME_KEYS
        detector.handle(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN)
        now += 100L
        assertTrue(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN))
        assertEquals(1, triggers)
        detector.handle(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP)
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP)

        // HOLD_VOLUME_DOWN: short tap replays volume down; 500 ms hold triggers Flow.
        mode = VolumeShortcutMode.HOLD_VOLUME_DOWN
        assertTrue(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN))
        now += 120L
        assertTrue(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP))
        assertEquals(listOf(-1), volumeAdjusts)
        assertEquals(1, triggers)

        assertTrue(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN))
        assertEquals(1, scheduled.size)
        scheduled.removeAt(0).second.invoke()
        assertEquals(2, triggers)
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP)

        // DOUBLE_PRESS_VOLUME_DOWN within 350 ms triggers Flow.
        mode = VolumeShortcutMode.DOUBLE_PRESS_VOLUME_DOWN
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN)
        now += 50L
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP)
        now += 150L
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN)
        now += 50L
        assertTrue(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP))
        assertEquals(3, triggers)

        // shouldIntercept = false disables shortcut safely (calls / Breathe / screen off).
        intercept = false
        assertFalse(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN))
    }

    // ---- 11. Flow v3: Local cleaner, no-rewrite/no-reorder guard, splicer, live turn merge, insights ----

    @Test
    fun localTranscriptCleanerRemovesFillersStuttersPreservesERAndAnchorSelfCorrections() {
        assertEquals(
            "I want to ship Gemini Robotics ER 2 today.",
            LocalTranscriptCleaner.clean("um, uh, I, uh, want to ship Gemini Robotics ER 2 today."),
        )
        assertEquals(
            "Ship the app right now.",
            LocalTranscriptCleaner.clean("er, ship the the app right now."),
        )
        assertEquals(
            "He had had enough.",
            LocalTranscriptCleaner.clean("he had had enough."),
        )
        assertEquals(
            "I want to use Wednesday.",
            LocalTranscriptCleaner.clean("I want to use Tuesday, wait no, use Wednesday."),
        )
        assertEquals(
            "Make the orb green.",
            LocalTranscriptCleaner.clean("Make the orb blue, wait no, green."),
        )
        assertEquals(
            "Wait 10 minutes before running it.",
            LocalTranscriptCleaner.clean("Wait 5 minutes, scratch that, 10 minutes before running it."),
        )
        assertEquals(
            "Deploy LibrePods on Android with OpenRouter.",
            LocalTranscriptCleaner.clean(
                "deploy librepods on android with openrouter.",
                customVocabulary = listOf("LibrePods", "OpenRouter", "Android"),
            ),
        )
    }

    @Test
    fun polishFidelityGuardBlocksReorderingParaphrasingBloatAndPreamble() {
        val raw = "um First check the database logs. Second restart the background worker service."
        val expectedFallback = LocalTranscriptCleaner.clean(raw)

        // Valid light cleanup passes unchanged.
        val good = "First check the database logs. Second restart the background worker service."
        assertEquals(good, PolishFidelityGuard.validate(raw, good, DictationPersona.CLAUDE_PROMPT))

        // Reordered sentences MUST be rejected.
        val reordered = "Second restart the background worker service. First check the database logs."
        assertEquals(expectedFallback, PolishFidelityGuard.validate(raw, reordered, DictationPersona.CLAUDE_PROMPT))

        // Synonym rewrite / paraphrasing MUST be rejected.
        val paraphrased = "Initially inspect telemetry storage entries. Subsequently reboot asynchronous daemon processes."
        assertEquals(expectedFallback, PolishFidelityGuard.validate(raw, paraphrased, DictationPersona.CLAUDE_PROMPT))

        // Conversational preamble MUST be rejected.
        val withPreamble = "Here is the cleaned transcript: $good"
        assertEquals(expectedFallback, PolishFidelityGuard.validate(raw, withPreamble, DictationPersona.CLAUDE_PROMPT))

        // Unrequested markdown bullets/headings MUST be rejected for Exact Clean.
        val withMarkdown = "# Tasks\n- First check the database logs.\n- Second restart the background worker service."
        assertEquals(expectedFallback, PolishFidelityGuard.validate(raw, withMarkdown, DictationPersona.CLAUDE_PROMPT))

        // Bloated output MUST be rejected.
        val bloated = "$good Please make sure to verify every single metric carefully afterwards and notify everyone."
        assertEquals(expectedFallback, PolishFidelityGuard.validate(raw, bloated, DictationPersona.CLAUDE_PROMPT))
    }

    @Test
    fun cursorTextSplicerHandlesEmptyMiddleEndSelectionAndInvalidIndices() {
        val emptyRes = CursorTextSplicer.splice("", 0, 0, "hello world")
        assertNotNull(emptyRes)
        assertEquals("hello world", emptyRes!!.text)
        assertEquals(11, emptyRes.cursorOffset)

        val midRes = CursorTextSplicer.splice("hello world", 5, 5, "there")
        assertNotNull(midRes)
        assertEquals("hello there world", midRes!!.text)
        assertEquals(11, midRes.cursorOffset)

        val replaceRes = CursorTextSplicer.splice("hello bad world", 6, 9, "good")
        assertNotNull(replaceRes)
        assertEquals("hello good world", replaceRes!!.text)
        assertEquals(10, replaceRes.cursorOffset)

        val endRes = CursorTextSplicer.splice("hello", 5, 5, "world")
        assertNotNull(endRes)
        assertEquals("hello world", endRes!!.text)
        assertEquals(11, endRes.cursorOffset)

        assertNull(CursorTextSplicer.splice("hello", -1, -1, "world"))
        assertNull(CursorTextSplicer.splice("hello", 2, 99, "world"))
    }

    @Test
    fun geminiLiveMergeSmartTurnPreservesEarlierTurnsEvenWithSameOpeningWordsAndCompletesOnTurnComplete() = runBlocking {
        // Same cumulative revision -> isNewTurn = false.
        val (newSame, mergedSame) = GeminiLiveTranscribeClient.mergeSmartTurn(
            "I want to build a voice app",
            "I want to build a voice app for Android",
        )
        assertFalse(newSame)
        assertEquals("I want to build a voice app for Android", mergedSame)

        // Distinct second turn starting with same 2 common words ("I want") -> isNewTurn = true!
        val (newDistinct, mergedDistinct) = GeminiLiveTranscribeClient.mergeSmartTurn(
            "I want to deploy the release APK tonight after running checks.",
            "I want something totally different tomorrow morning about calendar invites.",
        )
        assertTrue(newDistinct)
        assertEquals("I want something totally different tomorrow morning about calendar invites.", mergedDistinct)

        // Verify turnComplete immediately resolves finishAndAwaitFinal while stopping.
        var capturedListener: FlowWebSocketListener? = null
        val ws = object : FlowWebSocket {
            override fun sendText(text: String): Boolean = true
            override fun close(code: Int, reason: String) = Unit
        }
        val factory = object : FlowWebSocketFactory {
            override fun connect(url: String, headers: Map<String, String>, listener: FlowWebSocketListener): FlowWebSocket {
                capturedListener = listener
                listener.onOpen(ws)
                return ws
            }
        }
        val client = GeminiLiveTranscribeClient(GeminiLiveConfig(apiKey = "k"), factory)
        client.start()
        val activeListener = checkNotNull(capturedListener)
        activeListener.onText(ws, """{"setupComplete":{}}""")
        activeListener.onText(ws, """{"serverContent":{"interimInputTranscription":{"text":"final spoken clause"}}}""")
        val job = async { client.finishAndAwaitFinal(finalizeTimeoutMs = 2_000L) }
        delay(30L)
        activeListener.onText(ws, """{"serverContent":{"turnComplete":true}}""")
        assertEquals("final spoken clause", job.await())
    }

    @Test
    fun geminiBatchBuildAudioGenerateContentJsonContainsInlineWavAndNoRewritePrompt() {
        val wav = ByteArray(64) { 3 }
        val json = JSONObject(
            GeminiBatchTranscribeClient.buildAudioGenerateContentJson(
                wavBytes = wav,
                smartMode = true,
                customVocabulary = listOf("LibrePods", "Cohere"),
            )
        )
        assertEquals(0.0, json.getJSONObject("generationConfig").getDouble("temperature"), 1e-6)
        val parts = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        val prompt = parts.getJSONObject(0).getString("text")
        assertTrue(prompt.contains("never rewrite"))
        assertTrue(prompt.contains("LibrePods"))
        assertEquals("audio/wav", parts.getJSONObject(1).getJSONObject("inlineData").getString("mimeType"))
    }

    @Test
    fun singleEmissionArbiterFastestValidEmitsLocalImmediatelyWithoutWaitingForCloud() = runBlocking {
        val arbiter = SingleEmissionArbiter(
            sessionId = 99L,
            strategy = RacingStrategy.FASTEST_VALID,
            graceWindowMs = 500L,
        )
        val resolver = async { arbiter.resolveRace(totalTimeoutMs = 2_000L) }
        delay(25L)
        arbiter.submit(TranscriptCandidate(99L, EngineTag.LOCAL_COHERE_NANO, isCloud = false, text = "Instant local win."))
        val decision = resolver.await()
        assertNotNull(decision)
        assertEquals(EngineTag.LOCAL_COHERE_NANO, decision!!.winner.engine)
    }

    @Test
    fun chunkedPipelineTracksChunkFailuresAndExtractsSixWordTicker() = runBlocking {
        val speech100ms = generateTonePcm(16_000, 1_600, 4_000)
        assertEquals(
            "one two three four five six",
            LiveWordTicker.extractTailWords("zero one two three four five six", maxWords = 6),
        )
        var callCount = 0
        val pipeline = ChunkedTranscriptionPipeline(
            scope = this,
            targetChunkMs = 2_000,
            maxConcurrency = 1,
            transcribeChunk = { idx, _ ->
                callCount++
                if (idx == 0) "hello world" else null
            },
        )
        repeat(45) { pipeline.feedPcm(speech100ms) }
        pipeline.finishAndJoin(timeoutMs = 2_000L)
        assertTrue(callCount >= 2)
        assertTrue(pipeline.hasChunkFailures)
        assertEquals(1, pipeline.succeededChunkCount)
        assertTrue(pipeline.failedChunkCount >= 1)
    }

    @Test
    fun volumeShortcutDetectorIgnoresHoldBeforeSingleTapInDoublePress() {
        var now = 1_000L
        var triggers = 0
        val detector = VolumeShortcutDetector(
            modeProvider = { VolumeShortcutMode.DOUBLE_PRESS_VOLUME_DOWN },
            onTrigger = { triggers++ },
            clockMs = { now },
        )
        // Hold down (repeatCount > 0) then release.
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, repeatCount = 0)
        now += 400L
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, repeatCount = 1)
        now += 50L
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, repeatCount = 0)
        // Single quick tap immediately after hold must NOT falsely trigger double-press!
        now += 100L
        assertFalse(detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, repeatCount = 0))
        detector.handle(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, repeatCount = 0)
        assertEquals(0, triggers)
    }

    @Test
    fun flowInsightsCalculatorComputesWordsWpmTimeSavedAndSevenDayBuckets() {
        val nowMs = Instant.parse("2026-12-19T12:00:00Z").toEpochMilli()
        val s1 = DictationSession(
            id = 1L,
            createdAtMs = nowMs - 3_600_000L,
            updatedAtMs = nowMs,
            durationMs = 30_000L,
            audioPath = "/tmp/a.wav",
            audioBytes = 960_000L,
            targetPackage = "com.anthropic.claude",
            targetAppName = "Claude",
            persona = DictationPersona.CLAUDE_PROMPT,
            executionMode = ExecutionMode.CLOUD_PRIMARY,
            status = SessionStatus.COMPLETED,
            rawTranscript = List(80) { "word" }.joinToString(" "),
            polishedTranscript = List(80) { "word" }.joinToString(" "),
            winningEngine = EngineTag.COHERE_TRANSCRIBE_2,
        )
        val insights = FlowInsightsCalculator.compute(listOf(s1), nowMs = nowMs, zoneId = ZoneOffset.UTC)
        assertEquals(80, insights.totalWords)
        assertEquals(80, insights.todayWords)
        assertEquals(80, insights.weekWords)
        assertEquals(1, insights.totalSessions)
        assertEquals(160, insights.averageWpm)
        assertEquals(1.5, insights.estimatedMinutesSaved, 0.01)
        assertEquals(7, insights.dailyWordCounts.size)
        assertEquals("Claude", insights.topApps.first().first)
        assertEquals(EngineTag.COHERE_TRANSCRIBE_2.label, insights.topEngines.first().first)
    }

    // ---- Flow v4: migration, pre-AGC metering, soft speech, meaning preservation, quota ----

    @Test
    fun flowSettingsStoreMigratesV4DefaultsToV5Cleanly() {
        val settingsFile = tempFolder.newFile("settings_v4.json")
        settingsFile.writeText(
            JSONObject()
                .put("settingsVersion", 4)
                .put("floatingUiStyle", "FLOATING_ORB")
                .put("volumeShortcutMode", "BOTH_VOLUME_KEYS")
                .put("showQuickBubbleOnTextFocus", false)
                .put("whisperBoostEnabled", true)
                .put("bubbleSnoozeMinutes", 20)
                .toString()
        )

        val store = me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore(settingsFile)
        val migrated = store.current
        // v4 choices must be preserved untouched on upgrade to v5.
        assertEquals(me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle.FLOATING_ORB, migrated.floatingUiStyle)
        assertEquals(VolumeShortcutMode.BOTH_VOLUME_KEYS, migrated.volumeShortcutMode)
        assertFalse(migrated.showQuickBubbleOnTextFocus)
        assertEquals(20, migrated.bubbleSnoozeMinutes)
        assertTrue(migrated.cohereQuotaSaverSinglePass)
        // v5 defaults: raw audio (whisperBoost off) and final accuracy pass enabled.
        assertFalse(migrated.whisperBoostEnabled)
        assertTrue(migrated.finalAccuracyPassEnabled)

        // Ensure v5 save/reload persists explicit toggles cleanly.
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val ctxStore = me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore(ctx)
        ctxStore.update { it.copy(whisperBoostEnabled = true, finalAccuracyPassEnabled = false) }
        val ctxReloaded = me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore(ctx).current
        assertTrue(ctxReloaded.whisperBoostEnabled)
        assertFalse(ctxReloaded.finalAccuracyPassEnabled)
        assertEquals(me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle.WISPR_FLOW, ctxReloaded.floatingUiStyle)
        assertEquals(VolumeShortcutMode.OFF, ctxReloaded.volumeShortcutMode)
        assertTrue(ctxReloaded.showQuickBubbleOnTextFocus)

        // Verify exact custom fractions & size persist across reload without re-migrating.
        store.update {
            it.copy(
                floatingUiStyle = me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle.FLOATING_ORB,
                volumeShortcutMode = VolumeShortcutMode.HOLD_VOLUME_UP,
                bubbleSize = me.kavishdevar.librepods.flow.asr.model.BubbleSize.LARGE,
                overlayXFraction = 0.25f,
                overlayYFraction = 0.72f,
                hasCustomOverlayPosition = true,
                quickBubbleXFraction = 0.80f,
                quickBubbleYFraction = 0.55f,
                hasCustomQuickBubblePosition = true,
            )
        }
        val reloaded = me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore(settingsFile).current
        assertEquals(me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle.FLOATING_ORB, reloaded.floatingUiStyle)
        assertEquals(VolumeShortcutMode.HOLD_VOLUME_UP, reloaded.volumeShortcutMode)
        assertEquals(me.kavishdevar.librepods.flow.asr.model.BubbleSize.LARGE, reloaded.bubbleSize)
        assertEquals(0.25f, reloaded.overlayXFraction, 0.001f)
        assertEquals(0.72f, reloaded.overlayYFraction, 0.001f)
        assertTrue(reloaded.hasCustomOverlayPosition)
        assertEquals(0.80f, reloaded.quickBubbleXFraction, 0.001f)
        assertEquals(0.55f, reloaded.quickBubbleYFraction, 0.001f)
        assertTrue(reloaded.hasCustomQuickBubblePosition)
    }

    @Test
    fun waveformAnalyzerPreservesLoudSoftSilenceOrderingPreAgc() {
        val silence = ByteArray(AudioFormatSpec.METER_SUBFRAME_BYTES)
        val soft = generateTonePcm(AudioFormatSpec.SAMPLE_RATE, AudioFormatSpec.METER_SUBFRAME_SAMPLES, amplitude = 900)
        val loud = generateTonePcm(AudioFormatSpec.SAMPLE_RATE, AudioFormatSpec.METER_SUBFRAME_SAMPLES, amplitude = 18_000)

        val (silenceRms, _, silenceBars) = me.kavishdevar.librepods.flow.asr.audio.WaveformAnalyzer.analyze(silence)
        val (softRms, _, softBars) = me.kavishdevar.librepods.flow.asr.audio.WaveformAnalyzer.analyze(soft)
        val (loudRms, _, loudBars) = me.kavishdevar.librepods.flow.asr.audio.WaveformAnalyzer.analyze(loud)

        assertTrue("Expected loud ($loudRms) > soft ($softRms) > silence ($silenceRms)", loudRms > softRms && softRms > silenceRms)
        assertTrue(loudBars.average() > softBars.average())
        assertTrue(softBars.average() > silenceBars.average())

        val bus = PcmFanOutBus(whisperBoostEnabled = true)
        bus.publishMeterSample(loud, nowMs = 5_000L)
        assertTrue(bus.waveform.value.rms > 0.2f)
        assertEquals(5_000L, bus.lastNonZeroFrameAtMs)
        bus.publish(soft, nowMs = 5_100L)
        assertEquals(1L, bus.totalAudioFrames)
        bus.closeAll()
    }

    @Test
    fun rollingChunkSlicerCapturesSoftSpeechWithoutTriggeringOnSilence() {
        val slicer = RollingChunkSlicer(targetChunkMs = 2_000, minChunkMs = 1_500, maxChunkMs = 2_600, overlapMs = 200)
        val silence = ByteArray(AudioFormatSpec.CHUNK_BYTES)
        // Soft speech with RMS ~ 0.005 (> 0.0035 threshold)
        val soft = generateTonePcm(AudioFormatSpec.SAMPLE_RATE, AudioFormatSpec.CHUNK_SAMPLES, amplitude = 240)
        var silenceSlices = 0
        repeat(20) {
            if (slicer.feed(silence) != null) silenceSlices++
        }
        assertEquals("Pure silence should not emit chunks", 0, silenceSlices)
        assertNull(slicer.flush())

        val softSlicer = RollingChunkSlicer(targetChunkMs = 2_000, minChunkMs = 1_500, maxChunkMs = 2_600, overlapMs = 200)
        var softSlices = 0
        repeat(20) {
            if (softSlicer.feed(soft) != null) softSlices++
        }
        if (softSlicer.flush() != null) softSlices++
        assertTrue("Soft speech should be sliced cleanly", softSlices >= 1)
    }

    @Test
    fun localTranscriptCleanerPreservesContinuationThoughts() {
        val continuation = LocalTranscriptCleaner.clean("use A, wait no keep both")
        assertTrue("Continuation should keep 'use A': $continuation", continuation.contains("use A", ignoreCase = true))
        assertTrue("Continuation should keep 'keep both': $continuation", continuation.contains("keep both", ignoreCase = true))

        val correction = LocalTranscriptCleaner.clean("call Bob, wait no call Sarah")
        assertFalse("Genuine correction should drop 'Bob': $correction", correction.contains("Bob", ignoreCase = true))
        assertTrue("Genuine correction should keep 'call Sarah': $correction", correction.contains("Sarah", ignoreCase = true))
    }

    @Test
    fun polishFidelityGuardEnforcesTightSurvivalForNonFormattingPersonas() {
        val raw = "Make sure the popup floats right above the keyboard and stays out of the way while I text my team."
        val heavilyRewritten = "Ensure our compact floating overlay remains positioned cleanly beside the typing toolbar for effortless chatting with colleagues."
        val guarded = PolishFidelityGuard.validate(raw, heavilyRewritten, DictationPersona.CASUAL_CHAT)
        assertEquals(LocalTranscriptCleaner.clean(raw), guarded)
    }

    @Test
    fun transcriptSanityGuardFlagsSuspiciousTruncationOnLongSpeech() {
        assertTrue(TranscriptSanityGuard.isSuspiciouslyTruncated("Okay thanks", 9_000L))
        assertTrue(TranscriptSanityGuard.isSuspiciouslyTruncated("Hello", 7_000L))
        assertFalse(TranscriptSanityGuard.isSuspiciouslyTruncated("Okay thanks", 2_000L))
        assertFalse(TranscriptSanityGuard.isSuspiciouslyTruncated("I will send that update soon.", 9_000L))
    }

    @Test
    fun flowQuotaTrackerTracksWindowsRollsOverUtcDayAndPersists() {
        var nowMs = Instant.parse("2026-12-19T12:00:00Z").toEpochMilli()
        val file = tempFolder.newFile("quota_test.json")
        val tracker = me.kavishdevar.librepods.flow.asr.vault.FlowQuotaTracker(file, clockMs = { nowMs })

        tracker.recordCall(ApiVendor.COHERE)
        tracker.recordCall(ApiVendor.COHERE)
        tracker.recordCall(ApiVendor.GOOGLE_AI_STUDIO)
        assertEquals(2, tracker.callsLastMinute(ApiVendor.COHERE))
        assertEquals(2, tracker.callsToday(ApiVendor.COHERE))
        assertEquals(2, tracker.callsThisMonth(ApiVendor.COHERE))
        assertEquals(1, tracker.callsToday(ApiVendor.GOOGLE_AI_STUDIO))

        // Persistence round-trip
        val reloaded = me.kavishdevar.librepods.flow.asr.vault.FlowQuotaTracker(file, clockMs = { nowMs })
        assertEquals(2, reloaded.callsThisMonth(ApiVendor.COHERE))
        assertEquals(1, reloaded.callsToday(ApiVendor.GOOGLE_AI_STUDIO))

        // Advance past 1 minute (RPM window clears, daily/monthly stay)
        nowMs = Instant.parse("2026-12-19T12:02:00Z").toEpochMilli()
        assertEquals(0, reloaded.callsLastMinute(ApiVendor.COHERE))
        assertEquals(2, reloaded.callsToday(ApiVendor.COHERE))

        // Advance to next UTC day (daily resets, monthly stays)
        nowMs = Instant.parse("2026-12-20T01:00:00Z").toEpochMilli()
        assertEquals(0, reloaded.callsToday(ApiVendor.COHERE))
        assertEquals(2, reloaded.callsThisMonth(ApiVendor.COHERE))

        // Verify Dec 2026 quota reference entries exist
        assertTrue(me.kavishdevar.librepods.flow.asr.vault.QuotaLimits.ALL.any { it.id == "cohere_trial" && it.monthlyCap == 1_000 })
        assertTrue(me.kavishdevar.librepods.flow.asr.vault.QuotaLimits.ALL.any { it.id == "gemini_live" })
    }

    @Test
    fun batchInteractionBuilderSendsVerbatimModeAndCapsVocabularyAt100() {
        val manyTerms = (1..150).map { "CustomTerm$it" }
        val req = GeminiBatchTranscribeClient.buildInteractionRequestJson(
            inputPart = JSONObject().put("type", "audio").put("data", "AAA").put("mime_type", "audio/wav"),
            customVocabulary = manyTerms,
        )
        val txCfg = req.getJSONObject("generation_config").getJSONObject("transcription_config")
        assertEquals("verbatim", txCfg.getJSONObject("mode").getString("type"))
        assertEquals(100, txCfg.getJSONArray("custom_vocabulary").length())
        assertEquals(
            "en-US",
            GeminiLiveTranscribeClient.resolveLanguageCodes("en").single(),
        )
        assertTrue(GeminiLiveTranscribeClient.resolveLanguageCodes("auto").isEmpty())
    }

    @Test
    fun spokenHintTermsExcludeCommonWordsAndStayWithin100WhileKeepingFullDefaultList() {
        assertTrue(VocabularyPacks.SPOKEN_HINT_TERMS.size <= VocabularyPacks.MAX_API_HINT_TERMS)
        val hintsLower = VocabularyPacks.SPOKEN_HINT_TERMS.map { it.lowercase() }.toSet()
        for (common in listOf("commit", "branch", "deploy", "prompt", "token", "feedback", "flow", "breathe", "linear", "agenda")) {
            assertFalse("Common word '$common' should not be sent as API hint", common in hintsLower)
            assertTrue(
                "Full DEFAULT_TERMS should still keep '$common' for local casing",
                VocabularyPacks.DEFAULT_TERMS.any { it.equals(common, ignoreCase = true) },
            )
        }
        val filtered = VocabularyPacks.filterApiHintTerms(listOf("commit", "MyExactBrandName", "deploy"))
        assertEquals(listOf("MyExactBrandName"), filtered)
    }

    @Test
    fun finalAccuracySelectorPrefersValidLongEnoughTranscriptAndRejectsShortOrHallucinated() {
        assertTrue(
            FinalAccuracySelector.shouldPrefer(
                candidateText = "Please update the settings screen before Friday.",
                liveText = "Please update settings screen Friday.",
                elapsedMs = 4_000L,
            )
        )
        assertFalse(
            FinalAccuracySelector.shouldPrefer(
                candidateText = "Please update",
                liveText = "Please update the settings screen before Friday evening.",
                elapsedMs = 5_000L,
            )
        )
        assertFalse(
            FinalAccuracySelector.shouldPrefer(
                candidateText = "Thank you for watching.",
                liveText = "Check the logs carefully.",
                elapsedMs = 4_000L,
            )
        )
    }

    @Test
    fun localTranscriptCleanerHandlesFalseStartsAndCommaWrappedFillersOnly() {
        assertEquals(
            "I think we should test this.",
            LocalTranscriptCleaner.clean("I- I think we should test this."),
        )
        assertEquals(
            "Check the app now.",
            LocalTranscriptCleaner.clean("Check th- the app now."),
        )
        assertEquals(
            "She is a well- known co-worker.",
            LocalTranscriptCleaner.clean("She is a well- known co-worker."),
        )
        assertEquals(
            "It was pretty fast today.",
            LocalTranscriptCleaner.clean("It was, like, pretty fast today."),
        )
        assertEquals(
            "It was pretty fast today.",
            LocalTranscriptCleaner.clean("It was, you know, pretty fast today."),
        )
        assertEquals(
            "I like apples and you know that.",
            LocalTranscriptCleaner.clean("I like apples and you know that."),
        )
    }

    @Test
    fun whisperNormalizerUsesFixedLinearGainOnlyOnQuietSpeechAndBusDefaultsRaw() {
        val quiet = generateTonePcm(16_000, 1_600, amplitude = 360)
        val normal = generateTonePcm(16_000, 1_600, amplitude = 10_000)
        val norm = WhisperNormalizer(enabled = true)
        val lifted = norm.process(quiet)
        assertTrue(
            "Expected ~2x linear gain on quiet speech (got ${peakSample(lifted)} vs ${peakSample(quiet) * 2})",
            kotlin.math.abs(peakSample(lifted) - peakSample(quiet) * 2) <= 2,
        )
        assertTrue("Normal speech should pass through untouched", norm.process(normal) === normal)

        val defaultBus = PcmFanOutBus()
        val sub = defaultBus.subscribe()
        defaultBus.publish(quiet)
        val emitted = sub.tryReceive().getOrNull()!!.pcm16Le
        assertTrue("Default PcmFanOutBus must emit raw PCM untouched", quiet.contentEquals(emitted))
        defaultBus.closeAll()
    }

    @Test
    fun googleBatchRecoveryFailoverAdvancesPastRateLimitedKey() {
        val vault = FlowKeyVault(cipher = TestXorCipher(), storage = InMemoryVaultStorage())
        val key1 = vault.upsertKey(
            ApiKeyEntry(vendor = ApiVendor.GOOGLE_AI_STUDIO, label = "Key 1", secret = "gkey-111111"),
            makeActive = true,
        )
        val key2 = vault.upsertKey(
            ApiKeyEntry(vendor = ApiVendor.GOOGLE_AI_STUDIO, label = "Key 2", secret = "gkey-222222"),
        )
        vault.setPolicy(KeyPolicy.EXPLICIT_FAILOVER)

        val initialSeq = vault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, ApiVendor.GOOGLE_AI_STUDIO)
        assertEquals(listOf(key1.id, key2.id), initialSeq.map { it.entry.id })

        vault.recordFailure(key1.id, httpStatus = 429, reason = "Quota exceeded", retryAfterMs = 60_000L)
        val after429Seq = vault.resolveKeySequence(KeyCapability.BATCH_RECOVERY, ApiVendor.GOOGLE_AI_STUDIO)
        assertEquals(listOf(key2.id), after429Seq.map { it.entry.id })
    }

    // ---- Flow v6: dictation accuracy ----

    @Test
    fun localTranscriptCleanerNeverDeletesOrChangesOrdinaryWords() {
        // Each of these lost or changed real words before v6.
        val untouched = listOf(
            "There is actually no problem.",
            "Please don't scratch that paint.",
            "We can't wait no longer.",
            "I need to whisper so the flow of the call is not broken.",
            "To err is human.",
            "Uh-oh, the build failed.",
            "My code is five five two.",
            "It was so so good.",
            "Open google.com and check version 2.1.2 firmware.",
            "My iPhone is here.",
        )
        for (sentence in untouched) {
            assertEquals(sentence, LocalTranscriptCleaner.clean(sentence, VocabularyPacks.DEFAULT_TERMS))
        }
        assertEquals("Hmm.", LocalTranscriptCleaner.clean("Hmm."))
        assertEquals("Hello. Yes.", LocalTranscriptCleaner.clean("Hello. Um. Yes."))
        assertEquals("Bring fruit, e.g. apples.", LocalTranscriptCleaner.clean("bring fruit, e.g. apples."))
        assertEquals("I think it is done.", LocalTranscriptCleaner.clean("I I think it it is done."))
    }

    @Test
    fun punctuationGuardAcceptsOnlyPunctuationAndCapitalChanges() {
        val raw = "hey um can you send me the report by friday its urgent"
        val good = "Hey, um, can you send me the report by Friday? It's urgent."
        assertEquals(good, PunctuationGuard.accept(raw, good))
        assertEquals(good, PunctuationGuard.accept(raw, "\"$good\""))
        assertNull(PunctuationGuard.accept(raw, "Hey, can you send me the report by Friday? It's urgent."))
        assertNull(PunctuationGuard.accept(raw, "Hey, um, can you email me the report by Friday? It's urgent."))
        assertNull(PunctuationGuard.accept(raw, "Here is the text: $good"))
        assertNull(PunctuationGuard.accept(raw, ""))
        assertNull(PunctuationGuard.accept("meet me at five", "Meet me at 5."))
        assertNull(PunctuationGuard.accept("we are now here", "We are nowhere."))

        assertTrue(PunctuationGuard.needsPunctuation(raw))
        assertTrue(PunctuationGuard.needsPunctuation("Um so for the meeting I think we should uh invite Alice and wait no Bob and Carol."))
        assertFalse(PunctuationGuard.needsPunctuation("I'll be there in five."))
        assertFalse(PunctuationGuard.needsPunctuation("Yes"))
    }

    @Test
    fun batchRequestNamesTheLanguageAndFollowsTheWritingStyle() {
        fun config(smart: Boolean, languages: List<String>) = GeminiBatchTranscribeClient.buildInteractionRequestJson(
            inputPart = JSONObject().put("type", "audio").put("data", "AAA").put("mime_type", "audio/wav"),
            languageCodes = languages,
            smartMode = smart,
        ).getJSONObject("generation_config").getJSONObject("transcription_config")

        val exact = config(smart = false, languages = listOf("en-US"))
        assertEquals("verbatim", exact.getJSONObject("mode").getString("type"))
        assertEquals("en-US", exact.getJSONArray("language_codes").getString(0))
        val smart = config(smart = true, languages = emptyList())
        assertEquals("smart", smart.getString("mode"))
        assertFalse(smart.has("language_codes"))
    }

    @Test
    fun settingsUpgradeToV6MovesToAutomaticTidyUpAndDropsRemovedService() {
        val file = tempFolder.newFile("settings_v5.json")
        file.writeText(
            JSONObject()
                .put("settingsVersion", 5)
                .put("vocabPackVersion", 2)
                .put("polishBrain", "LOCAL_CLEAN")
                .put("speechProvider", "GROQ_WHISPER")
                .put("smartModeEnabled", false)
                .put("whisperBoostEnabled", true)
                .put("finalAccuracyPassEnabled", false)
                .put("customVocabulary", org.json.JSONArray(listOf("Groq", "Jake")))
                .toString()
        )
        val migrated = me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore(file).current
        assertEquals(PolishBrainChoice.AUTO, migrated.polishBrain)
        assertEquals(me.kavishdevar.librepods.flow.asr.model.SpeechProviderChoice.AUTO, migrated.speechProvider)
        assertEquals(WritingStyle.EXACT, migrated.writingStyle)
        assertEquals(listOf("Jake"), migrated.customVocabulary)
        assertTrue(migrated.pauseMediaWhileDictating)
        // Choices made under v5 are kept.
        assertTrue(migrated.whisperBoostEnabled)
        assertFalse(migrated.finalAccuracyPassEnabled)
    }

    private fun shuffleBlock(input: ByteArray, blockBytes: Int = 512): ByteArray {
        val out = ByteArray(input.size)
        var offset = 0
        while (offset < input.size) {
            val len = minOf(blockBytes, input.size - offset)
            val aligned = (len / 4) * 4
            val stride = aligned / 4
            for (i in 0 until stride) {
                out[offset + i] = input[offset + i * 4]
                out[offset + stride + i] = input[offset + i * 4 + 1]
                out[offset + stride * 2 + i] = input[offset + i * 4 + 2]
                out[offset + stride * 3 + i] = input[offset + i * 4 + 3]
            }
            if (aligned < len) {
                System.arraycopy(input, offset + aligned, out, offset + aligned, len - aligned)
            }
            offset += len
        }
        return out
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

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

    @Test
    fun pasteOnlyEditorsGetTheSpacesThatJoinNewWordsToOldOnes() {
        val forPaste = me.kavishdevar.librepods.flow.asr.engine.CursorTextSplicer::forPaste
        assertEquals(" world", forPaste("Hello", 5, 5, "world"))
        assertEquals("big ", forPaste("Hello world", 6, 6, "big"))
        assertEquals("world", forPaste("Hello ", 6, 6, "world"))
        assertEquals("Hi", forPaste("", 0, 0, "Hi"))
        // Unknown cursor: leave the words as they are rather than guess.
        assertEquals("world", forPaste("Hello", -1, -1, "world"))
        // Replacing a selected word needs no extra spaces.
        assertEquals("there", forPaste("Hello world", 6, 11, "there"))
    }

    @Test
    fun geminiBatchReturnsErrorInsteadOfSilentlyFallingBackToFlashLite() {
        val requestedPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        var statusToReturn = 400
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requestedPaths.add(ex.requestURI.path)
            val body = """{"error":{"message":"bad request or quota"}}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(statusToReturn, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val key = ApiKeyEntry(
                vendor = ApiVendor.GOOGLE_AI_STUDIO,
                label = "Key 1",
                secret = "test-secret-1",
                customBaseUrl = baseUrl,
            )
            val client = GeminiBatchTranscribeClient(connectTimeoutMs = 2_000, readTimeoutMs = 2_000)
            val wav = me.kavishdevar.librepods.flow.asr.engine.WavEncoding.pcm16ToWavBytes(generateTonePcm(16_000, 1_600, 4_000))

            statusToReturn = 400
            val r400 = client.transcribeWavBytes(wav, key)
            assertTrue(r400 is me.kavishdevar.librepods.flow.asr.engine.CloudCallResult.Failure)
            assertEquals(400, (r400 as me.kavishdevar.librepods.flow.asr.engine.CloudCallResult.Failure).httpStatus)

            statusToReturn = 429
            val r429 = client.transcribeWavBytes(wav, key)
            assertTrue(r429 is me.kavishdevar.librepods.flow.asr.engine.CloudCallResult.Failure)
            assertEquals(429, (r429 as me.kavishdevar.librepods.flow.asr.engine.CloudCallResult.Failure).httpStatus)

            assertTrue(
                "transcribeWavBytes must only call /v1beta/interactions, got $requestedPaths",
                requestedPaths.all { it == "/v1beta/interactions" },
            )
            assertEquals(2, requestedPaths.size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun geminiLiveMapsAbnormalClose1008ToHttpStatusAndAcceptsGenerationComplete() = kotlinx.coroutines.runBlocking {
        var listenerRef: me.kavishdevar.librepods.flow.asr.network.FlowWebSocketListener? = null
        val sentFrames = java.util.Collections.synchronizedList(mutableListOf<String>())
        val fakeSocket = object : me.kavishdevar.librepods.flow.asr.network.FlowWebSocket {
            override fun sendText(text: String): Boolean {
                sentFrames.add(text)
                return true
            }
            override fun close(code: Int, reason: String) = Unit
        }
        val factory = object : me.kavishdevar.librepods.flow.asr.network.FlowWebSocketFactory {
            override fun connect(
                url: String,
                headers: Map<String, String>,
                listener: me.kavishdevar.librepods.flow.asr.network.FlowWebSocketListener,
            ): me.kavishdevar.librepods.flow.asr.network.FlowWebSocket {
                listenerRef = listener
                listener.onOpen(fakeSocket)
                return fakeSocket
            }
        }

        // 1008 quota close -> 429
        val quotaClient = GeminiLiveTranscribeClient(GeminiLiveConfig(apiKey = "k1"), wsFactory = factory)
        quotaClient.start()
        listenerRef!!.onClosed(fakeSocket, 1008, "Quota exceeded for project")
        assertEquals(429, quotaClient.updates.value.httpStatus)
        assertTrue(quotaClient.updates.value.error?.contains("Quota") == true)
        quotaClient.close()

        // 1008 auth close -> 403
        val authClient = GeminiLiveTranscribeClient(GeminiLiveConfig(apiKey = "k2"), wsFactory = factory)
        authClient.start()
        listenerRef.onClosed(fakeSocket, 1008, "API key not valid")
        assertEquals(403, authClient.updates.value.httpStatus)
        authClient.close()

        // generationComplete completes turn and deduplicates consecutive identical finalized segments
        sentFrames.clear()
        val liveClient = GeminiLiveTranscribeClient(GeminiLiveConfig(apiKey = "k3"), wsFactory = factory)
        liveClient.start()
        listenerRef.onText(fakeSocket, """{"setupComplete":{}}""")
        listenerRef.onText(fakeSocket, """{"serverContent":{"inputTranscription":{"text":"Hello there."}}}""")
        listenerRef.onText(fakeSocket, """{"serverContent":{"inputTranscription":{"text":"Hello there."}}}""")
        assertEquals("Hello there.", liveClient.updates.value.finalizedText)
        val finishDeferred = async(kotlinx.coroutines.Dispatchers.Default) {
            liveClient.finishAndAwaitFinal(finalizeTimeoutMs = 2_000L)
        }
        kotlinx.coroutines.delay(120L)
        listenerRef.onText(fakeSocket, """{"serverContent":{"generationComplete":true}}""")
        assertEquals("Hello there.", finishDeferred.await())
        // 1 setup + 3x100ms quiet tail + 1 audioStreamEnd
        val audioEndIdx = sentFrames.indexOfFirst { it.contains("audioStreamEnd") }
        assertTrue("Expected audioStreamEnd frame", audioEndIdx >= 3)
    }

    @Test
    fun cohereNanoSilenceTrimOverlapSplitAndRepetitionLoopGuardWork() {
        val sr = 16_000
        // 1.0 s dead silence + 0.5 s speech + 1.0 s dead silence
        val padded = FloatArray((2.5 * sr).toInt())
        for (i in sr until (sr + sr / 2)) {
            padded[i] = (sin(2.0 * Math.PI * 440.0 * i / sr) * 0.25).toFloat()
        }
        val trimmed = me.kavishdevar.librepods.flow.asr.local.CohereNanoOnnxRuntime.trimOuterSilence(padded)
        // Expected: ~0.2 s lead + 0.5 s speech + ~0.2 s trail = ~0.9 s (well under 2.5 s)
        assertTrue("Expected trimmed length near 0.9 s, got ${trimmed.size}", trimmed.size in (0.8 * sr).toInt()..(1.1 * sr).toInt())

        // Soft whisper below active threshold is preserved untouched
        val whisper = FloatArray(sr) { i -> (sin(2.0 * Math.PI * 300.0 * i / sr) * 0.002).toFloat() }
        assertEquals(whisper.size, me.kavishdevar.librepods.flow.asr.local.CohereNanoOnnxRuntime.trimOuterSilence(whisper).size)

        // >30 s splits at quiet midpoint with 250 ms overlap
        val longAudio = FloatArray(34 * sr) { 0.2f }
        // Carve a quiet valley around 28.0 s inside trailing search window
        for (i in (28 * sr) until (28 * sr + 3_200)) longAudio[i] = 0f
        val chunks = me.kavishdevar.librepods.flow.asr.local.CohereNanoOnnxRuntime.splitAtLowEnergy(longAudio)
        assertEquals(2, chunks.size)
        val expectedCut = 28 * sr + 800 // midpoint of first 1,600-sample quiet window
        assertEquals(expectedCut, chunks[0].size)
        val expectedSecondSize = longAudio.size - (expectedCut - me.kavishdevar.librepods.flow.asr.local.CohereNanoOnnxRuntime.OVERLAP_SAMPLES)
        assertEquals(expectedSecondSize, chunks[1].size)

        // Single-token 8x stall trims trailing 7 copies
        val stall = mutableListOf(10, 11, 12, 42, 42, 42, 42, 42, 42, 42, 42)
        assertTrue(me.kavishdevar.librepods.flow.asr.local.CohereNanoOnnxRuntime.trimRepetitionLoop(stall))
        assertEquals(listOf(10, 11, 12, 42), stall)

        // 2-token n-gram 5x loop trims trailing 4 repeats
        val ngram = mutableListOf(9, 20, 21, 20, 21, 20, 21, 20, 21, 20, 21)
        assertTrue(me.kavishdevar.librepods.flow.asr.local.CohereNanoOnnxRuntime.trimRepetitionLoop(ngram))
        assertEquals(listOf(9, 20, 21), ngram)

        // Normal non-repeating tokens untouched
        val clean = mutableListOf(1, 2, 3, 2, 3, 4, 5)
        assertFalse(me.kavishdevar.librepods.flow.asr.local.CohereNanoOnnxRuntime.trimRepetitionLoop(clean))
    }

    @Test
    fun cohereMelFrontendQuietLiftNeverClipsAndAppliesPastFourSeconds() {
        val fe = me.kavishdevar.librepods.flow.asr.local.CohereMelFrontend(
            window = FloatArray(400) { 1f },
            melFilterbank = FloatArray(128 * 257) { 0f },
        )
        // 5-second quiet sine with peak 0.03f, rms ~0.021f -> 2.0x safe lift to 0.06f
        val quietLong = FloatArray(5 * 16_000) { i -> (sin(2.0 * Math.PI * 440.0 * i / 16_000.0) * 0.03).toFloat() }
        val lifted = fe.liftFloatIfQuiet(quietLong)
        val peak = lifted.maxOf { kotlin.math.abs(it) }
        assertTrue("Expected gentle lift near 0.06f without clipping, got $peak", peak in 0.055f..0.065f)

        // Spiky quiet clip (rms 0.01f, peak 0.60f) must NOT be boosted into clipping
        val spiky = FloatArray(16_000) { 0.008f }
        spiky[500] = 0.60f
        assertTrue(fe.liftFloatIfQuiet(spiky) === spiky)
    }

    @Test
    fun sentencePieceDecoderStripsBracketedControlTokensEvenWhenUnflagged() {
        val json = """
            {
              "model": { "vocab": { "▁hello": 10, "▁world": 11 } },
              "added_tokens": [
                { "id": 221, "content": "<|verbatim|>", "special": false },
                { "id": 222, "content": "<|clean|>", "special": false }
              ]
            }
        """.trimIndent()
        val dec = me.kavishdevar.librepods.flow.asr.local.SentencePieceBpeDecoder.fromJson(json)
        assertEquals("hello world", dec.decode(intArrayOf(221, 10, 222, 11), skipSpecialTokens = true))
    }

    @Test
    fun unclosedPivotGuardPreventsCommonStopwordClauseDeletionAndBusHearsWhispers() {
        // Unclosed pivot whose next word is a common pronoun ("I") must NOT erase the earlier clause.
        assertEquals(
            "I finished the report, wait no I need to check it.",
            LocalTranscriptCleaner.clean("I finished the report, wait no I need to check it."),
        )
        // Comma-closed pivot still resolves cleanly.
        assertEquals(
            "Send it Friday.",
            LocalTranscriptCleaner.clean("Send it Monday, wait no, Friday."),
        )

        // Whisper at ~0.012f peak (~amplitude 393) triggers heardSpeech on PcmFanOutBus.
        val bus = PcmFanOutBus()
        val whisperPcm = generateTonePcm(16_000, 1_600, amplitude = 400)
        repeat(4) { bus.publish(whisperPcm) }
        assertTrue("Expected heardSpeech=true for soft whisper >= 0.008f", bus.heardSpeech)
        bus.closeAll()
    }
}
