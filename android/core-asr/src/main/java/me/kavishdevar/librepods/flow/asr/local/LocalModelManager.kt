package me.kavishdevar.librepods.flow.asr.local

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

enum class ModelInstallStatus {
    NOT_INSTALLED,
    DOWNLOADING,
    INSTALLED,
    ERROR,
}

data class LocalModelState(
    val kind: LocalModelKind,
    val status: ModelInstallStatus = ModelInstallStatus.NOT_INSTALLED,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = kind.approxSizeMb * 1024L * 1024L,
    val error: String? = null,
)

/**
 * Manages on-demand downloading, verification, and deletion of local ONNX/GGML speech models in
 * `filesDir/flow/models/` (excluded from Android Auto Backup; takes advantage of the S26 FE's 40+ GB storage).
 */
class LocalModelManager(private val modelsDir: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "flow/models"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<LocalModelKind, Job>()
    private val _states = MutableStateFlow(buildSnapshot())
    val states: StateFlow<Map<LocalModelKind, LocalModelState>> = _states.asStateFlow()

    fun modelFile(kind: LocalModelKind): File = File(modelsDir, kind.fileName)

    fun isInstalled(kind: LocalModelKind): Boolean {
        val f = modelFile(kind)
        return f.exists() && f.length() > 1024L
    }

    fun availableStorageMb(): Long = runCatching {
        modelsDir.mkdirs()
        StatFs(modelsDir.absolutePath).availableBytes / (1024L * 1024L)
    }.getOrDefault(0L)

    fun totalUsedMb(): Long = LocalModelKind.entries.sumOf { kind ->
        val f = modelFile(kind)
        if (f.exists()) f.length() else 0L
    } / (1024L * 1024L)

    fun refresh() {
        _states.value = buildSnapshot()
    }

    fun download(kind: LocalModelKind) {
        if (activeJobs[kind]?.isActive == true) return
        val job = scope.launch {
            modelsDir.mkdirs()
            val target = modelFile(kind)
            val temp = File(modelsDir, "${kind.fileName}.part")
            updateState(kind) {
                it.copy(status = ModelInstallStatus.DOWNLOADING, progress = 0f, downloadedBytes = 0L, error = null)
            }
            try {
                val conn = (URL(kind.downloadUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        throw IllegalStateException("Server returned HTTP $code")
                    }
                    val total = conn.contentLengthLong.takeIf { it > 0L } ?: (kind.approxSizeMb * 1024L * 1024L)
                    var readTotal = 0L
                    var lastEmit = 0L
                    conn.inputStream.use { input ->
                        FileOutputStream(temp).use { output ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                readTotal += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 120L) {
                                    lastEmit = now
                                    val frac = (readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    updateState(kind) {
                                        it.copy(
                                            status = ModelInstallStatus.DOWNLOADING,
                                            progress = frac,
                                            downloadedBytes = readTotal,
                                            totalBytes = total,
                                        )
                                    }
                                }
                            }
                            output.flush()
                        }
                    }
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                    updateState(kind) {
                        it.copy(
                            status = ModelInstallStatus.INSTALLED,
                            progress = 1f,
                            downloadedBytes = target.length(),
                            totalBytes = target.length(),
                            error = null,
                        )
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                runCatching { temp.delete() }
                if (t is kotlinx.coroutines.CancellationException) {
                    updateState(kind) {
                        it.copy(status = ModelInstallStatus.NOT_INSTALLED, progress = 0f, error = null)
                    }
                } else {
                    updateState(kind) {
                        it.copy(
                            status = ModelInstallStatus.ERROR,
                            error = t.message ?: "Download failed",
                        )
                    }
                }
            } finally {
                activeJobs.remove(kind)
            }
        }
        activeJobs[kind] = job
    }

    fun cancelDownload(kind: LocalModelKind) {
        activeJobs.remove(kind)?.cancel()
    }

    fun delete(kind: LocalModelKind) {
        cancelDownload(kind)
        runCatching { modelFile(kind).delete() }
        runCatching { File(modelsDir, "${kind.fileName}.part").delete() }
        updateState(kind) {
            LocalModelState(kind = kind, status = ModelInstallStatus.NOT_INSTALLED)
        }
    }

    private fun buildSnapshot(): Map<LocalModelKind, LocalModelState> =
        LocalModelKind.entries.associateWith { kind ->
            val f = modelFile(kind)
            if (f.exists() && f.length() > 1024L) {
                LocalModelState(
                    kind = kind,
                    status = ModelInstallStatus.INSTALLED,
                    progress = 1f,
                    downloadedBytes = f.length(),
                    totalBytes = f.length(),
                )
            } else {
                LocalModelState(kind = kind, status = ModelInstallStatus.NOT_INSTALLED)
            }
        }

    private fun updateState(kind: LocalModelKind, transform: (LocalModelState) -> LocalModelState) {
        val current = _states.value.toMutableMap()
        val prev = current[kind] ?: LocalModelState(kind)
        current[kind] = transform(prev)
        _states.value = current
    }
}
