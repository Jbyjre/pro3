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

package me.kavishdevar.librepods.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's own battery, so the Dynamic Island has something to show with nothing playing and
 * nothing connected (Phone battery slot). No permission needed: Android sends battery changes to
 * any app.
 */
object PhoneStatus {
    enum class PowerSource(val label: String) {
        None("Unplugged"),
        Usb("USB"),
        Ac("Wall"),
        Wireless("Wireless"),
    }

    enum class ChargeState {
        Unplugged,
        Charging,
        /** Plugged in at 75%+, held by Samsung/Android Battery Protection (e.g. 80–85%). */
        ProtectedHold,
        /** Plugged in below 75% while not charging (thermal pause, weak cable, or charger handshake). */
        Paused,
        Full,
    }

    /** [level] is 0..100, or -1 before the first reading. */
    @Immutable
    data class Info(
        val level: Int = -1,
        val charging: Boolean = false,
        val temperatureTenthsC: Int? = null,
        val source: PowerSource = PowerSource.None,
        val chargeState: ChargeState = if (charging) ChargeState.Charging else ChargeState.Unplugged,
        val chargeTimeRemainingMs: Long? = null,
    ) {
        val known: Boolean get() = level in 0..100
        val activelyCharging: Boolean get() = chargeState == ChargeState.Charging
        /** Rounded whole °C when within realistic handset bounds (5 °C to 75 °C). */
        val temperatureC: Int? get() = temperatureTenthsC?.takeIf { it in 50..750 }?.let { (it + 5) / 10 }
    }

    private val _state = MutableStateFlow(Info())
    val state: StateFlow<Info> = _state.asStateFlow()
    private var attachCount = 0
    private var receiverRef: BroadcastReceiver? = null

    /** Starts following the battery (ref-counted so Phone tab and overlays never detach each other). */
    @Synchronized
    fun attach(context: Context) {
        attachCount++
        val app = context.applicationContext
        if (receiverRef != null) {
            readNow(app)
            return
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { _state.value = read(c, i) }
        }
        receiverRef = receiver
        // The battery broadcast is sticky: registering returns the latest reading straight away.
        val sticky = ContextCompat.registerReceiver(
            app, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (sticky != null) _state.value = read(app, sticky)
    }

    @Synchronized
    fun detach(context: Context) {
        if (attachCount > 0) attachCount--
        if (attachCount > 0) return
        receiverRef?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        receiverRef = null
    }

    /** One-shot fresh read of the sticky battery broadcast (safe even when not attached). */
    fun readNow(context: Context): Info {
        val app = context.applicationContext
        val sticky = runCatching {
            ContextCompat.registerReceiver(app, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.getOrNull() ?: return _state.value
        return read(app, sticky).also { _state.value = it }
    }

    private fun read(context: Context, i: Intent): Info {
        val bm = context.getSystemService(BatteryManager::class.java)
        val eta = runCatching { bm?.computeChargeTimeRemaining() ?: -1L }
            .getOrDefault(-1L)
            .takeIf { it in 60_000L..(24L * 60 * 60_000L) }
        return parse(
            level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
            status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
            plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
            temperatureTenthsC = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1),
            chargeTimeRemainingMs = eta,
        )
    }

    /** Android's battery numbers as a percentage, charging flag, charge state, source and temperature (pure, for tests). */
    fun parse(
        level: Int,
        scale: Int,
        status: Int,
        plugged: Int,
        temperatureTenthsC: Int = -1,
        chargeTimeRemainingMs: Long? = null,
    ): Info {
        if (level < 0 || scale <= 0) return Info()
        val pct = (level * 100f / scale).toInt().coerceIn(0, 100)
        val chargeState = when {
            plugged != 0 && (status == BatteryManager.BATTERY_STATUS_FULL || pct >= 100) -> ChargeState.Full
            plugged != 0 && status == BatteryManager.BATTERY_STATUS_NOT_CHARGING ->
                if (pct >= 75) ChargeState.ProtectedHold else ChargeState.Paused
            status == BatteryManager.BATTERY_STATUS_CHARGING || plugged != 0 -> ChargeState.Charging
            else -> ChargeState.Unplugged
        }
        // Plugged in counts as charging even while the phone holds off to protect the battery
        // (Pixel's and Samsung's 80-85% limits report "not charging" on and off): otherwise each
        // flip back would look like being plugged in again and pop another "Charging" moment.
        val charging = chargeState != ChargeState.Unplugged
        val source = when {
            (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> PowerSource.Wireless
            (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> PowerSource.Ac
            (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> PowerSource.Usb
            plugged != 0 -> PowerSource.Ac
            else -> PowerSource.None
        }
        val eta = if (chargeState == ChargeState.Charging) chargeTimeRemainingMs else null
        return Info(pct, charging, temperatureTenthsC.takeIf { it in 50..750 }, source, chargeState, eta)
    }

    /** Things worth a moment on the island. */
    enum class Moment { Charging, Low, VeryLow, Full }

    /**
     * What changed between two readings that deserves a moment: plugging in, getting full, or
     * dropping to 20% or 10% while not charging. Nothing for the first reading or for ordinary
     * ups and downs. Pure.
     */
    fun momentBetween(prev: Info?, now: Info): Moment? {
        if (prev == null || !prev.known || !now.known) return null
        return when {
            !prev.charging && now.charging -> Moment.Charging
            now.charging && now.level >= 100 && prev.level < 100 -> Moment.Full
            !now.charging && now.level <= 10 && prev.level > 10 -> Moment.VeryLow
            !now.charging && now.level <= 20 && prev.level > 20 -> Moment.Low
            else -> null
        }
    }

    /** Sets what's shown, for screenshots and tests only. */
    internal fun preview(info: Info) { _state.value = info }
}
