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

package me.kavishdevar.librepods.presentation.glint

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/** Accessibility and comfort preferences that change how Glint draws and moves. */
object GlintComfort {
    const val PREF_REDUCE_MOTION = "glint_reduce_motion"
    const val PREF_REDUCE_TRANSPARENCY = "glint_reduce_transparency"
    const val PREF_TILT_LIGHT = "glint_tilt_light"

    private val _reduceMotion = MutableStateFlow(false)
    val reduceMotionFlow: StateFlow<Boolean> = _reduceMotion.asStateFlow()

    private val _reduceTransparency = MutableStateFlow(false)
    val reduceTransparencyFlow: StateFlow<Boolean> = _reduceTransparency.asStateFlow()

    private val _tiltLight = MutableStateFlow(true)
    val tiltLightFlow: StateFlow<Boolean> = _tiltLight.asStateFlow()

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** System "Remove animations" (animator scale 0) or the in-app switch. */
    fun reduceMotion(context: Context): Boolean {
        val scale = try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (_: Exception) { 1f }
        return scale == 0f || prefs(context).getBoolean(PREF_REDUCE_MOTION, false)
    }

    /** In-app switch, or high-contrast text (Android 16+ exposes it publicly). */
    fun reduceTransparency(context: Context): Boolean {
        if (prefs(context).getBoolean(PREF_REDUCE_TRANSPARENCY, false)) return true
        if (Build.VERSION.SDK_INT >= 36) {
            val am = context.getSystemService(AccessibilityManager::class.java)
            if (am?.isHighContrastTextEnabled == true) return true
        }
        return false
    }

    fun tiltLight(context: Context): Boolean =
        prefs(context).getBoolean(PREF_TILT_LIGHT, true) && !reduceMotion(context)

    @Volatile private var lastSyncedElapsedMs = -1L
    private const val SYNC_DEBOUNCE_MS = 250L

    /** Refreshes the reactive flows from current system + app settings. */
    fun sync(context: Context) {
        val rm = reduceMotion(context)
        val rt = reduceTransparency(context)
        val tl = prefs(context).getBoolean(PREF_TILT_LIGHT, true) && !rm
        _reduceMotion.value = rm
        _reduceTransparency.value = rt
        _tiltLight.value = tl
        lastSyncedElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    /** Refreshes at most once per [SYNC_DEBOUNCE_MS] so multiple composables resuming together share one IPC pass. */
    internal fun syncIfStale(context: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = lastSyncedElapsedMs
        if (last >= 0L && now - last in 0 until SYNC_DEBOUNCE_MS) return
        sync(context)
    }

    fun setReduceMotion(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(PREF_REDUCE_MOTION, on).apply()
        sync(context)
        GlassLight.refresh(context)
    }

    fun setReduceTransparency(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(PREF_REDUCE_TRANSPARENCY, on).apply()
        sync(context)
    }

    fun setTiltLight(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(PREF_TILT_LIGHT, on).apply()
        sync(context)
        GlassLight.refresh(context)
    }
}

@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    remember(context) { GlintComfort.syncIfStale(context); true }
    DisposableEffect(owner, context) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) GlintComfort.syncIfStale(context) }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val value by GlintComfort.reduceMotionFlow.collectAsState()
    return value
}

@Composable
fun rememberReduceTransparency(): Boolean {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    remember(context) { GlintComfort.syncIfStale(context); true }
    DisposableEffect(owner, context) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) GlintComfort.syncIfStale(context) }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val value by GlintComfort.reduceTransparencyFlow.collectAsState()
    return value
}

@Composable
fun rememberTiltLightEnabled(): Boolean {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    remember(context) { GlintComfort.syncIfStale(context); true }
    DisposableEffect(owner, context) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) GlintComfort.syncIfStale(context) }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val value by GlintComfort.tiltLightFlow.collectAsState()
    return value
}

/**
 * Where the light comes from, each axis -1..1, driven by how the phone is tilted relative to
 * how it was held when the surface appeared. Read it inside draw lambdas only, so tilting
 * redraws the highlights without recomposing anything. Automatically pauses with the lifecycle.
 */
@Composable
fun rememberTiltLight(enabled: Boolean): State<Offset> {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(enabled, owner) {
        var active = false
        fun start() { if (enabled && !active) { active = true; GlassLight.acquire(context) } }
        fun stop() { if (active) { active = false; GlassLight.release() } }
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) start()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> start()
                Lifecycle.Event.ON_PAUSE -> stop()
                else -> {}
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); stop() }
    }
    val still = remember { mutableStateOf(Offset(0f, GlassLight.REST_Y)) }
    return if (enabled) GlassLight.tilt else still
}

/**
 * Small, purposeful haptics. Uses [android.os.VibrationAttributes.USAGE_TOUCH] on Android 13+
 * so compositions natively follow One UI's Touch Feedback toggle and vibration intensity slider.
 */
class GlintHaptics(private val view: View) {
    private val touchAttrs: android.os.VibrationAttributes by lazy {
        android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_TOUCH)
    }

    private fun defaultVibrator(): Vibrator? =
        view.context.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator

    fun appear() {
        val vibrator = defaultVibrator()
        if (vibrator != null && vibrator.hasVibrator() &&
            vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, VibrationEffect.Composition.PRIMITIVE_CLICK)
        ) {
            runCatching {
                vibrator.vibrate(
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.35f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.6f, 40)
                        .compose(),
                    touchAttrs,
                )
            }
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
    }

    /** A light, immediate tap the moment a finger lands. */
    fun touch() = primitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.7f, HapticFeedbackConstants.VIRTUAL_KEY)

    /** A firm click when a gesture does something. */
    fun confirm() = primitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f, HapticFeedbackConstants.CONFIRM)

    private fun primitive(id: Int, scale: Float, fallback: Int) {
        val vibrator = defaultVibrator()
        if (vibrator != null && vibrator.hasVibrator() && vibrator.areAllPrimitivesSupported(id)) {
            runCatching {
                vibrator.vibrate(
                    VibrationEffect.startComposition().addPrimitive(id, scale).compose(),
                    touchAttrs,
                )
            }
        } else {
            view.performHapticFeedback(fallback)
        }
    }

    fun expand() = view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    fun tick() = view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    fun dismiss() = view.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
    fun warn() = view.performHapticFeedback(HapticFeedbackConstants.REJECT)
}
