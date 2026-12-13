package me.kavishdevar.librepods.presentation.screens

import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.presentation.components.FreezeBanner
import me.kavishdevar.librepods.presentation.components.InfoTip
import me.kavishdevar.librepods.presentation.components.LiquidSegments
import me.kavishdevar.librepods.presentation.components.StyledList
import me.kavishdevar.librepods.presentation.components.StyledToggle
import me.kavishdevar.librepods.presentation.glint.BatteryRing
import me.kavishdevar.librepods.presentation.glint.CapsuleShape
import me.kavishdevar.librepods.presentation.glint.GlassTier
import me.kavishdevar.librepods.presentation.glint.GlintColors
import me.kavishdevar.librepods.presentation.glint.GlintComfort
import me.kavishdevar.librepods.presentation.glint.RowIconTile
import me.kavishdevar.librepods.presentation.glint.RowIcons
import me.kavishdevar.librepods.presentation.glint.WhileShown
import me.kavishdevar.librepods.presentation.glint.drawStudio
import me.kavishdevar.librepods.presentation.glint.glintGlass
import me.kavishdevar.librepods.presentation.glint.pressable
import me.kavishdevar.librepods.presentation.glint.rememberNow
import me.kavishdevar.librepods.presentation.glint.riseIn
import me.kavishdevar.librepods.presentation.navigation.LocalTabBarSpace
import me.kavishdevar.librepods.presentation.overlays.*
import me.kavishdevar.librepods.presentation.theme.glintFontFamily
import me.kavishdevar.librepods.services.*

@Composable
fun PhoneScreen(
    navigateToIsland: () -> Unit = {},
    navigateToHeadphones: (() -> Unit)? = null,
    navigateToApps: () -> Unit = {},
) {
    val context = LocalContext.current
    var permissionsRevision by remember { mutableIntStateOf(0) }
    val health by rememberPermissionHealth(permissionsRevision)
    val notes = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { permissionsRevision++ }
    val prefs = remember { IslandPrefs.prefs(context) }
    val scope = rememberCoroutineScope()
    var popupOptions by rememberSaveable { mutableStateOf(false) }
    var master by remember { mutableStateOf(prefs.getBoolean(IslandPrefs.PREF_MASTER, true)) }
    var caseCard by remember { mutableStateOf(prefs.getBoolean(SmartAudioRules.PREF_CASE_POPUP, true)) }
    var nextAlarm by remember { mutableStateOf<PhoneControls.NextAlarm?>(null) }

    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var attached = false
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                if (!attached) {
                    attached = true
                    PhoneStatus.attach(context)
                    PhoneControls.watchTorch(context)
                    PhoneControls.watchRinger(context)
                }
                scope.launch {
                    nextAlarm = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        PhoneControls.nextAlarm(context)
                    }
                }
            }
            override fun onPause(owner: androidx.lifecycle.LifecycleOwner) {
                if (attached) {
                    attached = false
                    PhoneStatus.detach(context)
                    PhoneControls.stopWatchingTorch(context)
                    PhoneControls.stopWatchingRinger(context)
                }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            if (attached) {
                attached = false
                PhoneStatus.detach(context)
                PhoneControls.stopWatchingTorch(context)
                PhoneControls.stopWatchingRinger(context)
            }
        }
    }
    WhileShown(Unit) {
        while (true) {
            nextAlarm = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                PhoneControls.nextAlarm(context)
            }
            delay(30_000L)
        }
    }

    val battery by PhoneStatus.state.collectAsState()
    val torch by PhoneControls.torch.collectAsState()
    val torchLevel by PhoneControls.torchLevel.collectAsState()
    val torchMaxLevel by PhoneControls.torchMaxLevel.collectAsState()
    val ringer by PhoneControls.ringer.collectAsState()
    val timer by IslandTimer.state.collectAsState()
    val powerPlan by PowerPlan.level.collectAsState()
    val nowWall by rememberNow(30_000L)
    val canPostLiveUpdates = health?.liveUpdates ?: true

    val m3e = me.kavishdevar.librepods.presentation.theme.LocalDesignSystem.current == me.kavishdevar.librepods.presentation.theme.DesignSystem.Material
    val topSpace = if (m3e) 0.dp else (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp - 16.dp).coerceAtLeast(0.dp)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = ink.copy(alpha = 0.62f)
    val card = MaterialTheme.colorScheme.surface

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(topSpace))
        FreezeBanner()

        ThisPhoneHero(
            battery = battery,
            torch = torch,
            torchLevel = torchLevel,
            torchMaxLevel = torchMaxLevel,
            ringer = ringer,
            powerPlan = powerPlan,
            nextAlarm = nextAlarm,
            nowWall = nowWall,
            dark = dark,
            ink = ink,
            muted = muted,
        )

        PhoneTimerCard(
            timer = timer,
            canPostLiveUpdates = canPostLiveUpdates,
            dark = dark,
            card = card,
            ink = ink,
            muted = muted,
        )

        UpdatePanel(health)

        HeadphonePopupsSection(
            prefs = prefs,
            health = health,
            master = master,
            onMasterChange = {
                master = it
                prefs.edit().putBoolean(IslandPrefs.PREF_MASTER, it).apply()
                if (!it) GlintOverlays.dismissAll()
            },
            caseCard = caseCard,
            onCaseCardChange = {
                caseCard = it
                prefs.edit().putBoolean(SmartAudioRules.PREF_CASE_POPUP, it).apply()
            },
            popupOptions = popupOptions,
            onToggleOptions = { popupOptions = !popupOptions },
            onRequestNotifications = { notes.launch(android.Manifest.permission.POST_NOTIFICATIONS) },
            dark = dark,
            card = card,
            ink = ink,
            muted = muted,
        )

        Spacer(Modifier.height(maxOf(LocalTabBarSpace.current, navBottom) + 36.dp))
    }
}

@Composable
private fun ThisPhoneHero(
    battery: PhoneStatus.Info,
    torch: Boolean,
    torchLevel: Int,
    torchMaxLevel: Int,
    ringer: PhoneControls.Ring,
    powerPlan: PowerPlan.Level,
    nextAlarm: PhoneControls.NextAlarm?,
    nowWall: Long,
    dark: Boolean,
    ink: Color,
    muted: Color,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val solid = me.kavishdevar.librepods.presentation.glint.rememberReduceTransparency()
    var hasTorch by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        hasTorch = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            PhoneControls.hasTorch(context)
        }
    }
    val backdrop = rememberLayerBackdrop()
    val heroInk = if (dark) Color.White else Color.Black
    val heroMuted = heroInk.copy(alpha = 0.62f)
    var controlHint by remember { mutableStateOf<String?>(null) }
    var showSoundSettings by remember { mutableStateOf(false) }
    LaunchedEffect(controlHint) {
        if (controlHint != null) {
            delay(4_500L)
            controlHint = null
            showSoundSettings = false
        }
    }
    val phoneHeading = remember {
        PhoneProfile.detected.takeIf { it != PhoneProfile.Phone.Other }?.label ?: "This phone"
    }

    Box(Modifier.fillMaxWidth().riseIn().clip(RoundedCornerShape(32.dp))) {
        Canvas(Modifier.matchParentSize().layerBackdrop(backdrop)) {
            drawStudio(dark, keyY = 0.16f, glowY = 1.55f)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.size(92.dp), contentAlignment = Alignment.Center) {
                    BatteryRing(
                        level = if (battery.known) battery.level else null,
                        charging = battery.activelyCharging,
                        size = 92.dp,
                        stroke = 5.5.dp,
                        track = heroInk.copy(alpha = if (dark) 0.14f else 0.09f),
                        showLabel = false,
                        centerBolt = false,
                    )
                    Box(
                        Modifier
                            .size(68.dp)
                            .glintGlass(
                                backdrop, dark, solid, CircleShape, GlassTier.Floating,
                                tint = if (dark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.42f),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (battery.known) "${battery.level}%" else "–",
                            style = TextStyle(
                                fontFamily = glintFontFamily,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = heroInk,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                }

                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        phoneHeading,
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = heroInk),
                    )
                    if (battery.known) {
                        val statusText = when (battery.chargeState) {
                            PhoneStatus.ChargeState.ProtectedHold -> "Holding at ${battery.level}% · Battery protection"
                            PhoneStatus.ChargeState.Paused -> "Plugged in · charging paused"
                            PhoneStatus.ChargeState.Full -> "Fully charged"
                            PhoneStatus.ChargeState.Charging -> "${battery.level}% battery · charging"
                            PhoneStatus.ChargeState.Unplugged -> "${battery.level}% battery"
                        }
                        Text(
                            statusText,
                            style = TextStyle(fontFamily = glintFontFamily, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = heroMuted),
                        )
                    } else {
                        Text(
                            "Reading phone status…",
                            style = TextStyle(fontFamily = glintFontFamily, fontSize = 14.sp, color = heroMuted),
                        )
                    }
                    val badges = buildList {
                        if (battery.charging && battery.source != PhoneStatus.PowerSource.None) {
                            val etaText = battery.chargeTimeRemainingMs?.let { "~${PhoneRules.length(it)} left" }
                            add(if (etaText != null) "${battery.source.label} · $etaText" else battery.source.label)
                        }
                        battery.temperatureC?.let { add("${it}°C") }
                        add(
                            when (powerPlan) {
                                PowerPlan.Level.Full -> "Full pace"
                                PowerPlan.Level.Balanced -> "Balanced"
                                PowerPlan.Level.Saver -> "Battery saver"
                            }
                        )
                    }
                    if (badges.isNotEmpty()) {
                        Text(
                            badges.joinToString(" · "),
                            style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = heroMuted.copy(alpha = 0.85f)),
                        )
                    }
                }
            }

            if (nextAlarm != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .glintGlass(
                            backdrop, dark, solid, CapsuleShape, GlassTier.Inline,
                            tint = if (dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.46f),
                        )
                        .clip(CapsuleShape)
                        .pressable { PhoneControls.openAlarm(context, nextAlarm) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Image(
                        RowIcons.Bell,
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(GlintColors.Amber),
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        "Next alarm · ${PhoneRules.alarmWords(nextAlarm.triggerAtMs, nowWall)}",
                        modifier = Modifier.weight(1f),
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = heroInk),
                    )
                    Text("›", style = TextStyle(fontFamily = glintFontFamily, fontSize = 18.sp, color = heroMuted))
                }
            }

            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val torchTint = if (torch) GlintColors.Amber.copy(alpha = if (dark) 0.24f else 0.28f)
                else if (dark) Color.White.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.52f)
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .glintGlass(backdrop, dark, solid, RoundedCornerShape(22.dp), GlassTier.Inline, tint = torchTint)
                        .clip(RoundedCornerShape(22.dp))
                        .semantics { role = Role.Button }
                        .then(
                            if (hasTorch) Modifier.pressable {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                if (!PhoneControls.toggleTorch(context)) {
                                    showSoundSettings = false
                                    controlHint = "Flashlight unavailable while the camera is in use"
                                }
                            } else Modifier
                        )
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Canvas(Modifier.size(22.dp)) {
                            drawTorch(center, size.minDimension, if (torch) GlintColors.Amber else heroInk.copy(alpha = if (hasTorch) 0.88f else 0.4f))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (torch) "Torch off" else "Torch on",
                                style = TextStyle(fontFamily = glintFontFamily, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = heroInk),
                            )
                            Text(
                                when {
                                    !hasTorch -> "No flash"
                                    torch && torchMaxLevel > 1 -> "Level $torchLevel of $torchMaxLevel"
                                    torch -> "Flashlight lit"
                                    else -> "Flashlight"
                                },
                                style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = heroMuted),
                            )
                        }
                    }
                }

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .glintGlass(
                            backdrop, dark, solid, RoundedCornerShape(22.dp), GlassTier.Inline,
                            tint = if (dark) Color.White.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.52f),
                        )
                        .clip(RoundedCornerShape(22.dp))
                        .semantics { role = Role.Button }
                        .pressable {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            if (PhoneControls.toggleRing(context) == null) {
                                showSoundSettings = true
                                controlHint = "Turn off Do Not Disturb to change ringer mode"
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(
                            RowIcons.Speaker,
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(if (ringer == PhoneControls.Ring.Sound) GlintColors.Blue else heroInk.copy(alpha = 0.85f)),
                            modifier = Modifier.size(22.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Sound / vibrate",
                                style = TextStyle(fontFamily = glintFontFamily, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = heroInk),
                            )
                            Text(
                                when (ringer) {
                                    PhoneControls.Ring.Sound -> "Sound on"
                                    PhoneControls.Ring.Vibrate -> "Vibrate"
                                    PhoneControls.Ring.Silent -> "Silent"
                                },
                                style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = heroMuted),
                            )
                        }
                    }
                }
            }

            // Multi-level flashlight brightness bar (e.g. 5 levels on Samsung Galaxy S26 FE).
            AnimatedVisibility(
                visible = torch && torchMaxLevel > 1,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .glintGlass(
                            backdrop, dark, solid, CapsuleShape, GlassTier.Inline,
                            tint = GlintColors.Amber.copy(alpha = if (dark) 0.14f else 0.18f),
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "Brightness",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = heroMuted),
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    val steps = torchMaxLevel.coerceAtMost(5)
                    for (step in 1..steps) {
                        val levelValue = if (torchMaxLevel <= 5) step
                            else ((step - 1) * (torchMaxLevel - 1) / (steps - 1) + 1).coerceIn(1, torchMaxLevel)
                        val active = torchLevel >= levelValue
                        Box(
                            Modifier
                                .weight(1f)
                                .height(30.dp)
                                .clip(CapsuleShape)
                                .background(
                                    if (active) GlintColors.Amber else heroInk.copy(alpha = if (dark) 0.14f else 0.10f)
                                )
                                .clickable(role = Role.Button) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    if (!PhoneControls.setTorchLevel(context, levelValue)) {
                                        showSoundSettings = false
                                        controlHint = "Flashlight unavailable while the camera is in use"
                                    }
                                }
                                .semantics { contentDescription = "Torch brightness level $step of $steps" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "$step",
                                style = TextStyle(
                                    fontFamily = glintFontFamily,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) Color.Black else heroInk,
                                ),
                            )
                        }
                    }
                }
            }

            controlHint?.let { msg ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        msg,
                        modifier = Modifier.weight(1f),
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = GlintColors.Amber),
                    )
                    if (showSoundSettings) {
                        Box(
                            Modifier
                                .clip(CapsuleShape)
                                .background(heroInk.copy(alpha = if (dark) 0.14f else 0.08f))
                                .clickable(role = Role.Button) {
                                    open(context, Intent(Settings.ACTION_SOUND_SETTINGS))
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(
                                "Sound settings",
                                style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = heroInk),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneTimerCard(
    timer: IslandTimer.State?,
    canPostLiveUpdates: Boolean,
    dark: Boolean,
    card: Color,
    ink: Color,
    muted: Color,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val subtleFill = ink.copy(alpha = if (dark) 0.09f else 0.05f)
    var customMinutes by rememberSaveable { mutableIntStateOf(20) }
    var selectedMode by rememberSaveable { mutableStateOf(IslandTimer.Mode.Ring) }
    val isSleepSelected = selectedMode == IslandTimer.Mode.PauseMedia

    Column(
        Modifier
            .fillMaxWidth()
            .riseIn()
            .background(card, RoundedCornerShape(28.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(32.dp).background(GlintColors.Amber.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(18.dp)) { drawStopwatch(center, size.minDimension, GlintColors.Amber) }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (timer?.mode == IslandTimer.Mode.PauseMedia || (timer == null && isSleepSelected)) "Sleep timer" else "Timer",
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = ink),
                )
                Text(
                    when {
                        timer == null && isSleepSelected -> "Quietly pauses music or podcasts when done"
                        timer == null -> "Counts down in your status bar and rings on time"
                        timer.ringing -> "Ringing now"
                        timer.paused -> "Paused"
                        timer.mode == IslandTimer.Mode.PauseMedia -> "Pauses media when done"
                        canPostLiveUpdates -> "Live in your status bar & Now Bar"
                        else -> "Running in your status bar"
                    },
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = muted),
                )
            }
            InfoTip(
                "Phone timer",
                "Uses Android's exact wakeup alarm, so it finishes on time with the screen off or pro closed. Choose Ring for an alarm, or Pause media for a quiet sleep timer that stops music without waking you."
            )
        }

        if (!canPostLiveUpdates) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(subtleFill, RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Allow live updates so running timers show in One UI’s Now Bar.",
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = muted),
                )
                TextButton(
                    onClick = { open(context, PermissionHealth.liveUpdatesSettingsIntent(context)) },
                ) { Text("Allow", fontFamily = glintFontFamily, fontWeight = FontWeight.SemiBold) }
            }
        }

        if (timer == null) {
            LiquidSegments(
                options = listOf("Ring", "Pause media"),
                selected = if (isSleepSelected) 1 else 0,
                onSelect = { idx ->
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    selectedMode = if (idx == 1) IslandTimer.Mode.PauseMedia else IslandTimer.Mode.Ring
                },
            )

            Button(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    val primaryMins = if (isSleepSelected) 15 else 5
                    IslandTimer.start(context, primaryMins * 60_000L, mode = selectedMode)
                },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = GlintColors.Amber, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    if (isSleepSelected) "15 minute sleep timer" else "5 minute timer",
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                )
            }

            val presets = if (isSleepSelected) listOf(5, 10, 30, 45, 60) else listOf(1, 3, 10, 15, 30)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (mins in presets) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(subtleFill)
                            .clickable(role = Role.Button) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                IslandTimer.start(context, mins * 60_000L, mode = selectedMode)
                            }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "$mins min",
                            style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ink),
                        )
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(subtleFill, RoundedCornerShape(18.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Custom",
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 14.sp, color = muted),
                )
                TimerStepperButton("−", "Shorter timer", ink, dark) {
                    customMinutes = (customMinutes - if (customMinutes > 15) 5 else 1).coerceAtLeast(1)
                }
                Text(
                    "$customMinutes min",
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = ink, fontFeatureSettings = "tnum"),
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                TimerStepperButton("+", "Longer timer", ink, dark) {
                    customMinutes = (customMinutes + if (customMinutes >= 15) 5 else 1).coerceAtMost(120)
                }
                TextButton(
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        IslandTimer.start(context, customMinutes * 60_000L, mode = selectedMode)
                    },
                ) {
                    Text("Start", style = TextStyle(fontFamily = glintFontFamily, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = GlintColors.Amber))
                }
            }
            return
        }

        var nowElapsed by remember(timer) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        var left by remember(timer) { mutableLongStateOf(TimerRules.left(timer, nowElapsed)) }
        if (timer.running) {
            WhileShown(timer) {
                do {
                    nowElapsed = SystemClock.elapsedRealtime()
                    left = TimerRules.left(timer, nowElapsed)
                    if (left > 0) delay((left - 1) % 1000 + 1)
                } while (left > 0)
            }
        }
        val progress = if (timer.ringing) 1f else TimerRules.progress(timer, nowElapsed)

        Row(
            Modifier
                .fillMaxWidth()
                .background(subtleFill, RoundedCornerShape(22.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(64.dp)) {
                    val sw = 5.5.dp.toPx()
                    val inset = sw / 2f
                    val arc = Size(size.width - sw, size.height - sw)
                    drawArc(ink.copy(alpha = 0.12f), 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(sw))
                    drawArc(
                        GlintColors.Amber,
                        -90f,
                        360f * (1f - progress).coerceIn(0.02f, 1f),
                        false,
                        Offset(inset, inset),
                        arc,
                        style = Stroke(sw, cap = StrokeCap.Round),
                    )
                }
                Text(
                    if (timer.ringing) "0:00" else TimerRules.short(left),
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = ink, fontFeatureSettings = "tnum"),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    when {
                        timer.ringing -> "Timer done"
                        timer.paused -> "Paused · ${TimerRules.format(left)}"
                        timer.mode == IslandTimer.Mode.PauseMedia -> "Sleep · ${TimerRules.format(left)}"
                        else -> "Timer · ${TimerRules.format(left)}"
                    },
                    style = TextStyle(
                        fontFamily = glintFontFamily,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (timer.ringing) GlintColors.Amber else ink,
                        fontFeatureSettings = "tnum",
                    ),
                )
                Text(
                    "Set for ${TimerRules.format(timer.total)}",
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, color = muted),
                )
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!timer.ringing) {
                OutlinedButton(
                    shape = RoundedCornerShape(50),
                    onClick = { if (timer.paused) IslandTimer.resume(context) else IslandTimer.pause(context) },
                ) { Text(if (timer.paused) "Resume" else "Pause", fontFamily = glintFontFamily) }
            }
            OutlinedButton(
                shape = RoundedCornerShape(50),
                onClick = { IslandTimer.addMinute(context) },
            ) { Text("+1 minute", fontFamily = glintFontFamily) }
            OutlinedButton(
                shape = RoundedCornerShape(50),
                onClick = { IslandTimer.addMinutes(context, 5) },
            ) { Text("+5 min", fontFamily = glintFontFamily) }
            OutlinedButton(
                shape = RoundedCornerShape(50),
                onClick = { IslandTimer.cancel(context) },
            ) { Text(if (timer.ringing) "Stop" else "Cancel timer", fontFamily = glintFontFamily) }
        }
    }
}

@Composable
private fun TimerStepperButton(symbol: String, description: String, ink: Color, dark: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(ink.copy(alpha = if (dark) 0.12f else 0.07f))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, style = TextStyle(fontFamily = glintFontFamily, fontSize = 18.sp, fontWeight = FontWeight.Medium, color = ink))
    }
}

@Composable
private fun HeadphonePopupsSection(
    prefs: android.content.SharedPreferences,
    health: PermissionHealth?,
    master: Boolean,
    onMasterChange: (Boolean) -> Unit,
    caseCard: Boolean,
    onCaseCardChange: (Boolean) -> Unit,
    popupOptions: Boolean,
    onToggleOptions: () -> Unit,
    onRequestNotifications: () -> Unit,
    dark: Boolean,
    card: Color,
    ink: Color,
    muted: Color,
) {
    val context = LocalContext.current
    var iphoneLook by remember { mutableStateOf(prefs.getBoolean(IslandPrefs.PREF_IPHONE_LOOK, true)) }
    var edge by remember { mutableIntStateOf(prefs.getInt(IslandPrefs.PREF_EDGE, IslandSpec.Edge.KeyLine.ordinal)) }
    var motion by remember { mutableIntStateOf(prefs.getInt(IslandPrefs.PREF_MOTION, IslandMotion.Feel.Smooth.ordinal)) }
    var duration by remember { mutableIntStateOf(prefs.getInt(IslandPrefs.PREF_DURATION, IslandPrefs.Duration.Normal.ordinal)) }
    var songNames by remember { mutableStateOf(prefs.getBoolean(IslandPrefs.PREF_SONG_NAMES, true)) }
    var musicBar by remember { mutableStateOf(prefs.getBoolean(IslandPrefs.PREF_MUSIC_BAR, false)) }
    var haptics by remember { mutableStateOf(prefs.getBoolean(IslandPrefs.PREF_HAPTICS, true)) }

    Column(Modifier.fillMaxWidth().riseIn(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                "Headphone pop-ups",
                style = TextStyle(fontFamily = glintFontFamily, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = ink),
            )
            Text(
                "Brief connection, music and headphone events. Nothing stays around the camera.",
                style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, lineHeight = 18.sp, color = muted),
            )
        }

        StyledList {
            StyledToggle(
                label = "Temporary pop-ups",
                description = "Top pill for AirPods, Beats, music and timers",
                checked = master,
                onCheckedChange = onMasterChange,
            )
            StyledToggle(
                label = "Card when the case opens",
                description = "Bottom sheet with your AirPods and case battery",
                checked = caseCard,
                onCheckedChange = onCaseCardChange,
            )
        }

        if (health?.overlays == false || health?.music == false || health?.notifications == false) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(card, RoundedCornerShape(24.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (health.overlays == false) {
                    Text(
                        "Allow pop-ups over other apps. Breathe pauses work without this access.",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, lineHeight = 18.sp, color = ink),
                    )
                    OutlinedButton(
                        shape = RoundedCornerShape(50),
                        onClick = { open(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}"))) },
                    ) { Text("Allow pop-ups", fontFamily = glintFontFamily) }
                }
                if (health.music == false) {
                    Text(
                        "Optional notification access gives music pop-ups song names and media controls.",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, lineHeight = 18.sp, color = ink),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(
                            shape = RoundedCornerShape(50),
                            onClick = { open(context, NowPlaying.accessSettingsIntent(context)) },
                        ) { Text("Allow music controls", fontFamily = glintFontFamily) }
                        TextButton(onClick = { open(context, NowPlaying.appInfoIntent(context)) }) {
                            Text("pro’s App info", fontFamily = glintFontFamily)
                        }
                    }
                    Text(
                        "If Android blocks this switch, open pro’s App info and allow restricted settings first.",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = muted),
                    )
                }
                if (health.notifications == false) {
                    Text(
                        "Notifications let pro tell you when an update needs confirmation.",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = muted),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(shape = RoundedCornerShape(50), onClick = onRequestNotifications) {
                            Text("Allow notifications", fontFamily = glintFontFamily)
                        }
                        TextButton(
                            onClick = { open(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) },
                        ) { Text("Notification settings", fontFamily = glintFontFamily) }
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onToggleOptions) {
                Text(if (popupOptions) "Hide pop-up options" else "Pop-up options", fontFamily = glintFontFamily)
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(
                shape = RoundedCornerShape(50),
                onClick = { GlintOverlays.showIsland(context, IslandEvent.Connected) },
            ) { Text("Try a pop-up", fontFamily = glintFontFamily) }
        }

        AnimatedVisibility(
            visible = popupOptions,
            enter = fadeIn() + expandVertically(spring(0.85f, 340f)),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val segTrack = ink.copy(alpha = if (dark) 0.07f else 0.05f)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(card, RoundedCornerShape(28.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Look & motion",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = ink),
                    )
                    PopupSegmentRow("Style", listOf("iPhone", "Glass"), if (iphoneLook) 0 else 1, segTrack, muted) {
                        iphoneLook = it == 0
                        prefs.edit().putBoolean(IslandPrefs.PREF_IPHONE_LOOK, iphoneLook).apply()
                    }
                    PopupSegmentRow("Edge", listOf("Key line", "Liquid Glass"), edge.coerceIn(0, 1), segTrack, muted) {
                        edge = it
                        prefs.edit().putInt(IslandPrefs.PREF_EDGE, it).apply()
                    }
                    PopupSegmentRow("Motion", IslandMotion.Feel.entries.map { it.label }, motion.coerceIn(0, IslandMotion.Feel.entries.lastIndex), segTrack, muted) {
                        motion = it
                        prefs.edit().putInt(IslandPrefs.PREF_MOTION, it).apply()
                    }
                    PopupSegmentRow("How long", IslandPrefs.Duration.entries.map { it.label }, duration.coerceIn(0, IslandPrefs.Duration.entries.lastIndex), segTrack, muted) {
                        duration = it
                        prefs.edit().putInt(IslandPrefs.PREF_DURATION, it).apply()
                    }
                    OutlinedButton(
                        shape = RoundedCornerShape(50),
                        onClick = { GlintOverlays.showIsland(context, IslandEvent.Music, expand = true) },
                    ) { Text("Preview music pop-up", fontFamily = glintFontFamily) }
                }

                StyledList(title = "Music & feel") {
                    StyledToggle(
                        label = "Show song names",
                        description = "Title, artist and cover from the playing app",
                        checked = songNames,
                        onCheckedChange = {
                            songNames = it
                            prefs.edit().putBoolean(IslandPrefs.PREF_SONG_NAMES, it).apply()
                            NowPlaying.attach(context)
                        },
                    )
                    StyledToggle(
                        label = "Song progress bar",
                        description = "Elapsed time and seek bar inside the opened music pop-up",
                        checked = musicBar,
                        onCheckedChange = {
                            musicBar = it
                            prefs.edit().putBoolean(IslandPrefs.PREF_MUSIC_BAR, it).apply()
                        },
                    )
                    StyledToggle(
                        label = "Pop-up haptics",
                        description = "Light touch feedback on pop-up buttons",
                        checked = haptics,
                        onCheckedChange = {
                            haptics = it
                            prefs.edit().putBoolean(IslandPrefs.PREF_HAPTICS, it).apply()
                        },
                    )
                }

                StyledList(title = "Pops up when") {
                    IslandPrefs.Trigger.entries.forEach { trigger ->
                        var on by remember(trigger) { mutableStateOf(prefs.getBoolean(trigger.key, trigger.default)) }
                        StyledToggle(
                            label = trigger.label,
                            description = trigger.description,
                            checked = on,
                            onCheckedChange = {
                                on = it
                                prefs.edit().putBoolean(trigger.key, it).apply()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PopupSegmentRow(
    label: String,
    options: List<String>,
    selected: Int,
    track: Color,
    muted: Color,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = muted))
        LiquidSegments(options = options, selected = selected, onSelect = onSelect, track = track)
    }
}
