package me.kavishdevar.librepods.presentation.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.breathing.*
import me.kavishdevar.librepods.presentation.components.LiquidSegments
import me.kavishdevar.librepods.presentation.components.ListItemOrientation
import me.kavishdevar.librepods.presentation.components.StyledList
import me.kavishdevar.librepods.presentation.components.StyledListItem
import me.kavishdevar.librepods.presentation.components.StyledToggle
import me.kavishdevar.librepods.presentation.glint.GlintColors
import me.kavishdevar.librepods.presentation.glint.RowIconTile
import me.kavishdevar.librepods.presentation.glint.RowIcons
import me.kavishdevar.librepods.presentation.navigation.LocalTabBarSpace
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem

@Composable
fun BreatheScreen(navigateToApps: () -> Unit = {}) {
    val context = LocalContext.current
    val colors = breatheColors()
    val reduced = rememberBreatheReducedMotion()
    val haptics = LocalHapticFeedback.current
    val m3e = LocalDesignSystem.current == DesignSystem.Material
    val prefs = remember { BreathPrefs.prefs(context) }
    var appearance by remember { mutableStateOf(BreathPrefs.options(context)) }
    var selected by remember { mutableStateOf(BreathPrefs.selected(context).size) }
    var allowed by remember { mutableStateOf(BreathAccess.enabled(context)) }
    val connected by BreathAccess.connected.collectAsState()
    val needsAttention by BreathAccess.needsAttention.collectAsState()
    val lastTiming by BreathAccess.lastTiming.collectAsState()
    val decisions by BreathLog.entries.collectAsState()
    val historyVersion by BreathHistory.version.collectAsState()
    val scope = rememberCoroutineScope()
    val nowWall by me.kavishdevar.librepods.presentation.glint.rememberNow(15_000L)
    var resumeTick by remember { mutableIntStateOf(0) }
    var lastPauseAt by remember { mutableStateOf<Long?>(null) }
    var rhythm by remember { mutableStateOf(BreathHistory.Stats()) }
    var topAppNames by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    LaunchedEffect(historyVersion, resumeTick) {
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val wall = BreathAccess.wallClock()
            val s = BreathHistory.stats(context, wall)
            val pm = context.packageManager
            val named = s.topApps.map { (pkg, count) ->
                val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                label to count
            }
            Triple(BreathHistory.lastPause(context, wall), s, named)
        }
        lastPauseAt = loaded.first ?: BreathAccess.gate.lastPauseTime()
        rhythm = loaded.second
        topAppNames = loaded.third
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(prefs, owner) {
        fun refreshPrefs() {
            appearance = BreathPrefs.options(context)
            selected = BreathPrefs.selected(context).size
        }
        fun refreshOnResume() {
            refreshPrefs()
            allowed = BreathAccess.enabled(context)
            resumeTick++
        }
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshPrefs() }
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) { refreshOnResume() }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        owner.lifecycle.addObserver(observer)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener); owner.lifecycle.removeObserver(observer) }
    }
    val ready = selected > 0 && allowed && connected && !needsAttention
    val status = when {
        selected == 0 -> "Start with your apps"
        !allowed -> "One step to connect"
        !connected -> "Waiting for Android"
        needsAttention -> "Breathe needs attention"
        else -> "Ready when you open"
    }
    val topSpacer = if (m3e) 12.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp
    Column(Modifier.fillMaxSize().background(colors.background)
        .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(topSpacer))
        BreathPreviewCard(appearance, reduced, colors, resumeTick)
        // The same stack as the AirPods tab: the picture, one bold line, then a dot with the state.
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("A little space before your apps.", color = colors.ink, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Row(Modifier.clip(RoundedCornerShape(50))
                .then(if (ready) Modifier else Modifier.clickable(role = Role.Button) {
                    if (selected == 0) navigateToApps()
                    else if (!open(context, BreathAccess.settings(context))) open(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }).heightIn(min = 48.dp).padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(if (ready) GlintColors.Green else GlintColors.Amber, CircleShape))
                Text(status, color = colors.secondary, style = MaterialTheme.typography.bodySmall)
                if (!ready) Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = colors.secondary, modifier = Modifier.size(14.dp))
            }
        }
        if (rhythm.weekPauses > 0) {
            BreathRhythmCard(rhythm, topAppNames, colors, onEditApps = navigateToApps)
        }
        Column {
            StyledList(title = "Your everyday pause", modifier = Modifier.animateContentSize(tween(if (reduced) 0 else 180))) {
                StyledListItem(
                    name = if (selected == 0) "Choose apps" else "Edit chosen apps",
                    description = if (selected == 0) "Start with the apps you reach for most."
                        else if (ready) "$selected ${if (selected == 1) "app" else "apps"} · ${secondsLabel(appearance)} · ${appearance.mode.label}"
                        else "$selected ${if (selected == 1) "app" else "apps"} chosen · ${secondsLabel(appearance)} pause",
                    onClick = navigateToApps,
                    orientation = ListItemOrientation.Vertical,
                    leadingContent = { BreatheIcon(RowIcons.Apps, colors) },
                )
                if (!allowed || !connected || needsAttention) {
                    StyledListItem(
                        name = if (allowed) "Check connection" else "Connect Breathe",
                        description = when {
                            !allowed -> "One permission in Android Settings."
                            !connected -> "Access is on. Waiting for Android to connect."
                            else -> "The pause couldn’t appear. Open a chosen app to retry."
                        },
                        onClick = {
                            if (!open(context, BreathAccess.settings(context))) open(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        orientation = ListItemOrientation.Vertical,
                        leadingContent = { BreatheIcon(RowIcons.Accessibility, colors) },
                    )
                }
            }
            if (!allowed || !connected || needsAttention) {
                Spacer(Modifier.height(12.dp))
                BreatheDisclosure("Connection help", colors, reduced) {
                    Text(
                        when {
                            needsAttention ->
                                "Android blocked the pause layer from showing. Open Accessibility settings and toggle pro · Breathe off and back on once, or open a chosen app to retry."
                            allowed && !connected ->
                                "In Android Settings, choose pro · Breathe. On Samsung phones, if access is already on after an update, toggle pro · Breathe off and back on once to reconnect it."
                            else ->
                                "In Android Settings, choose pro · Breathe and allow access. If Android blocks it, open pro’s App info → ⋮ → Allow restricted settings, then return here."
                        },
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))) },
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.accent)) { Text("Open pro’s App info") }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BreatheSectionLabel("Make it yours")
                Text("Saved automatically", color = colors.secondary, style = MaterialTheme.typography.labelSmall)
            }
            fun save(next: BreathOptions) { appearance = next; BreathPrefs.setOptions(context, next) }
            BreatheCard("Colors", "${appearance.chosenPalettes.size} of ${BreathPalette.entries.size}", colors, RowIcons.Sparkle) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val stacked = maxWidth < 340.dp || LocalDensity.current.fontScale > 1.3f
                    FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (stacked) 2 else 3,
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BreathPalette.entries.forEach { palette ->
                            val on = palette in appearance.chosenPalettes
                            PaletteChoice(palette, on, colors, reduced, true, Modifier.weight(1f)) {
                                // At least one colour always stays on.
                                if (on && appearance.chosenPalettes.size == 1) return@PaletteChoice
                                haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                                save(appearance.copy(palettes = if (on) appearance.chosenPalettes.toSet() - palette else appearance.chosenPalettes.toSet() + palette))
                            }
                        }
                    }
                }
                BreatheChoices(PaletteOrder.entries, appearance.paletteOrder, colors, reduced, { it.label }) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn); save(appearance.copy(paletteOrder = it))
                }
                Text(if (appearance.chosenPalettes.size == 1) "Only this color will appear."
                    else if (appearance.paletteOrder == PaletteOrder.Random) "Each pause uses one of your colors at random, never the same one twice in a row."
                    else "Each pause uses the next of your colors, then starts over.", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            BreatheCard("Grayscale phone", appearance.gray.label, colors, RowIcons.Contrast) {
                BreatheChoices(GrayMode.entries, appearance.gray, colors, reduced, { it.label }) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn); save(appearance.copy(gray = it))
                }
                Text("On a grayscale screen colors look alike, so the layer switches to a light-and-dark Mono look. Automatic follows Android's grayscale filter and Samsung Sleep Mode. Choose Always if your phone's grayscale mode is not noticed.",
                    color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            BreatheCard("Length", secondsLabel(appearance), colors, RowIcons.History) {
                var slider by remember(appearance.durationMs) { mutableFloatStateOf(appearance.seconds) }
                Slider(
                    value = slider, onValueChange = { slider = it.roundToInt().toFloat() },
                    valueRange = (BreathOptions.MIN_MS / 1000f)..(BreathOptions.MAX_MS / 1000f), steps = 7,
                    onValueChangeFinished = {
                        if (slider.roundToInt() * 1000L != appearance.durationMs) {
                            haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                            save(appearance.copy(durationMs = slider.roundToInt() * 1000L))
                        }
                    },
                    // iOS's slider: a slim blue track under a white knob that casts a soft shadow.
                    thumb = {
                        Box(Modifier.size(width = 38.dp, height = 24.dp).shadow(4.dp, RoundedCornerShape(50))
                            .background(Color.White, RoundedCornerShape(50)))
                    },
                    track = { state ->
                        SliderDefaults.Track(state, modifier = Modifier.height(6.dp), thumbTrackGapSize = 0.dp, drawStopIndicator = null,
                            drawTick = { _, _ -> }, colors = SliderDefaults.colors(activeTrackColor = colors.accent, inactiveTrackColor = colors.line))
                    },
                    modifier = Modifier.semantics { stateDescription = "${slider.roundToInt()} seconds" },
                )
                Text("The whole run: from the layer covering your app to your app fully back.", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            BreatheCard("Transition", appearance.transition.label, colors, RowIcons.Motion) {
                BreatheChoices(BreathTransition.entries, appearance.transition, colors, reduced, { it.label }) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn); save(appearance.copy(transition = it))
                }
                Text(appearance.transition.note + ".", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            BreatheCard("Words", appearance.words.label, colors, RowIcons.Pencil) {
                BreatheChoices(BreathWords.entries, appearance.words, colors, reduced, { it.label }) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn); save(appearance.copy(words = it))
                }
                if (appearance.words == BreathWords.Custom) {
                    var draft by rememberSaveable(appearance.words) { mutableStateOf(appearance.customText) }
                    LaunchedEffect(appearance.customText) {
                        if (appearance.customText != draft) draft = appearance.customText
                    }
                    TextField(
                        value = draft, onValueChange = { draft = it.take(BreathOptions.CUSTOM_TEXT_MAX); save(appearance.copy(customText = draft)) },
                        singleLine = true, label = { Text("Your words") }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = colors.ink, unfocusedTextColor = colors.ink, cursorColor = colors.accent,
                            focusedContainerColor = colors.ink.copy(alpha = 0.06f), unfocusedContainerColor = colors.ink.copy(alpha = 0.06f),
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            focusedLabelColor = colors.accent, unfocusedLabelColor = colors.secondary,
                        ),
                    )
                }
                Text(when (appearance.words) {
                    BreathWords.Verse -> "Shows the reference only, one steady phrase. The verse's words are never printed."
                    BreathWords.Custom -> "One short line, up to ${BreathOptions.CUSTOM_TEXT_MAX} characters. Empty falls back to the verse reference."
                    else -> "Breathe in, then breathe out."
                }, color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            StyledList {
                StyledToggle("Still color layer", if (reduced) "Reduced motion is on in your settings." else "A steady color, without the sweep.", appearance.still) { save(appearance.copy(still = it)) }
                StyledToggle("Gentle haptics", "A soft tick as you breathe out, and one as it ends.", appearance.haptics) { save(appearance.copy(haptics = it)) }
                StyledToggle("Show app name", "The name of the app you are opening, small, at the bottom.", appearance.showAppName) { save(appearance.copy(showAppName = it)) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BreatheSectionLabel("How often")
            BreatheCard("When to pause", appearance.mode.label, colors, RowIcons.Press) {
                BreatheChoices(PauseMode.entries, appearance.mode, colors, reduced, { it.label }) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    appearance = appearance.copy(mode = it); BreathPrefs.setOptions(context, appearance)
                }
                Text(appearance.mode.note + " You can choose differently for a single app in Choose apps.", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
            BreatheCard("Cooldown", appearance.graceLabel(), colors, RowIcons.Moon) {
                BreatheChoices(BreathOptions.GRACE_CHOICES, appearance.graceMinutes, colors, reduced, { BreathOptions(graceMinutes = it).graceLabel() }) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    appearance = appearance.copy(graceMinutes = it); BreathPrefs.setOptions(context, appearance)
                }
                val activeLast = lastPauseAt ?: BreathAccess.gate.lastPauseTime()
                val currentWall = remember(nowWall, historyVersion, resumeTick) { BreathAccess.wallClock() }
                val remainingMs = if (activeLast != null && appearance.graceMs > 0L && appearance.mode != PauseMode.EveryTime) {
                    val since = currentWall - activeLast
                    if (since in 0 until appearance.graceMs) appearance.graceMs - since else 0L
                } else 0L
                if (remainingMs > 0L && activeLast != null) {
                    val minsLeft = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                    val readyAt = remember(activeLast, appearance.graceMs) {
                        android.text.format.DateFormat.getTimeFormat(context)
                            .format(java.util.Date(activeLast + appearance.graceMs))
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.ink.copy(alpha = 0.06f))
                            .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "Cooling down · $minsLeft min left (until $readyAt)",
                            color = colors.ink,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                BreathAccess.gate.forgetPauses()
                                BreathAccess.gate.reset()
                                lastPauseAt = null
                                scope.launch(Dispatchers.IO) { BreathHistory.clearCooldown(context) }
                            },
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.accent),
                        ) { Text("Ready now", fontWeight = FontWeight.SemiBold) }
                    }
                }
                Text(when {
                    appearance.mode == PauseMode.EveryTime -> "Every time ignores the cooldown and pauses whenever a chosen app comes forward."
                    appearance.graceMinutes == 0 -> "No cooldown: only the rule above decides when a pause opens."
                    appearance.graceMinutes == 15 -> "After a pause opens, Breathe waits 15 minutes before opening again — at most 4 times in an hour."
                    else -> "After a pause opens, Breathe waits ${appearance.graceLabel()} before opening again."
                }, color = colors.secondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        BreatheDisclosure("How Breathe works", colors, reduced) {
            Text("Keep your usual app icons, notifications and links. Breathe adds a ${secondsLabel(appearance)} pause when you open a chosen app${if (appearance.graceMinutes > 0 && appearance.mode != PauseMode.EveryTime) ", then waits ${appearance.graceLabel()} before opening again" else ""}, without changing where it opens. Your app keeps loading underneath.", color = colors.secondary, style = MaterialTheme.typography.bodyMedium)
            Text("Android reports an app after its window starts opening, so a brief glimpse can occur. Home or Back leaves the pause. Websites you installed from Chrome or Samsung Internet never pause.", color = colors.secondary, style = MaterialTheme.typography.bodyMedium)
            lastTiming?.let { Text("Last pause: the layer was attached ${it.reportedToShownMs} ms after Android reported the app, and drew ${it.shownToDrawnMs} ms after that.", color = colors.secondary, style = MaterialTheme.typography.bodySmall) }
            Text("No screen text, messages or typing are read. No Bluetooth connection is needed. Android controls Accessibility access; reconnect here if it is removed.", color = colors.secondary, style = MaterialTheme.typography.bodyMedium)
            Text("Android cannot tell a service like this whether an app was closed or only switched away from, so Breathe uses what it can see: coming from Home or Recents after a moment, or from a notification, counts as opening. Going through another app and back does not.", color = colors.secondary, style = MaterialTheme.typography.bodyMedium)
        }
        BreatheDisclosure("Recent decisions", colors, reduced) {
            if (decisions.isEmpty()) Text("Nothing yet. Open a chosen app and come back: each choice Breathe makes is listed here in plain words.", color = colors.secondary, style = MaterialTheme.typography.bodyMedium)
            else {
                val clock = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US) }
                decisions.take(14).forEach { Text("${clock.format(java.util.Date(it.at))}  ${it.app}: ${it.text}", color = colors.secondary, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Breathe decisions", BreathLog.asText()))
                    }, colors = ButtonDefaults.textButtonColors(contentColor = colors.accent)) { Text("Copy") }
                    TextButton(onClick = { BreathLog.clear() }, colors = ButtonDefaults.textButtonColors(contentColor = colors.accent)) { Text("Clear") }
                }
            }
        }
        Spacer(Modifier.height(LocalTabBarSpace.current + 20.dp))
    }
}

@Composable
private fun BreatheIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, colors: BreatheColors) =
    RowIconTile(icon, colors.ink, colors.surface.luminance() < 0.5f)

@Composable
private fun PaletteChoice(palette: BreathPalette, chosen: Boolean, colors: BreatheColors, reduced: Boolean, stacked: Boolean, modifier: Modifier, choose: () -> Unit) {
    val outline by animateColorAsState(if (chosen) colors.accent else colors.line, tween(if (reduced) 0 else 160), label = "Palette outline")
    val gradient = remember(palette) { Brush.linearGradient(palette.gradientColors.map { Color(it) }) }
    Column(modifier.clip(RoundedCornerShape(18.dp)).border(if (chosen) 2.dp else 1.dp, outline, RoundedCornerShape(18.dp))
        .background(colors.surface).toggleable(chosen, role = Role.Checkbox, onValueChange = { choose() }).padding(8.dp)) {
        // The tick sits on the colour, not beside the name, so long names keep the whole width.
        Box(Modifier.fillMaxWidth().height(if (stacked) 56.dp else 78.dp).clip(RoundedCornerShape(11.dp)).background(gradient)) {
            if (chosen) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Check, null, tint = Color(0xFF0088FF), modifier = Modifier.size(14.dp))
            }
        }
        Text(palette.label, color = colors.ink, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun BreatheDisclosure(title: String, colors: BreatheColors, reduced: Boolean, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(if (reduced) 0 else 160), label = "Help disclosure")
    Column(Modifier.fillMaxWidth().clip(BreatheCardShape).background(colors.surface).animateContentSize(tween(if (reduced) 0 else 180))) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = colors.ink, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Icon(Icons.Default.KeyboardArrowDown, null, tint = colors.secondary, modifier = Modifier.rotate(rotation))
        }
        if (expanded) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

/** On-demand, finite playback. No auto-playing loop or background frame requests. */
@Composable
private fun BreathPreviewCard(appearance: BreathOptions, reduced: Boolean, colors: BreatheColors, resumeTick: Int) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var replay by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    val duration = appearance.durationMs
    // At rest the card shows the moment the color has fully risen, with the first words, not the empty end of the run.
    val rest = (duration * 0.48f).toLong()
    var elapsed by remember(duration) { mutableLongStateOf(rest) }
    var shown by remember(appearance.palettes) { mutableStateOf(appearance.palette) }
    val grayActive by produceState(initialValue = appearance.gray == GrayMode.On, appearance.gray, resumeTick) {
        value = withContext(Dispatchers.IO) { BreathGray.active(context, appearance.gray) }
    }
    val effectivePalette = if (grayActive) BreathPalette.Mono else shown
    val renderer = remember { BreathView(context) }
    SideEffect {
        renderer.options = appearance.copy(palettes = setOf(effectivePalette))
        renderer.saying = appearance.saying
        renderer.destination = "Sample app"
        renderer.systemReduced = reduced
    }
    LaunchedEffect(replay, appearance, reduced, effectivePalette, lifecycle) {
        elapsed = rest
        playing = false
        if (replay == 0 || renderer.motionReduced) return@LaunchedEffect
        var played = false
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!played) {
                played = true; playing = true; elapsed = 0L
                try {
                    val start = withFrameNanos { it }
                    do { elapsed = withFrameNanos { ((it - start) / 1_000_000L).coerceIn(0, duration) } }
                    while (elapsed < duration)
                } finally { elapsed = rest; playing = false }
            }
        }
    }
    Surface(color = colors.surface, shape = BreatheCardShape) {
        Column {
            Canvas(Modifier.fillMaxWidth().height(230.dp).semantics { contentDescription = "${secondsLabel(appearance)} breathing preview. ${appearance.saying.inHead}" }) {
                drawIntoCanvas { canvas ->
                    val w = size.width.toInt()
                    val h = size.height.toInt()
                    if (renderer.width != w || renderer.height != h) {
                        renderer.layout(0, 0, w, h)
                    }
                    renderer.renderAt = elapsed
                    val native = canvas.nativeCanvas
                    val save = native.save()
                    native.clipRect(0f, 0f, size.width, size.height)
                    renderer.renderFrame(native)
                    native.restoreToCount(save)
                }
            }
            LinearProgressIndicator(progress = { if (playing) elapsed / duration.toFloat() else 0f }, modifier = Modifier.fillMaxWidth().height(3.dp).clearAndSetSemantics {}, color = if (playing) colors.ink else colors.line, trackColor = colors.line, drawStopIndicator = {})
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(secondsLabel(appearance), color = colors.ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(if (renderer.motionReduced) "Still, by design" else if (appearance.saying.inHead == appearance.saying.outHead) "One steady phrase" else "Breathe in, then breathe out", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { shown = BreathPalette.pick(appearance.chosenPalettes, appearance.paletteOrder, shown); replay++ }, enabled = !playing, colors = ButtonDefaults.textButtonColors(contentColor = colors.accent, disabledContentColor = colors.secondary)) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (playing) "Playing" else "Replay")
                }
            }
        }
    }
}

private fun secondsLabel(options: BreathOptions) = "${options.seconds.roundToInt()} seconds"
private fun BreathOptions.graceLabel(): String = when (graceMinutes) { 0 -> "Off"; 60 -> "1 hour"; else -> "$graceMinutes min" }

/** A titled card holding one setting, with its picture on the left and its current value on the right. */
@Composable
internal fun BreatheCard(title: String, value: String, colors: BreatheColors,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = colors.surface, shape = BreatheCardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                icon?.let { RowIconTile(it, colors.ink, colors.surface.luminance() < 0.5f) }
                Text(title, color = colors.ink, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(value, color = colors.secondary, style = MaterialTheme.typography.bodyMedium)
            }
            content()
        }
    }
}

/**
 * One radio group. Two or three short answers use the sliding glass selector from the AirPods tab's
 * listening modes; more (or large text) wrap as pills.
 */
@Composable
internal fun <T> BreatheChoices(items: List<T>, chosen: T, colors: BreatheColors, reduced: Boolean, label: (T) -> String, onChoose: (T) -> Unit) {
    val dark = colors.surface.luminance() < 0.5f
    val slides = items.size in 2..3 && chosen in items && LocalDensity.current.fontScale <= 1.15f && items.all { label(it).length <= 13 }
    if (slides) {
        LiquidSegments(
            options = items.map(label), selected = items.indexOf(chosen),
            onSelect = { index -> if (items[index] != chosen) onChoose(items[index]) },
            track = if (dark) Color(0xFF2C2C2E) else Color(0xFFE9E9EE),
            thumb = if (dark) Color(0xBF5C5A5F) else Color.White,
        )
        return
    }
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            val on = item == chosen
            // A touch darker than the accent, so white words on it stay easy to read.
            val fill by animateColorAsState(if (on) lerp(colors.accent, Color.Black, 0.14f) else colors.ink.copy(alpha = 0.07f),
                tween(if (reduced) 0 else 160), label = "Choice fill")
            val rim = Color.White.copy(alpha = if (on) 0.45f else if (dark) 0.16f else 0.8f)
            Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50)).background(fill)
                .border(0.75.dp, Brush.verticalGradient(listOf(rim, Color.Transparent)), RoundedCornerShape(50))
                .selectable(on, role = Role.RadioButton, onClick = { if (!on) onChoose(item) }).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text(label(item), color = if (on) Color.White else colors.ink, style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

/** Calm 7-day summary of moments of space taken — informational only, with no streaks or guilt. */
@Composable
private fun BreathRhythmCard(
    rhythm: BreathHistory.Stats,
    topApps: List<Pair<String, Int>>,
    colors: BreatheColors,
    onEditApps: () -> Unit = {},
) {
    val peak = rhythm.dailyCounts.maxOrNull()?.coerceAtLeast(1) ?: 1
    val todayLine = if (rhythm.todayPauses > 0) {
        val word = if (rhythm.todayPauses == 1) "pause" else "pauses"
        val awayPart = if (rhythm.todaySteppedAway > 0) {
            val times = if (rhythm.todaySteppedAway == 1) "time" else "times"
            " · ${rhythm.todaySteppedAway} $times stepped away"
        } else ""
        "${rhythm.todayPauses} $word today · ${rhythm.todaySeconds}s of space$awayPart"
    } else if (rhythm.weekSteppedAway > 0) {
        val times = if (rhythm.weekSteppedAway == 1) "time" else "times"
        "Quiet so far today · ${rhythm.weekSteppedAway} $times stepped away this week"
    } else {
        "Quiet so far today"
    }
    val dayLetters = remember {
        val today = java.time.LocalDate.now()
        (6L downTo 0L).map { offset ->
            today.minusDays(offset).dayOfWeek
                .getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault())
        }
    }
    Surface(color = colors.surface, shape = BreatheCardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Your rhythm", color = colors.ink, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("${rhythm.weekPauses} this week", color = colors.secondary, style = MaterialTheme.typography.labelLarge)
            }
            Text(todayLine, color = colors.ink, style = MaterialTheme.typography.bodyMedium)
            Column(
                Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = "Last 7 days: ${rhythm.weekPauses} pauses"
                },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().height(38.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    rhythm.dailyCounts.forEachIndexed { index, count ->
                        val isToday = index == rhythm.dailyCounts.lastIndex
                        val fraction = if (count <= 0) 0f else (count.toFloat() / peak.toFloat()).coerceIn(0.18f, 1f)
                        val barHeight = if (count <= 0) 5.dp else (36f * fraction).dp.coerceAtLeast(8.dp)
                        val barColor = when {
                            count <= 0 -> colors.line
                            isToday -> colors.accent
                            else -> colors.accent.copy(alpha = 0.45f)
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .height(barHeight)
                                .clip(RoundedCornerShape(50))
                                .background(barColor)
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    dayLetters.forEachIndexed { index, letter ->
                        val isToday = index == dayLetters.lastIndex
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(
                                letter,
                                color = if (isToday) colors.ink else colors.secondary,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
            if (topApps.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onEditApps)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Most often: " + topApps.joinToString(" · ") { (name, count) -> "$name ($count)" },
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, "Edit app rules", tint = colors.secondary, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

