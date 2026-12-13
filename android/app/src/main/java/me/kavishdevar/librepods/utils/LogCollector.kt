/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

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

package me.kavishdevar.librepods.utils

import android.content.Context
import android.os.Build
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.breathing.BreathAccess
import me.kavishdevar.librepods.presentation.screens.PermissionHealth
import me.kavishdevar.librepods.services.DeviceChoice
import me.kavishdevar.librepods.services.FreezeReport
import me.kavishdevar.librepods.services.GlintStatus
import me.kavishdevar.librepods.services.PhoneProfile
import me.kavishdevar.librepods.services.PowerPlan
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Non-root diagnostics collector for pro. Captures app status, phone tuning, permissions, any recent
 * crash/freeze report, and this process's own logcat buffer without requiring root or Xposed.
 */
class LogCollector(private val context: Context) {
    @Volatile private var activeProcess: java.lang.Process? = null

    data class Snapshot(
        val collectedAt: String,
        val appVersion: String,
        val deviceLine: String,
        val androidLine: String,
        val profileLine: String,
        val powerPlan: String,
        val chosenDevice: String,
        val linkState: String,
        val companionLinked: Boolean,
        val batteryUnrestricted: Boolean,
        val permissionsLine: String,
        val breatheAccessEnabled: Boolean,
        val latestFreeze: String?,
        val logcatLines: List<String>,
    )

    suspend fun listSavedLogs(): List<File> = withContext(Dispatchers.IO) {
        val logsDir = File(context.filesDir, "logs")
        if (!logsDir.exists()) return@withContext emptyList()
        logsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    suspend fun collectDiagnosticsReport(): Pair<File?, String> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val now = Date()
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)
        val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)

        val health = runCatching { PermissionHealth.read(app) }.getOrNull()
        val permsText = if (health != null) {
            "overlays=${health.overlays}, music=${health.music}, notifications=${health.notifications}, " +
                "liveUpdates=${health.liveUpdates}, install=${health.install}"
        } else {
            "unavailable"
        }
        val profile = PhoneProfile.current.value
        val chosen = runCatching { DeviceChoice.load(app) }.getOrNull()
        val latestFreeze = runCatching { FreezeReport.reports(app).firstOrNull()?.text }.getOrNull()
        val logLines = readOwnLogcat(maxLines = MAX_LOGCAT_LINES)

        val snapshot = Snapshot(
            collectedAt = stamp,
            appVersion = "pro ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            deviceLine = "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})",
            androidLine = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.DISPLAY}",
            profileLine = "${profile.phone.label} (choice=${PhoneProfile.choice.value.name}, edge=${profile.edgeDp.toInt()}dp)",
            powerPlan = PowerPlan.level.value.name,
            chosenDevice = chosen?.let { "${it.name} (${it.kind.name})" } ?: "unknown",
            linkState = GlintStatus.link.value.toString(),
            companionLinked = runCatching { CompanionLink.isLinked(app) }.getOrDefault(false),
            batteryUnrestricted = runCatching { CompanionLink.isIgnoringBatteryOptimizations(app) }.getOrDefault(false),
            permissionsLine = permsText,
            breatheAccessEnabled = runCatching { BreathAccess.enabled(app) }.getOrDefault(false),
            latestFreeze = latestFreeze,
            logcatLines = logLines,
        )

        val report = formatReport(snapshot)
        val saved = saveLogToInternalStorage("pro_diagnostics_$fileStamp.txt", report)
        pruneOldLogs(KEEP_REPORTS)
        saved to report
    }

    private fun readOwnLogcat(maxLines: Int): List<String> {
        val pid = Process.myPid()
        return try {
            val proc = ProcessBuilder("logcat", "-d", "-v", "threadtime", "--pid=$pid")
                .redirectErrorStream(true)
                .start()
            activeProcess = proc
            val lines = ArrayDeque<String>(minOf(maxLines, 256))
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    if (lines.size >= maxLines) lines.removeFirst()
                    lines.addLast(line)
                    line = reader.readLine()
                }
            }
            proc.waitFor(3, TimeUnit.SECONDS)
            proc.destroy()
            activeProcess = null
            lines.toList()
        } catch (e: Exception) {
            activeProcess = null
            listOf("(Could not read process logcat: ${e.message})")
        }
    }

    fun stopLogCollection() {
        runCatching { activeProcess?.destroy() }
        activeProcess = null
    }

    suspend fun saveLogToInternalStorage(fileName: String, content: String): File? = withContext(Dispatchers.IO) {
        try {
            val logsDir = File(context.filesDir, "logs")
            if (!logsDir.exists()) logsDir.mkdirs()
            val file = File(logsDir, fileName)
            file.writeText(content)
            file
        } catch (_: Exception) {
            null
        }
    }

    private fun pruneOldLogs(keep: Int) {
        runCatching {
            val logsDir = File(context.filesDir, "logs")
            logsDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(keep)
                ?.forEach { it.delete() }
        }
    }

    companion object {
        const val MAX_LOGCAT_LINES = 1500
        const val KEEP_REPORTS = 10

        /** Pure formatter for diagnostics snapshots (unit-tested). */
        fun formatReport(snapshot: Snapshot): String = buildString {
            appendLine("=== pro Diagnostics Report ===")
            appendLine("Collected: ${snapshot.collectedAt}")
            appendLine("App: ${snapshot.appVersion}")
            appendLine("Device: ${snapshot.deviceLine}")
            appendLine("OS: ${snapshot.androidLine}")
            appendLine("Profile: ${snapshot.profileLine}")
            appendLine("Power plan: ${snapshot.powerPlan}")
            appendLine("Selected device: ${snapshot.chosenDevice}")
            appendLine("Link state: ${snapshot.linkState}")
            appendLine("Companion link: ${snapshot.companionLinked}")
            appendLine("Unrestricted battery: ${snapshot.batteryUnrestricted}")
            appendLine("Permissions: ${snapshot.permissionsLine}")
            appendLine("Breathe access: ${snapshot.breatheAccessEnabled}")
            if (!snapshot.latestFreeze.isNullOrBlank()) {
                appendLine()
                appendLine("--- Latest Freeze / Crash Report ---")
                appendLine(snapshot.latestFreeze.trim())
            }
            appendLine()
            appendLine("--- Recent App Log (${snapshot.logcatLines.size} lines) ---")
            if (snapshot.logcatLines.isEmpty()) {
                appendLine("(No recent log entries for this process)")
            } else {
                snapshot.logcatLines.forEach { appendLine(it) }
            }
        }.trimEnd()
    }
}
