package me.kavishdevar.librepods.flow.dictation.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle

/**
 * Elevation tiers matching `liquid-glass-universal` and `pro`'s `GlassSurface.kt`.
 * Smaller floating controls carry stronger relative shadows so they read as lifted off the studio canvas.
 */
enum class FlowGlassTier(val blur: Dp, val refraction: Dp, val shadowElevation: Dp) {
    /** Inline chips, segmented controls, and transcript preview trays. */
    Inline(10.dp, 10.dp, 4.dp),
    /** Elevated floating cards and toolbars. */
    Card(20.dp, 18.dp, 10.dp),
    /** Small freely floating primary orb / CTA: strongest shadow relative to footprint. */
    Floating(24.dp, 16.dp, 16.dp),
}

private val OverheadRimStyle = HighlightStyle.Default(angle = 90f, falloff = 2.2f)

private val isRobolectricRuntime: Boolean by lazy {
    Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
}

/**
 * Real GPU AGSL Liquid Glass modifier for Flow's studio hero & floating controls using Kyant `backdrop`
 * (`vibrancy` + `blur` + Snell's-law edge `lens` refraction + overhead specular rim light).
 *
 * - Matches `pro`'s `GlintLight.rim()` overhead lighting angle (never tilted 45 deg diagonal).
 * - Automatically falls back to crisp opaque tint + 1 dp border when Reduce Transparency is on (`solid = true`).
 * - Safely skips AGSL RuntimeShader lens pass inside Robolectric unit/screenshot tests while preserving
 *   full translucent glass gradient + overhead specular rim light.
 */
fun Modifier.flowBackdropGlass(
    backdrop: Backdrop,
    dark: Boolean,
    solid: Boolean = false,
    shape: Shape = RoundedCornerShape(24.dp),
    tier: FlowGlassTier = FlowGlassTier.Card,
    tint: Color = defaultFlowGlassTint(dark, solid),
): Modifier {
    val shadowMod = if (tier.shadowElevation > 0.dp && !solid) {
        this.shadow(
            elevation = tier.shadowElevation,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = if (dark) 0.42f else 0.14f),
            spotColor = Color.Black.copy(alpha = if (dark) 0.52f else 0.18f),
        )
    } else {
        this
    }

    if (solid || isRobolectricRuntime) {
        val rimBrush = Brush.verticalGradient(
            if (dark) {
                listOf(Color.White.copy(alpha = if (solid) 0.52f else 0.34f), Color.White.copy(alpha = if (solid) 0.30f else 0.10f))
            } else {
                listOf(Color.White.copy(alpha = 0.92f), Color.Black.copy(alpha = if (solid) 0.35f else 0.12f))
            }
        )
        return shadowMod
            .background(tint, shape)
            .border(if (solid) 1.dp else 0.85.dp, rimBrush, shape)
    }

    return shadowMod.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(tier.blur.toPx())
            lens(
                refractionHeight = tier.refraction.toPx(),
                refractionAmount = (tier.refraction * 1.6f).toPx(),
                depthEffect = true,
                chromaticAberration = true,
            )
        },
        highlight = {
            Highlight.Default.copy(
                alpha = if (dark) 0.58f else 0.88f,
                style = OverheadRimStyle,
            )
        },
        onDrawSurface = { drawRect(tint) },
    )
}

fun defaultFlowGlassTint(dark: Boolean, solid: Boolean): Color = when {
    solid -> if (dark) Color(0xFF1C1C1E) else Color(0xFFF7F7F9)
    dark -> Color(0xFF1C1C1E).copy(alpha = 0.50f)
    else -> Color.White.copy(alpha = 0.58f)
}
