/*
    Glint, a fork of LibrePods - AirPods liberated from Apple's ecosystem
    Copyright (C) 2026 Glint contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.presentation.screens

import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.breathing.AppRule
import me.kavishdevar.librepods.breathing.BreathAccessService
import me.kavishdevar.librepods.breathing.BreathOptions
import me.kavishdevar.librepods.breathing.BreathPrefs
import me.kavishdevar.librepods.breathing.PauseMode
import me.kavishdevar.librepods.breathing.BreathWebApps
import kotlin.math.roundToInt
import android.content.pm.ApplicationInfo
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem
import me.kavishdevar.librepods.services.SoundSource

/** Broad Play/Android category so distracting groups (Social, Video, News, Games) are one tap to filter. */
enum class AppCategory(val label: String) {
    Social("Social"),
    Video("Video"),
    News("News"),
    Games("Games"),
    Other("Other"),
}

internal fun appCategoryOf(androidCategory: Int): AppCategory = when (androidCategory) {
    ApplicationInfo.CATEGORY_SOCIAL -> AppCategory.Social
    ApplicationInfo.CATEGORY_VIDEO -> AppCategory.Video
    ApplicationInfo.CATEGORY_NEWS -> AppCategory.News
    ApplicationInfo.CATEGORY_GAME -> AppCategory.Games
    else -> AppCategory.Other
}

/** An app you can open, as listed on the Apps page. */
data class AppEntry(
    val pkg: String,
    val label: String,
    val category: AppCategory = AppCategory.Other,
)

/**
 * Every app on the phone that has an icon on the home screen, by name (not pro, launchers, or
 * system helpers). Asks Android once, so call it off the main thread.
 */
internal fun launchableApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    val homeLaunchers = runCatching {
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.toSet()
    }.getOrDefault(emptySet())
    val found = runCatching {
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
    }.getOrDefault(emptyList())
    return found.asSequence()
        .map { info ->
            val pkg = info.activityInfo.packageName
            val label = runCatching {
                info.activityInfo.applicationInfo?.let { pm.getApplicationLabel(it).toString() }
                    ?: info.loadLabel(pm).toString()
            }.getOrDefault(pkg)
            val cat = appCategoryOf(info.activityInfo.applicationInfo?.category ?: ApplicationInfo.CATEGORY_UNDEFINED)
            AppEntry(pkg, label, cat)
        }
        // Installed web apps, launchers, and system helpers are never paused, so they are not offered.
        .filter {
            it.pkg != context.packageName &&
                it.pkg !in homeLaunchers &&
                it.pkg !in BreathAccessService.NON_APP_PACKAGES &&
                !BreathWebApps.isWebAppPackage(it.pkg)
        }
        .distinctBy { it.pkg }
        .sortedBy { it.label.lowercase() }
        .toList()
}

/** Installed apps for the event-driven breathing pause. */
@Composable
fun AppsScreen(preset: List<AppEntry>? = null, onDone: () -> Unit = {}) {
    val context = LocalContext.current
    val colors = breatheColors()
    val reduced = rememberBreatheReducedMotion()
    val haptics = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val m3e = LocalDesignSystem.current == DesignSystem.Material
    val topPadding = if (m3e) 12.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp

    val loadedApps by produceState<List<AppEntry>?>(initialValue = preset, preset) {
        if (preset == null) value = withContext(Dispatchers.IO) { launchableApps(context) }
    }
    val apps = loadedApps.orEmpty().filterNot { BreathWebApps.isWebAppPackage(it.pkg) }
    var selected by remember { mutableStateOf(BreathPrefs.selected(context)) }
    var rules by remember { mutableStateOf(BreathPrefs.appRules(context)) }
    var editing by remember { mutableStateOf<AppEntry?>(null) }
    val query = rememberTextFieldState()
    val text = query.text.toString().trim()
    var filterKey by rememberSaveable { mutableStateOf("all") }
    val chosenCount = if (loadedApps == null) selected.size else apps.count { it.pkg in selected }
    val presentCategories = remember(apps) {
        listOf(AppCategory.Social, AppCategory.Video, AppCategory.News, AppCategory.Games).filter { cat -> apps.any { it.category == cat } }
    }
    val shown = remember(apps, text, selected, filterKey) {
        apps.filter { app ->
            val matchesFilter = when (filterKey) {
                "chosen" -> app.pkg in selected
                AppCategory.Social.name -> app.category == AppCategory.Social
                AppCategory.Video.name -> app.category == AppCategory.Video
                AppCategory.News.name -> app.category == AppCategory.News
                AppCategory.Games.name -> app.category == AppCategory.Games
                else -> true
            }
            matchesFilter && (text.isEmpty() || app.label.contains(text, ignoreCase = true))
        }
    }

    Column(Modifier.fillMaxSize().background(colors.background).imePadding()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = topPadding, bottom = 20.dp),
        ) {
            item(key = "instructions") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose your apps.", color = colors.ink, style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp))
                    val options = remember { BreathPrefs.options(context) }
                    val seconds = options.seconds.roundToInt()
                    val cooldownText = if (options.graceMinutes == 60) "1-hour" else "${options.graceMinutes}-minute"
                    val cooldownNote = if (options.graceMinutes > 0 && options.mode != PauseMode.EveryTime) ", with a $cooldownText cooldown before it opens again" else ""
                    Text("Keep your usual icons. Add a $seconds-second pause when you open a chosen app$cooldownNote. Websites you installed from Chrome or Samsung Internet never pause.", color = colors.secondary, style = MaterialTheme.typography.bodyMedium)
                }
            }
            item(key = "search") {
                TextField(
                    state = query, lineLimits = TextFieldLineLimits.SingleLine,
                    placeholder = { Text("Search apps") },
                    leadingIcon = { Icon(Icons.Default.Search, null, tint = colors.secondary) },
                    trailingIcon = { if (query.text.isNotEmpty()) IconButton(onClick = { query.clearText() }) {
                        Icon(Icons.Default.Close, "Clear search", tint = colors.ink)
                    } },
                    shape = RoundedCornerShape(50),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = colors.surface, unfocusedContainerColor = colors.surface,
                        focusedTextColor = colors.ink, unfocusedTextColor = colors.ink,
                        focusedPlaceholderColor = colors.secondary, unfocusedPlaceholderColor = colors.secondary,
                        cursorColor = colors.ink, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp),
                )
            }
            item(key = "filters") {
                FlowRow(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((key, label) in listOf("all" to "All apps", "chosen" to "Chosen ($chosenCount)")) {
                        FilterChip(
                            selected = filterKey == key, onClick = { filterKey = key },
                            shape = RoundedCornerShape(50), label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp),
                            border = null,
                            colors = FilterChipDefaults.filterChipColors(containerColor = colors.surface, labelColor = colors.ink,
                                selectedContainerColor = lerp(colors.accent, Color.Black, 0.14f), selectedLabelColor = Color.White),
                        )
                    }
                    for (cat in presentCategories) {
                        val active = filterKey == cat.name
                        FilterChip(
                            selected = active,
                            onClick = { filterKey = if (active) "all" else cat.name },
                            shape = RoundedCornerShape(50), label = { Text(cat.label) }, modifier = Modifier.heightIn(min = 48.dp),
                            border = null,
                            colors = FilterChipDefaults.filterChipColors(containerColor = colors.surface, labelColor = colors.ink,
                                selectedContainerColor = lerp(colors.accent, Color.Black, 0.14f), selectedLabelColor = Color.White),
                        )
                    }
                }
            }
            if (shown.isEmpty()) {
                item(key = "empty") {
                    val allMatches = remember(apps, text, filterKey) {
                        if (text.isNotEmpty() && filterKey != "all") apps.count { it.label.contains(text, ignoreCase = true) } else 0
                    }
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            when {
                                loadedApps == null -> "Looking at your apps…"
                                apps.isEmpty() -> "No launchable apps were found."
                                filterKey == "chosen" && chosenCount == 0 -> "Choose apps from All apps to see them here."
                                text.isNotEmpty() -> "No matches for \"$text\"."
                                else -> "No apps in this group."
                            }, color = colors.secondary, style = MaterialTheme.typography.bodyMedium,
                        )
                        if (text.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (allMatches > 0) {
                                    TextButton(onClick = { filterKey = "all" }, colors = ButtonDefaults.textButtonColors(contentColor = colors.ink)) {
                                        Text("Search all apps ($allMatches)")
                                    }
                                }
                                TextButton(onClick = { query.clearText() }, colors = ButtonDefaults.textButtonColors(contentColor = colors.ink)) {
                                    Text("Reset search")
                                }
                            }
                        }
                    }
                }
            }
            itemsIndexed(shown, key = { _, app -> app.pkg }) { index, app ->
                val cachedIcon = remember(app.pkg) { SoundSource.cachedInfo(app.pkg)?.icon }
                val icon by produceState<ImageBitmap?>(cachedIcon, app.pkg) {
                    if (value == null) value = withContext(Dispatchers.IO) { SoundSource.appInfo(context, app.pkg).icon }
                }
                val on = app.pkg in selected
                val fill by animateColorAsState(if (on) colors.ink.copy(alpha = 0.055f) else Color.Transparent,
                    tween(if (reduced) 0 else 160), label = "Chosen app")
                val first = if (index == 0) 28.dp else 0.dp
                val last = if (index == shown.lastIndex) 28.dp else 0.dp
                val movement = if (reduced) Modifier else Modifier.animateItem(
                    fadeInSpec = tween(160), placementSpec = tween(180), fadeOutSpec = tween(120))
                Column(movement.fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = first, topEnd = first, bottomStart = last, bottomEnd = last))
                    .background(colors.surface)) {
                    Row(Modifier.fillMaxWidth().background(fill).heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min = 72.dp)
                            .toggleable(value = on, role = Role.Checkbox, onValueChange = { chosen ->
                                haptics.performHapticFeedback(if (chosen) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                                BreathPrefs.select(context, app.pkg, chosen)
                                selected = BreathPrefs.selected(context)
                            }).padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = if (on) 4.dp else 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (icon != null) androidx.compose.foundation.Image(bitmap = icon!!, contentDescription = null, modifier = Modifier.size(40.dp))
                            else Box(Modifier.size(40.dp).background(colors.line, RoundedCornerShape(12.dp)))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.label, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = colors.ink)
                                rules[app.pkg]?.takeIf { on }?.let { rule ->
                                    ruleSummary(rule).takeIf { it.isNotEmpty() }?.let { summary ->
                                        Text(summary, color = colors.secondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            Checkbox(checked = on, onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = colors.accent, checkmarkColor = Color.White, uncheckedColor = colors.secondary))
                        }
                        // A chosen app can have its own rule: how strict, how long, and optional words.
                        if (on) IconButton(onClick = { editing = app }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Settings, "Rules for ${app.label}", tint = colors.secondary)
                        }
                    }
                    if (index < shown.lastIndex) HorizontalDivider(Modifier.padding(start = 70.dp), color = colors.line, thickness = 0.5.dp)
                }
            }
        }
        Surface(color = colors.surface, shadowElevation = 0.dp) {
            Column {
                HorizontalDivider(color = colors.line)
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("$chosenCount chosen", color = colors.ink, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text("Saved automatically", color = colors.secondary, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = { focusManager.clearFocus(); onDone() }, modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.ink, contentColor = colors.surface)) { Text("Done") }
                }
            }
        }
    }
    editing?.let { app ->
        val general = remember { BreathPrefs.options(context) }
        AppRuleDialog(app.label, rules[app.pkg] ?: AppRule(), general, colors, reduced,
            onChange = { rule ->
                BreathPrefs.setAppRule(context, app.pkg, rule)
                rules = BreathPrefs.appRules(context)
            }, onDismiss = { editing = null })
    }
}

internal fun ruleSummary(rule: AppRule): String = listOfNotNull(
    rule.mode?.label,
    rule.durationMs?.let { "${it / 1000} s" },
    rule.normalizedWords?.let { "“$it”" },
).joinToString(" · ")

/** One app's own rule. Anything left on "Default" follows the general Breathe settings. */
@Composable
private fun AppRuleDialog(label: String, rule: AppRule, general: BreathOptions, colors: BreatheColors, reduced: Boolean,
                          onChange: (AppRule) -> Unit, onDismiss: () -> Unit) {
    var current by remember { mutableStateOf(rule) }
    var useCustomWords by rememberSaveable(label) { mutableStateOf(rule.normalizedWords != null) }
    val wordsState = rememberTextFieldState(initialText = rule.customWords.orEmpty())
    fun update(next: AppRule) { current = next; onChange(next) }
    LaunchedEffect(useCustomWords, wordsState.text) {
        if (!useCustomWords) return@LaunchedEffect
        val raw = wordsState.text.toString()
        if (raw.length > BreathOptions.CUSTOM_TEXT_MAX) {
            wordsState.edit { replace(BreathOptions.CUSTOM_TEXT_MAX, length, "") }
        }
        val cleaned = raw.take(BreathOptions.CUSTOM_TEXT_MAX).let(BreathOptions::cleanCustom).ifEmpty { null }
        if (cleaned != current.customWords) {
            update(current.copy(customWords = cleaned))
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = colors.surface,
            modifier = Modifier.fillMaxWidth().semantics { dialog() },
        ) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = colors.ink)
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("When to pause", style = MaterialTheme.typography.labelLarge, color = colors.secondary)
                    BreatheChoices(listOf<PauseMode?>(null) + PauseMode.entries, current.mode, colors, reduced,
                        { it?.label ?: "Default (${general.mode.label})" }) { update(current.copy(mode = it)) }
                    Text(current.mode?.note ?: general.mode.note, style = MaterialTheme.typography.bodySmall, color = colors.secondary)

                    Text("Length", style = MaterialTheme.typography.labelLarge, color = colors.secondary)
                    BreatheChoices(listOf<Long?>(null, 5_000L, 8_000L, 10_000L, 15_000L, 20_000L, 30_000L), current.durationMs, colors, reduced,
                        { if (it == null) "Default (${general.seconds.roundToInt()} s)" else "${it / 1000} s" }) { update(current.copy(durationMs = it)) }
                    Text("A longer pause and \"Every time\" make one app much harder to open than the rest.", style = MaterialTheme.typography.bodySmall, color = colors.secondary)

                    Text("Words for this app", style = MaterialTheme.typography.labelLarge, color = colors.secondary)
                    BreatheChoices(
                        items = listOf(false, true),
                        chosen = useCustomWords,
                        colors = colors,
                        reduced = reduced,
                        label = { if (it) "Custom" else "Default (${general.words.label})" },
                    ) { custom ->
                        useCustomWords = custom
                        if (!custom) {
                            wordsState.clearText()
                            update(current.copy(customWords = null))
                        }
                    }
                    if (useCustomWords) {
                        TextField(
                            state = wordsState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            placeholder = { Text("Custom reminder") },
                            shape = RoundedCornerShape(16.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = colors.background, unfocusedContainerColor = colors.background,
                                focusedTextColor = colors.ink, unfocusedTextColor = colors.ink,
                                focusedPlaceholderColor = colors.secondary, unfocusedPlaceholderColor = colors.secondary,
                                cursorColor = colors.ink, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text(
                        "Choose Custom to show a short line (up to ${BreathOptions.CUSTOM_TEXT_MAX} characters) for this app only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondary,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = if (!current.isDefault) Arrangement.SpaceBetween else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!current.isDefault) {
                        TextButton(
                            onClick = {
                                useCustomWords = false
                                wordsState.clearText()
                                update(AppRule())
                            },
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.secondary),
                        ) { Text("Reset") }
                    }
                    TextButton(onClick = onDismiss, colors = ButtonDefaults.textButtonColors(contentColor = colors.ink)) { Text("Done") }
                }
            }
        }
    }
}


