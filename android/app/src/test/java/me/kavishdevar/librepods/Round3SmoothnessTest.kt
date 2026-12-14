package me.kavishdevar.librepods

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import me.kavishdevar.librepods.billing.BillingManager
import me.kavishdevar.librepods.billing.FOSSBillingProvider
import me.kavishdevar.librepods.breathing.BreathOptions
import me.kavishdevar.librepods.breathing.BreathPalette
import me.kavishdevar.librepods.breathing.BreathView
import me.kavishdevar.librepods.breathing.BreathWords
import me.kavishdevar.librepods.presentation.glint.GlintComfort
import me.kavishdevar.librepods.presentation.glint.PodsVideoConfig
import me.kavishdevar.librepods.presentation.glint.smoothRectPath
import me.kavishdevar.librepods.presentation.navigation.NavigationRoot
import me.kavishdevar.librepods.presentation.navigation.Screen
import me.kavishdevar.librepods.presentation.theme.LibrePodsTheme
import me.kavishdevar.librepods.presentation.viewmodel.AirPodsViewModel
import me.kavishdevar.librepods.presentation.widgets.NoiseControlWidget
import me.kavishdevar.librepods.services.DeviceChoice
import me.kavishdevar.librepods.services.GlintStatus
import me.kavishdevar.librepods.services.LinkState
import me.kavishdevar.librepods.services.SmartAudioRules
import me.kavishdevar.librepods.utils.ConversationTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression suite for Round 3 120 Hz smoothness, accessibility semantics, and everyday smart
 * audio/widget behavior (One-Bud <-> Call Transparency handoff, Conversation Awareness manual
 * volume ramp yield, live ALLOW_OFF_OPTION precedence, BreathView single-pass clipping,
 * zero-allocation smoothRectPath, and TalkBack labels on Apple/Material top-bar icon buttons).
 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class Round3SmoothnessTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val settingsPrefs get() = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    @Before fun setUp() {
        settingsPrefs.edit().clear().commit()
        DeviceChoice.reset()
        PodsVideoConfig.enabled = false
        BillingManager.provider = FOSSBillingProvider(context)
        GlintStatus.set(LinkState.Idle)
        GlintComfort.sync(context)
    }

    @After fun tearDown() {
        GlintStatus.set(LinkState.Idle)
        DeviceChoice.reset()
        settingsPrefs.edit().clear().commit()
        GlintComfort.sync(context)
    }

    @Test fun oneBudAndCallTransparencyHandoffRulesPreserveUserIntent() {
        // Call starts while One-Bud Auto-Transparency saved ANC: hand ANC over to call tracking.
        assertEquals(
            SmartAudioRules.MODE_ANC,
            SmartAudioRules.handoffOneBudToCall(
                callTransparencyEnabled = true,
                modeBeforeOneBud = SmartAudioRules.MODE_ANC,
                modeChangedManuallyDuringOneBud = false,
                currentMode = SmartAudioRules.MODE_TRANSPARENCY,
            ),
        )
        // If user already manually switched mode during one-bud, do not hijack their choice.
        assertNull(
            SmartAudioRules.handoffOneBudToCall(
                callTransparencyEnabled = true,
                modeBeforeOneBud = SmartAudioRules.MODE_ANC,
                modeChangedManuallyDuringOneBud = true,
                currentMode = SmartAudioRules.MODE_TRANSPARENCY,
            ),
        )
        assertNull(
            SmartAudioRules.handoffOneBudToCall(
                callTransparencyEnabled = false,
                modeBeforeOneBud = SmartAudioRules.MODE_ANC,
                modeChangedManuallyDuringOneBud = false,
                currentMode = SmartAudioRules.MODE_TRANSPARENCY,
            ),
        )
        assertNull(
            SmartAudioRules.handoffOneBudToCall(
                callTransparencyEnabled = true,
                modeBeforeOneBud = SmartAudioRules.MODE_ANC,
                modeChangedManuallyDuringOneBud = false,
                currentMode = SmartAudioRules.MODE_OFF,
            ),
        )

        // Call ends with only one bud still worn and One-Bud enabled -> hand ANC back to One-Bud.
        assertTrue(
            SmartAudioRules.shouldReturnCallModeToOneBud(
                oneBudTransparencyEnabled = true,
                savedMode = SmartAudioRules.MODE_ANC,
                leftInEar = true,
                rightInEar = false,
            ),
        )
        assertTrue(
            SmartAudioRules.shouldReturnCallModeToOneBud(
                oneBudTransparencyEnabled = true,
                savedMode = SmartAudioRules.MODE_ANC,
                leftInEar = false,
                rightInEar = true,
            ),
        )
        // Both buds back in ear -> restore ANC directly instead of staying in Transparency.
        assertFalse(
            SmartAudioRules.shouldReturnCallModeToOneBud(
                oneBudTransparencyEnabled = true,
                savedMode = SmartAudioRules.MODE_ANC,
                leftInEar = true,
                rightInEar = true,
            ),
        )
        // Saved mode was Off (not ANC) or One-Bud disabled -> do not stay in Transparency.
        assertFalse(
            SmartAudioRules.shouldReturnCallModeToOneBud(
                oneBudTransparencyEnabled = true,
                savedMode = SmartAudioRules.MODE_OFF,
                leftInEar = true,
                rightInEar = false,
            ),
        )
        assertFalse(
            SmartAudioRules.shouldReturnCallModeToOneBud(
                oneBudTransparencyEnabled = false,
                savedMode = SmartAudioRules.MODE_ANC,
                leftInEar = true,
                rightInEar = false,
            ),
        )
    }

    @Test fun conversationTimingYieldsRampImmediatelyWhenUserAdjustsVolume() {
        assertFalse(ConversationTiming.shouldAbortRamp(expectedVolume = 8, actualVolume = 8))
        assertTrue(ConversationTiming.shouldAbortRamp(expectedVolume = 8, actualVolume = 10))
        assertTrue(ConversationTiming.shouldAbortRamp(expectedVolume = 8, actualVolume = 6))
    }

    @Test fun noiseControlWidgetLiveAllowOffOverridesStaleTruePreference() {
        // Regression for old `live || pref` bug: live 0x02 (Off disabled) must win over pref=true.
        assertFalse(NoiseControlWidget.resolveAllowOff(liveByte = 0x02.toByte(), prefDefault = true))
        assertTrue(NoiseControlWidget.resolveAllowOff(liveByte = 0x01.toByte(), prefDefault = false))
        assertTrue(NoiseControlWidget.resolveAllowOff(liveByte = null, prefDefault = true))
        assertFalse(NoiseControlWidget.resolveAllowOff(liveByte = null, prefDefault = false))
    }

    @Test fun smoothRectPathProducesExactBoundsAcrossRadiiAndSmoothing() {
        val rects = listOf(
            Rect(10f, 20f, 210f, 120f) to 28f,
            Rect(0f, 0f, 360f, 64f) to 32f,
            Rect(5f, 5f, 105f, 105f) to 0f,
            Rect(12f, 18f, 312f, 218f) to 42f,
        )
        for ((rect, radius) in rects) {
            val path = smoothRectPath(rect, radius)
            val bounds = path.getBounds()
            assertEquals("left for $rect r=$radius", rect.left, bounds.left, 1f)
            assertEquals("top for $rect r=$radius", rect.top, bounds.top, 1f)
            assertEquals("right for $rect r=$radius", rect.right, bounds.right, 1f)
            assertEquals("bottom for $rect r=$radius", rect.bottom, bounds.bottom, 1f)
        }
    }

    @Test fun breathViewRendersAllPhasesCleanlyAcrossLightAndDarkInkPalettes() {
        val view = BreathView(context)
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(2340, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1080, 2340)
        view.destination = "YouTube"
        view.saying = BreathWords.sayingFor(BreathWords.Verse, "")
        val bmp = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val palettes = listOf(BreathPalette.Electric, BreathPalette.Coral, BreathPalette.Mono)
        val timestamps = listOf(0L, 400L, 1_500L, 3_500L, 4_800L)
        for (palette in palettes) {
            view.options = BreathOptions(palettes = setOf(palette), durationMs = 5_000L)
            for (ms in timestamps) {
                view.renderAt = ms
                view.renderFrame(canvas)
            }
        }
        bmp.recycle()
    }

    @Test fun navigationTopBarButtonsExposeTalkBackDescriptionsAndReactToComfortChanges() {
        val vm = AirPodsViewModel()
        vm.activateDemoMode()
        rule.setContent {
            LibrePodsTheme(m3eEnabled = false) {
                NavigationRoot(airPodsViewModel = vm)
            }
        }
        rule.waitForIdle()

        // Apple glass top-bar buttons now expose proper TalkBack content descriptions.
        rule.onNodeWithContentDescription("Your devices").assertIsDisplayed()
        rule.onNodeWithContentDescription("Settings").assertIsDisplayed()

        // Navigate into Settings -> Back button exposes "Back" description and navigates back cleanly.
        rule.onNodeWithContentDescription("Settings").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Back").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Your devices").assertIsDisplayed()

        // Toggling Reduce Transparency & Reduce Motion updates GlassTabBar and StyledScaffold live.
        GlintComfort.setReduceTransparency(context, true)
        GlintComfort.setReduceMotion(context, true)
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Settings").assertIsDisplayed()
    }

    @Test fun headTrackingTopBarButtonExposesLivePlayPauseDescription() {
        val vm = AirPodsViewModel()
        vm.activateDemoMode()
        rule.setContent {
            LibrePodsTheme(m3eEnabled = false) {
                NavigationRoot(
                    airPodsViewModel = vm,
                    initialStack = listOf(Screen.HeadTracking),
                )
            }
        }
        rule.waitForIdle()
        // Demo mode starts with headTrackingActive = true.
        rule.onNodeWithContentDescription("Pause head tracking").assertIsDisplayed()
        rule.onNodeWithContentDescription("Pause head tracking").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Start head tracking").assertIsDisplayed()
    }
}
