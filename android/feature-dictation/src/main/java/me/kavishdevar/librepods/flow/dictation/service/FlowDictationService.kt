package me.kavishdevar.librepods.flow.dictation.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.flow.dictation.R
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.controller.FlowEngineHub
import me.kavishdevar.librepods.flow.dictation.controller.FlowPhase
import me.kavishdevar.librepods.flow.dictation.overlay.FlowOverlayController

/**
 * Android 17 (API 37) WIU-compliant foreground microphone dictation service.
 *
 * Keeps recording alive when the keyboard closes, while reading a Claude Artifact, or when
 * switching between apps. Always started via [FlowTriggerActivity] (or an in-app UI tap) so
 * Android 17 grants legal While-In-Use (WIU) microphone capabilities without silent audio buffers.
 */
class FlowDictationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var hub: FlowEngineHub
    private var overlay: FlowOverlayController? = null
    private var hasEnteredActivePhase = false
    private var lastNotificationKey: String? = null

    override fun onCreate() {
        super.onCreate()
        hub = FlowEngineHub.get(this)
        ensureChannel()
        overlay = FlowOverlayController(
            context = this,
            controller = hub.controller,
            settingsStore = hub.settingsStore,
            dismissDock = hub.dismissDock,
            onSnoozeRequested = { hub.snoozeBubble() },
        )
        scope.launch {
            hub.controller.uiState
                .map { Triple(it.phase, it.targetAppName, it.activeMode) }
                .distinctUntilChanged()
                .collect { (phase, targetAppName, activeMode) ->
                    if (phase != FlowPhase.IDLE) {
                        hasEnteredActivePhase = true
                    }
                    if (hub.settingsStore.current.floatingPillEnabled) {
                        if (phase != FlowPhase.IDLE) {
                            overlay?.show()
                        } else {
                            overlay?.dismiss()
                        }
                    } else {
                        overlay?.dismiss()
                    }
                    if (phase == FlowPhase.STARTING || phase == FlowPhase.LISTENING) {
                        val notifKey = "${targetAppName.orEmpty()}|${activeMode.name}"
                        if (notifKey != lastNotificationKey) {
                            lastNotificationKey = notifKey
                            updateNotification(targetAppName, activeMode.shortLabel)
                        }
                    }
                    if (phase == FlowPhase.IDLE && hasEnteredActivePhase) {
                        hasEnteredActivePhase = false
                        lastNotificationKey = null
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                hub.controller.stopAndFinalize()
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                hub.controller.cancelRecording {
                    // Not if another dictation was started while this one was being put away.
                    if (!hub.controller.uiState.value.isActiveRecording) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> {
                if (hub.controller.uiState.value.isActiveRecording) {
                    hub.controller.stopAndFinalize()
                    return START_NOT_STICKY
                }
                startDictationForeground()
            }
            ACTION_START, null -> {
                startDictationForeground()
            }
        }
        return START_NOT_STICKY
    }

    private fun startDictationForeground() {
        if (!hasMicPermission(this)) {
            askForMicPermission(this)
            stopSelf()
            return
        }

        val notif = buildNotification(
            targetApp = FlowHostBridge.targetAppName.value,
            modeLabel = hub.settingsStore.current.executionMode.shortLabel,
        )
        try {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground(microphone) rejected by OS (WIU check): ${t.message}")
            stopSelf()
            return
        }

        val started = hub.controller.startRecording()
        if (!started) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.flow_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.flow_channel_description)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(targetApp: String?, modeLabel: String): Notification {
        val openIntent = FlowHostBridge.openFlowTabIntent?.invoke(this)
        val contentPi = openIntent?.let {
            PendingIntent.getActivity(
                this, 100, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val stopPi = PendingIntent.getService(
            this, 101,
            Intent(this, FlowDictationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelPi = PendingIntent.getService(
            this, 102,
            Intent(this, FlowDictationService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val subtitle = buildString {
            append(modeLabel)
            if (!targetApp.isNullOrBlank()) append(" · ").append(targetApp)
            append(" · Audio saved live")
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_flow_qs)
            .setContentTitle("Flow is listening")
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply { if (contentPi != null) setContentIntent(contentPi) }
            .addAction(0, "Finish & Paste", stopPi)
            .addAction(0, "Cancel", cancelPi)
            .build()
    }

    private fun updateNotification(targetApp: String?, modeLabel: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(targetApp, modeLabel)) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        overlay?.dismiss()
        overlay = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FlowDictationService"
        const val CHANNEL_ID = "pro_flow_dictation_v1"
        const val NOTIFICATION_ID = 41_902
        const val ACTION_START = "me.kavishdevar.librepods.flow.START"
        const val ACTION_STOP = "me.kavishdevar.librepods.flow.STOP"
        const val ACTION_CANCEL = "me.kavishdevar.librepods.flow.CANCEL"
        const val ACTION_TOGGLE = "me.kavishdevar.librepods.flow.TOGGLE"

        fun isRecording(context: Context): Boolean =
            FlowEngineHub.get(context).controller.uiState.value.isActiveRecording

        fun startFromForeground(context: Context) {
            start(context, ACTION_START)
        }

        /**
         * Starts the recording service. Android closes the whole app if a service started this way
         * never shows its "microphone in use" notification, and it cannot show one without the
         * microphone permission, so check that first.
         */
        internal fun start(context: Context, action: String) {
            if (!hasMicPermission(context)) {
                askForMicPermission(context)
                return
            }
            ContextCompat.startForegroundService(context, Intent(context, FlowDictationService::class.java).setAction(action))
        }

        private fun hasMicPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

        private fun askForMicPermission(context: Context) {
            Log.w(TAG, "RECORD_AUDIO not granted — opening Flow tab for permission prompt")
            FlowHostBridge.openFlowTabIntent?.invoke(context)?.let { openIntent ->
                openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(openIntent) }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FlowDictationService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, FlowDictationService::class.java).setAction(ACTION_CANCEL)
            context.startService(intent)
        }
    }
}

/**
 * 1-frame translucent WIU Trampoline Activity for Android 17 (API 37).
 *
 * Routed to by Samsung One Hand Operation+, Side Button double-press, Good Lock RegiStar,
 * Quick Settings Tile, AirPods stem hold, and floating overlays. Starts [FlowDictationService]
 * from a foreground Activity frame so Android 17 grants full While-In-Use microphone capability,
 * then calls [finish] immediately with zero animation so the user stays right inside Claude or any app.
 */
class FlowTriggerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Support launcher / One Hand Operation+ shortcut creation requests cleanly.
        if (intent?.action == Intent.ACTION_CREATE_SHORTCUT) {
            val launchIntent = Intent(ACTION_TOGGLE_FLOW).setClass(this, FlowTriggerActivity::class.java)
            @Suppress("DEPRECATION")
            val result = Intent().apply {
                putExtra(Intent.EXTRA_SHORTCUT_INTENT, launchIntent)
                putExtra(Intent.EXTRA_SHORTCUT_NAME, getString(R.string.flow_shortcut_label))
                putExtra(
                    Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
                    Intent.ShortcutIconResource.fromContext(this@FlowTriggerActivity, R.drawable.ic_flow_qs),
                )
            }
            setResult(RESULT_OK, result)
            finishWithoutAnimation()
            return
        }

        FlowHostBridge.markTriggerTransition()
        val serviceAction = when (intent?.getStringExtra(EXTRA_COMMAND)) {
            FlowDictationService.ACTION_START -> FlowDictationService.ACTION_START
            FlowDictationService.ACTION_STOP -> FlowDictationService.ACTION_STOP
            FlowDictationService.ACTION_CANCEL -> FlowDictationService.ACTION_CANCEL
            else -> FlowDictationService.ACTION_TOGGLE
        }

        val serviceIntent = Intent(this, FlowDictationService::class.java).setAction(serviceAction)
        if (serviceAction == FlowDictationService.ACTION_STOP || serviceAction == FlowDictationService.ACTION_CANCEL) {
            runCatching { startService(serviceIntent) }
        } else {
            val alreadyRecording = FlowDictationService.isRecording(this)
            if (alreadyRecording && serviceAction == FlowDictationService.ACTION_TOGGLE) {
                runCatching { startService(Intent(this, FlowDictationService::class.java).setAction(FlowDictationService.ACTION_STOP)) }
            } else {
                FlowDictationService.start(this, serviceAction)
            }
        }
        finishWithoutAnimation()
    }

    private fun finishWithoutAnimation() {
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val ACTION_TOGGLE_FLOW = "io.github.jbyjre.glint.action.TOGGLE_FLOW"
        const val EXTRA_COMMAND = "flow_command"

        fun launchToggle(context: Context) {
            val intent = Intent(context, FlowTriggerActivity::class.java).apply {
                action = ACTION_TOGGLE_FLOW
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            runCatching { context.startActivity(intent) }
        }

        fun launchStart(context: Context) {
            val intent = Intent(context, FlowTriggerActivity::class.java).apply {
                action = ACTION_TOGGLE_FLOW
                putExtra(EXTRA_COMMAND, FlowDictationService.ACTION_START)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            runCatching { context.startActivity(intent) }
        }
    }
}

/**
 * Built-in Quick Settings tile for Samsung One UI 9 Quick Panel.
 * Routes start requests through [FlowTriggerActivity] via PendingIntent to guarantee Android 17 WIU access.
 */
class FlowQSTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val hub = FlowEngineHub.get(this)
        if (hub.controller.uiState.value.isActiveRecording) {
            FlowDictationService.stop(this)
            refreshTile(active = false)
            return
        }
        val intent = Intent(this, FlowTriggerActivity::class.java).apply {
            action = FlowTriggerActivity.ACTION_TOGGLE_FLOW
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        val pi = PendingIntent.getActivity(
            this,
            41_903,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(pi)
        } else {
            startLegacyTileActivity(intent)
        }
        refreshTile(active = true)
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startLegacyTileActivity(intent: Intent) {
        startActivityAndCollapse(intent)
    }

    private fun refreshTile(active: Boolean = FlowEngineHub.get(this).controller.uiState.value.isActiveRecording) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.flow_qs_tile_label)
        tile.subtitle = if (active) "Listening" else "Voice to text"
        tile.updateTile()
    }
}
