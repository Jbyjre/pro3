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

package me.kavishdevar.librepods.utils

import android.content.SharedPreferences
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.RequiresApi
import me.kavishdevar.librepods.services.ServiceManager
import kotlin.io.encoding.ExperimentalEncodingApi

object MediaController {
    private var initialVolume: Int? = null
    private lateinit var audioManager: AudioManager
    var iPausedTheMedia = false
    var userPlayedTheMedia = false
    private lateinit var sharedPreferences: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var preferenceChangeListener: SharedPreferences.OnSharedPreferenceChangeListener

    var pausedWhileTakingOver = false
    var pausedForOtherDevice = false

    private var lastSelfActionAt: Long = 0L
    private const val SELF_ACTION_IGNORE_MS = 800L
    private const val PLAYBACK_DEBOUNCE_MS = 300L
    private var lastPlaybackCallbackAt: Long = 0L
    private var lastKnownIsMusicActive: Boolean? = null

    private const val PAUSED_FOR_OTHER_DEVICE_CLEAR_MS = 500L
    private val clearPausedForOtherDeviceRunnable = Runnable {
        pausedForOtherDevice = false
        Log.d("MediaController", "Cleared pausedForOtherDevice after timeout, resuming normal playback monitoring")
    }

    private var relativeVolume: Boolean = true
    private var conversationalAwarenessVolume: Int = 43
    private var conversationalAwarenessPauseMusic: Boolean = false
    private var conversationalAwarenessSmartSpeech: Boolean = true
    private var pausedForConversation: Boolean = false
    @Volatile private var lastActiveContentTypes: Set<Int> = emptySet()

    var recentlyLostOwnership: Boolean = false

    private var lastPlayWithReplay: Boolean = false
    private var lastPlayTime: Long = 0L

    fun initialize(audioManager: AudioManager, sharedPreferences: SharedPreferences) {
        if (this::audioManager.isInitialized) {
            return
        }
        this.audioManager = audioManager
        this.sharedPreferences = sharedPreferences
        Log.d("MediaController", "Initializing MediaController")
        iPausedTheMedia = sharedPreferences.getBoolean(
            me.kavishdevar.librepods.services.SmartAudioRules.PREF_AUTO_PAUSED_MEDIA,
            false
        )
        relativeVolume = sharedPreferences.getBoolean("relative_conversational_awareness_volume", true)
        conversationalAwarenessVolume = sharedPreferences.getInt("conversational_awareness_volume", 43).coerceIn(0, 100)
        conversationalAwarenessPauseMusic = sharedPreferences.getBoolean("conversational_awareness_pause_music", false)
        conversationalAwarenessSmartSpeech = sharedPreferences.getBoolean(
            me.kavishdevar.librepods.services.SmartAudioRules.PREF_CA_SMART_SPEECH,
            true,
        )

        preferenceChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "relative_conversational_awareness_volume" -> {
                    relativeVolume = sharedPreferences.getBoolean("relative_conversational_awareness_volume", true)
                }
                "conversational_awareness_volume" -> {
                    conversationalAwarenessVolume = sharedPreferences.getInt("conversational_awareness_volume", 43).coerceIn(0, 100)
                }
                "conversational_awareness_pause_music" -> {
                    conversationalAwarenessPauseMusic = sharedPreferences.getBoolean("conversational_awareness_pause_music", false)
                }
                me.kavishdevar.librepods.services.SmartAudioRules.PREF_CA_SMART_SPEECH -> {
                    conversationalAwarenessSmartSpeech = sharedPreferences.getBoolean(
                        me.kavishdevar.librepods.services.SmartAudioRules.PREF_CA_SMART_SPEECH,
                        true,
                    )
                }
            }
        }

        sharedPreferences.registerOnSharedPreferenceChangeListener(preferenceChangeListener)

        audioManager.registerAudioPlaybackCallback(cb, null)
    }

    val cb = object : AudioManager.AudioPlaybackCallback() {
        @RequiresApi(Build.VERSION_CODES.R)
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            super.onPlaybackConfigChanged(configs)
            val now = SystemClock.uptimeMillis()
            val isActive = audioManager.isMusicActive
            me.kavishdevar.librepods.services.NowPlaying.audioChanged(isActive)
            val currentActiveContentTypes = configs?.mapNotNull { it.audioAttributes?.contentType }?.toSet() ?: emptySet()
            if (currentActiveContentTypes.isNotEmpty() || !isActive) {
                lastActiveContentTypes = currentActiveContentTypes
            }
            Log.d("MediaController", "Playback config changed, iPausedTheMedia: $iPausedTheMedia, isActive: $isActive, pausedForOtherDevice: $pausedForOtherDevice, lastKnownIsMusicActive: $lastKnownIsMusicActive")

            if (!isActive && lastPlayWithReplay && now - lastPlayTime < 2500L) {
                Log.d("MediaController", "Music paused shortly after play with replay; checking buds before retrying")
                lastPlayWithReplay = false
                val budsWorn = ServiceManager.getService()?.isAnyBudInEar() ?: true
                if (budsWorn && !isVoiceOrCallActive()) {
                    sendPlay(force = true)
                    lastKnownIsMusicActive = true
                }
                return
            }

            if (now - lastPlaybackCallbackAt < PLAYBACK_DEBOUNCE_MS) {
                Log.d("MediaController", "Ignoring playback callback due to debounce (${now - lastPlaybackCallbackAt}ms)")
                return
            }
            lastPlaybackCallbackAt = now

            if (now - lastSelfActionAt < SELF_ACTION_IGNORE_MS) {
                Log.d("MediaController", "Ignoring playback callback because it's likely caused by our own action (${now - lastSelfActionAt}ms since last self-action)")
                lastKnownIsMusicActive = isActive
                return
            }

            val hasNewMusicOrMovie = currentActiveContentTypes.any { contentType ->
                contentType == android.media.AudioAttributes.CONTENT_TYPE_MUSIC ||
                contentType == android.media.AudioAttributes.CONTENT_TYPE_MOVIE
            }

            if (pausedForOtherDevice) {
                handler.removeCallbacks(clearPausedForOtherDeviceRunnable)
                handler.postDelayed(clearPausedForOtherDeviceRunnable, PAUSED_FOR_OTHER_DEVICE_CLEAR_MS)

                if (isActive) {
                    Log.d("MediaController", "Detected play while pausedForOtherDevice; attempting to take over")
                    if (!recentlyLostOwnership && hasNewMusicOrMovie) {
                        pausedForOtherDevice = false
                        userPlayedTheMedia = true
                        if (!pausedWhileTakingOver) {
                            ServiceManager.getService()?.takeOverAsync("music")
                        }
                    } else {
                        Log.d("MediaController", "Skipping take-over due to recent ownership loss or no new music/movie")
                    }
                } else {
                    Log.d("MediaController", "Still not active while pausedForOtherDevice; will clear state after timeout")
                }

                lastKnownIsMusicActive = isActive
                return
            }

            // Track manual playback changes even on non-root phones where localMac is unavailable.
            // If the user presses Play themselves in Spotify / YouTube Music, clear any older
            // auto-pause flag so a later manual pause isn't undone next time they put the buds in.
            if (configs != null) {
                if (isActive && iPausedTheMedia) {
                    saveAutoPaused(false)
                    autoPausedAtMs = 0L
                }
                if (!iPausedTheMedia) {
                    val service = ServiceManager.getService()
                    val localMac = service?.localMac
                    if (me.kavishdevar.librepods.services.SmartAudioRules.isRealLocalMac(localMac)) {
                        service?.aacpManager?.sendMediaInformataion(
                            localMac!!,
                            isActive
                        )
                    }
                    Log.d("MediaController", "User changed media state themselves; updating playback tracking")
                    handler.postDelayed({
                        val activeNow = audioManager.isMusicActive
                        userPlayedTheMedia = activeNow
                        if (activeNow) {
                            pausedForOtherDevice = false
                        }
                    }, 7)
                }
            }

            if (!pausedWhileTakingOver && isActive && hasNewMusicOrMovie) {
                if (lastKnownIsMusicActive != true) {
                    if (!recentlyLostOwnership) {
                        Log.d("MediaController", "Music/movie is active and not pausedWhileTakingOver; requesting takeOver")
                        ServiceManager.getService()?.takeOverAsync("music")
                    } else {
                        Log.d("MediaController", "Skipping take-over due to recent ownership loss")
                    }
                }
            }

            lastKnownIsMusicActive = hasNewMusicOrMovie && isActive
        }
    }

    @Synchronized
    fun getMusicActive(): Boolean {
        if (!this::audioManager.isInitialized) return false
        return audioManager.isMusicActive
    }

    @Synchronized
    fun sendPlayPause() {
        if (!this::audioManager.isInitialized) return
        if (audioManager.isMusicActive) {
            Log.d("MediaController", "Sending pause because music is active")
            sendPause()
        } else {
            Log.d("MediaController", "Sending play because music is not active")
            sendPlay()
        }
    }

    /**
     * Play or pause pressed on Glint's island. The island sends the key itself; this only keeps
     * the auto-pause bookkeeping right: a pause you chose is never undone when a bud goes back
     * in, and a play you chose counts as yours.
     */
    private var autoPausedAtMs: Long = 0L
    private var resumeRetryTask: Runnable? = null

    private fun saveAutoPaused(paused: Boolean) {
        iPausedTheMedia = paused
        if (this::sharedPreferences.isInitialized) {
            sharedPreferences.edit().putBoolean(
                me.kavishdevar.librepods.services.SmartAudioRules.PREF_AUTO_PAUSED_MEDIA,
                paused
            ).apply()
        }
    }

    /**
     * True while the phone is in a call, Call Assist / screening, recording from AirPods mics,
     * or an app (such as voice typing or a voice message) is actively recording from the microphone.
     */
    fun isVoiceOrCallActive(): Boolean {
        if (me.kavishdevar.librepods.audio.AirPodsRecorder.state.value.recording) return true
        if (!this::audioManager.isInitialized) return false
        val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_CALL_SCREENING ||
            mode == AudioManager.MODE_CALL_REDIRECT ||
            mode == AudioManager.MODE_COMMUNICATION_REDIRECT
        ) {
            return true
        }
        return runCatching {
            audioManager.activeRecordingConfigurations.any { !it.isClientSilenced }
        }.getOrDefault(false)
    }

    @Synchronized
    fun userPlayback(play: Boolean) {
        if (!this::audioManager.isInitialized) return
        lastPlayWithReplay = false
        resumeRetryTask?.let { handler.removeCallbacks(it) }
        resumeRetryTask = null
        saveAutoPaused(false)
        autoPausedAtMs = 0L
        pausedForConversation = false
        userPlayedTheMedia = play
        if (play) pausedWhileTakingOver = false
        lastSelfActionAt = SystemClock.uptimeMillis()
        me.kavishdevar.librepods.services.NowPlaying.markOwnAction()
    }

    @Synchronized
    fun sendPreviousTrack() {
        if (!this::audioManager.isInitialized) return
        Log.d("MediaController", "Sending previous track")
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(
                KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS
            )
        )
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(
                KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS
            )
        )
        lastSelfActionAt = SystemClock.uptimeMillis()
    }

    @Synchronized
    fun sendNextTrack() {
        if (!this::audioManager.isInitialized) return
        Log.d("MediaController", "Sending next track")
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(
                KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_MEDIA_NEXT
            )
        )
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(
                KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_MEDIA_NEXT
            )
        )
        lastSelfActionAt = SystemClock.uptimeMillis()
    }

    @Synchronized
    fun sendPause(force: Boolean = false) {
        if (!this::audioManager.isInitialized) return
        lastPlayWithReplay = false
        resumeRetryTask?.let { handler.removeCallbacks(it) }
        resumeRetryTask = null
        Log.d("MediaController", "Sending pause with iPausedTheMedia: $iPausedTheMedia, userPlayedTheMedia: $userPlayedTheMedia, isMusicActive: ${audioManager.isMusicActive}, force: $force")
        if ((audioManager.isMusicActive) && (!userPlayedTheMedia || force)) {
            saveAutoPaused(true)
            autoPausedAtMs = SystemClock.uptimeMillis()
            userPlayedTheMedia = false
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(
                    KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_MEDIA_PAUSE
                )
            )
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(
                    KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_MEDIA_PAUSE
                )
            )
            lastSelfActionAt = SystemClock.uptimeMillis()
            me.kavishdevar.librepods.services.NowPlaying.markOwnAction()
        }
    }

    private fun dispatchPauseKeyOnly(now: Long) {
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(
                KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_MEDIA_PAUSE
            )
        )
        audioManager.dispatchMediaKeyEvent(
            KeyEvent(
                KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_MEDIA_PAUSE
            )
        )
        lastSelfActionAt = now
        me.kavishdevar.librepods.services.NowPlaying.markOwnAction()
    }

    private fun dispatchPlayCommand(now: Long) {
        val resumedSession = me.kavishdevar.librepods.services.NowPlaying.resumeSessionIfAvailable()
        if (!resumedSession) {
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(
                    KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_MEDIA_PLAY
                )
            )
            audioManager.dispatchMediaKeyEvent(
                KeyEvent(
                    KeyEvent.ACTION_UP,
                    KeyEvent.KEYCODE_MEDIA_PLAY
                )
            )
        }
        lastSelfActionAt = now
        me.kavishdevar.librepods.services.NowPlaying.markOwnAction()
    }

    @Synchronized
    fun sendPlay(replayWhenPaused: Boolean = false, force: Boolean = false) {
        if (!this::audioManager.isInitialized) return
        Log.d("MediaController", "Sending play with iPausedTheMedia: $iPausedTheMedia, replayWhenPaused: $replayWhenPaused, force: $force")
        val now = SystemClock.uptimeMillis()
        if (!force && !me.kavishdevar.librepods.services.SmartAudioRules.shouldAutoResume(iPausedTheMedia, autoPausedAtMs, now, isVoiceOrCallActive())) {
            return
        }
        if (audioManager.isMusicActive && !force) {
            saveAutoPaused(false)
            autoPausedAtMs = 0L
            return
        }
        if (replayWhenPaused) {
            lastPlayWithReplay = true
            lastPlayTime = now
        }
        if (iPausedTheMedia || force) {
            Log.d("MediaController", "Sending play and setting userPlayedTheMedia to false")
            userPlayedTheMedia = false
            saveAutoPaused(false)
            autoPausedAtMs = 0L
            dispatchPlayCommand(now)
            // If the music app was sleeping after 15+ minutes or A2DP audio routing was still
            // settling on the first key, verify at 380 ms and give it one smooth second nudge.
            resumeRetryTask?.let { handler.removeCallbacks(it) }
            val retry = Runnable {
                synchronized(this@MediaController) {
                    resumeRetryTask = null
                    val budsWorn = ServiceManager.getService()?.isAnyBudInEar() ?: true
                    if (this::audioManager.isInitialized && budsWorn && !audioManager.isMusicActive && !isVoiceOrCallActive()) {
                        Log.d("MediaController", "Music still inactive 380ms after auto-play; sending follow-up play nudge")
                        dispatchPlayCommand(SystemClock.uptimeMillis())
                    }
                }
            }
            resumeRetryTask = retry
            handler.postDelayed(retry, 380L)
        }
        if (pausedWhileTakingOver) {
            Log.d("MediaController", "Setting pausedWhileTakingOver to false")
            pausedWhileTakingOver = false
        }
    }

    // Conversation Awareness: a pending "give the music back", the volume ramp in progress, the
    // level we turned it down to (to notice if you changed it yourself meanwhile), and when you
    // started talking recently (to tell a real conversation from one remark).
    private var restoreTask: Runnable? = null
    private var rampTask: Runnable? = null
    private var duckedTo: Int? = null
    private var volumeChangedByRamp = false
    private val talkStarts = ArrayDeque<Long>()
    private var stuckTask: Runnable? = null

    @Synchronized
    fun startSpeaking() {
        if (!this::audioManager.isInitialized) return
        // Speaking into the microphone for voice typing or a call is not a side conversation over music.
        if (isVoiceOrCallActive()) {
            if (initialVolume != null) cancelConversationDucking(restoreVolume = true)
            return
        }
        // Nothing playing and not already ducked: don't touch idle media volume.
        if (initialVolume == null && !audioManager.isMusicActive) {
            return
        }
        val isNewTurn = initialVolume == null || restoreTask != null
        // Talking again before the music came back: keep it down, don't bounce.
        restoreTask?.let { handler.removeCallbacks(it) }
        restoreTask = null
        val now = SystemClock.uptimeMillis()
        if (isNewTurn) {
            talkStarts.addLast(now)
            while (talkStarts.isNotEmpty() && now - talkStarts.first() > ConversationTiming.WINDOW_MS) talkStarts.removeFirst()
        }
        ConversationTiming.setTalking(true)
        // Safety: if "stopped talking" never comes (the AirPods disconnected mid-conversation),
        // give the music back after a while instead of leaving it down for good.
        stuckTask?.let { handler.removeCallbacks(it) }
        stuckTask = Runnable { restoreAfterConversation() }.also { handler.postDelayed(it, ConversationTiming.STUCK_MS) }

        if (initialVolume == null) {
            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            initialVolume = currentVol
            val targetVolume = if (relativeVolume) {
                (currentVol * conversationalAwarenessVolume / 100)
            } else {
                val cap = (maxVol * conversationalAwarenessVolume / 100)
                if (currentVol > cap) cap else currentVol
            }.coerceIn(0, maxVol)
            duckedTo = targetVolume
            volumeChangedByRamp = false
            smoothVolumeTransition(currentVol, targetVolume)
            val activePkg = me.kavishdevar.librepods.services.NowPlaying.state.value.pkg
            val shouldPause = me.kavishdevar.librepods.services.SmartAudioRules.shouldPauseForConversation(
                pauseAll = conversationalAwarenessPauseMusic,
                smartSpeech = conversationalAwarenessSmartSpeech,
                contentTypes = lastActiveContentTypes,
                activeAppPkg = activePkg,
            )
            if (shouldPause && audioManager.isMusicActive) {
                // Keep Conversation Awareness's pause separate from ear-detection's auto-pause flag
                // so a quick remark never resumes music you paused by taking a bud out.
                lastPlayWithReplay = false
                pausedForConversation = true
                dispatchPauseKeyOnly(now)
            }
        }
    }

    /**
     * You stopped talking: give the music back after a short quiet spell (longer during a real
     * back-and-forth), unless you start talking again first. See [ConversationTiming].
     */
    @Synchronized
    fun stopSpeaking() {
        Log.d("MediaController", "Stopping speaking, initialVolume: $initialVolume")
        if (initialVolume == null) { ConversationTiming.setTalking(false); return }
        restoreTask?.let { handler.removeCallbacks(it) }
        val now = SystemClock.uptimeMillis()
        val turns = talkStarts.count { now - it <= ConversationTiming.WINDOW_MS }
        val wait = ConversationTiming.restoreDelayMs(pausedForConversation, turns)
        val task = Runnable { restoreAfterConversation() }
        restoreTask = task
        handler.postDelayed(task, wait)
    }

    /**
     * Immediately ends Conversation Awareness volume ducking (for example when the AirPods come
     * out of both ears, disconnect, or enter voice typing) without sending a media play key.
     */
    @Synchronized
    fun cancelConversationDucking(restoreVolume: Boolean = true) {
        lastPlayWithReplay = false
        restoreTask?.let { handler.removeCallbacks(it) }
        restoreTask = null
        stuckTask?.let { handler.removeCallbacks(it) }
        stuckTask = null
        val rampInProgress = rampTask != null
        rampTask?.let { handler.removeCallbacks(it) }
        rampTask = null
        val start = initialVolume
        if (restoreVolume && start != null && this::audioManager.isInitialized) {
            val cappedStart = capByVolumeGuard(start)
            val now = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val youChangedIt = volumeChangedByRamp && !rampInProgress && duckedTo != null && now != duckedTo
            if (!youChangedIt && now != cappedStart) {
                runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, cappedStart, 0) }
            }
        }
        initialVolume = null
        duckedTo = null
        volumeChangedByRamp = false
        pausedForConversation = false
        ConversationTiming.setTalking(false)
    }

    @Synchronized
    private fun restoreAfterConversation() {
        restoreTask = null
        stuckTask?.let { handler.removeCallbacks(it) }
        stuckTask = null
        val start = initialVolume ?: return
        val cappedStart = capByVolumeGuard(start)
        val now = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        // If you changed the volume yourself while talking, your choice wins.
        val youChangedIt = volumeChangedByRamp && rampTask == null && duckedTo != null && now != duckedTo
        if (!youChangedIt && now != cappedStart) smoothVolumeTransition(now, cappedStart)
        val resumeConversation = pausedForConversation
        pausedForConversation = false
        val budsWorn = ServiceManager.getService()?.isAnyBudInEar() ?: true
        if (resumeConversation && budsWorn && !isVoiceOrCallActive()) sendPlay(force = true)
        initialVolume = null
        duckedTo = null
        volumeChangedByRamp = false
        ConversationTiming.setTalking(false)
    }

    /** Respects VolumeGuard's active cap so restoring volume never fights hearing protection. */
    private fun capByVolumeGuard(target: Int): Int {
        if (!this::sharedPreferences.isInitialized || !this::audioManager.isInitialized) return target
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return target
        val enabled = sharedPreferences.getBoolean(me.kavishdevar.librepods.services.PREF_VOLUME_LIMIT_ON, false)
        if (!enabled) return target.coerceIn(0, max)
        val pct = sharedPreferences.getInt(
            me.kavishdevar.librepods.services.PREF_VOLUME_LIMIT,
            me.kavishdevar.librepods.services.VolumeGuard.DEFAULT_LIMIT,
        )
        val cap = me.kavishdevar.librepods.services.VolumeGuard.capSteps(max, pct)
        return target.coerceAtMost(cap).coerceIn(0, max)
    }

    /** One volume step at a time on [ConversationTiming.rampDelays]; yields immediately if the user changes volume mid-ramp. */
    private fun smoothVolumeTransition(fromVolume: Int, toVolume: Int) {
        Log.d("MediaController", "Smooth volume transition from $fromVolume to $toVolume")
        rampTask?.let { handler.removeCallbacks(it) }
        val delays = ConversationTiming.rampDelays(fromVolume, toVolume)
        if (delays.isEmpty()) { rampTask = null; return }
        val step = if (fromVolume < toVolume) 1 else -1
        var currentVolume = fromVolume
        var expectedVolume = fromVolume
        var i = 0
        val task = object : Runnable {
            override fun run() {
                synchronized(this@MediaController) {
                    if (rampTask !== this) return
                    if (currentVolume == toVolume || i >= delays.size) {
                        rampTask = null
                        return
                    }
                    val before = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(currentVolume)
                    if (i > 0 && ConversationTiming.shouldAbortRamp(expectedVolume, before)) {
                        Log.d("MediaController", "User changed volume mid-ramp (expected $expectedVolume, actual $before); yielding")
                        rampTask = null
                        return
                    }
                    currentVolume += step
                    runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, currentVolume, 0) }
                    val after = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(currentVolume)
                    expectedVolume = after
                    if (after != before) volumeChangedByRamp = true
                    if (currentVolume == toVolume || i + 1 >= delays.size) {
                        rampTask = null
                    } else {
                        handler.postDelayed(this, delays[i++])
                    }
                }
            }
        }
        rampTask = task
        handler.post(task)
    }
}
