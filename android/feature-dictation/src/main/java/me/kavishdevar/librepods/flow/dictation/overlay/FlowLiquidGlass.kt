package me.kavishdevar.librepods.flow.dictation.overlay

import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.lang.reflect.Method
import kotlin.math.max

/**
 * Self-contained platform cross-window blur wrapper mirroring `pro`'s `SystemBlur.kt`
 * without introducing a circular dependency from `:feature-dictation` into `:app`.
 *
 * Fails silently (`create()` returns `null`) inside Robolectric or on devices with blur disabled.
 */
internal class FlowSystemBlur private constructor(
    private val drawable: Drawable,
    private val setBlurRadius: Method,
    private val setCornerRadius: Method,
    private val setColor: Method,
) {
    private var lastRadius = -1
    private var lastCorner = -1f
    private var lastColor = 0

    fun applyTo(view: View, blurRadiusPx: Int, cornerRadiusPx: Float, tintArgb: Int) {
        if (blurRadiusPx != lastRadius) {
            runCatching { setBlurRadius.invoke(drawable, blurRadiusPx); lastRadius = blurRadiusPx }
        }
        if (cornerRadiusPx != lastCorner) {
            runCatching { setCornerRadius.invoke(drawable, cornerRadiusPx); lastCorner = cornerRadiusPx }
        }
        if (tintArgb != lastColor) {
            runCatching { setColor.invoke(drawable, tintArgb); lastColor = tintArgb }
        }
        if (view.background !== drawable) {
            runCatching { view.background = drawable }
        }
    }

    fun clearFrom(view: View) {
        runCatching {
            setBlurRadius.invoke(drawable, 0)
            lastRadius = 0
            drawable.setVisible(false, false)
            if (view.background === drawable) view.background = null
        }
    }

    @Suppress("unused")
    fun draw(canvas: Canvas, width: Int, height: Int) {
        if (!canvas.isHardwareAccelerated) return
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
    }

    companion object {
        private const val TAG = "FlowSystemBlur"

        fun isEnabled(windowManager: WindowManager?): Boolean = runCatching {
            windowManager?.isCrossWindowBlurEnabled == true
        }.getOrDefault(false)

        fun create(view: View): FlowSystemBlur? = runCatching {
            val viewRoot = view.rootView?.parent ?: return@runCatching null
            if (viewRoot.javaClass.name != "android.view.ViewRootImpl") return@runCatching null
            val factory = viewRoot.javaClass.getMethod("createBackgroundBlurDrawable")
            val drawable = factory.invoke(viewRoot) as? Drawable ?: return@runCatching null
            val cls = drawable.javaClass
            FlowSystemBlur(
                drawable = drawable,
                setBlurRadius = cls.getMethod("setBlurRadius", Int::class.javaPrimitiveType),
                setCornerRadius = cls.getMethod("setCornerRadius", Float::class.javaPrimitiveType),
                setColor = cls.getMethod("setColor", Int::class.javaPrimitiveType),
            )
        }.onFailure {
            Log.d(TAG, "System blur unavailable: ${it.javaClass.simpleName}")
        }.getOrNull()
    }
}

/**
 * Apple-style **Liquid Glass** modifier faithfully mirroring `pro`'s AirPods Settings button
 * (`StyledIconButton.kt` + `Glass.kt` + `GlintLight.rim()`):
 * - Translucent smoked dark (`0xA816171C -> 0xC40B0C10`) or crisp frosted light (`0xCCFFFFFF -> 0xDCEFF1F6`) tint
 * - Overhead thick-glass top sheen & wide specular reflection bloom
 * - Signature inner refraction rim band (`clipPath` + thick soft overhead stroke)
 * - Sharp overhead rim light + opposite bottom caustic catch-light
 * - Optional subtle accent glow ring while actively recording
 * - Contact + ambient shadow with crisp Reduce Transparency opaque fallback
 */
internal fun Modifier.flowLiquidGlass(
    shape: Shape = RoundedCornerShape(28.dp),
    dark: Boolean = true,
    solid: Boolean = false,
    accentGlow: Color = Color.Transparent,
    hasBlurredWindow: Boolean = false,
    elevation: Dp = 12.dp,
): Modifier {
    val shadowModifier = if (elevation > 0.dp) {
        this.shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = if (dark) 0.45f else 0.18f),
            spotColor = Color.Black.copy(alpha = if (dark) 0.55f else 0.22f),
        )
    } else {
        this
    }
    return shadowModifier
        .drawWithContent {
            val outlineObj = shape.createOutline(size, layoutDirection, this)
            val bounds = Rect(Offset.Zero, size)
            val path = Path().apply {
                when (outlineObj) {
                    is Outline.Rounded -> addRoundRect(outlineObj.roundRect)
                    is Outline.Rectangle -> addRect(outlineObj.rect)
                    is Outline.Generic -> addPath(outlineObj.path)
                }
            }

            // 1. Translucent tint (or opaque legible fill when Reduce Transparency is on)
            val fillTop = when {
                solid && dark -> Color(0xF51A1A1E)
                solid -> Color(0xF8FFFFFF)
                dark && hasBlurredWindow -> Color(0x9E14151A)
                dark -> Color(0xCC16171C)
                hasBlurredWindow -> Color(0xC2FFFFFF)
                else -> Color(0xE0FFFFFF)
            }
            val fillBottom = when {
                solid && dark -> Color(0xF80D0D10)
                solid -> Color(0xFCF3F4F8)
                dark && hasBlurredWindow -> Color(0xBA090A0E)
                dark -> Color(0xE00A0B0F)
                hasBlurredWindow -> Color(0xD4F0F2F7)
                else -> Color(0xEAF0F2F7)
            }
            drawPath(path, Brush.verticalGradient(listOf(fillTop, fillBottom), 0f, size.height))

            if (!solid) {
                clipPath(path) {
                    // 2. Thick-glass top sheen
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.White.copy(alpha = if (dark) 0.14f else 0.55f), Color.Transparent),
                            startY = 0f,
                            endY = size.height * 0.55f,
                        ),
                        topLeft = Offset.Zero,
                        size = size,
                    )
                    // 3. Overhead specular reflection band
                    val bandH = (size.height * 0.44f).coerceAtMost(56f * density)
                    val cx = size.width * 0.5f
                    val cy = bandH * 0.22f
                    val rx = max(size.width * 0.46f, 22f)
                    withTransform({ scale(1f, bandH / (2f * rx), pivot = Offset(cx, cy)) }) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color.White.copy(alpha = if (dark) 0.16f else 0.65f), Color.Transparent),
                                center = Offset(cx, cy),
                                radius = rx,
                            ),
                            radius = rx,
                            center = Offset(cx, cy),
                        )
                    }
                    // 4. Subtle bottom inner depth shadow
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = if (dark) 0.22f else 0.06f)),
                            startY = size.height * 0.68f,
                            endY = size.height,
                        ),
                        topLeft = Offset.Zero,
                        size = size,
                    )
                    // 5. Signature AirPods Settings button thick-glass inner refraction band
                    val strokePx = max(1.2f * density, 1f)
                    drawPath(
                        path = path,
                        brush = Brush.linearGradient(
                            0f to Color.White.copy(alpha = if (dark) 0.28f else 0.62f),
                            0.24f to Color.Transparent,
                            start = Offset(bounds.center.x, 0f),
                            end = Offset(bounds.center.x, bounds.height),
                        ),
                        style = Stroke(width = strokePx * 4.2f),
                    )
                    if (accentGlow.alpha > 0.01f) {
                        drawPath(
                            path = path,
                            brush = Brush.radialGradient(
                                colors = listOf(accentGlow.copy(alpha = 0.20f), Color.Transparent),
                                center = Offset(bounds.center.x, bounds.center.y),
                                radius = max(bounds.maxDimension * 0.65f, 24f),
                            ),
                            blendMode = BlendMode.Plus,
                        )
                    }
                }
            }

            // 6. Content rendered cleanly on top of glass surface
            drawContent()

            // 7. Crisp overhead specular rim + bottom caustic catch-light
            val strokePx = max(1.15f * density, 1f)
            val rimAlpha = if (solid) 0.35f else if (dark) 0.72f else 0.92f
            val causticAlpha = if (solid) 0.14f else if (dark) 0.24f else 0.48f
            val rimBrush = if (accentGlow.alpha > 0.05f) {
                Brush.linearGradient(
                    0f to Color.White.copy(alpha = rimAlpha),
                    0.32f to accentGlow.copy(alpha = 0.55f),
                    0.72f to accentGlow.copy(alpha = 0.22f),
                    1f to Color.White.copy(alpha = causticAlpha),
                    start = Offset(bounds.center.x, 0f),
                    end = Offset(bounds.center.x, bounds.height),
                )
            } else {
                Brush.linearGradient(
                    0f to Color.White.copy(alpha = rimAlpha),
                    0.30f to Color.White.copy(alpha = rimAlpha * 0.14f),
                    0.70f to Color.White.copy(alpha = rimAlpha * 0.08f),
                    1f to Color.White.copy(alpha = causticAlpha),
                    start = Offset(bounds.center.x, 0f),
                    end = Offset(bounds.center.x, bounds.height),
                )
            }
            drawPath(path, brush = rimBrush, style = Stroke(width = strokePx))
            drawPath(
                path = path,
                color = if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.12f),
                style = Stroke(width = strokePx * 0.55f),
            )
        }
        .then(
            if (solid) Modifier.border(0.8.dp, if (dark) Color.White.copy(alpha = 0.4f) else Color.Black.copy(alpha = 0.35f), shape)
            else Modifier
        )
}

/** Convenience helper computing a crisp rounded corner radius for `FlowSystemBlur`. */
internal fun roundedPathCornerPx(size: Size, dpRadius: Float, density: Float): Float =
    (dpRadius * density).coerceAtMost(size.minDimension / 2f)

/** Builds a smooth rounded rectangle [RoundRect] for glass previews. */
@Suppress("unused")
internal fun glassRoundRect(rect: Rect, radiusPx: Float): RoundRect =
    RoundRect(rect, CornerRadius(radiusPx, radiusPx))
