package me.kavishdevar.librepods.flow.asr.local

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.flow.asr.model.LocalModelKind
import org.json.JSONObject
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
    val statusDetail: String? = null,
    val error: String? = null,
)

/**
 * Manages on-demand downloading, resumable multi-file `.bsgz` unpacking, SHA-256 verification,
 * and deletion of local speech models in `filesDir/flow/models/` (excluded from Auto Backup).
 *
 * For [LocalModelKind.COHERE_TRANSCRIBE_NANO], installs the verified Apache 2.0
 * `whisperian/cohere-transcribe-2.0-nano-onnx` text-only bundle (284 MB download -> 490 MB unpacked).
 */
class LocalModelManager(private val modelsDir: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "flow/models"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<LocalModelKind, Job>()
    private val _states = MutableStateFlow(buildSnapshot())
    val states: StateFlow<Map<LocalModelKind, LocalModelState>> = _states.asStateFlow()

    /** Directory for multi-file bundles (Cohere Nano) or parent file path for single-file legacy models. */
    fun modelFile(kind: LocalModelKind): File = File(modelsDir, kind.fileName)

    fun isInstalled(kind: LocalModelKind): Boolean {
        val target = modelFile(kind)
        if (!kind.isMultiFileBundle) {
            return target.isFile && target.length() > 1024L
        }
        if (!target.isDirectory) return false
        val marker = File(target, INSTALLED_MARKER)
        val required = COHERE_BUNDLE_REQUIRED_FILES
        return marker.isFile && required.all { rel ->
            val f = File(target, rel)
            f.isFile && f.length() > 0L
        }
    }

    fun availableStorageMb(): Long = runCatching {
        modelsDir.mkdirs()
        StatFs(modelsDir.absolutePath).availableBytes / (1024L * 1024L)
    }.getOrDefault(0L)

    fun totalUsedMb(): Long = LocalModelKind.entries.sumOf { kind ->
        fileTreeBytes(modelFile(kind))
    } / (1024L * 1024L)

    fun refresh() {
        _states.value = buildSnapshot()
    }

    fun download(kind: LocalModelKind) {
        if (activeJobs[kind]?.isActive == true) return
        val job = scope.launch {
            modelsDir.mkdirs()
            val minFreeMb = if (kind.isMultiFileBundle) 750L else kind.approxSizeMb + 200L
            val freeMb = availableStorageMb()
            if (freeMb in 1 until minFreeMb) {
                updateState(kind) {
                    it.copy(
                        status = ModelInstallStatus.ERROR,
                        statusDetail = null,
                        error = "Need at least ${minFreeMb} MB free storage ($freeMb MB available).",
                    )
                }
                return@launch
            }

            try {
                if (kind.isMultiFileBundle) {
                    downloadWhisperianBundle(kind)
                } else {
                    downloadSingleFile(kind)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) {
                    updateState(kind) {
                        it.copy(
                            status = ModelInstallStatus.NOT_INSTALLED,
                            progress = 0f,
                            statusDetail = "Paused — tap Download to resume",
                            error = null,
                        )
                    }
                } else {
                    updateState(kind) {
                        it.copy(
                            status = ModelInstallStatus.ERROR,
                            statusDetail = null,
                            error = friendlyDownloadError(t),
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
        val target = modelFile(kind)
        if (target.isDirectory) {
            runCatching { target.deleteRecursively() }
        } else {
            runCatching { target.delete() }
            runCatching { File(modelsDir, "${kind.fileName}.part").delete() }
        }
        updateState(kind) {
            LocalModelState(kind = kind, status = ModelInstallStatus.NOT_INSTALLED)
        }
    }

    private fun downloadWhisperianBundle(kind: LocalModelKind) {
        val baseUrl = kind.downloadUrl.trimEnd('/') + "/"
        val bundleDir = modelFile(kind).apply { mkdirs() }
        updateState(kind) {
            it.copy(
                status = ModelInstallStatus.DOWNLOADING,
                progress = 0.01f,
                downloadedBytes = 0L,
                statusDetail = "Checking Cohere Nano model manifest...",
                error = null,
            )
        }

        val configText = fetchTextWithRedirects("${baseUrl}config.json")
        val configJson = JSONObject(configText)
        val onnxBundle = configJson.getJSONObject("onnx_bundle")
        val blockBytes = onnxBundle.optInt("storage_block_bytes", BsgzUnpacker.DEFAULT_BLOCK_BYTES)
        val filesObj = onnxBundle.getJSONObject("files")

        data class BundleEntry(
            val targetRel: String,
            val assetRel: String,
            val encoding: String,
            val expectedBytes: Long,
            val expectedSha256: String,
            val assetBytes: Long,
            val assetSha256: String,
        )

        val entries = mutableListOf<BundleEntry>()
        val keys = filesObj.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val o = filesObj.getJSONObject(name)
            val asset = o.getString("asset")
            require(!name.contains("..") && !name.startsWith("/")) { "Unsafe bundle path: $name" }
            require(!asset.contains("..") && !asset.startsWith("/")) { "Unsafe asset path: $asset" }
            entries.add(
                BundleEntry(
                    targetRel = name,
                    assetRel = asset,
                    encoding = o.optString("encoding", "raw"),
                    expectedBytes = o.getLong("bytes"),
                    expectedSha256 = o.getString("sha256"),
                    assetBytes = o.getLong("asset_bytes"),
                    assetSha256 = o.getString("asset_sha256"),
                )
            )
        }
        // Download smaller metadata files first so any connection error surfaces fast.
        entries.sortBy { it.assetBytes }

        val totalAssetBytes = entries.sumOf { it.assetBytes }.coerceAtLeast(1L)
        var completedAssetBytes = 0L

        entries.forEachIndexed { idx, entry ->
            val finalFile = File(bundleDir, entry.targetRel)
            finalFile.parentFile?.mkdirs()

            if (finalFile.isFile &&
                finalFile.length() == entry.expectedBytes &&
                BsgzUnpacker.sha256Hex(finalFile).equals(entry.expectedSha256, ignoreCase = true)
            ) {
                val cachedJson = filesObj.getJSONObject(entry.targetRel)
                cachedJson.put("asset", entry.targetRel)
                cachedJson.put("encoding", "raw")
                cachedJson.put("asset_bytes", entry.expectedBytes)
                cachedJson.put("asset_sha256", entry.expectedSha256)
                completedAssetBytes += entry.assetBytes
                updateState(kind) {
                    it.copy(
                        status = ModelInstallStatus.DOWNLOADING,
                        progress = (completedAssetBytes.toFloat() / totalAssetBytes.toFloat()).coerceIn(0f, 0.96f),
                        downloadedBytes = completedAssetBytes,
                        totalBytes = totalAssetBytes,
                        statusDetail = "Verified cached ${entry.targetRel.substringAfterLast('/')} (${idx + 1}/${entries.size})",
                    )
                }
                return@forEachIndexed
            }

            val partFile = File(bundleDir, "${entry.assetRel}.part")
            partFile.parentFile?.mkdirs()
            val label = entry.targetRel.substringAfter('/').ifBlank { entry.targetRel }

            downloadFileResumable(
                url = "$baseUrl${entry.assetRel}",
                destPart = partFile,
                expectedSize = entry.assetBytes,
                onBytes = { fileRead ->
                    val agg = (completedAssetBytes + fileRead).coerceAtMost(totalAssetBytes)
                    val dlMb = agg / (1024L * 1024L)
                    val totMb = totalAssetBytes / (1024L * 1024L)
                    updateState(kind) {
                        it.copy(
                            status = ModelInstallStatus.DOWNLOADING,
                            progress = (agg.toFloat() / totalAssetBytes.toFloat()).coerceIn(0f, 0.92f),
                            downloadedBytes = agg,
                            totalBytes = totalAssetBytes,
                            statusDetail = "Downloading $label ($dlMb / $totMb MB)",
                        )
                    }
                },
            )

            // Verify packed checksum before unpacking.
            updateState(kind) {
                it.copy(
                    status = ModelInstallStatus.DOWNLOADING,
                    progress = ((completedAssetBytes + entry.assetBytes).toFloat() / totalAssetBytes.toFloat()).coerceIn(0f, 0.94f),
                    statusDetail = if (entry.encoding == "byte-shuffle-gzip-v1") {
                        "Unpacking & verifying $label (${idx + 1}/${entries.size})..."
                    } else {
                        "Verifying $label (${idx + 1}/${entries.size})..."
                    },
                )
            }
            val packedSha = BsgzUnpacker.sha256Hex(partFile)
            if (!packedSha.equals(entry.assetSha256, ignoreCase = true)) {
                partFile.delete()
                throw IllegalStateException("Download corrupted for $label (checksum mismatch). Tap Download to retry.")
            }

            if (entry.encoding == "byte-shuffle-gzip-v1") {
                BsgzUnpacker.unpack(
                    packedFile = partFile,
                    targetFile = finalFile,
                    expectedBytes = entry.expectedBytes,
                    expectedSha256 = entry.expectedSha256,
                    blockBytes = blockBytes,
                )
                partFile.delete()
            } else {
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
            }

            // Update manifest entry to raw so local tooling sees unpacked paths.
            val fileJson = filesObj.getJSONObject(entry.targetRel)
            fileJson.put("asset", entry.targetRel)
            fileJson.put("encoding", "raw")
            fileJson.put("asset_bytes", entry.expectedBytes)
            fileJson.put("asset_sha256", entry.expectedSha256)

            completedAssetBytes += entry.assetBytes
        }

        // Persist updated config.json & installed marker atomically.
        onnxBundle.remove("word_timestamps")
        File(bundleDir, "config.json").writeText(configJson.toString(2), Charsets.UTF_8)
        File(bundleDir, INSTALLED_MARKER).writeText("ok:${System.currentTimeMillis()}", Charsets.UTF_8)

        val finalDiskBytes = fileTreeBytes(bundleDir)
        updateState(kind) {
            it.copy(
                status = ModelInstallStatus.INSTALLED,
                progress = 1f,
                downloadedBytes = finalDiskBytes,
                totalBytes = finalDiskBytes,
                statusDetail = "Ready offline · ${finalDiskBytes / (1024L * 1024L)} MB on disk",
                error = null,
            )
        }
    }

    private fun downloadSingleFile(kind: LocalModelKind) {
        val target = modelFile(kind)
        val temp = File(modelsDir, "${kind.fileName}.part")
        updateState(kind) {
            it.copy(
                status = ModelInstallStatus.DOWNLOADING,
                progress = 0f,
                downloadedBytes = 0L,
                statusDetail = "Connecting...",
                error = null,
            )
        }
        val expected = kind.approxSizeMb * 1024L * 1024L
        downloadFileResumable(
            url = kind.downloadUrl,
            destPart = temp,
            expectedSize = expected,
            onBytes = { read ->
                val dlMb = read / (1024L * 1024L)
                updateState(kind) {
                    it.copy(
                        status = ModelInstallStatus.DOWNLOADING,
                        progress = (read.toFloat() / expected.toFloat()).coerceIn(0f, 1f),
                        downloadedBytes = read,
                        totalBytes = expected,
                        statusDetail = "Downloading ($dlMb MB)",
                    )
                }
            },
        )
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
                statusDetail = "Ready · ${target.length() / (1024L * 1024L)} MB on disk",
                error = null,
            )
        }
    }

    private fun fetchTextWithRedirects(url: String): String {
        val conn = openConnectionFollowingRedirects(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Server returned HTTP $code for model manifest")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFileResumable(
        url: String,
        destPart: File,
        expectedSize: Long,
        onBytes: (Long) -> Unit,
    ) {
        val existingBytes = if (destPart.isFile) destPart.length() else 0L
        if (expectedSize > 0L && existingBytes == expectedSize) {
            onBytes(existingBytes)
            return
        }
        if (expectedSize > 0L && existingBytes > expectedSize) {
            destPart.delete()
        }
        val resumeOffset = if (destPart.isFile) destPart.length() else 0L
        val conn = openConnectionFollowingRedirects(
            url = url,
            extraHeaders = if (resumeOffset > 0L) mapOf("Range" to "bytes=$resumeOffset-") else emptyMap(),
        )
        try {
            val code = conn.responseCode
            if (code == 416 && expectedSize > 0L) {
                // Range not satisfiable usually means file is already complete or corrupt; restart cleanly.
                destPart.delete()
                throw IllegalStateException("Download offset reset; please tap Retry.")
            }
            if (code !in 200..299) {
                throw IllegalStateException("Server returned HTTP $code")
            }
            val append = (code == 206 && resumeOffset > 0L)
            var totalRead = if (append) resumeOffset else 0L
            var lastEmit = 0L

            conn.inputStream.use { input ->
                FileOutputStream(destPart, append).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        totalRead += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L) {
                            lastEmit = now
                            onBytes(totalRead)
                        }
                    }
                    output.flush()
                }
            }
            onBytes(totalRead)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Explicitly follows 301/302/303/307/308 redirects across hosts (HuggingFace CDN / XetHub LFS pointers),
     * because `HttpURLConnection.instanceFollowRedirects` silently stops on cross-protocol or 307/308 hops.
     */
    private fun openConnectionFollowingRedirects(
        url: String,
        extraHeaders: Map<String, String> = emptyMap(),
        maxRedirects: Int = 8,
    ): HttpURLConnection {
        var currentUrl = url
        repeat(maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 90_000
                setRequestProperty("User-Agent", "pro-android-flow/2.0")
                for ((k, v) in extraHeaders) setRequestProperty(k, v)
            }
            val code = conn.responseCode
            if (code in REDIRECT_CODES) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location header ($code)")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects downloading model")
    }

    private fun friendlyDownloadError(t: Throwable): String {
        val msg = t.message.orEmpty()
        return when {
            msg.contains("HTTP 401", ignoreCase = true) ->
                "Model host rejected access (401). Check for app updates."
            msg.contains("HTTP 404", ignoreCase = true) ->
                "Model file moved (404). Tap Retry or check for app updates."
            msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("UnknownHost", ignoreCase = true) ->
                "No internet connection. Reconnect to Wi-Fi and tap Retry."
            msg.isNotBlank() -> msg
            else -> "Download failed. Tap Retry to resume where it stopped."
        }
    }

    private fun fileTreeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { fileTreeBytes(it) } ?: 0L
    }

    private fun buildSnapshot(): Map<LocalModelKind, LocalModelState> =
        LocalModelKind.entries.associateWith { kind ->
            if (isInstalled(kind)) {
                val bytes = fileTreeBytes(modelFile(kind))
                LocalModelState(
                    kind = kind,
                    status = ModelInstallStatus.INSTALLED,
                    progress = 1f,
                    downloadedBytes = bytes,
                    totalBytes = bytes,
                    statusDetail = "Ready offline · ${bytes / (1024L * 1024L)} MB on disk",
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

    companion object {
        private const val INSTALLED_MARKER = ".installed"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val COHERE_BUNDLE_REQUIRED_FILES = listOf(
            "config.json",
            "frontend.f32",
            "tokenizer.json",
            "encoder/model.onnx",
            "encoder/model.onnx.data",
            "cache_init/model.onnx",
            "cache_init/model.onnx.data",
            "decoder/model.onnx",
            "decoder/model.onnx.data",
        )
    }
}
