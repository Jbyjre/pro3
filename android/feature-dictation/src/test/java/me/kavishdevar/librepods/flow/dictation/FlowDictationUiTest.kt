package me.kavishdevar.librepods.flow.dictation

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.asr.storage.AppendOnlyWavWriter
import me.kavishdevar.librepods.flow.asr.storage.SqliteFlowSessionStore
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.controller.FlowUiState
import me.kavishdevar.librepods.flow.dictation.overlay.FlowFloatingPill
import me.kavishdevar.librepods.flow.dictation.ui.FlowScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class FlowDictationUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun flowScreenRendersCoreStudioAndModeControls() {
        composeRule.setContent {
            MaterialTheme {
                FlowScreen(reduceMotion = true)
            }
        }
        composeRule.onNodeWithText("Flow.").assertIsDisplayed()
        composeRule.onNodeWithText("Speak").assertIsDisplayed()
        composeRule.onNodeWithText("Key Vault").assertIsDisplayed()
        composeRule.onNodeWithText("Engines & Audio").assertIsDisplayed()
        composeRule.onNodeWithText("Local Models").assertIsDisplayed()
        composeRule.onNodeWithText("Triggers").assertIsDisplayed()
        composeRule.onNodeWithText("Race").performClick()
    }

    @Test
    fun floatingPillMorphsIntoArtifactModePasteCopyAction() {
        var pasted = false
        composeRule.setContent {
            MaterialTheme {
                FlowFloatingPill(
                    state = FlowUiState(
                        phase = FlowPhase.READY_TO_PASTE,
                        lastDeliveredText = "Summarize the key architecture invariants.",
                    ),
                    reduceMotion = true,
                    onStop = {},
                    onCancel = {},
                    onTogglePrivacy = {},
                    onPasteOrCopy = { pasted = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("Paste / Copy").assertIsDisplayed().performClick()
        assertTrue(pasted)
    }

    @Test
    fun sqliteSessionStoreRecoversInterruptedRecordingsAfterCrash() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = SqliteFlowSessionStore(ctx, dbName = "flow_test_recovery.db")
        val wavFile = store.newAudioFile(nowMs = 123456L)
        val writer = AppendOnlyWavWriter(wavFile, checkpointIntervalBytes = Long.MAX_VALUE)
        writer.append(ByteArray(AudioFormatSpec.CHUNK_BYTES * 3) { 12 })

        val session = store.createRecordingSession(
            audioFile = wavFile,
            targetPackage = "com.anthropic.claude",
            targetAppName = "Claude",
            persona = DictationPersona.CLAUDE_PROMPT,
            executionMode = ExecutionMode.CLOUD_PRIMARY,
            nowMs = 123456L,
        )
        assertEquals(SessionStatus.RECORDING, store.getById(session.id)?.status)

        val recoveredCount = store.recoverInterruptedSessions()
        assertEquals(1, recoveredCount)
        val after = store.getById(session.id)!!
        assertEquals(SessionStatus.NEEDS_RECOVERY, after.status)
        assertEquals(300L, after.durationMs)
        writer.close()
        store.close()
    }
}
