package me.kavishdevar.librepods.flow.dictation

import android.app.Application
import android.graphics.Rect
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
        composeRule.onNodeWithText("Talk, and it types in any app.").assertIsDisplayed()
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

    @Test
    fun insightsSheetOpensAndSortChipsRenderCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        val hub = FlowEngineHub.get(ctx)
        val wav1 = hub.sessionStore.newAudioFile(nowMs = 200_000L)
        wav1.writeBytes(ByteArray(100))
        val s1 = hub.sessionStore.createRecordingSession(
            audioFile = wav1,
            targetPackage = "com.anthropic.claude",
            targetAppName = "Claude",
            persona = DictationPersona.CLAUDE_PROMPT,
            executionMode = ExecutionMode.CLOUD_PRIMARY,
            nowMs = System.currentTimeMillis(),
        )
        hub.sessionStore.update(
            s1.copy(
                status = SessionStatus.COMPLETED,
                durationMs = 15_000L,
                rawTranscript = "Ship the Apple Liquid Glass update cleanly without rewriting my words.",
                polishedTranscript = "Ship the Apple Liquid Glass update cleanly without rewriting my words.",
            )
        )

        composeRule.setContent {
            MaterialTheme {
                FlowScreen(reduceMotion = true)
            }
        }
        composeRule.onNodeWithText("Insights & Usage").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Total words").assertIsDisplayed()
        composeRule.onNodeWithText("Time saved").assertIsDisplayed()
        composeRule.onNodeWithText("Last 7 days").assertIsDisplayed()
        composeRule.onNodeWithText("7-day activity").assertIsDisplayed()

        // Cleanup inserted test record so other tests stay isolated.
        hub.sessionStore.delete(s1.id)
    }

    @Test
    fun pruneEmptySessionsRemovesSilentCompletedAndZeroByteRows() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = SqliteFlowSessionStore(ctx, dbName = "flow_test_prune.db")
        val emptyFile = store.newAudioFile(nowMs = 1_000L)
        emptyFile.writeBytes(ByteArray(44))
        val emptyCompleted = store.createRecordingSession(
            audioFile = emptyFile,
            targetPackage = null,
            targetAppName = null,
            persona = DictationPersona.CLAUDE_PROMPT,
            executionMode = ExecutionMode.CLOUD_PRIMARY,
            nowMs = 1_000L,
        )
        store.update(emptyCompleted.copy(status = SessionStatus.COMPLETED, rawTranscript = "", polishedTranscript = ""))

        val goodFile = store.newAudioFile(nowMs = 2_000L)
        goodFile.writeBytes(ByteArray(200))
        val goodSession = store.createRecordingSession(
            audioFile = goodFile,
            targetPackage = "com.anthropic.claude",
            targetAppName = "Claude",
            persona = DictationPersona.CLAUDE_PROMPT,
            executionMode = ExecutionMode.CLOUD_PRIMARY,
            nowMs = 2_000L,
        )
        store.update(goodSession.copy(status = SessionStatus.COMPLETED, rawTranscript = "Keep me.", polishedTranscript = "Keep me."))

        val removed = store.pruneEmptySessions()
        assertEquals(1, removed)
        assertTrue(store.getById(emptyCompleted.id) == null)
        assertTrue(store.getById(goodSession.id) != null)
        store.close()
    }

    @Test
    fun quickMicBubbleAndOrbSidesRenderFiveToSixWordTickerCleanly() {
        var started = false
        val listening = FlowUiState(
            phase = FlowPhase.LISTENING,
            elapsedMs = 7_000L,
            liveTickerWords = "keep my exact wording and order",
        )
        composeRule.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    me.kavishdevar.librepods.flow.dictation.overlay.FlowQuickMicBubble(
                        dark = true,
                        onClick = { started = true },
                    )
                    FlowFloatingOrb(
                        state = listening,
                        showWordTicker = true,
                        anchorEdge = OverlayAnchorEdge.LEFT_EDGE,
                        reduceMotion = true,
                        onStop = {},
                        onCancel = {},
                        onHideTicker = {},
                        onPasteOrCopy = {},
                        onDismiss = {},
                    )
                    FlowFloatingOrb(
                        state = listening,
                        showWordTicker = true,
                        anchorEdge = OverlayAnchorEdge.RIGHT_EDGE,
                        reduceMotion = true,
                        onStop = {},
                        onCancel = {},
                        onHideTicker = {},
                        onPasteOrCopy = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.onNode(androidx.compose.ui.test.hasContentDescription("Start Flow voice dictation")).performClick()
        assertTrue(started)
        assertEquals(
            2,
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("keep my exact wording and order")).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun overlaySnapMathSupportsKeyboardAbovePlacementFreeDragAndDismissDockHitTest() {
        val ime = Rect(0, 1520, 1080, 2400)
        val (kx, ky) = OverlaySnapMath.positionAboveKeyboardRight(
            viewW = 144, viewH = 114, screenW = 1080, screenH = 2400,
            edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 120,
            keyboardBounds = ime, fieldBounds = null, density = 3f,
        )
        assertEquals("Bubble should sit on right margin", 1080 - 30 - 144, kx)
        assertTrue("Bubble bottom ($ky + 114) must sit cleanly above keyboard (${ime.top})", ky + 114 < ime.top)

        // Free drag clamp + normalized fraction round-trip
        val (cx, cy) = OverlaySnapMath.clampFreePosition(
            x = 412, y = 820, viewW = 144, viewH = 114,
            screenW = 1080, screenH = 2400, edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 120,
        )
        val (fx, fy) = OverlaySnapMath.toFractions(
            x = cx, y = cy, viewW = 144, viewH = 114,
            screenW = 1080, screenH = 2400, edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 120,
        )
        val (rx, ry) = OverlaySnapMath.positionFromFractions(
            xFraction = fx, yFraction = fy, viewW = 144, viewH = 114,
            screenW = 1080, screenH = 2400, edgeMarginPx = 30, topInsetPx = 90, bottomInsetPx = 120,
        )
        assertTrue(kotlin.math.abs(cx - rx) <= 2)
        assertTrue(kotlin.math.abs(cy - ry) <= 2)

        // Dismiss dock target hit-testing: left X = HIDE_NOW, right = SNOOZE, upper screen = NONE
        val dockY = 2400f - 120f - (OverlaySnapMath.DOCK_CIRCLE_CENTER_ABOVE_INSET_DP * 3f)
        val dockOffX = OverlaySnapMath.DOCK_CIRCLE_OFFSET_X_DP * 3f
        assertEquals(
            OverlaySnapMath.DismissTarget.HIDE_NOW,
            OverlaySnapMath.hitTestDismissTarget(
                bubbleCenterX = 540f - dockOffX,
                bubbleCenterY = dockY,
                screenW = 1080,
                screenH = 2400,
                bottomInsetPx = 120,
                density = 3f,
            ),
        )
        assertEquals(
            OverlaySnapMath.DismissTarget.SNOOZE,
            OverlaySnapMath.hitTestDismissTarget(
                bubbleCenterX = 540f + dockOffX,
                bubbleCenterY = dockY,
                screenW = 1080,
                screenH = 2400,
                bottomInsetPx = 120,
                density = 3f,
            ),
        )
        assertEquals(
            OverlaySnapMath.DismissTarget.NONE,
            OverlaySnapMath.hitTestDismissTarget(
                bubbleCenterX = 540f,
                bubbleCenterY = 1200f,
                screenW = 1080,
                screenH = 2400,
                bottomInsetPx = 120,
                density = 3f,
            ),
        )
        // Wide popup dragged by finger hits HIDE_NOW even when center sits outside the circle.
        assertEquals(
            OverlaySnapMath.DismissTarget.HIDE_NOW,
            OverlaySnapMath.hitTestDismissTargetWithPointer(
                pointerX = 540f - dockOffX,
                pointerY = dockY,
                bubbleCenterX = 180f,
                bubbleCenterY = dockY - 120f,
                screenW = 1080,
                screenH = 2400,
                bottomInsetPx = 120,
                density = 3f,
            ),
        )
        // Anchor-preserving resize: expanding upward pins bottom edge and right edge when in right half.
        val (rxPinned, ryPinned) = OverlaySnapMath.compensateAnchorOnResize(
            currentX = 600,
            currentY = 1200,
            oldW = 400,
            oldH = 120,
            newW = 480,
            newH = 220,
            screenW = 1080,
            screenH = 2400,
            edgeMarginPx = 30,
            topInsetPx = 90,
            bottomInsetPx = 120,
            pinBottom = true,
        )
        assertEquals(1000, rxPinned + 480) // right edge stayed at 600 + 400 = 1000
        assertEquals(1320, ryPinned + 220) // bottom edge stayed at 1200 + 120 = 1320

        // In left half, left edge stays pinned while bottom edge still stays pinned.
        val (lxPinned, lyPinned) = OverlaySnapMath.compensateAnchorOnResize(
            currentX = 60,
            currentY = 1200,
            oldW = 300,
            oldH = 120,
            newW = 380,
            newH = 200,
            screenW = 1080,
            screenH = 2400,
            edgeMarginPx = 30,
            topInsetPx = 90,
            bottomInsetPx = 120,
            pinBottom = true,
        )
        assertEquals(60, lxPinned)
        assertEquals(1320, lyPinned + 200)
    }

    @Test
    fun wisprPopupShowsLiveTickerAndFiresHideStopCancel() {
        var hid = false
        var stopped = false
        var cancelled = false
        composeRule.setContent {
            MaterialTheme {
                me.kavishdevar.librepods.flow.dictation.overlay.FlowWisprPopup(
                    state = FlowUiState(
                        phase = FlowPhase.LISTENING,
                        elapsedMs = 5_000L,
                        liveTickerWords = "keep my exact words right here",
                    ),
                    showWordTicker = true,
                    reduceMotion = true,
                    onStop = { stopped = true },
                    onCancel = { cancelled = true },
                    onHideTicker = { hid = true },
                    onPasteOrCopy = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("keep my exact words right here").assertIsDisplayed()
        composeRule.onNodeWithText("Hide").performClick()
        assertTrue(hid)
        composeRule.onNode(androidx.compose.ui.test.hasContentDescription("Finish dictation")).performClick()
        assertTrue(stopped)
        composeRule.onNode(androidx.compose.ui.test.hasContentDescription("Cancel dictation")).performClick()
        assertTrue(cancelled)
    }

    @Test
    fun transcriptReaderSheetDisplaysFullLongTextAndTogglesRawOriginal() {
        val longCleaned = "StartSentence " + List(118) { "detail$it" }.joinToString(" ") + " FinalMarker"
        val longRaw = "Um startSentence " + List(118) { "detail$it" }.joinToString(" ") + " finalMarker"
        val session = me.kavishdevar.librepods.flow.asr.model.DictationSession(
            id = 99L,
            createdAtMs = System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis(),
            durationMs = 45_000L,
            audioPath = "/tmp/fake.wav",
            audioBytes = 100L,
            targetPackage = "com.google.android.apps.messaging",
            targetAppName = "Messages",
            persona = DictationPersona.CASUAL_CHAT,
            executionMode = ExecutionMode.CLOUD_PRIMARY,
            status = SessionStatus.COMPLETED,
            rawTranscript = longRaw,
            polishedTranscript = longCleaned,
        )
        composeRule.setContent {
            MaterialTheme {
                me.kavishdevar.librepods.flow.dictation.ui.FlowTranscriptReaderSheet(
                    session = session,
                    isPlaying = false,
                    palette = me.kavishdevar.librepods.flow.dictation.ui.rememberFlowPalette(),
                    onPlayToggle = {},
                    onReTranscribe = {},
                    onRePolish = {},
                    onDelete = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText(longCleaned).assertExists()
        composeRule.onNodeWithText("Raw original").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(longRaw).assertExists()
    }

    @Test
    fun appearanceSheetUpdatesStyleSizeAndSnoozeInstantly() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = FlowEngineHub.get(ctx).settingsStore
        store.update {
            it.copy(
                floatingUiStyle = me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle.WISPR_FLOW,
                bubbleSize = me.kavishdevar.librepods.flow.asr.model.BubbleSize.STANDARD,
                bubbleSnoozeMinutes = 15,
            )
        }
        composeRule.setContent {
            MaterialTheme {
                me.kavishdevar.librepods.flow.dictation.ui.FlowAppearanceSheet(
                    settingsStore = store,
                    palette = me.kavishdevar.librepods.flow.dictation.ui.rememberFlowPalette(),
                    reduceMotion = true,
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("Large").performScrollTo().performClick()
        assertEquals(me.kavishdevar.librepods.flow.asr.model.BubbleSize.LARGE, store.current.bubbleSize)
        composeRule.onNodeWithText("10m").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(10, store.current.bubbleSnoozeMinutes)
        composeRule.onNodeWithText("Liquid Glass Pill").performScrollTo().performClick()
        assertEquals(me.kavishdevar.librepods.flow.asr.model.FloatingUiStyle.DYNAMIC_PILL, store.current.floatingUiStyle)
    }
}
