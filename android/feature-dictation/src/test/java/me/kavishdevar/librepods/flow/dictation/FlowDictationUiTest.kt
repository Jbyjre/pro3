package me.kavishdevar.librepods.flow.dictation

import android.app.Application
import android.graphics.Rect
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import me.kavishdevar.librepods.flow.asr.audio.AudioFormatSpec
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.FlowStudioStyle
import me.kavishdevar.librepods.flow.asr.model.OverlayAnchorEdge
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.asr.storage.AppendOnlyWavWriter
import me.kavishdevar.librepods.flow.asr.storage.SqliteFlowSessionStore
import me.kavishdevar.librepods.flow.dictation.controller.FlowEngineHub
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.controller.FlowUiState
import me.kavishdevar.librepods.flow.dictation.overlay.FlowFloatingOrb
import me.kavishdevar.librepods.flow.dictation.overlay.FlowFloatingPill
import me.kavishdevar.librepods.flow.dictation.overlay.FlowMinimalWhisperBar
import me.kavishdevar.librepods.flow.dictation.overlay.OverlaySnapMath
import me.kavishdevar.librepods.flow.dictation.ui.FlowScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val ctx = RuntimeEnvironment.getApplication()
        FlowEngineHub.get(ctx).settingsStore.update { it.copy(studioStyle = FlowStudioStyle.APPLE_GLASS) }
        composeRule.setContent {
            MaterialTheme {
                FlowScreen(reduceMotion = true)
            }
        }
        composeRule.onNodeWithText("Zero-loss voice to text across every app.").assertIsDisplayed()
        composeRule.onNodeWithText("Speak").assertIsDisplayed()
        composeRule.onNodeWithText("Key Vault").assertIsDisplayed()
        composeRule.onNodeWithText("Models, Speed & Vocabulary").assertIsDisplayed()
        composeRule.onNodeWithText("On-Device Cohere Nano").assertIsDisplayed()
        composeRule.onNodeWithText("Appearance & Floating UI").assertIsDisplayed()
        composeRule.onNodeWithText("Shortcuts & Permissions").assertIsDisplayed()
        composeRule.onNodeWithText("Race").performClick()
    }

    @Test
    fun flowScreenRendersAllThreeStudioStylesCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        val hub = FlowEngineHub.get(ctx)
        composeRule.setContent {
            MaterialTheme {
                FlowScreen(reduceMotion = true)
            }
        }
        FlowStudioStyle.entries.forEach { style ->
            composeRule.runOnIdle { hub.settingsStore.update { it.copy(studioStyle = style) } }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Speak").assertIsDisplayed()
            composeRule.onNodeWithText("Key Vault").assertIsDisplayed()
        }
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
    fun floatingStylesDisplayLiveTickerAndFireHideCallback() {
        var hidePill = false
        var hideOrb = false
        var hideBar = false
        val listening = FlowUiState(
            phase = FlowPhase.LISTENING,
            elapsedMs = 4_000L,
            liveTickerWords = "ship it tomorrow",
        )
        composeRule.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    FlowFloatingPill(
                        state = listening,
                        showWordTicker = true,
                        reduceMotion = true,
                        onStop = {},
                        onCancel = {},
                        onTogglePrivacy = {},
                        onHideTicker = { hidePill = true },
                        onPasteOrCopy = {},
                        onDismiss = {},
                    )
                    FlowFloatingOrb(
                        state = listening,
                        showWordTicker = true,
                        reduceMotion = true,
                        onStop = {},
                        onCancel = {},
                        onHideTicker = { hideOrb = true },
                        onPasteOrCopy = {},
                        onDismiss = {},
                    )
                    FlowMinimalWhisperBar(
                        state = listening,
                        showWordTicker = true,
                        onStop = {},
                        onCancel = {},
                        onHideTicker = { hideBar = true },
                        onPasteOrCopy = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.onAllNodes(androidx.compose.ui.test.hasText("ship it tomorrow")).fetchSemanticsNodes().let {
            assertEquals(3, it.size)
        }
        composeRule.onAllNodes(androidx.compose.ui.test.hasText("Hide")).let { nodes ->
            nodes[0].performClick()
            nodes[1].performClick()
        }
        composeRule.onNode(androidx.compose.ui.test.hasContentDescription("Hide live words")).performClick()
        assertTrue(hidePill)
        assertTrue(hideOrb)
        assertTrue(hideBar)
    }

    @Test
    fun overlaySnapMathSnapsEdgesAvoidsFocusedBoxAndDetectsFlickDismiss() {
        val topSnap = OverlaySnapMath.snapTarget(
            currentX = 360, currentY = 120, viewW = 300, viewH = 120,
            screenW = 1080, screenH = 2400, edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 100,
        )
        assertEquals(OverlayAnchorEdge.TOP_CENTER, topSnap.anchorEdge)
        assertEquals(390, topSnap.x)

        val leftSnap = OverlaySnapMath.snapTarget(
            currentX = 120, currentY = 900, viewW = 180, viewH = 120,
            screenW = 1080, screenH = 2400, edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 100,
        )
        assertEquals(OverlayAnchorEdge.LEFT_EDGE, leftSnap.anchorEdge)
        assertEquals(30, leftSnap.x)

        val rightSnap = OverlaySnapMath.snapTarget(
            currentX = 760, currentY = 900, viewW = 180, viewH = 120,
            screenW = 1080, screenH = 2400, edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 100,
        )
        assertEquals(OverlayAnchorEdge.RIGHT_EDGE, rightSnap.anchorEdge)
        assertEquals(1080 - 30 - 180, rightSnap.x)

        val restored = OverlaySnapMath.positionFromAnchor(
            anchorEdge = rightSnap.anchorEdge, yFraction = rightSnap.yFraction,
            viewW = 180, viewH = 120, screenW = 1080, screenH = 2400,
            edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 100,
        )
        assertEquals(rightSnap.x, restored.first)

        // Nudge clear above focused editable input box
        val focused = Rect(60, 1200, 1020, 1340)
        val nudged = OverlaySnapMath.avoidFocusedField(
            targetY = 1240, viewH = 120, focusedBounds = focused,
            screenH = 2400, topInsetPx = 90, bottomInsetPx = 100, gapPx = 20,
        )
        assertTrue("Expected overlay nudged above focused box, got $nudged", nudged + 120 <= focused.top - 20)

        // Flick dismiss checks
        assertTrue(OverlaySnapMath.shouldSwipeDismiss(0f, -220f, 0f, -1200f, OverlayAnchorEdge.TOP_CENTER, density = 3f))
        assertTrue(OverlaySnapMath.shouldSwipeDismiss(-260f, 0f, -1400f, 0f, OverlayAnchorEdge.LEFT_EDGE, density = 3f))
        assertTrue(OverlaySnapMath.shouldSwipeDismiss(260f, 0f, 1400f, 0f, OverlayAnchorEdge.RIGHT_EDGE, density = 3f))
        assertFalse(OverlaySnapMath.shouldSwipeDismiss(20f, 10f, 100f, 50f, OverlayAnchorEdge.RIGHT_EDGE, density = 3f))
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
