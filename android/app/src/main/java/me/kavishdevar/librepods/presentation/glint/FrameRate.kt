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

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager

/**
 * Smoother motion: uses Android 15–17 Adaptive Refresh Rate (ARR) on One UI 9 / Galaxy S26 FE so
 * touches and morphs boost seamlessly to 120 Hz without locking modes or issuing per-touch Binder
 * IPCs, and falls back to cached fastest display modes on API 33–34.
 *
 * Not on Battery Saver, low-battery Saver, a warm phone, or Reduce Motion.
 */
object FrameRate {
    @Volatile private var cachedModeId = 0
    @Volatile private var cachedRate = 0f
    @Volatile private var cachedW = 0
    @Volatile private var cachedH = 0
    @Volatile private var cachedAtMs = 0L

    /** The fastest mode at the display's current resolution, or null when there's only one rate. */
    fun fastestMode(display: Display?): Display.Mode? {
        display ?: return null
        val now = display.mode
        return pick(now, display.supportedModes.toList())
    }

    /** The fastest of [modes] with [now]'s resolution, when that is faster than 60 Hz. */
    fun pick(now: Display.Mode, modes: List<Display.Mode>): Display.Mode? =
        pickBy(now.physicalWidth, now.physicalHeight, modes.map { Triple(it, it.physicalWidth to it.physicalHeight, it.refreshRate) })

    /** Pure, for tests: same as [pick] over (item, width to height, rate) triples. */
    internal fun <T> pickBy(width: Int, height: Int, modes: List<Triple<T, Pair<Int, Int>, Float>>): T? {
        // Same resolution only: switching resolution would make the screen blink.
        val best = modes.filter { it.second.first == width && it.second.second == height }.maxByOrNull { it.third } ?: return null
        return best.first.takeIf { best.third > 61f }
    }

    private fun cachedFastest(display: Display?): Pair<Int, Float> {
        display ?: return 0 to 0f
        val nowMs = SystemClock.elapsedRealtime()
        val current = display.mode
        if (cachedAtMs > 0L && nowMs - cachedAtMs < 30_000L &&
            cachedW == current.physicalWidth && cachedH == current.physicalHeight
        ) {
            return cachedModeId to cachedRate
        }
        val best = pick(current, display.supportedModes.toList())
        cachedW = current.physicalWidth
        cachedH = current.physicalHeight
        cachedModeId = best?.modeId ?: 0
        cachedRate = best?.refreshRate ?: 0f
        cachedAtMs = nowMs
        return cachedModeId to cachedRate
    }

    /** True when it's fine to ask for the faster rate right now. */
    fun allowed(context: Context): Boolean {
        if (GlintComfort.reduceMotion(context)) return false
        if (me.kavishdevar.librepods.services.PowerPlan.level.value == me.kavishdevar.librepods.services.PowerPlan.Level.Saver) return false
        val pm = context.getSystemService(PowerManager::class.java) ?: return true
        return !GlassBudget.shouldLighten(pm.isPowerSaveMode, pm.currentThermalStatus, me.kavishdevar.librepods.services.PhoneProfile.warmFrom)
    }

    /** For pro's own window: enable native ARR touch boost on API 35+, or prefer fastest cached mode on API 33–34. */
    fun apply(window: Window, context: Context) {
        val allow = allowed(context)
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                window.setFrameRatePowerSavingsBalanced(true)
                window.setFrameRateBoostOnTouchEnabled(allow)
            }
            return
        }
        val modeId = if (allow) cachedFastest(context.display).first else 0
        set(window, modeId)
    }

    /** Hands the rate back to the phone (its own adaptive or LTPO choice). */
    fun release(window: Window) {
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching { window.setFrameRateBoostOnTouchEnabled(false) }
            return
        }
        set(window, 0)
    }

    private fun set(window: Window, id: Int) {
        val lp = window.attributes
        if (lp.preferredDisplayModeId == id) return
        lp.preferredDisplayModeId = id
        window.attributes = lp
    }

    /**
     * Hints to Android 15+ ARR whether an overlay View is actively morphing/dragging ([high] = true)
     * or settled and idle ([high] = false), so overlays ramp smoothly to 120 Hz and immediately relax.
     */
    fun requestHigh(view: View, high: Boolean) {
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                view.requestedFrameRate = if (high && allowed(view.context)) {
                    View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
                } else {
                    View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
                }
            }
        }
    }

    /**
     * The fast rate for one activity's window. On Android 15+ (S26 FE / One UI 9) native ARR
     * handles touch boosts with zero per-touch Binder IPCs; on API 33–34 it boosts on touch
     * and relaxes [LINGER_MS] after the finger lifts.
     */
    class Booster(private val activity: Activity) {
        private val handler = Handler(Looper.getMainLooper())
        private val relax = Runnable { release(activity.window) }
        private var arrConfigured = false

        /** Call from dispatchTouchEvent. Zero-IPC on API 35+ once ARR is enabled. */
        fun onTouch(ev: MotionEvent) {
            if (Build.VERSION.SDK_INT >= 35) {
                if (!arrConfigured) {
                    arrConfigured = true
                    apply(activity.window, activity)
                }
                return
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> boost(hold = true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lingerThenRelax()
            }
        }

        /** Fast now; with [hold] it stays until the touch ends, else it eases off by itself. */
        fun boost(hold: Boolean = false) {
            if (Build.VERSION.SDK_INT >= 35) {
                arrConfigured = true
                apply(activity.window, activity)
                return
            }
            handler.removeCallbacks(relax)
            apply(activity.window, activity)
            if (!hold) lingerThenRelax()
        }

        private fun lingerThenRelax() {
            handler.removeCallbacks(relax)
            handler.postDelayed(relax, LINGER_MS)
        }

        /** The page went away: hand the rate back now and forget pending work. */
        fun stop() {
            arrConfigured = false
            handler.removeCallbacks(relax)
            release(activity.window)
        }

        companion object {
            /** How long the fast rate stays after the last touch: a fling or a page's spring is done by then. */
            const val LINGER_MS = 2_500L
        }
    }

    /** For a pop-up overlay's layout params (set before the window is added). */
    fun applyTo(lp: WindowManager.LayoutParams, context: Context) {
        if (!allowed(context)) return
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                lp.setFrameRatePowerSavingsBalanced(true)
                lp.setFrameRateBoostOnTouchEnabled(true)
            }
            return
        }
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val rate = cachedFastest(display).second
        if (rate > 61f) lp.preferredRefreshRate = rate
    }
}
