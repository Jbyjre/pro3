package me.kavishdevar.librepods.flow.dictation

import android.app.Application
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
}
