package me.kavishdevar.librepods.flow.asr.storage

import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.model.SessionStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Aggregated voice dictation usage metrics rendered on Flow's Insights & Usage sheet.
 */
data class FlowInsights(
    val totalWords: Int = 0,
    val totalCharacters: Int = 0,
    val todayWords: Int = 0,
    val weekWords: Int = 0,
    val totalSessions: Int = 0,
    val totalSpeakingMs: Long = 0L,
    val estimatedMinutesSaved: Double = 0.0,
    val averageWpm: Int = 0,
    val longestSessionWords: Int = 0,
    val longestSessionDurationMs: Long = 0L,
    val dailyWordCounts: List<Pair<String, Int>> = emptyList(),
    val topApps: List<Pair<String, Int>> = emptyList(),
    val topEngines: List<Pair<String, Int>> = emptyList(),
)

object FlowInsightsCalculator {
    private const val TYPING_BASELINE_WPM = 40.0

    fun compute(
        sessions: List<DictationSession>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): FlowInsights {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val last7Days = (6 downTo 0).map { offset -> today.minusDays(offset.toLong()) }
        val dailyMap = last7Days.associateWith { 0 }.toMutableMap()

        val valid = sessions.filter { it.status == SessionStatus.COMPLETED && it.bestText.isNotBlank() }
        if (valid.isEmpty()) {
            return FlowInsights(
                dailyWordCounts = last7Days.map { it.shortDayLabel() to 0 },
            )
        }

        var totalWords = 0
        var totalChars = 0
        var totalSpeakingMs = 0L
        var longestWords = 0
        var longestMs = 0L
        var todayWords = 0
        var weekWords = 0
        val appWords = mutableMapOf<String, Int>()
        val engineCounts = mutableMapOf<String, Int>()

        for (session in valid) {
            val text = session.bestText.trim()
            val words = countWords(text)
            if (words <= 0) continue

            totalWords += words
            totalChars += text.length
            totalSpeakingMs += session.durationMs.coerceAtLeast(0L)
            if (words > longestWords) longestWords = words
            if (session.durationMs > longestMs) longestMs = session.durationMs

            val day = Instant.ofEpochMilli(session.createdAtMs).atZone(zoneId).toLocalDate()
            if (day == today) todayWords += words
            if (day in dailyMap) {
                dailyMap[day] = (dailyMap[day] ?: 0) + words
                weekWords += words
            }

            val appName = session.targetAppName?.takeIf { it.isNotBlank() } ?: "Flow"
            appWords[appName] = (appWords[appName] ?: 0) + words

            val engineName = session.winningEngine?.label ?: "Unknown"
            engineCounts[engineName] = (engineCounts[engineName] ?: 0) + 1
        }

        val speakingMinutes = totalSpeakingMs / 60_000.0
        val avgWpm = if (speakingMinutes >= 0.05) (totalWords / speakingMinutes).toInt().coerceIn(0, 400) else 0
        val minutesSaved = ((totalWords / TYPING_BASELINE_WPM) - speakingMinutes).coerceAtLeast(0.0)

        return FlowInsights(
            totalWords = totalWords,
            totalCharacters = totalChars,
            todayWords = todayWords,
            weekWords = weekWords,
            totalSessions = valid.size,
            totalSpeakingMs = totalSpeakingMs,
            estimatedMinutesSaved = minutesSaved,
            averageWpm = avgWpm,
            longestSessionWords = longestWords,
            longestSessionDurationMs = longestMs,
            dailyWordCounts = last7Days.map { it.shortDayLabel() to (dailyMap[it] ?: 0) },
            topApps = appWords.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value },
            topEngines = engineCounts.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value },
        )
    }

    fun countWords(text: String): Int =
        text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    private fun LocalDate.shortDayLabel(): String =
        dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
}
