package me.kavishdevar.librepods.presentation.screens

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import me.kavishdevar.librepods.flow.dictation.ui.FlowAppParts
import me.kavishdevar.librepods.flow.dictation.ui.FlowRowKind
import me.kavishdevar.librepods.presentation.components.LiquidSegments
import me.kavishdevar.librepods.presentation.components.StyledSwitch
import me.kavishdevar.librepods.presentation.glint.RowIconTile
import me.kavishdevar.librepods.presentation.glint.RowIcons
import me.kavishdevar.librepods.presentation.glint.SymbolText

/** The AirPods tab's own row icons, sliding selector, switch and arrow, handed to the Flow tab. */
internal val appFlowParts = FlowAppParts(
    rowIcon = { kind ->
        val icon = when (kind) {
            FlowRowKind.KEYS -> RowIcons.Key
            FlowRowKind.MODELS -> RowIcons.Sliders
            FlowRowKind.OFFLINE_MODEL -> RowIcons.Smartphone
            FlowRowKind.LOOK -> RowIcons.Contrast
            FlowRowKind.SHORTCUTS -> RowIcons.Press
            FlowRowKind.INSIGHTS -> RowIcons.Report
        }
        RowIconTile(icon, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface.luminance() < 0.5f)
    },
    selector = { options, selected, onSelect ->
        // The same track and drop colours as the listening-mode selector.
        val dark = isSystemInDarkTheme()
        LiquidSegments(
            options = options, selected = selected, onSelect = onSelect,
            track = if (dark) Color(0xFF1C1C1E) else Color(0xFFE3E3E8),
            thumb = if (dark) Color(0xBF5C5A5F) else Color.White,
        )
    },
    switch = { checked, onCheckedChange -> StyledSwitch(checked = checked, onCheckedChange = onCheckedChange) },
    rowArrow = {
        SymbolText(text = "􀯻", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(0.6f))
    },
)
