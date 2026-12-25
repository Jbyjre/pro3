package me.kavishdevar.librepods.flow.dictation

import android.app.Application
import android.os.Looper
import me.kavishdevar.librepods.flow.asr.arbiter.DevicePressureProbe
import me.kavishdevar.librepods.flow.asr.audio.AudioCaptureSource
import me.kavishdevar.librepods.flow.asr.model.AudioSourceKind
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.asr.storage.SqliteFlowSessionStore
import me.kavishdevar.librepods.flow.dictation.controller.FlowDictationController
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.sin

/**
 * Real recordings from start to finish with a pretend microphone. No speech service is set up, so
 * each one ends as a saved recording waiting to be written out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class FlowDictationControllerTest {
    private class FakeMic : AudioCaptureSource {
        override val kind = AudioSourceKind.BUILT_IN_MIC
        @Volatile var running = false
        private var listener: ((ByteArray) -> Unit)? = null

        override fun start(onChunk: (ByteArray) -> Unit): Boolean {
            listener = onChunk
            running = true
            return true
        }

        override fun stop() {
            running = false
        }

        /** Sends a steady tone, in the 100 ms pieces a real microphone delivers. */
        fun speak(ms: Int) = repeat(ms / 100) {
            val piece = ByteArray(3_200)
            for (i in 0 until 1_600) {
                val sample = (sin(2 * PI * 300 * i / 16_000) * 6_000).toInt()
                piece[i * 2] = sample.toByte()
                piece[i * 2 + 1] = (sample shr 8).toByte()
            }
            listener?.invoke(piece)
        }
    }

    private val context: Application = RuntimeEnvironment.getApplication()
    private val sessions = SqliteFlowSessionStore(context)
    private val mics = mutableListOf<FakeMic>()
    private val controller = FlowDictationController(
        context = context,
        settingsStore = FlowSettingsStore(context).also {
            it.update { s -> s.copy(executionMode = ExecutionMode.CLOUD_PRIMARY, pauseMediaWhileDictating = false) }
        },
        sessionStore = sessions,
        keyVault = FlowKeyVault(context),
        modelManager = LocalModelManager(context),
        localAsrClient = LocalAsrProcessClient(context),
        pressureProbe = object : DevicePressureProbe {
            override fun isUnderPressure() = false
        },
        captureFactory = { FakeMic().also(mics::add) },
    )

    @After
    fun tidyUp() {
        controller.cancelRecording()
        controller.deleteAllSessions()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) break
            check(System.currentTimeMillis() < end) { "Timed out waiting for $what" }
            Thread.sleep(20L)
        }
    }

    @Test
    fun itSaysListeningOnlyOnceSoundIsArriving() {
        assertTrue(controller.startRecording())
        assertEquals(FlowPhase.STARTING, controller.uiState.value.phase)
        mics.single().speak(200)
        waitFor("Listening") { controller.uiState.value.phase == FlowPhase.LISTENING }
        controller.cancelRecording()
    }

    @Test
    fun aSecondDictationStartedStraightAwayDoesNotDisturbTheFirst() {
        controller.startRecording()
        val first = controller.uiState.value.activeSessionId!!
        mics[0].speak(2_000)

        var firstDone = false
        controller.stopAndFinalize { firstDone = true }
        // Tap the microphone again while the first is still being finished.
        controller.startRecording()
        val second = controller.uiState.value.activeSessionId!!
        assertNotEquals(first, second)
        mics[1].speak(3_000)

        waitFor("the first dictation") { firstDone }
        assertFalse("the first microphone is closed", mics[0].running)
        assertTrue("the second microphone is still open", mics[1].running)
        assertTrue("the screen still shows the second recording", controller.uiState.value.isActiveRecording)
        assertEquals(second, controller.uiState.value.activeSessionId)
        val saved = sessions.getById(first)!!
        assertEquals(SessionStatus.NEEDS_RECOVERY, saved.status)
        assertEquals(2_000L, saved.durationMs)

        var secondDone = false
        controller.stopAndFinalize { secondDone = true }
        waitFor("the second dictation") { secondDone }
        assertEquals(3_000L, sessions.getById(second)!!.durationMs)
    }

    @Test
    fun cancellingKeepsALongRecordingSoNothingIsLost() {
        controller.startRecording()
        val id = controller.uiState.value.activeSessionId!!
        mics.single().speak(2_000)
        var done = false
        controller.cancelRecording { done = true }
        waitFor("cancel") { done }
        assertEquals(FlowPhase.IDLE, controller.uiState.value.phase)
        assertEquals(SessionStatus.NEEDS_RECOVERY, sessions.getById(id)!!.status)
    }

    @Test
    fun hybridCoherePowerUsesSingleCoherePassOnStopWithCleanMode() {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val net = cm.activeNetwork
        checkNotNull(net) { "Expected Robolectric default activeNetwork" }
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(net, caps)

        val coherePaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val requestBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            coherePaths.add(ex.requestURI.path)
            requestBodies.add(ex.requestBody.readBytes().toString(Charsets.ISO_8859_1))
            val body = """{"text":"Exact Cohere two billion result."}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        var hybridController: FlowDictationController? = null
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val vault = FlowKeyVault(
                cipher = object : me.kavishdevar.librepods.flow.asr.vault.VaultCipher {
                    override fun encrypt(plaintext: ByteArray) = ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x5A).toByte() }
                    override fun decrypt(ciphertext: ByteArray) = ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x5A).toByte() }
                },
                storage = object : me.kavishdevar.librepods.flow.asr.vault.VaultStorage {
                    private var bytes: ByteArray? = null
                    override fun read(): ByteArray? = bytes?.copyOf()
                    override fun write(bytes: ByteArray) { this.bytes = bytes.copyOf() }
                    override fun clear() { bytes = null }
                },
            )
            vault.upsertKey(
                me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry(
                    vendor = me.kavishdevar.librepods.flow.asr.model.ApiVendor.COHERE,
                    label = "Cohere Trial",
                    secret = "cohere-test-secret",
                    paidTier = false,
                    customBaseUrl = baseUrl,
                ),
                makeActive = true,
            )
            val hybridSettings = FlowSettingsStore(
                java.io.File(context.cacheDir, "hybrid_test_settings_${System.nanoTime()}.json")
            ).also {
                it.update { s ->
                    s.copy(
                        executionMode = ExecutionMode.CLOUD_PRIMARY,
                        speechProvider = me.kavishdevar.librepods.flow.asr.model.SpeechProviderChoice.COHERE_POWER,
                        cohereQuotaSaverSinglePass = true,
                        finalAccuracyPassEnabled = true,
                        pauseMediaWhileDictating = false,
                        writingStyle = me.kavishdevar.librepods.flow.asr.model.WritingStyle.CLEAN,
                    )
                }
            }
            val hybridMics = mutableListOf<FakeMic>()
            val ctrl = FlowDictationController(
                context = context,
                settingsStore = hybridSettings,
                sessionStore = sessions,
                keyVault = vault,
                modelManager = LocalModelManager(context),
                localAsrClient = LocalAsrProcessClient(context),
                pressureProbe = object : DevicePressureProbe { override fun isUnderPressure() = false },
                captureFactory = { FakeMic().also(hybridMics::add) },
            ).also { hybridController = it }
            assertTrue(ctrl.startRecording())
            val id = ctrl.uiState.value.activeSessionId!!
            hybridMics.single().speak(2_500)
            assertEquals("Zero Cohere chunk calls while speaking", 0, coherePaths.size)

            var done = false
            ctrl.stopAndFinalize { done = true }
            waitFor("hybrid finalize") { done }

            assertEquals("Exactly 1 full-WAV Cohere call on Stop", 1, coherePaths.size)
            assertEquals("/audio/transcriptions", coherePaths.single())
            val reqBody = requestBodies.single()
            assertTrue("Expected transcript_mode multipart field", reqBody.contains("name=\"transcript_mode\""))
            assertTrue("Expected clean mode value", reqBody.contains("\r\nclean\r\n"))
            val completed = sessions.getById(id)!!
            assertEquals(SessionStatus.COMPLETED, completed.status)
            assertEquals(me.kavishdevar.librepods.flow.asr.model.EngineTag.COHERE_TRANSCRIBE_2, completed.winningEngine)
            assertEquals("Exact Cohere two billion result.", completed.polishedTranscript)
        } finally {
            hybridController?.cancelRecording()
            server.stop(0)
        }
    }
}
