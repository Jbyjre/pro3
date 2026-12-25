package me.kavishdevar.librepods.flow.dictation.bridge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Outcome of delivering a finalized Flow transcript to the active foreground app.
 */
enum class PasteOutcome {
    /** Inserted cleanly at the cursor via ClipboardManager + ACTION_PASTE into a focused editable node. */
    INSERTED,
    /** No editable field was focused (e.g., reading a Claude Artifact): text is saved on clipboard for 1-tap paste. */
    COPIED_ARTIFACT_MODE,
    /** Accessibility auto-paste wasn't connected or was disabled: text is safely on the clipboard. */
    COPIED_ONLY,
}

/**
 * Optional experimental AirPods Pro 3 native AAC-ELD microphone bridge injected by `:app`.
 */
interface AirPodsMicBridge {
    fun isAirPodsConnected(): Boolean
    fun startNativeMic(onPcm: (pcm: ByteArray, sampleRate: Int, channels: Int) -> Unit): Boolean
    fun stopNativeMic()
}

/**
 * Current focused editable text field state published by `BreathAccessService` strictly for Flow's
 * translucent quick-mic bubble (never logs, stores, or reads text contents).
 */
data class EditableFocusState(
    val focused: Boolean = false,
    val packageName: String? = null,
    val bounds: android.graphics.Rect? = null,
    val keyboardBounds: android.graphics.Rect? = null,
    val keyboardVisible: Boolean = false,
    val updatedAtMs: Long = 0L,
)

data class OverlayAnchorSnapshot(
    val rightX: Int,
    val bottomY: Int,
    val updatedAtMs: Long,
)

/**
 * Decoupled bridge connecting `:feature-dictation` to host `:app` services (`BreathAccessService`,
 * `AirPodsService`, `MainActivity`, and `BreathInteraction`) without circular module dependencies.
 */
object FlowHostBridge {
    private val _targetPackage = MutableStateFlow<String?>(null)
    val targetPackage: StateFlow<String?> = _targetPackage.asStateFlow()

    private val _targetAppName = MutableStateFlow<String?>(null)
    val targetAppName: StateFlow<String?> = _targetAppName.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _editableFocus = MutableStateFlow(EditableFocusState())
    val editableFocus: StateFlow<EditableFocusState> = _editableFocus.asStateFlow()

    @Volatile var lastQuickBubbleAnchor: OverlayAnchorSnapshot? = null
    @Volatile private var lastKnownKeyboardBounds: android.graphics.Rect? = null
    @Volatile private var lastKnownKeyboardAtMs: Long = 0L
    @Volatile private var triggerTransitionUntilMs: Long = 0L

    @Volatile var pasteIntoFocusedField: ((text: String, keepOnClipboard: Boolean) -> PasteOutcome)? = null
    @Volatile var focusedInputBounds: (() -> android.graphics.Rect?)? = null
    @Volatile var keyboardBoundsProvider: (() -> android.graphics.Rect?)? = null
    @Volatile var onHardwareKeyEvent: ((android.view.KeyEvent) -> Boolean)? = null
    @Volatile var shouldInterceptHardwareKeys: () -> Boolean = { false }
    @Volatile var edgeMarginDpProvider: (() -> Float)? = null
    @Volatile var accessibilityWindowManager: (() -> WindowManager?)? = null
    @Volatile var isOverlaySuppressed: () -> Boolean = { false }
    @Volatile var airPodsMicBridge: AirPodsMicBridge? = null
    @Volatile var openFlowTabIntent: ((Context) -> Intent)? = null
    @Volatile var openAccessibilitySettings: ((Context) -> Unit)? = null
    @Volatile var isReduceMotionEnabled: (Context) -> Boolean = { false }
    @Volatile var isReduceTransparencyEnabled: (Context) -> Boolean = { false }

    /** Marks the short transient frame while `FlowTriggerActivity` starts dictation so keyboard bounds aren't wiped. */
    fun markTriggerTransition(durationMs: Long = 900L) {
        triggerTransitionUntilMs = android.os.SystemClock.elapsedRealtime() + durationMs.coerceAtLeast(100L)
    }

    fun isInTriggerTransition(): Boolean =
        android.os.SystemClock.elapsedRealtime() < triggerTransitionUntilMs

    /** Returns live keyboard bounds, or recent non-empty bounds preserved briefly across a trigger start. */
    fun recentKeyboardBounds(maxAgeMs: Long = 2_500L): android.graphics.Rect? {
        val current = _editableFocus.value.keyboardBounds
        if (current != null && !current.isEmpty) return android.graphics.Rect(current)
        val cached = lastKnownKeyboardBounds
        val age = android.os.SystemClock.elapsedRealtime() - lastKnownKeyboardAtMs
        return if (cached != null && !cached.isEmpty && age in 0L..maxAgeMs) {
            android.graphics.Rect(cached)
        } else {
            null
        }
    }

    /** Called by `BreathAccessService` on real foreground app changes (ignores `pro` itself & system transients). */
    fun onForegroundAppChanged(packageName: String?, appLabel: String?) {
        if (packageName.isNullOrBlank()) return
        _targetPackage.value = packageName
        _targetAppName.value = appLabel?.takeIf { it.isNotBlank() } ?: packageName.substringAfterLast('.')
    }

    /** Called lazily by `BreathAccessService` when an editable non-password text field or keyboard appears/disappears. */
    fun onEditableFieldFocusChanged(
        focused: Boolean,
        packageName: String?,
        bounds: android.graphics.Rect?,
        keyboardBounds: android.graphics.Rect? = null,
        keyboardVisible: Boolean = keyboardBounds != null && !keyboardBounds.isEmpty,
    ) {
        if (keyboardBounds != null && !keyboardBounds.isEmpty) {
            lastKnownKeyboardBounds = android.graphics.Rect(keyboardBounds)
            lastKnownKeyboardAtMs = android.os.SystemClock.elapsedRealtime()
        }
        _editableFocus.value = EditableFocusState(
            focused = focused,
            packageName = packageName,
            bounds = bounds?.let { android.graphics.Rect(it) },
            keyboardBounds = keyboardBounds?.let { android.graphics.Rect(it) },
            keyboardVisible = keyboardVisible,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    fun onAccessibilityConnectionChanged(connected: Boolean) {
        _accessibilityConnected.value = connected
        if (!connected) {
            pasteIntoFocusedField = null
            focusedInputBounds = null
            keyboardBoundsProvider = null
            accessibilityWindowManager = null
            _editableFocus.value = EditableFocusState()
        }
    }

    /** Copies [text] to the Android clipboard safely, returning true on success. */
    fun copyToClipboard(context: Context, text: String, label: String = "Flow transcript"): Boolean = runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        true
    }.getOrDefault(false)
}
