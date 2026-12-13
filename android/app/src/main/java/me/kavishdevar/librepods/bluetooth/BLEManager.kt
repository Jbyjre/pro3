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

package me.kavishdevar.librepods.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import me.kavishdevar.librepods.utils.BluetoothCryptography
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.collections.iterator
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Manager for Bluetooth Low Energy scanning operations specifically for AirPods
 */
@OptIn(ExperimentalEncodingApi::class)
class BLEManager(private val context: Context) {

    data class AirPodsStatus(
        val address: String,
        val lastSeen: Long = System.currentTimeMillis(),
        val paired: Boolean = false,
        val model: String = "Unknown",
        val leftBattery: Int? = null,
        val rightBattery: Int? = null,
        val caseBattery: Int? = null,
        val isLeftInEar: Boolean = false,
        val isRightInEar: Boolean = false,
        val isLeftCharging: Boolean = false,
        val isRightCharging: Boolean = false,
        val isCaseCharging: Boolean = false,
        val lidOpen: Boolean = false,
        val color: String = "Unknown",
        val connectionState: String = "Unknown"
    ) {
        /** Compares all semantic state fields, ignoring [lastSeen] so repeated identical adverts don't trigger IPC storms. */
        fun sameStateAs(other: AirPodsStatus): Boolean =
            address == other.address &&
                paired == other.paired &&
                model == other.model &&
                leftBattery == other.leftBattery &&
                rightBattery == other.rightBattery &&
                caseBattery == other.caseBattery &&
                isLeftInEar == other.isLeftInEar &&
                isRightInEar == other.isRightInEar &&
                isLeftCharging == other.isLeftCharging &&
                isRightCharging == other.isRightCharging &&
                isCaseCharging == other.isCaseCharging &&
                lidOpen == other.lidOpen &&
                color == other.color &&
                connectionState == other.connectionState
    }

    fun getMostRecentStatus(): AirPodsStatus? {
        return deviceStatusMap.values.maxByOrNull { it.lastSeen }
    }

    interface AirPodsStatusListener {
        fun onDeviceStatusChanged(device: AirPodsStatus, previousStatus: AirPodsStatus?)
        fun onBroadcastFromNewAddress(device: AirPodsStatus)
        fun onLidStateChanged(lidOpen: Boolean)
        fun onEarStateChanged(device: AirPodsStatus, leftInEar: Boolean, rightInEar: Boolean)
        fun onBatteryChanged(device: AirPodsStatus)
        fun onDeviceDisappeared()
    }

    private var mBluetoothLeScanner: BluetoothLeScanner? = null
    private var mScanCallback: ScanCallback? = null
    private var airPodsStatusListener: AirPodsStatusListener? = null
    private val deviceStatusMap = mutableMapOf<String, AirPodsStatus>()
    private val verifiedAddresses = mutableSetOf<String>()
    private val sharedPreferences: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var currentGlobalLidState: Boolean? = null
    private var lastBroadcastTime: Long = 0

    // Cached decoded keys to avoid Base64 decoding on every BLE advert packet.
    private var cachedEncKeyB64: String? = null
    private var cachedEncKeyBytes: ByteArray? = null
    private var cachedIrkB64: String? = null
    private var cachedIrkBytes: ByteArray? = null

    private val lastValidCaseBatteryMap = mutableMapOf<String, Int>()
    private val modelNames = mapOf(
        0x0E20 to "AirPods Pro",
        0x1420 to "AirPods Pro 2",
        0x2420 to "AirPods Pro 2 (USB-C)",
        0x2620 to "AirPods Pro 3",
        0x2720 to "AirPods Pro 3",
        0x0220 to "AirPods 1",
        0x0F20 to "AirPods 2",
        0x1320 to "AirPods 3",
        0x1920 to "AirPods 4",
        0x1B20 to "AirPods 4 (ANC)",
        0x0A20 to "AirPods Max",
        0x1F20 to "AirPods Max (USB-C)"
    )

    val colorNames = mapOf(
        0x00 to "White", 0x01 to "Black", 0x02 to "Red", 0x03 to "Blue",
        0x04 to "Pink", 0x05 to "Gray", 0x06 to "Silver", 0x07 to "Gold",
        0x08 to "Rose Gold", 0x09 to "Space Gray", 0x0A to "Dark Blue",
        0x0B to "Light Blue", 0x0C to "Yellow"
    )

    val connStates = mapOf(
        0x00 to "Disconnected", 0x04 to "Idle", 0x05 to "Music",
        0x06 to "Call", 0x07 to "Ringing", 0x09 to "Hanging Up", 0xFF to "Unknown"
    )

    private val cleanupHandler = Handler(Looper.getMainLooper())
    private var cleanupQueued = false
    private val cleanupRunnable = object : Runnable {
        override fun run() {
            cleanupQueued = false
            cleanupStaleDevices()
            checkLidStateTimeout()
            // Do not wake the phone every ten seconds when no beacon is being tracked.
            ensureCleanup()
        }
    }

    private fun ensureCleanup() {
        if (mScanCallback == null || cleanupQueued || !airPodsActive ||
            (deviceStatusMap.isEmpty() && currentGlobalLidState != true)) return
        cleanupQueued = true
        cleanupHandler.postDelayed(cleanupRunnable, CLEANUP_INTERVAL_MS)
    }

    /** Beacons from non-AirPods headphones (model codes AirPods don't use), before any AirPods checks. */
    @Volatile var headphoneBeaconListener: ((HeadphoneBeacon.Reading) -> Unit)? = null

    fun setAirPodsStatusListener(listener: AirPodsStatusListener) {
        airPodsStatusListener = listener
    }

    // ---- How hard to listen (battery) ----
    // Respond quickly just after the screen lights up; once the user is settled, keep finding
    // case/battery beacons at balanced power. The screen-off scan remains low power.
    // Android recommends low latency only for foreground interaction, not all-day scanning.
    @Volatile private var screenOn = true
    @Volatile private var controlLinkConnected = false
    @Volatile private var airPodsActive = true
    @Volatile private var beatsLowPower = false
    @Volatile private var currentMode = -1
    private var boostUntilMs = 0L
    private var screenOffAtMs = 0L
    private val starts = ArrayDeque<Long>()
    private var screenReceiver: android.content.BroadcastReceiver? = null
    private val applyMode = Runnable {
        if (mScanCallback == null && !retryScanPending) return@Runnable // stopped meanwhile
        retryScanPending = false
        val desired = desiredMode()
        if (mScanCallback == null || desired != currentMode) beginScan()
        else planScanMode()
    }
    @Volatile private var retryScanPending = false

    private fun desiredMode(): Int =
        modeFor(
            screenOn = screenOn,
            quickResponse = screenOn && SystemClock.elapsedRealtime() < boostUntilMs,
            controlLinkConnected = controlLinkConnected || beatsLowPower,
        )

    /** Lower BLE scan duty cycle while L2CAP already delivers 1% battery, ear, and case updates. */
    fun setControlChannelConnected(connected: Boolean) {
        if (controlLinkConnected == connected) return
        controlLinkConnected = connected
        planScanMode()
    }

    /**
     * When Beats Solo 4 (or other non-AirPods headphones) are manually chosen, skip AirPods
     * RPA/AES decryption and AirPods state tracking; when Beats also reports native Android
     * battery, stay in low-power scan mode instead of 12 s high-duty screen-unlock boosts.
     */
    fun setDevicePowerMode(airPodsChosen: Boolean, beatsBatteryReady: Boolean = false) {
        val changed = airPodsActive != airPodsChosen || beatsLowPower != beatsBatteryReady
        airPodsActive = airPodsChosen
        beatsLowPower = !airPodsChosen && beatsBatteryReady
        if (!airPodsActive) {
            deviceStatusMap.clear()
            currentGlobalLidState = null
            cleanupHandler.removeCallbacks(cleanupRunnable)
            cleanupQueued = false
        }
        if (changed) planScanMode()
    }

    /** Plan one scan-mode transition; respect both screen-off settling and Android's start limit. */
    private fun planScanMode() {
        cleanupHandler.removeCallbacks(applyMode)
        if (mScanCallback == null) return
        val now = SystemClock.elapsedRealtime()
        val boosted = screenOn && !controlLinkConnected && !beatsLowPower && now < boostUntilMs
        val desired = desiredMode()
        val wait = when {
            desired != currentMode -> maxOf(
                if (screenOn) 0L else (screenOffAtMs + SCREEN_OFF_SETTLE_MS - now).coerceAtLeast(0L),
                synchronized(starts) { waitBeforeStart(starts.toList(), System.currentTimeMillis()) },
            )
            boosted -> boostUntilMs - now + 20L
            else -> return
        }
        cleanupHandler.postDelayed(applyMode, wait.coerceAtLeast(1L))
    }

    private fun followScreen() {
        if (screenReceiver != null) return
        screenOn = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        boostUntilMs = if (screenOn) SystemClock.elapsedRealtime() + SCREEN_BOOST_MS else 0L
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val now = SystemClock.elapsedRealtime()
                screenOn = i.action != android.content.Intent.ACTION_SCREEN_OFF
                if (screenOn) boostUntilMs = now + SCREEN_BOOST_MS
                else screenOffAtMs = now
                planScanMode()
            }
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                context.applicationContext, r,
                android.content.IntentFilter().apply {
                    addAction(android.content.Intent.ACTION_SCREEN_ON)
                    addAction(android.content.Intent.ACTION_SCREEN_OFF)
                },
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            screenReceiver = r
        }
    }

    fun startScanning() {
        followScreen()
        // Repeated startup calls must not tear down a healthy scan (or use the BLE restart quota).
        if (mScanCallback == null) beginScan() else planScanMode()
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun beginScan() {
        try {
            Log.d(TAG, "Starting BLE scanner")

            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val btAdapter = btManager.adapter

            if (btAdapter == null) {
                Log.d(TAG, "No Bluetooth adapter available")
                return
            }

            if (mBluetoothLeScanner != null && mScanCallback != null) {
                mBluetoothLeScanner?.stopScan(mScanCallback)
                mScanCallback = null
            }

            if (!btAdapter.isEnabled) {
                Log.d(TAG, "Bluetooth is disabled")
                return
            }

            mBluetoothLeScanner = btAdapter.bluetoothLeScanner

            val mode = desiredMode()
            val scanSettings = ScanSettings.Builder()
                .setScanMode(mode)
                .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
                .setReportDelay(0L)
                .build()

            val manufacturerData = ByteArray(27)
            val manufacturerDataMask = ByteArray(27)

            manufacturerData[0] = 7
            manufacturerData[1] = 25

            manufacturerDataMask[0] = -1
            manufacturerDataMask[1] = -1

            val scanFilter = ScanFilter.Builder()
                .setManufacturerData(76, manufacturerData, manufacturerDataMask)
                .build()

            mScanCallback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    processScanResult(result)
                }

                override fun onBatchScanResults(results: List<ScanResult>) {
                    // Only dedupe within this batch. Remembering an address across callbacks
                    // stopped subsequent battery/case updates from ever reaching the UI.
                    val seen = HashSet<String>()
                    for (result in results) {
                        if (acceptAddress(result.device.address, seen)) processScanResult(result)
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    Log.e(TAG, "BLE scan failed with error code: $errorCode")
                    // Clear the failed callback so startScanning() and backoff retry can recover
                    // instead of thinking a dead scan is still running.
                    if (mScanCallback === this) {
                        mScanCallback = null
                        currentMode = -1
                    }
                    val quotaWait = synchronized(starts) { waitBeforeStart(starts.toList(), System.currentTimeMillis()) }
                    val retryMs = maxOf(quotaWait, SCAN_FAIL_RETRY_MS)
                    retryScanPending = true
                    cleanupHandler.removeCallbacks(applyMode)
                    cleanupHandler.postDelayed(applyMode, retryMs)
                }
            }

            mBluetoothLeScanner?.startScan(listOf(scanFilter), scanSettings, mScanCallback)
            currentMode = mode
            synchronized(starts) {
                starts.addLast(System.currentTimeMillis())
                while (starts.size > SCAN_STARTS_ALLOWED) starts.removeFirst()
            }
            Log.d(TAG, "BLE scanner started (mode $mode)")

            // An idle scanner has nothing to expire: no ten-second background timer.
            ensureCleanup()
            planScanMode()
        } catch (t: Throwable) {
            Log.e(TAG, "Error starting BLE scanner", t)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScanning() {
        try {
            if (mBluetoothLeScanner != null && mScanCallback != null) {
                Log.d(TAG, "Stopping BLE scanner")
                mBluetoothLeScanner?.stopScan(mScanCallback)
                mScanCallback = null
            }

            cleanupHandler.removeCallbacks(cleanupRunnable)
            cleanupQueued = false
            cleanupHandler.removeCallbacks(applyMode)
            retryScanPending = false
            currentMode = -1
            screenReceiver?.let { r -> runCatching { context.applicationContext.unregisterReceiver(r) } }
            screenReceiver = null
        } catch (t: Throwable) {
            Log.e(TAG, "Error stopping BLE scanner", t)
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun getEncryptionKeyFromPreferences(): ByteArray? {
        val keyBase64 = sharedPreferences.getString(AACPManager.Companion.ProximityKeyType.ENC_KEY.name, null)
            ?: return null
        if (keyBase64 == cachedEncKeyB64 && cachedEncKeyBytes != null) return cachedEncKeyBytes
        return try {
            val decoded = Base64.decode(keyBase64)
            cachedEncKeyB64 = keyBase64
            cachedEncKeyBytes = decoded
            decoded
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode encryption key", e)
            null
        }
    }

    @SuppressLint("GetInstance")
    private fun decryptLastBytes(data: ByteArray, key: ByteArray): ByteArray? {
        return try {
            if (data.size < 16) {
                return null
            }

            val block = data.copyOfRange(data.size - 16, data.size)
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            val secretKey = SecretKeySpec(key, "AES")
            cipher.init(Cipher.DECRYPT_MODE, secretKey)
            cipher.doFinal(block)
        } catch (e: Exception) {
            Log.e(TAG, "Error decrypting data", e)
            null
        }
    }

    private fun formatBattery(byteVal: Int): Pair<Boolean, Int> {
        val charging = (byteVal and 0x80) != 0
        val level = byteVal and 0x7F
        return Pair(charging, level)
    }

    private fun processScanResult(result: ScanResult) {
        try {
            val scanRecord = result.scanRecord ?: return
            val address = result.device.address

            val manufacturerData = scanRecord.getManufacturerSpecificData(76) ?: return
            if (manufacturerData.size <= 20) return

            // Glint: other headphones that send Apple's beacon (Beats Solo 4). They have no key
            // to verify, so they go to their own gate (HeadphoneLink), never into the AirPods state.
            headphoneBeaconListener?.let { listener ->
                HeadphoneBeacon.decode(address, manufacturerData, result.rssi, System.currentTimeMillis())
                    ?.takeIf { it.model !in modelNames }
                    ?.let(listener)
            }

            // When Beats Solo 4 or another non-AirPods headphone is chosen, skip AirPods RPA/AES work.
            if (!airPodsActive) return

            if (!verifiedAddresses.contains(address)) {
                val irk = getIrkFromPreferences()
                val verified = irk != null && BluetoothCryptography.verifyRPA(address, irk)
                if (verified) {
                    verifiedAddresses.add(address)
                    Log.d(TAG, "RPA verified and added to trusted list: $address")
                } else {
                    val paired = manufacturerData[2].toInt() == 1
                    val modelId = ((manufacturerData[3].toInt() and 0xFF) shl 8) or (manufacturerData[4].toInt() and 0xFF)
                    if (!acceptUnverifiedAirPods(paired = paired, modelKnown = modelId in modelNames, rssi = result.rssi)) {
                        return
                    }
                }
            }

            lastBroadcastTime = System.currentTimeMillis()

            val encryptionKey = getEncryptionKeyFromPreferences()
            val decryptedData = if (encryptionKey != null) decryptLastBytes(manufacturerData, encryptionKey) else null
            val parsedStatus = if (decryptedData != null && decryptedData.size == 16) {
                parseProximityMessageWithDecryption(address, manufacturerData, decryptedData)
            } else {
                parseProximityMessage(address, manufacturerData)
            }

            val previousStatus = deviceStatusMap[address]
            deviceStatusMap[address] = parsedStatus
            ensureCleanup()

            airPodsStatusListener?.let { listener ->
                if (previousStatus == null) {
                    listener.onBroadcastFromNewAddress(parsedStatus)
                    Log.d(TAG, "New AirPods device detected: $address")

                    if (currentGlobalLidState == null || currentGlobalLidState != parsedStatus.lidOpen) {
                        currentGlobalLidState = parsedStatus.lidOpen
                        listener.onLidStateChanged(parsedStatus.lidOpen)
                        Log.d(TAG, "Lid state ${if (parsedStatus.lidOpen) "opened" else "closed"} (detected from new device)")
                    }
                } else {
                    if (!parsedStatus.sameStateAs(previousStatus)) {
                        listener.onDeviceStatusChanged(parsedStatus, previousStatus)
                    }

                    if (parsedStatus.lidOpen != previousStatus.lidOpen) {
                        val previousGlobalState = currentGlobalLidState
                        currentGlobalLidState = parsedStatus.lidOpen

                        if (previousGlobalState != parsedStatus.lidOpen) {
                            listener.onLidStateChanged(parsedStatus.lidOpen)
                            Log.d(TAG, "Lid state changed from $previousGlobalState to ${parsedStatus.lidOpen}")
                        }
                    }

                    if (parsedStatus.isLeftInEar != previousStatus.isLeftInEar ||
                        parsedStatus.isRightInEar != previousStatus.isRightInEar) {
                        listener.onEarStateChanged(
                            parsedStatus,
                            parsedStatus.isLeftInEar,
                            parsedStatus.isRightInEar
                        )
                        Log.d(TAG, "Ear state changed - Left: ${parsedStatus.isLeftInEar}, Right: ${parsedStatus.isRightInEar}")
                    }

                    if (parsedStatus.leftBattery != previousStatus.leftBattery ||
                        parsedStatus.rightBattery != previousStatus.rightBattery ||
                        parsedStatus.caseBattery != previousStatus.caseBattery) {
                        listener.onBatteryChanged(parsedStatus)
                        Log.d(TAG, "Battery changed - Left: ${parsedStatus.leftBattery}, Right: ${parsedStatus.rightBattery}, Case: ${parsedStatus.caseBattery}")
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Error processing scan result", t)
        }
    }

    private fun parseProximityMessageWithDecryption(address: String, data: ByteArray, decrypted: ByteArray): AirPodsStatus {
        val paired = data[2].toInt() == 1
        val modelId = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val model = modelNames[modelId] ?: "Unknown ($modelId)"

        val status = data[5].toInt() and 0xFF
//        val flagsCase = data[7].toInt() and 0xFF
        val lid = data[8].toInt() and 0xFF
        val color = colorNames[data[9].toInt()] ?: "Unknown"
        val conn = connStates[data[10].toInt()] ?: "Unknown (${data[10].toInt()})"

        val primaryLeft = ((status shr 5) and 0x01) == 1
        val thisInCase = ((status shr 6) and 0x01) == 1
        val xorFactor = primaryLeft xor thisInCase

        val isLeftInEar = if (xorFactor) (status and 0x08) != 0 else (status and 0x02) != 0
        val isRightInEar = if (xorFactor) (status and 0x02) != 0 else (status and 0x08) != 0

        val isFlipped = !primaryLeft

        val leftByteIndex = if (isFlipped) 2 else 1
        val rightByteIndex = if (isFlipped) 1 else 2

        val (isLeftCharging, leftBattery) = formatBattery(decrypted[leftByteIndex].toInt() and 0xFF)
        val (isRightCharging, rightBattery) = formatBattery(decrypted[rightByteIndex].toInt() and 0xFF)

        val rawCaseBatteryByte = decrypted[3].toInt() and 0xFF
        val (isCaseCharging, rawCaseBattery) = formatBattery(rawCaseBatteryByte)

        val caseBattery = if (rawCaseBatteryByte == 0xFF || (isCaseCharging && rawCaseBattery == 127)) {
            lastValidCaseBatteryMap[address]
        } else {
            lastValidCaseBatteryMap[address] = rawCaseBattery
            rawCaseBattery
        }

        val lidOpen = ((lid shr 3) and 0x01) == 0

        return AirPodsStatus(
            address = address,
            lastSeen = System.currentTimeMillis(),
            paired = paired,
            model = model,
            leftBattery = leftBattery,
            rightBattery = rightBattery,
            caseBattery = caseBattery,
            isLeftInEar = isLeftInEar,
            isRightInEar = isRightInEar,
            isLeftCharging = isLeftCharging,
            isRightCharging = isRightCharging,
            isCaseCharging = isCaseCharging,
            lidOpen = lidOpen,
            color = color,
            connectionState = conn
        )
    }

    private fun cleanupStaleDevices() {
        val now = System.currentTimeMillis()
        val staleCutoff = now - STALE_DEVICE_TIMEOUT_MS
        val hadDevices = deviceStatusMap.isNotEmpty()

        val staleDevices = deviceStatusMap.filter { it.value.lastSeen < staleCutoff }

        for (device in staleDevices) {
            deviceStatusMap.remove(device.key)
            Log.d(TAG, "Removed stale device from tracking: ${device.key}")
        }

        if (hadDevices && deviceStatusMap.isEmpty()) {
            airPodsStatusListener?.onDeviceDisappeared()
        }
    }

    private fun checkLidStateTimeout() {
        // In LOW_POWER mode while L2CAP is connected, Samsung batches adverts well past 2.5s;
        // forcing lid-closed on advert gaps would falsely re-arm CardGate while wearing a bud.
        if (controlLinkConnected) return
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastBroadcastTime > LID_CLOSE_TIMEOUT_MS && currentGlobalLidState == true) {
            Log.d(TAG, "No broadcasts for ${LID_CLOSE_TIMEOUT_MS}ms, forcing lid state to closed")
            currentGlobalLidState = false
            airPodsStatusListener?.onLidStateChanged(false)
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun getIrkFromPreferences(): ByteArray? {
        val irkBase64 = sharedPreferences.getString(AACPManager.Companion.ProximityKeyType.IRK.name, null)
            ?: return null
        if (irkBase64 == cachedIrkB64 && cachedIrkBytes != null) return cachedIrkBytes
        return try {
            val decoded = Base64.decode(irkBase64)
            cachedIrkB64 = irkBase64
            cachedIrkBytes = decoded
            decoded
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode IRK", e)
            null
        }
    }

    private fun parseProximityMessage(address: String, data: ByteArray): AirPodsStatus {
        val paired = data[2].toInt() == 1
        val modelId = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val model = modelNames[modelId] ?: "Unknown ($modelId)"

        val status = data[5].toInt() and 0xFF
        val podsBattery = data[6].toInt() and 0xFF
        val flagsCase = data[7].toInt() and 0xFF
        val lid = data[8].toInt() and 0xFF
        val color = colorNames[data[9].toInt()] ?: "Unknown"
        val conn = connStates[data[10].toInt()] ?: "Unknown (${data[10].toInt()})"

        val primaryLeft = ((status shr 5) and 0x01) == 1
        val thisInCase = ((status shr 6) and 0x01) == 1
        val xorFactor = primaryLeft xor thisInCase

        val isLeftInEar = if (xorFactor) (status and 0x08) != 0 else (status and 0x02) != 0
        val isRightInEar = if (xorFactor) (status and 0x02) != 0 else (status and 0x08) != 0

        val isFlipped = !primaryLeft

        val leftBatteryNibble = if (isFlipped) (podsBattery shr 4) and 0x0F else podsBattery and 0x0F
        val rightBatteryNibble = if (isFlipped) podsBattery and 0x0F else (podsBattery shr 4) and 0x0F

        val caseBattery = flagsCase and 0x0F
        val flags = (flagsCase shr 4) and 0x0F

        val isLeftCharging = if (isFlipped) (flags and 0x02) != 0 else (flags and 0x01) != 0
        val isRightCharging = if (isFlipped) (flags and 0x01) != 0 else (flags and 0x02) != 0
        val isCaseCharging = (flags and 0x04) != 0

        val lidOpen = ((lid shr 3) and 0x01) == 0

        fun decodeBattery(n: Int): Int? = when (n) {
            in 0x0..0x9 -> n * 10
            in 0xA..0xE -> 100
            0xF -> null
            else -> null
        }

        return AirPodsStatus(
            address = address,
            lastSeen = System.currentTimeMillis(),
            paired = paired,
            model = model,
            leftBattery = decodeBattery(leftBatteryNibble),
            rightBattery = decodeBattery(rightBatteryNibble),
            caseBattery = decodeBattery(caseBattery),
            isLeftInEar = isLeftInEar,
            isRightInEar = isRightInEar,
            isLeftCharging = isLeftCharging,
            isRightCharging = isRightCharging,
            isCaseCharging = isCaseCharging,
            lidOpen = lidOpen,
            color = color,
            connectionState = conn
        )
    }

    companion object {
        /** Short fast-response window, then balanced power while awake; lowest power asleep or while L2CAP is connected. */
        fun modeFor(screenOn: Boolean, quickResponse: Boolean = false, controlLinkConnected: Boolean = false): Int = when {
            !screenOn || controlLinkConnected -> ScanSettings.SCAN_MODE_LOW_POWER
            quickResponse -> ScanSettings.SCAN_MODE_LOW_LATENCY
            else -> ScanSettings.SCAN_MODE_BALANCED
        }

        /** Single result callbacks are never deduped across time; a batch only processes each address once. */
        internal fun acceptAddress(address: String, seenInBatch: MutableSet<String>? = null): Boolean =
            seenInBatch?.add(address) ?: true

        /**
         * When the phone has not yet received the AirPods' IRK over L2CAP (or the case rotates an
         * address before the key refreshes), accept a paired AirPods proximity packet only when it
         * is right next to the phone ([NEARBY_UNVERIFIED_RSSI], e.g. opened in the user's hand).
         */
        internal fun acceptUnverifiedAirPods(paired: Boolean, modelKnown: Boolean, rssi: Int): Boolean =
            paired && modelKnown && rssi >= NEARBY_UNVERIFIED_RSSI

        /**
         * Android refuses an app's 6th scan start within 30 seconds (it quietly stops scanning).
         * How long to wait before the next start so that never happens, given the last starts.
         */
        fun waitBeforeStart(recent: List<Long>, now: Long): Long {
            if (recent.size < SCAN_STARTS_ALLOWED) return 0L
            val oldest = recent[recent.size - SCAN_STARTS_ALLOWED]
            return (oldest + SCAN_START_WINDOW_MS + 500L - now).coerceAtLeast(0L)
        }

        /** We allow ourselves 4 of Android's 5 starts per 30 s, leaving room for Bluetooth turning back on. */
        const val SCAN_STARTS_ALLOWED = 4
        const val SCAN_START_WINDOW_MS = 30_000L
        const val SCAN_FAIL_RETRY_MS = 8_000L
        const val SCREEN_OFF_SETTLE_MS = 10_000L
        const val SCREEN_BOOST_MS = 12_000L
        const val NEARBY_UNVERIFIED_RSSI = -58
        private const val TAG = "AirPodsBLE"
        private const val CLEANUP_INTERVAL_MS = 10000L
        private const val STALE_DEVICE_TIMEOUT_MS = 15000L
        private const val LID_CLOSE_TIMEOUT_MS = 2500L
    }
}
