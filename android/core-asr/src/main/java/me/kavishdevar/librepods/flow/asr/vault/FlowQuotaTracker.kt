package me.kavishdevar.librepods.flow.asr.vault

import android.content.Context
import androidx.core.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Verified December 2026 API rate-limit reference entries shown transparently in Flow's Key Vault
 * and Insights sheets so Jake always knows his live headroom.
 */
data class VendorQuotaReference(
    val id: String,
    val name: String,
    val limitsLabel: String,
    val note: String,
    val vendor: ApiVendor? = null,
    val monthlyCap: Int? = null,
    val dailyCapPerKey: Int? = null,
)

object QuotaLimits {
    val ALL: List<VendorQuotaReference> = listOf(
        VendorQuotaReference(
            id = "gemini_live",
            name = "Gemini Live 1",
            limitsLabel = "Free: 50K TPM/key",
            note = "Streaming WebSocket: no per-chunk RPM burn",
            vendor = ApiVendor.GOOGLE_AI_STUDIO,
        ),
        VendorQuotaReference(
            id = "gemini_batch",
            name = "Gemini Transcribe 1",
            limitsLabel = "Free: 30 RPM · 300 RPD/key",
            note = "6 keys = 1,800 batch recoveries/day",
            vendor = ApiVendor.GOOGLE_AI_STUDIO,
            dailyCapPerKey = 300,
        ),
        VendorQuotaReference(
            id = "gemini_flash_lite",
            name = "Gemini Flash Lite",
            limitsLabel = "Free: 15 RPM · 500 RPD/key",
            note = "6 keys = 3,000 cleanups/day",
            vendor = ApiVendor.GOOGLE_AI_STUDIO,
            dailyCapPerKey = 500,
        ),
        VendorQuotaReference(
            id = "gemma_4",
            name = "Gemma 4 (26B / 31B)",
            limitsLabel = "Free: 30 RPM · 14.4K RPD/key",
            note = "6 keys = 86.4K cleanups/day",
            vendor = ApiVendor.GOOGLE_AI_STUDIO,
            dailyCapPerKey = 14_400,
        ),
        VendorQuotaReference(
            id = "cohere_trial",
            name = "Cohere Transcribe 2 (Trial)",
            limitsLabel = "20 RPM · 1,000 calls/month",
            note = "Quota-Saver uses 1 call per dictation",
            vendor = ApiVendor.COHERE,
            monthlyCap = 1_000,
        ),
        VendorQuotaReference(
            id = "local_nano",
            name = "On-Device Cohere Nano",
            limitsLabel = "Unlimited · Offline",
            note = "Zero API calls, 100% private",
            vendor = null,
        ),
    )

    fun forVendor(vendor: ApiVendor): List<VendorQuotaReference> =
        ALL.filter { it.vendor == vendor }
}

data class VendorUsage(
    val lastMinute: Int = 0,
    val today: Int = 0,
    val thisMonth: Int = 0,
)

data class QuotaSnapshot(
    val byVendor: Map<ApiVendor, VendorUsage> = emptyMap(),
    val dayKey: String = "",
    val monthKey: String = "",
) {
    fun usageFor(vendor: ApiVendor): VendorUsage = byVendor[vendor] ?: VendorUsage()
}

/**
 * Lightweight atomic JSON usage counter tracking local API calls per vendor across minute, UTC day,
 * and UTC month windows so Jake never hits Cohere's 1,000/month trial cap or Gemini RPM spikes blind.
 */
class FlowQuotaTracker(
    private val file: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "flow/quota_usage.json"))

    private val lock = Any()
    private val dayFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)
    private val monthFmt = DateTimeFormatter.ofPattern("yyyy-MM").withZone(ZoneOffset.UTC)

    private val minuteEvents = mutableMapOf<ApiVendor, MutableList<Long>>()
    private val dailyCounts = mutableMapOf<ApiVendor, Int>()
    private val monthlyCounts = mutableMapOf<ApiVendor, Int>()
    private var storedDay = ""
    private var storedMonth = ""

    private val _state = MutableStateFlow(QuotaSnapshot())
    val state: StateFlow<QuotaSnapshot> = _state.asStateFlow()

    init {
        synchronized(lock) {
            loadFromDiskLocked()
            rolloverAndEmitLocked(clockMs())
        }
    }

    fun recordCall(vendor: ApiVendor) {
        synchronized(lock) {
            val now = clockMs()
            rolloverLocked(now)
            val mins = minuteEvents.getOrPut(vendor) { mutableListOf() }
            mins.add(now)
            pruneMinuteWindow(mins, now)
            dailyCounts[vendor] = (dailyCounts[vendor] ?: 0) + 1
            monthlyCounts[vendor] = (monthlyCounts[vendor] ?: 0) + 1
            saveToDiskLocked()
            _state.value = buildSnapshotLocked(now)
        }
    }

    fun callsLastMinute(vendor: ApiVendor): Int = synchronized(lock) {
        val now = clockMs()
        val mins = minuteEvents[vendor] ?: return 0
        pruneMinuteWindow(mins, now)
        mins.size
    }

    fun callsToday(vendor: ApiVendor): Int = synchronized(lock) {
        rolloverLocked(clockMs())
        dailyCounts[vendor] ?: 0
    }

    fun callsThisMonth(vendor: ApiVendor): Int = synchronized(lock) {
        rolloverLocked(clockMs())
        monthlyCounts[vendor] ?: 0
    }

    fun resetAll() = synchronized(lock) {
        minuteEvents.clear()
        dailyCounts.clear()
        monthlyCounts.clear()
        val now = clockMs()
        storedDay = dayFmt.format(Instant.ofEpochMilli(now))
        storedMonth = monthFmt.format(Instant.ofEpochMilli(now))
        saveToDiskLocked()
        _state.value = buildSnapshotLocked(now)
    }

    private fun rolloverAndEmitLocked(now: Long) {
        rolloverLocked(now)
        _state.value = buildSnapshotLocked(now)
    }

    private fun rolloverLocked(now: Long) {
        val instant = Instant.ofEpochMilli(now)
        val today = dayFmt.format(instant)
        val month = monthFmt.format(instant)
        if (storedDay != today) {
            dailyCounts.clear()
            storedDay = today
        }
        if (storedMonth != month) {
            monthlyCounts.clear()
            storedMonth = month
        }
        minuteEvents.values.forEach { pruneMinuteWindow(it, now) }
    }

    private fun pruneMinuteWindow(list: MutableList<Long>, now: Long) {
        val cutoff = now - 60_000L
        list.removeAll { it < cutoff }
    }

    private fun buildSnapshotLocked(now: Long): QuotaSnapshot {
        val map = ApiVendor.entries.associateWith { vendor ->
            val mins = minuteEvents[vendor]?.also { pruneMinuteWindow(it, now) }?.size ?: 0
            VendorUsage(
                lastMinute = mins,
                today = dailyCounts[vendor] ?: 0,
                thisMonth = monthlyCounts[vendor] ?: 0,
            )
        }
        return QuotaSnapshot(byVendor = map, dayKey = storedDay, monthKey = storedMonth)
    }

    private fun loadFromDiskLocked() {
        if (!file.exists()) return
        runCatching {
            val raw = AtomicFile(file).readFully().toString(Charsets.UTF_8)
            val json = JSONObject(raw)
            storedDay = json.optString("day", "")
            storedMonth = json.optString("month", "")
            json.optJSONObject("daily")?.let { obj ->
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    runCatching { ApiVendor.valueOf(k) }.getOrNull()?.let { v ->
                        dailyCounts[v] = obj.optInt(k, 0).coerceAtLeast(0)
                    }
                }
            }
            json.optJSONObject("monthly")?.let { obj ->
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    runCatching { ApiVendor.valueOf(k) }.getOrNull()?.let { v ->
                        monthlyCounts[v] = obj.optInt(k, 0).coerceAtLeast(0)
                    }
                }
            }
            json.optJSONObject("minuteEvents")?.let { obj ->
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    runCatching { ApiVendor.valueOf(k) }.getOrNull()?.let { v ->
                        val arr = obj.optJSONArray(k) ?: JSONArray()
                        val list = mutableListOf<Long>()
                        for (i in 0 until arr.length()) list.add(arr.optLong(i))
                        minuteEvents[v] = list
                    }
                }
            }
        }
    }

    private fun saveToDiskLocked() {
        file.parentFile?.mkdirs()
        val json = JSONObject().apply {
            put("day", storedDay)
            put("month", storedMonth)
            put("daily", JSONObject().apply {
                for ((k, v) in dailyCounts) put(k.name, v)
            })
            put("monthly", JSONObject().apply {
                for ((k, v) in monthlyCounts) put(k.name, v)
            })
            put("minuteEvents", JSONObject().apply {
                for ((k, list) in minuteEvents) put(k.name, JSONArray(list))
            })
        }
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(json.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
        } catch (t: Throwable) {
            atomic.failWrite(out)
        }
    }
}
