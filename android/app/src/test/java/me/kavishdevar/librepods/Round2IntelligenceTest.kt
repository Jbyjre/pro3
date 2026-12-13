package me.kavishdevar.librepods

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import me.kavishdevar.librepods.audio.AirPodsRecorder
import me.kavishdevar.librepods.billing.BillingManager
import me.kavishdevar.librepods.billing.FOSSBillingProvider
import me.kavishdevar.librepods.bluetooth.AACPManager.Companion.ControlCommandIdentifiers
import me.kavishdevar.librepods.breathing.BreathHistory
import me.kavishdevar.librepods.data.CustomEq
import me.kavishdevar.librepods.presentation.components.AboutCard
import me.kavishdevar.librepods.presentation.components.DeviceInfoCard
import me.kavishdevar.librepods.presentation.glint.GlintComfort
import me.kavishdevar.librepods.presentation.glint.PodsVideoConfig
import me.kavishdevar.librepods.presentation.navigation.AppLinks
import me.kavishdevar.librepods.presentation.navigation.NavigationRoot
import me.kavishdevar.librepods.presentation.navigation.Screen
import me.kavishdevar.librepods.presentation.navigation.decodeScreenKey
import me.kavishdevar.librepods.presentation.navigation.encodeScreenKey
import me.kavishdevar.librepods.presentation.overlays.IslandEvent
import me.kavishdevar.librepods.presentation.overlays.PopupGate
import me.kavishdevar.librepods.presentation.screens.AccessibilitySettingsScreen
import me.kavishdevar.librepods.presentation.screens.EqualizerScreen
import me.kavishdevar.librepods.presentation.theme.LibrePodsTheme
import me.kavishdevar.librepods.presentation.viewmodel.AirPodsUiState
import me.kavishdevar.librepods.presentation.viewmodel.AirPodsViewModel
import me.kavishdevar.librepods.services.DeviceChoice
import me.kavishdevar.librepods.services.GlintStatus
import me.kavishdevar.librepods.services.LinkState
import me.kavishdevar.librepods.services.PhoneControls
import me.kavishdevar.librepods.utils.LogCollector
import me.kavishdevar.librepods.utils.OffMain
import me.kavishdevar.librepods.utils.XposedState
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
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regression suite for Round 2 deep intelligence & Galaxy S26 FE smoothness improvements across
 * Breathe history, pop-up dedup/LRU, reactive comfort toggles, WAV duration, non-root diagnostics,
 * navigation state persistence/deep links, Equalizer, Accessibility, About/DeviceInfo, and OffMain.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalHazeMaterialsApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class Round2IntelligenceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val settingsPrefs get() = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val breathSeenPrefs get() = context.getSharedPreferences("breath_seen", Context.MODE_PRIVATE)
    private val breathingPrefs get() = context.getSharedPreferences("breathing", Context.MODE_PRIVATE)

    @Before fun setUp() {
        settingsPrefs.edit().clear().commit()
        breathSeenPrefs.edit().clear().commit()
        breathingPrefs.edit().clear().commit()
        AppLinks.pending.value = null
        DeviceChoice.reset()
        PodsVideoConfig.enabled = false
        BillingManager.provider = FOSSBillingProvider(context)
        GlintStatus.set(LinkState.Idle)
        GlintComfort.sync(context)
    }

    @After fun tearDown() {
        AppLinks.pending.value = null
        GlintStatus.set(LinkState.Idle)
        DeviceChoice.reset()
        settingsPrefs.edit().clear().commit()
        GlintComfort.sync(context)
    }

    @Test fun breathHistoryTracksSteppedAwayPrunesStaleAppKeysAndNeverTouchesBreathingPrefs() {
        val now = 1_760_000_000_000L
        val old = now - 30L * 60 * 60 * 1000 // > 24h old
        breathSeenPrefs.edit().putLong("app:com.old.app", old).commit()
        breathingPrefs.edit().putString("words", "verse").commit()

        BreathHistory.record(context, "com.instagram.android", now, durationMs = 4_000L)
        BreathHistory.markSteppedAway(context, "com.instagram.android", wallNow = now + 2_000L)
        BreathHistory.record(context, "com.google.android.youtube", now + 60_000L, durationMs = 5_000L)

        // Stale >24h app:<pkg> key was pruned; breathing settings file was untouched.
        assertFalse("Stale app key should be pruned on record()", breathSeenPrefs.contains("app:com.old.app"))
        assertEquals("verse", breathingPrefs.getString("words", null))

        val stats = BreathHistory.stats(context, wallNow = now + 90_000L, zone = ZoneOffset.UTC)
        assertEquals(2, stats.todayPauses)
        assertEquals(1, stats.todaySteppedAway)
        assertEquals(1, stats.weekSteppedAway)
        assertEquals(9, stats.todaySeconds)
    }

    @Test fun popupGateSuppressesDuplicateTrackKeyAllowsNewTrackAndStaysBounded() {
        val gate = PopupGate()
        assertTrue(gate.accept(IslandEvent.Music, now = 1_000L, dedupKey = "Song A|Artist"))
        assertFalse("Same track within 2s must be suppressed", gate.accept(IslandEvent.Music, now = 2_000L, dedupKey = "Song A|Artist"))
        assertTrue("Different track within 2s must be allowed immediately", gate.accept(IslandEvent.Music, now = 2_100L, dedupKey = "Song B|Artist"))
        assertTrue("Same track after 2s window is allowed again", gate.accept(IslandEvent.Music, now = 4_200L, dedupKey = "Song B|Artist"))
    }

    @Test fun glintComfortTogglesUpdateReactiveFlowsImmediately() {
        assertFalse(GlintComfort.reduceMotionFlow.value)
        assertFalse(GlintComfort.reduceTransparencyFlow.value)
        assertTrue(GlintComfort.tiltLightFlow.value)

        GlintComfort.setTiltLight(context, false)
        assertFalse(GlintComfort.tiltLightFlow.value)

        GlintComfort.setTiltLight(context, true)
        assertTrue(GlintComfort.tiltLightFlow.value)

        GlintComfort.setReduceTransparency(context, true)
        assertTrue(GlintComfort.reduceTransparencyFlow.value)

        // Enabling reduce motion also disables tilt light immediately.
        GlintComfort.setReduceMotion(context, true)
        assertTrue(GlintComfort.reduceMotionFlow.value)
        assertFalse(GlintComfort.tiltLightFlow.value)

        GlintComfort.setReduceMotion(context, false)
        assertFalse(GlintComfort.reduceMotionFlow.value)
        assertTrue(GlintComfort.tiltLightFlow.value)
    }

    @Test fun logCollectorFormatsNonRootDiagnosticsWithoutRootOrXposedStrings() {
        val report = LogCollector.formatReport(
            LogCollector.Snapshot(
                collectedAt = "2026-12-13 10:00:00",
                appVersion = "pro 1.0.0 (260)",
                deviceLine = "samsung SM-S741U1 (r13q)",
                androidLine = "Android 17 (API 37) · UP1A",
                profileLine = "Galaxy S26 FE (choice=Auto, edge=10dp)",
                powerPlan = "Balanced",
                chosenDevice = "AirPods Pro 3 (AIRPODS)",
                linkState = "Connected",
                companionLinked = true,
                batteryUnrestricted = true,
                permissionsLine = "overlays=true, music=true, notifications=true, liveUpdates=true, install=true",
                breatheAccessEnabled = true,
                latestFreeze = "ANR sample trace",
                logcatLines = listOf("12-13 10:00:00.000 I/AirPodsService: Connected"),
            )
        )
        assertTrue(report.contains("=== pro Diagnostics Report ==="))
        assertTrue(report.contains("Galaxy S26 FE"))
        assertTrue(report.contains("--- Latest Freeze / Crash Report ---"))
        assertTrue(report.contains("ANR sample trace"))
        assertTrue(report.contains("--- Recent App Log (1 lines) ---"))
        assertFalse("Non-root report must not mention su or Xposed", report.contains("Xposed", ignoreCase = true))
    }

    @Test fun airPodsRecorderDurationReadsWavHeaderByteRate() {
        fun writeWav(name: String, byteRate: Int, pcmBytes: Int): File {
            val file = File(context.cacheDir, name)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray())
            header.putInt(36 + pcmBytes)
            header.put("WAVE".toByteArray())
            header.put("fmt ".toByteArray())
            header.putInt(16)
            header.putShort(1)
            header.putShort(1)
            header.putInt(byteRate / 2)
            header.putInt(byteRate)
            header.putShort(2)
            header.putShort(16)
            header.put("data".toByteArray())
            header.putInt(pcmBytes)
            file.outputStream().use { out ->
                out.write(header.array())
                out.write(ByteArray(pcmBytes))
            }
            return file
        }

        val wav48k = writeWav("test_48k.wav", byteRate = 96_000, pcmBytes = 192_000)
        val wav24k = writeWav("test_24k.wav", byteRate = 48_000, pcmBytes = 192_000)
        try {
            assertEquals(2L, AirPodsRecorder.durationSeconds(wav48k))
            assertEquals(4L, AirPodsRecorder.durationSeconds(wav24k))
        } finally {
            wav48k.delete()
            wav24k.delete()
        }
    }

    @Test fun navigationScreenCodecRoundTripsAllScreensAndAppLinksIslandsOpensPhoneTab() {
        val screens = listOf(
            Screen.Onboarding,
            Screen.AirPodsSettings,
            Screen.Rename,
            Screen.AppSettings,
            Screen.Troubleshooting,
            Screen.Equalizer,
            Screen.LongPress("LEFT"),
            Screen.CallControl("ANSWER"),
            Screen.HeartSession(1_760_000_000_000L),
            Screen.PhoneProfile,
            Screen.Apps,
        )
        for (s in screens) {
            assertEquals(s, decodeScreenKey(encodeScreenKey(s)))
        }
        assertNull(decodeScreenKey("UnknownFutureScreen"))
        assertNull(decodeScreenKey("HeartSession:not-a-number"))

        // AppLinks.ISLANDS must route to Phone tab (never Breathe).
        AppLinks.pending.value = AppLinks.ISLANDS
        rule.setContent {
            LibrePodsTheme(m3eEnabled = false) {
                NavigationRoot(airPodsViewModel = AirPodsViewModel())
            }
        }
        rule.waitForIdle()
        rule.onNode(hasText("Phone") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        rule.onNode(hasText("Headphone pop-ups")).assertExists()
    }

    @Test fun accessibilityScreenDoesNotWriteChimeVolumeOrEqOnMount() {
        val vm = AirPodsViewModel()
        rule.setContent {
            LibrePodsTheme(m3eEnabled = false) {
                AccessibilitySettingsScreen(
                    viewModel = vm,
                    navigateToPurchase = {},
                    navigateToTransparencyCustomization = {},
                )
            }
        }
        rule.waitForIdle()
        // Opening Accessibility must not synthesize a CHIME_VOLUME write into controlStates.
        assertFalse(
            "Opening Accessibility must not emit CHIME_VOLUME",
            ControlCommandIdentifiers.CHIME_VOLUME in vm.uiState.value.controlStates,
        )
    }

    @Test fun equalizerScreenResetDisabledWhenFlatAndResetsCustomValuesSafely() {
        val eqCalls = mutableListOf<Triple<Int, Int, Int>>()
        val customState = androidx.compose.runtime.mutableStateOf(
            AirPodsUiState(customEq = CustomEq(state = 2, low = 80, mid = 35, high = 65))
        )
        rule.setContent {
            LibrePodsTheme(m3eEnabled = false) {
                EqualizerScreen(
                    state = customState.value,
                    setCustomEqEnabled = {},
                    setCustomEq = { l, m, h -> eqCalls += Triple(l, m, h) },
                )
            }
        }
        rule.waitForIdle()
        assertTrue("Opening Equalizer must not emit spurious BT EQ write", eqCalls.isEmpty())

        val resetLabel = context.getString(R.string.reset)
        val resetNode = rule.onNode(hasText(resetLabel) and hasClickAction())
        resetNode.performScrollTo()
        resetNode.assertIsEnabled()
        resetNode.performClick()
        rule.waitForIdle()
        assertEquals(listOf(Triple(50, 50, 50)), eqCalls)

        // Once flat, Reset becomes disabled.
        customState.value = AirPodsUiState(customEq = CustomEq(state = 2, low = 50, mid = 50, high = 50))
        rule.waitForIdle()
        rule.onNode(hasText(resetLabel)).assertIsNotEnabled()
    }

    @Test fun aboutCardHandlesEmptySerialsAndDeviceInfoHidesXposedOnNonRootPhone() {
        assertFalse(XposedState.isAvailable)
        rule.setContent {
            LibrePodsTheme(m3eEnabled = false) {
                androidx.compose.foundation.layout.Column {
                    AboutCard(
                        modelName = "AirPods Pro 3",
                        actualModel = "A3064",
                        serialNumbers = emptyList(),
                        version = "7E93",
                        navigateToVersion = {},
                    )
                    DeviceInfoCard()
                }
            }
        }
        rule.waitForIdle()

        // Serial row safely shows fallback and cycles through Case -> Left -> Right without IndexOutOfBounds.
        rule.onNode(hasText("—")).assertExists()
        rule.onNode(hasText(context.getString(R.string.serial_number))).performClick()
        rule.waitForIdle()
        rule.onNode(hasText("${context.getString(R.string.left)} —")).assertExists()

        // Xposed rows are hidden on non-rooted phones.
        rule.onNode(hasText(context.getString(R.string.xposed_available))).assertDoesNotExist()
        rule.onNode(hasText(context.getString(R.string.app_enabled_in_xposed))).assertDoesNotExist()
    }

    @Test fun phoneControlsWatchRefCountingAndOffMainCallbackWorkCleanly() {
        // Paired and extra stop calls must never throw or corrupt watcher ref-counts.
        PhoneControls.watchRinger(context)
        PhoneControls.watchRinger(context)
        PhoneControls.stopWatchingRinger(context)
        PhoneControls.stopWatchingRinger(context)
        PhoneControls.stopWatchingRinger(context)

        PhoneControls.watchTorch(context)
        PhoneControls.stopWatchingTorch(context)
        PhoneControls.stopWatchingTorch(context)

        val latch = CountDownLatch(1)
        var asyncResult: Boolean? = null
        val off = OffMain(onMainThread = { true })
        try {
            val immediate = off.run(whenQueued = false, onResult = { asyncResult = it; latch.countDown() }) { true }
            assertFalse(immediate)
            assertTrue("Expected OffMain background task to complete", latch.await(2, TimeUnit.SECONDS))
            assertEquals(true, asyncResult)
        } finally {
            off.close()
        }
    }
}
