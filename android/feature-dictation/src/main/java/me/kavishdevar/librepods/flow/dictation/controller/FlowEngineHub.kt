package me.kavishdevar.librepods.flow.dictation.controller

import android.content.Context
import android.media.AudioManager
import android.os.VibrationEffect
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.flow.asr.arbiter.AndroidDevicePressureProbe
import me.kavishdevar.librepods.flow.asr.controller.VolumeShortcutDetector
import me.kavishdevar.librepods.flow.asr.engine.ApiKeyHealthChecker
import me.kavishdevar.librepods.flow.asr.engine.KeyHealthResult
import me.kavishdevar.librepods.flow.asr.local.LocalAsrProcessClient
import me.kavishdevar.librepods.flow.asr.local.LocalModelManager
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.VolumeShortcutMode
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.asr.storage.SqliteFlowSessionStore
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.vault.FlowQuotaTracker
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.overlay.FlowDismissDockController
import me.kavishdevar.librepods.flow.dictation.overlay.FlowOverlayController
import me.kavishdevar.librepods.flow.dictation.overlay.FlowQuickLaunchController
import me.kavishdevar.librepods.flow.dictation.service.FlowDictationService
import me.kavishdevar.librepods.flow.dictation.service.FlowTriggerActivity

/**
 * Singleton hub owning Flow's durable stores, encrypted multi-key vault, local model manager,
 * volume-key shortcut detector, API health results, and runtime controller.
 */
class FlowEngineHub private constructor(private val appContext: Context) {
    val settingsStore = FlowSettingsStore(appContext)
    val sessionStore = SqliteFlowSessionStore(appContext)
    val keyVault = FlowKeyVault(appContext)
    val quotaTracker = FlowQuotaTracker(appContext)
    val dismissDock = FlowDismissDockController(appContext)
    val modelManager = LocalModelManager(appContext)
    val localAsrClient = LocalAsrProcessClient(appContext)
    val controller = FlowDictationController(
        context = appContext,
        settingsStore = settingsStore,
        sessionStore = sessionStore,
        keyVault = keyVault,
        modelManager = modelManager,
        localAsrClient = localAsrClient,
        pressureProbe = AndroidDevicePressureProbe(appContext),
        quotaTracker = quotaTracker,
    )

    private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _snoozeUntilMs = MutableStateFlow(0L)
    val snoozeUntilMs: StateFlow<Long> = _snoozeUntilMs.asStateFlow()
    private var snoozeExpireJob: Job? = null
    private val _dismissedUntilByPkg = MutableStateFlow<Map<String, Long>>(emptyMap())
    private var previewOverlay: FlowOverlayController? = null
    private val _isLivePreviewShowing = MutableStateFlow(false)
    val isLivePreviewShowing: StateFlow<Boolean> = _isLivePreviewShowing.asStateFlow()

    private val quickLaunchController = FlowQuickLaunchController(
        context = appContext,
        settingsStore = settingsStore,
        dismissDock = dismissDock,
        onDismissNow = { pkg -> dismissBubbleForCurrentFocus(pkg) },
        onSnooze = { snoozeBubble() },
    )
    private var quickHideJob: Job? = null
    private val _keyHealth = MutableStateFlow<Map<String, KeyHealthResult>>(emptyMap())
    val keyHealth: StateFlow<Map<String, KeyHealthResult>> = _keyHealth.asStateFlow()
    private val _testingKeys = MutableStateFlow(false)
    val testingKeys: StateFlow<Boolean> = _testingKeys.asStateFlow()

    val volumeShortcutDetector = VolumeShortcutDetector(
        modeProvider = { settingsStore.current.volumeShortcutMode },
        shouldIntercept = { !FlowHostBridge.isOverlaySuppressed() },
        onTrigger = { handleVolumeShortcutTriggered() },
        onShortTapVolumeAdjust = { direction ->
            runCatching {
                val am = appContext.getSystemService(AudioManager::class.java)
                val flag = if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                am?.adjustSuggestedStreamVolume(flag, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
            }
        },
    )

    init {
        FlowHostBridge.shouldInterceptHardwareKeys = {
            settingsStore.current.volumeShortcutMode != VolumeShortcutMode.OFF
        }
        FlowHostBridge.onHardwareKeyEvent = { event -> volumeShortcutDetector.onKeyEvent(event) }
        Thread({
            runCatching { sessionStore.recoverInterruptedSessions() }
            runCatching { sessionStore.refresh() }
            runCatching { modelManager.refresh() }
        }, "flow-startup-recovery").apply { isDaemon = true }.start()
        mainScope.launch {
            combine(
                FlowHostBridge.editableFocus,
                controller.uiState.map { it.phase }.distinctUntilChanged(),
                settingsStore.state,
                _snoozeUntilMs,
                _dismissedUntilByPkg,
            ) { focus, phase, settings, snoozeUntil, dismissedMap ->
                QuickBubbleInput(focus, phase, settings, snoozeUntil, dismissedMap)
            }.collect { (focus, phase, settings, snoozeUntil, dismissedMap) ->
                val now = System.currentTimeMillis()
                if (phase != FlowPhase.IDLE && previewOverlay?.isShowingPreview == true) {
                    dismissLiveOverlayPreview()
                }
                val isSnoozed = snoozeUntil > now
                val pkgKey = focus.packageName.orEmpty()
                val isDismissedForPkg = (dismissedMap[pkgKey] ?: 0L) > now
                val previewActive = _isLivePreviewShowing.value
                val shouldShow = settings.showQuickBubbleOnTextFocus &&
                    (focus.focused || focus.keyboardVisible) &&
                    phase == FlowPhase.IDLE &&
                    !isSnoozed &&
                    !isDismissedForPkg &&
                    !FlowHostBridge.isOverlaySuppressed() &&
                    !previewActive
                if (shouldShow) {
                    quickHideJob?.cancel()
                    quickHideJob = null
                    quickLaunchController.showForField(focus.packageName, focus.bounds, focus.keyboardBounds)
                } else if (!settings.showQuickBubbleOnTextFocus ||
                    phase != FlowPhase.IDLE ||
                    isSnoozed ||
                    isDismissedForPkg ||
                    FlowHostBridge.isOverlaySuppressed() ||
                    previewActive
                ) {
                    quickHideJob?.cancel()
                    quickHideJob = null
                    quickLaunchController.hide()
                } else if (quickHideJob == null) {
                    quickHideJob = mainScope.launch {
                        delay(180L)
                        quickLaunchController.hide()
                        quickHideJob = null
                    }
                }
            }
        }
    }

    private data class QuickBubbleInput(
        val focus: me.kavishdevar.librepods.flow.dictation.bridge.EditableFocusState,
        val phase: FlowPhase,
        val settings: FlowSettings,
        val snoozeUntilMs: Long,
        val dismissedByPkg: Map<String, Long>,
    )

    /** Snoozes the auto-appearing quick popup globally; manual shortcuts still work immediately. */
    fun snoozeBubble(minutes: Int = settingsStore.current.bubbleSnoozeMinutes) {
        val mins = minutes.coerceIn(1, 120)
        val durationMs = mins * 60_000L
        val until = System.currentTimeMillis() + durationMs
        _snoozeUntilMs.value = until
        snoozeExpireJob?.cancel()
        snoozeExpireJob = mainScope.launch {
            delay(durationMs)
            if (_snoozeUntilMs.value == until) {
                _snoozeUntilMs.value = 0L
            }
        }
        quickLaunchController.hide()
    }

    fun clearSnooze() {
        snoozeExpireJob?.cancel()
        snoozeExpireJob = null
        _snoozeUntilMs.value = 0L
        _dismissedUntilByPkg.value = emptyMap()
    }

    /** Temporarily hides the quick bubble for the current app for 2 minutes. */
    fun dismissBubbleForCurrentFocus(packageName: String?) {
        val key = packageName.orEmpty()
        val until = System.currentTimeMillis() + 120_000L
        _dismissedUntilByPkg.update { it + (key to until) }
        mainScope.launch {
            delay(120_000L)
            _dismissedUntilByPkg.update { current ->
                if (current[key] == until) current - key else current
            }
        }
    }

    /** Spawns or hides a real draggable live preview popup over the current screen. */
    fun toggleLiveOverlayPreview() {
        mainScope.launch {
            if (previewOverlay?.isShowingPreview == true) {
                dismissLiveOverlayPreview()
                return@launch
            }
            val overlay = FlowOverlayController(
                context = appContext,
                controller = controller,
                settingsStore = settingsStore,
                dismissDock = dismissDock,
                onSnoozeRequested = { snoozeBubble() },
                onDismissed = { _isLivePreviewShowing.value = false },
            )
            previewOverlay = overlay
            val shown = overlay.showPreview()
            _isLivePreviewShowing.value = shown
            if (!shown) {
                previewOverlay = null
            } else {
                quickLaunchController.hide()
            }
        }
    }

    fun dismissLiveOverlayPreview() {
        previewOverlay?.dismissPreview()
        previewOverlay = null
        _isLivePreviewShowing.value = false
    }

    fun testKey(entry: ApiKeyEntry) {
        hubScope.launch {
            val result = ApiKeyHealthChecker.check(entry)
            if (result.ok) {
                keyVault.recordSuccess(entry.id)
            } else if (result.httpStatus > 0) {
                keyVault.recordFailure(entry.id, result.httpStatus, result.summary)
            }
            _keyHealth.update { it + (entry.id to result) }
        }
    }

    fun testAllKeys() {
        val entries = keyVault.current.keys.filter { it.enabled }
        if (entries.isEmpty()) return
        hubScope.launch {
            _testingKeys.value = true
            try {
                val results = entries.map { entry ->
                    async {
                        val res = ApiKeyHealthChecker.check(entry)
                        if (res.ok) keyVault.recordSuccess(entry.id)
                        else if (res.httpStatus > 0) keyVault.recordFailure(entry.id, res.httpStatus, res.summary)
                        entry.id to res
                    }
                }.awaitAll().toMap()
                _keyHealth.update { it + results }
            } finally {
                _testingKeys.value = false
            }
        }
    }

    private fun handleVolumeShortcutTriggered() {
        dismissLiveOverlayPreview()
        runCatching {
            val vm = appContext.getSystemService(VibratorManager::class.java)
            vm?.defaultVibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
        }
        if (controller.uiState.value.isActiveRecording) {
            FlowDictationService.stop(appContext)
        } else {
            FlowTriggerActivity.launchToggle(appContext)
        }
    }

    companion object {
        @Volatile private var instance: FlowEngineHub? = null

        fun get(context: Context): FlowEngineHub =
            instance ?: synchronized(this) {
                instance ?: FlowEngineHub(context.applicationContext).also { instance = it }
            }
    }
}
