package me.kavishdevar.librepods.flow.dictation.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.storage.FlowInsightsCalculator
import me.kavishdevar.librepods.flow.dictation.overlay.formatElapsed
import kotlin.math.roundToInt

/**
 * Apple-style **Insights & Usage** bottom sheet inside the Flow tab tracking word volume,
 * characters spoken, pace (WPM), time saved vs. typing, 7-day activity chart, top apps, and engines.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowInsightsSheet(
    sessions: List<DictationSession>,
    palette: FlowPalette,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val insights = remember(sessions) { FlowInsightsCalculator.compute(sessions) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.background,
        contentColor = palette.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SheetHeader(
                title = "Insights & Usage",
                subtitle = "Your private on-device dictation stats (never leaves your phone)",
                palette = palette,
                onDismiss = onDismiss,
            )

            if (insights.totalSessions == 0) {
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().border(0.6.dp, palette.line.copy(alpha = 0.55f), RoundedCornerShape(28.dp)),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("No completed dictations yet", color = palette.ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Start dictating with Flow and this page will track your total words, pace (WPM), time saved vs. typing, 7-day activity, and top apps.",
                            color = palette.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            } else {
                // Hero 2x2 metrics grid
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        InsightMetricCard(
                            label = "Total words",
                            value = formatNumber(insights.totalWords),
                            detail = "${insights.todayWords} today",
                            palette = palette,
                            modifier = Modifier.weight(1f),
                        )
                        InsightMetricCard(
                            label = "Time saved",
                            value = formatMinutesSaved(insights.estimatedMinutesSaved),
                            detail = "vs. 40 WPM typing",
                            palette = palette,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        InsightMetricCard(
                            label = "Average pace",
                            value = if (insights.averageWpm > 0) "${insights.averageWpm} WPM" else "—",
                            detail = "${formatElapsed(insights.totalSpeakingMs)} spoken",
                            palette = palette,
                            modifier = Modifier.weight(1f),
                        )
                        InsightMetricCard(
                            label = "Characters",
                            value = formatNumber(insights.totalCharacters),
                            detail = "${insights.totalSessions} dictations",
                            palette = palette,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // Today / 7-day / Dictations summary pill card
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().border(0.6.dp, palette.line.copy(alpha = 0.5f), RoundedCornerShape(28.dp)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MiniSummaryStat("Today", "${formatNumber(insights.todayWords)} w", palette)
                        MiniSummaryStat("Last 7 days", "${formatNumber(insights.weekWords)} w", palette)
                        MiniSummaryStat("Longest", "${formatNumber(insights.longestSessionWords)} w", palette)
                    }
                }

                // 7-day bar chart
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().border(0.6.dp, palette.line.copy(alpha = 0.5f), RoundedCornerShape(28.dp)),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("7-day activity", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                            val peakWords = insights.dailyWordCounts.maxOfOrNull { it.second } ?: 0
                            if (peakWords > 0) {
                                Text("Peak: ${formatNumber(peakWords)} w", style = MaterialTheme.typography.labelSmall, color = palette.secondary)
                            }
                        }
                        val maxCount = (insights.dailyWordCounts.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
                        val barColor = palette.accent
                        val trackColor = palette.line.copy(alpha = if (palette.dark) 0.35f else 0.55f)
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(104.dp),
                        ) {
                            val count = insights.dailyWordCounts.size.coerceAtLeast(1)
                            val slotW = size.width / count
                            val barW = (slotW * 0.44f).coerceIn(10f, 34.dp.toPx())
                            for ((idx, pair) in insights.dailyWordCounts.withIndex()) {
                                val frac = (pair.second.toFloat() / maxCount.toFloat()).coerceIn(0f, 1f)
                                val x = slotW * idx + (slotW - barW) / 2f
                                drawRoundRect(
                                    color = trackColor,
                                    topLeft = Offset(x, 0f),
                                    size = Size(barW, size.height),
                                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                                )
                                if (pair.second > 0) {
                                    val barH = (size.height * frac).coerceAtLeast(barW * 0.8f)
                                    drawRoundRect(
                                        color = barColor,
                                        topLeft = Offset(x, size.height - barH),
                                        size = Size(barW, barH),
                                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            insights.dailyWordCounts.forEach { (dayLabel, _) ->
                                Text(
                                    text = dayLabel.take(3),
                                    color = palette.secondary,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                // Top apps
                if (insights.topApps.isNotEmpty()) {
                    Surface(
                        color = palette.surface,
                        shape = RoundedCornerShape(28.dp),
                        modifier = Modifier.fillMaxWidth().border(0.6.dp, palette.line.copy(alpha = 0.5f), RoundedCornerShape(28.dp)),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("Top apps", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                            val maxAppWords = insights.topApps.maxOf { it.second }.coerceAtLeast(1)
                            insights.topApps.forEach { (app, words) ->
                                val ratio = (words.toFloat() / maxAppWords.toFloat()).coerceIn(0.05f, 1f)
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(app, color = palette.ink, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${formatNumber(words)} words", color = palette.secondary, style = MaterialTheme.typography.labelSmall)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(7.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(palette.surfaceElevated),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(ratio)
                                                .height(7.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(palette.accent),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Engines & Longest dictation
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().border(0.6.dp, palette.line.copy(alpha = 0.5f), RoundedCornerShape(28.dp)),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Engines & milestones", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        insights.topEngines.forEach { (engine, count) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(engine, color = palette.ink, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("$count ${if (count == 1) "use" else "uses"}", color = palette.secondary, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (insights.longestSessionWords > 0) {
                            HorizontalDivider(color = palette.line.copy(alpha = 0.6f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Longest dictation", color = palette.ink, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                Text(
                                    "${formatNumber(insights.longestSessionWords)} words · ${formatElapsed(insights.longestSessionDurationMs)}",
                                    color = palette.secondary,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun InsightMetricCard(
    label: String,
    value: String,
    detail: String,
    palette: FlowPalette,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = palette.surface,
        shape = RoundedCornerShape(28.dp),
        modifier = modifier.border(0.6.dp, palette.line.copy(alpha = 0.5f), RoundedCornerShape(28.dp)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(label, color = palette.secondary, style = MaterialTheme.typography.labelSmall)
            Text(value, color = palette.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = palette.secondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MiniSummaryStat(
    label: String,
    value: String,
    palette: FlowPalette,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, color = palette.ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(label, color = palette.secondary, fontSize = 11.sp)
    }
}

private fun formatMinutesSaved(minutes: Double): String = when {
    minutes <= 0.0 -> "0 min"
    minutes < 1.0 -> "<1 min"
    minutes < 60.0 -> "${minutes.roundToInt()} min"
    else -> {
        val hours = minutes / 60.0
        "%.1f hr".format(hours)
    }
}

private fun formatNumber(n: Int): String = "%,d".format(n)
