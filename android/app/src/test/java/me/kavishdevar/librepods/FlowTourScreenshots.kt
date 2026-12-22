package me.kavishdevar.librepods

import android.content.Context
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import me.kavishdevar.librepods.flow.asr.model.DictationPersona
import me.kavishdevar.librepods.flow.asr.model.EngineTag
import me.kavishdevar.librepods.flow.asr.model.ExecutionMode
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import me.kavishdevar.librepods.flow.dictation.controller.FlowEngineHub
import me.kavishdevar.librepods.presentation.navigation.AppTab
import me.kavishdevar.librepods.presentation.navigation.NavigationRoot
import me.kavishdevar.librepods.presentation.theme.LibrePodsTheme
import me.kavishdevar.librepods.presentation.viewmodel.AirPodsViewModel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws the Flow tab in use: with past dictations, and with each of its sheets open. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h1500dp-xxhdpi")
class FlowTourScreenshots {
    @get:Rule val rule = createComposeRule()
    private val out = "build/screenshots/tour"
    private val made = mutableListOf<Long>()
    private val store get() = FlowEngineHub.get(ApplicationProvider.getApplicationContext<Context>()).sessionStore

    @Before fun addDictations() {
        rule.mainClock.autoAdvance = false
        add("Can you move our call to Thursday at three? I want to finish the slides first.", SessionStatus.COMPLETED, EngineTag.GEMINI_BATCH_1, "Claude")
        add("Remind me to pick up the parts, then call the shop about the printer.", SessionStatus.COMPLETED, EngineTag.COHERE_TRANSCRIBE_2, "Messages")
        add("", SessionStatus.NEEDS_RECOVERY, null, "Gmail")
    }

    @After fun removeDictations() = made.forEach { store.delete(it) }

    private fun add(text: String, status: SessionStatus, engine: EngineTag?, app: String) {
        val file = store.newAudioFile(System.currentTimeMillis() + made.size).apply { writeBytes(ByteArray(64_044) { (it % 7).toByte() }) }
        val row = store.createRecordingSession(file, "app.$app", app, DictationPersona.AUTO, ExecutionMode.CLOUD_PRIMARY)
        made += row.id
        store.update(
            row.copy(
                durationMs = 6_400L, audioBytes = 64_000L, status = status, rawTranscript = text, polishedTranscript = text,
                winningEngine = engine, waveformPeaks = List(28) { 0.2f + (it * 7 % 10) / 14f },
                errorMessage = if (status == SessionStatus.NEEDS_RECOVERY) "The phone was offline. Tap Re-transcribe to write it out." else null,
            ),
        )
    }

    private fun show(dark: Boolean) {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        val vm = AirPodsViewModel().apply { activateDemoMode() }
        rule.setContent {
            LibrePodsTheme(m3eEnabled = false) { NavigationRoot(airPodsViewModel = vm, initialTab = AppTab.Flow) }
        }
        rule.mainClock.advanceTimeBy(1_500)
    }

    private fun sheet(row: String, file: String, dark: Boolean) {
        show(dark)
        rule.onNodeWithText(row).performSemanticsAction(SemanticsActions.OnClick)
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        // A sheet is a window of its own, so take the newest one.
        val windows = rule.onAllNodes(isRoot())
        println("$file windows=" + windows.fetchSemanticsNodes().size)
        windows[windows.fetchSemanticsNodes().size - 1].captureRoboImage("$out/$file.png")
    }

    @Test fun historyLight() { show(false); rule.onRoot().captureRoboImage("$out/00f_flow_history_light.png") }
    @Test fun historyDark() { show(true); rule.onRoot().captureRoboImage("$out/00f_flow_history_dark.png") }
    // The sheet only opens once the test clock is left running.
    @Test fun keysSheet() = sheet("Key Vault", "00g_flow_keys_light", false)
    @Test fun modelsSheet() = sheet("Models, Speed & Vocabulary", "00h_flow_models_light", false)
    @Test fun modelsSheetDark() = sheet("Models, Speed & Vocabulary", "00h_flow_models_dark", true)
    @Test fun offlineSheet() = sheet("On-Device Cohere Nano", "00i_flow_offline_light", false)
    @Test fun lookSheet() = sheet("Appearance & Floating UI", "00j_flow_look_light", false)
    @Test fun shortcutsSheet() = sheet("Shortcuts & Permissions", "00k_flow_shortcuts_light", false)
    @Test fun insightsSheet() = sheet("Insights & Usage", "00l_flow_insights_light", false)
}
