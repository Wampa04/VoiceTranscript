package com.voicetranscript.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.voicetranscript.WhisperModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    selectedModel: WhisperModel,
    downloadedModels: Set<String>,
    canDelete: Boolean,
    onModelSelected: (WhisperModel) -> Unit,
    onDeleteModel: (WhisperModel) -> Unit,
    onBackClick: () -> Unit
) {
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    if (showLicenses) {
        LicensesScreen(onBackClick = { showLicenses = false })
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Einstellungen") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Zurück")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Text(
                text = "Modell",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            
            Column(Modifier.selectableGroup()) {
                WhisperModel.entries.forEach { model ->
                    val isDownloaded = downloadedModels.contains(model.modelName)
                    
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = (model == selectedModel),
                                onClick = { onModelSelected(model) },
                                role = Role.RadioButton
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = (model == selectedModel),
                            onClick = null
                        )
                        Column(modifier = Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(
                                text = model.displayName,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = "Größe: ${model.size}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (isDownloaded) {
                            IconButton(onClick = { onDeleteModel(model) }, enabled = canDelete) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Modell löschen",
                                    tint = if (canDelete) MaterialTheme.colorScheme.error else LocalContentColor.current
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
            // CC BY 4.0 verlangt Namensnennung, Lizenz-Link und Hinweis auf Änderungen.
            Text(
                text = AnnotatedString.fromHtml(
                    "<a href=\"https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3\">Parakeet TDT 0.6B v3</a> " +
                        "von NVIDIA, lizenziert unter " +
                        "<a href=\"https://creativecommons.org/licenses/by/4.0/\">CC BY 4.0</a>. " +
                        "Vom sherpa-onnx-Projekt nach ONNX konvertiert und auf int8 quantisiert.",
                    linkStyles = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = { showLicenses = true }) {
                Text("Open-Source-Lizenzen")
            }
        }
    }
}