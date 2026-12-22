package me.kavishdevar.librepods.presentation.screens

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import me.kavishdevar.librepods.presentation.glint.GlintComfort
import me.kavishdevar.librepods.presentation.theme.sectionHeader

/**
 * Breathe wears the same colours as the AirPods tab (grouped-list page, white or graphite cards,
 * iOS blue for what is selected), so the saved breathing colour is the only strong colour here.
 */
internal data class BreatheColors(val background: Color, val surface: Color, val ink: Color, val secondary: Color, val line: Color, val accent: Color)

@Composable
internal fun breatheColors(): BreatheColors = MaterialTheme.colorScheme.let {
    BreatheColors(it.surfaceContainer, it.surface, it.onSurface, it.onSurface.copy(alpha = 0.62f), it.onSurface.copy(alpha = 0.12f), it.primary)
}

/** The corner every card on the AirPods tab has. */
internal val BreatheCardShape = RoundedCornerShape(28.dp)

/** A section heading, drawn as the AirPods tab draws its own. */
@Composable
internal fun BreatheSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, color = MaterialTheme.colorScheme.sectionHeader, style = MaterialTheme.typography.labelSmallEmphasized,
        modifier = modifier.padding(horizontal = 16.dp).semantics { heading() })
}

/** Observe comfort changes instead of leaving a remembered animation setting stale. */
@Composable
internal fun rememberBreatheReducedMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember { mutableStateOf(GlintComfort.reduceMotion(context)) }
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == GlintComfort.PREF_REDUCE_MOTION) reduced = GlintComfort.reduceMotion(context)
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { reduced = GlintComfort.reduceMotion(context) }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        context.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            context.contentResolver.unregisterContentObserver(observer)
        }
    }
    return reduced
}
