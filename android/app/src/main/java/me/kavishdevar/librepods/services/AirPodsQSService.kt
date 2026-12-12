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

@file:OptIn(ExperimentalEncodingApi::class)

package me.kavishdevar.librepods.services

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import me.kavishdevar.librepods.QuickSettingsDialogActivity
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.bluetooth.AACPManager
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager
import me.kavishdevar.librepods.data.AirPodsNotifications
import me.kavishdevar.librepods.data.NoiseControlMode
import kotlin.io.encoding.ExperimentalEncodingApi

@RequiresApi(Build.VERSION_CODES.Q)
class AirPodsQSService : TileService() {

    private lateinit var sharedPreferences: SharedPreferences
    private var currentAncMode: Int = NoiseControlMode.OFF.ordinal + 1
    private var isAirPodsConnected: Boolean = false

    private val ancStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AirPodsNotifications.ANC_DATA -> {
                    val newMode = intent.getIntExtra("data", NoiseControlMode.OFF.ordinal + 1)
                    Log.d("AirPodsQSService", "Received ANC update: $newMode")
                    currentAncMode = newMode
                    updateTile()
                }
                AirPodsNotifications.BATTERY_DATA -> updateTile()
            }
        }
    }

    private val availabilityReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AirPodsNotifications.AIRPODS_CONNECTED -> {
                    Log.d("AirPodsQSService", "Received AIRPODS_CONNECTED")
                    isAirPodsConnected = true
                    currentAncMode =
                        ServiceManager.getService()?.getANC() ?: (NoiseControlMode.OFF.ordinal + 1)
                    updateTile()
                }
                AirPodsNotifications.AIRPODS_DISCONNECTED -> {
                    Log.d("AirPodsQSService", "Received AIRPODS_DISCONNECTED")
                    isAirPodsConnected = false
                    updateTile()
                }
            }
        }
    }

    private val preferenceChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "off_listening_mode") {
            Log.d("AirPodsQSService", "Preference changed: $key")
            if (currentAncMode == NoiseControlMode.OFF.ordinal + 1 && !isOffModeEnabled()) {
                currentAncMode = NoiseControlMode.TRANSPARENCY.ordinal + 1
            }
            updateTile()
        }
    }

    override fun onCreate() {
        super.onCreate()
        sharedPreferences = getSharedPreferences("settings", MODE_PRIVATE)
    }

    @SuppressLint("InlinedApi", "UnspecifiedRegisterReceiverFlag")
    override fun onStartListening() {
        super.onStartListening()
        Log.d("AirPodsQSService", "onStartListening")

        DeviceChoice.load(this)
        val service = ServiceManager.getService()
        isAirPodsConnected = BluetoothConnectionManager.aacpSocket?.isConnected == true
        currentAncMode = CommandFeedback.pending ?: service?.getANC() ?: (NoiseControlMode.OFF.ordinal + 1)

        if (currentAncMode == NoiseControlMode.OFF.ordinal + 1 && !isOffModeEnabled()) {
            currentAncMode = NoiseControlMode.TRANSPARENCY.ordinal + 1
        }

        val ancIntentFilter = IntentFilter().apply {
            addAction(AirPodsNotifications.ANC_DATA)
            addAction(AirPodsNotifications.BATTERY_DATA)
        }
        val availabilityIntentFilter = IntentFilter().apply {
            addAction(AirPodsNotifications.AIRPODS_CONNECTED)
            addAction(AirPodsNotifications.AIRPODS_DISCONNECTED)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(ancStatusReceiver, ancIntentFilter, RECEIVER_NOT_EXPORTED)
                registerReceiver(availabilityReceiver, availabilityIntentFilter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(ancStatusReceiver, ancIntentFilter)
                registerReceiver(availabilityReceiver, availabilityIntentFilter)
            }
            sharedPreferences.registerOnSharedPreferenceChangeListener(preferenceChangeListener)
            Log.d("AirPodsQSService", "Receivers registered")
        } catch (e: Exception) {
            Log.e("AirPodsQSService", "Error registering receivers: $e")
        }

        updateTile()
    }

    override fun onStopListening() {
        super.onStopListening()
        Log.d("AirPodsQSService", "onStopListening")
        try {
            unregisterReceiver(ancStatusReceiver)
            unregisterReceiver(availabilityReceiver)
            sharedPreferences.unregisterOnSharedPreferenceChangeListener(preferenceChangeListener)
            Log.d("AirPodsQSService", "Receivers unregistered")
        } catch (e: IllegalArgumentException) {
            Log.e("AirPodsQSService", "Receiver not registered or already unregistered: $e")
        } catch (e: Exception) {
            Log.e("AirPodsQSService", "Error unregistering receivers: $e")
        }
    }

    override fun onClick() {
        super.onClick()
        Log.d("AirPodsQSService", "onClick - Current state: $isAirPodsConnected, Current mode: $currentAncMode")
        val chosen = DeviceChoice.load(this)
        if (!isAirPodsConnected) {
            val service = ServiceManager.getService()
            if (chosen.isAirPods && service != null && me.kavishdevar.librepods.presentation.overlays.GlintOverlays.airPodsAudio(this)) {
                // AirPods audio is up but control link dropped: reconnect directly from the tile.
                service.retryConnectionNow()
                updateTile()
            } else {
                launchMainActivity()
            }
            return
        }

        val clickBehavior = sharedPreferences.getString("qs_click_behavior", "cycle") ?: "cycle"

        if (clickBehavior == "dialog") {
            launchDialogActivity()
        } else {
            cycleAncMode()
        }
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    private fun launchMainActivity() {
        try {
            val intent = Intent(this, me.kavishdevar.librepods.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    1,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                @SuppressLint("StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        } catch (e: Exception) {
            Log.e("AirPodsQSService", "Error launching MainActivity: $e")
        }
    }

    private fun launchDialogActivity() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, QuickSettingsDialogActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                val intent = Intent(this, QuickSettingsDialogActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                @Suppress("DEPRECATION")
                @SuppressLint("StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
            Log.d("AirPodsQSService", "Called startActivityAndCollapse for QuickSettingsDialogActivity")
        } catch (e: Exception) {
            Log.e("AirPodsQSService", "Error launching QuickSettingsDialogActivity: $e")
        }
    }

    private fun cycleAncMode() {
        val service = ServiceManager.getService()
        if (service == null) {
            Log.d("AirPodsQSService", "Tile clicked (cycle mode) but service is null.")
            return
        }
        val nextMode = getNextAncMode()
        Log.d("AirPodsQSService", "Cycling ANC mode to: $nextMode")
        service.aacpManager.sendControlCommand(
            AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
            nextMode
        )
        currentAncMode = CommandFeedback.pending ?: nextMode
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        Log.d("AirPodsQSService", "updateTile - Connected: $isAirPodsConnected, Mode: $currentAncMode")

        val chosen = DeviceChoice.chosen.value
        val deviceName = sharedPreferences.getString("name", "AirPods") ?: "AirPods"
        val hp = HeadphoneLink.state.value
        val displayMode = CommandFeedback.pending ?: currentAncMode

        if (isAirPodsConnected) {
            val buds = me.kavishdevar.librepods.presentation.overlays.GlintOverlays.snapshot.value.budsLevel
            tile.state = Tile.STATE_ACTIVE
            tile.label = getModeLabel(displayMode)
            tile.subtitle = if (buds != null) "$deviceName · $buds%" else deviceName
            tile.icon = Icon.createWithResource(this, getModeIcon(displayMode))
        } else if (!chosen.isAirPods && hp.connected) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = hp.device?.name ?: "Headphones"
            tile.subtitle = hp.battery?.let { "Connected · $it%" } ?: "Connected"
            tile.icon = Icon.createWithResource(this, R.drawable.ic_headphones)
        } else {
            // STATE_INACTIVE stays tappable on Samsung One UI so tapping can reconnect or open pro.
            tile.state = Tile.STATE_INACTIVE
            tile.label = if (!chosen.isAirPods) (chosen.name.ifBlank { "Headphones" }) else deviceName
            tile.subtitle = "Tap to open"
            tile.icon = Icon.createWithResource(this, if (!chosen.isAirPods) R.drawable.ic_headphones else R.drawable.airpods)
        }

        try {
            tile.updateTile()
            Log.d("AirPodsQSService", "Tile updated successfully")
        } catch (e: Exception) {
            Log.e("AirPodsQSService", "Error updating tile: $e")
        }
    }

    private fun isOffModeEnabled(): Boolean {
        return sharedPreferences.getBoolean("off_listening_mode", true)
    }

    private fun getAvailableModes(): List<Int> {
        val hasAdaptive = ServiceManager.getService()?.supportsAdaptiveAudio() ?: true
        val modes = mutableListOf(NoiseControlMode.TRANSPARENCY.ordinal + 1)
        if (hasAdaptive) {
            modes.add(NoiseControlMode.ADAPTIVE.ordinal + 1)
        }
        modes.add(NoiseControlMode.NOISE_CANCELLATION.ordinal + 1)
        if (isOffModeEnabled()) {
            modes.add(0, NoiseControlMode.OFF.ordinal + 1)
        }
        return modes
    }

    private fun getNextAncMode(): Int {
        val availableModes = getAvailableModes()
        Log.d("AirPodsQSService", "availableModes: $availableModes, currentAncMode: $currentAncMode")
        // From the mode on its way, if a switch is pending: two quick taps go two steps, not one.
        val currentIndex = availableModes.indexOf(CommandFeedback.pending ?: currentAncMode)
        val nextIndex = (currentIndex + 1) % availableModes.size
        Log.d("AirPodsQSService", "nextIndex: $nextIndex")
        return availableModes[nextIndex]
    }

    private fun getModeLabel(mode: Int): String {
        return when (mode) {
            NoiseControlMode.OFF.ordinal + 1 -> "Off"
            NoiseControlMode.TRANSPARENCY.ordinal + 1 -> "Transparency"
            NoiseControlMode.ADAPTIVE.ordinal + 1 -> "Adaptive"
            NoiseControlMode.NOISE_CANCELLATION.ordinal + 1 -> "Noise Cancellation"
            else -> "Unknown"
        }
    }

     private fun getModeIcon(mode: Int): Int {
         return when (mode) {
             NoiseControlMode.OFF.ordinal + 1 -> R.drawable.noise_cancellation
             NoiseControlMode.TRANSPARENCY.ordinal + 1 -> R.drawable.transparency
             NoiseControlMode.ADAPTIVE.ordinal + 1 -> R.drawable.adaptive
             NoiseControlMode.NOISE_CANCELLATION.ordinal + 1 -> R.drawable.noise_cancellation
             else -> R.drawable.airpods
         }
     }

    override fun onTileAdded() {
        super.onTileAdded()
        Log.d("AirPodsQSService", "Tile added")
    }
}
