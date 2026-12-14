package me.kavishdevar.librepods.services

import me.kavishdevar.librepods.bluetooth.AACPManager
import me.kavishdevar.librepods.data.BatteryStatus

/**
 * Pure, unit-tested rules for AirPods connection stability, voice-typing/call protection,
 * case-open detection, and smarter ear-detection auto-pause / auto-play.
 */
object SmartAudioRules {
    /** Show the bottom case card when the AirPods case opens nearby (on by default). */
    const val PREF_CASE_POPUP = "show_bottom_sheet_popup"

    /** Persisted flag so auto-paused music resumes even after the AirPods sit in the case for 15+ minutes or hours. */
    const val PREF_AUTO_PAUSED_MEDIA = "auto_paused_media"

    /** Switch AirPods from ANC/Off to Transparency during phone or VoIP calls, then restore afterward. */
    const val PREF_CALL_TRANSPARENCY = "call_auto_transparency"

    /** Switch the remaining AirPod from ANC to Transparency when one bud is removed to chat, then restore ANC when put back. */
    const val PREF_ONE_BUD_TRANSPARENCY = "one_bud_auto_transparency"

    /** Smart Conversation Awareness: pause speech/podcasts so you don't miss words, smoothly lower music. */
    const val PREF_CA_SMART_SPEECH = "conversational_awareness_smart_speech"

    /** Listening mode numeric IDs reported by AirPods. */
    const val MODE_OFF = 1
    const val MODE_ANC = 2
    const val MODE_TRANSPARENCY = 3
    const val MODE_ADAPTIVE = 4

    /** Packages that primarily play spoken word (podcasts, audiobooks, talk radio) even if they report CONTENT_TYPE_MUSIC. */
    private val SPOKEN_WORD_PACKAGES = setOf(
        "au.com.shiftyjelly.pocketcasts",
        "com.audible.application",
        "com.bambuna.podcastaddict",
        "fm.castbox.audiobook.radio.podcast",
        "com.google.android.apps.podcasts",
        "com.overdrive.mobile.android.libby",
        "com.spotify.audiobooks",
        "de.danoeh.antennapod",
        "com.snippd.android",
        "com.stitcher.app",
    )

    /**
     * How long to wait before announcing an unexpected Bluetooth disconnect while the AirPods
     * were worn or active. Short profile handovers (such as switching between A2DP and HFP/SCO
     * for voice typing) settle inside this window and reconnect quietly.
     */
    const val DISCONNECT_SETTLE_MS = 2_500L

    /** Multi-step rechecks after the control socket closes, covering 1–5 s voice-typing handovers. */
    val CONTROL_RECONNECT_CHECKS_MS = longArrayOf(800L, 2_500L, 5_000L)

    private val MAC_REGEX = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
    private const val DUMMY_ANDROID_MAC = "02:00:00:00:00:00"

    /** True only when [mac] is a real Bluetooth address and not Android's unprivileged placeholder. */
    fun isRealLocalMac(mac: String?): Boolean {
        if (mac.isNullOrBlank()) return false
        val trimmed = mac.trim()
        if (trimmed.equals(DUMMY_ANDROID_MAC, ignoreCase = true)) return false
        return MAC_REGEX.matches(trimmed)
    }

    /**
     * Whether pro should yield connection ownership and disconnect audio on an AACP ownership
     * or audio-source packet.
     *
     * On non-rooted Android phones (like the Galaxy S26 FE without the Xposed Apple VendorID hook),
     * Android does not participate in Apple's TiPi multi-device ownership protocol, and the AirPods
     * can report `OWNS_CONNECTION = 0` or `AudioSourceType.CALL` when switching to the HFP/SCO
     * microphone for voice typing. Disconnecting or pausing in that situation drops the AirPods
     * mid-sentence.
     */
    fun shouldYieldOwnership(
        vendorIdHook: Boolean,
        owns: Boolean,
        localMac: String?,
        audioSourceMac: String?,
        audioSourceType: AACPManager.Companion.AudioSourceType?,
        connectedDevices: List<AACPManager.Companion.ConnectedDevice>,
        voiceOrCallActive: Boolean,
    ): Boolean {
        if (owns) return false
        if (!vendorIdHook) return false
        if (voiceOrCallActive) return false
        if (!isRealLocalMac(localMac)) return false
        val otherDevices = connectedDevices.any { !it.mac.equals(localMac, ignoreCase = true) }
        if (!otherDevices) return false
        if (audioSourceType != null) {
            if (audioSourceType == AACPManager.Companion.AudioSourceType.NONE) return false
            if (audioSourceMac.isNullOrBlank() || audioSourceMac.equals(localMac, ignoreCase = true)) return false
        }
        return true
    }

    /**
     * Whether a battery report means both AirPods are sitting in the case charging and audio
     * can be disconnected. Never disconnects while a bud is in an ear or while voice/call is active.
     */
    fun shouldDisconnectAudioForCharging(
        leftStatus: Int,
        rightStatus: Int,
        leftInEar: Boolean,
        rightInEar: Boolean,
        voiceOrCallActive: Boolean,
    ): Boolean {
        if (voiceOrCallActive || leftInEar || rightInEar) return false
        return leftStatus == BatteryStatus.CHARGING && rightStatus == BatteryStatus.CHARGING
    }

    /**
     * Whether a battery report should ask Android to connect the audio profiles.
     * When audio is already connected or voice typing / a call is using HFP/SCO, re-invoking
     * `A2DP.connect()` on every battery report is redundant and can disrupt the active microphone link.
     */
    fun shouldConnectAudioOnBattery(
        leftStatus: Int,
        rightStatus: Int,
        alreadyConnected: Boolean,
        voiceOrCallActive: Boolean,
    ): Boolean {
        if (alreadyConnected || voiceOrCallActive) return false
        return leftStatus != BatteryStatus.CHARGING || rightStatus != BatteryStatus.CHARGING
    }

    /**
     * Detects when the AirPods case wakes up and begins reporting its battery over the AACP
     * control link (for example when the lid opens while connected, or when opening the case
     * connects the AirPods before a BLE lid advert is seen).
     */
    fun caseWokeUp(
        wasCasePresent: Boolean?,
        nowCaseStatus: Int,
        nowCaseLevel: Int,
        leftInEar: Boolean,
        rightInEar: Boolean,
    ): Boolean {
        if (leftInEar && rightInEar) return false
        val nowPresent = nowCaseStatus != BatteryStatus.DISCONNECTED && nowCaseLevel in 1..100
        return wasCasePresent == false && nowPresent
    }

    /**
     * Conversation Awareness should not duck volume or send play/pause keys while the user is
     * speaking into the microphone for voice typing, a voice message, or a phone/video call,
     * nor when neither AirPod is in an ear.
     */
    fun shouldAllowConversationAwareness(
        voiceOrCallActive: Boolean,
        leftInEar: Boolean,
        rightInEar: Boolean,
    ): Boolean {
        if (voiceOrCallActive) return false
        return leftInEar || rightInEar
    }

    /**
     * Whether Conversation Awareness should pause playback instead of only lowering volume.
     * - If [pauseAll] is on: always pause.
     * - If [smartSpeech] is on: pause when playing speech/podcasts/audiobooks so you don't miss words,
     *   and smoothly duck volume for music.
     */
    fun shouldPauseForConversation(
        pauseAll: Boolean,
        smartSpeech: Boolean,
        contentTypes: Set<Int>,
        activeAppPkg: String?,
    ): Boolean {
        if (pauseAll) return true
        if (!smartSpeech) return false
        if (android.media.AudioAttributes.CONTENT_TYPE_SPEECH in contentTypes) return true
        if (!activeAppPkg.isNullOrBlank() && activeAppPkg in SPOKEN_WORD_PACKAGES) return true
        return false
    }

    /**
     * Whether starting a phone or VoIP call should temporarily switch worn AirPods to Transparency
     * so your own voice sounds natural without ear occlusion. Only switches from Off or ANC.
     */
    fun shouldSwitchToCallTransparency(
        enabled: Boolean,
        currentMode: Int?,
        leftInEar: Boolean,
        rightInEar: Boolean,
    ): Boolean {
        if (!enabled || (!leftInEar && !rightInEar)) return false
        return currentMode == MODE_ANC || currentMode == MODE_OFF
    }

    /**
     * Whether taking one AirPod out (going from both worn -> one worn) while in ANC should switch
     * the remaining bud to Transparency for easy conversation.
     */
    fun shouldSwitchToSingleBudTransparency(
        enabled: Boolean,
        currentMode: Int?,
        prevBothInEar: Boolean,
        nowLeftInEar: Boolean,
        nowRightInEar: Boolean,
    ): Boolean {
        if (!enabled || !prevBothInEar) return false
        val exactlyOneWorn = nowLeftInEar xor nowRightInEar
        return exactlyOneWorn && currentMode == MODE_ANC
    }

    /**
     * Whether a temporary Transparency switch (from a call or removing one bud) should restore
     * [savedMode] afterward. Respects any manual listening-mode change the user made in the meantime.
     */
    fun shouldRestoreTemporaryMode(
        savedMode: Int?,
        currentMode: Int?,
        manuallyChanged: Boolean,
    ): Boolean {
        if (savedMode == null || manuallyChanged) return false
        return currentMode == null || currentMode == MODE_TRANSPARENCY
    }

    /**
     * When a phone/VoIP call starts while One-Bud Auto-Transparency already saved [modeBeforeOneBud],
     * hand that saved mode over to call-transparency so ending the call (even after putting the
     * second bud back in) restores the original mode instead of leaving it orphaned.
     */
    fun handoffOneBudToCall(
        callTransparencyEnabled: Boolean,
        modeBeforeOneBud: Int?,
        modeChangedManuallyDuringOneBud: Boolean,
        currentMode: Int?,
    ): Int? {
        if (!callTransparencyEnabled || modeBeforeOneBud == null || modeChangedManuallyDuringOneBud) return null
        return if (currentMode == null || currentMode == MODE_TRANSPARENCY) modeBeforeOneBud else null
    }

    /**
     * When a call ends while the user is still wearing only one bud and One-Bud Auto-Transparency
     * is enabled, hand [savedMode] (when ANC) back to One-Bud tracking instead of re-enabling ANC
     * on a single bud prematurely.
     */
    fun shouldReturnCallModeToOneBud(
        oneBudTransparencyEnabled: Boolean,
        savedMode: Int?,
        leftInEar: Boolean,
        rightInEar: Boolean,
    ): Boolean {
        if (!oneBudTransparencyEnabled || savedMode != MODE_ANC) return false
        return leftInEar xor rightInEar
    }

    /**
     * Whether putting an AirPod back in should auto-resume playback that pro previously paused.
     * Never expires by time: putting your AirPods back in after 15 minutes or hours brings your
     * music right back unless a call or voice typing is currently using the microphone.
     */
    @Suppress("UNUSED_PARAMETER")
    fun shouldAutoResume(
        iPausedTheMedia: Boolean,
        pausedAtMs: Long = 0L,
        nowMs: Long = 0L,
        voiceOrCallActive: Boolean,
    ): Boolean {
        return iPausedTheMedia && !voiceOrCallActive
    }

    /**
     * Whether an audio/control drop should alert the user that their AirPods disconnected.
     * Fires only when the user did not ask to disconnect, the AirPods were being worn or used
     * for voice/audio (not put in the case to charge), and the link is still down after the
     * settle window.
     */
    fun shouldAnnounceUnexpectedDisconnect(
        userRequested: Boolean,
        wasWornOrActive: Boolean,
        bothChargingInCase: Boolean,
        stillConnected: Boolean,
    ): Boolean {
        if (userRequested || stillConnected || bothChargingInCase) return false
        return wasWornOrActive
    }
}
