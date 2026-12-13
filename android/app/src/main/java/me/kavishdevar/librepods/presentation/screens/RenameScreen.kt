/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

@file:OptIn(ExperimentalEncodingApi::class)

package me.kavishdevar.librepods.presentation.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.delay
import me.kavishdevar.librepods.presentation.components.StyledButton
import me.kavishdevar.librepods.presentation.components.StyledInputField
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem
import me.kavishdevar.librepods.presentation.viewmodel.AirPodsViewModel
import kotlin.io.encoding.ExperimentalEncodingApi


@OptIn(ExperimentalMaterial3Api::class, ExperimentalHazeMaterialsApi::class)
@Composable
fun RenameScreen(viewModel: AirPodsViewModel) {
    val context = LocalContext.current
    val sharedPreferences = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val state by viewModel.uiState.collectAsState()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    val m3eEnabled = LocalDesignSystem.current == DesignSystem.Material
    val topPadding = if (m3eEnabled) 12.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp
    val bottomPadding = if (m3eEnabled) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(topPadding))

        val initialName = remember { sharedPreferences.getString("name", "") ?: "" }
        val textFieldState = rememberTextFieldState(initialText = initialName)
        var lastSavedLocal by remember { mutableStateOf(initialName) }
        var lastSentToBuds by remember { mutableStateOf(initialName) }

        val currentText = textFieldState.text.toString()

        // Save locally immediately (so returning back never loses edits), while debouncing the
        // Bluetooth rename packet so typing never floods the AirPods L2CAP link.
        LaunchedEffect(currentText) {
            if (currentText != lastSavedLocal) {
                lastSavedLocal = currentText
                sharedPreferences.edit { putString("name", currentText) }
                viewModel.setName(currentText, sendToDevice = false)
            }
            if (currentText != lastSentToBuds && currentText.isNotBlank() && state.isLocallyConnected) {
                delay(650L)
                lastSentToBuds = currentText
                viewModel.sendNameToDevice(currentText)
            }
        }

        StyledInputField(
            textFieldState,
            focusRequester
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = when {
                currentText.isBlank() -> "Enter a name for your AirPods."
                !state.isLocallyConnected -> "Saved on this phone. Connect your AirPods to sync the new name to them."
                currentText != lastSentToBuds -> "Syncing to your AirPods…"
                else -> "Synced with your AirPods."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        if (state.isLocallyConnected && currentText.isNotBlank() && currentText != lastSentToBuds) {
            Spacer(modifier = Modifier.height(14.dp))
            StyledButton(
                onClick = {
                    lastSentToBuds = currentText
                    viewModel.sendNameToDevice(currentText)
                    keyboardController?.hide()
                },
                backdrop = rememberLayerBackdrop(),
                modifier = Modifier.fillMaxWidth(),
                isInteractive = false,
            ) {
                Text("Save to AirPods", style = MaterialTheme.typography.bodyMedium)
            }
        }

        Spacer(modifier = Modifier.height(bottomPadding))
    }
}
