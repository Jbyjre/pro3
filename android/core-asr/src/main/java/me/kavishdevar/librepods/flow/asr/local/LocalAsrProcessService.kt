package me.kavishdevar.librepods.flow.asr.local

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import me.kavishdevar.librepods.flow.asr.engine.WavEncoding
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Isolated on-demand local ASR worker running in `android:process=":asr"`.
 *
 * Keeps ONNX model memory strictly outside the main `pro` process and unloads automatically after
 * [idleUnloadMs] so 8 GB devices retain comfortable RAM headroom for foreground apps.
 * Supports Binder-safe file-path passing for audio >128 KB, background pre-warming, and
 * generation-based skipping of stale chunk requests when a full-recording pass arrives.
 */
class LocalAsrProcessService : Service() {

    private lateinit var workerThread: HandlerThread
    private lateinit var workerHandler: Handler
    private lateinit var controlHandler: Handler
    private lateinit var incomingMessenger: Messenger

    private val latestGeneration = AtomicLong(0L)
    private var activeRuntime: LocalAsrRuntime? = null
    private var loadedModel: LocalModelKind? = null
    private var idleUnloadMs: Long = FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC * 1_000L

    private val idleUnloadRunnable = Runnable {
        Log.d(TAG, "Idle timeout reached — unloading local ASR runtime to reclaim :asr RAM")
        unloadModel()
        stopSelf()
    }

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("flow-asr-worker").apply { start() }
        workerHandler = object : Handler(workerThread.looper) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    MSG_TRANSCRIBE_CHUNK -> handleTranscribeChunk(msg)
                    MSG_PREWARM -> handlePrewarm(msg)
                    MSG_UNLOAD -> {
                        unloadModel()
                        reply(msg.replyTo, MSG_UNLOADED, Bundle())
                    }
                    MSG_STATUS -> {
                        val runtime = LocalRuntimeRegistry.currentRuntime()
                        val b = Bundle().apply {
                            putBoolean(KEY_RUNTIME_AVAILABLE, runtime.isAvailable)
                            putString(KEY_RUNTIME_NAME, runtime.runtimeName)
                            putString(KEY_LOADED_MODEL, loadedModel?.name)
                        }
                        reply(msg.replyTo, MSG_STATUS_REPLY, b)
                    }
                }
            }
        }
        // Lightweight non-blocking dispatcher so supersede flags take effect immediately even while
        // the serial worker thread is busy on an older chunk.
        controlHandler = object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                val copy = Message.obtain(null, msg.what).apply {
                    replyTo = msg.replyTo
                    data = Bundle(msg.data)
                }
                if (copy.what == MSG_TRANSCRIBE_CHUNK) {
                    val gen = if (copy.data.getBoolean(KEY_SUPERSEDE_QUEUED, false)) {
                        latestGeneration.incrementAndGet()
                    } else {
                        latestGeneration.get()
                    }
                    copy.data.putLong(KEY_GENERATION, gen)
                }
                workerHandler.sendMessage(copy)
            }
        }
        incomingMessenger = Messenger(controlHandler)
    }

    override fun onBind(intent: Intent?): IBinder = incomingMessenger.binder

    override fun onUnbind(intent: Intent?): Boolean {
        scheduleIdleUnload()
        return false
    }

    override fun onDestroy() {
        workerHandler.removeCallbacks(idleUnloadRunnable)
        unloadModel()
        workerThread.quitSafely()
        super.onDestroy()
    }

    private fun handlePrewarm(msg: Message) {
        workerHandler.removeCallbacks(idleUnloadRunnable)
        val data = msg.data
        val requestId = data.getLong(KEY_REQUEST_ID, 0L)
        val modelName = data.getString(KEY_MODEL) ?: LocalModelKind.COHERE_TRANSCRIBE_NANO.name
        val modelKind = runCatching { LocalModelKind.valueOf(modelName) }
            .getOrDefault(LocalModelKind.COHERE_TRANSCRIBE_NANO)
        val threads = data.getInt(KEY_THREADS, FlowSettings.EXYNOS_2500_RECOMMENDED_THREADS).coerceIn(2, 6)
        val idleSec = data.getInt(KEY_IDLE_UNLOAD_SEC, FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC).coerceIn(15, 600)
        idleUnloadMs = idleSec * 1_000L

        val manager = LocalModelManager(applicationContext)
        val runtime = activeRuntime ?: LocalRuntimeRegistry.currentRuntime()
        val ok = when {
            !runtime.isAvailable || !manager.isInstalled(modelKind) -> false
            loadedModel == modelKind && activeRuntime != null -> true
            else -> {
                unloadModel()
                if (runtime.load(modelKind, manager.modelFile(modelKind), threads)) {
                    activeRuntime = runtime
                    loadedModel = modelKind
                    true
                } else {
                    false
                }
            }
        }
        val replyBundle = Bundle().apply {
            putLong(KEY_REQUEST_ID, requestId)
            putBoolean(KEY_PREWARM_OK, ok)
        }
        reply(msg.replyTo, MSG_PREWARM_RESULT, replyBundle)
        scheduleIdleUnload()
    }

    private fun handleTranscribeChunk(msg: Message) {
        workerHandler.removeCallbacks(idleUnloadRunnable)
        val data = msg.data
        val requestId = data.getLong(KEY_REQUEST_ID, 0L)
        val deleteTemp = data.getBoolean(KEY_DELETE_TEMP_FILE, false)
        val filePath = data.getString(KEY_PCM_FILE_PATH)
        val msgGen = data.getLong(KEY_GENERATION, latestGeneration.get())
        if (msgGen < latestGeneration.get()) {
            if (deleteTemp && !filePath.isNullOrBlank()) {
                runCatching { File(filePath).delete() }
            }
            val staleBundle = Bundle().apply {
                putLong(KEY_REQUEST_ID, requestId)
                putString(KEY_ERROR, "Superseded by newer pass")
            }
            reply(msg.replyTo, MSG_TRANSCRIBE_RESULT, staleBundle)
            scheduleIdleUnload()
            return
        }

        val modelName = data.getString(KEY_MODEL) ?: LocalModelKind.COHERE_TRANSCRIBE_NANO.name
        val modelKind = runCatching { LocalModelKind.valueOf(modelName) }
            .getOrDefault(LocalModelKind.COHERE_TRANSCRIBE_NANO)
        val threads = data.getInt(KEY_THREADS, FlowSettings.EXYNOS_2500_RECOMMENDED_THREADS).coerceIn(2, 6)
        val idleSec = data.getInt(KEY_IDLE_UNLOAD_SEC, FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC).coerceIn(15, 600)
        val language = data.getString(KEY_LANGUAGE) ?: "en"
        val cleanMode = data.getBoolean(KEY_CLEAN_MODE, false)
        idleUnloadMs = idleSec * 1_000L
        val isWav = data.getBoolean(KEY_IS_WAV_FILE, false)

        val pcm: ByteArray? = when {
            !filePath.isNullOrBlank() -> {
                val f = File(filePath)
                try {
                    if (!f.isFile) null
                    else {
                        val raw = f.readBytes()
                        if (isWav) WavEncoding.extractPcm16(raw) else raw
                    }
                } finally {
                    if (deleteTemp) runCatching { f.delete() }
                }
            }
            else -> data.getByteArray(KEY_PCM)
        }

        val manager = LocalModelManager(applicationContext)
        val runtime = activeRuntime ?: LocalRuntimeRegistry.currentRuntime()
        val modelTarget = manager.modelFile(modelKind)
        val replyBundle = Bundle().apply { putLong(KEY_REQUEST_ID, requestId) }

        when {
            pcm == null || pcm.isEmpty() -> {
                replyBundle.putString(KEY_ERROR, "Empty PCM chunk")
            }
            !runtime.isAvailable -> {
                replyBundle.putString(
                    KEY_ERROR,
                    "Local ${modelKind.displayName} requires an ARM64 Android phone (${runtime.runtimeName})."
                )
            }
            !manager.isInstalled(modelKind) -> {
                replyBundle.putString(KEY_ERROR, "Model ${modelKind.displayName} is not downloaded yet.")
            }
            else -> {
                if (loadedModel != modelKind || activeRuntime == null) {
                    unloadModel()
                    if (runtime.load(modelKind, modelTarget, threads)) {
                        activeRuntime = runtime
                        loadedModel = modelKind
                    } else {
                        replyBundle.putString(KEY_ERROR, "Could not load ${modelKind.displayName} into ONNX Runtime.")
                    }
                }
                if (activeRuntime != null) {
                    val text = activeRuntime?.transcribePcm16(pcm, language = language, cleanMode = cleanMode)
                    if (!text.isNullOrBlank()) {
                        replyBundle.putString(KEY_TEXT, text.trim())
                    } else {
                        replyBundle.putString(KEY_ERROR, "Local engine returned no speech")
                    }
                }
            }
        }
        reply(msg.replyTo, MSG_TRANSCRIBE_RESULT, replyBundle)
        scheduleIdleUnload()
    }

    private fun unloadModel() {
        runCatching { activeRuntime?.unload() }
        activeRuntime = null
        loadedModel = null
    }

    private fun scheduleIdleUnload() {
        workerHandler.removeCallbacks(idleUnloadRunnable)
        workerHandler.postDelayed(idleUnloadRunnable, idleUnloadMs)
    }

    private fun reply(replyTo: Messenger?, what: Int, data: Bundle) {
        if (replyTo == null) return
        runCatching {
            val m = Message.obtain(null, what)
            m.data = data
            replyTo.send(m)
        }
    }

    companion object {
        private const val TAG = "LocalAsrProcess"
        const val MSG_TRANSCRIBE_CHUNK = 1
        const val MSG_TRANSCRIBE_RESULT = 2
        const val MSG_UNLOAD = 3
        const val MSG_UNLOADED = 4
        const val MSG_STATUS = 5
        const val MSG_STATUS_REPLY = 6
        const val MSG_PREWARM = 7
        const val MSG_PREWARM_RESULT = 8

        const val KEY_MODEL = "model"
        const val KEY_THREADS = "threads"
        const val KEY_IDLE_UNLOAD_SEC = "idle_unload_sec"
        const val KEY_PCM = "pcm"
        const val KEY_PCM_FILE_PATH = "pcm_file_path"
        const val KEY_IS_WAV_FILE = "is_wav_file"
        const val KEY_DELETE_TEMP_FILE = "delete_temp_file"
        const val KEY_LANGUAGE = "language"
        const val KEY_CLEAN_MODE = "clean_mode"
        const val KEY_REQUEST_ID = "request_id"
        const val KEY_SUPERSEDE_QUEUED = "supersede_queued"
        const val KEY_GENERATION = "generation"
        const val KEY_PREWARM_OK = "prewarm_ok"
        const val KEY_TEXT = "text"
        const val KEY_ERROR = "error"
        const val KEY_RUNTIME_AVAILABLE = "runtime_available"
        const val KEY_RUNTIME_NAME = "runtime_name"
        const val KEY_LOADED_MODEL = "loaded_model"
    }
}
