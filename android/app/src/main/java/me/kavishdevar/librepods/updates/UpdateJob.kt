package me.kavishdevar.librepods.updates

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.*
import me.kavishdevar.librepods.breathing.BreathInteraction

/** Android schedules this sparse job; no resident updater service, timer or wake lock. */
class UpdateJob : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val network = params.network ?: return false
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val open = { url: String ->
            check(connectivity.getNetworkCapabilities(network)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true) {
                "Automatic updates will resume on an unmetered connection."
            }
            network.openConnection(URL(url)) as HttpURLConnection
        }
        work = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (Updater.check(this@UpdateJob, open).isFailure) return@launch
                if (Updater.state.value.available && !Updater.state.value.ready && Updater.prefs(this@UpdateJob).getBoolean("download", true)) Updater.download(this@UpdateJob, open)
                val audio = getSystemService(AudioManager::class.java)
                if (Updater.state.value.ready) {
                    // Only start an install nobody is there to confirm when Android will really do it silently.
                    // Otherwise it would wait for a tap, go stale, and fail: tell you instead, and one tap installs.
                    val silently = Updater.prefs(this@UpdateJob).getBoolean("install", false) && UpdateInstaller.canInstallSilently(this@UpdateJob)
                    val local = me.kavishdevar.librepods.services.HeartLocal.status.value
                    val now = System.currentTimeMillis()
                    val jwrActive = local.running && local.lastAskMs > 0L && (now - local.lastAskMs) in 0 until 2 * 60_000L
                    val safeNow = canInstallSilentlyNow(
                        interactive = getSystemService(PowerManager::class.java).isInteractive,
                        breathActive = BreathInteraction.active,
                        musicActive = audio.isMusicActive,
                        audioMode = audio.mode,
                        timerActive = me.kavishdevar.librepods.services.IslandTimer.state.value != null,
                        heartLocalActive = jwrActive,
                        recording = me.kavishdevar.librepods.audio.AirPodsRecorder.state.value.recording ||
                            me.kavishdevar.librepods.flow.dictation.service.FlowDictationService.isRecording(this@UpdateJob),
                    )
                    if (!silently) UpdateNotice.readyToTap(this@UpdateJob)
                    else if (safeNow) UpdateInstaller.install(this@UpdateJob, automatic = true)
                    else UpdateNotice.readyToTap(this@UpdateJob)
                }
            } finally { if (isActive) jobFinished(params, false) }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return true }
    companion object {
        /** True only when restarting pro for a silent update will not interrupt any active user session. */
        fun canInstallSilentlyNow(
            interactive: Boolean,
            breathActive: Boolean,
            musicActive: Boolean,
            audioMode: Int,
            timerActive: Boolean,
            heartLocalActive: Boolean,
            recording: Boolean,
        ): Boolean = !interactive && !breathActive && !musicActive && audioMode == AudioManager.MODE_NORMAL &&
            !timerActive && !heartLocalActive && !recording

        fun schedule(c: Context) {
            val scheduler = c.getSystemService(JobScheduler::class.java)
            if (!Updater.prefs(c).getBoolean("checks", true)) { scheduler.cancel(7181); return }
            val desired = JobInfo.Builder(7181, ComponentName(c, UpdateJob::class.java))
                .setPeriodic(12 * 60 * 60_000L).setPersisted(true)
                .setRequiresDeviceIdle(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setRequiresBatteryNotLow(true).build()
            // A job already waiting keeps its old rules forever, so it is replaced once whenever SPEC changes.
            val prefs = Updater.prefs(c)
            if (scheduler.getPendingJob(7181) != null && prefs.getInt("job_spec", 0) == SPEC) return
            scheduler.schedule(desired)
            prefs.edit().putInt("job_spec", SPEC).apply()
        }
        /** Raise this whenever the job's rules above change. */
        private const val SPEC = 2
    }
}
