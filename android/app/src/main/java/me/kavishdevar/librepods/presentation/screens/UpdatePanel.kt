package me.kavishdevar.librepods.presentation.screens

import android.app.ActivityOptions
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.presentation.components.InfoTip
import me.kavishdevar.librepods.presentation.components.StyledList
import me.kavishdevar.librepods.presentation.components.StyledToggle
import me.kavishdevar.librepods.presentation.glint.GlintColors
import me.kavishdevar.librepods.presentation.glint.RowIconTile
import me.kavishdevar.librepods.presentation.glint.RowIcons
import me.kavishdevar.librepods.presentation.glint.riseIn
import me.kavishdevar.librepods.presentation.theme.glintFontFamily
import me.kavishdevar.librepods.updates.*

@Composable
fun UpdatePanel(health: PermissionHealth? = null, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by Updater.state.collectAsState()
    val prefs = remember { Updater.prefs(context) }
    var channel by remember { mutableStateOf(Updater.channel(context)) }
    var checks by remember { mutableStateOf(prefs.getBoolean("checks", true)) }
    var downloads by remember { mutableStateOf(prefs.getBoolean("download", true)) }
    var options by remember { mutableStateOf(false) }
    var installs by remember { mutableStateOf(prefs.getBoolean("install", false)) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = ink.copy(alpha = 0.62f)
    val card = MaterialTheme.colorScheme.surface
    val subtleFill = ink.copy(alpha = if (dark) 0.09f else 0.05f)

    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { UpdateInstaller.refresh(context); UpdateJob.schedule(context) } }

    Column(modifier.fillMaxWidth().riseIn(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(28.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RowIconTile(RowIcons.CloudDown, ink, dark)
                Column(Modifier.weight(1f)) {
                    Text(
                        "App updates",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = ink),
                    )
                    Text(
                        "Installed build ${BuildConfig.VERSION_CODE} · $channel",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 13.sp, color = muted),
                    )
                }
                val dotColor = when {
                    state.ready -> GlintColors.Green
                    state.available -> GlintColors.Blue
                    else -> ink.copy(alpha = 0.28f)
                }
                Row(
                    Modifier
                        .background(subtleFill, RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(7.dp).background(dotColor, CircleShape))
                    Text(
                        if (channel == "preview") "Preview" else "Stable",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ink),
                    )
                }
                InfoTip(
                    "Signed updates",
                    "pro checks GitHub releases for newer signed builds, verifies the SHA-256 hash and signing certificate before installing, and keeps all your settings and paired devices intact."
                )
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .background(subtleFill, RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    state.message,
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = ink),
                )
                val checkedAt = prefs.getLong("checked", 0L)
                if (checkedAt > 0L) {
                    Text(
                        "Last checked " + android.text.format.DateUtils.getRelativeTimeSpanString(
                            checkedAt,
                            System.currentTimeMillis(),
                            android.text.format.DateUtils.MINUTE_IN_MILLIS,
                        ),
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, color = muted),
                    )
                }
                if (state.busy) {
                    Spacer(Modifier.height(4.dp))
                    val p = state.progress
                    if (p != null) {
                        LinearProgressIndicator(
                            progress = { p.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
                            color = GlintColors.Blue,
                            trackColor = ink.copy(alpha = 0.12f),
                            drawStopIndicator = {},
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
                            color = GlintColors.Blue,
                            trackColor = ink.copy(alpha = 0.12f),
                        )
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !state.busy,
                    shape = RoundedCornerShape(50),
                    onClick = { scope.launch { Updater.check(context) } },
                ) { Text("Check now", fontFamily = glintFontFamily) }

                if (state.available && !state.ready) {
                    Button(
                        enabled = !state.busy,
                        shape = RoundedCornerShape(50),
                        onClick = { scope.launch { Updater.download(context) } },
                    ) { Text("Download", fontFamily = glintFontFamily) }
                }

                if (state.ready && prefs.getInt("session", -1) < 0) {
                    Button(
                        enabled = !state.busy && health != null,
                        shape = RoundedCornerShape(50),
                        onClick = {
                            if (!context.packageManager.canRequestPackageInstalls()) {
                                open(context, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${context.packageName}")))
                            } else {
                                scope.launch { Updater.state.value = state.copy(busy = true); UpdateInstaller.install(context) }
                            }
                        },
                    ) {
                        Text(
                            if (health?.install == true) "Update" else if (health == null) "Checking access…" else "Allow pro updates",
                            fontFamily = glintFontFamily,
                        )
                    }
                }
            }

            if (prefs.getInt("session", -1) >= 0) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        shape = RoundedCornerShape(50),
                        onClick = {
                            // A confirmation Android has waited on for a long time (or lost across restart) is stale: start a fresh install instead.
                            val pendingConfirm = UpdateInstaller.confirmation(context)
                            if (UpdateInstaller.sessionIsStale(context) || pendingConfirm == null) {
                                UpdateInstaller.cancel(context)
                                scope.launch { Updater.state.value = state.copy(busy = true); UpdateInstaller.install(context) }
                                return@OutlinedButton
                            }
                            runCatching {
                                pendingConfirm.send(
                                    context, 0, null, null, null, null,
                                    ActivityOptions.makeBasic().apply {
                                        if (android.os.Build.VERSION.SDK_INT >= 36) {
                                            setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE)
                                        } else if (android.os.Build.VERSION.SDK_INT >= 34) {
                                            @Suppress("DEPRECATION")
                                            setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                                        }
                                    }.toBundle(),
                                )
                            }.onFailure {
                                UpdateInstaller.cancel(context)
                                scope.launch { Updater.state.value = state.copy(busy = true); UpdateInstaller.install(context) }
                            }
                        },
                    ) { Text("Finish installation", fontFamily = glintFontFamily) }
                    TextButton(onClick = { UpdateInstaller.cancel(context) }) {
                        Text("Cancel pending installation", fontFamily = glintFontFamily)
                    }
                }
            }

            val samsung = android.os.Build.MANUFACTURER.equals("samsung", ignoreCase = true)
            var failureDismissed by remember(state) { mutableStateOf(false) }
            val failed = !failureDismissed && remember(state) { prefs.contains("last_failure_status") }
            fun copyDetails() {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("pro update details", UpdateDiagnostics.text(context)))
            }
            if (failed) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, GlintColors.Amber.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                        .background(GlintColors.Amber.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "The last install did not finish",
                        style = TextStyle(fontFamily = glintFontFamily, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ink),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (state.ready) {
                            OutlinedButton(
                                enabled = !state.busy,
                                shape = RoundedCornerShape(50),
                                onClick = { scope.launch { UpdateInstaller.anotherWay(context)?.let { runCatching { context.startActivity(it) } } } },
                            ) { Text("Install another way", fontFamily = glintFontFamily) }
                        }
                        if (samsung) {
                            OutlinedButton(
                                shape = RoundedCornerShape(50),
                                onClick = {
                                    if (!open(context, Intent(Settings.ACTION_SECURITY_SETTINGS))) open(context, Intent(Settings.ACTION_SETTINGS))
                                },
                            ) { Text("Open Security settings", fontFamily = glintFontFamily) }
                        }
                        TextButton(onClick = { copyDetails() }) { Text("Copy details", fontFamily = glintFontFamily) }
                        TextButton(onClick = {
                            UpdateInstaller.clearFailure(context)
                            failureDismissed = true
                        }) { Text("Dismiss", fontFamily = glintFontFamily) }
                    }
                }
            } else if (samsung && state.ready) {
                Text(
                    InstallFailure.AUTO_BLOCKER_HELP,
                    style = TextStyle(fontFamily = glintFontFamily, fontSize = 12.sp, lineHeight = 17.sp, color = muted),
                )
            }
        }

        val automatic = checks && downloads && installs
        fun allowUpdates() = open(
            context,
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${context.packageName}")),
        )
        StyledToggle(
            label = "Automatic updates",
            checked = automatic,
            description = "Download on an unmetered connection. Install while your phone is idle when Android allows it; otherwise you get a notification and one tap on Update finishes it.",
            onCheckedChange = { enabled ->
                installs = enabled
                val edit = prefs.edit().putBoolean("install", enabled)
                if (enabled) {
                    checks = true
                    downloads = true
                    edit.putBoolean("checks", true).putBoolean("download", true)
                }
                edit.apply()
                UpdateJob.schedule(context)
                if (enabled && !context.packageManager.canRequestPackageInstalls()) allowUpdates()
            },
        )
        if (automatic && health?.install == false && !state.ready) {
            OutlinedButton(shape = RoundedCornerShape(50), onClick = { allowUpdates() }) {
                Text("Allow pro updates", fontFamily = glintFontFamily)
            }
        }
        TextButton(onClick = { options = !options }) {
            Text(if (options) "Hide update options" else "Update options", fontFamily = glintFontFamily)
        }
        AnimatedVisibility(
            visible = options,
            enter = fadeIn() + expandVertically(spring(0.85f, 340f)),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StyledList {
                    StyledToggle(
                        label = "Check automatically on Wi-Fi",
                        checked = checks,
                        onCheckedChange = {
                            checks = it
                            if (!it) installs = false
                            prefs.edit().putBoolean("checks", it).putBoolean("install", installs).apply()
                            UpdateJob.schedule(context)
                        },
                    )
                    StyledToggle(
                        label = "Download automatically",
                        checked = downloads,
                        onCheckedChange = {
                            downloads = it
                            if (!it) installs = false
                            prefs.edit().putBoolean("download", it).putBoolean("install", installs).apply()
                        },
                    )
                }
                TextButton(
                    enabled = !state.busy,
                    onClick = {
                        channel = if (channel == "stable") "preview" else "stable"
                        prefs.edit().putString("channel", channel).apply()
                        scope.launch {
                            withContext(Dispatchers.IO) { Updater.apk(context).delete(); Updater.restore(context) }
                            Updater.check(context)
                        }
                    },
                ) {
                    Text(if (channel == "stable") "Use preview releases" else "Use stable releases", fontFamily = glintFontFamily)
                }
            }
        }
    }
}
