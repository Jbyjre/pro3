/*
    pro, a fork of LibrePods - AirPods liberated from Apple's ecosystem
    Copyright (C) 2026 pro contributors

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
package me.kavishdevar.librepods.services

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.DateFormat
import java.util.Date

/**
 * The phone controls on the Phone tab: the torch, sound or vibrate, and the next alarm.
 * Each says honestly when it can't work:
 * - the torch needs no permission (Android lets any app switch it), but not while the camera is in use;
 * - sound/vibrate switches only between those two (silencing the phone fully is Do Not Disturb,
 *   which needs a separate permission, so it's left to Android).
 */
object PhoneControls {
    private const val TAG = "PhoneControls"
    private const val PREF_TORCH_LEVEL = "phone_torch_level"
    private val main = Handler(Looper.getMainLooper())

    private val _torch = MutableStateFlow(false)
    /** The torch is on (whoever switched it on). */
    val torch: StateFlow<Boolean> = _torch.asStateFlow()

    private val _torchMaxLevel = MutableStateFlow(1)
    /** Number of LED brightness steps supported by this phone (e.g. 5 on Galaxy S26 FE, 1 if on/off only). */
    val torchMaxLevel: StateFlow<Int> = _torchMaxLevel.asStateFlow()

    private val _torchLevel = MutableStateFlow(1)
    /** Current (or preferred) flashlight brightness level in 1..[torchMaxLevel]. */
    val torchLevel: StateFlow<Int> = _torchLevel.asStateFlow()

    private var torchId: String? = null
    private var torchIdResolved = false
    private var torchDefaultLevel = 1
    private var torchWatchCount = 0
    private var torchCallback: CameraManager.TorchCallback? = null

    private val _ringer = MutableStateFlow(Ring.Sound)
    /** Live ringer state while the Phone tab is visible. */
    val ringer: StateFlow<Ring> = _ringer.asStateFlow()
    private var ringerWatchCount = 0
    private var ringerReceiver: BroadcastReceiver? = null

    /** The back camera's flash, if the phone has one. Safe to call off the main thread. */
    @Synchronized
    private fun torchCamera(c: Context): String? {
        if (torchIdResolved) return torchId
        val app = c.applicationContext
        val cm = app.getSystemService(CameraManager::class.java) ?: return null
        val found = runCatching {
            cm.cameraIdList.firstOrNull { id ->
                val ch = cm.getCameraCharacteristics(id)
                ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        }.getOrNull()
        torchId = found
        torchIdResolved = true
        if (found != null) {
            runCatching {
                val ch = cm.getCameraCharacteristics(found)
                val maxLvl = (ch.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1).coerceAtLeast(1)
                val defLvl = (ch.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL) ?: 1).coerceIn(1, maxLvl)
                _torchMaxLevel.value = maxLvl
                torchDefaultLevel = defLvl
                val saved = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .getInt(PREF_TORCH_LEVEL, defLvl)
                    .coerceIn(1, maxLvl)
                _torchLevel.value = saved
            }
        }
        return torchId
    }

    fun hasTorch(c: Context): Boolean = torchCamera(c) != null

    private val probeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "pro-torch-probe").apply { isDaemon = true }
    }

    /** Starts following the torch (ref-counted so observers don't clobber each other). */
    @Synchronized
    fun watchTorch(c: Context) {
        val app = c.applicationContext
        val cm = app.getSystemService(CameraManager::class.java) ?: return
        torchWatchCount++
        if (torchIdResolved) {
            val id = torchId ?: return
            attachTorchCallbackLocked(cm, id)
        } else {
            // Avoid synchronous cameraserver binder IPCs on the main thread during Phone tab open.
            probeExecutor.execute {
                val id = torchCamera(app) ?: return@execute
                synchronized(this@PhoneControls) {
                    if (torchWatchCount > 0) attachTorchCallbackLocked(cm, id)
                }
            }
        }
    }

    private fun attachTorchCallbackLocked(cm: CameraManager, id: String) {
        if (torchCallback != null) {
            if (_torch.value && _torchMaxLevel.value > 1) {
                runCatching { cm.getTorchStrengthLevel(id) }.getOrNull()
                    ?.coerceIn(1, _torchMaxLevel.value)
                    ?.let { _torchLevel.value = it }
            }
            return
        }
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                if (cameraId == id) {
                    _torch.value = enabled
                    if (enabled && _torchMaxLevel.value > 1) {
                        runCatching { cm.getTorchStrengthLevel(id) }.getOrNull()
                            ?.coerceIn(1, _torchMaxLevel.value)
                            ?.let { _torchLevel.value = it }
                    }
                }
            }
            override fun onTorchModeUnavailable(cameraId: String) { if (cameraId == id) _torch.value = false }
            override fun onTorchStrengthLevelChanged(cameraId: String, newStrengthLevel: Int) {
                if (cameraId == id) _torchLevel.value = newStrengthLevel.coerceIn(1, _torchMaxLevel.value.coerceAtLeast(1))
            }
        }
        torchCallback = callback
        runCatching { cm.registerTorchCallback(callback, main) }
            .onFailure {
                torchCallback = null
                torchWatchCount = (torchWatchCount - 1).coerceAtLeast(0)
            }
    }

    @Synchronized
    fun stopWatchingTorch(c: Context) {
        if (torchWatchCount > 0) torchWatchCount--
        if (torchWatchCount > 0) return
        torchCallback?.let { runCatching { c.applicationContext.getSystemService(CameraManager::class.java)?.unregisterTorchCallback(it) } }
        torchCallback = null
    }

    /** Switches the torch; false when it can't (no flash, or the camera is busy). */
    fun toggleTorch(c: Context): Boolean {
        val cm = c.getSystemService(CameraManager::class.java) ?: return false
        val id = torchCamera(c) ?: return false
        val turnOn = !_torch.value
        return runCatching {
            if (turnOn && _torchMaxLevel.value > 1) {
                val lvl = _torchLevel.value.coerceIn(1, _torchMaxLevel.value)
                cm.turnOnTorchWithStrengthLevel(id, lvl)
            } else {
                cm.setTorchMode(id, turnOn)
            }
            _torch.value = turnOn
            true
        }.onFailure { Log.w(TAG, "Torch unavailable", it) }.getOrDefault(false)
    }

    /** Sets the flashlight brightness level (1..[torchMaxLevel]), turning it on if needed, and remembers it. */
    fun setTorchLevel(c: Context, level: Int): Boolean {
        val cm = c.getSystemService(CameraManager::class.java) ?: return false
        val id = torchCamera(c) ?: return false
        val maxLvl = _torchMaxLevel.value
        if (maxLvl <= 1) return false
        val clamped = level.coerceIn(1, maxLvl)
        return runCatching {
            cm.turnOnTorchWithStrengthLevel(id, clamped)
            _torch.value = true
            _torchLevel.value = clamped
            c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putInt(PREF_TORCH_LEVEL, clamped).apply()
            true
        }.onFailure { Log.w(TAG, "Couldn't change torch brightness", it) }.getOrDefault(false)
    }

    /** What the ringer does now. */
    enum class Ring(val label: String) { Sound("Sound"), Vibrate("Vibrate"), Silent("Silent") }

    fun ring(c: Context): Ring = when (c.getSystemService(AudioManager::class.java)?.ringerMode) {
        AudioManager.RINGER_MODE_VIBRATE -> Ring.Vibrate
        AudioManager.RINGER_MODE_SILENT -> Ring.Silent
        else -> Ring.Sound
    }

    /** Follows hardware volume/mute changes while the Phone tab is open (ref-counted). */
    @Synchronized
    fun watchRinger(c: Context) {
        val app = c.applicationContext
        _ringer.value = ring(app)
        ringerWatchCount++
        if (ringerReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) { _ringer.value = ring(ctx) }
        }
        ringerReceiver = receiver
        runCatching {
            ContextCompat.registerReceiver(
                app, receiver, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure {
            ringerReceiver = null
            ringerWatchCount = (ringerWatchCount - 1).coerceAtLeast(0)
        }
    }

    @Synchronized
    fun stopWatchingRinger(c: Context) {
        if (ringerWatchCount > 0) ringerWatchCount--
        if (ringerWatchCount > 0) return
        ringerReceiver?.let { runCatching { c.applicationContext.unregisterReceiver(it) } }
        ringerReceiver = null
    }

    /** Sound to vibrate and back (silent goes back to sound). Returns the new mode, or null when refused. */
    fun toggleRing(c: Context): Ring? {
        val am = c.getSystemService(AudioManager::class.java) ?: return null
        val to = PhoneRules.nextRing(ring(c))
        return runCatching {
            am.ringerMode = if (to == Ring.Vibrate) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
            val actual = ring(c)
            _ringer.value = actual
            if (actual == to) actual else null
        }.onFailure { Log.w(TAG, "Ringer change refused", it) }.getOrNull()
    }

    data class NextAlarm(val triggerAtMs: Long, val showIntent: PendingIntent?)

    /** Next scheduled user alarm clock (no permission required), if it lies ahead. */
    fun nextAlarm(c: Context, nowMs: Long = System.currentTimeMillis()): NextAlarm? {
        val info = runCatching { c.getSystemService(AlarmManager::class.java)?.nextAlarmClock }.getOrNull() ?: return null
        return if (info.triggerTime > nowMs) NextAlarm(info.triggerTime, info.showIntent) else null
    }

    fun openAlarm(c: Context, alarm: NextAlarm?) {
        val opened = runCatching {
            alarm?.showIntent?.send()
            alarm?.showIntent != null
        }.getOrDefault(false)
        if (!opened) {
            runCatching {
                c.startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

/** Pure helpers for [PhoneControls] and the Phone page, unit-tested. */
object PhoneRules {
    fun nextRing(now: PhoneControls.Ring): PhoneControls.Ring =
        if (now == PhoneControls.Ring.Sound) PhoneControls.Ring.Vibrate else PhoneControls.Ring.Sound

    /** "in 45 min", "in 3 h 05 min", "in 1 h", "in 2 d 4 h": how far away something is, in plain words. */
    fun inWords(ms: Long): String {
        val min = ((ms + 59_999L) / 60_000L).coerceAtLeast(0L)
        if (min < 1) return "now"
        if (min < 60) return "in $min min"
        val totalHours = min / 60
        val remMin = min % 60
        if (totalHours >= 48) {
            val d = totalHours / 24
            val h = totalHours % 24
            return if (h == 0L) "in $d d" else "in $d d $h h"
        }
        return if (remMin == 0L) "in $totalHours h" else "in $totalHours h %02d min".format(java.util.Locale.ROOT, remMin)
    }

    /** "45 min", "1 h 05 min": a length without "in". */
    fun length(ms: Long): String = inWords(ms).removePrefix("in ")

    /** Formats a scheduled alarm as "7:00 AM · in 6 h 20 min", adding the weekday if it's more than 18 hours away. */
    fun alarmWords(
        triggerAtMs: Long,
        nowMs: Long,
        formatter: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT),
    ): String {
        val delta = (triggerAtMs - nowMs).coerceAtLeast(0L)
        val at = formatter.format(Date(triggerAtMs))
        val prefix = if (delta > 18L * 60 * 60_000L) {
            val dayFmt = java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault()).apply {
                timeZone = formatter.timeZone
            }
            "${dayFmt.format(Date(triggerAtMs))} "
        } else ""
        return "$prefix$at · ${inWords(delta)}"
    }
}
