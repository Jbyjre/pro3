package me.kavishdevar.librepods.flow.dictation.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.kavishdevar.librepods.flow.asr.model.DictationSession
import me.kavishdevar.librepods.flow.asr.storage.FlowInsightsCalculator
import me.kavishdevar.librepods.flow.dictation.bridge.FlowHostBridge
import me.kavishdevar.librepods.flow.dictation.overlay.formatElapsed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-height, non-truncated transcript reader sheet for past Flow recordings.
 * Lets Jake read long dictations cleanly (zero triple-dot cutoff), select/highlight text,
 * compare Cleaned vs Raw wording, replay audio, copy, share, re-transcribe, re-clean, or delete.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowTranscriptReaderSheet(
    session: DictationSession,
    isPlaying: Boolean,
    palette: FlowPalette,
    onPlayToggle: () -> Unit,
    onReTranscribe: () -> Unit,
    onRePolish: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val hasDistinctRaw = session.rawTranscript.isNotBlank() &&
        session.polishedTranscript.isNotBlank() &&
        session.rawTranscript.trim() != session.polishedTranscript.trim()
    var showRaw by remember(session.id) { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf(false) }

    val displayedText = if (showRaw && hasDistinctRaw) session.rawTranscript else session.bestText
    val wordCount = remember(displayedText) { FlowInsightsCalculator.countWords(displayedText) }
    val timeLabel = remember(session.createdAtMs) {
        SimpleDateFormat("EEE, MMM d · h:mm a", Locale.getDefault()).format(Date(session.createdAtMs))
    }
    val wpm = remember(wordCount, session.durationMs) {
        val mins = session.durationMs / 60_000.0
        if (mins >= 0.05 && wordCount > 0) (wordCount / mins).toInt() else 0
    }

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
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHeader(
                title = session.targetAppName ?: "Flow recording",
                subtitle = "$timeLabel · ${formatElapsed(session.durationMs)}",
                palette = palette,
                onDismiss = onDismiss,
            )

            // Metadata pills
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MiniBadge("$wordCount words", palette.accent, palette.accentSoft)
                if (wpm > 0) {
                    MiniBadge("$wpm WPM", palette.secondary, palette.surfaceElevated)
                }
                session.winningEngine?.let {
                    MiniBadge(it.label, palette.secondary, palette.surfaceElevated)
                }
                session.keyLabelUsed?.let {
                    MiniBadge(it, palette.secondary, palette.surfaceElevated)
                }
            }

            // Audio replay bar
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.6.dp, palette.line.copy(alpha = 0.55f), RoundedCornerShape(20.dp)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onPlayToggle)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (isPlaying) palette.accent else palette.surfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Close else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Stop playback" else "Play recording",
                            tint = if (isPlaying) Color(0xFF0A0C10) else palette.ink,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    SessionWaveformStrip(
                        peaks = session.waveformPeaks,
                        playing = isPlaying,
                        accent = palette.accent,
                        muted = palette.secondary,
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp),
                    )
                    Text(
                        text = formatElapsed(session.durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.secondary,
                    )
                }
            }

            // Optional Cleaned vs Raw comparison toggle so Jake can verify meaning never changed
            if (hasDistinctRaw) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(50))
                        .background(palette.surfaceElevated)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(false to "Cleaned", true to "Raw original").forEach { (isRawOption, label) ->
                        val active = showRaw == isRawOption
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(50))
                                .background(if (active) palette.surface else Color.Transparent)
                                .clickable { showRaw = isRawOption }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = if (active) palette.ink else palette.secondary,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            // Full non-truncated selectable transcript
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.6.dp, palette.line.copy(alpha = 0.55f), RoundedCornerShape(24.dp)),
            ) {
                SelectionContainer {
                    Text(
                        text = displayedText.ifBlank {
                            session.errorMessage ?: "No transcript text saved yet. Tap Re-transcribe to process this audio."
                        },
                        color = if (displayedText.isNotBlank()) palette.ink else palette.warningAmber,
                        style = MaterialTheme.typography.bodyLarge,
                        lineHeight = 25.sp,
                        modifier = Modifier.padding(18.dp),
                    )
                }
            }

            // Primary actions: Copy all & Share
            if (displayedText.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            FlowHostBridge.copyToClipboard(context, displayedText)
                            copiedNotice = true
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color.White),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(if (copiedNotice) "Copied" else "Copy all", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, displayedText)
                                }
                                context.startActivity(
                                    Intent.createChooser(send, "Share transcript")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = "Share transcript", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Share")
                    }
                }
            }

            // Secondary actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onReTranscribe()
                    },
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.size(5.dp))
                    Text("Re-transcribe")
                }
                if (session.bestText.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onRePolish()
                        },
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Re-clean")
                    }
                }
                IconButton(
                    onClick = {
                        onDelete()
                        onDismiss()
                    },
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete recording", tint = palette.dangerRed)
                }
            }
        }
    }
}
