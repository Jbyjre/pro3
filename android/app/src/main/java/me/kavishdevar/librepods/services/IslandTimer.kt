/*
    pro, a fork of LibrePods - AirPods liberated from Apple's ecosystem
    Copyright (C) 2026 pro contributors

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

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.presentation.overlays.GlintOverlays
import me.kavishdevar.librepods.presentation.overlays.IslandEvent

/**
 * The Dynamic Island's own timer, like the iPhone's timer Live Activity: started from the opened
 * island (Timer, then a length), it counts down as a ring beside the camera whatever app you're
 * in, and rings when it ends (the phone's alarm sound and a buzz, until you stop it, at most a
 * minute), with a Stop button on the island and on a notification.
 *
 * It runs on Android's alarm clock, so it rings on time even with the screen off or pro closed.
 * The countdown itself is pure arithmetic over the end time ([TimerRules]), so nothing ticks in the
 * background while it runs.
 */
object IslandTimer {
    private const val TAG = "IslandTimer"
    private const val PREF_END = "glint_timer_end_wall"
    private const val PREF_ELAPSED_END = "glint_timer_end_elapsed"
    private const val PREF_BOOT = "glint_timer_boot"
    private const val PREF_TOTAL = "glint_timer_total"
    private const val PREF_LEFT = "glint_timer_paused_left"
    private const val PREF_MODE = "glint_timer_mode"
    private const val PREF_RINGING = "glint_timer_ringing"
    private const val CHANNEL = "pro_timer"
    private const val LEGACY_LIVE_CHANNEL = "pro_timer_live"
    internal const val LIVE_CHANNEL = "pro_timer_live_v2"
    internal const val NOTE_ID = 7_301
    internal const val NOTE_LIVE_ID = 7_304
    internal const val ACTION_FIRE = "me.kavishdevar.librepods.TIMER_FIRE"
    internal const val ACTION_STOP = "me.kavishdevar.librepods.TIMER_STOP"
    internal const val ACTION_PAUSE_RESUME = "me.kavishdevar.librepods.TIMER_PAUSE_RESUME"
    internal const val ACTION_PLUS_ONE = "me.kavishdevar.librepods.TIMER_PLUS_ONE"
    internal const val ACTION_CANCEL = "me.kavishdevar.librepods.TIMER_CANCEL"
    /** The longest it rings before stopping by itself. */
    const val RING_MAX_MS = 60_000L

    /** What happens when the timer reaches 0:00. */
    enum class Mode(val key: String) {
        Ring("ring"),
        PauseMedia("pause_media");

        companion object {
            fun fromKey(raw: String?): Mode = entries.firstOrNull { it.key == raw } ?: Ring
        }
    }

    /**
     * A timer. While running it ends at [endsAt] (elapsedRealtime); paused it has [pausedLeft] to
     * go. [total] is the length it was set for (for the ring), [ringing] once it has ended.
     */
    @Immutable
    data class State(
        val total: Long,
        val endsAt: Long = 0L,
        val pausedLeft: Long = -1L,
        val ringing: Boolean = false,
        val mode: Mode = Mode.Ring,
    ) {
        val paused: Boolean get() = pausedLeft >= 0L && !ringing
        val running: Boolean get() = !paused && !ringing
    }

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    private var appContext: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var audioFocusRequest: android.media.AudioFocusRequest? = null

    /** Picks up a timer that was running before pro restarted (safe to call often). */
    @Synchronized
    fun attach(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        restore(app)
    }

    /** Reads a saved timer back (pro was restarted, or Android woke it just for the alarm). */
    private fun restore(app: Context) {
        val p = prefs(app)
        val total = p.getLong(PREF_TOTAL, 0L)
        if (total <= 0L) return
        val mode = Mode.fromKey(p.getString(PREF_MODE, null))
        if (p.getBoolean(PREF_RINGING, false)) {
            val wallEnd = p.getLong(PREF_END, 0L)
            if (wallEnd > 0L && System.currentTimeMillis() - wallEnd <= RING_MAX_MS + TimerRules.LATE_RING_MS) {
                _state.value = State(total = total, ringing = true, mode = mode)
                return
            }
            clearSaved(app)
            app.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID)
            return
        }
        val left = p.getLong(PREF_LEFT, -1L)
        val wallEnd = p.getLong(PREF_END, 0L)
        val elapsedNow = SystemClock.elapsedRealtime()
        val boot = bootCount(app)
        val elapsedEnd = p.getLong(PREF_ELAPSED_END, 0L)
        val restored = if (boot >= 0 && boot == p.getInt(PREF_BOOT, -1) && elapsedEnd > 0L) {
            TimerRules.restore(total, elapsedEnd, left, elapsedNow, elapsedNow, mode)
        } else {
            TimerRules.restore(total, wallEnd, left, System.currentTimeMillis(), elapsedNow, mode)
        }
        if (restored == null) {
            clearSaved(app)
            app.getSystemService(NotificationManager::class.java)?.cancel(NOTE_LIVE_ID)
            return
        }
        if (restored.running && boot >= 0 && (boot != p.getInt(PREF_BOOT, -1) || elapsedEnd <= 0L)) {
            set(app, restored)
        } else {
            _state.value = restored
            notifyLive(app, restored)
        }
        if (restored.running) schedule(app, restored.endsAt)
    }

    /** Starts a timer of [ms] (replacing any other). */
    @Synchronized
    fun start(context: Context, ms: Long, mode: Mode = Mode.Ring) {
        val app = context.applicationContext
        appContext = appContext ?: app
        stopSound()
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID)
        val clamped = ms.coerceAtLeast(1L)
        val s = State(total = clamped, endsAt = SystemClock.elapsedRealtime() + clamped, mode = mode)
        set(app, s)
        schedule(app, s.endsAt)
    }

    @Synchronized
    fun pause(context: Context) {
        val s = _state.value ?: return
        if (!s.running) return
        val app = context.applicationContext
        cancelAlarm(app)
        set(app, s.copy(pausedLeft = TimerRules.left(s, SystemClock.elapsedRealtime())))
    }

    @Synchronized
    fun resume(context: Context) {
        val s = _state.value ?: return
        if (!s.paused) return
        val app = context.applicationContext
        val next = s.copy(endsAt = SystemClock.elapsedRealtime() + s.pausedLeft, pausedLeft = -1L)
        set(app, next)
        schedule(app, next.endsAt)
    }

    /** One more minute: on a running or paused timer, or on one that's ringing (snooze-style). */
    @Synchronized
    fun addMinute(context: Context) = addMinutes(context, 1)

    /** Adds [minutes] to a running, paused, or ringing timer. */
    @Synchronized
    fun addMinutes(context: Context, minutes: Int) {
        val s = _state.value ?: return
        if (minutes <= 0) return
        val app = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        val next = TimerRules.plusMinutes(s, now, minutes)
        if (s.ringing) {
            // Snoozed: quiet again, and the "Timer done" notification goes with it.
            stopSound()
            app.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID)
        }
        set(app, next)
        if (next.running) schedule(app, next.endsAt)
    }

    /** Stops it: cancels a running timer, or silences one that's ringing. */
    @Synchronized
    fun cancel(context: Context) {
        val app = context.applicationContext
        cancelAlarm(app)
        stopSound()
        _state.value = null
        clearSaved(app)
        app.getSystemService(NotificationManager::class.java)?.apply {
            cancel(NOTE_ID)
            cancel(NOTE_LIVE_ID)
        }
    }

    private fun set(c: Context, s: State) {
        _state.value = s
        val wallEnd = if (s.running) System.currentTimeMillis() + (s.endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L) else 0L
        prefs(c).edit {
            putLong(PREF_TOTAL, s.total)
            putLong(PREF_LEFT, if (s.paused) s.pausedLeft else -1L)
            putLong(PREF_ELAPSED_END, if (s.running) s.endsAt else 0L)
            putInt(PREF_BOOT, bootCount(c))
            // Reboot and legacy records use the wall clock because elapsed time resets on boot.
            putLong(PREF_END, wallEnd)
            putString(PREF_MODE, s.mode.key)
            putBoolean(PREF_RINGING, s.ringing)
        }
        notifyLive(c, s, wallEnd)
    }

    private fun clearSaved(c: Context) = prefs(c).edit {
        remove(PREF_TOTAL)
        remove(PREF_LEFT)
        remove(PREF_END)
        remove(PREF_ELAPSED_END)
        remove(PREF_BOOT)
        remove(PREF_MODE)
        remove(PREF_RINGING)
    }

    private fun bootCount(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun firePending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 7_302, Intent(c, TimerReceiver::class.java).setAction(ACTION_FIRE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    private fun openPhonePending(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 7_308,
        Intent(c, me.kavishdevar.librepods.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .putExtra(me.kavishdevar.librepods.presentation.navigation.AppLinks.EXTRA, me.kavishdevar.librepods.presentation.navigation.AppLinks.PHONE_TAB),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * On time even with the screen off: an exact alarm when Android allows pro one (always in the
     * GitHub build, which declares the alarm-clock permission), otherwise the closest Android
     * allows, which can be a little late in deep sleep.
     */
    private fun schedule(c: Context, endsAt: Long) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = firePending(c)
        try {
            if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, endsAt, pi)
            else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, endsAt, pi)
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm refused, using an inexact one", e)
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, endsAt, pi)
        }
        // While pro is running anyway, a plain timer catches the end on the dot too.
        main.removeCallbacks(onTime)
        main.postDelayed(onTime, (endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
    }

    private val onTime = Runnable { appContext?.let { fired(it) } }

    private fun cancelAlarm(c: Context) {
        main.removeCallbacks(onTime)
        runCatching { c.getSystemService(AlarmManager::class.java)?.cancel(firePending(c)) }
    }

    /** The end came (from the alarm or the in-app timer, whichever is first; the second does nothing). */
    @Synchronized
    internal fun fired(context: Context) {
        val app = context.applicationContext
        appContext = appContext ?: app
        // Android may have closed pro and woken it only for this alarm: read the timer back first
        // (calling attach here would do nothing, since the context is already set).
        if (_state.value == null) restore(app)
        val s = _state.value ?: return
        if (s.ringing || !s.running) return
        if (TimerRules.left(s, SystemClock.elapsedRealtime()) > 0L) {
            // Woken early (an inexact alarm, a clock change): wait for the real end.
            schedule(app, s.endsAt)
            return
        }
        cancelAlarm(app)
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTE_LIVE_ID)
        if (s.mode == Mode.PauseMedia) {
            val paused = NowPlaying.pauseActiveMedia(app)
            _state.value = null
            clearSaved(app)
            notifySleepDone(app, paused)
            return
        }
        val ringingState = s.copy(ringing = true)
        _state.value = ringingState
        // Keep ringing state saved until Stop or timeout so "+1 min" survives process restart.
        prefs(app).edit {
            putLong(PREF_TOTAL, s.total)
            putLong(PREF_END, System.currentTimeMillis())
            putLong(PREF_LEFT, -1L)
            putLong(PREF_ELAPSED_END, 0L)
            putString(PREF_MODE, s.mode.key)
            putBoolean(PREF_RINGING, true)
        }
        ring(app)
        notifyDone(app)
        GlintOverlays.showIsland(app, IslandEvent.TimerDone, expand = true)
        main.postDelayed(stopRinging, RING_MAX_MS)
    }

    private fun ring(c: Context) {
        stopSound()
        // Keep the CPU awake during alarm ringing so screen-off playback does not stall on Doze.
        wakeLock = runCatching {
            c.getSystemService(android.os.PowerManager::class.java)
                ?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "pro:timer_ring")
                ?.apply { acquire(RING_MAX_MS + 5_000L) }
        }.getOrNull()
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        runCatching {
            val am = c.getSystemService(android.media.AudioManager::class.java)
            val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .build()
            audioFocusRequest = req
            am?.requestAudioFocus(req)
        }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = if (uri != null) runCatching {
            MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(c, uri)
                isLooping = true
                prepare()
                start()
            }
        }.onFailure { Log.w(TAG, "Couldn't play the alarm sound", it) }.getOrNull() else null
        runCatching {
            val vibAttrs = android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_ALARM)
            c.getSystemService(VibratorManager::class.java)?.defaultVibrator
                ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 450, 350, 450, 900), 0), vibAttrs)
        }
    }

    private val stopRinging = Runnable { if (_state.value?.ringing == true) appContext?.let { cancel(it) } }

    private fun stopSound() {
        main.removeCallbacks(stopRinging)
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        audioFocusRequest?.let { req ->
            appContext?.let { c ->
                runCatching { c.getSystemService(android.media.AudioManager::class.java)?.abandonAudioFocusRequest(req) }
            }
        }
        audioFocusRequest = null
        wakeLock?.let { wl -> runCatching { if (wl.isHeld) wl.release() } }
        wakeLock = null
        appContext?.let { c -> runCatching { c.getSystemService(VibratorManager::class.java)?.defaultVibrator?.cancel() } }
    }

    /**
     * Silent ongoing countdown notification while a timer runs or sits paused. Android ticks the
     * chronometer itself with zero wakeups inside pro, and promotes it to a status-bar chip and
     * Samsung One UI 9 Now Bar on Android 16+ (requires IMPORTANCE_DEFAULT or higher; sound and
     * vibration stay off on the channel so it never buzzes).
     */
    private fun notifyLive(c: Context, s: State, wallEndOverride: Long = 0L) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (s.ringing) { nm.cancel(NOTE_LIVE_ID); return }
        runCatching { nm.deleteNotificationChannel(LEGACY_LIVE_CHANNEL) }
        nm.createNotificationChannel(NotificationChannel(LIVE_CHANNEL, "Active timer", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Live countdown in the status bar and Now Bar while a pro timer is running"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        fun actionIntent(req: Int, action: String) = PendingIntent.getBroadcast(
            c, req, Intent(c, TimerReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val totalLabel = TimerRules.format(s.total)
        val isSleep = s.mode == Mode.PauseMedia
        val wallEnd = if (wallEndOverride > 0L) wallEndOverride
            else System.currentTimeMillis() + (s.endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val builder = NotificationCompat.Builder(c, LIVE_CHANNEL)
            .setSmallIcon(R.drawable.airpods)
            .setContentIntent(openPhonePending(c))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setRequestPromotedOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (s.running) {
            builder
                .setContentTitle(if (isSleep) "Sleep timer · $totalLabel" else "Timer · $totalLabel")
                .setContentText(if (isSleep) "Pauses media when done" else "Counting down")
                .setWhen(wallEnd)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .addAction(0, "Pause", actionIntent(7_305, ACTION_PAUSE_RESUME))
        } else {
            val leftLabel = TimerRules.format(s.pausedLeft)
            builder
                .setContentTitle(if (isSleep) "Sleep timer paused" else "Timer paused")
                .setContentText("$leftLabel left of $totalLabel")
                .setShortCriticalText("Paused")
                .setShowWhen(false)
                .setUsesChronometer(false)
                .addAction(0, "Resume", actionIntent(7_305, ACTION_PAUSE_RESUME))
        }
        builder
            .addAction(0, "+1 min", actionIntent(7_306, ACTION_PLUS_ONE))
            .addAction(0, "Cancel", actionIntent(7_307, ACTION_CANCEL))
        runCatching { nm.notify(NOTE_LIVE_ID, builder.build()) }.onFailure { Log.w(TAG, "Couldn't post live timer notification", it) }
    }

    private fun notifySleepDone(c: Context, pausedMedia: Boolean) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(LIVE_CHANNEL, "Active timer", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Live countdown in the status bar and Now Bar while a pro timer is running"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        val note = NotificationCompat.Builder(c, LIVE_CHANNEL)
            .setSmallIcon(R.drawable.airpods)
            .setContentTitle("Sleep timer finished")
            .setContentText(if (pausedMedia) "Paused your media" else "Timer ended quietly")
            .setContentIntent(openPhonePending(c))
            .setSilent(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        runCatching { nm.notify(NOTE_ID, note) }.onFailure { Log.w(TAG, "Couldn't post sleep timer notice", it) }
    }

    private fun notifyDone(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Timer", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When a timer started from pro ends"
            setSound(null, null)
        })
        val stop = PendingIntent.getBroadcast(
            c, 7_303, Intent(c, TimerReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val plusOne = PendingIntent.getBroadcast(
            c, 7_309, Intent(c, TimerReceiver::class.java).setAction(ACTION_PLUS_ONE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val note = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.airpods)
            .setContentTitle("Timer done")
            .setContentText("Tap Stop to silence it")
            .setContentIntent(openPhonePending(c))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setDeleteIntent(stop)
            .addAction(0, "Stop", stop)
            .addAction(0, "+1 min", plusOne)
            .build()
        runCatching { nm.notify(NOTE_ID, note) }.onFailure { Log.w(TAG, "Couldn't post the timer notification", it) }
    }

    // ---- Screenshots and tests ----

    internal fun preview(s: State?) { _state.value = s }

    /** Tests only: forget everything in memory, as if Android had closed pro (what's saved stays). */
    internal fun forgetForTest() {
        main.removeCallbacks(onTime)
        stopSound()
        _state.value = null
        appContext = null
    }
}

/** Gets the timer's alarm and notification buttons, even when pro isn't running. */
class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            IslandTimer.ACTION_FIRE -> IslandTimer.fired(context)
            IslandTimer.ACTION_STOP -> {
                IslandTimer.attach(context)
                if (IslandTimer.state.value?.ringing == true) IslandTimer.cancel(context)
                else context.getSystemService(NotificationManager::class.java)?.cancel(IslandTimer.NOTE_ID)
            }
            IslandTimer.ACTION_PAUSE_RESUME -> {
                IslandTimer.attach(context)
                val s = IslandTimer.state.value ?: return
                if (s.running) IslandTimer.pause(context) else if (s.paused) IslandTimer.resume(context)
            }
            IslandTimer.ACTION_PLUS_ONE -> {
                IslandTimer.attach(context)
                IslandTimer.addMinute(context)
            }
            IslandTimer.ACTION_CANCEL -> {
                IslandTimer.attach(context)
                IslandTimer.cancel(context)
            }
        }
    }
}

/** The pure arithmetic of [IslandTimer], unit-tested without a phone. */
object TimerRules {
    /** Lengths offered on the Phone tab, in minutes. */
    val PRESETS = listOf(1, 3, 5, 10, 15, 30)

    /** What's left at [now] (elapsedRealtime), never below zero. */
    fun left(s: IslandTimer.State, now: Long): Long = when {
        s.ringing -> 0L
        s.paused -> s.pausedLeft
        else -> (s.endsAt - now).coerceAtLeast(0L)
    }

    /** How far through it is, 0 at the start to 1 at the end (the countdown ring). */
    fun progress(s: IslandTimer.State, now: Long): Float =
        if (s.total <= 0L) 1f else (1f - left(s, now).toFloat() / s.total).coerceIn(0f, 1f)

    /** "4:05", "59", "1:02:03": minutes and seconds (hours when there are any), rounded up so it never shows 0:00 early. */
    fun format(ms: Long): String {
        val total = ((ms + 999L) / 1000L).coerceAtLeast(0L)
        val h = total / 3600; val m = (total % 3600) / 60; val sec = total % 60
        return if (h > 0) "%d:%02d:%02d".format(java.util.Locale.ROOT, h, m, sec) else "%d:%02d".format(java.util.Locale.ROOT, m, sec)
    }

    /** The short form for the tiny ring: whole minutes left ("5"), or seconds in the last minute ("42"). */
    fun short(ms: Long): String {
        val sec = ((ms + 999L) / 1000L).coerceAtLeast(0L)
        return if (sec >= 60) "${(sec + 59) / 60}" else "$sec"
    }

    /** One more minute. A ringing timer starts again with one minute to go. */
    fun plusMinute(s: IslandTimer.State, now: Long): IslandTimer.State = plusMinutes(s, now, 1)

    /** Adds [minutes] to a running, paused, or ringing timer. */
    fun plusMinutes(s: IslandTimer.State, now: Long, minutes: Int): IslandTimer.State {
        val add = minutes.coerceAtLeast(1) * 60_000L
        return when {
            s.ringing -> IslandTimer.State(total = add, endsAt = now + add, mode = s.mode)
            s.paused -> s.copy(pausedLeft = s.pausedLeft + add, total = s.total + add)
            else -> s.copy(endsAt = maxOf(s.endsAt, now) + add, total = s.total + add)
        }
    }

    /** A timer that ended this recently while pro wasn't running still rings (the alarm woke pro for it). */
    const val LATE_RING_MS = 60_000L

    /**
     * A timer saved before pro restarted: still running if its wall-clock end is ahead, paused if it
     * was paused, due now if it ended within [LATE_RING_MS] (Android's alarm starting pro for it lands
     * right at or just after the end), otherwise gone (a timer missed long ago isn't rung late).
     */
    fun restore(
        total: Long,
        wallEnd: Long,
        pausedLeft: Long,
        wallNow: Long,
        elapsedNow: Long,
        mode: IslandTimer.Mode = IslandTimer.Mode.Ring,
    ): IslandTimer.State? = when {
        total <= 0L -> null
        pausedLeft >= 0L -> IslandTimer.State(total = total, pausedLeft = pausedLeft, mode = mode)
        wallEnd > 0L && wallEnd > wallNow - LATE_RING_MS -> IslandTimer.State(
            total = total,
            endsAt = elapsedNow + (wallEnd - wallNow).coerceAtLeast(0L),
            mode = mode,
        )
        else -> null
    }
}
