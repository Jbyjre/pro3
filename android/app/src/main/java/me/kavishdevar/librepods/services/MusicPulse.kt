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

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.hypot
import kotlin.math.ln

/**
 * How loud the music is right now in four bands (bass to treble), for the sound bars. Listens
 * to what the phone is playing (Android's Visualizer on the whole output, the same thing music
 * visualiser apps use), so the bars follow any app's music, whatever plays it and whatever the
 * volume. Needs the microphone permission (Android asks for it to protect what's playing; pro
 * never records anything). Without it, or on a phone that refuses, [live] stays false and the
 * bars fall back to their own gentle motion.
 */
object MusicPulse {
    /** What [levels] holds: the four bars left to right, then the kick (see [PulseShaper]). */
    const val BANDS = PulseShaper.SIZE
    /** The kick's place in [levels] (the cover glows with it). */
    const val KICK = PulseShaper.KICK
    /** The plain loudness bands of [levels] (kept for the tests and as a reference). */
    private const val RAW = 4

    /** 0..1 per bar, then the kick, about 20 times a second, shaped by [PulseShaper]. */
    private val _levels = MutableStateFlow(FloatArray(BANDS))
    val levels: StateFlow<FloatArray> = _levels

    /**
     * True while real sound is coming in. Some phones hand over silence instead of refusing
     * (for example while pro is in the background): after a few seconds of nothing, this goes
     * false so the bars fall back to their own motion rather than lying flat under music.
     */
    private val _live = MutableStateFlow(false)
    val live: StateFlow<Boolean> = _live

    // The Visualizer is created and reports on its own thread: creating it asks Android's audio
    // system (which can be slow when it is busy) and it reports about 20 times a second. Doing
    // that on the main thread could freeze the app.
    private val thread by lazy { android.os.HandlerThread("pro-pulse").apply { start() } }
    private val handler by lazy { android.os.Handler(thread.looper) }

    private var visualizer: Visualizer? = null   // only touched on the pulse thread
    private val users = java.util.concurrent.atomic.AtomicInteger(0)
    private val shaper = PulseShaper()   // only touched on the pulse thread
    private var heardAt = 0L
    private var openedAt = 0L
    private const val SILENT_MS = 4_000L

    fun allowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Starts listening (counted: every [acquire] needs a [release]). Call on the main thread. */
    fun acquire(context: Context) {
        users.incrementAndGet()
        val app = context.applicationContext
        handler.post { if (users.get() > 0 && visualizer == null) open(app) }
    }

    fun release() {
        val remaining = users.updateAndGet { (it - 1).coerceAtLeast(0) }
        if (remaining == 0) handler.post { if (users.get() == 0) close() }
    }

    /** Permission just granted: try again for whoever is waiting. */
    fun retry(context: Context) {
        if (users.get() <= 0) return
        val app = context.applicationContext
        handler.post { if (users.get() > 0 && visualizer == null) open(app) }
    }

    private fun open(context: Context) {
        if (!allowed(context)) return
        openedAt = android.os.SystemClock.elapsedRealtime()
        visualizer = try {
            Visualizer(0).apply {
                enabled = false
                val range = Visualizer.getCaptureSizeRange()
                // 1024 samples gives ~47 Hz/bin at 48 kHz (3 real bins for kick drum instead of 1).
                captureSize = 1024.coerceIn(range[0], range[1])
                scalingMode = Visualizer.SCALING_MODE_NORMALIZED
                // Android's most (20 a second on most phones), half that when the phone is saving.
                val rate = PowerPlan.listenRateMilliHz(PowerPlan.level.value, Visualizer.getMaxCaptureRate())
                val rateHz = (rate / 1000f).coerceIn(5f, 30f)
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (fft == null) return
                        val l = shaper.frame(fft, samplingRate, rateHz)
                        _levels.value = l
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (l.any { it > 0f }) {
                            heardAt = now
                            _live.value = true
                        } else {
                            val silentSince = if (heardAt > 0L) heardAt else openedAt
                            if (now - silentSince >= SILENT_MS) {
                                _live.value = false
                                // Samsung Dolby/offload hands back all-zero frames; stop burning DSP
                                // callbacks until the next expand/re-acquire.
                                runCatching { v?.enabled = false }
                            }
                        }
                    }
                }, rate, false, true)
                enabled = true
            }
        } catch (e: Throwable) {
            // Some phones refuse the whole-output visualiser (or another app holds it).
            Log.w("MusicPulse", "Visualizer unavailable", e)
            null
        }
    }

    /**
     * The battery plan changed: listen again at its pace. The bars carry on meanwhile (what was
     * heard stays, no flash back to the wiggle). Call on the main thread.
     */
    fun replan(context: Context) {
        if (users.get() <= 0) return
        val app = context.applicationContext
        handler.post {
            if (users.get() <= 0 || visualizer == null) return@post
            runCatching { visualizer?.enabled = false }
            runCatching { visualizer?.release() }
            visualizer = null
            open(app)
        }
    }

    private fun close() {
        runCatching { visualizer?.enabled = false }
        runCatching { visualizer?.release() }
        visualizer = null
        _live.value = false
        heardAt = 0L
        openedAt = 0L
        _levels.value = FloatArray(BANDS)
        shaper.reset()
    }

    /** Band edges in Hz: bass, low mids, high mids, treble. */
    private val EDGES = floatArrayOf(40f, 160f, 600f, 2_400f, 9_000f)

    /**
     * Turns one FFT capture (Android's layout: real DC, real Nyquist, then real/imaginary pairs)
     * at [samplingRateMilliHz] into four 0..1 levels. Each band is measured against its own
     * recent loudest moment ([peaks], updated in place, slowly forgetting), so quiet songs move
     * the bars as much as loud ones, and silence is flat.
     */
    internal fun levels(fft: ByteArray, samplingRateMilliHz: Int, peaks: FloatArray): FloatArray {
        val bins = fft.size / 2
        val out = FloatArray(RAW)
        if (bins < 2 || samplingRateMilliHz <= 0) return out
        val nyquist = samplingRateMilliHz / 1000f / 2f
        val hzPerBin = nyquist / bins
        var next = 1
        for (b in 0 until RAW) {
            val from = maxOf(next, (EDGES[b] / hzPerBin).toInt()).coerceIn(1, bins - 1)
            val to = (EDGES[b + 1] / hzPerBin).toInt().coerceIn(from + 1, bins)
            next = to
            var sum = 0f
            for (k in from until to) {
                val re = fft[2 * k].toFloat()
                val im = if (2 * k + 1 < fft.size) fft[2 * k + 1].toFloat() else 0f
                sum += hypot(re, im)
            }
            val energy = ln(1f + sum / (to - from))
            peaks[b] = maxOf(energy, peaks[b] * 0.992f, 0.6f)
            out[b] = if (energy < 0.25f) 0f else (energy / peaks[b]).coerceIn(0f, 1f)
        }
        return out
    }
}
