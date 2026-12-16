package me.kavishdevar.librepods.flow.dictation.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * Cohesive dark-first Material 3 Expressive / One UI 9 color palette matching `pro`'s Breathe & Phone tabs.
 */
@Immutable
data class FlowPalette(
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val ink: Color,
    val secondary: Color,
    val line: Color,
    val accent: Color,
    val accentSoft: Color,
    val privacyGreen: Color,
    val warningAmber: Color,
    val dangerRed: Color,
    val polishViolet: Color,
)

@Composable
fun rememberFlowPalette(): FlowPalette {
    val surfaceLum = MaterialTheme.colorScheme.surface.luminance()
    val dark = surfaceLum < 0.5f || isSystemInDarkTheme() && surfaceLum < 0.6f
    return if (dark) {
        FlowPalette(
            dark = true,
            background = Color(0xFF0A0C10),
            surface = Color(0xFF141820),
            surfaceElevated = Color(0xFF1C222D),
            ink = Color(0xFFF5F7FB),
            secondary = Color(0xFF9AA4B5),
            line = Color(0xFF252C38),
            accent = Color(0xFF56B4FF),
            accentSoft = Color(0x2656B4FF),
            privacyGreen = Color(0xFF4ADE80),
            warningAmber = Color(0xFFFBBF24),
            dangerRed = Color(0xFFF87171),
            polishViolet = Color(0xFFB39DFF),
        )
    } else {
        FlowPalette(
            dark = false,
            background = Color(0xFFF4F6FA),
            surface = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFEBF0F7),
            ink = Color(0xFF0F131A),
            secondary = Color(0xFF576275),
            line = Color(0xFFDDE3EC),
            accent = Color(0xFF0B6EFD),
            accentSoft = Color(0x1A0B6EFD),
            privacyGreen = Color(0xFF16A34A),
            warningAmber = Color(0xFFD97706),
            dangerRed = Color(0xFFDC2626),
            polishViolet = Color(0xFF6D28D9),
        )
    }
}

/**
 * 14-bar live whisper-reactive waveform rendered on the Flow hero stage.
 * Zero idle animation when not listening (`isActive == false`) to preserve 120 Hz battery budget.
 */
@Composable
fun FlowHeroWaveform(
    bars: List<Float>,
    isActive: Boolean,
    accent: Color,
    idleColor: Color,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val count = 14
    val animatedBars = List(count) { idx ->
        val raw = if (isActive) bars.getOrElse(idx) { 0.1f }.coerceIn(0.10f, 1f) else idleBarHeight(idx)
        if (reduceMotion) raw
        else animateFloatAsState(
            targetValue = raw,
            animationSpec = spring(dampingRatio = 0.68f, stiffness = 460f),
            label = "hero-bar-$idx",
        ).value
    }
    Canvas(modifier = modifier) {
        val gap = 5.dp.toPx()
        val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(3f)
        val cy = size.height / 2f
        for (i in 0 until count) {
            val level = animatedBars[i]
            val h = (size.height * level).coerceAtLeast(4.dp.toPx())
            val x = i * (barW + gap)
            val color = if (isActive) accent.copy(alpha = 0.45f + 0.55f * level) else idleColor
            drawRoundRect(
                color = color,
                topLeft = Offset(x, cy - h / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

/**
 * Compact static waveform strip extracted from a durable WAV session for replay cards in the Recovery Drawer.
 */
@Composable
fun SessionWaveformStrip(
    peaks: List<Float>,
    playing: Boolean,
    accent: Color,
    muted: Color,
    modifier: Modifier = Modifier,
) {
    val sample = if (peaks.isNotEmpty()) peaks else List(28) { idx -> idleBarHeight(idx % 14) }
    Canvas(modifier = modifier) {
        val count = sample.size.coerceAtMost(36)
        if (count <= 0) return@Canvas
        val gap = 2.dp.toPx()
        val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val cy = size.height / 2f
        for (i in 0 until count) {
            val v = sample[i].coerceIn(0.12f, 1f)
            val h = (size.height * v).coerceAtLeast(3.dp.toPx())
            val x = i * (barW + gap)
            drawRoundRect(
                color = if (playing) accent else muted.copy(alpha = 0.35f + 0.45f * v),
                topLeft = Offset(x, cy - h / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

private fun idleBarHeight(index: Int): Float = when (index) {
    0, 13 -> 0.16f
    1, 12 -> 0.24f
    2, 11 -> 0.34f
    3, 10 -> 0.28f
    4, 9 -> 0.46f
    5, 8 -> 0.62f
    6, 7 -> 0.42f
    else -> 0.22f
}
