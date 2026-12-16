package me.kavishdevar.librepods.presentation.navigation

import android.util.Log
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.kyant.backdrop.backdrops.LayerBackdrop
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.presentation.MaterialIcons
import me.kavishdevar.librepods.presentation.components.StyledIconButton
import me.kavishdevar.librepods.presentation.components.StyledScaffold
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem
import me.kavishdevar.librepods.presentation.viewmodel.AirPodsViewModel

@Composable
fun NavigationRoot(
    showOnboarding: Boolean = false,
    onboardingComplete: () -> Unit = {},
    airPodsViewModel: AirPodsViewModel,
    /** Screens to open on top of the first one; used by the screenshot tour in tests. */
    initialStack: List<Screen> = emptyList(),
    /** The tab the app opens on (the AirPods tab, [AppTab.Home]; tests pick others). */
    initialTab: AppTab = AppTab.Home,
) {
    // Which main page is showing: the headphones (first, home), Phone, or Breathe.
    var tab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(initialTab) }
    val backStackSaver = remember {
        androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.snapshots.SnapshotStateList<Screen>, List<String>>(
            save = { list -> list.map(::encodeScreenKey) },
            restore = { saved ->
                val decoded = saved.mapNotNull(::decodeScreenKey)
                mutableStateListOf<Screen>().apply {
                    if (decoded.isNotEmpty()) addAll(decoded)
                    else {
                        add(if (showOnboarding) Screen.Onboarding else Screen.AirPodsSettings)
                        addAll(initialStack)
                    }
                }
            }
        )
    }
    val backStack = androidx.compose.runtime.saveable.rememberSaveable(saver = backStackSaver) {
        mutableStateListOf(
            when {
                showOnboarding -> Screen.Onboarding
                else -> Screen.AirPodsSettings
            }
        ).apply { addAll(initialStack) }
    }

    // A pop-up asked for a page (for example an update or pop-up setting opens the Phone tab).
    androidx.compose.runtime.LaunchedEffect(Unit) {
        AppLinks.pending.collect { target ->
            if (target == null) return@collect
            AppLinks.pending.value = null
            if (backStack.firstOrNull() == Screen.Onboarding) return@collect
            if (target == AppLinks.ISLAND_TAB || target == AppLinks.ISLANDS || target == AppLinks.PHONE_TAB) {
                while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                tab = AppTab.Phone
                return@collect
            }
            if (target == AppLinks.FLOW_TAB) {
                while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                tab = AppTab.Flow
                return@collect
            }
            val page = when (target) {
                AppLinks.HEART -> listOf(Screen.HeartRate)
                AppLinks.TROUBLESHOOTING -> listOf(Screen.AppSettings, Screen.Troubleshooting)
                else -> emptyList()
            }
            if (page.isNotEmpty() && backStack.last() != page.last()) {
                while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                backStack.addAll(page)
            }
        }
    }

    val currentScreen = backStack.last()
    // Mark the moment a screen opens (before its content composes) so its cards rise in.
    androidx.compose.runtime.remember(currentScreen) { me.kavishdevar.librepods.presentation.glint.GlintEnter.screenOpened(); 0 }

    val navHeaderFlow = remember(airPodsViewModel) {
        airPodsViewModel.uiState
            .map { Triple(it.isLocallyConnected, it.deviceName, it.headTrackingActive) }
            .distinctUntilChanged()
    }
    val initialHeader = remember(airPodsViewModel) {
        val s = airPodsViewModel.uiState.value
        Triple(s.isLocallyConnected, s.deviceName, s.headTrackingActive)
    }
    val header by navHeaderFlow.collectAsState(initial = initialHeader)
    val (isLocallyConnected, deviceName, headTrackingActive) = header
    val chosenDevice by me.kavishdevar.librepods.services.DeviceChoice.chosen.collectAsState()

    val m3eEnabled = LocalDesignSystem.current == DesignSystem.Material

    val title = when (currentScreen) {
        Screen.Onboarding -> ""
        Screen.AirPodsSettings -> when (tab) {
            AppTab.Phone -> "pro"
            AppTab.Breathe -> "Breathe"
            AppTab.Flow -> "Flow"
            AppTab.Headphones -> when {
                !chosenDevice.isAirPods -> chosenDevice.name
                isLocallyConnected -> deviceName.ifBlank { "AirPods" }
                else -> "AirPods"
            }
        }
        Screen.Devices -> "Your devices"
        Screen.PhoneProfile -> "Your phone"
        Screen.Accessibility -> stringResource(R.string.accessibility)
        Screen.AdaptiveStrength -> stringResource(R.string.customize_adaptive_audio)
        Screen.AppSettings -> stringResource(R.string.settings)
//        Screen.CameraControl -> stringResource(R.string.camera_control)
        Screen.Equalizer -> stringResource(R.string.equalizer)
        Screen.HeadTracking -> stringResource(R.string.head_tracking)
        Screen.HearingAid -> stringResource(R.string.hearing_aid)
        Screen.HearingAidAdjustments -> stringResource(R.string.adjustments)
        Screen.HearingProtection -> stringResource(R.string.hearing_protection)
        is Screen.LongPress -> currentScreen.bud
        Screen.OpenSourceLicenses -> stringResource(R.string.open_source_licenses)
        Screen.Purchase -> stringResource(R.string.unlock_advanced_features)
        Screen.Rename -> stringResource(R.string.name)
        Screen.TransparencyCustomization -> stringResource(R.string.customize_transparency_mode)
        Screen.Troubleshooting -> stringResource(R.string.troubleshooting)
        Screen.UpdateHearingTest -> stringResource(R.string.update_hearing_test)
        Screen.VersionInfo -> stringResource(R.string.version)
        is Screen.CallControl -> currentScreen.action
        Screen.MicrophoneSettings -> stringResource(R.string.microphone_mode)
        Screen.StayConnected -> "Stay connected"
        Screen.IslandSettings -> "Breathe"
        Screen.Phone -> "This phone"
        Screen.Apps -> "Apps"
        Screen.GlintLab -> "pro Lab"
        Screen.HeartRate -> "Heart rate"
        Screen.Recorder -> "Recorder"
        Screen.HeartShare -> "Share live"
        Screen.HeartHistory -> "History"
        is Screen.HeartSession -> "Session"
    }

    // is this a bad idea? probably. I can't think of a better way without having to pass around a shouldShowBackButton to each screen to pass to each scaffold
    val settingsButton: @Composable (LayerBackdrop) -> Unit = { scaffoldBackdrop ->
        if (m3eEnabled) {
            FilledTonalIconButton(
                onClick = { backStack.add(Screen.AppSettings) },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(IconButtonDefaults.mediumContainerSize(IconButtonDefaults.IconButtonWidthOption.Uniform)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    modifier = Modifier.size(IconButtonDefaults.mediumIconSize)
                )
            }
        } else {
            StyledIconButton(
                onClick = { backStack.add(Screen.AppSettings) },
                icon = "􀍟",
                backdrop = scaffoldBackdrop,
                contentDescription = "Settings",
            )
        }
    }
    // The Phone and Island tabs: just Settings. The headphones tab adds Your devices.
    val actionButtons = if (currentScreen == Screen.AirPodsSettings && tab != AppTab.Headphones) listOf(settingsButton) else when (currentScreen) {
        Screen.AirPodsSettings -> listOf<@Composable (backdrop: LayerBackdrop) -> Unit>(
                { scaffoldBackdrop ->
                    // Your devices: which headphones pro follows (AirPods, Beats Solo 4, others).
                    if (m3eEnabled) {
                        FilledTonalIconButton(
                            onClick = { backStack.add(Screen.Devices) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(IconButtonDefaults.mediumContainerSize(IconButtonDefaults.IconButtonWidthOption.Uniform)),
                        ) {
                            Icon(
                                imageVector = me.kavishdevar.librepods.presentation.glint.GlintSymbols.Headphones,
                                contentDescription = "Your devices",
                                modifier = Modifier.size(IconButtonDefaults.mediumIconSize)
                            )
                        }
                    } else {
                        StyledIconButton(
                            onClick = { backStack.add(Screen.Devices) },
                            icon = String(Character.toChars(me.kavishdevar.librepods.presentation.glint.GlintSymbols.HEADPHONES_CHAR)),
                            backdrop = scaffoldBackdrop,
                            contentDescription = "Your devices",
                        )
                    }
                },
                { scaffoldBackdrop ->
                    if (m3eEnabled) {
                        FilledTonalIconButton(
                            onClick = { backStack.add(Screen.AppSettings) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(IconButtonDefaults.mediumContainerSize(IconButtonDefaults.IconButtonWidthOption.Uniform)),

                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "Settings",
                                modifier = Modifier.size(IconButtonDefaults.mediumIconSize)
                            )
                        }
                    } else {
                        StyledIconButton(
                            onClick = { backStack.add(Screen.AppSettings) },
                            icon = "􀍟",
                            backdrop = scaffoldBackdrop,
                            contentDescription = "Settings",
                        )
                    }
                }
            )
        Screen.HeadTracking -> listOf<@Composable (backdrop: LayerBackdrop) -> Unit>(
            { scaffoldBackdrop ->
                if (m3eEnabled) {
                    FilledTonalIconToggleButton(
                        checked = headTrackingActive,
                        onCheckedChange = { if (it) airPodsViewModel.startHeadTracking() else airPodsViewModel.stopHeadTracking() },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(IconButtonDefaults.mediumContainerSize(IconButtonDefaults.IconButtonWidthOption.Uniform)),
                        shape = IconButtonDefaults.mediumRoundShape
                    ) {
                        Icon(
                            imageVector = if (headTrackingActive) MaterialIcons.pause else Icons.Default.PlayArrow,
                            contentDescription = if (headTrackingActive) "Pause head tracking" else "Start head tracking",
                            modifier = Modifier.size(IconButtonDefaults.mediumIconSize)
                        )
                    }
                } else {
                    StyledIconButton(
                        onClick = {
                            if (!headTrackingActive) {
                                airPodsViewModel.startHeadTracking()
                                Log.d("HeadTrackingScreen", "Head tracking started")
                            } else {
                                airPodsViewModel.stopHeadTracking()
                                Log.d("HeadTrackingScreen", "Head tracking stopped")
                            }
                        },
                        icon = if (headTrackingActive) "􀊅" else "􀊃",
                        backdrop = scaffoldBackdrop,
                        contentDescription = if (headTrackingActive) "Pause head tracking" else "Start head tracking",
                    )
                }
            }
        )
        else -> listOf()
    }

    // The tab bar shows on the main pages only (not over a page opened from them, nor during setup).
    val tabsVisible = backStack.size == 1 && currentScreen == Screen.AirPodsSettings
    // Back on the Phone or Island tab goes to the home tab (AirPods) first, then out of the app.
    androidx.activity.compose.BackHandler(enabled = tabsVisible && tab != AppTab.Home) { tab = AppTab.Home }
    val navBottom = androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    StyledScaffold(
        visible = currentScreen.showTopBar,
        title = title,
        showBackButton = backStack.size > 1,
        onNavigateBack = { backStack.removeAt(backStack.lastIndex) },
        actionButtons = actionButtons,
        bottomBar = { backdrop ->
            androidx.compose.animation.AnimatedVisibility(
                visible = tabsVisible,
                enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically { it / 2 },
                exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.slideOutVertically { it / 2 },
            ) {
                GlassTabBar(
                    selected = tab,
                    onSelect = { tab = it },
                    backdrop = backdrop,
                    device = chosenDevice,
                    modifier = Modifier.padding(bottom = navBottom + TAB_BAR_GAP),
                )
            }
        },
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalTabBarSpace provides if (tabsVisible) TAB_BAR_HEIGHT + TAB_BAR_GAP + 8.dp else 0.dp) {
            AppNavGraph(
                showOnboarding = showOnboarding,
                onboardingComplete = onboardingComplete,
                backStack = backStack,
                airPodsViewModel = airPodsViewModel,
                tab = { tab },
                onTab = { tab = it },
            )
        }
    }
}

internal fun encodeScreenKey(screen: Screen): String = when (screen) {
    Screen.Onboarding -> "Onboarding"
    Screen.AirPodsSettings -> "AirPodsSettings"
    Screen.Rename -> "Rename"
    Screen.AppSettings -> "AppSettings"
    Screen.Troubleshooting -> "Troubleshooting"
    Screen.HeadTracking -> "HeadTracking"
    Screen.Accessibility -> "Accessibility"
    Screen.TransparencyCustomization -> "TransparencyCustomization"
    Screen.HearingAid -> "HearingAid"
    Screen.HearingAidAdjustments -> "HearingAidAdjustments"
    Screen.AdaptiveStrength -> "AdaptiveStrength"
    Screen.OpenSourceLicenses -> "OpenSourceLicenses"
    Screen.UpdateHearingTest -> "UpdateHearingTest"
    Screen.VersionInfo -> "VersionInfo"
    Screen.HearingProtection -> "HearingProtection"
    Screen.Purchase -> "Purchase"
    Screen.Equalizer -> "Equalizer"
    is Screen.LongPress -> "LongPress:${screen.bud}"
    is Screen.CallControl -> "CallControl:${screen.action}"
    Screen.MicrophoneSettings -> "MicrophoneSettings"
    Screen.StayConnected -> "StayConnected"
    Screen.GlintLab -> "GlintLab"
    Screen.HeartRate -> "HeartRate"
    Screen.Recorder -> "Recorder"
    Screen.HeartShare -> "HeartShare"
    Screen.HeartHistory -> "HeartHistory"
    is Screen.HeartSession -> "HeartSession:${screen.startMs}"
    Screen.IslandSettings -> "IslandSettings"
    Screen.Devices -> "Devices"
    Screen.Phone -> "Phone"
    Screen.Apps -> "Apps"
    Screen.PhoneProfile -> "PhoneProfile"
}

internal fun decodeScreenKey(raw: String): Screen? = when {
    raw == "Onboarding" -> Screen.Onboarding
    raw == "AirPodsSettings" -> Screen.AirPodsSettings
    raw == "Rename" -> Screen.Rename
    raw == "AppSettings" -> Screen.AppSettings
    raw == "Troubleshooting" -> Screen.Troubleshooting
    raw == "HeadTracking" -> Screen.HeadTracking
    raw == "Accessibility" -> Screen.Accessibility
    raw == "TransparencyCustomization" -> Screen.TransparencyCustomization
    raw == "HearingAid" -> Screen.HearingAid
    raw == "HearingAidAdjustments" -> Screen.HearingAidAdjustments
    raw == "AdaptiveStrength" -> Screen.AdaptiveStrength
    raw == "OpenSourceLicenses" -> Screen.OpenSourceLicenses
    raw == "UpdateHearingTest" -> Screen.UpdateHearingTest
    raw == "VersionInfo" -> Screen.VersionInfo
    raw == "HearingProtection" -> Screen.HearingProtection
    raw == "Purchase" -> Screen.Purchase
    raw == "Equalizer" -> Screen.Equalizer
    raw.startsWith("LongPress:") -> Screen.LongPress(raw.removePrefix("LongPress:"))
    raw.startsWith("CallControl:") -> Screen.CallControl(raw.removePrefix("CallControl:"))
    raw == "MicrophoneSettings" -> Screen.MicrophoneSettings
    raw == "StayConnected" -> Screen.StayConnected
    raw == "GlintLab" -> Screen.GlintLab
    raw == "HeartRate" -> Screen.HeartRate
    raw == "Recorder" -> Screen.Recorder
    raw == "HeartShare" -> Screen.HeartShare
    raw == "HeartHistory" -> Screen.HeartHistory
    raw.startsWith("HeartSession:") -> raw.removePrefix("HeartSession:").toLongOrNull()?.let { Screen.HeartSession(it) }
    raw == "IslandSettings" -> Screen.IslandSettings
    raw == "Devices" -> Screen.Devices
    raw == "Phone" -> Screen.Phone
    raw == "Apps" -> Screen.Apps
    raw == "PhoneProfile" -> Screen.PhoneProfile
    else -> null
}

