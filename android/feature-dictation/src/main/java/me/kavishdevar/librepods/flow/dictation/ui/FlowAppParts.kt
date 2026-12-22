package me.kavishdevar.librepods.flow.dictation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Which settings row a picture is for, so the app can draw it with its own icon set. */
enum class FlowRowKind { KEYS, MODELS, OFFLINE_MODEL, LOOK, SHORTCUTS, INSIGHTS }

/**
 * The pieces Flow borrows from the app, so it is drawn with exactly what the AirPods tab uses:
 * the glass row icon, the sliding selector and the iOS switch. This module cannot see the app's
 * code, so the app hands them in. The defaults keep the module usable on its own (tests).
 */
@Immutable
class FlowAppParts(
    val rowIcon: @Composable (FlowRowKind) -> Unit,
    val selector: @Composable (options: List<String>, selected: Int, onSelect: (Int) -> Unit) -> Unit,
    val switch: @Composable (checked: Boolean, onCheckedChange: (Boolean) -> Unit) -> Unit,
    val rowArrow: @Composable () -> Unit,
)

val LocalFlowAppParts = staticCompositionLocalOf {
    FlowAppParts(
        rowIcon = { PlainRowIcon(it) },
        selector = { options, selected, onSelect -> PlainSelector(options, selected, onSelect) },
        switch = { checked, onChange -> Switch(checked = checked, onCheckedChange = onChange) },
        rowArrow = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.size(22.dp),
            )
        },
    )
}

@Composable
private fun PlainRowIcon(kind: FlowRowKind) {
    val ink = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .size(30.dp)
            .background(ink.copy(alpha = 0.08f), RoundedCornerShape(9.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = when (kind) {
                FlowRowKind.KEYS -> Icons.Outlined.Lock
                FlowRowKind.MODELS -> Icons.Outlined.Build
                FlowRowKind.OFFLINE_MODEL -> Icons.Outlined.Star
                FlowRowKind.LOOK -> Icons.Outlined.Settings
                FlowRowKind.SHORTCUTS -> Icons.Outlined.Info
                FlowRowKind.INSIGHTS -> Icons.AutoMirrored.Outlined.List
            },
            contentDescription = null,
            tint = ink.copy(alpha = 0.88f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun PlainSelector(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val pill = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (dark) Color(0xFF1C1C1E) else Color(0xFFE3E3E8), pill)
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, label ->
            val on = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(pill)
                    .background(if (!on) Color.Transparent else if (dark) Color(0xBF5C5A5F) else Color.White)
                    .border(
                        0.75.dp,
                        Brush.verticalGradient(listOf(Color.White.copy(alpha = if (!on) 0f else if (dark) 0.22f else 0.65f), Color.Transparent)),
                        pill,
                    )
                    .selectable(selected = on, role = Role.RadioButton) { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (on) 1f else 0.65f),
                    fontSize = 15.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}
