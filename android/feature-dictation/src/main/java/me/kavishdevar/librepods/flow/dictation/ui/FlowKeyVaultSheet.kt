package me.kavishdevar.librepods.flow.dictation.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.kavishdevar.librepods.flow.asr.engine.KeyHealthResult
import me.kavishdevar.librepods.flow.asr.model.ApiVendor
import me.kavishdevar.librepods.flow.asr.model.CohereSpeechModel
import me.kavishdevar.librepods.flow.asr.model.CohereTextModel
import me.kavishdevar.librepods.flow.asr.model.KeyCapability
import me.kavishdevar.librepods.flow.asr.model.KeyPolicy
import me.kavishdevar.librepods.flow.asr.storage.FlowSettingsStore
import me.kavishdevar.librepods.flow.asr.vault.ApiKeyEntry
import me.kavishdevar.librepods.flow.asr.vault.FlowKeyVault
import me.kavishdevar.librepods.flow.asr.vault.QuotaLimits
import me.kavishdevar.librepods.flow.asr.vault.QuotaSnapshot

/**
 * Multi-Key Vendor Vault bottom sheet backed by Android Keystore AES-256-GCM + AtomicFile.
 *
 * Includes:
 * - **Cohere Quick Setup** (1-tap dashboard link, Power 2B vs Light Nano tier selector)
 * - **Google AI Studio 6-Key Bulk Paste** (paste all 6 keys at once -> auto-labels & enables smart failover)
 * - **Verified Dec 2026 Rate Limits & Live Usage** card
 * - **Live Connection Test** ("Test All" + per-key health badges)
 * - All 4 runtime key-selection strategies & Paid/ZDR badges
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowKeyVaultSheet(
    vault: FlowKeyVault,
    settingsStore: FlowSettingsStore,
    keyHealth: Map<String, KeyHealthResult>,
    testingKeys: Boolean,
    onTestKey: (ApiKeyEntry) -> Unit,
    onTestAllKeys: () -> Unit,
    palette: FlowPalette,
    quotaSnapshot: QuotaSnapshot = QuotaSnapshot(),
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val snap by vault.state.collectAsState()
    val settings by settingsStore.state.collectAsState()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    var showAddForm by remember { mutableStateOf(snap.keys.isEmpty()) }
    var bulkMode by remember { mutableStateOf(false) }
    var vendor by remember { mutableStateOf(ApiVendor.GOOGLE_AI_STUDIO) }
    var label by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var bulkText by remember { mutableStateOf("") }
    var customBaseUrl by remember { mutableStateOf("") }
    var paidTier by remember { mutableStateOf(false) }
    var zdrEnabled by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val googleCount = snap.keys.count { it.vendor == ApiVendor.GOOGLE_AI_STUDIO && it.enabled }
    val cohereCount = snap.keys.count { it.vendor == ApiVendor.COHERE && it.enabled }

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
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "API Keys & Connections",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ink,
                    )
                    Text(
                        "Encrypted with Android Keystore AES-256-GCM",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Key Vault", tint = palette.secondary)
                }
            }

            // 1-tap Cohere Developer Platform quick setup card
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Cohere Quick Setup", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        MiniBadge(
                            text = if (cohereCount > 0) "$cohereCount connected" else "Easy 2-step",
                            textColor = if (cohereCount > 0) palette.privacyGreen else palette.accent,
                            bgColor = (if (cohereCount > 0) palette.privacyGreen else palette.accent).copy(alpha = 0.15f),
                        )
                    }
                    Text(
                        "Free trial key: 1,000 req/month, 20 req/min on dashboard.cohere.com. Switch between Power (2B / Command A) and Light (Nano / Command R7B) anytime.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(ApiVendor.COHERE.dashboardUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("Open Dashboard")
                        }
                        Button(
                            onClick = {
                                vendor = ApiVendor.COHERE
                                bulkMode = false
                                showAddForm = true
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                        ) {
                            Text("Add Cohere Key")
                        }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CohereSpeechModel.entries.forEach { m ->
                            FilterPill(
                                text = if (m == CohereSpeechModel.POWER_2B) "Power 2B" else "Light Nano",
                                selected = settings.cohereSpeechModel == m,
                                palette = palette,
                                onClick = { settingsStore.update { it.copy(cohereSpeechModel = m) } },
                            )
                        }
                        CohereTextModel.entries.filter { it != CohereTextModel.COMMAND_A_PLUS }.forEach { tm ->
                            FilterPill(
                                text = if (tm == CohereTextModel.COMMAND_A_POWER) "Chat: Cmd A" else "Chat: Cmd R7B",
                                selected = settings.cohereTextModel == tm,
                                palette = palette,
                                onClick = { settingsStore.update { it.copy(cohereTextModel = tm) } },
                            )
                        }
                    }
                }
            }

            // Google AI Studio 6-Key summary & bulk quick button
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Google AI Studio Pool", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        MiniBadge(
                            text = "$googleCount / 6 keys",
                            textColor = if (googleCount >= 6) palette.privacyGreen else palette.accent,
                            bgColor = (if (googleCount >= 6) palette.privacyGreen else palette.accent).copy(alpha = 0.15f),
                        )
                    }
                    Text(
                        if (googleCount > 0) {
                            "Daily polish capacity: ~${googleCount * 500} Flash Lite + ~${googleCount * 14_400} Gemma 4 calls, plus unlimited Gemini Live streaming."
                        } else {
                            "Paste all 6 Google AI Studio keys at once — Flow auto-labels them and rotates smoothly across quota limits."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                vendor = ApiVendor.GOOGLE_AI_STUDIO
                                bulkMode = true
                                showAddForm = true
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                        ) {
                            Text("Bulk Paste 6 Keys")
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(ApiVendor.GOOGLE_AI_STUDIO.dashboardUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("AI Studio")
                        }
                    }
                }
            }

            // Verified Dec 2026 Rate Limits & Live Usage card
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Rate limits & live usage", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        MiniBadge("Dec 2026", palette.secondary, palette.surfaceElevated)
                    }
                    val googleUsage = quotaSnapshot.usageFor(ApiVendor.GOOGLE_AI_STUDIO)
                    val cohereUsage = quotaSnapshot.usageFor(ApiVendor.COHERE)
                    QuotaLimits.ALL.forEachIndexed { idx, ref ->
                        if (idx > 0) HorizontalDivider(color = palette.line.copy(alpha = 0.6f))
                        val usageBadge = when (ref.vendor) {
                            ApiVendor.COHERE -> "${cohereUsage.thisMonth} / 1,000 mo"
                            ApiVendor.GOOGLE_AI_STUDIO -> "${googleUsage.today} today"
                            else -> "Free"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(ref.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = palette.ink)
                                Text("${ref.limitsLabel} · ${ref.note}", style = MaterialTheme.typography.bodySmall, color = palette.secondary)
                            }
                            MiniBadge(
                                text = usageBadge,
                                textColor = if (ref.vendor == ApiVendor.COHERE && cohereUsage.thisMonth >= 850) palette.warningAmber else palette.accent,
                                bgColor = if (ref.vendor == ApiVendor.COHERE && cohereUsage.thisMonth >= 850) palette.warningAmber.copy(alpha = 0.16f) else palette.accentSoft,
                            )
                        }
                    }
                }
            }

            // Stored keys list with live Test All button
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Saved keys (${snap.keys.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (snap.keys.isNotEmpty()) {
                                TextButton(onClick = onTestAllKeys, enabled = !testingKeys) {
                                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.size(3.dp))
                                    Text(if (testingKeys) "Testing..." else "Test all")
                                }
                            }
                            TextButton(onClick = { showAddForm = !showAddForm }) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.size(3.dp))
                                Text(if (showAddForm) "Hide" else "Add")
                            }
                        }
                    }

                    feedback?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = palette.privacyGreen)
                    }

                    if (snap.keys.isEmpty()) {
                        Text(
                            "No keys saved yet. Add a Cohere key, OpenRouter key, or bulk-paste your 6 Google AI Studio keys below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondary,
                        )
                    } else {
                        snap.keys.forEachIndexed { idx, entry ->
                            val isActive = snap.activeKeyByVendor[entry.vendor] == entry.id
                            val cooling = entry.isCoolingDown()
                            val health = keyHealth[entry.id]
                            if (idx > 0) HorizontalDivider(color = palette.line)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { vault.setActiveKey(entry.vendor, entry.id) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(entry.label, color = palette.ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                        if (isActive) MiniBadge("Active", palette.accent, palette.accentSoft)
                                        if (entry.paidTier) MiniBadge("Paid", palette.privacyGreen, palette.privacyGreen.copy(alpha = 0.16f))
                                        if (entry.zdrEnabled) MiniBadge("ZDR", palette.polishViolet, palette.polishViolet.copy(alpha = 0.18f))
                                    }
                                    Text(
                                        "${entry.vendor.displayName} · ${entry.maskedSecret()}",
                                        color = palette.secondary,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    if (health != null) {
                                        Text(
                                            health.summary,
                                            color = if (health.ok) palette.privacyGreen else palette.dangerRed,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                    if (cooling) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                Text(
                                    "Test",
                                    color = palette.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable { onTestKey(entry) }.padding(horizontal = 4.dp, vertical = 6.dp),
                                )
                                IconButton(onClick = { vault.deleteKey(entry.id) }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete ${entry.label}", tint = palette.secondary, modifier = Modifier.size(17.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Add / Bulk-Import key form
            if (showAddForm) {
                Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(if (bulkMode) "Bulk paste keys" else "Add API key", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterPill("Single", !bulkMode, palette) { bulkMode = false }
                                FilterPill("Bulk (6+)", bulkMode, palette) { bulkMode = true }
                            }
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ApiVendor.entries.forEach { v ->
                                FilterPill(v.displayName, vendor == v, palette) { vendor = v }
                            }
                        }

                        if (bulkMode) {
                            TextField(
                                shape = FlowFieldShape,
                                colors = flowFieldColors(),
                                value = bulkText,
                                onValueChange = { bulkText = it },
                                label = { Text("Paste ${vendor.displayName} keys (one per line)") },
                                minLines = 4,
                                maxLines = 8,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "Duplicates are skipped automatically. When 2+ keys are saved, Flow enables smart failover so all keys work seamlessly.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondary,
                            )
                        } else {
                            TextField(
                                shape = FlowFieldShape,
                                colors = flowFieldColors(),
                                value = label,
                                onValueChange = { label = it },
                                label = { Text("Profile label (optional)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextField(
                                shape = FlowFieldShape,
                                colors = flowFieldColors(),
                                value = secret,
                                onValueChange = { secret = it },
                                label = { Text("API key (${vendor.keyPrefixHint})") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (vendor == ApiVendor.OPENAI_COMPATIBLE) {
                                TextField(
                                    shape = FlowFieldShape,
                                    colors = flowFieldColors(),
                                    value = customBaseUrl,
                                    onValueChange = { customBaseUrl = it },
                                    label = { Text("Custom Base URL (optional)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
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
                            LocalFlowAppParts.current.switch(paidTier) { paidTier = it }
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
                                Text("Disables Gemini server-side session resumption cache", color = palette.secondary, style = MaterialTheme.typography.bodySmall)
                            }
                            LocalFlowAppParts.current.switch(zdrEnabled) { zdrEnabled = it }
                        }
                        Button(
                            onClick = {
                                if (bulkMode) {
                                    val added = vault.bulkImportKeys(
                                        vendor = vendor,
                                        rawSecretsText = bulkText,
                                        labelPrefix = vendor.displayName,
                                        paidTier = paidTier,
                                        zdrEnabled = zdrEnabled,
                                        autoEnableFailover = true,
                                    )
                                    feedback = if (added.isNotEmpty()) {
                                        "Saved ${added.size} new ${vendor.displayName} ${if (added.size == 1) "key" else "keys"} encrypted."
                                    } else {
                                        "No new valid keys found (duplicates skipped)."
                                    }
                                    bulkText = ""
                                    showAddForm = false
                                } else if (secret.isNotBlank()) {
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
                                    feedback = "Saved encrypted ${vendor.displayName} key."
                                    label = ""
                                    secret = ""
                                    customBaseUrl = ""
                                    paidTier = false
                                    zdrEnabled = false
                                    showAddForm = false
                                }
                            },
                            enabled = if (bulkMode) bulkText.isNotBlank() else secret.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accent,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(if (bulkMode) "Save All Keys Encrypted" else "Save Encrypted Key", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Key selection strategy picker
            Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Multi-key strategy", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                    KeyPolicy.entries.forEach { policy ->
                        val selected = snap.policy == policy
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (selected) palette.accentSoft else Color.Transparent)
                                .border(1.dp, if (selected) palette.accent else palette.line, RoundedCornerShape(14.dp))
                                .clickable { vault.setPolicy(policy) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(policy.label, color = palette.ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                Text(policy.summary, color = palette.secondary, style = MaterialTheme.typography.bodySmall)
                            }
                            if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Per-capability binding panel
            if (snap.policy == KeyPolicy.PER_CAPABILITY && snap.keys.isNotEmpty()) {
                Surface(color = palette.surface, shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Per-capability key binding", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.ink)
                        KeyCapability.entries.forEach { cap ->
                            val boundId = snap.capabilityBindings[cap]
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(cap.label, style = MaterialTheme.typography.labelMedium, color = palette.secondary)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilterPill("Auto", boundId == null, palette) { vault.bindCapability(cap, null) }
                                    snap.keys.filter { it.enabled }.forEach { entry ->
                                        FilterPill(entry.label, boundId == entry.id, palette) { vault.bindCapability(cap, entry.id) }
                                    }
                                }
                            }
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
            .clip(RoundedCornerShape(50))
            .background(if (selected) lerp(palette.accent, Color.Black, 0.14f) else palette.ink.copy(alpha = 0.07f))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            text = text,
            color = if (selected) Color.White else palette.ink,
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
