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

//import me.kavishdevar.librepods.utils.CrossDevice
//import me.kavishdevar.librepods.utils.CrossDevicePackets
import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import me.kavishdevar.librepods.BuildConfig
import me.kavishdevar.librepods.MainActivity
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.bluetooth.AACPManager
import me.kavishdevar.librepods.bluetooth.SensorProto
import me.kavishdevar.librepods.audio.AirPodsRecorder
import me.kavishdevar.librepods.bluetooth.AACPManager.Companion.StemPressType
import me.kavishdevar.librepods.bluetooth.ATTHandles
import me.kavishdevar.librepods.bluetooth.ATTManagerv2
import me.kavishdevar.librepods.bluetooth.AirPodsDetection
import me.kavishdevar.librepods.bluetooth.BLEManager
import me.kavishdevar.librepods.bluetooth.ReconnectPolicy
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager
import me.kavishdevar.librepods.bluetooth.createBluetoothSocket
import me.kavishdevar.librepods.data.AirPodsInstance
import me.kavishdevar.librepods.data.AirPodsModels
import me.kavishdevar.librepods.data.AirPodsNotifications
import me.kavishdevar.librepods.data.Battery
import me.kavishdevar.librepods.data.BatteryComponent
import me.kavishdevar.librepods.data.BatteryStatus
import me.kavishdevar.librepods.data.Capability
import me.kavishdevar.librepods.data.CustomEq
import me.kavishdevar.librepods.data.StemAction
import me.kavishdevar.librepods.data.XposedRemotePrefProvider
import me.kavishdevar.librepods.data.isHeadTrackingData
import me.kavishdevar.librepods.presentation.overlays.GlintOverlays
import me.kavishdevar.librepods.presentation.overlays.IslandEvent
import me.kavishdevar.librepods.presentation.overlays.IslandType
import me.kavishdevar.librepods.presentation.overlays.PodsSnapshot
import me.kavishdevar.librepods.presentation.widgets.BatteryWidget
import me.kavishdevar.librepods.presentation.widgets.NoiseControlWidget
import me.kavishdevar.librepods.utils.CompanionLink
import me.kavishdevar.librepods.utils.SupportVerdict
import me.kavishdevar.librepods.utils.supportVerdict
import me.kavishdevar.librepods.utils.GestureDetector
import me.kavishdevar.librepods.utils.HeadTracking
import me.kavishdevar.librepods.utils.MediaController
import me.kavishdevar.librepods.utils.SystemApisUtils
import me.kavishdevar.librepods.utils.SystemApisUtils.DEVICE_TYPE_UNTETHERED_HEADSET
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_COMPANION_APP
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_DEVICE_TYPE
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_MAIN_ICON
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_MANUFACTURER_NAME
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_MODEL_NAME
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_CASE_BATTERY
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_CASE_CHARGING
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_CASE_ICON
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_CASE_LOW_BATTERY_THRESHOLD
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_LEFT_BATTERY
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_LEFT_CHARGING
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_LEFT_ICON
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_LEFT_LOW_BATTERY_THRESHOLD
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_RIGHT_BATTERY
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_RIGHT_CHARGING
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_RIGHT_ICON
import me.kavishdevar.librepods.utils.SystemApisUtils.METADATA_UNTETHERED_RIGHT_LOW_BATTERY_THRESHOLD
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration.Companion.milliseconds

private const val TAG = "AirPodsService"

/** Show battery and status in the notification shade (off: the notification stays hidden). */
const val PREF_STATUS_NOTIFICATION = "glint_status_notification"
const val PREF_HR_ACTIVE = "glint_hr_active"
const val PREF_HR_ALERT = "glint_hr_alert"
const val PREF_HR_ALERT_BPM = "glint_hr_alert_bpm"
/** Measure quietly whenever the AirPods are worn (no button press needed). */
const val PREF_HR_ALWAYS = "glint_hr_always"
private const val PREF_HR_VARIANT = "glint_hr_variant"
/** Background measuring pace: 0 continuous (about every 5 s), 1 smart, 2 saver ([HeartPace]). */
const val PREF_HR_PACE = "glint_hr_pace"
/** Your age, for effort zones (0 = not set). */
const val PREF_HR_AGE = "glint_hr_age"
/** Show the island when background measuring starts and for high-rate alerts. */
const val PREF_HR_ISLAND = "glint_hr_island"
/** Measure for a moment each time the island opens (on by default). */
const val PREF_HR_GLANCE = "glint_hr_glance"
/** Show the heart in the opened island at all (on by default). */
const val PREF_HR_CHIP = "glint_hr_chip"
/** How long a glance measurement runs: opening the island, or tapping "Measure" there. */
const val HR_GLANCE_MS = 90_000L
const val HR_GLANCE_TAP_MS = 120_000L
/** Readings in the first 3 seconds after the sensor starts are dropped (they start high). */
const val HR_WARMUP_MS = 3_000L
/** Turn Conversation Awareness on only while the AirPods are in Adaptive. */
const val PREF_CA_ADAPTIVE_ONLY = "glint_ca_adaptive_only"

object ServiceManager {
    private var service: AirPodsService? = null

    @Synchronized
    fun getService(): AirPodsService? {
        return service
    }

    @Synchronized
    fun setService(service: AirPodsService?) {
        this.service = service
    }
}

// @Suppress("unused")
class AirPodsService : Service(), SharedPreferences.OnSharedPreferenceChangeListener {
    var macAddress = ""
    var localMac = ""
    lateinit var aacpManager: AACPManager
    lateinit var attManager: ATTManagerv2
    var airpodsInstance: AirPodsInstance? = null
    var cameraActive = false
    private var disconnectedBecauseReversed = false
    private var otherDeviceTookOver = false

    data class ServiceConfig(
        var deviceName: String = "AirPods",
        var earDetectionEnabled: Boolean = true,
        var conversationalAwarenessPauseMusic: Boolean = false,
        var showPhoneBatteryInWidget: Boolean = true,
        var relativeConversationalAwarenessVolume: Boolean = true,
        var headGestures: Boolean = true,
        var disconnectWhenNotWearing: Boolean = false,
        var conversationalAwarenessVolume: Int = 43,
        var qsClickBehavior: String = "cycle",
        var bleOnlyMode: Boolean = false,

        // AirPods state-based takeover
        var takeoverWhenDisconnected: Boolean = true,
        var takeoverWhenIdle: Boolean = true,
        var takeoverWhenMusic: Boolean = false,
        var takeoverWhenCall: Boolean = true,

        // Phone state-based takeover
        var takeoverWhenRingingCall: Boolean = true,
        var takeoverWhenMediaStart: Boolean = true,

        var leftSinglePressAction: StemAction = StemAction.defaultActions[StemPressType.SINGLE_PRESS]!!,
        var rightSinglePressAction: StemAction = StemAction.defaultActions[StemPressType.SINGLE_PRESS]!!,

        var leftDoublePressAction: StemAction = StemAction.defaultActions[StemPressType.DOUBLE_PRESS]!!,
        var rightDoublePressAction: StemAction = StemAction.defaultActions[StemPressType.DOUBLE_PRESS]!!,

        var leftTriplePressAction: StemAction = StemAction.defaultActions[StemPressType.TRIPLE_PRESS]!!,
        var rightTriplePressAction: StemAction = StemAction.defaultActions[StemPressType.TRIPLE_PRESS]!!,

        var leftLongPressAction: StemAction = StemAction.defaultActions[StemPressType.LONG_PRESS]!!,
        var rightLongPressAction: StemAction = StemAction.defaultActions[StemPressType.LONG_PRESS]!!,

        var cameraAction: StemPressType? = null,

        // AirPods device information
        var airpodsName: String = "",
        var airpodsModelNumber: String = "",
        var airpodsManufacturer: String = "",
        var airpodsSerialNumber: String = "",
        var airpodsLeftSerialNumber: String = "",
        var airpodsRightSerialNumber: String = "",
        var airpodsVersion1: String = "",
        var airpodsVersion2: String = "",
        var airpodsVersion3: String = "",
        var airpodsHardwareRevision: String = "",
        var airpodsUpdaterIdentifier: String = "",

        // phone's mac, needed for tipi
        var selfMacAddress: String = ""
    )

    private lateinit var config: ServiceConfig

    inner class LocalBinder : Binder() {
        fun getService(): AirPodsService = this@AirPodsService
    }

    private lateinit var sharedPreferencesLogs: SharedPreferences
    private lateinit var sharedPreferences: SharedPreferences
    private val packetLogKey = "packet_log"
    private val _packetLogsFlow = MutableStateFlow<Set<String>>(emptySet())
    val packetLogsFlow: StateFlow<Set<String>> get() = _packetLogsFlow

    private lateinit var telephonyManager: TelephonyManager
    private lateinit var phoneStateListener: TelephonyCallback
    private val maxLogEntries = 1000
    private val inMemoryLogs = mutableSetOf<String>()

    private var handleIncomingCallOnceConnected = false

    lateinit var bleManager: BLEManager

    companion object {
        init {
            System.loadLibrary("bluetooth_socket")
        }
    }

    private val bleStatusListener = object : BLEManager.AirPodsStatusListener {
        @SuppressLint("NewApi")
        override fun onDeviceStatusChanged(
            device: BLEManager.AirPodsStatus, previousStatus: BLEManager.AirPodsStatus?
        ) {
            if (!airPodsChosen()) return // other headphones chosen: AirPods nearby change nothing
            if (device.connectionState == "Disconnected" && BluetoothConnectionManager.aacpSocket?.isConnected != true) {
                val now = System.currentTimeMillis()
                val savedMac = sharedPreferences.getString("mac_address", "") ?: ""
                // Only attempt an L2CAP reconnect if Android already shows an audio link up;
                // never page disconnected AirPods every 30 s over BR/EDR.
                if (savedMac.isNotEmpty() && now - lastBleTriggeredAttempt > 30_000 && reconnectJob?.isActive != true) {
                    try {
                        val target = bluetoothAdapterOrNull()?.getRemoteDevice(savedMac)
                        if (target != null && isAudioLinkUp(target)) {
                            lastBleTriggeredAttempt = now
                            startReconnectLoop(target, likelyOnly = true, force = false)
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not start BLE-triggered connection: ${e.message}")
                    }
                }
            }
            if (BluetoothConnectionManager.aacpSocket?.isConnected == true) return
            syncBatteryFromBle(bleManager.getMostRecentStatus())
            updateBattery()
        }

        override fun onBroadcastFromNewAddress(device: BLEManager.AirPodsStatus) {
            Log.d(TAG, "New address detected")
        }

        override fun onLidStateChanged(
            lidOpen: Boolean,
        ) {
            if (!airPodsChosen()) return
            if (lidOpen) {
                Log.d(TAG, "Lid opened")
                val status = bleManager.getMostRecentStatus()
                val l2capUp = BluetoothConnectionManager.aacpSocket?.isConnected == true
                if (!l2capUp) {
                    syncBatteryFromBle(status)
                }
                pushOverlaySnapshot(lidOpen = true)
                updateBattery()
                refreshNotification(force = true)
                val bothInEar = if (l2capUp) {
                    val ears = earDetectionNotification.status
                    ears.getOrNull(0) == 0x00.toByte() && ears.getOrNull(1) == 0x00.toByte()
                } else {
                    status?.isLeftInEar == true && status.isRightInEar
                }
                if (cardGate.onLidOpened(SystemClock.elapsedRealtime(), bothInEar)) {
                    showPopup(this@AirPodsService)
                }
            } else {
                Log.d(TAG, "Lid closed")
                pushOverlaySnapshot(lidOpen = false)
                cardGate.onLidClosed(SystemClock.elapsedRealtime())
                GlintOverlays.dismissCard(animated = true)
                refreshNotification(force = true)
            }
        }

        override fun onEarStateChanged(
            device: BLEManager.AirPodsStatus, leftInEar: Boolean, rightInEar: Boolean
        ) {
            Log.d(TAG, "Ear state changed - Left: $leftInEar, Right: $rightInEar")
            if (!airPodsChosen()) return
            // While L2CAP is still connecting after the case opens (or in BLE-only mode),
            // act on the BLE ear sensor right away so putting a bud in starts audio/music immediately.
            if (BluetoothConnectionManager.aacpSocket?.isConnected != true || config.bleOnlyMode) {
                if (this@AirPodsService.device == null) {
                    val savedMac = sharedPreferences.getString("mac_address", null)?.takeIf { it.isNotBlank() }
                    if (savedMac != null) {
                        this@AirPodsService.device = runCatching { bluetoothAdapterOrNull()?.getRemoteDevice(savedMac) }.getOrNull()
                    }
                }
                val packet = byteArrayOf(
                    0x04, 0x00, 0x04, 0x00, 0x06, 0x00,
                    if (leftInEar) 0x00 else 0x01,
                    if (rightInEar) 0x00 else 0x01,
                )
                processEarDetectionChange(packet)
                pushOverlaySnapshot()
            }
        }

        override fun onBatteryChanged(device: BLEManager.AirPodsStatus) {
            if (!airPodsChosen()) return
            if (BluetoothConnectionManager.aacpSocket?.isConnected == true) return
            syncBatteryFromBle(bleManager.getMostRecentStatus())
            updateBattery()
            Log.d(TAG, "Battery changed")
        }

        override fun onDeviceDisappeared() {
            if (!airPodsChosen()) return
            Log.d(TAG, "All disappeared")
            overlayLidOpen = false
            updateNotificationContent(
                false
            )
        }
    }

    /** Copies BLE proximity battery readings into [batteryNotification], keeping last known levels when a nibble is absent. */
    private fun syncBatteryFromBle(status: BLEManager.AirPodsStatus?) {
        status ?: return
        val current = batteryNotification.getBattery()
        val prevLeft = current.find { it.component == BatteryComponent.LEFT }?.level ?: 0
        val prevRight = current.find { it.component == BatteryComponent.RIGHT }?.level ?: 0
        val prevCase = current.find { it.component == BatteryComponent.CASE }?.level ?: 0
        batteryNotification.setBatteryDirect(
            leftLevel = status.leftBattery ?: prevLeft,
            leftCharging = status.isLeftCharging,
            rightLevel = status.rightBattery ?: prevRight,
            rightCharging = status.isRightCharging,
            caseLevel = status.caseBattery ?: prevCase,
            caseCharging = status.isCaseCharging,
        )
    }

    fun isBluetoothSocketExempted(): Boolean {
        return try {
            BluetoothSocket::class.java.declaredConstructors // will throw if still blocked
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }


    @SuppressLint("MissingPermission", "UnspecifiedRegisterReceiverFlag", "HardwareIds")
    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "lib exempt worked: ${isBluetoothSocketExempted()}")

        sharedPreferencesLogs = getSharedPreferences("packet_logs", MODE_PRIVATE)

        inMemoryLogs.addAll(
            sharedPreferencesLogs.getStringSet(packetLogKey, emptySet()) ?: emptySet()
        )
        _packetLogsFlow.value = inMemoryLogs.toSet()

        sharedPreferences = getSharedPreferences("settings", MODE_PRIVATE)
        initializeConfig()

        aacpManager = AACPManager()
        initializeAACPManagerCallback()
        // Whatever the screens show for the listening mode (a tap on its way, or put back after the
        // AirPods didn't take it) reaches the islands, the tile and the widget at once.
        aacpManager.registerControlCommandListener(
            AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE,
            object : AACPManager.ControlCommandListener {
                override fun onControlCommandReceived(controlCommand: AACPManager.ControlCommand) {
                    Handler(Looper.getMainLooper()).post {
                        pushOverlaySnapshot()
                        updateNoiseControlWidget()
                        runCatching { android.service.quicksettings.TileService.requestListeningState(this@AirPodsService, android.content.ComponentName(this@AirPodsService, AirPodsQSService::class.java)) }
                    }
                }
            },
        )

        attManager = ATTManagerv2()

        sharedPreferences.registerOnSharedPreferenceChangeListener(this)
        HeartLink.attach(this, serviceScope)
        HeartLocal.attach(this, serviceScope, object : HeartLocal.Host {
            override fun requestLive(ms: Long) = liveHeartRate(ms)
            override fun airpodsConnected() = BluetoothConnectionManager.aacpSocket?.isConnected == true
        })
        VolumeGuard.attach(this)

        localMac = config.selfMacAddress.takeIf(SmartAudioRules::isRealLocalMac).orEmpty()
        if (localMac.isEmpty()) {
            if (checkSelfPermission("android.permission.LOCAL_MAC_ADDRESS") == PackageManager.PERMISSION_GRANTED) {
                val bluetoothManager = getSystemService(BluetoothManager::class.java)
                val bluetoothAdapter = bluetoothManager.adapter
                val addr = bluetoothAdapter?.address.orEmpty()
                if (SmartAudioRules.isRealLocalMac(addr)) {
                    localMac = addr
                    config.selfMacAddress = localMac
                    sharedPreferences.edit { putString("self_mac_address", localMac) }
                }
            } else {
                // Only probe root shell when the Xposed Apple VendorID hook is actually active.
                val now = System.currentTimeMillis()
                val hasVendorHook = XposedRemotePrefProvider.create().getBoolean("vendor_id_hook", false)
                if (hasVendorHook && now - sharedPreferences.getLong("self_mac_tried_at", 0L) > 24 * 60 * 60 * 1000L) {
                    sharedPreferences.edit { putLong("self_mac_tried_at", now) }
                    serviceScope.launch {
                        val mac = readOwnMacWithRoot()
                        if (SmartAudioRules.isRealLocalMac(mac)) {
                            localMac = mac
                            config.selfMacAddress = mac
                            sharedPreferences.edit { putString("self_mac_address", mac) }
                        }
                    }
                }
            }
        }

        ServiceManager.setService(this)
        me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.airPodsMicBridge =
            object : me.kavishdevar.librepods.flow.dictation.bridge.AirPodsMicBridge {
                override fun isAirPodsConnected(): Boolean =
                    BluetoothConnectionManager.aacpSocket?.isConnected == true

                override fun startNativeMic(onPcm: (ByteArray, Int, Int) -> Unit): Boolean {
                    AirPodsRecorder.pcmTap = onPcm
                    val ok = startRecording()
                    if (!ok) AirPodsRecorder.pcmTap = null
                    return ok
                }

                override fun stopNativeMic() {
                    AirPodsRecorder.pcmTap = null
                    stopRecording()
                }
            }
        startForegroundNotification()
        serviceScope.launch { GlintStatus.link.collect { refreshNotification() } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            initGestureDetector()
        } else {
            gestureDetector = null
            config.headGestures = false
            sharedPreferences.edit { putBoolean("head_gestures", false) }
            Log.d(TAG, "Head gestures disabled as device is running Android 9 or below")
        }

        bleManager = BLEManager(this)
        bleManager.setAirPodsStatusListener(bleStatusListener)

        sharedPreferences = getSharedPreferences("settings", MODE_PRIVATE)

        with(sharedPreferences) {
            edit {
                if (!contains(SmartAudioRules.PREF_CASE_POPUP)) putBoolean(
                    SmartAudioRules.PREF_CASE_POPUP, true
                )
                if (!contains("conversational_awareness_pause_music")) putBoolean(
                    "conversational_awareness_pause_music", false
                )
                if (!contains(SmartAudioRules.PREF_CA_SMART_SPEECH)) putBoolean(
                    SmartAudioRules.PREF_CA_SMART_SPEECH, true
                )
                if (!contains(SmartAudioRules.PREF_CALL_TRANSPARENCY)) putBoolean(
                    SmartAudioRules.PREF_CALL_TRANSPARENCY, true
                )
                if (!contains("personalized_volume")) putBoolean("personalized_volume", false)
                if (!contains("automatic_ear_detection")) putBoolean("automatic_ear_detection", true)
                if (!contains("long_press_nc")) putBoolean("long_press_nc", true)
                if (!contains("show_phone_battery_in_widget")) putBoolean(
                    "show_phone_battery_in_widget", true
                )
                if (!contains("single_anc")) putBoolean("single_anc", true)
                if (!contains("long_press_transparency")) putBoolean(
                    "long_press_transparency", true
                )
                if (!contains("conversational_awareness")) putBoolean(
                    "conversational_awareness", true
                )
                if (!contains("relative_conversational_awareness_volume")) putBoolean(
                    "relative_conversational_awareness_volume", true
                )
                if (!contains("long_press_adaptive")) putBoolean("long_press_adaptive", true)
                if (!contains("loud_sound_reduction")) putBoolean("loud_sound_reduction", true)
                if (!contains("long_press_off")) putBoolean("long_press_off", false)
                if (!contains("volume_control")) putBoolean("volume_control", true)
                if (!contains("head_gestures")) putBoolean("head_gestures", true)
                if (!contains("disconnect_when_not_wearing")) putBoolean(
                    "disconnect_when_not_wearing", false
                )

                // AirPods state-based takeover
                if (!contains("takeover_when_disconnected")) putBoolean(
                    "takeover_when_disconnected", false
                )
                if (!contains("takeover_when_idle")) putBoolean("takeover_when_idle", false)
                if (!contains("takeover_when_music")) putBoolean("takeover_when_music", false)
                if (!contains("takeover_when_call")) putBoolean("takeover_when_call", false)

                // Phone state-based takeover
                if (!contains("takeover_when_ringing_call")) putBoolean(
                    "takeover_when_ringing_call", false
                )
                if (!contains("takeover_when_media_start")) putBoolean(
                    "takeover_when_media_start", false
                )

                if (!contains("adaptive_strength")) putInt("adaptive_strength", 51)
                if (!contains("tone_volume")) putInt("tone_volume", 75)
                if (!contains("conversational_awareness_volume")) putInt(
                    "conversational_awareness_volume", 43
                )

                if (!contains("qs_click_behavior")) putString("qs_click_behavior", "cycle")
                if (!contains("name")) putString("name", "AirPods")

                if (!contains("left_single_press_action")) putString(
                    "left_single_press_action",
                    StemAction.defaultActions[StemPressType.SINGLE_PRESS]!!.name
                )
                if (!contains("right_single_press_action")) putString(
                    "right_single_press_action",
                    StemAction.defaultActions[StemPressType.SINGLE_PRESS]!!.name
                )
                if (!contains("left_double_press_action")) putString(
                    "left_double_press_action",
                    StemAction.defaultActions[StemPressType.DOUBLE_PRESS]!!.name
                )
                if (!contains("right_double_press_action")) putString(
                    "right_double_press_action",
                    StemAction.defaultActions[StemPressType.DOUBLE_PRESS]!!.name
                )
                if (!contains("left_triple_press_action")) putString(
                    "left_triple_press_action",
                    StemAction.defaultActions[StemPressType.TRIPLE_PRESS]!!.name
                )
                if (!contains("right_triple_press_action")) putString(
                    "right_triple_press_action",
                    StemAction.defaultActions[StemPressType.TRIPLE_PRESS]!!.name
                )
                if (!contains("left_long_press_action")) putString(
                    "left_long_press_action",
                    StemAction.defaultActions[StemPressType.LONG_PRESS]!!.name
                )
                if (!contains("right_long_press_action")) putString(
                    "right_long_press_action",
                    StemAction.defaultActions[StemPressType.LONG_PRESS]!!.name
                )
                if (!contains("camera_action")) putString("camera_action", "SINGLE_PRESS")

            }
        }

        initializeConfig()

        externalBroadcastReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == "me.kavishdevar.librepods.SET_ANC_MODE") {
                    if (intent.hasExtra("mode")) {
                        val mode = intent.getIntExtra("mode", -1)
                        if (mode in 1..4) {
                            aacpManager.sendControlCommand(
                                AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
                                mode
                            )
                        }
                    } else {
                        val currentMode = CommandFeedback.pending ?: ancNotification.status
                        val defaultMask = if (supportsAdaptiveAudio()) 0b1111 else 0b0111
                        val configByte = sharedPreferences.getInt("long_press_byte", defaultMask)
                        val allowOffModeValue =
                            aacpManager.controlCommandStatusList.find { it.identifier == AACPManager.Companion.ControlCommandIdentifiers.ALLOW_OFF_OPTION }
                        val allowOffMode =
                            allowOffModeValue?.value?.takeIf { it.isNotEmpty() }?.get(0) == 0x01.toByte() || sharedPreferences.getBoolean("off_listening_mode", true)
                        val effectiveMask = if (supportsAdaptiveAudio()) configByte else (configByte and 0b0111)
                        val nextMode = getNextMode(currentMode = currentMode, configByte = effectiveMask, allowOffMode)

                        aacpManager.sendControlCommand(
                            AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
                            nextMode
                        )
                        Log.d(
                            TAG,
                            "Cycling ANC mode from $currentMode to $nextMode"
                        )
                    }
                } else  if (intent?.action == "me.kavishdevar.librepods.CONVO_DETECT") {
                    if (intent.hasExtra("enabled")) {
                        val enabled = intent.getBooleanExtra("enabled", false)
                        aacpManager.sendControlCommand(
                            AACPManager.Companion.ControlCommandIdentifiers.CONVERSATION_DETECT_CONFIG.value,
                            enabled
                        )
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(externalBroadcastReceiver, externalBroadcastFilter, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(
                externalBroadcastReceiver, externalBroadcastFilter
            )
        }
        val audioManager = this@AirPodsService.getSystemService(AUDIO_SERVICE) as AudioManager
        MediaController.initialize(
            audioManager, this@AirPodsService.getSharedPreferences(
                "settings", MODE_PRIVATE
            )
        )
        // Follow audio mode changes so VoIP calls (WhatsApp/Discord/Meet/Zoom) also get Call Auto-Transparency.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val modeListener = AudioManager.OnModeChangedListener { mode ->
                val activeCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                if (activeCall) {
                    gestureDetector?.stopDetection()
                    onCallAudioStarted()
                } else if (!isInCall && mode == AudioManager.MODE_NORMAL) {
                    onCallAudioEnded()
                }
            }
            audioModeListener = modeListener
            runCatching { audioManager.addOnModeChangedListener(mainExecutor, modeListener) }
        }
        // Watch Bluetooth A2DP / LE Audio outputs so One UI 9 connects wake L2CAP and A2DP auto-resume promptly.
        val devCallback = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                val btOut = addedDevices.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (!btOut) return
                if (airPodsChosen()) {
                    if (waitingForA2dpToPlay && isA2dpOutputReady(device)) {
                        waitingForA2dpToPlay = false
                        unregisterA2dpConnectionReceiver()
                        MediaController.sendPlay(replayWhenPaused = true)
                    }
                    if (BluetoothConnectionManager.aacpSocket?.isConnected != true) {
                        scanConnectedAudioDevices()
                    }
                } else {
                    HeadphoneLink.refresh(this@AirPodsService)
                }
            }
        }
        audioDeviceCallback = devCallback
        runCatching { audioManager.registerAudioDeviceCallback(devCallback, Handler(Looper.getMainLooper())) }

        // What's playing, for the island's music controls and its "something started" moment.
        NowPlaying.attach(this)
        serviceScope.launch(Dispatchers.Main) {
            var previous = NowPlaying.state.value
            NowPlaying.state.collect { now ->
                onTrackChanged(previous, now)
                previous = now
            }
        }

        sharedPreferences = getSharedPreferences("settings", MODE_PRIVATE)
        macAddress = sharedPreferences.getString("mac_address", "") ?: ""

        telephonyManager = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
        phoneStateListener = object: TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> {
                        val leAvailableForAudio = budsWorn() ||
                            bleManager.getMostRecentStatus()?.isLeftInEar == true ||
                            bleManager.getMostRecentStatus()?.isRightInEar == true
                        if (leAvailableForAudio) serviceScope.launch {
                            takeOver("call")
                        }
                        if (config.headGestures) {
                            handleIncomingCall()
                        }
                    }

                    TelephonyManager.CALL_STATE_OFFHOOK -> {
                        // Immediately disarm head-gesture detection once answered so shaking your head
                        // during conversation can never hang up an active call.
                        gestureDetector?.stopDetection()
                        handleIncomingCallOnceConnected = false
                        val leAvailableForAudio = budsWorn() ||
                            bleManager.getMostRecentStatus()?.isLeftInEar == true ||
                            bleManager.getMostRecentStatus()?.isRightInEar == true
                        if (leAvailableForAudio) serviceScope.launch {
                            takeOver("call")
                        }
                        isInCall = true
                        onCallAudioStarted()
                    }

                    TelephonyManager.CALL_STATE_IDLE -> {
                        isInCall = false
                        handleIncomingCallOnceConnected = false
                        gestureDetector?.stopDetection()
                        onCallAudioEnded()
                    }
                }
            }
        }
        ensureTelephonyRegistered()

        widgetMobileBatteryEnabled = config.showPhoneBatteryInWidget
        val batteryChangedIntentFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                BatteryChangedIntentReceiver, batteryChangedIntentFilter, RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(
                BatteryChangedIntentReceiver, batteryChangedIntentFilter
            )
        }
        val serviceIntentFilter = IntentFilter().apply {
            addAction("android.bluetooth.device.action.ACL_CONNECTED")
            addAction("android.bluetooth.device.action.ACL_DISCONNECTED")
            addAction("android.bluetooth.device.action.BOND_STATE_CHANGED")
            addAction("android.bluetooth.device.action.NAME_CHANGED")
            addAction("android.bluetooth.adapter.action.CONNECTION_STATE_CHANGED")
            addAction("android.bluetooth.adapter.action.STATE_CHANGED")
            addAction("android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED")
            addAction("android.bluetooth.headset.action.VENDOR_SPECIFIC_HEADSET_EVENT")
            addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED")
            addAction("android.bluetooth.a2dp.profile.action.PLAYING_STATE_CHANGED")
            addAction("android.bluetooth.device.action.UUID")
        }

        connectionReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == AirPodsNotifications.AIRPODS_CONNECTION_DETECTED) {
                    device = intent.getParcelableExtra("device", BluetoothDevice::class.java)
                        ?: return

                    Log.d(TAG, "${config.deviceName} connection detected")
                    device?.let { onBluetoothDeviceEvent(it) }

                } else if (intent?.action == AirPodsNotifications.AIRPODS_DISCONNECTED) {
                    // This broadcast can arrive after a fresh reconnect already succeeded;
                    // only tear down if the channel is really gone.
                    if (BluetoothConnectionManager.aacpSocket?.isConnected == true) return
                    device = null
                    chargingKnown = null
                    onHeartRateLinkLost()
                    if (AirPodsRecorder.state.value.recording) AirPodsRecorder.end()
                    cardGate.reset()
                    batteryEstimator.reset()
                    BatteryTimeLeft.publish(null)
                    updateNotificationContent(false)
                    aacpManager.disconnected()
                    BluetoothConnectionManager.aacpSocket = null
                    BluetoothConnectionManager.attSocket = null
                    updateBatteryWidget()
                    updateNoiseControlWidget()
                }
            }
        }
        val islandReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == "me.kavishdevar.librepods.cross_device_island") {
                    showIsland(
                        this@AirPodsService,
                        budsLevelForIsland()
                    )
                } else if (intent?.action == AirPodsNotifications.DISCONNECT_RECEIVERS) {
                    try {
                        context?.unregisterReceiver(this)
                    } catch (_: Exception) {}
                }
            }
        }
        showIslandReceiver = islandReceiver

        val showIslandIntentFilter = IntentFilter().apply {
            addAction("me.kavishdevar.librepods.cross_device_island")
            addAction(AirPodsNotifications.DISCONNECT_RECEIVERS)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(islandReceiver, showIslandIntentFilter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(
                islandReceiver, showIslandIntentFilter
            )
        }

        val deviceIntentFilter = IntentFilter().apply {
            addAction(AirPodsNotifications.AIRPODS_CONNECTION_DETECTED)
            addAction(AirPodsNotifications.AIRPODS_DISCONNECTED)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(connectionReceiver, deviceIntentFilter, RECEIVER_NOT_EXPORTED)
            registerReceiver(bluetoothReceiver, serviceIntentFilter, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(
                connectionReceiver, deviceIntentFilter
            )
            registerReceiver(bluetoothReceiver, serviceIntentFilter)
        }

        // Pick up AirPods that are already connected (service restarted, phone rebooted, app
        // updated). The proxies call scanConnectedAudioDevices() once they are ready.
        if (hasBluetoothConnectPermission()) {
            if (bluetoothAdapterOrNull()?.isEnabled == false) GlintStatus.set(LinkState.BluetoothOff)
            openProfileProxies()
        } else {
            GlintStatus.set(LinkState.NoPermission)
        }

        // Keep scanner startup tied to this service. A detached IO coroutine could start a
        // new scan after onDestroy() had already stopped it, leaving a battery-consuming scan.
        serviceScope.launch(Dispatchers.IO) {
            updateBleDevicePowerMode()
            bleManager.startScanning()
        }

        // Other headphones (Beats Solo 4 and the rest): their own light path, and the switch
        // between devices when the choice changes.
        HeadphoneLink.probe = { address -> headphoneConnected(address) }
        bleManager.headphoneBeaconListener = { HeadphoneLink.onBeacon(it) }
        HeadphoneLink.start(this)
        serviceScope.launch(Dispatchers.Main) {
            HeadphoneLink.state.collect { updateBleDevicePowerMode() }
        }
        serviceScope.launch(Dispatchers.Main) {
            var previous = DeviceChoice.load(this@AirPodsService)
            DeviceChoice.chosen.collect { now ->
                if (now != previous) onDeviceChoiceChanged(previous, now)
                previous = now
            }
        }
    }

    private var showIslandReceiver: BroadcastReceiver? = null
    private var telephonyRegistered = false
    private var audioModeListener: AudioManager.OnModeChangedListener? = null
    private var audioDeviceCallback: android.media.AudioDeviceCallback? = null

    // Smart temporary listening-mode state (Call Auto-Transparency & One-Bud Transparency).
    private var modeBeforeCall: Int? = null
    private var modeBeforeOneBud: Int? = null
    private var modeChangedManuallyDuringCall = false
    private var modeChangedManuallyDuringOneBud = false
    private var lastAutoSentListeningMode: Int? = null

    private fun ensureTelephonyRegistered() {
        if (telephonyRegistered) return
        if (checkSelfPermission("android.permission.READ_PHONE_STATE") == PackageManager.PERMISSION_GRANTED) {
            runCatching {
                telephonyManager.registerTelephonyCallback(mainExecutor, phoneStateListener)
                telephonyRegistered = true
            }
        }
    }

    private fun updateBleDevicePowerMode() {
        if (!this::bleManager.isInitialized) return
        val airPods = airPodsChosen()
        val hp = HeadphoneLink.state.value
        val beatsHasNativeBattery = !airPods && hp.connected && hp.source == HeadphoneState.BatterySource.Android
        bleManager.setDevicePowerMode(airPodsChosen = airPods, beatsBatteryReady = beatsHasNativeBattery)
    }

    /** True when either AirPod is currently worn (used by MediaController to avoid retrying play after bud removal). */
    fun isAnyBudInEar(): Boolean {
        val ears = earDetectionNotification.status
        return ears.getOrNull(0) == 0x00.toByte() || ears.getOrNull(1) == 0x00.toByte()
    }

    /** Runs multi-device takeover off the main thread when vendor hook is enabled. */
    fun takeOverAsync(reason: String) {
        serviceScope.launch(Dispatchers.IO) { takeOver(reason) }
    }

    private fun onCallAudioStarted() {
        if (!airPodsChosen() || BluetoothConnectionManager.aacpSocket?.isConnected != true) return
        if (modeBeforeCall != null) return
        val enabled = sharedPreferences.getBoolean(SmartAudioRules.PREF_CALL_TRANSPARENCY, true)
        val ears = earDetectionNotification.status
        val currentMode = CommandFeedback.pending ?: ancNotification.status
        val handedOff = SmartAudioRules.handoffOneBudToCall(
            callTransparencyEnabled = enabled,
            modeBeforeOneBud = modeBeforeOneBud,
            modeChangedManuallyDuringOneBud = modeChangedManuallyDuringOneBud,
            currentMode = currentMode,
        )
        if (handedOff != null) {
            modeBeforeCall = handedOff
            modeChangedManuallyDuringCall = false
            modeBeforeOneBud = null
            modeChangedManuallyDuringOneBud = false
            return
        }
        if (SmartAudioRules.shouldSwitchToCallTransparency(
                enabled = enabled,
                currentMode = currentMode,
                leftInEar = ears.getOrNull(0) == 0x00.toByte(),
                rightInEar = ears.getOrNull(1) == 0x00.toByte(),
            )
        ) {
            modeBeforeCall = currentMode
            modeChangedManuallyDuringCall = false
            lastAutoSentListeningMode = SmartAudioRules.MODE_TRANSPARENCY
            aacpManager.sendControlCommand(
                AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
                SmartAudioRules.MODE_TRANSPARENCY,
            )
        }
    }

    private fun onCallAudioEnded() {
        val saved = modeBeforeCall ?: return
        val manuallyChanged = modeChangedManuallyDuringCall
        modeBeforeCall = null
        modeChangedManuallyDuringCall = false
        if (!airPodsChosen() || BluetoothConnectionManager.aacpSocket?.isConnected != true) return
        val currentMode = CommandFeedback.pending ?: ancNotification.status
        if (!SmartAudioRules.shouldRestoreTemporaryMode(saved, currentMode, manuallyChanged)) return
        val ears = earDetectionNotification.status
        val oneBudEnabled = sharedPreferences.getBoolean(SmartAudioRules.PREF_ONE_BUD_TRANSPARENCY, false)
        if (SmartAudioRules.shouldReturnCallModeToOneBud(
                oneBudTransparencyEnabled = oneBudEnabled,
                savedMode = saved,
                leftInEar = ears.getOrNull(0) == 0x00.toByte(),
                rightInEar = ears.getOrNull(1) == 0x00.toByte(),
            )
        ) {
            modeBeforeOneBud = saved
            modeChangedManuallyDuringOneBud = false
            return
        }
        lastAutoSentListeningMode = saved
        aacpManager.sendControlCommand(
            AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
            saved,
        )
    }

    private fun airPodsChosen(): Boolean = DeviceChoice.followsAirPods(this)

    /** Whether [address] is connected for audio, from the profile proxies (null if they aren't ready). */
    @SuppressLint("MissingPermission")
    private fun headphoneConnected(address: String): Boolean? {
        if (a2dpProxy == null && headsetProxy == null) return null
        return try {
            val device = bluetoothAdapterOrNull()?.getRemoteDevice(address) ?: return null
            a2dpProxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED ||
                headsetProxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        } catch (_: Exception) { null }
    }

    /**
     * The user picked a different device. Leaving AirPods closes their control channel (the
     * sound stays), so ear detection, takeover and listening modes can't act on the new
     * device's music; coming back to AirPods looks for them again.
     */
    private fun onDeviceChoiceChanged(before: ChosenDevice, now: ChosenDevice) {
        Log.d(TAG, "Device choice: ${before.kind} -> ${now.kind}")
        if (before.isAirPods && !now.isAirPods) {
            releaseAirPodsLink()
        }
        if (now.isAirPods) {
            userRequestedDisconnect = false
            HeadphoneLink.refresh(this)
            pushOverlaySnapshot()
            scanConnectedAudioDevices()
        } else {
            HeadphoneLink.refresh(this)
            pushOverlaySnapshot()
        }
        updateBleDevicePowerMode()
        VolumeGuard.check()
        updateBatteryWidget()
        updateNoiseControlWidget()
    }

    /** Shared off-main teardown of the AirPods L2CAP/ATT links and transient session state. */
    private fun teardownAirPodsLink() {
        val aacp = BluetoothConnectionManager.aacpSocket
        val att = BluetoothConnectionManager.attSocket
        BluetoothConnectionManager.aacpSocket = null
        BluetoothConnectionManager.attSocket = null
        if (this::bleManager.isInitialized) {
            bleManager.setControlChannelConnected(false)
        }
        onHeartRateLinkLost()
        AirPodsRecorder.end()
        MediaController.cancelConversationDucking(restoreVolume = true)
        cardGate.reset()
        wasCasePresent = null
        modeBeforeCall = null
        modeBeforeOneBud = null
        modeChangedManuallyDuringCall = false
        modeChangedManuallyDuringOneBud = false
        lastAutoSentListeningMode = null
        if (aacp != null || att != null) {
            serviceScope.launch(Dispatchers.IO) {
                if (aacp != null) runCatching { aacp.close() }
                attManager.disconnected()
            }
            aacpManager.disconnected()
            updateNotificationContent(false)
            sendBroadcast(Intent(AirPodsNotifications.AIRPODS_DISCONNECTED).setPackage(packageName))
        }
        GlintStatus.set(LinkState.Idle)
    }

    /** Closes only the AirPods control channel (not the audio) and stops it coming back by itself. */
    private fun releaseAirPodsLink() {
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        disconnectCheckJob?.cancel()
        teardownAirPodsLink()
    }

    @Suppress("unused")
    fun cameraOpened() {
        Log.d(TAG, "Camera opened, gonna handle stem presses and take action if visible")
        cameraActive = true
        setupStemActions()
    }

    @Suppress("unused")
    fun cameraClosed() {
        cameraActive = false
        setupStemActions()
    }

    fun isCustomAction(
        action: StemAction?, default: StemAction?
    ): Boolean {
        return action != default
    }

    fun setupStemActions() {
        val singlePressDefault = StemAction.defaultActions[StemPressType.SINGLE_PRESS]
        val doublePressDefault = StemAction.defaultActions[StemPressType.DOUBLE_PRESS]
        val triplePressDefault = StemAction.defaultActions[StemPressType.TRIPLE_PRESS]
        val longPressDefault = StemAction.defaultActions[StemPressType.LONG_PRESS]

        val singlePressCustomized =
            isCustomAction(config.leftSinglePressAction, singlePressDefault) || isCustomAction(
                config.rightSinglePressAction, singlePressDefault
            ) || (cameraActive && config.cameraAction == StemPressType.SINGLE_PRESS)
        val doublePressCustomized =
            isCustomAction(config.leftDoublePressAction, doublePressDefault) || isCustomAction(
                config.rightDoublePressAction, doublePressDefault
            )
        val triplePressCustomized =
            isCustomAction(config.leftTriplePressAction, triplePressDefault) || isCustomAction(
                config.rightTriplePressAction, triplePressDefault
            )
        val longPressCustomized = isCustomAction(
            config.leftLongPressAction, longPressDefault
        ) || isCustomAction(
            config.rightLongPressAction, longPressDefault
        ) || (cameraActive && config.cameraAction == StemPressType.LONG_PRESS)
        Log.d(
            TAG,
            "Setting up stem actions: Single Press Customized: $singlePressCustomized, Double Press Customized: $doublePressCustomized, Triple Press Customized: $triplePressCustomized, Long Press Customized: $longPressCustomized"
        )
        aacpManager.sendStemConfigPacket(
            singlePressCustomized,
            doublePressCustomized,
            triplePressCustomized,
            longPressCustomized,
        )
    }

    private var wasCasePresent: Boolean? = null

    @ExperimentalEncodingApi
    private fun initializeAACPManagerCallback() {
        aacpManager.setPacketCallback(object : AACPManager.PacketCallback {
            @SuppressLint("MissingPermission")
            override fun onBatteryInfoReceived(batteryInfo: ByteArray) {
                batteryNotification.setBattery(batteryInfo)
                val batteries = batteryNotification.getBattery()
                val ears = earDetectionNotification.status
                val leftInEar = ears.getOrNull(0) == 0x00.toByte()
                val rightInEar = ears.getOrNull(1) == 0x00.toByte()
                val caseItem = batteries.find { it.component == BatteryComponent.CASE }
                val casePresent = caseItem != null && caseItem.status != BatteryStatus.DISCONNECTED && caseItem.level > 0
                if (SmartAudioRules.caseWokeUp(
                        wasCasePresent = wasCasePresent,
                        nowCaseStatus = caseItem?.status ?: BatteryStatus.DISCONNECTED,
                        nowCaseLevel = caseItem?.level ?: 0,
                        leftInEar = leftInEar,
                        rightInEar = rightInEar,
                    )
                ) {
                    overlayLidOpen = true
                    if (cardGate.onLidOpened(SystemClock.elapsedRealtime(), bothInEar = leftInEar && rightInEar)) {
                        showPopup(this@AirPodsService)
                    }
                } else if (wasCasePresent == true && !casePresent) {
                    overlayLidOpen = false
                    cardGate.onLidClosed(SystemClock.elapsedRealtime())
                    GlintOverlays.dismissCard(animated = true)
                }
                wasCasePresent = casePresent

                updateTimeLeft()
                updateBattery()

                val leftStatus = batteries.find { it.component == BatteryComponent.LEFT }?.status ?: BatteryStatus.DISCONNECTED
                val rightStatus = batteries.find { it.component == BatteryComponent.RIGHT }?.status ?: BatteryStatus.DISCONNECTED
                val voiceActive = isInCall || MediaController.isVoiceOrCallActive()
                val audioUp = device?.let(::isAudioLinkUp) == true
                if (SmartAudioRules.shouldDisconnectAudioForCharging(leftStatus, rightStatus, leftInEar, rightInEar, voiceActive)) {
                    disconnectAudio(this@AirPodsService, device)
                } else if (SmartAudioRules.shouldConnectAudioOnBattery(
                        leftStatus = leftStatus,
                        rightStatus = rightStatus,
                        alreadyConnected = audioUp || otherDeviceTookOver || disconnectedBecauseReversed,
                        voiceOrCallActive = voiceActive,
                    )
                ) {
                    connectAudio(this@AirPodsService, device)
                }
            }

            override fun onEarDetectionReceived(earDetection: ByteArray) {
                processEarDetectionChange(earDetection)
                val list = earDetectionNotification.status
                Log.d(
                    "AirPodsParser",
                    "Ear Detection: ${list[0]} ${list[1]}"
                )
                sendBroadcast(Intent(AirPodsNotifications.EAR_DETECTION_DATA).apply {
                    val bytes = ByteArray(2)
                    bytes[0] = list[0]
                    bytes[1] = list[1]
                    putExtra("data", bytes)
                }.apply {
                    setPackage(packageName)
                })
                autoHeartRate()
                pushOverlaySnapshot()
                updateTimeLeft()
            }

            override fun onConversationAwarenessReceived(conversationAwareness: ByteArray) {
                conversationAwarenessNotification.setData(conversationAwareness)
                sendBroadcast(Intent(AirPodsNotifications.CA_DATA).apply {
                    putExtra("data", conversationAwarenessNotification.status)
                }.apply {
                    setPackage(packageName)
                })

                val ears = earDetectionNotification.status
                val allowConversation = SmartAudioRules.shouldAllowConversationAwareness(
                    voiceOrCallActive = isInCall || MediaController.isVoiceOrCallActive(),
                    leftInEar = ears.getOrNull(0) == 0x00.toByte(),
                    rightInEar = ears.getOrNull(1) == 0x00.toByte(),
                )
                if ((conversationAwarenessNotification.status == 1.toByte() || conversationAwarenessNotification.status == 2.toByte()) && allowConversation) {
                    MediaController.startSpeaking()
                } else if (conversationAwarenessNotification.status == 6.toByte() || conversationAwarenessNotification.status == 8.toByte() || conversationAwarenessNotification.status == 9.toByte()) {
                    MediaController.stopSpeaking()
                }

                Log.d(
                    "AirPodsParser",
                    "Conversation Awareness: ${conversationAwarenessNotification.status}"
                )
            }

            override fun onControlCommandReceived(controlCommand: ByteArray) {
                val command = AACPManager.ControlCommand.fromByteArray(controlCommand)
                when (command.identifier) {
                    AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value -> {
                        val previousMode = ancNotification.status
                        ancNotification.setStatus(byteArrayOf(command.value.takeIf { it.isNotEmpty() }
                            ?.get(0) ?: 0x00.toByte()))
                        pushOverlaySnapshot()
                        updateTimeLeft()
                        val mode = ancNotification.status
                        val firstReport = listeningModeReports++ == 0
                        if (!firstReport && mode in 1..4) {
                            if (lastAutoSentListeningMode == mode) {
                                lastAutoSentListeningMode = null
                            } else if (mode != previousMode) {
                                if (modeBeforeCall != null) modeChangedManuallyDuringCall = true
                                if (modeBeforeOneBud != null) modeChangedManuallyDuringOneBud = true
                            }
                        }
                        if (!firstReport && previousMode in 1..4 && mode in 1..4 && mode != previousMode && !appInForeground()) {
                            showIslandEvent(IslandEvent.ListeningMode(mode), IslandPrefs.Trigger.ListeningMode)
                        }
                        sendANCBroadcast()
                        updateNoiseControlWidget()
                        refreshNotification()
                        applyConversationAwarenessRule()
                    }
                    AACPManager.Companion.ControlCommandIdentifiers.CONVERSATION_DETECT_CONFIG.value -> {
                        applyConversationAwarenessRule()
                    }
                }
            }

            override fun onOwnershipChangeReceived(owns: Boolean) {
                if (!owns) {
                    val shouldYield = SmartAudioRules.shouldYieldOwnership(
                        vendorIdHook = XposedRemotePrefProvider.create().getBoolean("vendor_id_hook", false),
                        owns = false,
                        localMac = localMac,
                        audioSourceMac = aacpManager.audioSource?.mac,
                        audioSourceType = aacpManager.audioSource?.type,
                        connectedDevices = aacpManager.connectedDevices,
                        voiceOrCallActive = isInCall || MediaController.isVoiceOrCallActive(),
                    )
                    if (!shouldYield) {
                        Log.d(TAG, "Ignoring ownership=false (voice/call active or no Apple vendor hook / other device)")
                        return
                    }
                    MediaController.recentlyLostOwnership = true
                    Handler(Looper.getMainLooper()).postDelayed({
                        MediaController.recentlyLostOwnership = false
                    }, 3000)
                    Log.d(TAG, "ownership lost")
                    MediaController.sendPause()
                    MediaController.pausedForOtherDevice = true
                    otherDeviceTookOver = true
                    disconnectAudio(
                        this@AirPodsService, device
                    )
                }
            }

            override fun onOwnershipToFalseRequest(sender: String, reasonReverseTapped: Boolean) {
                // TODO: Show a reverse button, but that's a lot of effort -- i'd have to change the UI too, which i hate doing, and handle other device's reverses too, and disconnect audio etc... so for now, just pause the audio and show the island without asking to reverse.
                // handling reverse is a problem because we'd have to disconnect the audio, but there's no option connect audio again natively, so notification would have to be changed. I wish there was a way to just "change the audio output device".
                // (20 minutes later) i've done it nonetheless :]
                val senderName =
                    aacpManager.connectedDevices.find { it.mac == sender }?.type ?: "Other device"
                Log.d(
                    TAG,
                    "other device has hijacked the connection, reasonReverseTapped: $reasonReverseTapped"
                )
                aacpManager.sendControlCommand(
                    AACPManager.Companion.ControlCommandIdentifiers.OWNS_CONNECTION.value,
                    byteArrayOf(0x00)
                )
                otherDeviceTookOver = true
                disconnectAudio(
                    this@AirPodsService, device
                )
                if (reasonReverseTapped) {
                    Log.d(TAG, "reverse tapped, disconnecting audio")
                    disconnectedBecauseReversed = true
                    disconnectAudio(this@AirPodsService, device)
                    showIsland(
                        this@AirPodsService,
                        (batteryNotification.getBattery()
                            .find { it.component == BatteryComponent.LEFT }?.level
                            ?: 0).coerceAtMost(
                            batteryNotification.getBattery()
                                .find { it.component == BatteryComponent.RIGHT }?.level ?: 0
                        ),
                        IslandType.MOVED_TO_OTHER_DEVICE,
                        reversed = true,
                        otherDeviceName = senderName
                    )
                }
                if (!aacpManager.owns) {
                    showIsland(
                        this@AirPodsService,
                        (batteryNotification.getBattery()
                            .find { it.component == BatteryComponent.LEFT }?.level
                            ?: 0).coerceAtMost(
                            batteryNotification.getBattery()
                                .find { it.component == BatteryComponent.RIGHT }?.level ?: 0
                        ),
                        IslandType.MOVED_TO_OTHER_DEVICE,
                        reversed = reasonReverseTapped,
                        otherDeviceName = senderName
                    )
                }
                MediaController.sendPause()
            }

            override fun onShowNearbyUI(sender: String) {
                val senderName =
                    aacpManager.connectedDevices.find { it.mac == sender }?.type ?: "Other device"
                showIsland(
                    this@AirPodsService,
                    (batteryNotification.getBattery()
                        .find { it.component == BatteryComponent.LEFT }?.level ?: 0).coerceAtMost(
                        batteryNotification.getBattery()
                            .find { it.component == BatteryComponent.RIGHT }?.level ?: 0
                    ),
                    IslandType.MOVED_TO_OTHER_DEVICE,
                    reversed = false,
                    otherDeviceName = senderName
                )
            }

            override fun onDeviceInformationReceived(deviceInformation: AACPManager.Companion.AirPodsInformation) {
                Log.d(
                    "AirPodsParser",
                    "Device Information: name: ${deviceInformation.name}, modelNumber: ${deviceInformation.modelNumber}, manufacturer: ${deviceInformation.manufacturer}, serialNumber: ${deviceInformation.serialNumber}, version1: ${deviceInformation.version1}, version2: ${deviceInformation.version2}, hardwareRevision: ${deviceInformation.hardwareRevision}, updaterIdentifier: ${deviceInformation.updaterIdentifier}, leftSerialNumber: ${deviceInformation.leftSerialNumber}, rightSerialNumber: ${deviceInformation.rightSerialNumber}, version3: ${deviceInformation.version3}"
                )
                // Store in SharedPreferences
                sharedPreferences.edit {
                    putString("name", deviceInformation.name)
                    putString("airpods_model_number", deviceInformation.modelNumber)
                    putString("airpods_manufacturer", deviceInformation.manufacturer)
                    putString("airpods_serial_number", deviceInformation.serialNumber)
                    putString("airpods_left_serial_number", deviceInformation.leftSerialNumber)
                    putString("airpods_right_serial_number", deviceInformation.rightSerialNumber)
                    putString("airpods_version1", deviceInformation.version1)
                    putString("airpods_version2", deviceInformation.version2)
                    putString("airpods_version3", deviceInformation.version3)
                    putString("airpods_hardware_revision", deviceInformation.hardwareRevision)
                    putString("airpods_updater_identifier", deviceInformation.updaterIdentifier)
                }
                // Update config
                config.airpodsName = deviceInformation.name
                config.airpodsModelNumber = deviceInformation.modelNumber
                config.airpodsManufacturer = deviceInformation.manufacturer
                config.airpodsSerialNumber = deviceInformation.serialNumber
                config.airpodsLeftSerialNumber = deviceInformation.leftSerialNumber
                config.airpodsRightSerialNumber = deviceInformation.rightSerialNumber
                config.airpodsVersion1 = deviceInformation.version1
                config.airpodsVersion2 = deviceInformation.version2
                config.airpodsVersion3 = deviceInformation.version3
                config.airpodsHardwareRevision = deviceInformation.hardwareRevision
                config.airpodsUpdaterIdentifier = deviceInformation.updaterIdentifier

                val model = AirPodsModels.getModelByModelNumber(config.airpodsModelNumber)
                if (model != null) {
                    airpodsInstance = AirPodsInstance(
                        name = config.airpodsName,
                        model = model,
                        actualModelNumber = config.airpodsModelNumber,
                        serialNumber = config.airpodsSerialNumber,
                        leftSerialNumber = config.airpodsLeftSerialNumber,
                        rightSerialNumber = config.airpodsRightSerialNumber,
                        version1 = config.airpodsVersion1,
                        version2 = config.airpodsVersion2,
                        version3 = config.airpodsVersion3,
                    )
                    if (device != null) setMetadatas(device!!)
                }
                sendBroadcast(
                    Intent(AirPodsNotifications.AIRPODS_INFORMATION_UPDATED).setPackage(
                        packageName
                    )
                )
            }

            @SuppressLint("NewApi")
            override fun onHeadTrackingReceived(headTracking: ByteArray) {
                if (isHeadTrackingActive) {
                    HeadTracking.processPacket(headTracking)
                    processHeadTrackingData(headTracking)
                }
            }

            override fun onProximityKeysReceived(proximityKeys: ByteArray) {
                val keys = aacpManager.parseProximityKeysResponse(proximityKeys)
                val changed = keys.filter { (type, value) ->
                    val encoded = Base64.encode(value)
                    sharedPreferences.getString(type.name, null) != encoded
                }
                if (changed.isNotEmpty()) {
                    sharedPreferences.edit {
                        for ((type, value) in changed) {
                            putString(type.name, Base64.encode(value))
                        }
                    }
                }
            }

            override fun onHeartRateReceived(bpm: Int) {
                onHeartRate(bpm)
            }

            override fun onMicrophonePacket(packet: ByteArray) {
                AirPodsRecorder.onPacket(packet)
            }

            override fun onStemPressReceived(stemPress: ByteArray) {
                val (stemPressType, bud) = aacpManager.parseStemPressResponse(stemPress)
                Log.d(
                    "AirPodsParser",
                    "Stem press received: $stemPressType on $bud, cameraActive: $cameraActive, cameraAction: ${config.cameraAction}"
                )
                if (cameraActive && config.cameraAction != null && stemPressType == config.cameraAction) {
                    if (XposedRemotePrefProvider.create().getBoolean("vendor_id_hook", false)) {
                        runCatching { Runtime.getRuntime().exec(arrayOf("su", "-c", "input keyevent 27")) }
                    }
                } else {
                    val action = getActionFor(bud, stemPressType)
                    Log.d("AirPodsParser", "$bud $stemPressType action: $action")
                    action?.let { executeStemAction(it) }
                }
            }

            override fun onAudioSourceReceived(audioSource: ByteArray) {
                Log.d(
                    "AirPodsParser",
                    "Audio source changed mac: ${aacpManager.audioSource?.mac}, type: ${aacpManager.audioSource?.type?.name}"
                )
                val shouldYield = SmartAudioRules.shouldYieldOwnership(
                    vendorIdHook = XposedRemotePrefProvider.create().getBoolean("vendor_id_hook", false),
                    owns = false,
                    localMac = localMac,
                    audioSourceMac = aacpManager.audioSource?.mac,
                    audioSourceType = aacpManager.audioSource?.type,
                    connectedDevices = aacpManager.connectedDevices,
                    voiceOrCallActive = isInCall || MediaController.isVoiceOrCallActive(),
                )
                if (shouldYield) {
                    Log.d(
                        "AirPodsParser",
                        "Audio source is another device, better to give up aacp control"
                    )
                    aacpManager.sendControlCommand(
                        AACPManager.Companion.ControlCommandIdentifiers.OWNS_CONNECTION.value,
                        byteArrayOf(0x00)
                    )
                }
            }

            override fun onConnectedDevicesReceived(connectedDevices: List<AACPManager.Companion.ConnectedDevice>) {
                for (device in connectedDevices) {
                    Log.d(
                        "AirPodsParser",
                        "Connected device: ${device.mac}, info1: ${device.info1}, info2: ${device.info2})"
                    )
                }
                val newDevices = connectedDevices.filter { newDevice ->
                    val notInOld =
                        aacpManager.oldConnectedDevices.none { oldDevice -> oldDevice.mac == newDevice.mac }
                    val notLocal = newDevice.mac != localMac
                    notInOld && notLocal
                }

                for (device in newDevices) {
                    Log.d(
                        "AirPodsParser",
                        "New connected device: ${device.mac}, info1: ${device.info1}, info2: ${device.info2})"
                    )
                    Log.d(
                        TAG,
                        "Sending new Tipi packet for device ${device.mac}, and sending media info to the device"
                    )
                    aacpManager.sendMediaInformationNewDevice(
                        selfMacAddress = localMac, targetMacAddress = device.mac
                    )
                    aacpManager.sendAddTiPiDevice(
                        selfMacAddress = localMac, targetMacAddress = device.mac
                    )
                }
            }

            override fun onHeadphoneAccommodationReceived(eqData: FloatArray) {
                sendBroadcast(
                    Intent(AirPodsNotifications.EQ_DATA).putExtra("eqData", eqData).apply {
                        setPackage(packageName)
                    })
            }

            override fun onCustomEqReceived(customEq: CustomEq) {
                // TODO
            }

            override fun onCapabilitiesReceived(capabilities: List<Capability>) {
                // TODO
            }

            override fun onUnknownPacketReceived(packet: ByteArray) {
                Log.d(
                    "AACPManager",
                    "Unknown packet received: ${packet.joinToString(" ") { "%02X".format(it) }}"
                )
            }
        })
    }

    private fun getActionFor(
        bud: AACPManager.Companion.StemPressBudType, type: StemPressType
    ): StemAction? {
        return when (type) {
            StemPressType.SINGLE_PRESS -> if (bud == AACPManager.Companion.StemPressBudType.LEFT) config.leftSinglePressAction else config.rightSinglePressAction
            StemPressType.DOUBLE_PRESS -> if (bud == AACPManager.Companion.StemPressBudType.LEFT) config.leftDoublePressAction else config.rightDoublePressAction
            StemPressType.TRIPLE_PRESS -> if (bud == AACPManager.Companion.StemPressBudType.LEFT) config.leftTriplePressAction else config.rightTriplePressAction
            StemPressType.LONG_PRESS -> if (bud == AACPManager.Companion.StemPressBudType.LEFT) config.leftLongPressAction else config.rightLongPressAction
        }
    }

    private fun executeStemAction(action: StemAction) {
        when (action) {
            StemAction.PLAY_PAUSE -> MediaController.sendPlayPause()
            StemAction.PREVIOUS_TRACK -> MediaController.sendPreviousTrack()
            StemAction.NEXT_TRACK -> MediaController.sendNextTrack()
            StemAction.DIGITAL_ASSISTANT -> {
                val flowTrigger = runCatching {
                    me.kavishdevar.librepods.flow.dictation.controller.FlowEngineHub.get(this)
                        .settingsStore.current.airPodsStemTriggersFlow
                }.getOrDefault(false)
                if (flowTrigger) {
                    me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity.launchToggle(this)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val intent = Intent(Intent.ACTION_VOICE_COMMAND).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { startActivity(intent) }
                } else {
                    Log.w(
                        "AirPodsParser",
                        "Digital Assistant action is not supported on this Android version."
                    )
                }
            }

            StemAction.FLOW_DICTATION -> {
                me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity.launchToggle(this)
            }

            StemAction.CYCLE_NOISE_CONTROL_MODES -> {
                Log.d("AirPodsParser", "Cycling noise control modes")
                sendBroadcast(Intent("me.kavishdevar.librepods.SET_ANC_MODE").apply {
                    setPackage(packageName)
                })
            }
        }
    }

    private var activeA2dpReceiver: BroadcastReceiver? = null
    @Volatile private var waitingForA2dpToPlay = false
    private var a2dpPlayFallbackJob: Job? = null

    private fun unregisterA2dpConnectionReceiver() {
        a2dpPlayFallbackJob?.cancel()
        a2dpPlayFallbackJob = null
        val receiver = activeA2dpReceiver ?: return
        activeA2dpReceiver = null
        try {
            unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {}
    }

    /** True only when media playback output (A2DP or LE Audio — NOT HFP/SCO call link) is attached. */
    @SuppressLint("MissingPermission")
    private fun isA2dpOutputReady(target: BluetoothDevice?): Boolean {
        return try {
            val a2dpUp = target != null && a2dpProxy?.getConnectionState(target) == BluetoothProfile.STATE_CONNECTED
            if (a2dpUp) return true
            val am = getSystemService(AudioManager::class.java) ?: return false
            val targetAddr = target?.address
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                    (targetAddr == null || it.address.equals(targetAddr, ignoreCase = true))
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun processEarDetectionChange(earDetection: ByteArray) {
        var inEar: Boolean
        val inEarData = listOf(
            earDetectionNotification.status[0] == 0x00.toByte(),
            earDetectionNotification.status[1] == 0x00.toByte()
        )
        val voiceActive = isInCall || MediaController.isVoiceOrCallActive()
        // Read before the auto-pause below changes it.
        val wasPlaying = MediaController.getMusicActive()
        earDetectionNotification.setStatus(earDetection)
        if (earDetection.size >= 2) {
            val tail = earDetection.copyOfRange(earDetection.size - 2, earDetection.size)
            val after = listOf(tail[0] == 0x00.toByte(), tail[1] == 0x00.toByte())
            if (after == listOf(false, false)) {
                MediaController.cancelConversationDucking(restoreVolume = true)
                modeBeforeOneBud = null
                modeChangedManuallyDuringOneBud = false
            } else if (voiceActive && modeBeforeCall == null && BluetoothConnectionManager.aacpSocket?.isConnected == true) {
                // Inserted a bud while already on a call: apply Call Auto-Transparency now.
                onCallAudioStarted()
            } else if (!voiceActive && modeBeforeCall == null && BluetoothConnectionManager.aacpSocket?.isConnected == true) {
                val oneBudEnabled = sharedPreferences.getBoolean(SmartAudioRules.PREF_ONE_BUD_TRANSPARENCY, false)
                val currentMode = CommandFeedback.pending ?: ancNotification.status
                val savedOneBud = modeBeforeOneBud
                if (savedOneBud == null && SmartAudioRules.shouldSwitchToSingleBudTransparency(
                        enabled = oneBudEnabled,
                        currentMode = currentMode,
                        prevBothInEar = inEarData == listOf(true, true),
                        nowLeftInEar = after[0],
                        nowRightInEar = after[1],
                    )
                ) {
                    modeBeforeOneBud = currentMode
                    modeChangedManuallyDuringOneBud = false
                    lastAutoSentListeningMode = SmartAudioRules.MODE_TRANSPARENCY
                    aacpManager.sendControlCommand(
                        AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
                        SmartAudioRules.MODE_TRANSPARENCY,
                    )
                } else if (savedOneBud != null && after == listOf(true, true)) {
                    val manual = modeChangedManuallyDuringOneBud
                    modeBeforeOneBud = null
                    modeChangedManuallyDuringOneBud = false
                    if (SmartAudioRules.shouldRestoreTemporaryMode(savedOneBud, currentMode, manual)) {
                        lastAutoSentListeningMode = savedOneBud
                        aacpManager.sendControlCommand(
                            AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value,
                            savedOneBud,
                        )
                    }
                }
            }
            islandForEarChange(inEarData, after, wasPlaying && !voiceActive)
        }
        if (config.earDetectionEnabled && earDetection.size >= 2) {
            val data = earDetection.copyOfRange(earDetection.size - 2, earDetection.size)
            inEar = data[0] == 0x00.toByte() && data[1] == 0x00.toByte()

            val newInEarData = listOf(
                data[0] == 0x00.toByte(), data[1] == 0x00.toByte()
            )

            if (voiceActive) {
                if (newInEarData.contains(true) && inEarData == listOf(false, false) && device?.let(::isAudioLinkUp) != true) {
                    connectAudio(this@AirPodsService, device)
                }
                return
            }

            if (newInEarData.contains(true) && inEarData == listOf(false, false)) {
                val alreadyConnected = isA2dpOutputReady(device)
                if (!alreadyConnected) {
                    connectAudio(this@AirPodsService, device)
                    waitingForA2dpToPlay = true
                    registerA2dpConnectionReceiver()
                } else {
                    waitingForA2dpToPlay = false
                }
                if (MediaController.getMusicActive()) {
                    MediaController.userPlayedTheMedia = true
                }
            } else if (newInEarData == listOf(false, false)) {
                waitingForA2dpToPlay = false
                unregisterA2dpConnectionReceiver()
                MediaController.sendPause(force = true)
                if (config.disconnectWhenNotWearing) {
                    disconnectAudio(this@AirPodsService, device)
                }
                return
            }
            val wasNone = inEarData == listOf(false, false)
            val nowSingle = newInEarData.count { it } == 1

            if (wasNone && nowSingle) {
                if (!waitingForA2dpToPlay) {
                    MediaController.sendPlay(replayWhenPaused = true)
                }
                return
            }

            if (inEarData.contains(false) && newInEarData == listOf(true, true)) {
                Log.d("AirPodsParser", "User put in both AirPods from just one.")
                MediaController.userPlayedTheMedia = false
            }

            if (newInEarData.contains(false) && inEarData == listOf(true, true)) {
                Log.d("AirPodsParser", "User took one of two out.")
                MediaController.userPlayedTheMedia = false
            }

            if (newInEarData.sorted() != inEarData.sorted()) {
                if (inEar) {
                    if (!waitingForA2dpToPlay) {
                        MediaController.sendPlay(replayWhenPaused = true)
                    }
                } else {
                    MediaController.sendPause()
                }
            }
        }
    }

    /** True when the connected AirPods model supports Adaptive Audio (default true while unknown). */
    fun supportsAdaptiveAudio(): Boolean =
        airpodsInstance?.model?.capabilities?.contains(Capability.ADAPTIVE_AUDIO) ?: true

    private fun registerA2dpConnectionReceiver() {
        unregisterA2dpConnectionReceiver()
        val expectedAddress = this@AirPodsService.device?.address
            ?: sharedPreferences.getString("mac_address", null)?.takeIf { it.isNotBlank() }
        val a2dpConnectionStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED") {
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED
                    )
                    val previousState = intent.getIntExtra(
                        BluetoothProfile.EXTRA_PREVIOUS_STATE, BluetoothProfile.STATE_DISCONNECTED
                    )
                    val changedDevice =
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

                    Log.d(
                        "MediaController",
                        "A2DP state changed: $previousState -> $state for device: ${changedDevice?.address}"
                    )

                    val targetAddr = this@AirPodsService.device?.address ?: expectedAddress
                    if (state == BluetoothProfile.STATE_CONNECTED &&
                        previousState != BluetoothProfile.STATE_CONNECTED &&
                        targetAddr != null &&
                        changedDevice?.address.equals(targetAddr, ignoreCase = true)
                    ) {
                        Log.d("MediaController", "A2DP connected, sending play command")
                        waitingForA2dpToPlay = false
                        unregisterA2dpConnectionReceiver()
                        MediaController.sendPlay(replayWhenPaused = true)
                    }
                }
            }
        }
        activeA2dpReceiver = a2dpConnectionStateReceiver

        val a2dpIntentFilter =
            IntentFilter("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(a2dpConnectionStateReceiver, a2dpIntentFilter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(a2dpConnectionStateReceiver, a2dpIntentFilter)
        }
        // Fallback in case A2DP finished connecting right before the broadcast receiver registered.
        a2dpPlayFallbackJob = serviceScope.launch(Dispatchers.Main) {
            for (waitMs in longArrayOf(350L, 550L, 900L)) {
                delay(waitMs)
                if (!waitingForA2dpToPlay) return@launch
                if (isA2dpOutputReady(device)) {
                    Log.d("MediaController", "A2DP output ready on fallback check; resuming media")
                    waitingForA2dpToPlay = false
                    unregisterA2dpConnectionReceiver()
                    MediaController.sendPlay(replayWhenPaused = true)
                    return@launch
                }
            }
            // Never leave waitingForA2dpToPlay wedged if A2DP did not settle in time.
            waitingForA2dpToPlay = false
            unregisterA2dpConnectionReceiver()
        }
    }

    private fun initializeConfig() {
        config = ServiceConfig(
            deviceName = sharedPreferences.getString("name", "AirPods") ?: "AirPods",
            earDetectionEnabled = sharedPreferences.getBoolean("automatic_ear_detection", true),
            conversationalAwarenessPauseMusic = sharedPreferences.getBoolean(
                "conversational_awareness_pause_music", false
            ),
            showPhoneBatteryInWidget = sharedPreferences.getBoolean(
                "show_phone_battery_in_widget", true
            ),
            relativeConversationalAwarenessVolume = sharedPreferences.getBoolean(
                "relative_conversational_awareness_volume", true
            ),
            headGestures = sharedPreferences.getBoolean("head_gestures", true),
            disconnectWhenNotWearing = sharedPreferences.getBoolean(
                "disconnect_when_not_wearing", false
            ),
            conversationalAwarenessVolume = sharedPreferences.getInt(
                "conversational_awareness_volume", 43
            ),
            qsClickBehavior = sharedPreferences.getString("qs_click_behavior", "cycle") ?: "cycle",

            // AirPods state-based takeover
            takeoverWhenDisconnected = sharedPreferences.getBoolean(
                "takeover_when_disconnected", false
            ),
            takeoverWhenIdle = sharedPreferences.getBoolean("takeover_when_idle", false),
            takeoverWhenMusic = sharedPreferences.getBoolean("takeover_when_music", false),
            takeoverWhenCall = sharedPreferences.getBoolean("takeover_when_call", false),

            // Phone state-based takeover
            takeoverWhenRingingCall = sharedPreferences.getBoolean(
                "takeover_when_ringing_call", false
            ),
            takeoverWhenMediaStart = sharedPreferences.getBoolean(
                "takeover_when_media_start", false
            ),

            // Stem actions
            leftSinglePressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "left_single_press_action", "PLAY_PAUSE"
                ) ?: "PLAY_PAUSE"
            ) ?: StemAction.PLAY_PAUSE,
            rightSinglePressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "right_single_press_action", "PLAY_PAUSE"
                ) ?: "PLAY_PAUSE"
            ) ?: StemAction.PLAY_PAUSE,

            leftDoublePressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "left_double_press_action", "PREVIOUS_TRACK"
                ) ?: "NEXT_TRACK"
            ) ?: StemAction.PREVIOUS_TRACK,
            rightDoublePressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "right_double_press_action", "NEXT_TRACK"
                ) ?: "NEXT_TRACK"
            ) ?: StemAction.NEXT_TRACK,

            leftTriplePressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "left_triple_press_action", "PREVIOUS_TRACK"
                ) ?: "PREVIOUS_TRACK"
            ) ?: StemAction.PREVIOUS_TRACK,
            rightTriplePressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "right_triple_press_action", "PREVIOUS_TRACK"
                ) ?: "PREVIOUS_TRACK"
            ) ?: StemAction.PREVIOUS_TRACK,

            leftLongPressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "left_long_press_action", "CYCLE_NOISE_CONTROL_MODES"
                ) ?: "CYCLE_NOISE_CONTROL_MODES"
            ) ?: StemAction.CYCLE_NOISE_CONTROL_MODES,
            rightLongPressAction = StemAction.fromString(
                sharedPreferences.getString(
                    "right_long_press_action", "DIGITAL_ASSISTANT"
                ) ?: "DIGITAL_ASSISTANT"
            ) ?: StemAction.DIGITAL_ASSISTANT,

            // A stored value this version doesn't know is ignored instead of crashing the service.
            cameraAction = sharedPreferences.getString("camera_action", null)
                ?.let { runCatching { StemPressType.valueOf(it) }.getOrNull() },

            // AirPods device information
            airpodsName = sharedPreferences.getString("airpods_name", "") ?: "",
            airpodsModelNumber = sharedPreferences.getString("airpods_model_number", "") ?: "",
            airpodsManufacturer = sharedPreferences.getString("airpods_manufacturer", "") ?: "",
            airpodsSerialNumber = sharedPreferences.getString("airpods_serial_number", "") ?: "",
            airpodsLeftSerialNumber = sharedPreferences.getString("airpods_left_serial_number", "")
                ?: "",
            airpodsRightSerialNumber = sharedPreferences.getString(
                "airpods_right_serial_number", ""
            ) ?: "",
            airpodsVersion1 = sharedPreferences.getString("airpods_version1", "") ?: "",
            airpodsVersion2 = sharedPreferences.getString("airpods_version2", "") ?: "",
            airpodsVersion3 = sharedPreferences.getString("airpods_version3", "") ?: "",
            airpodsHardwareRevision = sharedPreferences.getString("airpods_hardware_revision", "")
                ?: "",
            airpodsUpdaterIdentifier = sharedPreferences.getString("airpods_updater_identifier", "")
                ?: "",

            selfMacAddress = sharedPreferences.getString("self_mac_address", "") ?: ""
        )
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        if (preferences == null || key == null) return

        when (key) {
            "name" -> config.deviceName = preferences.getString(key, "AirPods") ?: "AirPods"
            "mac_address" -> macAddress = preferences.getString(key, "") ?: ""
            "automatic_ear_detection" -> config.earDetectionEnabled =
                preferences.getBoolean(key, true)

            "conversational_awareness_pause_music" -> config.conversationalAwarenessPauseMusic =
                preferences.getBoolean(key, false)

            "show_phone_battery_in_widget" -> {
                config.showPhoneBatteryInWidget = preferences.getBoolean(key, true)
                widgetMobileBatteryEnabled = config.showPhoneBatteryInWidget
                updateBattery()
            }

            "relative_conversational_awareness_volume" -> config.relativeConversationalAwarenessVolume =
                preferences.getBoolean(key, true)

            "head_gestures" -> config.headGestures = preferences.getBoolean(key, true)
            "disconnect_when_not_wearing" -> config.disconnectWhenNotWearing =
                preferences.getBoolean(key, false)

            "conversational_awareness_volume" -> config.conversationalAwarenessVolume =
                preferences.getInt(key, 43)

            "qs_click_behavior" -> config.qsClickBehavior =
                preferences.getString(key, "cycle") ?: "cycle"

            // AirPods state-based takeover
            "takeover_when_disconnected" -> config.takeoverWhenDisconnected =
                preferences.getBoolean(key, true)

            "takeover_when_idle" -> config.takeoverWhenIdle = preferences.getBoolean(key, true)
            "takeover_when_music" -> config.takeoverWhenMusic = preferences.getBoolean(key, false)
            "takeover_when_call" -> config.takeoverWhenCall = preferences.getBoolean(key, true)

            // Phone state-based takeover
            "takeover_when_ringing_call" -> config.takeoverWhenRingingCall =
                preferences.getBoolean(key, true)

            "takeover_when_media_start" -> config.takeoverWhenMediaStart =
                preferences.getBoolean(key, true)

            "left_single_press_action" -> {
                config.leftSinglePressAction = StemAction.fromString(
                    preferences.getString(key, "PLAY_PAUSE") ?: "PLAY_PAUSE"
                ) ?: StemAction.PLAY_PAUSE
                setupStemActions()
            }

            "right_single_press_action" -> {
                config.rightSinglePressAction = StemAction.fromString(
                    preferences.getString(key, "PLAY_PAUSE") ?: "PLAY_PAUSE"
                ) ?: StemAction.PLAY_PAUSE
                setupStemActions()
            }

            "left_double_press_action" -> {
                config.leftDoublePressAction = StemAction.fromString(
                    preferences.getString(key, "PREVIOUS_TRACK") ?: "PREVIOUS_TRACK"
                ) ?: StemAction.PREVIOUS_TRACK
                setupStemActions()
            }

            "right_double_press_action" -> {
                config.rightDoublePressAction = StemAction.fromString(
                    preferences.getString(key, "NEXT_TRACK") ?: "NEXT_TRACK"
                ) ?: StemAction.NEXT_TRACK
                setupStemActions()
            }

            "left_triple_press_action" -> {
                config.leftTriplePressAction = StemAction.fromString(
                    preferences.getString(key, "PREVIOUS_TRACK") ?: "PREVIOUS_TRACK"
                ) ?: StemAction.PREVIOUS_TRACK
                setupStemActions()
            }

            "right_triple_press_action" -> {
                config.rightTriplePressAction = StemAction.fromString(
                    preferences.getString(key, "PREVIOUS_TRACK") ?: "PREVIOUS_TRACK"
                ) ?: StemAction.PREVIOUS_TRACK
                setupStemActions()
            }

            "left_long_press_action" -> {
                config.leftLongPressAction = StemAction.fromString(
                    preferences.getString(key, "CYCLE_NOISE_CONTROL_MODES")
                        ?: "CYCLE_NOISE_CONTROL_MODES"
                ) ?: StemAction.CYCLE_NOISE_CONTROL_MODES
                setupStemActions()
            }

            "right_long_press_action" -> {
                config.rightLongPressAction = StemAction.fromString(
                    preferences.getString(key, "DIGITAL_ASSISTANT") ?: "DIGITAL_ASSISTANT"
                ) ?: StemAction.DIGITAL_ASSISTANT
                setupStemActions()
            }

            "camera_action" -> config.cameraAction =
                preferences.getString(key, null)?.let { runCatching { StemPressType.valueOf(it) }.getOrNull() }

            // AirPods device information
            "airpods_name" -> config.airpodsName = preferences.getString(key, "") ?: ""
            "airpods_model_number" -> config.airpodsModelNumber =
                preferences.getString(key, "") ?: ""

            "airpods_manufacturer" -> config.airpodsManufacturer =
                preferences.getString(key, "") ?: ""

            "airpods_serial_number" -> config.airpodsSerialNumber =
                preferences.getString(key, "") ?: ""

            "airpods_left_serial_number" -> config.airpodsLeftSerialNumber =
                preferences.getString(key, "") ?: ""

            "airpods_right_serial_number" -> config.airpodsRightSerialNumber =
                preferences.getString(key, "") ?: ""

            "airpods_version1" -> config.airpodsVersion1 = preferences.getString(key, "") ?: ""
            "airpods_version2" -> config.airpodsVersion2 = preferences.getString(key, "") ?: ""
            "airpods_version3" -> config.airpodsVersion3 = preferences.getString(key, "") ?: ""
            "airpods_hardware_revision" -> config.airpodsHardwareRevision =
                preferences.getString(key, "") ?: ""

            "airpods_updater_identifier" -> config.airpodsUpdaterIdentifier =
                preferences.getString(key, "") ?: ""

            "self_mac_address" -> config.selfMacAddress = preferences.getString(key, "") ?: ""
            PREF_HR_PACE, PREF_HR_AGE -> hrWakeSignal.trySend(Unit)
        }
    }

    private fun logPacket(@Suppress("UNUSED_PARAMETER") packet: ByteArray, @Suppress("SameParameterValue", "UNUSED_PARAMETER") source: String) {
        // Packet logging has no active UI consumer; skip cloning 1,000-entry sets and writing XML on every packet.
    }

    private fun clearPacketLogs() {
        synchronized(inMemoryLogs) {
            inMemoryLogs.clear()
            _packetLogsFlow.value = emptySet()
        }
        sharedPreferencesLogs.edit { remove(packetLogKey) }
    }

    fun clearLogs() {
        clearPacketLogs()
        _packetLogsFlow.value = emptySet()
    }

    override fun onBind(intent: Intent?): IBinder {
        return LocalBinder()
    }

    private var gestureDetector: GestureDetector? = null
    private var isInCall = false
    private var callNumber: String? = null

    private fun initGestureDetector() {
        if (gestureDetector == null) {
            gestureDetector = GestureDetector(this)
        }
    }


    private val cardGate = CardGate()

    private val batteryEstimator by lazy {
        BatteryEstimator(object : BatteryEstimator.RateStore {
            override fun load(mode: Int): Float? =
                sharedPreferences.getFloat("battery_rate_mode_$mode", -1f).takeIf { it > 0f }
            override fun save(mode: Int, percentPerHour: Float) =
                sharedPreferences.edit { putFloat("battery_rate_mode_$mode", percentPerHour) }
        })
    }

    /** Feed the time-left estimator with the 1% battery levels from the AirPods' own link. */
    private fun updateTimeLeft() {
        val snap = PodsSnapshot.from("", batteryNotification.getBattery(), earDetectionNotification.status, ancNotification.status)
        BatteryTimeLeft.publish(
            batteryEstimator.update(
                BatteryEstimator.Reading(
                    timeMs = SystemClock.elapsedRealtime(),
                    left = snap.left, right = snap.right, case = snap.case,
                    leftCharging = snap.leftCharging, rightCharging = snap.rightCharging,
                    leftInEar = snap.leftInEar, rightInEar = snap.rightInEar,
                    mode = snap.listeningMode,
                )
            )
        )
    }

    /** The bottom card shown when the case opens nearby (on by default; can be toggled in Settings). */
    fun showPopup(service: Service) {
        pushOverlaySnapshot(lidOpen = true)
        refreshNotification(force = true)
        if (!Settings.canDrawOverlays(service)) {
            Log.d(TAG, "No permission for SYSTEM_ALERT_WINDOW; case-open status shown in notification")
            return
        }
        if (sharedPreferences.getBoolean(SmartAudioRules.PREF_CASE_POPUP, true)) {
            GlintOverlays.showCard(service)
        } else {
            showIslandEvent(IslandEvent.Connected, IslandPrefs.Trigger.Connected)
        }
    }

    var islandOpen = false
    private var overlayLidOpen = false
    @Volatile private var unexpectedDisconnectNotice: String? = null
    private var lastDisconnectAlertAt = 0L
    private var lowBatteryAnnounced = 100
    private var listeningModeReports = 0

    /** Keep the overlays' live data in sync with what the service knows. */
    fun pushOverlaySnapshot(lidOpen: Boolean = overlayLidOpen) {
        overlayLidOpen = lidOpen
        // Other headphones chosen: the overlays show them, never stale AirPods numbers.
        if (!airPodsChosen()) {
            GlintOverlays.updateSnapshot(HeadphoneLink.state.value.snapshot())
            return
        }
        val name = sharedPreferences.getString("name", null)?.takeIf { it.isNotBlank() } ?: config.deviceName
        // The mode on its way shows at once (and goes back if the AirPods don't take it).
        val mode = CommandFeedback.pending ?: ancNotification.status
        GlintOverlays.updateSnapshot(
            PodsSnapshot.from(name, batteryNotification.getBattery(), earDetectionNotification.status, mode, lidOpen)
        )
    }

    private var lastConnectedIsland = 0L

    // ---- Heart rate (AirPods Pro 3 sensor) ----
    private val hrLock = Any()
    private val hrWakeSignal = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    @Volatile private var hrService = 0
    private var hrWatchdog: Job? = null
    @Volatile private var hrStartedAt = 0L
    @Volatile private var lastHrAlertAt = 0L
    @Volatile private var hrHighStreak = 0
    @Volatile private var hrLastBusyAt = 0L

    private fun saveHeartSessionAsync() {
        val app = applicationContext
        serviceScope.launch(Dispatchers.IO) { HeartRate.saveSession(app) }
    }

    /**
     * Starts the heart-rate stream. [background] is the always-on mode: it asks for one reading
     * every 5 seconds (less radio traffic), falling back to one a second if the AirPods won't
     * send at that rate. The firmware's request variant that worked is remembered.
     */
    fun startHeartRate(background: Boolean = false, glance: Boolean = false) {
        synchronized(hrLock) {
            if (!glance) {
                // A real session (or always-on) takes over from a glance: it no longer stops by itself.
                hrGlance = false
                hrGlanceJob?.cancel()
                hrGlanceJob = null
            }
            if (!background && !glance) {
                sharedPreferences.edit { putBoolean(PREF_HR_ACTIVE, true) }
                hrSnoozed = false
            }
            if (BluetoothConnectionManager.aacpSocket?.isConnected != true) {
                if (!background) HeartRate.status(HeartRate.Status.NotConnected)
                return
            }
            if (hrService != 0 && hrBackground == background) return
            if (hrService != 0) aacpManager.sendSensorInterval(hrService, 0L)
            // Newer firmware (version starting with 9 or higher) uses the "command" variant.
            val newer = (config.airpodsVersion3.firstOrNull()?.digitToIntOrNull() ?: 0) >= 9
            val remembered = sharedPreferences.getInt(PREF_HR_VARIANT, 0)
            val variants = (listOf(remembered) + if (newer) listOf(SensorProto.HEARTRATE_COMMAND, SensorProto.HEARTRATE)
                else listOf(SensorProto.HEARTRATE, SensorProto.HEARTRATE_COMMAND)).filter { it != 0 }.distinct()
            val rates = if (background) listOf(5_000_000L, 1_000_000L) else listOf(1_000_000L)
            val attempts = rates.flatMap { r -> variants.map { it to r } }
            hrStartedAt = System.currentTimeMillis()
            hrFirstRawAt = 0L
            hrHighStreak = 0
            hrLastBusyAt = 0L
            hrBackground = background
            saveHeartSessionAsync() // keeps the last session if this one starts fresh
            HeartRate.starting(hrStartedAt, background)
            hrWatchdog?.cancel()
            hrWatchdog = serviceScope.launch {
                var interval = 1_000_000L
                var found = false
                for ((variant, rate) in attempts) {
                    hrService = variant
                    interval = rate
                    val askedAt = System.currentTimeMillis()
                    aacpManager.sendSensorInterval(variant, rate)
                    val waitLimitMs = if (rate > 1_000_000L) 14_000L else 8_000L
                    val deadline = askedAt + waitLimitMs
                    while (System.currentTimeMillis() < deadline && hrLastRawAt < askedAt) {
                        delay(500L)
                    }
                    if (hrLastRawAt >= askedAt) {
                        found = true
                        sharedPreferences.edit { putInt(PREF_HR_VARIANT, variant) }
                        break
                    }
                    aacpManager.sendSensorInterval(variant, 0L)
                }
                if (!found) {
                    if (background) { pauseHeartRate(); return@launch }
                    // Reset to the primary preferred variant rather than leaving the last fallback active.
                    hrService = variants.first()
                    interval = 1_000_000L
                    aacpManager.sendSensorInterval(hrService, interval)
                    HeartRate.status(HeartRate.Status.NoSignal)
                }
                // Battery-saving pace (background only): short spot checks with rests between
                // (HeartPacing). Continuous keeps the stream on. On Battery Saver, a low battery or a
                // warm phone, a continuous background stream becomes Smart by itself (PowerPlan); in
                // the app it's always continuous. Looked at again on every check, so a new pace (yours,
                // or the battery plan's) applies immediately.
                fun paceNow() = PowerPlan.heartPace(
                    if (background) HeartPace.of(sharedPreferences.getInt(PREF_HR_PACE, 1)) else HeartPace.Continuous,
                    PowerPlan.level.value, background, PowerPlan.screenOn.value,
                )
                // Readings stop when the buds come out; say so instead of showing an old number.
                val quietAfter = interval / 1000 * 3 + 7_000
                var lastSave = System.currentTimeMillis()
                var lastSpot: Int? = null
                var steady = 0
                var spotStarted = 0L
                var wasSpots = false
                hrSpotting = false
                hrSpot.clear()
                hrSpotFirstAt = 0L
                while (true) {
                    val pace = paceNow()
                    val spots = found && pace != HeartPace.Continuous
                    if (spots != wasSpots) {
                        // Into spot checks (or out of them): start counting afresh. Readings are only
                        // collected for a spot while spot checks are on.
                        wasSpots = spots
                        hrSpot.clear()
                        hrSpotFirstAt = 0L
                        hrSpotting = spots
                        spotStarted = System.currentTimeMillis()
                    }
                    // Check less often in the background: fewer wake-ups, same result. A spot check lasts
                    // about 20 s, so it's checked every 5 s while the sensor is on (and wakes on pace change).
                    kotlinx.coroutines.withTimeoutOrNull(if (spots) 5_000L else if (background) 10_000L else 3_000L) {
                        hrWakeSignal.receive()
                    }
                    val now = System.currentTimeMillis()
                    // Save every 10 minutes so a long session survives the app being closed.
                    if (now - lastSave >= 10 * 60_000L) { lastSave = now; saveHeartSessionAsync() }
                    val st = HeartRate.state.value
                    if (spots) {
                        val got = synchronized(hrSpot) { hrSpot.toList() }
                        val value = HeartPacing.spotValue(got)
                        val done = value != null && HeartPacing.spotDone(got.size, hrSpotFirstAt, now)
                        if (done || now - spotStarted >= HeartPacing.SPOT_GIVE_UP_MS) {
                            val age = sharedPreferences.getInt(PREF_HR_AGE, 0)
                            val busyThreshold = HeartPacing.busyThreshold(age)
                            val rest = if (value != null && done) {
                                if (value >= busyThreshold) hrLastBusyAt = now
                                steady = HeartPacing.steadyRun(value, lastSpot, steady)
                                HeartPacing.restAfter(
                                    pace = pace,
                                    spot = value,
                                    previous = lastSpot,
                                    steady = steady,
                                    podsLow = HeartPacing.podsLow(wornBudLevels()),
                                    busyBpm = busyThreshold,
                                    recentPeakMs = hrLastBusyAt,
                                    nowMs = now,
                                ).also { lastSpot = value }
                            } else if (pace == HeartPace.Saver) HeartPacing.SAVER_REST_MS else HeartPacing.SMART_REST_MS
                            hrSpot.clear()
                            hrSpotFirstAt = 0L
                            spotStarted = now
                            // Changing, active, or in post-effort cooldown (Smart): keep measuring straight on.
                            if (rest == 0L) continue
                            // Rest the sensor, waking early if the user switches pace or buds change state.
                            aacpManager.sendSensorInterval(hrService, 0L)
                            val restUntil = now + rest
                            HeartRate.resting(restUntil)
                            while (true) {
                                val remaining = restUntil - System.currentTimeMillis()
                                if (remaining <= 0L) break
                                val woken = kotlinx.coroutines.withTimeoutOrNull(remaining) { hrWakeSignal.receive() }
                                if (woken != null) {
                                    // Pace changed to Continuous or a shorter rhythm: break out of rest immediately.
                                    val updatedPace = paceNow()
                                    if (updatedPace == HeartPace.Continuous || (pace == HeartPace.Saver && updatedPace == HeartPace.Smart)) break
                                }
                            }
                            if (BluetoothConnectionManager.aacpSocket?.isConnected != true) break
                            if (!budsWorn()) {
                                // Wait for buds to return instead of burning the sensor on an empty bud.
                                kotlinx.coroutines.withTimeoutOrNull(30_000L) { hrWakeSignal.receive() }
                                continue
                            }
                            hrFirstRawAt = 0L // the sensor warms up again
                            aacpManager.sendSensorInterval(hrService, interval)
                            spotStarted = System.currentTimeMillis()
                            HeartRate.status(HeartRate.Status.Starting)
                            continue
                        }
                    }
                    val quiet = now - st.lastReadingMs > quietAfter
                    if (st.status == HeartRate.Status.Live && quiet) HeartRate.status(HeartRate.Status.NoSignal)
                }
            }
        }
    }

    /** The stream is a glance: it ends by itself (see [glanceHeartRate]). */
    @Volatile private var hrGlance = false
    private var hrGlanceJob: Job? = null

    /**
     * A short measurement for the islands: opening the island, or tapping "Measure" on its
     * heart. Does nothing while something already measures (or extends a glance), and ends by
     * itself after [ms] unless a session is started in pro meanwhile.
     */
    fun glanceHeartRate(ms: Long = HR_GLANCE_MS) {
        synchronized(hrLock) {
            if (BluetoothConnectionManager.aacpSocket?.isConnected != true) return
            if (hrService != 0 && !hrGlance) return
            if (hrService == 0) {
                hrGlance = true
                startHeartRate(background = false, glance = true)
            }
            scheduleGlanceEnd(ms)
        }
    }

    private fun scheduleGlanceEnd(ms: Long) {
        hrGlanceJob?.cancel()
        hrGlanceJob = serviceScope.launch {
            delay(ms)
            if (hrGlance) endGlance()
        }
    }

    /**
     * Live heart rate for the JWR workout app ([HeartLocal]): a glance that its polling renews
     * every few seconds, so it measures only while a workout is asking. Unlike a plain glance
     * it also takes over from the always-on battery pace (one reading every 5 s, or spot
     * checks), because a workout needs a steady stream; always-on resumes when the asking
     * stops. A session started in pro itself is left alone: it already streams every second.
     */
    fun liveHeartRate(ms: Long) {
        synchronized(hrLock) {
            if (BluetoothConnectionManager.aacpSocket?.isConnected != true) return
            if (hrService != 0 && hrBackground && !hrGlance) {
                hrGlance = true
                startHeartRate(background = false, glance = true)
                scheduleGlanceEnd(ms)
                return
            }
        }
        glanceHeartRate(ms)
    }

    /** The glance is over: stop quietly (the readings go to the history), then let always-on decide. */
    private fun endGlance() {
        synchronized(hrLock) {
            hrGlance = false
            hrGlanceJob = null
            hrWatchdog?.cancel()
            hrWatchdog = null
            if (hrService != 0 && BluetoothConnectionManager.aacpSocket?.isConnected == true) aacpManager.sendSensorInterval(hrService, 0L)
            hrService = 0
            hrHighStreak = 0
            HeartRate.status(HeartRate.Status.Off)
            saveHeartSessionAsync()
        }
        autoHeartRate()
    }

    /**
     * "No signal": ask the sensor again, the same kind of measuring as before (a session in
     * pro, always-on, or a glance).
     */
    fun retryHeartRate() {
        val manual = sharedPreferences.getBoolean(PREF_HR_ACTIVE, false)
        val background: Boolean
        synchronized(hrLock) {
            background = hrBackground
            hrWatchdog?.cancel()
            hrWatchdog = null
            if (hrService != 0 && BluetoothConnectionManager.aacpSocket?.isConnected == true) aacpManager.sendSensorInterval(hrService, 0L)
            hrService = 0
            hrHighStreak = 0
        }
        when {
            manual -> startHeartRate()
            background -> startHeartRate(background = true)
            else -> { hrGlance = false; glanceHeartRate(HR_GLANCE_TAP_MS) }
        }
    }

    /** When the current stream's first reading arrived, and the latest one (kept or not). */
    @Volatile private var hrFirstRawAt = 0L
    @Volatile private var hrLastRawAt = 0L
    /** The current spot check's good readings and when the first came (battery-saving pace). */
    private val hrSpot = java.util.Collections.synchronizedList(mutableListOf<Int>())
    @Volatile private var hrSpotFirstAt = 0L
    /** Spot checks are on for the current stream: only then are readings collected into [hrSpot]. */
    @Volatile private var hrSpotting = false

    /**
     * "Only in Adaptive": Conversation Awareness on while the AirPods are in Adaptive (mode 4),
     * off in the other modes. Sent only when it would change something.
     */
    fun applyConversationAwarenessRule() {
        if (!sharedPreferences.getBoolean(PREF_CA_ADAPTIVE_ONLY, false)) return
        if (BluetoothConnectionManager.aacpSocket?.isConnected != true) return
        val mode = ancNotification.status
        if (mode !in 1..4) return
        val want = mode == 4
        val id = AACPManager.Companion.ControlCommandIdentifiers.CONVERSATION_DETECT_CONFIG
        val now = aacpManager.getControlCommandStatus(id)?.value?.firstOrNull()
        if (now == (if (want) 0x01.toByte() else 0x02.toByte())) return
        aacpManager.sendControlCommand(id.value, want)
    }

    /** Battery levels of each individual bud that is currently worn in an ear and not charging. */
    private fun wornBudLevels(): List<Int> {
        val b = runCatching { batteryNotification.getBattery() }.getOrNull() ?: return emptyList()
        val ears = earDetectionNotification.status
        val leftInEar = ears.getOrNull(0) == 0x00.toByte()
        val rightInEar = ears.getOrNull(1) == 0x00.toByte()
        if (!leftInEar && !rightInEar) return emptyList()
        return b.filter {
            (it.component == BatteryComponent.LEFT && leftInEar) ||
                (it.component == BatteryComponent.RIGHT && rightInEar)
        }
            .filter { it.status != BatteryStatus.CHARGING && it.status != BatteryStatus.DISCONNECTED }
            .map { it.level }
    }

    /** True while at least one bud is in an ear. */
    private fun budsWorn(): Boolean = earDetectionNotification.status.any { it == 0x00.toByte() }

    @Volatile private var hrBackground = false
    /** The user pressed Stop during always-on measuring: wait until the buds come out. */
    @Volatile private var hrSnoozed = false
    private var hrPauseJob: Job? = null

    /**
     * Always-on heart rate: measure while the buds are worn, pause a minute after they come
     * out. Called on connection and on every ear-detection change.
     */
    fun autoHeartRate() {
        hrWakeSignal.trySend(Unit)
        if (!sharedPreferences.getBoolean(PREF_HR_ALWAYS, false)) {
            if (hrBackground && hrService != 0) pauseHeartRate()
            return
        }
        if (BluetoothConnectionManager.aacpSocket?.isConnected != true) return
        if (budsWorn()) {
            hrPauseJob?.cancel()
            hrPauseJob = null
            if (hrService == 0 && !hrSnoozed) startHeartRate(background = true)
        } else {
            hrSnoozed = false
            if (hrBackground && hrService != 0 && hrPauseJob == null) {
                hrPauseJob = serviceScope.launch {
                    delay(60_000)
                    hrPauseJob = null
                    if (!budsWorn()) pauseHeartRate()
                }
            }
        }
    }

    /** The AirPods disconnected: background measuring ends; a manual session waits to resume. */
    private fun onHeartRateLinkLost() {
        synchronized(hrLock) {
            hrPauseJob?.cancel()
            hrPauseJob = null
            hrSnoozed = false
            hrHighStreak = 0
            if (hrGlance) { hrGlanceJob?.cancel(); endGlance(); return }
            if (hrBackground) { pauseHeartRate(); return }
            hrWatchdog?.cancel()
            hrWatchdog = null
            hrService = 0
            if (HeartRate.state.value.status != HeartRate.Status.Off) HeartRate.status(HeartRate.Status.NotConnected)
        }
    }

    /** Ends background measuring quietly (the session goes to the history). */
    private fun pauseHeartRate() {
        synchronized(hrLock) {
            hrWatchdog?.cancel()
            hrWatchdog = null
            if (hrService != 0 && BluetoothConnectionManager.aacpSocket?.isConnected == true) aacpManager.sendSensorInterval(hrService, 0L)
            hrService = 0
            hrBackground = false
            hrHighStreak = 0
            HeartRate.status(HeartRate.Status.Off)
            saveHeartSessionAsync()
        }
    }

    /** Experimental: record from the AirPods' microphones over their own link. */
    fun startRecording(): Boolean {
        if (BluetoothConnectionManager.aacpSocket?.isConnected != true) return false
        AirPodsRecorder.begin(this) ?: return false
        if (!aacpManager.sendDataPacket(AirPodsRecorder.START)) { AirPodsRecorder.end(); return false }
        return true
    }

    fun stopRecording() {
        if (BluetoothConnectionManager.aacpSocket?.isConnected == true) aacpManager.sendDataPacket(AirPodsRecorder.STOP)
        AirPodsRecorder.end()
        // The stream can pause music playback; bring normal audio back.
        device?.let { connectAudio(this, it) }
    }

    fun stopHeartRate() {
        synchronized(hrLock) {
            hrGlance = false
            hrGlanceJob?.cancel()
            hrGlanceJob = null
            sharedPreferences.edit { putBoolean(PREF_HR_ACTIVE, false) }
            // In always-on mode, Stop holds off until the buds next come out and go back in.
            if (sharedPreferences.getBoolean(PREF_HR_ALWAYS, false) && budsWorn()) hrSnoozed = true
            hrBackground = false
            hrPauseJob?.cancel()
            hrPauseJob = null
            hrWatchdog?.cancel()
            hrWatchdog = null
            if (hrService != 0 && BluetoothConnectionManager.aacpSocket?.isConnected == true) {
                aacpManager.sendSensorInterval(hrService, 0L)
            }
            hrService = 0
            hrHighStreak = 0
            HeartRate.status(HeartRate.Status.Off)
            saveHeartSessionAsync()
        }
    }

    private fun onHeartRate(bpm: Int) {
        // Ignore stray readings after a stop.
        if (hrService == 0) return
        val now = System.currentTimeMillis()
        hrLastRawAt = now
        // The sensor's first few seconds read high while it settles, then drop; skip them.
        if (hrFirstRawAt == 0L) hrFirstRawAt = now
        if (now - hrFirstRawAt < HR_WARMUP_MS) return
        // A very long session: save it and carry on in a fresh one instead of dropping readings.
        if (HeartRate.state.value.samples.size >= HeartRate.MAX_SAMPLES) {
            val snapshot = HeartRate.state.value.samples
            HeartRate.rollOver(now)
            serviceScope.launch(Dispatchers.IO) {
                if (HeartHistory.save(applicationContext, snapshot) != null) HeartBackup.onSessionSaved(applicationContext)
            }
        }
        HeartRate.reading(bpm, now)
        if (hrSpotting) {
            if (hrSpotFirstAt == 0L) hrSpotFirstAt = now
            hrSpot.add(bpm)
        }
        val limit = sharedPreferences.getInt(PREF_HR_ALERT_BPM, 140)
        if (sharedPreferences.getBoolean(PREF_HR_ALERT, false) && bpm > limit) {
            // Require 3 consecutive elevated readings so a single loose-fit spike never false-alarms.
            hrHighStreak++
            if (hrHighStreak >= 3 && now - lastHrAlertAt > 10 * 60_000L) {
                lastHrAlertAt = now
                hrHighStreak = 0
                showHeartRateAlert(bpm, limit)
                showIslandEvent(IslandEvent.Heart(alert = true), IslandPrefs.Trigger.HeartAlert)
            }
        } else {
            hrHighStreak = 0
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    private fun showHeartRateAlert(bpm: Int, limit: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("heart_rate_alerts", "High heart rate", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When your heart rate goes above the limit you set in pro."
            }
        )
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(me.kavishdevar.librepods.presentation.navigation.AppLinks.EXTRA, me.kavishdevar.librepods.presentation.navigation.AppLinks.HEART)
        }
        val open = PendingIntent.getActivity(this, 5, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            nm.notify(
                6,
                NotificationCompat.Builder(this, "heart_rate_alerts")
                    .setSmallIcon(R.drawable.airpods)
                    .setContentTitle("High heart rate: $bpm BPM")
                    .setContentText("Sustained above your limit of $limit BPM, measured by your AirPods.")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .build()
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "No notification permission for heart-rate alert")
        }
    }

    /** The island once per real connection (the control link just came up), not on every retry. */
    private fun announceConnected() {
        VolumeGuard.check() // the volume limit applies from the moment they connect
        ensureTelephonyRegistered()
        // Keep measuring across reconnects if heart rate was on (also after a quick reconnect,
        // which skips the island below), or start always-on measuring.
        serviceScope.launch {
            // Brief settle after the initial handshake before requesting heart-rate intervals.
            delay(1_500)
            if (sharedPreferences.getBoolean(PREF_HR_ACTIVE, false)) startHeartRate() else autoHeartRate()
            VolumeGuard.check()
        }
        val now = SystemClock.elapsedRealtime()
        if (lastConnectedIsland > 0L && now - lastConnectedIsland < 30_000L) return
        lastConnectedIsland = now
        showIslandEvent(IslandEvent.Connected, IslandPrefs.Trigger.Connected)
    }

    /** Shows [event] if the island is on and its moment ([trigger]) is switched on in Settings > Island. */
    fun showIslandEvent(event: IslandEvent, trigger: IslandPrefs.Trigger? = null) {
        if (!sharedPreferences.getBoolean(IslandPrefs.PREF_MASTER, true)) return
        if (trigger != null && !IslandPrefs.enabled(sharedPreferences, trigger)) return
        if (!Settings.canDrawOverlays(this)) return
        pushOverlaySnapshot()
        GlintOverlays.showIsland(this, event)
    }

    // ---- More moments for the island: buds in and out, music, charging ----

    private var lastEarChangeAt = 0L
    private var lastMusicIslandAt = 0L
    private var chargingKnown: Boolean? = null
    private var lastChargingIslandAt = 0L

    /** The island when a bud comes out or goes in (counted, since the AirPods report primary/secondary, not left/right). */
    private fun islandForEarChange(before: List<Boolean>, after: List<Boolean>, wasPlaying: Boolean) {
        val was = before.count { it }
        val now = after.count { it }
        if (was == now) return
        val t = SystemClock.elapsedRealtime()
        lastEarChangeAt = t
        when {
            now > was -> {
                // Right after the connection island, "in your ears" would only repeat it.
                if (lastConnectedIsland > 0L && t - lastConnectedIsland < 4_000L) return
                showIslandEvent(if (was == 0) IslandEvent.InEar else IslandEvent.BothIn, IslandPrefs.Trigger.InEar)
            }
            IslandPrefs.enabled(sharedPreferences, IslandPrefs.Trigger.BudOut) ->
                showIslandEvent(IslandEvent.BudOut(remaining = now, paused = wasPlaying && config.earDetectionEnabled))
            // Both out and no "comes out" island: tuck away whatever is showing, as before.
            now == 0 && GlintOverlays.isIslandShowing -> GlintOverlays.dismissAll()
        }
    }

    /** Something started playing on the AirPods (not from Glint, not from a bud going in), or a new song. */
    private fun onTrackChanged(old: NowPlaying.Track, new: NowPlaying.Track) {
        val t = SystemClock.elapsedRealtime()
        if (NowPlaying.lastOwnActionAt > 0L && t - NowPlaying.lastOwnActionAt < 3_000L || lastEarChangeAt > 0L && t - lastEarChangeAt < 4_000L) return
        val airPodsUp = if (airPodsChosen()) {
            BluetoothConnectionManager.aacpSocket?.isConnected == true ||
                (GlintStatus.link.value is LinkState.GaveUp && GlintOverlays.chosenAudio(this))
        } else HeadphoneLink.state.value.connected
        if (!airPodsUp || appInForeground()) return
        val started = new.playing && !old.playing
        val newSong = new.playing && old.playing && new.fromSession && new.title != null && old.title != null &&
            (new.title != old.title || new.artist != old.artist)
        when {
            started && (lastMusicIslandAt == 0L || t - lastMusicIslandAt > 20_000L) && IslandPrefs.enabled(sharedPreferences, IslandPrefs.Trigger.MusicStarts) -> {
                lastMusicIslandAt = t
                // Only audio that keeps playing: a feed's autoplay preview stops within a moment.
                serviceScope.launch(Dispatchers.Main) {
                    delay(1_500)
                    if (NowPlaying.state.value.playing && !appInForeground()) showIslandEvent(IslandEvent.Music)
                }
            }
            newSong && IslandPrefs.enabled(sharedPreferences, IslandPrefs.Trigger.SongChanges) -> {
                lastMusicIslandAt = t
                showIslandEvent(IslandEvent.Music)
            }
        }
    }

    /** The island when the case or the buds start charging (not on the first report after connecting). */
    private fun checkChargingIsland() {
        val snap = GlintOverlays.snapshot.value
        if (snap.budsLevel == null && snap.case == null) return
        val charging = snap.budsCharging || snap.caseCharging
        val before = chargingKnown
        chargingKnown = charging
        val t = SystemClock.elapsedRealtime()
        if (before == false && charging && (lastChargingIslandAt == 0L || t - lastChargingIslandAt > 60_000L) && BluetoothConnectionManager.aacpSocket?.isConnected == true) {
            lastChargingIslandAt = t
            showIslandEvent(IslandEvent.Charging, IslandPrefs.Trigger.Charging)
        }
    }

    /** Announce 20% and 10% once each while worn; re-arm after charging above 25%. */
    private fun checkLowBattery() {
        val snap = GlintOverlays.snapshot.value
        val level = snap.budsLevel ?: return
        if (level > 25) { lowBatteryAnnounced = 100; return }
        if (snap.budsCharging) return
        val threshold = when {
            level <= 10 -> 10
            level <= 20 -> 20
            else -> return
        }
        if (threshold < lowBatteryAnnounced && BluetoothConnectionManager.aacpSocket?.isConnected == true &&
            (snap.leftInEar || snap.rightInEar)
        ) {
            lowBatteryAnnounced = threshold
            showIslandEvent(IslandEvent.LowBattery(level), IslandPrefs.Trigger.LowBattery)
        }
    }

    private fun appInForeground(): Boolean = try {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    } catch (_: Exception) { false }

    @Suppress("UNUSED_PARAMETER")
    fun showIsland(
        service: Service,
        batteryPercentage: Int,
        type: IslandType = IslandType.CONNECTED,
        reversed: Boolean = false,
        otherDeviceName: String? = null
    ) {
        Log.d(TAG, "Showing island: $type")
        showIslandEvent(
            when (type) {
                IslandType.CONNECTED -> IslandEvent.Connected
                IslandType.TAKING_OVER -> IslandEvent.TakingOver
                IslandType.MOVED_TO_REMOTE -> IslandEvent.MovedToDevice("another device", canTakeBack = false)
                IslandType.MOVED_TO_OTHER_DEVICE -> IslandEvent.MovedToDevice(otherDeviceName ?: "another device", canTakeBack = !reversed)
            },
            if (type == IslandType.CONNECTED) IslandPrefs.Trigger.Connected else IslandPrefs.Trigger.OtherDevice,
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    fun startMainActivity() {
        val intent = Intent(this, MainActivity::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    //    var isConnectedLocally = false
    var device: BluetoothDevice? = null

    private lateinit var earReceiver: BroadcastReceiver
    var widgetMobileBatteryEnabled = false

    object BatteryChangedIntentReceiver : BroadcastReceiver() {
        private var lastPhoneLevel = -1
        private var lastPhoneCharging: Boolean? = null

        override fun onReceive(context: Context?, intent: Intent) {
            if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
            val service = ServiceManager.getService() ?: return
            if (!service.widgetMobileBatteryEnabled) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            val info = PhoneStatus.parse(level, scale, status, plugged)
            if (!info.known) return
            if (info.level == lastPhoneLevel && info.activelyCharging == lastPhoneCharging) return
            lastPhoneLevel = info.level
            lastPhoneCharging = info.activelyCharging
            service.updateBatteryWidget()
        }
    }

    private val statusNotificationId = 1
    private var lastNotificationKey: String? = null

    private fun createNotificationChannels() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(
                "background_service_status",
                "Background connection (hidden)",
                NotificationManager.IMPORTANCE_NONE
            ).apply {
                description = "Android requires a notification to keep the AirPods connection alive. pro keeps it on this hidden channel so it never shows in the shade."
            }
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(
                "airpods_connection_status",
                "AirPods status",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Battery and listening mode while your AirPods are connected, plus connection problems."
                setShowBadge(false)
            }
        )
        notificationManager.createNotificationChannel(
            NotificationChannel(
                "socket_connection_failure",
                "Connection problems (legacy)",
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private fun batteryLine(batteryList: List<Battery>): String {
        fun part(label: String, component: Int): String? {
            val b = batteryList.find { it.component == component } ?: return null
            if (b.status == BatteryStatus.DISCONNECTED || b.level <= 0) return null
            val charging = b.status == BatteryStatus.CHARGING || b.status == BatteryStatus.OPTIMIZED_CHARGING
            return "$label ${b.level}%" + if (charging) " \u26A1\uFE0E" else ""
        }
        return listOfNotNull(
            part("L", BatteryComponent.LEFT),
            part("R", BatteryComponent.RIGHT),
            part("Case", BatteryComponent.CASE)
        ).joinToString("  \u00B7  ")
    }

    private fun listeningModeName(mode: Int): String? = when (mode) {
        1 -> "Off"
        2 -> "Noise Cancellation"
        3 -> "Transparency"
        4 -> "Adaptive"
        else -> null
    }

    /** One notification, updated in place, that always reflects GlintStatus. */
    @OptIn(ExperimentalMaterial3Api::class)
    private fun buildStatusNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val retry = PendingIntent.getService(
            this, 11, Intent(this, AirPodsService::class.java).setAction(GlintActions.RETRY_CONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cycleMode = PendingIntent.getBroadcast(
            this, 12, Intent("me.kavishdevar.librepods.SET_ANC_MODE").setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val name = sharedPreferences.getString("name", null)?.takeIf { it.isNotBlank() } ?: config.deviceName
        // Glint: the status notification is hidden unless "Status in notifications" is on.
        // Android requires a notification for the always-on connection; posting it on the
        // hidden channel keeps the connection alive without anything in the shade.
        val shown = sharedPreferences.getBoolean(PREF_STATUS_NOTIFICATION, false)
        val statusChannel = if (shown) "airpods_connection_status" else "background_service_status"
        val builder = when (val link = GlintStatus.link.value) {
            is LinkState.Connected -> {
                val battery = batteryLine(batteryNotification.getBattery())
                val mode = listeningModeName(ancNotification.status)
                NotificationCompat.Builder(this, statusChannel)
                    .setContentTitle(name)
                    .setContentText(battery.ifEmpty { "Connected" })
                    .setSubText(mode)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .addAction(R.drawable.ic_layers, "Listening mode", cycleMode)
                    .also {
                        if (disconnectedBecauseReversed) {
                            it.addAction(
                                R.drawable.ic_bluetooth, "Reconnect", PendingIntent.getService(
                                    this, 0,
                                    Intent(this, AirPodsService::class.java).setAction("me.kavishdevar.librepods.RECONNECT_AFTER_REVERSE"),
                                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                                )
                            )
                        }
                    }
            }
            is LinkState.Connecting, is LinkState.Retrying ->
                NotificationCompat.Builder(this, statusChannel)
                    .setContentTitle(name)
                    .setContentText("Connecting to AirPods controls\u2026")
                    .setCategory(Notification.CATEGORY_STATUS)
            is LinkState.GaveUp -> {
                val verdict = currentSupportVerdict()
                NotificationCompat.Builder(this, statusChannel)
                    .setContentTitle(if (verdict.canConnect) "Couldn't reach AirPods controls" else verdict.title)
                    .setContentText(if (verdict.canConnect) "Audio works. Tap Try again, or open pro for help." else "Audio works. Open pro to see why.")
                    .setStyle(NotificationCompat.BigTextStyle().bigText(verdict.message))
                    .setCategory(Notification.CATEGORY_STATUS)
                    .addAction(R.drawable.ic_bluetooth, "Try again", retry)
                    .also { if (link.lastError.isNotBlank()) it.setSubText("Details in app") }
            }
            LinkState.BluetoothOff, LinkState.Idle, LinkState.NoPermission -> {
                val disconnectNote = unexpectedDisconnectNotice?.takeIf { GlintStatus.link.value == LinkState.Idle }
                val channel = if (disconnectNote != null && shown) statusChannel else "background_service_status"
                NotificationCompat.Builder(this, channel)
                    .setContentTitle(if (disconnectNote != null) "$name disconnected" else "pro is ready")
                    .setContentText(
                        disconnectNote ?: when (GlintStatus.link.value) {
                            LinkState.BluetoothOff -> "Bluetooth is off"
                            LinkState.NoPermission -> "Open pro to allow Nearby devices"
                            else -> "Waiting for your AirPods"
                        }
                    )
                    .setCategory(if (disconnectNote != null) Notification.CATEGORY_STATUS else Notification.CATEGORY_SERVICE)
                    .also {
                        if (disconnectNote != null) it.addAction(R.drawable.ic_bluetooth, "Reconnect", retry)
                    }
            }
        }
        return builder
            .setSmallIcon(R.drawable.airpods)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun notificationKey(): String =
        "${GlintStatus.link.value}|${batteryLine(batteryNotification.getBattery())}|${ancNotification.status}|$disconnectedBecauseReversed|$unexpectedDisconnectNotice|${sharedPreferences.getString("name", "")}|${sharedPreferences.getBoolean(PREF_STATUS_NOTIFICATION, false)}"

    fun refreshNotification(force: Boolean = false) {
        val key = notificationKey()
        if (!force && key == lastNotificationKey) return
        lastNotificationKey = key
        try {
            getSystemService(NotificationManager::class.java).notify(statusNotificationId, buildStatusNotification())
        } catch (e: Exception) {
            Log.w(TAG, "Could not update notification: ${e.message}")
        }
    }

    fun currentSupportVerdict(): SupportVerdict = supportVerdict(
        sdkInt = Build.VERSION.SDK_INT,
        manufacturer = Build.MANUFACTURER,
        buildId = Build.ID,
        bypassed = sharedPreferences.getBoolean("bypass_device_check.v2", false),
        xposedHookActive = XposedRemotePrefProvider.create().getBoolean("vendor_id_hook", false),
        everConnected = sharedPreferences.getBoolean("connection_successful", false),
        blockedObserved = sharedPreferences.getBoolean("glint_blocked_observed", false),
    )

    fun startForegroundNotification() {
        createNotificationChannels()
        lastNotificationKey = notificationKey()
        try {
            startForeground(statusNotificationId, buildStatusNotification())
        } catch (e: Exception) {
            // Usually Bluetooth permission isn't granted yet (e.g. a reboot before set-up
            // finished). Stop cleanly: staying started without a notification makes Android
            // crash the app a few seconds later. The app starts the service again after set-up.
            Log.e(TAG, "startForeground failed, stopping: ${e.message}")
            stopSelf()
        }
    }

    @Suppress("KotlinUnreachableCode")
    @OptIn(ExperimentalMaterial3Api::class)
    private fun showSocketConnectionFailureNotification(errorMessage: String) {
        return // something causes too many notifications. turning off for now
        if (BuildConfig.FLAVOR != "xposed") {
            Log.w(
                TAG,
                "Not showing BluetoothConnectionManager.aacpSocket? error notification to user, the service shouldn't be running if it isn't supported."
            )
            return
        }
        val notificationManager = getSystemService(NotificationManager::class.java)

        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            notificationIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, "socket_connection_failure")
            .setSmallIcon(R.drawable.airpods).setContentTitle("AirPods Connection Issue")
            .setContentText("pro couldn't reach the AirPods controls").setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "Your AirPods play audio, but pro couldn't open its control connection to them. pro will keep trying. (Details: $errorMessage)"
                )
            ).setContentIntent(pendingIntent).setCategory(Notification.CATEGORY_ERROR)
            .setOnlyAlertOnce(true) // retries update it quietly instead of buzzing each time
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build()

        notificationManager.notify(3, notification)
    }

    fun sendANCBroadcast() {
        sendBroadcast(Intent(AirPodsNotifications.ANC_DATA).apply {
            putExtra("data", ancNotification.status)
            setPackage(packageName)
        })
    }

    fun sendBatteryBroadcast() {
        broadcastBatteryInformation()
        sendBroadcast(Intent(AirPodsNotifications.BATTERY_DATA).apply {
            putParcelableArrayListExtra("data", ArrayList(batteryNotification.getBattery()))
            setPackage(packageName)
        })
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun sendBatteryNotification() {
        updateNotificationContent(
            true,
            getSharedPreferences("settings", MODE_PRIVATE).getString("name", device?.name),
            batteryNotification.getBattery()
        )
    }

    fun setBatteryMetadata() {
        if (checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") == PackageManager.PERMISSION_GRANTED) {
            device?.let { it ->
                SystemApisUtils.setMetadata(
                    it,
                    it.METADATA_UNTETHERED_CASE_BATTERY,
                    batteryNotification.getBattery()
                        .find { it.component == BatteryComponent.CASE }?.level.toString()
                        .toByteArray()
                )
                SystemApisUtils.setMetadata(
                    it,
                    it.METADATA_UNTETHERED_CASE_CHARGING,
                    (if (batteryNotification.getBattery()
                            .find { it.component == BatteryComponent.CASE }?.status == BatteryStatus.CHARGING
                    ) "1".toByteArray() else "0".toByteArray())
                )
                SystemApisUtils.setMetadata(
                    it,
                    it.METADATA_UNTETHERED_LEFT_BATTERY,
                    batteryNotification.getBattery()
                        .find { it.component == BatteryComponent.LEFT }?.level.toString()
                        .toByteArray()
                )
                SystemApisUtils.setMetadata(
                    it,
                    it.METADATA_UNTETHERED_LEFT_CHARGING,
                    (if (batteryNotification.getBattery()
                            .find { it.component == BatteryComponent.LEFT }?.status == BatteryStatus.CHARGING
                    ) "1".toByteArray() else "0".toByteArray())
                )
                SystemApisUtils.setMetadata(
                    it,
                    it.METADATA_UNTETHERED_RIGHT_BATTERY,
                    batteryNotification.getBattery()
                        .find { it.component == BatteryComponent.RIGHT }?.level.toString()
                        .toByteArray()
                )
                SystemApisUtils.setMetadata(
                    it,
                    it.METADATA_UNTETHERED_RIGHT_CHARGING,
                    (if (batteryNotification.getBattery()
                            .find { it.component == BatteryComponent.RIGHT }?.status == BatteryStatus.CHARGING
                    ) "1".toByteArray() else "0".toByteArray())
                )
            }
        }
    }

    fun updateBatteryWidget() {
        BatteryWidget.updateAll(this)
    }

    @SuppressLint("MissingPermission")
    @OptIn(ExperimentalMaterial3Api::class)
    fun updateBattery() {
        pushOverlaySnapshot()
        checkLowBattery()
        checkChargingIsland()
        setBatteryMetadata()
        updateBatteryWidget()
        sendBatteryBroadcast()
        sendBatteryNotification()
    }

    fun updateNoiseControlWidget() {
        NoiseControlWidget.updateAll(this)
    }

    @Suppress("UNUSED_PARAMETER")
    fun updateNotificationContent(
        connected: Boolean, airpodsName: String? = null, batteryList: List<Battery>? = null
    ) {
        refreshNotification()
    }

    fun handleIncomingCall() {
        if (isInCall) return
        if (!config.headGestures) return
        if (BluetoothConnectionManager.aacpSocket?.isConnected != true || !budsWorn()) return
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return
        initGestureDetector()
        // GestureDetector.startDetection() calls startHeadTracking() itself — avoid starting twice.
        gestureDetector?.startDetection { accepted ->
            if (isInCall) return@startDetection
            if (accepted) {
                answerCall()
                handleIncomingCallOnceConnected = false
            } else {
                rejectCall()
                handleIncomingCallOnceConnected = false
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun testHeadGestures(): Boolean {
        initGestureDetector()
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                gestureDetector?.stopDetection()
            }
            gestureDetector?.startDetection(doNotStop = true) { accepted ->
                if (continuation.isActive) {
                    continuation.resume(accepted) { _, _, _ ->
                        gestureDetector?.stopDetection()
                    }
                }
            }
        }
    }

    private fun answerCall() {
        var answered = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val telecomManager = getSystemService(TELECOM_SERVICE) as TelecomManager
                if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                    @Suppress("DEPRECATION")
                    telecomManager.acceptRingingCall()
                    answered = true
                }
            } else {
                val telephonyService = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
                val telephonyClass = Class.forName(telephonyService.javaClass.name)
                val method = telephonyClass.getDeclaredMethod("getITelephony")
                method.isAccessible = true
                val telephonyInterface = method.invoke(telephonyService)
                val answerCallMethod =
                    telephonyInterface.javaClass.getDeclaredMethod("answerRingingCall")
                answerCallMethod.invoke(telephonyInterface)
                answered = true
            }

            if (answered) sendToast("Call answered via head gesture")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to answer call: ${e.message}")
            sendToast("Couldn't answer call")
        } finally {
            if (answered) GlintOverlays.dismissAll()
        }
    }

    private fun rejectCall() {
        var rejected = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val telecomManager = getSystemService(TELECOM_SERVICE) as TelecomManager
                if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                    @Suppress("DEPRECATION")
                    rejected = telecomManager.endCall()
                }
            } else {
                val telephonyService = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
                val telephonyClass = Class.forName(telephonyService.javaClass.name)
                val method = telephonyClass.getDeclaredMethod("getITelephony")
                method.isAccessible = true
                val telephonyInterface = method.invoke(telephonyService)
                val endCallMethod = telephonyInterface.javaClass.getDeclaredMethod("endCall")
                endCallMethod.invoke(telephonyInterface)
                rejected = true
            }

            if (rejected) sendToast("Call declined via head gesture")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decline call: ${e.message}")
            sendToast("Couldn't decline call")
        } finally {
            if (rejected) GlintOverlays.dismissAll()
        }
    }

    fun sendToast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun processHeadTrackingData(data: ByteArray) {
        val horizontal = ByteBuffer.wrap(data, 51, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        val vertical = ByteBuffer.wrap(data, 53, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        try {
            gestureDetector?.processHeadOrientation(horizontal, vertical)
        } catch (e: Exception) {
            Log.w(TAG, "gesture detector on ${data.toHexString()}: ${e.message}")
        }
    }

    private lateinit var connectionReceiver: BroadcastReceiver

    private fun resToUri(resId: Int): Uri? {
        return try {
            Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority("me.kavishdevar.librepods")
                .appendPath(applicationContext.resources.getResourceTypeName(resId))
                .appendPath(applicationContext.resources.getResourceEntryName(resId)).build()
        } catch (_: Resources.NotFoundException) {
            null
        }
    }

    @Suppress("PrivatePropertyName")
    private val VENDOR_SPECIFIC_HEADSET_EVENT_IPHONEACCEV = "+IPHONEACCEV"

    @Suppress("PrivatePropertyName")
    private val VENDOR_SPECIFIC_HEADSET_EVENT_IPHONEACCEV_BATTERY_LEVEL = 1

    @Suppress("PrivatePropertyName")
    private val APPLE = 0x004C

    @Suppress("PrivatePropertyName")
    private val ACTION_BATTERY_LEVEL_CHANGED =
        "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"

    @Suppress("PrivatePropertyName")
    private val EXTRA_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"

    @Suppress("PrivatePropertyName")
    private val PACKAGE_ASI = "com.google.android.settings.intelligence"

    @Suppress("PrivatePropertyName")
    private val ACTION_ASI_UPDATE_BLUETOOTH_DATA = "batterywidget.impl.action.update_bluetooth_data"

    @SuppressLint("MissingPermission")
    fun broadcastBatteryInformation() {
        if (device == null || checkSelfPermission("android.permission.INTERACT_ACROSS_USERS") != PackageManager.PERMISSION_GRANTED) return

        val batteryList = batteryNotification.getBattery()
        val leftBattery = batteryList.find { it.component == BatteryComponent.LEFT }
        val rightBattery = batteryList.find { it.component == BatteryComponent.RIGHT }

        // Calculate unified battery level (minimum of left and right)
        val batteryUnified = minOf(
            leftBattery?.level ?: 100, rightBattery?.level ?: 100
        )

        // Check charging status
        val isLeftCharging = leftBattery?.status == BatteryStatus.CHARGING
        val isRightCharging = rightBattery?.status == BatteryStatus.CHARGING
        isLeftCharging && isRightCharging

        // Create arguments for vendor-specific event
        val arguments = arrayOf<Any>(
            1, // Number of key/value pairs
            VENDOR_SPECIFIC_HEADSET_EVENT_IPHONEACCEV_BATTERY_LEVEL, // IndicatorType: Battery Level
            batteryUnified // Battery Level
        )

        // Broadcast vendor-specific event
        val intent = Intent(BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT).apply {
            putExtra(
                BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD,
                VENDOR_SPECIFIC_HEADSET_EVENT_IPHONEACCEV
            )
            putExtra(
                BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD_TYPE,
                BluetoothHeadset.AT_CMD_TYPE_SET
            )
            putExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_ARGS, arguments)
            putExtra(BluetoothDevice.EXTRA_DEVICE, device)
            putExtra(BluetoothDevice.EXTRA_NAME, device?.name)
            addCategory("${BluetoothHeadset.VENDOR_SPECIFIC_HEADSET_EVENT_COMPANY_ID_CATEGORY}.$APPLE")
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sendBroadcastAsUser(
                    intent,
                    UserHandle.getUserHandleForUid(-1),
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            } else {
                sendBroadcastAsUser(intent, UserHandle.getUserHandleForUid(-1))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send vendor-specific event: ${e.message}")
        }

        // Broadcast battery level changes
        val batteryIntent = Intent(ACTION_BATTERY_LEVEL_CHANGED).apply {
            putExtra(BluetoothDevice.EXTRA_DEVICE, device)
            putExtra(EXTRA_BATTERY_LEVEL, batteryUnified)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sendBroadcast(batteryIntent, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                sendBroadcastAsUser(batteryIntent, UserHandle.getUserHandleForUid(-1))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send battery level broadcast: ${e.message}")
        }

        // Update Android Settings Intelligence's battery widget
        val statusIntent = Intent(ACTION_ASI_UPDATE_BLUETOOTH_DATA).apply {
            setPackage(PACKAGE_ASI)
            putExtra(ACTION_BATTERY_LEVEL_CHANGED, intent)
        }

        try {
            sendBroadcastAsUser(statusIntent, UserHandle.getUserHandleForUid(-1))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send ASI battery level broadcast: ${e.message}")
        }

        Log.d(TAG, "Broadcast battery level $batteryUnified% to system")
    }

    private fun setMetadatas(d: BluetoothDevice) {
        if (checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") != PackageManager.PERMISSION_GRANTED) {
            Log.d(TAG, "no permission BLUETOOTH_PRIVILEGED, returning")
            return
        }
        Log.d(TAG, "has permission BLUETOOTH_PRIVILEGED, proceeding")
        d.let { device ->
            val instance = airpodsInstance
            if (instance != null) {
                val metadataSet = SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_MAIN_ICON,
                    resToUri(instance.model.budCaseRes).toString().toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device, device.METADATA_MODEL_NAME, instance.model.name.toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_DEVICE_TYPE,
                    device.DEVICE_TYPE_UNTETHERED_HEADSET.toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_UNTETHERED_CASE_ICON,
                    resToUri(instance.model.caseRes).toString().toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_UNTETHERED_RIGHT_ICON,
                    resToUri(instance.model.rightBudsRes).toString().toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_UNTETHERED_LEFT_ICON,
                    resToUri(instance.model.leftBudsRes).toString().toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_MANUFACTURER_NAME,
                    instance.model.manufacturer.toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device, device.METADATA_COMPANION_APP, "me.kavishdevar.librepods".toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_UNTETHERED_CASE_LOW_BATTERY_THRESHOLD,
                    "20".toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_UNTETHERED_LEFT_LOW_BATTERY_THRESHOLD,
                    "20".toByteArray()
                ) && SystemApisUtils.setMetadata(
                    device,
                    device.METADATA_UNTETHERED_RIGHT_LOW_BATTERY_THRESHOLD,
                    "20".toByteArray()
                )
                Log.d(TAG, "Metadata set: $metadataSet")
            } else {
                Log.w(
                    TAG,
                    "AirPods demoInstance is not of type AirPodsInstance, skipping metadata setting"
                )
            }
        }
    }

    /**
     * System Bluetooth events. Every "a device showed up" signal funnels into
     * onBluetoothDeviceEvent(), which decides whether it is our AirPods and retries the
     * control channel with backoff.
     */
    private val bluetoothReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context?, intent: Intent) {
            val action = intent.action ?: return
            if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                        reconnectJob?.cancel()
                        GlintStatus.set(LinkState.BluetoothOff)
                        try { bleManager.stopScanning() } catch (_: Exception) {}
                        HeadphoneLink.onConnectionEvent(this@AirPodsService, DeviceChoice.current(this@AirPodsService).address)
                    }
                    BluetoothAdapter.STATE_ON -> {
                        GlintStatus.set(LinkState.Idle)
                        serviceScope.launch {
                            bleManager.startScanning()
                            delay(2_000)
                            if (a2dpProxy == null && headsetProxy == null) openProfileProxies()
                            scanConnectedAudioDevices()
                            HeadphoneLink.refresh(this@AirPodsService)
                        }
                    }
                }
                return
            }
            val bluetoothDevice = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                ?: return
            Log.d(TAG, "Received bluetooth broadcast: action=$action")
            when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> onBluetoothDeviceEvent(bluetoothDevice, allowSdp = true)
                BluetoothDevice.ACTION_UUID -> onBluetoothDeviceEvent(bluetoothDevice, allowSdp = false)

                "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED",
                "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED" -> {
                    // Chosen headphones follow every change (connecting and leaving).
                    HeadphoneLink.onConnectionEvent(context ?: this@AirPodsService, bluetoothDevice.address)
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        onBluetoothDeviceEvent(bluetoothDevice)
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        val saved = sharedPreferences.getString("mac_address", "") ?: ""
                        if (airPodsChosen() && (bluetoothDevice.address == device?.address || (saved.isNotBlank() && bluetoothDevice.address == saved))) {
                            handlePossibleUnexpectedDisconnect(bluetoothDevice)
                        }
                    }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    HeadphoneLink.onConnectionEvent(context ?: this@AirPodsService, bluetoothDevice.address)
                    val saved = sharedPreferences.getString("mac_address", "") ?: ""
                    if (airPodsChosen() && (bluetoothDevice.address == device?.address || (saved.isNotBlank() && bluetoothDevice.address == saved))) {
                        handlePossibleUnexpectedDisconnect(bluetoothDevice)
                    }
                    if (reconnectTarget == bluetoothDevice.address) {
                        reconnectJob?.cancel()
                        if (BluetoothConnectionManager.aacpSocket?.isConnected != true) {
                            GlintStatus.set(LinkState.Idle)
                        }
                    }
                }
            }
        }
    }

    val externalBroadcastFilter = IntentFilter().apply {
        addAction("me.kavishdevar.librepods.SET_ANC_MODE")
        addAction("me.kavishdevar.librepods.CONVO_DETECT")
    }
    var externalBroadcastReceiver: BroadcastReceiver? = null

    @SuppressLint("InlinedApi", "MissingPermission", "UnspecifiedRegisterReceiverFlag")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service started with intent action: ${intent?.action}")

        when (intent?.action) {
            GlintActions.DEVICE_APPEARED -> {
                val address = intent.getStringExtra(GlintActions.EXTRA_ADDRESS)
                Log.d(TAG, "Companion presence: device appeared $address")
                if (address != null && hasBluetoothConnectPermission()) {
                    try {
                        bluetoothAdapterOrNull()?.getRemoteDevice(address)?.let {
                            onBluetoothDeviceEvent(it, fromUserOrSystemWake = true)
                        }
                    } catch (e: IllegalArgumentException) {
                        Log.w(TAG, "Bad address from companion service: $address")
                    }
                }
            }
            GlintActions.RETRY_CONNECT -> retryConnectionNow()
        }

        if (intent?.action == "me.kavishdevar.librepods.RECONNECT_AFTER_REVERSE") {
            Log.d(TAG, "reconnect after reversed received, taking over")
            disconnectedBecauseReversed = false
            otherDeviceTookOver = false
            // Socket writes: off the main thread.
            serviceScope.launch { takeOver("music", manualTakeOverAfterReversed = true) }
        }

        return START_STICKY
    }

    /** This phone's Bluetooth address through a root shell ("" without root), giving up after 3 seconds. Not for the main thread. */
    private fun readOwnMacWithRoot(): String = try {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "settings get secure bluetooth_address"))
        if (!process.waitFor(3, TimeUnit.SECONDS)) {
            process.destroy()
            ""
        } else if (process.exitValue() == 0) {
            process.inputStream.bufferedReader().use { it.readLine()?.trim().orEmpty() }
        } else ""
    } catch (e: Exception) {
        Log.e(TAG, "Error retrieving local MAC address: ${e.message}. We probably aren't rooted.")
        ""
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("MissingPermission", "HardwareIds")
    fun takeOver(
        takingOverFor: String,
        manualTakeOverAfterReversed: Boolean = false,
        startHeadTrackingAgain: Boolean = false
    ) {
        if (!airPodsChosen()) return // taking over is an AirPods feature; other headphones never get it
        if (takingOverFor == "reverse") {
            aacpManager.sendControlCommand(
                AACPManager.Companion.ControlCommandIdentifiers.OWNS_CONNECTION.value, 1
            )
            aacpManager.sendMediaInformataion(
                localMac
            )
            aacpManager.sendHijackReversed(
                localMac
            )
            connectAudio(
                this@AirPodsService, device
            )
            otherDeviceTookOver = false
        }
        val ownsConnection = aacpManager.getControlCommandStatus(AACPManager.Companion.ControlCommandIdentifiers.OWNS_CONNECTION)?.value?.get(0)?.toInt()
        Log.d(
            TAG, "owns connection: $ownsConnection"
        )
        if (BluetoothConnectionManager.aacpSocket?.isConnected == true) {
            if (!XposedRemotePrefProvider.create().getBoolean("vendor_id_hook", false) || ownsConnection == 0) {
                Log.d(TAG, "not taking over, vendorid is probably not set to apple")
                return
            }
            if (aacpManager.getControlCommandStatus(AACPManager.Companion.ControlCommandIdentifiers.OWNS_CONNECTION)?.value[0]?.toInt() != 1 || (aacpManager.audioSource?.mac != localMac && aacpManager.audioSource?.type != AACPManager.Companion.AudioSourceType.NONE)) {
                if (disconnectedBecauseReversed) {
                    if (manualTakeOverAfterReversed) {
                        Log.d(TAG, "forcefully taking over despite reverse as user requested")
                        disconnectedBecauseReversed = false
                    } else {
                        Log.d(
                            TAG,
                            "connected locally, but can not hijack as other device had reversed"
                        )
                        return
                    }
                }

                Log.d(TAG, "already connected locally, hijacking connection by asking AirPods")
                aacpManager.sendControlCommand(
                    AACPManager.Companion.ControlCommandIdentifiers.OWNS_CONNECTION.value, 1
                )
                aacpManager.sendMediaInformataion(
                    localMac
                )
                aacpManager.sendSmartRoutingShowUI(
                    localMac
                )
                aacpManager.sendHijackRequest(
                    localMac
                )
                otherDeviceTookOver = false
                connectAudio(this, device)
                showIsland(
                    this,
                    budsLevelForIsland(),
                    IslandType.CONNECTED
                )

                serviceScope.launch(Dispatchers.IO) {
                    delay(500) // a2dp takes time, and so does taking control + AirPods pause it for no reason after connecting
                    if (takingOverFor == "music") {
                        Log.d(TAG, "Resuming music after taking control")
                        MediaController.sendPlay(replayWhenPaused = true)
                    } else if (startHeadTrackingAgain) {
                        Log.d(TAG, "Starting head tracking again after taking control")
                        delay(500)
                        kotlinx.coroutines.withContext(Dispatchers.Main) { startHeadTracking() }
                    }
                    delay(1000) // should ideally have a callback when it's taken over because for some reason android doesn't dispatch when it's paused
                    if (takingOverFor == "music") {
                        Log.d(TAG, "resuming again just in case")
                        MediaController.sendPlay(force = true)
                    }
                }
            } else {
                Log.d(
                    TAG, "Already connected locally and already own connection, skipping takeover"
                )
            }
            return
        }

//        if (CrossDevice.isAvailable) {
//            Log.d(TAG, "CrossDevice is available, continuing")
//        }
//        else if (bleManager.getMostRecentStatus()?.isLeftInEar == true || bleManager.getMostRecentStatus()?.isRightInEar == true) {
//            Log.d(TAG, "At least one AirPod is in ear, continuing")
//        }
//        else {
//            Log.d(TAG, "CrossDevice not available and AirPods not in ear, skipping")
//            return
//        }

        if (bleManager.getMostRecentStatus()?.isLeftInEar == false && bleManager.getMostRecentStatus()?.isRightInEar == false) {
            Log.d(TAG, "Both AirPods are out of ear, not taking over audio")
            return
        }

        val shouldTakeOverPState = when (takingOverFor) {
            "music" -> config.takeoverWhenMediaStart
            "call" -> config.takeoverWhenRingingCall
            else -> false
        }

        if (!shouldTakeOverPState) {
            Log.d(TAG, "Not taking over audio, phone state takeover disabled")
            return
        }

        val shouldTakeOver = when (bleManager.getMostRecentStatus()?.connectionState) {
            "Disconnected" -> config.takeoverWhenDisconnected
            "Idle" -> config.takeoverWhenIdle
            "Music" -> config.takeoverWhenMusic
            "Call" -> config.takeoverWhenCall
            "Ringing" -> config.takeoverWhenCall
            "Hanging Up" -> config.takeoverWhenCall
            else -> false
        }

        if (!shouldTakeOver) {
            Log.d(TAG, "Not taking over audio, airpods state takeover disabled")
            return
        }

        if (takingOverFor == "music") {
            Log.d(TAG, "Pausing music so that it doesn't play through speakers")
            MediaController.pausedWhileTakingOver = true
            MediaController.sendPause(true)
        } else {
            handleIncomingCallOnceConnected = true
        }

        Log.d(TAG, "Taking over audio")
//        CrossDevice.sendRemotePacket(CrossDevicePackets.REQUEST_DISCONNECT.packet)
        Log.d(TAG, macAddress)

//        sharedPreferences.edit { putBoolean("CrossDeviceIsAvailable", false) }
        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        val bluetoothAdapter = bluetoothManager.adapter
        device = bluetoothAdapter.bondedDevices.find {
            it.address == macAddress
        }

        if (device != null) {
            if (config.bleOnlyMode) {
                // In BLE-only mode, just show connecting status without actual L2CAP connection
                Log.d(TAG, "BLE-only mode: showing connecting status without L2CAP connection")
                updateNotificationContent(
                    true, config.deviceName, batteryNotification.getBattery()
                )
                // Set a temporary connecting state
//                isConnectedLocally = false // Keep as false since we're not actually connecting to L2CAP
            } else {
                device?.let {
                    startReconnectLoop(it, likelyOnly = false, force = true)
                    connectAudio(this, it)
                }
            }
        }
        showIsland(
            this,
            budsLevelForIsland(),
            IslandType.TAKING_OVER
        )

//        CrossDevice.isAvailable = false
    }

    /** Lower of the two bud levels, or 0 before any battery report (was a crashing `!!`). */
    private fun budsLevelForIsland(): Int = batteryNotification.getBattery()
        .filter { it.component == BatteryComponent.LEFT || it.component == BatteryComponent.RIGHT }
        .minOfOrNull { it.level } ?: 0

    // ---- Glint connection supervisor -------------------------------------------------------
    // Connection attempts are serialized on one background lane, retried with backoff while the
    // audio link to the AirPods is up, and reported through GlintStatus so the app and overlays
    // can show an honest state instead of silently doing nothing.

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val connectLane = Dispatchers.IO.limitedParallelism(1)
    private val reconnectPolicy = ReconnectPolicy()
    private var reconnectJob: Job? = null
    private var reconnectTarget: String? = null
    @Volatile private var userRequestedDisconnect = false
    private var a2dpProxy: BluetoothProfile? = null
    private var headsetProxy: BluetoothProfile? = null
    private var lastBleTriggeredAttempt = 0L

    private fun hasBluetoothConnectPermission(): Boolean =
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothAdapterOrNull(): BluetoothAdapter? =
        getSystemService(BluetoothManager::class.java)?.adapter

    /** Keep A2DP and headset proxies open so we can ask "is the audio link still up?" cheaply. */
    @SuppressLint("MissingPermission")
    private fun openProfileProxies() {
        val adapter = bluetoothAdapterOrNull() ?: return
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                when (profile) {
                    BluetoothProfile.A2DP -> a2dpProxy = proxy
                    BluetoothProfile.HEADSET -> headsetProxy = proxy
                }
                scanConnectedAudioDevices()
                HeadphoneLink.refresh(this@AirPodsService)
            }

            override fun onServiceDisconnected(profile: Int) {
                when (profile) {
                    BluetoothProfile.A2DP -> a2dpProxy = null
                    BluetoothProfile.HEADSET -> headsetProxy = null
                }
            }
        }
        try {
            adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP)
            adapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET)
        } catch (e: Exception) {
            Log.w(TAG, "Could not open profile proxies: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun isAudioLinkUp(device: BluetoothDevice): Boolean {
        return try {
            val a2dp = a2dpProxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
            val hfp = headsetProxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
            val audioManager = getSystemService(AudioManager::class.java)
            val btInputUp = audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.any {
                (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                    it.address.equals(device.address, ignoreCase = true)
            } == true
            val btOutputUp = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any {
                (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) &&
                    it.address.equals(device.address, ignoreCase = true)
            } == true
            // If proxies are not ready yet, fall back to "yes" so we still try.
            a2dp || hfp || btInputUp || btOutputUp || (a2dpProxy == null && headsetProxy == null)
        } catch (e: Exception) {
            true
        }
    }

    private val sdpFetchTimes = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var disconnectCheckJob: Job? = null

    /** Called whenever Android reports a device on the audio profiles or the ACL link. */
    @SuppressLint("MissingPermission")
    fun onBluetoothDeviceEvent(
        device: BluetoothDevice,
        fromUserOrSystemWake: Boolean = false,
        allowSdp: Boolean = true,
    ) {
        if (!hasBluetoothConnectPermission()) {
            GlintStatus.set(LinkState.NoPermission)
            return
        }
        val deviceName = try { device.name } catch (_: SecurityException) { null }
        val deviceUuids = try { device.uuids?.map { it.uuid.toString() } } catch (_: SecurityException) { null }
        // Only the chosen device is acted on: AirPods get the control channel, other chosen
        // headphones get their own light path, and everything else is left alone.
        when (DeviceChoice.route(DeviceChoice.current(this), device.address, deviceName, deviceUuids)) {
            DeviceChoice.Route.IGNORE -> return
            DeviceChoice.Route.HEADPHONES -> {
                HeadphoneLink.onConnectionEvent(this, device.address)
                return
            }
            DeviceChoice.Route.AIRPODS -> Unit
        }
        val saved = sharedPreferences.getString("mac_address", "") ?: ""
        val match = AirPodsDetection.match(
            address = device.address,
            name = deviceName,
            uuids = deviceUuids,
            savedAddress = saved,
        )
        Log.d(TAG, "Bluetooth device event ${device.address}: match=$match")
        if (match == AirPodsDetection.Match.NONE) {
            // Never loop on ACTION_UUID, skip devices that already have cached UUIDs once AirPods
            // are paired, and rate-limit SDP fetches to once per 10 minutes per MAC.
            val skipKnownOther = saved.isNotBlank() && !deviceUuids.isNullOrEmpty()
            if (allowSdp && !skipKnownOther) {
                val now = SystemClock.elapsedRealtime()
                val last = sdpFetchTimes[device.address] ?: 0L
                if (last == 0L || now - last >= 10 * 60_000L) {
                    sdpFetchTimes[device.address] = now
                    try { device.fetchUuidsWithSdp() } catch (_: Exception) {}
                }
            }
            return
        }
        unexpectedDisconnectNotice = null
        disconnectCheckJob?.cancel()
        if (BluetoothConnectionManager.aacpSocket?.isConnected == true &&
            this.device?.address == device.address) return
        userRequestedDisconnect = false
        startReconnectLoop(device, likelyOnly = match == AirPodsDetection.Match.LIKELY, force = fromUserOrSystemWake)
    }

    /** Look at what is already connected (service start, Bluetooth turned on, profile proxy ready). */
    @SuppressLint("MissingPermission")
    fun scanConnectedAudioDevices() {
        if (!hasBluetoothConnectPermission()) return
        val devices = buildSet {
            try { a2dpProxy?.connectedDevices?.let { addAll(it) } } catch (_: Exception) {}
            try { headsetProxy?.connectedDevices?.let { addAll(it) } } catch (_: Exception) {}
        }
        devices.forEach { onBluetoothDeviceEvent(it) }
    }

    @SuppressLint("MissingPermission")
    private fun startReconnectLoop(device: BluetoothDevice, likelyOnly: Boolean, force: Boolean) {
        if (!force && reconnectJob?.isActive == true && reconnectTarget == device.address) return
        reconnectJob?.cancel()
        reconnectTarget = device.address
        val label = sharedPreferences.getString("name", null)?.takeIf { it.isNotBlank() }
            ?: try { device.name } catch (_: SecurityException) { null } ?: "AirPods"
        reconnectJob = serviceScope.launch(connectLane) {
            val maxAttempts = if (likelyOnly) 3 else reconnectPolicy.maxAttempts
            var lastError = ""
            for (attempt in 0 until maxAttempts) {
                val wait = reconnectPolicy.delayBefore(attempt) ?: break
                if (wait > 0) delay(wait)
                if (userRequestedDisconnect) return@launch
                if (BluetoothConnectionManager.aacpSocket?.isConnected == true) return@launch
                if ((!force || attempt > 0) && !isAudioLinkUp(device)) {
                    Log.d(TAG, "Audio link to ${device.address} is gone, stop retrying")
                    if (bluetoothAdapterOrNull()?.isEnabled == true) GlintStatus.set(LinkState.Idle)
                    return@launch
                }
                GlintStatus.set(
                    if (attempt == 0) LinkState.Connecting(label, attempt)
                    else LinkState.Retrying(label, attempt, lastError)
                )
                val adapter = bluetoothAdapterOrNull() ?: return@launch
                val result = connectToSocket(adapter, device)
                if (result == null) {
                    GlintStatus.recordSuccess()
                    return@launch
                }
                lastError = result
                GlintStatus.recordFailure()
                if (GlintStatus.consecutiveFailures.value >= reconnectPolicy.attemptsBeforeBlockedVerdict &&
                    !sharedPreferences.getBoolean("connection_successful", false)
                ) {
                    sharedPreferences.edit { putBoolean("glint_blocked_observed", true) }
                }
            }
            GlintStatus.set(LinkState.GaveUp(label, lastError))
        }
    }

    private fun bothChargingInCase(): Boolean {
        val b = batteryNotification.getBattery()
        val left = b.find { it.component == BatteryComponent.LEFT }?.status
        val right = b.find { it.component == BatteryComponent.RIGHT }?.status
        return left == BatteryStatus.CHARGING && right == BatteryStatus.CHARGING && !budsWorn()
    }

    /** True if another non-AirPods audio output (e.g. Beats Solo 4, car, or BT speaker) is currently connected. */
    private fun anotherBluetoothOutputActive(airPodsAddr: String?): Boolean = runCatching {
        val am = getSystemService(AudioManager::class.java) ?: return false
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) &&
                (airPodsAddr == null || !it.address.equals(airPodsAddr, ignoreCase = true))
        }
    }.getOrDefault(false)

    /** Called when the control channel's read loop ends for any reason. */
    private fun onControlChannelClosed(device: BluetoothDevice) {
        MediaController.cancelConversationDucking(restoreVolume = true)
        modeBeforeCall = null
        modeBeforeOneBud = null
        modeChangedManuallyDuringCall = false
        modeChangedManuallyDuringOneBud = false
        lastAutoSentListeningMode = null
        wasCasePresent = null
        if (userRequestedDisconnect) {
            if (bluetoothAdapterOrNull()?.isEnabled == true) GlintStatus.set(LinkState.Idle)
            return
        }
        val wasWorn = budsWorn()
        val wasActive = wasWorn || isInCall || MediaController.isVoiceOrCallActive() || MediaController.getMusicActive()
        disconnectCheckJob?.cancel()
        disconnectCheckJob = serviceScope.launch {
            var waited = 0L
            for ((index, targetMs) in SmartAudioRules.CONTROL_RECONNECT_CHECKS_MS.withIndex()) {
                val step = (targetMs - waited).coerceAtLeast(0L)
                if (step > 0L) delay(step)
                waited = targetMs
                if (userRequestedDisconnect) return@launch
                if (BluetoothConnectionManager.aacpSocket?.isConnected == true) return@launch
                if (isAudioLinkUp(device)) {
                    Log.d(TAG, "Control channel closed while audio is still up (check ${index + 1}), reconnecting")
                    startReconnectLoop(device, likelyOnly = false, force = true)
                    return@launch
                }
                if (index == 0 && wasActive && !bothChargingInCase() && !otherDeviceTookOver && !disconnectedBecauseReversed) {
                    Log.d(TAG, "Audio dropped while active; requesting audio reconnect")
                    connectAudio(this@AirPodsService, device)
                }
                if (targetMs >= SmartAudioRules.DISCONNECT_SETTLE_MS &&
                    SmartAudioRules.shouldAnnounceUnexpectedDisconnect(
                        userRequested = userRequestedDisconnect || otherDeviceTookOver || disconnectedBecauseReversed,
                        wasWornOrActive = wasActive,
                        bothChargingInCase = bothChargingInCase(),
                        stillConnected = isAudioLinkUp(device) || BluetoothConnectionManager.aacpSocket?.isConnected == true,
                    )
                ) {
                    announceUnexpectedDisconnect(device)
                }
            }
            if (BluetoothConnectionManager.aacpSocket?.isConnected != true) {
                // Only auto-pause if the AirPods were actually being worn and audio didn't move to another BT device.
                if (config.earDetectionEnabled && wasWorn && MediaController.getMusicActive() &&
                    !isInCall && !MediaController.isVoiceOrCallActive() && !anotherBluetoothOutputActive(device.address)
                ) {
                    MediaController.sendPause(force = true)
                }
                earDetectionNotification.status = listOf(0x01, 0x01)
                waitingForA2dpToPlay = false
                val cur = GlintStatus.link.value
                if (cur !is LinkState.BluetoothOff && reconnectJob?.isActive != true) {
                    GlintStatus.set(LinkState.Idle)
                }
            }
        }
    }

    private fun handlePossibleUnexpectedDisconnect(target: BluetoothDevice) {
        if (userRequestedDisconnect || otherDeviceTookOver || disconnectedBecauseReversed) return
        if (bothChargingInCase()) return
        val wasActive = budsWorn() || isInCall || MediaController.isVoiceOrCallActive() || MediaController.getMusicActive()
        if (!wasActive) return
        // If a control-channel close check is already running, let that single job manage recovery.
        if (disconnectCheckJob?.isActive == true) return
        disconnectCheckJob = serviceScope.launch {
            delay(800L)
            if (userRequestedDisconnect || otherDeviceTookOver || disconnectedBecauseReversed || bothChargingInCase()) return@launch
            if (!isAudioLinkUp(target)) {
                connectAudio(this@AirPodsService, target)
            }
            delay(SmartAudioRules.DISCONNECT_SETTLE_MS - 800L)
            val stillUp = isAudioLinkUp(target) || BluetoothConnectionManager.aacpSocket?.isConnected == true
            if (SmartAudioRules.shouldAnnounceUnexpectedDisconnect(
                    userRequested = userRequestedDisconnect || otherDeviceTookOver || disconnectedBecauseReversed,
                    wasWornOrActive = wasActive,
                    bothChargingInCase = bothChargingInCase(),
                    stillConnected = stillUp,
                )
            ) {
                announceUnexpectedDisconnect(target)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun announceUnexpectedDisconnect(target: BluetoothDevice?) {
        val now = SystemClock.elapsedRealtime()
        if (lastDisconnectAlertAt > 0L && now - lastDisconnectAlertAt < 15_000L) return
        lastDisconnectAlertAt = now
        val label = sharedPreferences.getString("name", null)?.takeIf { it.isNotBlank() }
            ?: try { target?.name } catch (_: SecurityException) { null }
            ?: config.deviceName.ifBlank { "AirPods" }
        unexpectedDisconnectNotice = "Audio dropped \u00B7 tap Reconnect"
        refreshNotification(force = true)
        if (sharedPreferences.getBoolean(IslandPrefs.PREF_MASTER, true) && Settings.canDrawOverlays(this)) {
            pushOverlaySnapshot()
            GlintOverlays.showIsland(
                this,
                IslandEvent.Problem("$label disconnected", "Audio dropped \u00B7 tap Reconnect", reconnect = true)
            )
        }
    }

    /** User pressed "Try again" in the app or notification. */
    @SuppressLint("MissingPermission")
    fun retryConnectionNow() {
        if (!airPodsChosen()) {
            HeadphoneLink.refresh(this)
            return
        }
        if (!hasBluetoothConnectPermission()) {
            GlintStatus.set(LinkState.NoPermission)
            return
        }
        userRequestedDisconnect = false
        val adapter = bluetoothAdapterOrNull() ?: return
        if (!adapter.isEnabled) {
            GlintStatus.set(LinkState.BluetoothOff)
            return
        }
        val saved = sharedPreferences.getString("mac_address", "") ?: ""
        val connected = buildSet {
            try { a2dpProxy?.connectedDevices?.let { addAll(it) } } catch (_: Exception) {}
            try { headsetProxy?.connectedDevices?.let { addAll(it) } } catch (_: Exception) {}
        }
        val target = connected.firstOrNull { it.address == saved }
            ?: connected.firstOrNull {
                AirPodsDetection.match(it.address, try { it.name } catch (_: SecurityException) { null }, it.uuids?.map { u -> u.uuid.toString() }, saved) != AirPodsDetection.Match.NONE
            }
            ?: try { adapter.bondedDevices.orEmpty().firstOrNull { it.address == saved } } catch (_: SecurityException) { null }
        if (target != null) startReconnectLoop(target, likelyOnly = false, force = true)
        else GlintStatus.set(LinkState.Idle)
    }

    /**
     * Opens the AirPods control channel (AAP over L2CAP). Blocking, so it runs on the connect
     * lane. Returns null on success, otherwise a short description of what went wrong.
     */
    @SuppressLint("MissingPermission", "UnspecifiedRegisterReceiverFlag")
    fun connectToSocket(
        adapter: BluetoothAdapter, device: BluetoothDevice, manual: Boolean = false
    ): String? {
        if (BluetoothConnectionManager.aacpSocket?.isConnected == true) return null
        Log.d(TAG, "<LogCollector:Start> Connecting to socket")
        val uuid: ParcelUuid = ParcelUuid.fromString(AirPodsDetection.AAP_UUID)
        val socket = try {
            createBluetoothSocket(adapter, device, uuid, 4097)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create BluetoothSocket: ${e.message}")
            showSocketConnectionFailureNotification("Failed to create Bluetooth socket: ${e.localizedMessage}")
            return "Android refused to open the channel (${e.javaClass.simpleName})"
        }

        // BluetoothSocket.connect() ignores coroutine cancellation, so the timeout is enforced
        // by closing the socket from a watchdog; connect() then throws and we move on.
        val watchdog = serviceScope.launch {
            delay(8_000)
            if (!socket.isConnected) try { socket.close() } catch (_: Exception) {}
        }
        try {
            socket.connect()
        } catch (e: Exception) {
            watchdog.cancel()
            try { socket.close() } catch (_: Exception) {}
            Log.d(TAG, "<LogCollector:Complete:Failed> Socket not connected, ${e.message}")
            if (manual) sendToast("Couldn't connect to your AirPods: ${e.localizedMessage}")
            return e.localizedMessage ?: e.javaClass.simpleName
        }
        watchdog.cancel()
        if (!socket.isConnected) {
            Log.d(TAG, "<LogCollector:Complete:Failed> socket not connected")
            return "Timed out"
        }

        this@AirPodsService.device = device
        val xposedRemotePref = XposedRemotePrefProvider.create()
        val attSocket = if (xposedRemotePref.getBoolean("vendor_id_hook", false)) {
            try {
                createBluetoothSocket(
                    adapter, device, ParcelUuid.fromString("00000000-0000-0000-0000-000000000000"), 31
                ).also { it.connect() }
            } catch (e: Exception) {
                Log.w(TAG, "ATT socket failed (root-only features stay off): ${e.message}")
                null
            }
        } else null

        BluetoothConnectionManager.aacpSocket = socket
        BluetoothConnectionManager.attSocket = attSocket
        if (this::bleManager.isInitialized) {
            bleManager.setControlChannelConnected(true)
        }
        if (attSocket != null) {
            try {
                attManager.startReader()
                attManager.readCharacteristic(ATTHandles.LOUD_SOUND_REDUCTION)
                attManager.readCharacteristic(ATTHandles.TRANSPARENCY)
                attManager.readCharacteristic(ATTHandles.HEARING_AID)
            } catch (e: Exception) {
                Log.w(TAG, "ATT reads failed: ${e.message}")
            }
        }

        // Create AirPodsInstance from stored config if available
        if (airpodsInstance == null && config.airpodsModelNumber.isNotEmpty()) {
            val model = AirPodsModels.getModelByModelNumber(config.airpodsModelNumber)
            if (model != null) {
                airpodsInstance = AirPodsInstance(
                    name = config.airpodsName,
                    model = model,
                    actualModelNumber = config.airpodsModelNumber,
                    serialNumber = config.airpodsSerialNumber,
                    leftSerialNumber = config.airpodsLeftSerialNumber,
                    rightSerialNumber = config.airpodsRightSerialNumber,
                    version1 = config.airpodsVersion1,
                    version2 = config.airpodsVersion2,
                    version3 = config.airpodsVersion3,
                )
            }
        }
        setMetadatas(device)

        macAddress = device.address
        sharedPreferences.edit {
            putString("mac_address", device.address)
            putBoolean("connection_successful", true)
            putBoolean("glint_blocked_observed", false)
            if (!sharedPreferences.contains("first_connection_successful_time")) {
                putLong("first_connection_successful_time", System.currentTimeMillis())
            }
        }
        if (config.deviceName == "AirPods") {
            try { device.name } catch (_: SecurityException) { null }?.let {
                config.deviceName = it
                sharedPreferences.edit { putString("name", it) }
            }
        }
        unexpectedDisconnectNotice = null
        GlintStatus.set(LinkState.Connected(config.deviceName))
        announceConnected()
        listeningModeReports = 0
        GlintOverlays.takeBackHandler = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) takeOver("reverse") }
        CompanionLink.ensureObserving(this, device.address)
        updateNotificationContent(true, config.deviceName, batteryNotification.getBattery())
        Log.d(TAG, "<LogCollector:Complete:Success> Socket connected")
        sendBroadcast(Intent(AirPodsNotifications.AIRPODS_L2CAP_CONNECTED).setPackage(packageName))

        aacpManager.sendPacket(aacpManager.createHandshakePacket())
        aacpManager.sendSetFeatureFlagsPacket()
        aacpManager.sendNotificationRequest()
        aacpManager.sendSomePacketIDontKnowWhatItIs()
        Log.d(TAG, "Requesting proximity keys")
        aacpManager.sendRequestProximityKeys((AACPManager.Companion.ProximityKeyType.IRK.value + AACPManager.Companion.ProximityKeyType.ENC_KEY.value).toByte())
        serviceScope.launch {
            delay(250)
            if (socket.isConnected) {
                aacpManager.sendSetFeatureFlagsPacket()
                aacpManager.sendNotificationRequest()
            }
            if (handleIncomingCallOnceConnected) handleIncomingCall()

            sendBroadcast(
                Intent(AirPodsNotifications.AIRPODS_CONNECTED).putExtra("device", device)
                    .apply { setPackage(packageName) })

            setupStemActions()

            val buffer = ByteArray(1024)
            while (socket.isConnected) {
                try {
                    val bytesRead = socket.inputStream.read(buffer)
                    if (bytesRead > 0) {
                        val data = buffer.copyOfRange(0, bytesRead)
                        aacpManager.receivePacket(data)
                    } else if (bytesRead == -1) {
                        Log.d("AirPodsService", "socket closed (bytesRead = -1)")
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error reading data, we have probably disconnected: ${e.message}")
                    break
                }
            }
            Log.d("AirPods Service", "socket closed")
            try { socket.close() } catch (_: Exception) {}
            // Guard against a superseded read loop tearing down a newer active socket.
            if (BluetoothConnectionManager.aacpSocket === socket) {
                BluetoothConnectionManager.aacpSocket = null
                if (this@AirPodsService::bleManager.isInitialized) {
                    bleManager.setControlChannelConnected(false)
                }
                aacpManager.disconnected()
                updateNotificationContent(false)
                sendBroadcast(Intent(AirPodsNotifications.AIRPODS_DISCONNECTED).apply {
                    setPackage(packageName)
                })
                onControlChannelClosed(device)
            }
        }
        return null
    }

    fun disconnectForCD() {
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        disconnectCheckJob?.cancel()
        val socket = BluetoothConnectionManager.aacpSocket
        BluetoothConnectionManager.aacpSocket = null
        if (this::bleManager.isInitialized) bleManager.setControlChannelConnected(false)
        if (socket != null) serviceScope.launch(Dispatchers.IO) { runCatching { socket.close() } }
        MediaController.pausedWhileTakingOver = false
        Log.d(TAG, "Disconnected from AirPods, showing island.")
        // Glint: battery levels may not have arrived yet; the old `!!` crashed the service here.
        val levels = batteryNotification.getBattery()
            .filter { it.component == BatteryComponent.LEFT || it.component == BatteryComponent.RIGHT }
            .map { it.level }
        showIsland(this, levels.minOrNull() ?: 0, IslandType.MOVED_TO_REMOTE)
        if (a2dpProxy?.connectedDevices?.isNotEmpty() == true) {
            MediaController.sendPause()
        }
    }

    fun disconnectAirPods() {
        // The user asked for this: don't let the auto-reconnect undo it.
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        disconnectCheckJob?.cancel()
        teardownAirPodsLink()

        if (checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") == PackageManager.PERMISSION_GRANTED) {
            if (a2dpProxy?.connectedDevices?.isNotEmpty() == true) MediaController.sendPause()
            // BluetoothDevice.disconnect() only exists on Android 17+; calling it on older
            // versions throws NoSuchMethodError, which the catch below would not stop.
            if (Build.VERSION.SDK_INT >= 37) {
                try {
                    device?.disconnect()
                } catch (e: Exception) {
                    Log.w(TAG, "device.disconnect() failed, $e")
                }
            }
        }
        if (checkSelfPermission("android.permission.MODIFY_PHONE_STATE") == PackageManager.PERMISSION_GRANTED) {
            if (headsetProxy?.connectedDevices?.isNotEmpty() == true) MediaController.sendPause()
        }
        Log.d(TAG, "Disconnected AirPods upon user request")
    }

    val earDetectionNotification = AirPodsNotifications.EarDetection()
    val ancNotification = AirPodsNotifications.ANC()
    val batteryNotification = AirPodsNotifications.BatteryNotification()
    val conversationAwarenessNotification =
        AirPodsNotifications.ConversationalAwarenessNotification()

    @Suppress("unused")
    fun setEarDetection(enabled: Boolean) {
        if (config.earDetectionEnabled != enabled) {
            config.earDetectionEnabled = enabled
            sharedPreferences.edit { putBoolean("automatic_ear_detection", enabled) }
        }
    }

    fun getBattery(): List<Battery> {
        return batteryNotification.getBattery()
    }

    fun getANC(): Int {
        return ancNotification.status
    }

    fun disconnectAudio(context: Context, device: BluetoothDevice?) {
        if (device == null) return
        if (checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") == PackageManager.PERMISSION_GRANTED) {
            a2dpProxy?.let { proxy ->
                try {
                    if (proxy.getConnectionState(device) != BluetoothProfile.STATE_DISCONNECTED) {
                        val method = proxy.javaClass.getMethod(
                            "setConnectionPolicy", BluetoothDevice::class.java, Int::class.java
                        )
                        method.invoke(proxy, device, 0)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "A2DP disconnect failed: ${e.message}")
                }
            }
        }
        if (checkSelfPermission("android.permission.MODIFY_PHONE_STATE") == PackageManager.PERMISSION_GRANTED) {
            headsetProxy?.let { proxy ->
                try {
                    val method = proxy.javaClass.getMethod(
                        "setConnectionPolicy", BluetoothDevice::class.java, Int::class.java
                    )
                    method.invoke(proxy, device, 0)
                } catch (e: Exception) {
                    Log.w(TAG, "HEADSET disconnect failed: ${e.message}")
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun connectAudio(context: Context, device: BluetoothDevice?) {
        if (device == null) return
        val hasPrivilegedBt = context.checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") == PackageManager.PERMISSION_GRANTED
        val hasModifyPhone = checkSelfPermission("android.permission.MODIFY_PHONE_STATE") == PackageManager.PERMISSION_GRANTED
        // Non-root phones don't hold BLUETOOTH_PRIVILEGED / MODIFY_PHONE_STATE; avoid opening
        // fresh profile proxies just to hit SecurityException/NoSuchMethodException on SystemApi connect().
        if (!hasPrivilegedBt && !hasModifyPhone) return

        var attemptedA2dp = false
        if (hasPrivilegedBt) {
            val proxy = a2dpProxy
            if (proxy != null && !isInCall && !MediaController.isVoiceOrCallActive() &&
                proxy.getConnectionState(device) != BluetoothProfile.STATE_CONNECTED
            ) {
                attemptedA2dp = true
                runCatching {
                    proxy.javaClass.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.java)
                        .invoke(proxy, device, 100)
                    proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                        .invoke(proxy, device)
                }.onFailure { Log.w(TAG, "A2DP connect failed: ${it.message}") }
            }
        }
        if (attemptedA2dp && MediaController.pausedWhileTakingOver && !isInCall && !MediaController.isVoiceOrCallActive()) {
            MediaController.sendPlay()
        }
        if (hasModifyPhone) {
            val proxy = headsetProxy
            if (proxy != null && proxy.getConnectionState(device) != BluetoothProfile.STATE_CONNECTED) {
                runCatching {
                    proxy.javaClass.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.java)
                        .invoke(proxy, device, 100)
                    proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                        .invoke(proxy, device)
                }.onFailure { Log.w(TAG, "HEADSET connect failed: ${it.message}") }
            }
        }
    }

    fun setName(name: String) {
        aacpManager.sendRename(name)

        if (config.deviceName != name) {
            config.deviceName = name
            device?.alias = name
            sharedPreferences.edit { putString("name", name) }
        }

        updateNotificationContent(true, name, batteryNotification.getBattery())
        Log.d(TAG, "setName: $name")
    }

    @SuppressLint("MissingPermission")
    override fun onDestroy() {
        clearPacketLogs()
        Log.d(TAG, "Service stopped is being destroyed for some reason!")

        sharedPreferences.unregisterOnSharedPreferenceChangeListener(this)
        synchronized(hrLock) {
            if (hrService != 0 && BluetoothConnectionManager.aacpSocket?.isConnected == true) {
                runCatching { aacpManager.sendSensorInterval(hrService, 0L) }
            }
            hrService = 0
            hrWatchdog?.cancel()
            hrWatchdog = null
            hrGlanceJob?.cancel()
            hrGlanceJob = null
            hrPauseJob?.cancel()
            hrPauseJob = null
        }
        val openSamples = HeartRate.state.value.samples
        if (openSamples.size >= 2) {
            val app = applicationContext
            Thread({ runCatching { HeartHistory.save(app, openSamples) } }, "pro-hr-save").start()
        }
        me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge.airPodsMicBridge = null
        AirPodsRecorder.pcmTap = null
        if (AirPodsRecorder.state.value.recording) {
            AirPodsRecorder.endBlocking()
        }
        HeartLink.detach()
        HeartLocal.detach()
        VolumeGuard.detach(this)
        unregisterA2dpConnectionReceiver()

        val audioManager = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioModeListener?.let { runCatching { audioManager?.removeOnModeChangedListener(it) } }
        }
        audioModeListener = null
        audioDeviceCallback?.let { runCatching { audioManager?.unregisterAudioDeviceCallback(it) } }
        audioDeviceCallback = null

        runCatching { unregisterReceiver(bluetoothReceiver) }
        runCatching { unregisterReceiver(externalBroadcastReceiver) }
        runCatching { unregisterReceiver(connectionReceiver) }
        showIslandReceiver?.let { runCatching { unregisterReceiver(it) } }
        showIslandReceiver = null
        runCatching { unregisterReceiver(BatteryChangedIntentReceiver) }
        runCatching { bleManager.stopScanning() }
        if (telephonyRegistered) {
            runCatching { telephonyManager.unregisterTelephonyCallback(phoneStateListener) }
            telephonyRegistered = false
        }
        gestureDetector?.release()
        gestureDetector = null

        val aacp = BluetoothConnectionManager.aacpSocket
        BluetoothConnectionManager.aacpSocket = null
        if (aacp != null) runCatching { aacp.close() }
        attManager.disconnected()
        aacpManager.disconnected()
        aacpManager.close()

        reconnectJob?.cancel()
        disconnectCheckJob?.cancel()
        serviceScope.cancel()
        try {
            bluetoothAdapterOrNull()?.let { adapter ->
                a2dpProxy?.let { adapter.closeProfileProxy(BluetoothProfile.A2DP, it) }
                headsetProxy?.let { adapter.closeProfileProxy(BluetoothProfile.HEADSET, it) }
            }
        } catch (_: Exception) {}
        HeadphoneLink.stop()
        HeadphoneLink.probe = null
        GlintOverlays.dismissAll()
        ServiceManager.setService(null)
        super.onDestroy()
    }

    var isHeadTrackingActive = false

    fun startHeadTracking() {
        isHeadTrackingActive = true
        val useAlternatePackets =
            sharedPreferences.getBoolean("use_alternate_head_tracking_packets", true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && aacpManager.getControlCommandStatus(
                AACPManager.Companion.ControlCommandIdentifiers.OWNS_CONNECTION
            )?.value?.getOrNull(0)?.toInt() != 1
        ) {
            takeOverAsync("call")
            Log.d(TAG, "Taking over for head tracking")
        }
        if (useAlternatePackets) {
            aacpManager.sendDataPacket(aacpManager.createAlternateStartHeadTrackingPacket())
        } else {
            aacpManager.sendStartHeadTracking()
        }
        HeadTracking.reset()
    }

    fun stopHeadTracking() {
        val useAlternatePackets =
            sharedPreferences.getBoolean("use_alternate_head_tracking_packets", true)
        if (useAlternatePackets) {
            aacpManager.sendDataPacket(aacpManager.createAlternateStopHeadTrackingPacket())
        } else {
            aacpManager.sendStopHeadTracking()
        }
        isHeadTrackingActive = false
        gestureDetector?.stopDetection()
    }

    @SuppressLint("MissingPermission")
    fun reconnectFromSavedMac() {
        if (!airPodsChosen()) {
            HeadphoneLink.refresh(this)
            return
        }
        if (!hasBluetoothConnectPermission()) {
            GlintStatus.set(LinkState.NoPermission)
            return
        }
        val bluetoothAdapter = bluetoothAdapterOrNull() ?: return
        if (!bluetoothAdapter.isEnabled) {
            GlintStatus.set(LinkState.BluetoothOff)
            return
        }
        val saved = macAddress.ifBlank { sharedPreferences.getString("mac_address", "") ?: "" }
        val target = try {
            bluetoothAdapter.bondedDevices.orEmpty().find { it.address == saved }
        } catch (_: SecurityException) {
            null
        }
        if (target != null) {
            device = target
            userRequestedDisconnect = false
            startReconnectLoop(target, likelyOnly = false, force = true)
        } else {
            retryConnectionNow()
        }
    }
}

private fun Int.dpToPx(): Int {
    val density = Resources.getSystem().displayMetrics.density
    return (this * density).toInt()
}

fun getNextMode(currentMode: Int, configByte: Int, offmodeEnabled: Boolean): Int {
    val enabledModes = buildList {
        if ((configByte and 0x01) != 0 && offmodeEnabled) add(1)
        if ((configByte and 0x04) != 0) add(3)
        if ((configByte and 0x08) != 0) add(4)
        if ((configByte and 0x02) != 0) add(2)
    }
    Log.d(TAG, "currentMode: $currentMode, config: ${configByte.toString(2)}")

    if (enabledModes.isEmpty()) return currentMode

    val currentIndex = enabledModes.indexOf(currentMode)
    val nextIndex = if (currentIndex == -1) 0 else (currentIndex + 1) % enabledModes.size

    return enabledModes[nextIndex]
}
