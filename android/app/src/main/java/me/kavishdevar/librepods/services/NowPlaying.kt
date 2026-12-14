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

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.scale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What's playing, and play/pause for the island.
 *
 * Two levels, so the island works with any music app (Spotify included):
 * - **Always:** playing or paused (Android's "is music active"), and the play and pause
 *   media buttons Android routes to the app that last played, the same way a headset button
 *   works. No permission needed.
 * - **With Notification access** (optional, Settings > Island > Show song names): Android
 *   shares the music app's media session, so Glint shows the song, artist and cover, and
 *   uses the app's own controls. Glint reads nothing else from notifications.
 */
object NowPlaying {
    @Immutable
    data class Track(
        val playing: Boolean = false,
        val title: String? = null,
        val artist: String? = null,
        val app: String? = null,
        /** The music app's package, when its session is shared (Notification access). */
        val pkg: String? = null,
        val art: ImageBitmap? = null,
        /** The app's own icon: stands in for the cover when there's no picture. */
        val icon: ImageBitmap? = null,
        /** True when the details come from the music app itself (Notification access). */
        val fromSession: Boolean = false,
        /** Song length, 0 when the app doesn't say (or without Notification access). */
        val durationMs: Long = 0L,
        /** Position at [positionAtMs] (elapsedRealtime), moving at [speed] while playing. */
        val positionMs: Long = 0L,
        val positionAtMs: Long = 0L,
        val speed: Float = 1f,
        /** The music app lets others move to a point in the song (the song bar can be dragged). */
        val canSeek: Boolean = false,
    ) {
        /** How far through the song, 0..1, at [nowElapsed]; null when unknown. */
        fun progress(nowElapsed: Long): Float? {
            val at = positionAt(nowElapsed) ?: return null
            return (at.toFloat() / durationMs).coerceIn(0f, 1f)
        }

        /** Where in the song, in milliseconds, at [nowElapsed]; null when unknown. */
        fun positionAt(nowElapsed: Long): Long? {
            if (durationMs <= 0L || positionAtMs <= 0L) return null
            val moved = if (playing) ((nowElapsed - positionAtMs) * speed).toLong().coerceAtLeast(0L) else 0L
            return (positionMs + moved).coerceIn(0L, durationMs)
        }
    }

    /** A time in a song the way music players write it: "0:07", "3:42", "1:02:09". */
    fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0L) / 1000L)
        val h = total / 3600L
        val m = (total % 3600L) / 60L
        val sec = total % 60L
        return if (h > 0L) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    private const val TAG = "NowPlaying"
    private val main = Handler(Looper.getMainLooper())
    private val memory = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Main-thread only: don't queue the same icon for every playback progress update. */
    private val pendingIcons = mutableSetOf<String>()
    private val _state = MutableStateFlow(Track())
    val state: StateFlow<Track> = _state.asStateFlow()

    /** When Glint itself last pressed play or pause (so the island doesn't announce it). */
    @Volatile var lastOwnActionAt = 0L
        private set

    fun markOwnAction() {
        lastOwnActionAt = SystemClock.elapsedRealtime()
    }

    private var appContext: Context? = null
    private var sessions: MediaSessionManager? = null
    @Volatile private var current: MediaController? = null
    private var listening = false

    fun hasAccess(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    private fun listener(context: Context) = ComponentName(context, MediaAccessService::class.java)

    /** Starts following the music app's session when access is granted (safe to call often). */
    fun attach(context: Context) = main.post {
        val app = context.applicationContext
        appContext = app
        if (!IslandPrefs.songNames(IslandPrefs.prefs(app)) || !hasAccess(app)) { detachNow(); return@post }
        if (listening) { pick(); return@post }
        try {
            val msm = app.getSystemService(MediaSessionManager::class.java) ?: return@post
            msm.addOnActiveSessionsChangedListener(sessionsChanged, listener(app), main)
            sessions = msm
            listening = true
            pick()
        } catch (e: SecurityException) {
            // Access was turned off between the check and the call.
            Log.w(TAG, "No media session access: ${e.message}")
            detachNow()
        }
    }

    fun detach() = main.post { detachNow() }

    private fun detachNow() {
        if (listening) try { sessions?.removeOnActiveSessionsChangedListener(sessionsChanged) } catch (_: Exception) {}
        listening = false
        sessions = null
        current?.unregisterCallback(callback)
        current = null
        val ctx = appContext
        _state.value = Track(playing = ctx?.let { audioActive(it) } ?: _state.value.playing)
    }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { pick() }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = pick()
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            // Metadata belongs to the current session; don't re-query every session in Android.
            val ctx = appContext
            val controller = current
            if (ctx != null && controller != null) publish(ctx, controller) else pick()
        }
        override fun onSessionDestroyed() = pick()
    }

    /** Follows the session that's playing, or else the most important one (index 0). */
    private fun pick() {
        val ctx = appContext ?: return
        val list = try {
            sessions?.getActiveSessions(listener(ctx)).orEmpty()
        } catch (e: SecurityException) {
            detachNow(); return
        }
        val chosen = list.firstOrNull {
            val state = it.playbackState?.state
            state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
        } ?: list.firstOrNull()
        if (chosen?.sessionToken != current?.sessionToken) {
            current?.unregisterCallback(callback)
            current = chosen
            chosen?.registerCallback(callback, main)
        }
        publish(ctx, chosen)
    }

    private fun publish(context: Context, c: MediaController?) {
        if (c == null) {
            _state.value = Track(playing = audioActive(context))
            return
        }
        val md = c.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() }
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.takeIf { it.isNotBlank() }
        val old = _state.value
        val sameSong = old.pkg == c.packageName && old.title == title && old.artist == artist && old.fromSession
        val art = if (sameSong && old.art != null) old.art else artwork(md)
        val ps = c.playbackState
        val cachedApp = SoundSource.cachedInfo(c.packageName)
        val fastAppName = knownApps[c.packageName] ?: cachedApp?.label
        val needsAsyncInfo = cachedApp == null
        _state.value = Track(
            playing = ps?.state.let { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING },
            title = title,
            artist = artist,
            app = fastAppName,
            pkg = c.packageName,
            art = art,
            // The app's icon and label if ready; otherwise looked up off the main thread and added after.
            icon = cachedApp?.icon ?: if (needsAsyncInfo) iconLater(context, c.packageName) else null,
            fromSession = true,
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L,
            positionMs = ps?.position?.takeIf { it >= 0L } ?: 0L,
            positionAtMs = ps?.lastPositionUpdateTime?.takeIf { it > 0L } ?: 0L,
            speed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            canSeek = ps != null && (ps.actions and PlaybackState.ACTION_SEEK_TO) != 0L,
        )
    }

    /** Looks [pkg]'s icon and label up in the background and adds them to the track if it's still that app's. */
    private fun iconLater(context: Context, pkg: String): ImageBitmap? {
        if (!pendingIcons.add(pkg)) return null
        val appCtx = context.applicationContext
        memory.execute {
            val info = SoundSource.appInfo(appCtx, pkg)
            main.post {
                pendingIcons.remove(pkg)
                val cur = _state.value
                if (cur.pkg == pkg) {
                    val newIcon = cur.icon ?: info.icon
                    val newApp = cur.app ?: info.label
                    if (newIcon != cur.icon || newApp != cur.app) {
                        _state.value = cur.copy(icon = newIcon, app = newApp)
                    }
                }
            }
        }
        return null
    }

    /** Cover art, shrunk to fit within a 192x192 box so extreme portrait or wide bitmaps never blow up memory. */
    private fun artwork(md: MediaMetadata?): ImageBitmap? {
        val bmp: Bitmap = md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: return null
        if (bmp.width <= 0 || bmp.height <= 0) return null
        return try {
            // Big enough to stay sharp as the opened island's cover (54 dp), small enough to hold.
            val side = 192
            val maxDim = maxOf(bmp.width, bmp.height)
            val small = if (maxDim > side) {
                val scale = side.toFloat() / maxDim.toFloat()
                val w = (bmp.width * scale).toInt().coerceIn(1, side)
                val h = (bmp.height * scale).toInt().coerceIn(1, side)
                bmp.scale(w, h)
            } else bmp
            small.asImageBitmap()
        } catch (_: Exception) { null }
    }

    /** Called by the playback watcher whenever audio starts or stops (any app). */
    fun audioChanged(active: Boolean) = main.post {
        if (current != null) return@post // the music app's own state is more precise
        if (_state.value.playing != active) _state.value = _state.value.copy(playing = active)
    }

    /**
     * The app whose session is playing right now. The media callback already published this
     * snapshot; asking the controller here would make every sound callback call another process.
     */
    internal fun playingSessionPackage(): String? = _state.value.takeIf {
        it.fromSession && it.playing
    }?.pkg

    private fun audioActive(context: Context): Boolean =
        try { context.getSystemService(AudioManager::class.java).isMusicActive } catch (_: Exception) { false }

    /** Sets what's shown, for screenshots and Glint Lab only. */
    internal fun preview(track: Track) { _state.value = track }

    // ---- Controls ----

    /**
     * Wakes the last active music session directly when Notification access is available,
     * making auto-resume instant even after the music app has been paused for 15+ minutes.
     */
    fun resumeSessionIfAvailable(): Boolean {
        val controller = current ?: return false
        val state = controller.playbackState?.state
        if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING) return true
        lastOwnActionAt = SystemClock.elapsedRealtime()
        return runCatching {
            controller.transportControls.play()
            _state.value = _state.value.copy(playing = true)
            true
        }.getOrDefault(false)
    }

    /**
     * Pauses whatever is currently playing (for the Sleep / Stop-media timer) and marks the pause
     * as the user's choice so ear detection won't undo it later. Returns true if media was active.
     */
    fun pauseActiveMedia(context: Context): Boolean {
        val controller = current
        val sessionPlaying = controller?.playbackState?.state.let {
            it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING
        }
        val active = sessionPlaying || _state.value.playing || audioActive(context)
        if (!active) return false
        lastOwnActionAt = SystemClock.elapsedRealtime()
        me.kavishdevar.librepods.utils.MediaController.userPlayback(play = false)
        val pausedDirect = controller?.let { c ->
            runCatching { c.transportControls.pause(); true }.getOrDefault(false)
        } ?: false
        if (!pausedDirect) {
            key(context, KeyEvent.KEYCODE_MEDIA_PAUSE)
        }
        _state.value = _state.value.copy(playing = false)
        return true
    }

    fun playPause(context: Context) {
        val playing = _state.value.playing
        lastOwnActionAt = SystemClock.elapsedRealtime()
        me.kavishdevar.librepods.utils.MediaController.userPlayback(play = !playing)
        val t = current?.transportControls
        if (t != null) {
            if (playing) t.pause() else t.play()
        } else {
            key(context, if (playing) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        // Show the change straight away; the real state follows within a moment.
        _state.value = _state.value.copy(playing = !playing)
        val appCtx = context.applicationContext
        main.postDelayed({ if (current == null) _state.value = _state.value.copy(playing = audioActive(appCtx)) }, 900)
    }

    /**
     * Next or previous song, from the mini island's swipe. Uses the music app's own controls
     * when Notification access is on, otherwise the same media keys a headset sends.
     */
    fun skip(context: Context, next: Boolean) {
        lastOwnActionAt = SystemClock.elapsedRealtime()
        val t = current?.transportControls
        if (t != null) {
            if (next) t.skipToNext() else t.skipToPrevious()
        } else {
            key(context, if (next) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
    }

    /**
     * Moves the song to [fraction] (0..1) of the way through, from the opened island's song bar.
     * Only when the music app allows it ([Track.canSeek]); shows the new place straight away.
     */
    fun seekTo(fraction: Float) {
        val t = _state.value
        if (!t.canSeek || t.durationMs <= 0L) return
        val ms = (fraction.coerceIn(0f, 1f) * t.durationMs).toLong()
        lastOwnActionAt = SystemClock.elapsedRealtime()
        current?.transportControls?.seekTo(ms) ?: return
        _state.value = t.copy(positionMs = ms, positionAtMs = SystemClock.elapsedRealtime())
    }

    private fun key(context: Context, code: Int) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    // ---- Helpers ----

    private val knownApps = mapOf(
        "com.spotify.music" to "Spotify",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.google.android.youtube" to "YouTube",
        "com.apple.android.music" to "Apple Music",
        "com.amazon.mp3" to "Amazon Music",
        "com.soundcloud.android" to "SoundCloud",
        "deezer.android.app" to "Deezer",
        "com.aspiro.tidal" to "TIDAL",
        "com.pandora.android" to "Pandora",
        "com.sec.android.app.music" to "Samsung Music",
        "com.audible.application" to "Audible",
        "au.com.shiftyjelly.pocketcasts" to "Pocket Casts",
        "com.google.android.apps.podcasts" to "Podcasts",
        "com.netflix.mediaclient" to "Netflix",
    )

    internal fun appName(context: Context, pkg: String?): String? {
        if (pkg == null) return null
        knownApps[pkg]?.let { return it }
        return try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { null }
    }

    /** The system page where Glint can be given Notification access. */
    fun accessSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener(context).flattenToString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Glint's App info page, where "Allow restricted settings" lives for sideloaded apps. */
    fun appInfoIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The two-line description of a track for the island. */
    internal fun words(t: Track, deviceName: String? = null): Pair<String, String> {
        val title = t.title ?: if (t.playing) "Now playing" else "Paused"
        val playingOn = deviceName?.takeIf { it.isNotBlank() }?.let { "On $it" } ?: "On your AirPods"
        val sub = listOfNotNull(t.artist, t.app).distinct().joinToString(" · ").ifBlank {
            if (t.title == null) (if (t.playing) playingOn else "Tap play to continue") else ""
        }
        return title to sub
    }
}

/** Grants access to music sessions and controls; other notifications are not read or attributed. */
class MediaAccessService : NotificationListenerService() {
    override fun onListenerConnected() {
        NowPlaying.attach(this)
    }

    override fun onListenerDisconnected() {
        NowPlaying.detach()
    }
}
