package me.kavishdevar.librepods.flow.dictation.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.KeyPolicy
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault

/**
 * Multi-Key Vendor Vault bottom sheet backed by Android Keystore AES-256-GCM + AtomicFile.
 * Exposes all four runtime key-selection strategies plus labeled Paid/ZDR badges and cooldown status.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowKeyVaultSheet(
    vault: FlowKeyVault,
    palette: FlowPalette,
    onDismiss: () -> Unit,
) {
    val snap by vault.state.collectAsState()
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    var showAddForm by remember { mutableStateOf(snap.keys.isEmpty()) }
    var vendor by remember { mutableStateOf(ApiVendor.GOOGLE_AI_STUDIO) }
    var label by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var customBaseUrl by remember { mutableStateOf("") }
    var paidTier by remember { mutableStateOf(false) }
    var zdrEnabled by remember { mutableStateOf(false) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "API Key Vault",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ink,
                    )
                    Text(
                        "Encrypted at rest with Android Keystore AES-256-GCM",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Key Vault", tint = palette.secondary)
                }
            }

            // Key selection strategy picker (all 4 options from Section 7).
            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Key-selection policy",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ink,
                    )
                    KeyPolicy.entries.forEach { policy ->
                        val selected = snap.policy == policy
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (selected) palette.accentSoft else Color.Transparent)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) palette.accent else palette.line,
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .clickable { vault.setPolicy(policy) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    policy.label,
                                    color = palette.ink,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    policy.summary,
                                    color = palette.secondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (selected) {
                                Icon(Icons.Filled.Check, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    if (snap.policy == KeyPolicy.ROUND_ROBIN_POOL) {
                        Text(
                            "Note: Google's Terms of Service prohibit multi-account free-tier rotation. Use Pool rotation only where permitted (e.g., separate paid projects or other vendors).",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.warningAmber,
                        )
                    }
                }
            }

            // Per-capability binding panel when Option 2 is active.
            if (snap.policy == KeyPolicy.PER_CAPABILITY && snap.keys.isNotEmpty()) {
                Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Per-capability key binding",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.ink,
                        )
                        KeyCapability.entries.forEach { cap ->
                            val boundId = snap.capabilityBindings[cap]
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(cap.label, style = MaterialTheme.typography.labelMedium, color = palette.secondary)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilterPill(
                                        text = "Auto",
                                        selected = boundId == null,
                                        palette = palette,
                                        onClick = { vault.bindCapability(cap, null) },
                                    )
                                    snap.keys.filter { it.enabled }.forEach { entry ->
                                        FilterPill(
                                            text = "${entry.label} (${entry.vendor.displayName.substringBefore(' ')})",
                                            selected = boundId == entry.id,
                                            palette = palette,
                                            onClick = { vault.bindCapability(cap, entry.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Stored keys list.
            Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "Saved keys (${snap.keys.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.ink,
                        )
                        TextButton(onClick = { showAddForm = !showAddForm }) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(if (showAddForm) "Hide form" else "Add key")
                        }
                    }

                    if (snap.keys.isEmpty()) {
                        Text(
                            "No keys saved yet. Add a free Google AI Studio key for live Gemini streaming, or a Groq key for fast sharpening.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondary,
                        )
                    } else {
                        snap.keys.forEachIndexed { idx, entry ->
                            val isActive = snap.activeKeyByVendor[entry.vendor] == entry.id
                            val cooling = entry.isCoolingDown()
                            if (idx > 0) HorizontalDivider(color = palette.line)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { vault.setActiveKey(entry.vendor, entry.id) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            entry.label,
                                            color = palette.ink,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (isActive) {
                                            MiniBadge("Active", palette.accent, palette.accentSoft)
                                        }
                                        if (entry.paidTier) {
                                            MiniBadge("Paid", palette.privacyGreen, palette.privacyGreen.copy(alpha = 0.16f))
                                        }
                                        if (entry.zdrEnabled) {
                                            MiniBadge("ZDR", palette.polishViolet, palette.polishViolet.copy(alpha = 0.18f))
                                        }
                                    }
                                    Text(
                                        "${entry.vendor.displayName} · ${entry.maskedSecret()}",
                                        color = palette.secondary,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    if (cooling) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                "Cooling down · ${entry.lastError.orEmpty()}",
                                                color = palette.warningAmber,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            Text(
                                                "Reset",
                                                color = palette.accent,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.clickable { vault.clearCooldown(entry.id) },
                                            )
                                        }
                                    }
                                }
                                IconButton(onClick = { vault.deleteKey(entry.id) }) {
                                    Icon(
                                        Icons.Filled.Delete,
                                        contentDescription = "Delete ${entry.label}",
                                        tint = palette.secondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Add key form.
            if (showAddForm) {
                Surface(color = palette.surface, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Add API key",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.ink,
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ApiVendor.entries.forEach { v ->
                                FilterPill(
                                    text = v.displayName,
                                    selected = vendor == v,
                                    palette = palette,
                                    onClick = { vendor = v },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = label,
                            onValueChange = { label = it },
                            label = { Text("Profile label (e.g. Personal Free, AI Pro ZDR)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = secret,
                            onValueChange = { secret = it },
                            label = { Text("API key (${vendor.keyPrefixHint})") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (vendor == ApiVendor.OPENAI_COMPATIBLE) {
                            OutlinedTextField(
                                value = customBaseUrl,
                                onValueChange = { customBaseUrl = it },
                                label = { Text("Custom Base URL (optional)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Paid tier / Cloud credits", color = palette.ink, style = MaterialTheme.typography.labelLarge)
                                Text("Non-training billing badge", color = palette.secondary, style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = paidTier, onCheckedChange = { paidTier = it })
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Filled.Lock, contentDescription = null, tint = palette.polishViolet, modifier = Modifier.size(14.dp))
                                    Text("Zero Data Retention (ZDR)", color = palette.ink, style = MaterialTheme.typography.labelLarge)
                                }
                                Text(
                                    "Automatically disables Gemini server-side session resumption cache",
                                    color = palette.secondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Switch(checked = zdrEnabled, onCheckedChange = { zdrEnabled = it })
                        }
                        Button(
                            onClick = {
                                if (secret.isNotBlank()) {
                                    vault.upsertKey(
                                        ApiKeyEntry(
                                            vendor = vendor,
                                            label = label.ifBlank { "${vendor.displayName} ${if (paidTier) "Paid" else "Free"}" },
                                            secret = secret.trim(),
                                            paidTier = paidTier,
                                            zdrEnabled = zdrEnabled,
                                            customBaseUrl = customBaseUrl.takeIf { it.isNotBlank() },
                                        ),
                                        makeActive = true,
                                    )
                                    label = ""
                                    secret = ""
                                    customBaseUrl = ""
                                    paidTier = false
                                    zdrEnabled = false
                                    showAddForm = false
                                }
                            },
                            enabled = secret.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accent,
                                contentColor = if (palette.dark) Color(0xFF0A0C10) else Color.White,
                            ),
                        ) {
                            Text("Save Encrypted Key", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun FilterPill(
    text: String,
    selected: Boolean,
    palette: FlowPalette,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) palette.accentSoft else palette.surfaceElevated)
            .border(
                width = 1.dp,
                color = if (selected) palette.accent else palette.line,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            text = text,
            color = if (selected) palette.accent else palette.ink,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
internal fun MiniBadge(
    text: String,
    textColor: Color,
    bgColor: Color,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
