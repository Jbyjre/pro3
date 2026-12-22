package me.kavishdevar.librepods.flow.dictation.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * Product-aligned color palette derived directly from `pro`'s [MaterialTheme.colorScheme]
 * so the Flow tab blends 1:1 with the AirPods & Phone tabs in Apple Glass dark/light AND M3E themes.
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
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    return if (dark) {
        FlowPalette(
            dark = true,
            background = scheme.surfaceContainer,
            surface = scheme.surface,
            surfaceElevated = scheme.surfaceContainerHigh,
            ink = scheme.onSurface,
            secondary = scheme.onSurfaceVariant,
            line = scheme.outlineVariant,
            accent = scheme.primary,
            accentSoft = scheme.primary.copy(alpha = 0.18f),
            privacyGreen = Color(0xFF34C759),
            warningAmber = Color(0xFFFF9F0A),
            dangerRed = Color(0xFFFF453A),
            polishViolet = Color(0xFFBF5AF2),
        )
    } else {
        FlowPalette(
            dark = false,
            background = scheme.surfaceContainer,
            surface = scheme.surface,
            surfaceElevated = scheme.surfaceContainerHigh,
            ink = scheme.onSurface,
            secondary = scheme.onSurfaceVariant,
            line = scheme.outlineVariant,
            accent = scheme.primary,
            accentSoft = scheme.primary.copy(alpha = 0.12f),
            privacyGreen = Color(0xFF28A745),
            warningAmber = Color(0xFFD97706),
            dangerRed = Color(0xFFFF3B30),
            polishViolet = Color(0xFF8B5CF6),
        )
    }
}

/**
 * A soft pool of the accent colour behind the microphone button, so its glass has something to
 * bend. It fades to nothing, leaving the page the same colour as the AirPods tab.
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFlowGlow(dark: Boolean, accent: Color, active: Boolean) {
    val center = Offset(size.width * 0.5f, size.height * 0.68f)
    val radius = size.minDimension * 0.72f
    val strength = (if (dark) 0.22f else 0.14f) * (if (active) 1.5f else 1f)
    drawCircle(
        brush = Brush.radialGradient(listOf(accent.copy(alpha = strength), Color.Transparent), center = center, radius = radius),
        center = center,
        radius = radius,
    )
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

/** Text boxes as the AirPods tab draws them: a soft filled shape with no outline. */
internal val FlowFieldShape = RoundedCornerShape(14.dp)

@Composable
internal fun flowFieldColors(): TextFieldColors {
    val fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    return TextFieldDefaults.colors(
        focusedContainerColor = fill,
        unfocusedContainerColor = fill,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
    )
}
