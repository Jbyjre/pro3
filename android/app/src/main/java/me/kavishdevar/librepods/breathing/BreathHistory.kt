package me.kavishdevar.librepods.breathing

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * When each app last paused, recent mindful rhythm stats, and which colour came last. A file of its
 * own (`breath_seen`): the service watches the `breathing` settings file and reloads when it changes,
 * and a pause starting must never trigger that reload in the middle of its own animation.
 *
 * First access reads a small file, so call [load] and [stats] off the main thread. Writes are asynchronous.
 */
object BreathHistory {
    private const val FILE = "breath_seen"
    private const val APP = "app:"
    private const val LAST_PAUSE = "last_pause"
    private const val PALETTE = "palette"
    private const val EVENTS = "events"
    /** Entries older than this can never matter to cooldowns: the longest cooldown is a day. */
    private const val KEEP_MS = 24L * 60 * 60 * 1000
    /** Rhythm insights look back 7 days, capped to a tiny bounded log. */
    private const val STATS_KEEP_MS = 7L * 24 * 60 * 60 * 1000
    private const val MAX_EVENTS = 250

    data class Event(val atMs: Long, val durationMs: Long, val pkg: String, val steppedAway: Boolean = false)

    data class Stats(
        val todayPauses: Int = 0,
        val todaySeconds: Int = 0,
        val weekPauses: Int = 0,
        /** Seven counts from 6 days ago through today. */
        val dailyCounts: List<Int> = List(7) { 0 },
        val topApps: List<Pair<String, Int>> = emptyList(),
        val todaySteppedAway: Int = 0,
        val weekSteppedAway: Int = 0,
    )

    private val _version = MutableStateFlow(0)
    /** Increments whenever a pause is recorded or the cooldown is cleared, so visible UI can refresh. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    @Synchronized
    fun load(c: Context, wallNow: Long = System.currentTimeMillis()): Map<String, Long> {
        val saved = HashMap<String, Long>()
        for ((key, value) in prefs(c).all) {
            if (key.startsWith(APP) && value is Long && wallNow - value in 0..KEEP_MS) saved[key.removePrefix(APP)] = value
        }
        return saved
    }

    /** When any pause most recently happened, so the cooldown survives a service restart. */
    @Synchronized
    fun lastPause(c: Context, wallNow: Long = System.currentTimeMillis()): Long? {
        val at = (prefs(c).all[LAST_PAUSE] as? Long)?.takeIf { wallNow - it in 0..KEEP_MS }
        return at ?: load(c, wallNow).values.maxOrNull()
    }

    @Synchronized
    fun record(c: Context, pkg: String, wallNow: Long, durationMs: Long = BreathOptions.DEFAULT_MS) {
        val p = prefs(c)
        val kept = parseEvents(p.getString(EVENTS, null), wallNow)
            .plus(Event(wallNow, durationMs.coerceIn(1_000L, 60_000L), pkg))
            .takeLast(MAX_EVENTS)
        val edit = p.edit()
        for ((key, value) in p.all) {
            if (key.startsWith(APP) && (value !is Long || wallNow - value !in 0..KEEP_MS)) {
                edit.remove(key)
            }
        }
        edit
            .putLong(APP + pkg, wallNow)
            .putLong(LAST_PAUSE, wallNow)
            .putString(EVENTS, encodeEvents(kept))
            .apply()
        _version.update { it + 1 }
    }

    /**
     * Marks the most recent pause for [pkg] as stepped away (the user pressed Back to leave instead
     * of entering the app). Writes only to `breath_seen`, never to `breathing` settings.
     */
    @Synchronized
    fun markSteppedAway(c: Context, pkg: String, wallNow: Long = System.currentTimeMillis()) {
        val p = prefs(c)
        val current = parseEvents(p.getString(EVENTS, null), wallNow).toMutableList()
        val idx = current.indexOfLast { it.pkg == pkg && !it.steppedAway && wallNow - it.atMs in 0..60_000L }
        if (idx < 0) return
        current[idx] = current[idx].copy(steppedAway = true)
        p.edit().putString(EVENTS, encodeEvents(current)).apply()
        _version.update { it + 1 }
    }

    /**
     * Clears the active cooldown and per-app pause memory (without touching `breathing` settings or
     * erasing the 7-day rhythm summary), so the very next open of a chosen app can pause right away.
     */
    @Synchronized
    fun clearCooldown(c: Context) {
        val p = prefs(c)
        val edit = p.edit().remove(LAST_PAUSE)
        for (key in p.all.keys) {
            if (key.startsWith(APP)) edit.remove(key)
        }
        edit.apply()
        BreathAccess.gate.forgetPauses()
        BreathAccess.gate.reset()
        _version.update { it + 1 }
    }

    @Synchronized
    fun events(c: Context, wallNow: Long = System.currentTimeMillis()): List<Event> =
        parseEvents(prefs(c).getString(EVENTS, null), wallNow)

    @Synchronized
    fun stats(
        c: Context,
        wallNow: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Stats = summarize(events(c, wallNow), wallNow, zone)

    /** Pure aggregation of pause events over today and the last 7 days. */
    fun summarize(
        events: List<Event>,
        wallNow: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Stats {
        val recent = events.filter { wallNow - it.atMs in 0..STATS_KEEP_MS }
        if (recent.isEmpty()) return Stats()
        val today: LocalDate = Instant.ofEpochMilli(wallNow).atZone(zone).toLocalDate()
        val startDay = today.minusDays(6)
        val counts = IntArray(7)
        var todayPauses = 0
        var todayMs = 0L
        var todaySteppedAway = 0
        var weekSteppedAway = 0
        val byApp = HashMap<String, Int>()
        for (e in recent) {
            val day = Instant.ofEpochMilli(e.atMs).atZone(zone).toLocalDate()
            val idx = java.time.temporal.ChronoUnit.DAYS.between(startDay, day).toInt()
            if (idx in 0..6) {
                counts[idx]++
                byApp[e.pkg] = (byApp[e.pkg] ?: 0) + 1
                if (e.steppedAway) weekSteppedAway++
                if (day == today) {
                    todayPauses++
                    todayMs += e.durationMs
                    if (e.steppedAway) todaySteppedAway++
                }
            }
        }
        val weekTotal = counts.sum()
        if (weekTotal == 0) return Stats()
        val top = byApp.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(3)
            .map { it.key to it.value }
        return Stats(
            todayPauses = todayPauses,
            todaySeconds = (todayMs / 1000f).roundToInt(),
            weekPauses = weekTotal,
            dailyCounts = counts.toList(),
            topApps = top,
            todaySteppedAway = todaySteppedAway,
            weekSteppedAway = weekSteppedAway,
        )
    }

    internal fun parseEvents(raw: String?, wallNow: Long): List<Event> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val at = parts[0].toLongOrNull() ?: return@mapNotNull null
            val dur = parts[1].toLongOrNull() ?: return@mapNotNull null
            val pkg = parts[2].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val steppedAway = parts.getOrNull(3) == "1"
            if (wallNow - at in 0..STATS_KEEP_MS) Event(at, dur, pkg, steppedAway) else null
        }.toList()
    }

    private fun encodeEvents(events: List<Event>): String =
        events.joinToString("\n") {
            if (it.steppedAway) "${it.atMs}\t${it.durationMs}\t${it.pkg}\t1"
            else "${it.atMs}\t${it.durationMs}\t${it.pkg}"
        }

    /** The colour used by the last pause, so Random avoids repeating it and In order carries on from it. */
    fun lastPalette(c: Context): BreathPalette? = prefs(c).getString(PALETTE, null)?.let { key -> BreathPalette.entries.firstOrNull { it.key == key } }

    fun savePalette(c: Context, palette: BreathPalette) { prefs(c).edit().putString(PALETTE, palette.key).apply() }
}
