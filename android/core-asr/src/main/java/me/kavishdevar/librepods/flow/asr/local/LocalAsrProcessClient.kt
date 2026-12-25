package me.kavishdevar.librepods.flow.asr.local

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import me.kavishdevar.librepods.flow.asr.model.FlowSettings
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * On-demand IPC client communicating with [LocalAsrProcessService] inside the isolated `:asr` process.
 * Automatically spills PCM payloads > 128 KB to temp files and passes full WAV recordings by path
 * so Android's 1 MB Binder limit (`TransactionTooLargeException`) can never fail long dictations.
 */
class LocalAsrProcessClient(private val context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private val nextRequestId = AtomicLong(1L)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<LocalChunkResult>>()
    private val pendingPrewarm = ConcurrentHashMap<Long, CompletableDeferred<Boolean>>()

    @Volatile private var remote: Messenger? = null
    @Volatile private var bound = false
    @Volatile private var bindDeferred: CompletableDeferred<Messenger?>? = null

    private val replyThread = HandlerThread("flow-asr-reply").apply { start() }
    private val replyMessenger = Messenger(
        object : Handler(replyThread.looper) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    LocalAsrProcessService.MSG_TRANSCRIBE_RESULT -> {
                        val b = msg.data
                        val reqId = b.getLong(LocalAsrProcessService.KEY_REQUEST_ID, 0L)
                        val text = b.getString(LocalAsrProcessService.KEY_TEXT)
                        val err = b.getString(LocalAsrProcessService.KEY_ERROR)
                        pending.remove(reqId)?.complete(LocalChunkResult(text = text, error = err))
                    }
                    LocalAsrProcessService.MSG_PREWARM_RESULT -> {
                        val b = msg.data
                        val reqId = b.getLong(LocalAsrProcessService.KEY_REQUEST_ID, 0L)
                        val ok = b.getBoolean(LocalAsrProcessService.KEY_PREWARM_OK, false)
                        pendingPrewarm.remove(reqId)?.complete(ok)
                    }
                }
            }
        }
    )

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val messenger = service?.let { Messenger(it) }
            synchronized(lock) {
                remote = messenger
                bindDeferred?.complete(messenger)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) {
                remote = null
                bound = false
            }
            for ((_, d) in pending) {
                d.complete(LocalChunkResult(error = "Isolated :asr process disconnected"))
            }
            pending.clear()
            for ((_, d) in pendingPrewarm) {
                d.complete(false)
            }
            pendingPrewarm.clear()
        }
    }

    data class LocalChunkResult(
        val text: String? = null,
        val error: String? = null,
    )

    /** Pre-loads the ONNX sessions inside `:asr` in the background while the user is still speaking. */
    suspend fun prewarm(
        model: LocalModelKind,
        threads: Int = FlowSettings.EXYNOS_2500_RECOMMENDED_THREADS,
        idleUnloadSeconds: Int = FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC,
        timeoutMs: Long = 10_000L,
    ): Boolean {
        val messenger = ensureBound() ?: return false
        val reqId = nextRequestId.getAndIncrement()
        val deferred = CompletableDeferred<Boolean>()
        pendingPrewarm[reqId] = deferred
        val msg = Message.obtain(null, LocalAsrProcessService.MSG_PREWARM).apply {
            replyTo = replyMessenger
            data = Bundle().apply {
                putLong(LocalAsrProcessService.KEY_REQUEST_ID, reqId)
                putString(LocalAsrProcessService.KEY_MODEL, model.name)
                putInt(LocalAsrProcessService.KEY_THREADS, threads)
                putInt(LocalAsrProcessService.KEY_IDLE_UNLOAD_SEC, idleUnloadSeconds)
            }
        }
        val sent = runCatching { messenger.send(msg); true }.getOrDefault(false)
        if (!sent) {
            pendingPrewarm.remove(reqId)
            return false
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: run {
            pendingPrewarm.remove(reqId)
            false
        }
    }

    suspend fun transcribeChunk(
        pcm16Le: ByteArray,
        model: LocalModelKind,
        threads: Int = FlowSettings.EXYNOS_2500_RECOMMENDED_THREADS,
        idleUnloadSeconds: Int = FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC,
        language: String = "en",
        cleanMode: Boolean = false,
        timeoutMs: Long = 20_000L,
    ): LocalChunkResult {
        val messenger = ensureBound() ?: return LocalChunkResult(error = "Could not bind :asr worker service")
        val reqId = nextRequestId.getAndIncrement()
        val deferred = CompletableDeferred<LocalChunkResult>()
        pending[reqId] = deferred

        var tempFile: File? = null
        val bundle = Bundle().apply {
            putLong(LocalAsrProcessService.KEY_REQUEST_ID, reqId)
            putString(LocalAsrProcessService.KEY_MODEL, model.name)
            putInt(LocalAsrProcessService.KEY_THREADS, threads)
            putInt(LocalAsrProcessService.KEY_IDLE_UNLOAD_SEC, idleUnloadSeconds)
            putString(LocalAsrProcessService.KEY_LANGUAGE, language)
            putBoolean(LocalAsrProcessService.KEY_CLEAN_MODE, cleanMode)
            if (pcm16Le.size > INLINE_IPC_LIMIT_BYTES) {
                val f = File(appContext.cacheDir, "flow_ipc_$reqId.pcm")
                runCatching { f.writeBytes(pcm16Le) }.getOrElse {
                    pending.remove(reqId)
                    return LocalChunkResult(error = "Could not stage PCM for :asr: ${it.message}")
                }
                tempFile = f
                putString(LocalAsrProcessService.KEY_PCM_FILE_PATH, f.absolutePath)
                putBoolean(LocalAsrProcessService.KEY_IS_WAV_FILE, false)
                putBoolean(LocalAsrProcessService.KEY_DELETE_TEMP_FILE, true)
            } else {
                putByteArray(LocalAsrProcessService.KEY_PCM, pcm16Le)
            }
        }

        val msg = Message.obtain(null, LocalAsrProcessService.MSG_TRANSCRIBE_CHUNK).apply {
            replyTo = replyMessenger
            data = bundle
        }
        val sent = runCatching { messenger.send(msg); true }.getOrDefault(false)
        if (!sent) {
            pending.remove(reqId)
            runCatching { tempFile?.delete() }
            return LocalChunkResult(error = "Failed sending PCM chunk to :asr process")
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?: run {
                pending.remove(reqId)
                runCatching { tempFile?.delete() }
                LocalChunkResult(error = "Local :asr chunk timed out")
            }
    }

    /** Passes a saved WAV recording directly by file path across Binder (zero RAM copy, zero 1 MB limit). */
    suspend fun transcribeWavFile(
        wavFile: File,
        model: LocalModelKind,
        threads: Int = FlowSettings.EXYNOS_2500_RECOMMENDED_THREADS,
        idleUnloadSeconds: Int = FlowSettings.DEFAULT_LOCAL_IDLE_UNLOAD_SEC,
        language: String = "en",
        cleanMode: Boolean = false,
        timeoutMs: Long = 120_000L,
    ): LocalChunkResult {
        if (!wavFile.isFile || wavFile.length() <= 44L) {
            return LocalChunkResult(error = "Audio recording file is empty or missing.")
        }
        val messenger = ensureBound() ?: return LocalChunkResult(error = "Could not bind :asr worker service")
        val reqId = nextRequestId.getAndIncrement()
        val deferred = CompletableDeferred<LocalChunkResult>()
        pending[reqId] = deferred

        val msg = Message.obtain(null, LocalAsrProcessService.MSG_TRANSCRIBE_CHUNK).apply {
            replyTo = replyMessenger
            data = Bundle().apply {
                putLong(LocalAsrProcessService.KEY_REQUEST_ID, reqId)
                putString(LocalAsrProcessService.KEY_MODEL, model.name)
                putInt(LocalAsrProcessService.KEY_THREADS, threads)
                putInt(LocalAsrProcessService.KEY_IDLE_UNLOAD_SEC, idleUnloadSeconds)
                putString(LocalAsrProcessService.KEY_LANGUAGE, language)
                putBoolean(LocalAsrProcessService.KEY_CLEAN_MODE, cleanMode)
                putBoolean(LocalAsrProcessService.KEY_SUPERSEDE_QUEUED, true)
                putString(LocalAsrProcessService.KEY_PCM_FILE_PATH, wavFile.absolutePath)
                putBoolean(LocalAsrProcessService.KEY_IS_WAV_FILE, true)
                putBoolean(LocalAsrProcessService.KEY_DELETE_TEMP_FILE, false)
            }
        }
        val sent = runCatching { messenger.send(msg); true }.getOrDefault(false)
        if (!sent) {
            pending.remove(reqId)
            return LocalChunkResult(error = "Failed sending WAV path to :asr process")
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?: run {
                pending.remove(reqId)
                LocalChunkResult(error = "Local :asr transcription timed out")
            }
    }

    /** Explicitly asks `:asr` to drop weights and unbinds so Android can reclaim RAM immediately. */
    fun unloadAndUnbind() {
        val messenger = synchronized(lock) { remote }
        if (messenger != null) {
            runCatching {
                messenger.send(Message.obtain(null, LocalAsrProcessService.MSG_UNLOAD))
            }
        }
        unbind()
    }

    fun unbind() {
        synchronized(lock) {
            if (bound) {
                runCatching { appContext.unbindService(connection) }
                bound = false
            }
            remote = null
            bindDeferred?.complete(null)
            bindDeferred = null
        }
    }

    private suspend fun ensureBound(): Messenger? {
        val existing = synchronized(lock) { remote }
        if (existing != null) return existing
        val deferred = synchronized(lock) {
            bindDeferred?.takeIf { !it.isCompleted } ?: CompletableDeferred<Messenger?>().also { d ->
                bindDeferred = d
                val intent = Intent(appContext, LocalAsrProcessService::class.java)
                val ok = runCatching {
                    appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                }.getOrDefault(false)
                bound = ok
                if (!ok) d.complete(null)
            }
        }
        return withTimeoutOrNull(3_000L) { deferred.await() }
    }

    companion object {
        private const val INLINE_IPC_LIMIT_BYTES = 128 * 1024
    }
}
